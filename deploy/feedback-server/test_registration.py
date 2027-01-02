"""Registration contract tests. Set ND_TEST_BINARY to a verified Navidrome v0.66.0 executable for live tests."""
import http.client
import json
import os
import secrets
import socket
import subprocess
import sys
import threading
import time
import urllib.parse
import urllib.request
import unittest
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from unittest.mock import patch

from feedback_snapshot import snapshot
from test_feedback import PortalCase


class RegistrationCase(PortalCase):
    def setUp(self):
        super().setUp()
        self.secret = secrets.token_urlsafe(20)
        self.invite = self.portal.create_invite_codes(1)[0]
        config = patch.multiple(self.portal, REGISTRATION_ENABLED=True, NAVIDROME_ADMIN_USER="admin",
                                NAVIDROME_ADMIN_PASS=secrets.token_urlsafe(24), NAVIDROME_LIBRARY_IDS_RAW=None)
        config.start()
        self.addCleanup(config.stop)

    def register(self, username="sample", status=200, code=None):
        return self.request("/api/register", {"username": username, "password": self.secret,
                            "inviteCode": self.invite["code"] if code is None else code},
                            status=status, auth=False)

    def pending(self):
        with self.portal.database() as conn:
            return conn.execute("SELECT username, user_id, stage FROM registration_pending").fetchall()

    def used(self):
        return self.portal.list_invite_codes()[0]["used_count"]


