import hashlib
import http.client
import json
import os
import select
import socket
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from html.parser import HTMLParser
from unittest.mock import patch
from urllib.parse import urlencode

from test_feedback import PortalCase


class FormCheck(HTMLParser):
    def __init__(self):
        super().__init__()
        self.forms = {}

    def handle_starttag(self, tag, attrs):
        data = dict(attrs)
        if tag == "form":
            self.current = data["action"]
            self.forms[self.current] = None
        if tag == "input" and data.get("name") == "csrf":
            self.forms[self.current] = data["value"]


class AdminTest(PortalCase):
    def setUp(self):
        super().setUp()
        sites = patch.dict(os.environ, {
            "STARCHORD_PORTAL_BASE_URL": "https://portal.example",
            "STARCHORD_APK_ORIGINS": "https://cdn.example, https://mirror.example:8443",
            "APP_LATEST_VERSION_CODE": "",
        })
        sites.start()
        self.addCleanup(sites.stop)
        self.manifest = self.data / "app_release.json"
        self.apk = self.data / "downloads" / "app.apk"

    def exchange(self, path="/admin/feedback", data=None, *, bearer=None, cookie=None, secure=True,
                 origin="https://portal.example", form=False, extra=None):
        headers = {"Host": "portal.example", "Accept": "text/html"}
        if secure:
            headers["X-Forwarded-Proto"] = "https"
        if bearer:
            headers["Authorization"] = "Bearer " + bearer
        if cookie:
            headers["Cookie"] = cookie
        if origin:
            headers["Origin"] = origin
        if isinstance(data, dict):
            headers["Content-Type"] = "application/x-www-form-urlencoded" if form else "application/json"
            data = urlencode(data) if form else json.dumps(data)
        with closing(http.client.HTTPConnection(*self.server.server_address, timeout=5)) as conn:
            conn.request("GET" if data is None else "POST", path, data, {**headers, **(extra or {})})
            response = conn.getresponse()
            return response.status, dict(response.getheaders()), response.read().decode()

    def login(self):
        status, headers, raw = self.exchange("/admin/feedback/login", {"credential": self.admin}, form=True)
        self.assertEqual(303, status)
        self.assertEqual("/admin/feedback", headers["Location"])
        self.assertNotIn(self.admin, str(headers) + raw)
        cookie = headers["Set-Cookie"]
        for flag in ("Secure", "HttpOnly", "SameSite=Strict", "Path=/admin", "Max-Age=1200"):
            self.assertIn(flag, cookie)
        return cookie.split(";")[0]

    def test_legacy_credentials_and_direct_http_denied(self):
        self.assertEqual(401, self.exchange("/admin/feedback?token=" + self.admin)[0])
        self.assertEqual(401, self.exchange("/admin/feedback/invites/create", {"token": self.admin}, form=True)[0])
        self.assertEqual(403, self.exchange(bearer=self.admin, secure=False)[0])
        self.assertEqual(403, self.exchange("/admin/feedback/login", {"credential": self.admin},
                                            form=True, secure=False)[0])
        self.assertEqual(403, self.exchange("/admin/feedback/login", {"credential": self.admin},
                                            form=True, origin="https://other.example")[0])
        self.assertEqual(403, self.exchange("/admin/feedback/login", {"credential": self.admin}, form=True, origin="null")[0])
        self.assertEqual(401, self.exchange("/admin/feedback/login", {"credential": self.publisher}, form=True)[0])
        with patch.object(self.portal.FeedbackHandler, "address_string", return_value="192.0.2.1"):
            self.assertEqual(403, self.exchange(bearer=self.admin)[0])

    def test_no_secrets_in_page_or_redirect_and_logout(self):
        self.submit()
        self.portal.create_invite_codes(1)
        status, headers, login_page = self.exchange()
        self.assertEqual(200, status)
        self.assertIn("type='password'", login_page)
        self.assertEqual("same-origin", headers["Referrer-Policy"])
        self.assertNotIn(self.admin, login_page)
        cookie = self.login()
        status, headers, page = self.exchange(cookie=cookie)
        self.assertEqual(200, status)
        self.assertEqual("no-store", headers["Cache-Control"])
        self.assertEqual("same-origin", headers["Referrer-Policy"])
        for secret in (self.admin, self.publisher, cookie.split("=", 1)[1], "?token=", "name='token'"):
            self.assertNotIn(secret, page)
        parser = FormCheck()
        parser.feed(page)
        self.assertGreaterEqual(len(parser.forms), 9)
        self.assertTrue(all(parser.forms.values()))
        path = "/admin/feedback/invites/create"
        csrf = parser.forms[path]
        data = {"count": 1, "return_type": "bug"}
        self.assertEqual(403, self.exchange(path, data, form=True, cookie=cookie)[0])
        self.assertEqual(403, self.exchange(path, dict(data, csrf=csrf), form=True, cookie=self.login())[0])
        data["csrf"] = csrf
        self.assertEqual(403, self.exchange(path, data, form=True, cookie=cookie, origin="https://other.example")[0])
        status, headers, _ = self.exchange(path, data, form=True, cookie=cookie)
        self.assertEqual(303, status)
        self.assertEqual("/admin/feedback?type=bug#invites", headers["Location"])
        self.assertEqual(2, len(self.portal.list_invite_codes()))
        self.apk.write_bytes(b"fake-apk")
        self.assertIn("name='sha256' required", page)
        self.assertIn("name='sizeBytes'", page)
        self.assertEqual(400, self.exchange("/admin/app/latest", dict(self.release, csrf=csrf, sha256=""),
                                           form=True, cookie=cookie)[0])
        self.assertEqual(303, self.exchange("/admin/app/latest", dict(self.release, csrf=csrf),
                                           form=True, cookie=cookie)[0])
        self.assertEqual(303, self.exchange("/admin/feedback/logout", {"csrf": csrf}, form=True, cookie=cookie)[0])
        self.assertEqual(401, self.exchange("/admin/feedback?format=json", cookie=cookie)[0])

    def test_private_credential_files_and_rotation(self):
        admin = self.root / "admin.token"
        publisher = self.root / "publish.token"
        admin.write_text(self.admin)
        publisher.write_text(self.publisher)
        admin.chmod(0o600)
        publisher.chmod(0o600)
        with patch.dict(os.environ, {"ADMIN_TOKEN_FILE": str(admin), "PUBLISH_TOKEN_FILE": str(publisher)}):
            self.assertEqual((self.admin, self.publisher), self.portal.load_credentials())
            if os.name == "posix":
                publisher.chmod(0o644)
                with self.assertRaises(ValueError):
                    self.portal.load_credentials()
                publisher.chmod(0o600)
            for invalid in ("", "too-short", self.admin):
                publisher.write_text(invalid)
                with self.assertRaises(ValueError):
                    self.portal.load_credentials()
            publisher.write_text("new-publish-" + "c" * 32)
            new_admin, new_publish = self.portal.load_credentials()
            self.assertEqual(self.admin, new_admin)
            self.apk.write_bytes(b"fake-apk")
            with patch.object(self.portal, "PUBLISH_TOKEN", new_publish):
                self.assertEqual(401, self.exchange("/admin/app/latest", self.release, bearer=self.publisher)[0])
                self.assertEqual(200, self.exchange("/admin/app/latest", self.release, bearer=new_publish)[0])
                self.assertEqual(200, self.exchange("/admin/feedback?format=json", bearer=self.admin)[0])

    def test_no_fallback_to_legacy_environment_or_session(self):
        with patch.dict(os.environ, {"ADMIN_TOKEN_FILE": "", "PUBLISH_TOKEN_FILE": "", "ADMIN_TOKEN": self.admin}):
            self.assertEqual(("", ""), self.portal.load_credentials())
        cookie = self.login()
        self.assertEqual(401, self.exchange(cookie=cookie, bearer=self.publisher)[0])
        self.assertEqual(403, self.exchange("/admin/app/upload?filename=file.apk", b"fake-apk", cookie=cookie)[0])
        self.assertEqual(403, self.exchange("/admin/feedback/logout", {}, cookie=cookie, form=True)[0])
        self.assertEqual(200, self.exchange("/admin/feedback?format=json", cookie=cookie)[0])

    def test_expired_session(self):
        cookie = self.login()
        with patch.object(self.portal.time, "monotonic", return_value=self.portal.time.monotonic() + 1201):
            self.assertEqual(401, self.exchange("/admin/feedback?format=json", cookie=cookie)[0])

    release = {"versionName": "1.2", "versionCode": 12, "downloadUrl": "https://portal.example/downloads/app.apk",
               "sha256": hashlib.sha256(b"fake-apk").hexdigest(), "forceUpdate": True}

    def test_publisher_only_uploads_and_publishes(self):
        for path in ("/admin/feedback", "/admin/feedback?format=json", "/admin/feedback/invites", "/admin/invites"):
            self.assertEqual(401, self.exchange(path, bearer=self.publisher)[0])
        for path in ("/admin/feedback/delete", "/admin/feedback/status", "/admin/feedback/clear",
                     "/admin/feedback/invites/create", "/admin/invites/revoke", "/admin/invites/clear"):
            self.assertEqual(401, self.exchange(path, {"scope": "done"}, bearer=self.publisher)[0])
        upload = "/admin/app/upload?filename=app.apk"
        self.assertEqual(401, self.exchange(upload, b"fake-apk", bearer=self.admin)[0])
        self.assertEqual(401, self.exchange("/admin/app/latest", self.release, bearer=self.admin)[0])
        status, _, body = self.exchange(upload, b"fake-apk", bearer=self.publisher,
                                        extra={"X-Expected-SHA256": self.release["sha256"]})
        self.assertEqual(200, status)
        self.assertEqual(self.release["sha256"], json.loads(body)["sha256"])
        self.assertEqual(8, json.loads(body)["sizeBytes"])
        self.assertEqual(200, self.exchange("/admin/app/latest", self.release, bearer=self.publisher)[0])
        self.assertEqual("fake-apk", self.exchange("/downloads/app.apk")[2])
        self.assertEqual(self.release["sha256"], json.loads(self.exchange("/api/app/latest")[2])["sha256"])
        self.assertEqual(8, json.loads(self.exchange("/api/app/latest")[2])["sizeBytes"])

    def publish(self, **fields):
        return self.exchange("/admin/app/latest", dict(self.release, **fields), bearer=self.publisher)[0]

    def upload(self, data, *, filename="app.apk", sha=None):
        headers = {"X-Filename": filename, "X-Expected-SHA256": hashlib.sha256(data).hexdigest() if sha is None else sha}
        return self.exchange("/admin/app/upload", data, bearer=self.publisher, extra=headers)[0]

    def test_interrupted_upload_leaves_no_partial_or_public_file(self):
        headers = {"X-Forwarded-Proto": "https", "Authorization": "Bearer " + self.publisher,
                   "X-Filename": "app.apk", "Content-Length": "8", "X-Expected-SHA256": self.release["sha256"]}
        with closing(http.client.HTTPConnection(*self.server.server_address, timeout=5)) as conn:
            conn.request("POST", "/admin/app/upload", b"fake", headers)
            conn.sock.shutdown(socket.SHUT_WR)
            response = conn.getresponse()
            self.assertEqual(400, response.status)
            self.assertIn("Incomplete upload body", response.read().decode())
        self.assertEqual(404, self.exchange("/downloads/app.apk")[0])
        self.assertFalse(any(self.apk.parent.iterdir()))

    def test_rejected_upload_preserves_response_while_body_is_in_flight(self):
        for size, status in ((8, 400), (128 * 1024, 400), (128 * 1024, 413)):
            with self.subTest(size=size, status=status), closing(
                http.client.HTTPConnection(*self.server.server_address, timeout=5)
            ) as conn, patch.object(self.portal, "MAX_APK_UPLOAD_BYTES", size - 1 if status == 413 else size):
                headers = {"X-Forwarded-Proto": "https", "Authorization": "Bearer " + self.publisher,
                           "X-Filename": "app.apk", "Content-Length": str(size),
                           "X-Expected-SHA256": self.release["sha256"] if status == 413 else "bad"}
                conn.request("POST", "/admin/app/upload", b"f", headers)
                readable, _, _ = select.select([conn.sock], [], [], 3)
                self.assertTrue(readable, "The server waited for the body before rejecting the upload")
                conn.send(b"x" * (size - 1))
                response = conn.getresponse()
                self.assertEqual(status, response.status)
                self.assertEqual("close", response.getheader("Connection"))
                self.assertFalse(json.loads(response.read())["ok"])
                self.assertFalse(any(self.apk.parent.iterdir()))

    def test_no_extra_receive_after_upload_is_already_consumed(self):
        with patch.object(self.portal.FeedbackHandler, "_finish_rejected_post") as drain:
            self.assertEqual(400, self.upload(b"fake-apk", sha="0" * 64))
            self.assertEqual(413, self.upload(b""))
            drain.assert_not_called()

    def test_oversize_upload_gets_a_response_before_any_body_is_sent(self):
        headers = {"X-Forwarded-Proto": "https", "Authorization": "Bearer " + self.publisher,
                   "X-Filename": "app.apk", "Content-Length": str(self.portal.MAX_APK_UPLOAD_BYTES + 1),
                   "X-Expected-SHA256": self.release["sha256"]}
        with closing(http.client.HTTPConnection(*self.server.server_address, timeout=3)) as conn:
            conn.request("POST", "/admin/app/upload", headers=headers)
            response = conn.getresponse()
            self.assertEqual(413, response.status)
            self.assertFalse(json.loads(response.read())["ok"])
        self.assertFalse(any(self.apk.parent.iterdir()))

    def test_upload_checks_hash_size_and_protects_last_apk(self):
        for bad in ("", "0" * 64, "f" * 63, "g" * 64):
            self.assertEqual(400, self.upload(b"fake-apk", sha=bad))
        with patch.object(self.portal, "MAX_APK_UPLOAD_BYTES", 7):
            self.assertEqual(413, self.upload(b"fake-apk"))
        self.assertFalse(any(self.apk.parent.iterdir()))
        self.assertEqual(200, self.upload(b"fake-apk"))
        self.assertEqual(200, self.publish())
        self.assertEqual(200, self.upload(b"fake-apk"))
        self.assertEqual(409, self.upload(b"new-file"))
        with patch.object(self.portal, "KEEP_APKS_COUNT", 1):
            self.assertEqual(200, self.upload(b"other", filename="other.apk"))
            self.assertEqual(200, self.upload(b"third", filename="third.apk"))
        self.assertEqual(b"fake-apk", self.apk.read_bytes())
        self.assertFalse(list(self.apk.parent.glob("*.part")))
        self.assertEqual(200, self.exchange("/api/app/latest")[0])

    def test_local_release_requires_matching_file_and_preserves_good_metadata(self):
        self.assertEqual(400, self.publish())
        self.apk.write_bytes(b"fake-apk")
        self.assertEqual(200, self.publish(sha256=self.release["sha256"].upper(), sizeBytes=8))
        before = self.manifest.read_bytes()
        for field, invalid in [
            ("sha256", ("", None, "1" * 64, "0" * 63, "1" * 65, "x" * 64)),
            ("sizeBytes", (0, 7, 9, None, True, 8.0, "8", 64 * 1024 * 1024 + 1)),
            ("versionCode", (-1, 0, 2 ** 31, True, 1.5)),
            ("versionName", ("", "v" * 33, None)), ("forceUpdate", ("false", 1)),
        ]:
            for value in invalid:
                with self.subTest(field=field, value=value):
                    self.assertEqual(400, self.publish(**{field: value}))
        with patch.object(self.portal.os, "replace", side_effect=OSError):
            self.assertEqual(500, self.publish(versionCode=13))
        self.assertFalse(list(self.data.glob(".release-*")))
        self.assertEqual(before, self.manifest.read_bytes())
        self.apk.write_bytes(b"changed!")
        os.utime(self.apk, (1, 1))
        self.assertEqual(503, self.exchange("/api/app/latest")[0])

    def test_remote_release_requires_explicit_https_site_and_length(self):
        cdn = "https://cdn.example/releases/app.apk"
        self.assertEqual(400, self.publish(downloadUrl=cdn))
        for url in (
            "http://cdn.example/app.apk", "https://cdn.example.invalid/app.apk", "https://cdn.example:444/app.apk",
            "https://user@cdn.example/app.apk", "https://cdn.example/app.apk#part", cdn + "?download", cdn + "\n",
            "https://cdn.example//a.apk", "https://cdn.example/../app.apk", "https://cdn.example/%2Fapp.apk",
            "https://cdn.example\\dir/app.apk", "https://mirror.example/app.apk", "https://cdn.example./app.apk",
        ):
            with self.subTest(url=url):
                self.assertEqual(400, self.publish(downloadUrl=url, sizeBytes=8))
        for version, url in enumerate((cdn, "https://CDN.example:443/my-releases/StarChord-4.9.3-release.apk",
                                       "https://mirror.example:8443/app.apk"), start=12):
            self.assertEqual(200, self.publish(versionCode=version, downloadUrl=url, sizeBytes=8))
            result = json.loads(self.exchange("/api/app/latest")[2])
            self.assertEqual((url, 8, True), (result["downloadUrl"], result["sizeBytes"], result["forceUpdate"]))
        with patch.dict(os.environ, {"STARCHORD_APK_ORIGINS": ""}):
            self.assertEqual(503, self.exchange("/api/app/latest")[0])
            self.assertEqual(400, self.publish(downloadUrl=cdn, sizeBytes=8))

    def test_legacy_remote_metadata_and_environment_do_not_skip_digest(self):
        self.assertEqual(0, json.loads(self.exchange("/api/app/latest")[2])["versionCode"])
        url = "https://cdn.example/release.apk"
        with patch.dict(os.environ, {"APP_LATEST_VERSION_CODE": "12", "APP_LATEST_VERSION_NAME": "1.2",
                                     "APP_LATEST_DOWNLOAD_URL": url, "APP_LATEST_SHA256": "",
                                     "APP_LATEST_SIZE_BYTES": "8"}):
            self.assertEqual(503, self.exchange("/api/app/latest")[0])
            os.environ["APP_LATEST_SHA256"] = self.release["sha256"]
            self.assertEqual(8, json.loads(self.exchange("/api/app/latest")[2])["sizeBytes"])
            self.manifest.write_text("{}", encoding="utf-8")
            self.assertEqual(503, self.exchange("/api/app/latest")[0])
        self.manifest.write_text(json.dumps(dict(self.release, downloadUrl=url)), encoding="utf-8")
        result = json.loads(self.exchange("/api/app/latest")[2])
        self.assertEqual(url, result["downloadUrl"])
        self.assertNotIn("sizeBytes", result)
        with self.assertRaises(ValueError):
            self.portal.backfill_release(self.release["sha256"])

    def test_backfill_needs_independent_matching_digest_and_preserves_published_time(self):
        self.apk.write_bytes(b"fake-apk")
        self.manifest.write_text(json.dumps(dict(self.release, sha256="", publishedAt="original")), encoding="utf-8")
        status, _, body = self.exchange("/api/app/latest")
        self.assertEqual(503, status)
        self.assertNotIn("forceUpdate", body)
        self.assertNotIn("downloadUrl", body)
        env = dict(os.environ, FEEDBACK_DATA_DIR=str(self.data), ADMIN_TOKEN_FILE="", PUBLISH_TOKEN_FILE="",
                   WEBHOOK_URL="", WEBHOOK_URL_FILE="")
        cmd = [sys.executable, "-B", self.portal.__file__]
        original = self.manifest.read_bytes()
        for args in (["--check-release"], ["--backfill-release", "0" * 64]):
            self.assertNotEqual(0, subprocess.run(cmd + args, env=env, capture_output=True).returncode)
            self.assertEqual(original, self.manifest.read_bytes())
        subprocess.check_output(cmd + ["--backfill-release", self.release["sha256"]], env=env)
        release = json.loads(self.manifest.read_bytes())
        self.assertEqual((8, "original", True), (release["sizeBytes"], release["publishedAt"], release["forceUpdate"]))
        verified = subprocess.check_output(cmd + ["--check-release"], env=env)
        self.assertIn(self.release["sha256"].encode(), verified)
        self.assertEqual(200, self.exchange("/api/app/latest")[0])

    def test_version_order_conflict_and_retry_keep_the_original_manifest(self):
        self.apk.write_bytes(b"fake-apk")
        self.assertEqual(200, self.publish(versionCode=30, notes="original"))
        saved = self.manifest.read_bytes()
        self.assertEqual(409, self.publish(versionCode=29))
        self.assertEqual(409, self.publish(versionCode=30, sha256="a" * 64,
                                           downloadUrl="https://cdn.example/new.apk", sizeBytes=9))
        with patch.object(self.portal.os, "replace", side_effect=AssertionError("retry rewrote manifest")):
            self.assertEqual(200, self.publish(versionCode=30, notes="stale", forceUpdate=False))
        self.assertEqual(saved, self.manifest.read_bytes())
        latest = json.loads(self.exchange("/api/app/latest")[2])
        self.assertEqual((30, "original", True), (latest["versionCode"], latest["notes"], latest["forceUpdate"]))

    def test_environment_version_floor_is_applied_before_first_file_publish(self):
        self.apk.write_bytes(b"fake-apk")
        with patch.dict(os.environ, {"APP_LATEST_VERSION_CODE": "30", "APP_LATEST_VERSION_NAME": "3",
                                     "APP_LATEST_DOWNLOAD_URL": self.release["downloadUrl"],
                                     "APP_LATEST_SHA256": self.release["sha256"]}):
            self.assertEqual(409, self.publish(versionCode=29))
            self.assertEqual(200, self.publish(versionCode=30))
            self.assertFalse(self.manifest.exists())
            self.assertEqual(200, self.publish(versionCode=31))
        self.assertEqual(31, self.portal.load_latest_release()["versionCode"])

    def test_concurrent_publications_always_end_at_the_highest_version(self):
        self.apk.write_bytes(b"fake-apk")
        self.assertEqual(200, self.publish(versionCode=36))
        versions = [40, 37, 39, 41, 32, 34]
        with ThreadPoolExecutor(max_workers=4) as pool:
            results = list(pool.map(lambda code: self.publish(versionCode=code), versions))
        self.assertEqual(200, results[versions.index(41)])
        self.assertIn(409, results)
        self.assertTrue(set(results) <= {200, 409})
        self.assertEqual(41, self.portal.load_latest_release()["versionCode"])

    def test_pruning_preserves_current_previous_and_files_outside_portal_ownership(self):
        downloads = self.apk.parent
        manual = downloads / "manual.apk"
        manual.write_bytes(b"operator")
        os.utime(manual, (1, 1))
        with patch.object(self.portal, "KEEP_APKS_COUNT", 1):
            self.assertEqual(200, self.upload(b"operator", filename=manual.name))
            for version in (28, 29, 30):
                filename = f"v{version}.apk"
                payload = filename.encode()
                self.assertEqual(200, self.upload(payload, filename=filename))
                os.utime(downloads / filename, (version, version))
                self.assertEqual(200, self.publish(versionCode=version, sha256=hashlib.sha256(payload).hexdigest(),
                                                   downloadUrl="https://portal.example/downloads/" + filename))
            self.assertEqual(200, self.upload(b"next", filename="pending.apk"))
            self.assertEqual(200, self.upload(b"later", filename="later.apk"))
        self.assertFalse((downloads / "v28.apk").exists())
        self.assertEqual(b"operator", manual.read_bytes())
        self.assertEqual(b"v29.apk", (downloads / "v29.apk").read_bytes())
        self.assertEqual(b"v30.apk", (downloads / "v30.apk").read_bytes())
        public = json.loads(self.exchange("/api/app/latest")[2])
        self.assertEqual(30, public["versionCode"])
        self.assertNotIn("previousRelease", public)

    def test_pruning_leaves_replaced_files_and_unreadable_manifest_alone(self):
        with patch.object(self.portal, "KEEP_APKS_COUNT", 1):
            self.assertEqual(200, self.upload(b"fake-apk"))
            self.apk.write_bytes(b"new operator content")
            os.utime(self.apk, (1, 1))
            self.assertEqual(200, self.upload(b"pending", filename="pending.apk"))
            self.assertEqual(b"new operator content", self.apk.read_bytes())
            pending = self.apk.parent / "pending.apk"
            os.utime(pending, (2, 2))
            self.manifest.write_text("{}", encoding="utf-8")
            self.assertEqual(200, self.upload(b"other", filename="other.apk"))
            self.assertEqual(b"pending", pending.read_bytes())
            self.assertEqual(400, self.publish(versionCode=40, sha256=hashlib.sha256(b"pending").hexdigest(),
                                               downloadUrl="https://portal.example/downloads/pending.apk"))
            self.assertEqual(b"{}", self.manifest.read_bytes())