class AuthorizationTest(RegistrationCase):
    def setUp(self):
        super().setUp()
        self.catalog = [{"id": 3, "defaultNewUsers": True}, {"id": 7, "defaultNewUsers": False}]
        self.targets = [{"id": 3}]
        self.user = {"userName": "sample", "id": "new-uid", "isAdmin": False}
        self.endpoint = "/api/user/new-uid"
        self.overrides = {}
        self.calls = []
        mock = patch.object(self.portal, "_navidrome_json_request", side_effect=self.upstream)
        mock.start()
        self.addCleanup(mock.stop)

    def upstream(self, method, path, payload=None, token=None):
        self.calls.append((method, path, payload))
        key = (method, path)
        if key in self.overrides:
            response = self.overrides[key]
            if isinstance(response, Exception):
                raise response
            return response
        if path == "/auth/login":
            return 200, {"token": "session", "isAdmin": True}, None
        if path == "/api/library":
            return 200, self.catalog, token
        if path == "/api/user" and method == "POST":
            return 200, {"id": "new-uid"}, token
        if path == self.endpoint + "/library":
            return 200, self.targets, token
        if path == self.endpoint:
            return 200, dict(self.user, libraries=self.targets), token
        raise AssertionError(key)

    def test_password_activated_only_after_exact_readback(self):
        self.portal.NAVIDROME_LIBRARY_IDS_RAW = "7, 3"
        self.targets = [{"id": 3}, {"id": 7}]
        self.assertTrue(self.register()["ok"])
        self.assertEqual([("POST", "/auth/login"), ("GET", "/api/library"), ("POST", "/api/user"),
                          ("GET", self.endpoint), ("PUT", self.endpoint + "/library"),
                          ("GET", self.endpoint + "/library"), ("PUT", self.endpoint)],
                         [(method, path) for method, path, _ in self.calls])
        create = self.calls[2][2]
        self.assertIs(create["isAdmin"], False)
        self.assertNotIn("libraryIds", create)
        self.assertNotEqual(self.secret, create["password"])
        self.assertEqual([3, 7], sorted(self.calls[4][2]["libraryIds"]))
        self.assertEqual(self.secret, self.calls[-1][2]["password"])
        self.assertEqual([], self.pending())
        self.assertEqual(1, self.used())

    def test_invalid_or_empty_policy_fails_before_create(self):
        for config in ("", " ", "7,", "bad", "3,no", "3,3", "0", "-3", "8"):
            with self.subTest(config=config):
                self.portal.NAVIDROME_LIBRARY_IDS_RAW = config
                self.register(status=503)
        self.portal.NAVIDROME_LIBRARY_IDS_RAW = None
        for catalog in ([], [{"id": 3, "defaultNewUsers": False}], [{"id": True, "defaultNewUsers": True}],
                        [{"id": 3}], [{"id": 3, "defaultNewUsers": "true"}], self.catalog * 2):
            self.catalog = catalog
            self.register(status=503)
        self.assertFalse(any(path == "/api/user" for _, path, _ in self.calls))
        self.assertEqual(0, self.used())
        self.assertEqual([], self.pending())

    def test_wrong_admin_or_unavailable_catalog_never_creates_user(self):
        self.overrides["POST", "/auth/login"] = (200, {"token": "t", "isAdmin": False}, None)
        self.register(status=502)
        self.overrides.clear()
        self.overrides["GET", "/api/library"] = TimeoutError()
        self.register(status=502)
        self.assertFalse(any(path == "/api/user" for _, path, _ in self.calls))
        self.assertEqual(0, self.used())

    def test_assignment_failure_blocks_activation_and_retains_pending_on_restart(self):
        self.overrides["PUT", self.endpoint + "/library"] = (500, {}, None)
        with patch.object(self.portal, "send_webhook_text_async") as send:
            self.assertFalse(self.register(status=503)["ok"])
            send.assert_not_called()
        self.portal.init_db()
        self.assertEqual([("sample", "new-uid", "authorizing")], self.pending())
        self.assertNotIn(self.secret, str(self.calls))
        self.assertEqual(0, self.used())
        self.assertEqual("pending", self.portal.list_invite_codes()[0]["state"])
        self.register(status=403)
        self.assertEqual(1, len([1 for m, p, _ in self.calls if (m, p) == ("POST", "/api/user")]))

    def test_readback_extra_library_never_activates(self):
        self.overrides["GET", self.endpoint + "/library"] = (200, self.catalog, None)
        self.register(status=503)
        self.assertEqual(0, self.used())
        self.assertNotIn(self.secret, str(self.calls))
        self.assertEqual(1, len(self.pending()))

    def test_unknown_create_result_never_reposts(self):
        self.overrides["POST", "/api/user"] = TimeoutError()
        self.register(status=503)
        self.assertEqual([("sample", "", "creating")], self.pending())
        self.assertEqual(0, self.used())

    def test_mismatched_existing_account_never_modified(self):
        self.user["userName"] = "somebody_else"
        self.register(status=503)
        self.assertFalse(any(method == "PUT" for method, _, _ in self.calls))
        self.assertEqual(0, self.used())

    def test_duplicate_is_not_retried_or_changed(self):
        self.overrides["POST", "/api/user"] = (400, {"errors": {"userName": "ra.validation.unique"}}, None)
        self.register(status=409)
        self.assertEqual([], self.pending())
        self.assertEqual(0, self.used())
        self.assertFalse(any(method == "PUT" for method, _, _ in self.calls))

    def test_activation_unknown_holds_invite_without_counting_success(self):
        self.overrides["PUT", self.endpoint] = TimeoutError()
        self.register(status=503)
        self.assertEqual([("sample", "new-uid", "activating")], self.pending())
        self.assertEqual(0, self.used())
        self.request("/admin/feedback/invites/delete", {"id": self.invite["id"]}, status=409)
        self.assertEqual(0, self.request("/admin/feedback/invites/clear", {"scope": "all"})["deleted"])
        self.assertNotIn(self.secret, self.db.read_bytes().decode("utf-8", "ignore"))

    def test_static_and_open_registration_have_no_dynamic_debit(self):
        with patch.object(self.portal, "STATIC_INVITE_CODES", ["shared"]):
            self.register(code="shared")
        with patch.object(self.portal, "INVITE_CODE_REQUIRED", False):
            self.register(code="")
        self.assertEqual(0, self.used())
        self.assertEqual([], self.pending())

    def test_read_only_inventory_when_policy_is_invalid(self):
        self.portal.NAVIDROME_LIBRARY_IDS_RAW = "99"
        self.overrides["GET", "/api/user"] = (200, [dict(self.user, libraries=self.targets)], None)
        report = self.portal.access_report()
        self.assertEqual([3], report["defaultIds"])
        self.assertEqual([3, 7], report["availableIds"])
        self.assertIsNone(report["targetIds"])
        self.assertIsNone(report["accounts"][0]["matchesNewPolicy"])
        self.assertEqual([3], report["accounts"][0]["libraries"])
        self.assertTrue(all(method == "GET" or path == "/auth/login" for method, path, _ in self.calls))

    def test_reconciliation_releases_only_verified_absence(self):
        self.overrides["POST", "/api/user"] = TimeoutError()
        self.register(status=503)
        admin = {"id": "owner", "userName": "owner", "isAdmin": True, "libraries": self.catalog}
        self.overrides["GET", "/api/user"] = (200, [admin, self.user], None)
        with patch.object(self.portal, "REGISTRATION_ENABLED", False):
            with self.assertRaises(ValueError):
                self.portal.reconcile_registration("sample", active=False)
            self.overrides["GET", "/api/user"] = (200, [admin], None)
            self.portal.reconcile_registration("sample", active=False)
        self.assertEqual([], self.pending())
        self.assertEqual("active", self.portal.list_invite_codes()[0]["state"])
        self.assertEqual(0, self.used())

    def test_reconcile_only_matching_activation_once(self):
        self.overrides["PUT", self.endpoint] = TimeoutError()
        self.register(status=503)
        with self.assertRaises(ValueError):
            self.portal.reconcile_registration("sample", active=True)
        with patch.object(self.portal, "REGISTRATION_ENABLED", False):
            self.overrides["GET", "/api/user"] = (200, [dict(self.user, libraries=self.catalog)], None)
            with self.assertRaises(ValueError):
                self.portal.reconcile_registration("sample", active=True)
            self.overrides["GET", "/api/user"] = (200, [dict(self.user, libraries=self.targets)], None)
            self.portal.reconcile_registration("sample", active=True)
            with self.assertRaises(ValueError):
                self.portal.reconcile_registration("sample", active=True)
        self.assertEqual(1, self.used())
        self.assertEqual([], self.pending())

    def test_pending_survives_snapshot_and_protects_against_reuse(self):
        self.overrides["PUT", self.endpoint + "/library"] = (500, {}, None)
        self.register(status=503)
        self.request("/admin/feedback/invites/revoke", {"id": self.invite["id"]}, status=409)
        snapshot(self.data, self.root / "backup")
        snapshot(self.root / "backup", self.root / "restored", restore=True)
        with patch.object(self.portal, "DB_PATH", str(self.root / "restored" / "feedback.db")):
            self.portal.init_db()
            self.assertEqual([("sample", "new-uid", "authorizing")], self.pending())
            self.assertFalse(self.portal.begin_registration("sample", None, [3]))
            self.assertFalse(self.portal.begin_registration("other", self.invite["id"], [3]))

    def test_browser_cannot_supply_admin_or_override_policy(self):
        self.request("/api/register", {"username": "sample", "password": self.secret,
                                      "inviteCode": self.invite["code"], "isAdmin": True, "libraryIds": [7]})
        self.assertIs(self.calls[2][2]["isAdmin"], False)
        self.assertEqual([3], self.calls[4][2]["libraryIds"])
        self.assertIs(self.calls[-1][2]["isAdmin"], False)

    def test_admin_identity_stops_before_put(self):
        self.user["isAdmin"] = True
        self.register(status=503)
        self.assertFalse(any(method == "PUT" for method, _, _ in self.calls))
        self.assertEqual(0, self.used())

    def test_legacy_database_migration_keeps_invite_history(self):
        with self.portal.database() as db:
            db.execute("DROP TABLE registration_pending")
            db.execute("UPDATE invite_codes SET used_count=1, used_by='existing'")
        self.assertEqual([], self.portal.pending_registrations())
        self.portal.init_db()
        self.register(status=403)
        self.assertEqual(1, self.used())
        self.assertEqual("existing", self.portal.list_invite_codes()[0]["used_by"])
        self.assertEqual([], self.calls)


    def test_concurrent_last_use_creates_one_account(self):
        barrier = threading.Barrier(2)
        def synchronize(method, path, *args, **kwargs):
            response = self.upstream(method, path, *args, **kwargs)
            if path == "/api/library":
                barrier.wait(timeout=5)
            return response

        def attempt():
            with closing(http.client.HTTPConnection(*self.server.server_address, timeout=10)) as conn:
                conn.request("POST", "/api/register", json.dumps({
                    "username": "sample", "password": self.secret, "inviteCode": self.invite["code"]
                }), {"Content-Type": "application/json"})
                with conn.getresponse() as resp:
                    resp.read()
                    return resp.status

        with patch.object(self.portal, "_navidrome_json_request", side_effect=synchronize):
            with ThreadPoolExecutor(max_workers=2) as pool:
                futures = [pool.submit(attempt) for _ in range(2)]
                self.assertEqual([200, 409], sorted(f.result() for f in futures))
        self.assertEqual(1, self.used())
        self.assertEqual([], self.pending())
        self.assertEqual(1, sum(path == "/api/user" for _, path, _ in self.calls))

    def test_available_invite_can_still_be_revoked_and_deleted(self):
        data = {"id": self.invite["id"]}
        self.assertEqual(1, self.request("/admin/invites/revoke", data)["revoked"])
        self.register(status=403)
        self.assertEqual(1, self.request("/admin/feedback/invites/delete", data)["deleted"])
        self.assertEqual([], self.portal.list_invite_codes())

    def test_malformed_creation_result_is_pending_without_activation(self):
        self.overrides["POST", "/api/user"] = (200, {}, None)
        self.register(status=503)
        self.assertEqual([("sample", "", "creating")], self.pending())
        self.assertFalse(any(method == "PUT" for method, _, _ in self.calls))
        self.assertEqual(0, self.used())


@unittest.skipUnless(os.environ.get("ND_TEST_BINARY"), "Set ND_TEST_BINARY for isolated v0.66.0 integration")
class NavidromeIntegrationTest(RegistrationCase):
    def setUp(self):
        super().setUp()
        for name in ("music", "private", "data", "cache"):
            (self.root / name).mkdir()
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = sock.getsockname()[1]
        self.base = f"http://127.0.0.1:{port}"
        env = {k: v for k, v in os.environ.items() if k.upper() in {
            "PATH", "SYSTEMROOT", "WINDIR", "COMSPEC", "PATHEXT", "TEMP", "TMP"
        }}
        env.update(HOME=str(self.root), USERPROFILE=str(self.root), APPDATA=str(self.root),
                   LOCALAPPDATA=str(self.root), ND_ADDRESS="127.0.0.1", ND_PORT=str(port),
                   ND_MUSICFOLDER=str(self.root / "music"), ND_DATAFOLDER=str(self.root / "data"),
                   ND_CACHEFOLDER=str(self.root / "cache"), ND_ENABLEEXTERNALSERVICES="false",
                   ND_ENABLEINSIGHTSCOLLECTOR="false", ND_SCANNER_SCHEDULE="0",
                   ND_AUTHREQUESTLIMIT="200", ND_SCANNER_WATCHERWAIT="0", ND_PLUGINS_ENABLED="false")
        process = subprocess.Popen(
            [os.path.abspath(os.environ["ND_TEST_BINARY"])], cwd=self.root, env=env,
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        self.addCleanup(self.stop_server, process)
        for _ in range(100):
            self.assertIsNone(process.poll(), "Isolated Navidrome exited during startup")
            try:
                with socket.create_connection(("127.0.0.1", port), timeout=0.3):
                    break
            except OSError:
                time.sleep(0.1)
        else:
            self.fail("Navidrome startup timed out")
        config = patch.object(self.portal, "NAVIDROME_INTERNAL_URL", self.base)
        config.start()
        self.addCleanup(config.stop)
        status, admin, _ = self.portal._navidrome_json_request(
            "POST", "/auth/createAdmin", {"username": "admin", "password": self.portal.NAVIDROME_ADMIN_PASS}
        )
        self.assertEqual(200, status)
        status, _, _ = self.portal._navidrome_json_request(
            "POST", "/api/library", {"name": "Private", "path": str(self.root / "private"),
                                     "defaultNewUsers": False}, admin["token"]
        )
        self.assertEqual(200, status)

    @staticmethod
    def stop_server(process):
        process.terminate()
        process.wait(timeout=10)
        if os.name == "nt":
            time.sleep(1)  # Allow Navidrome's scanner to release the test directory.

    def visible_libraries(self, username):
        status, auth, _ = self.portal._navidrome_json_request(
            "POST", "/auth/login", {"username": username, "password": self.secret}
        )
        self.assertEqual(200, status)
        self.assertIs(auth["isAdmin"], False)
        params = urllib.parse.urlencode({"u": username, "t": auth["subsonicToken"],
                                         "s": auth["subsonicSalt"], "c": "starchord-test",
                                         "v": "1.16.1", "f": "json"})
        req = urllib.request.Request(self.base + "/rest/getMusicFolders.view", data=params.encode())
        with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(req, timeout=5) as res:
            body = json.load(res)["subsonic-response"]
        self.assertEqual("ok", body["status"])
        return {folder["id"] for folder in body["musicFolders"]["musicFolder"]}

    def test_real_password_and_recovery_preserve_account_and_library(self):
        self.assertTrue(self.register("mailuser")["ok"])
        settings = {"secret": secrets.token_hex(32)}
        address = "test@example.invalid"
        calls = {}
        def deliver(_, email, purpose, code):
            calls[purpose] = (email, code)

        def request(action, **fields):
            return self.request("/api/register/account", dict(action=action, username="mailuser",
                                libraryBaseUrl="https://library.invalid", **fields), auth=False)

        def profile():
            admin = self.portal.NavidromeAdmin()
            user = next(u for u in admin.request("GET", "/api/user") if u["userName"] == "mailuser")
            return {k: user.get(k) for k in ("id", "userName", "isAdmin", "name", "email", "createdAt", "scrobbleFilter")}

        with patch.multiple(self.portal, LIBRARY_BASE_URL="https://library.invalid",
                            send_account_mail=deliver, mail_settings=lambda: settings):
            original = profile()
            self.assertEqual({1}, self.visible_libraries("mailuser"))
            self.assertTrue(request("bindCode", currentPassword=self.secret, email=address)["ok"])
            self.portal._mail_jobs.join()
            self.assertTrue(request("bind", currentPassword=self.secret, email=address, code=calls["bind"][1])["ok"])
            changed = secrets.token_urlsafe(18)
            self.assertTrue(request("change", currentPassword=self.secret, newPassword=changed)["ok"])
            self.secret = changed
            self.assertEqual({1}, self.visible_libraries("mailuser"))
            request("resetCode", email=address)
            self.portal._mail_jobs.join()
            reset = secrets.token_urlsafe(18)
            self.assertTrue(request("reset", email=address, code=calls["reset"][1], newPassword=reset)["ok"])
            self.secret = reset
            self.assertEqual({1}, self.visible_libraries("mailuser"))
            self.assertEqual(original, profile())
            self.assertEqual(1, self.used())

    def test_two_accounts_and_real_failure_before_activation(self):
        self.assertTrue(self.register("publicuser")["ok"])
        self.assertEqual({1}, self.visible_libraries("publicuser"))
        self.assertEqual(1, self.used())

        self.invite = self.portal.create_invite_codes(1)[0]
        for invalid in ("", "bad", "99"):
            self.portal.NAVIDROME_LIBRARY_IDS_RAW = invalid
            self.register("restricted", status=503)
        self.assertEqual(0, self.used())
        self.portal.NAVIDROME_LIBRARY_IDS_RAW = "2"
        self.assertTrue(self.register("restricted")["ok"])
        self.assertEqual({2}, self.visible_libraries("restricted"))
        self.assertEqual({1}, self.visible_libraries("publicuser"))
        self.assertEqual(1, self.used())
        env = dict(os.environ, FEEDBACK_DATA_DIR=str(self.data), NAVIDROME_INTERNAL_URL=self.base,
                   NAVIDROME_ADMIN_USER="admin", NAVIDROME_ADMIN_PASS=self.portal.NAVIDROME_ADMIN_PASS,
                   NAVIDROME_LIBRARY_IDS="2", REGISTRATION_ENABLED="false", PYTHONUTF8="1")
        output = subprocess.check_output([sys.executable, "-B", self.portal.__file__, "--check-access"],
                                         env=env, timeout=15)
        report = json.loads(output)
        self.assertNotIn(self.portal.NAVIDROME_ADMIN_PASS.encode(), output)
        self.assertNotIn(self.secret.encode(), output)
        self.assertNotIn(self.invite["code"].encode(), output)
        self.assertEqual([1], report["defaultIds"])
        self.assertEqual([2], report["targetIds"])
        self.assertEqual({"publicuser": [1], "restricted": [2]},
                         {u["userName"]: u["libraries"] for u in report["accounts"] if not u["isAdmin"]})

        self.invite = self.portal.create_invite_codes(1)[0]
        self.register("publicuser", status=409)
        self.assertEqual({1}, self.visible_libraries("publicuser"))
        original = self.portal._navidrome_json_request

        def fail_assignment(method, path, *args, **kwargs):
            if method == "PUT" and path.endswith("/library"):
                return 500, {}, None
            return original(method, path, *args, **kwargs)

        with patch.object(self.portal, "_navidrome_json_request", side_effect=fail_assignment):
            self.register("incomplete", status=503)
        self.assertEqual(0, self.used())
        self.assertEqual("authorizing", self.pending()[0][2])
        status, _, _ = original("POST", "/auth/login", {"username": "incomplete", "password": self.secret})
        self.assertEqual(401, status)

        # An upstream timeout can also occur after a successful password change.
        self.invite = self.portal.create_invite_codes(1)[0]

        def lost_response(method, path, *args, **kwargs):
            response = original(method, path, *args, **kwargs)
            if method == "PUT" and not path.endswith("/library"):
                raise TimeoutError()
            return response

        with patch.object(self.portal, "_navidrome_json_request", side_effect=lost_response):
            self.register("uncertain", status=503)
        self.assertEqual({2}, self.visible_libraries("uncertain"))
        self.assertEqual(0, self.used())
        with patch.object(self.portal, "REGISTRATION_ENABLED", False):
            self.portal.reconcile_registration("uncertain", active=True)
        self.assertEqual(1, self.used())
        self.assertEqual(["incomplete"], [row[0] for row in self.pending()])
        self.assertEqual({1}, self.visible_libraries("publicuser"))
        self.assertEqual({2}, self.visible_libraries("restricted"))
