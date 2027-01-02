import hashlib
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import publish_update as release


class PublishingTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.origin = "https://portal.example"
        config = self.root / "BuildConfig.java"
        portal_field = f'public static final String PORTAL_BASE_URL = "{self.origin}";\n'
        config.write_text(portal_field + 'public static final String APK_ORIGINS = "";', encoding="utf-8")
        self.config = config
        self.content = b"synthetic signed build fixture"
        self.apk = self.root / "dist" / "StarChord-1.2.3-release.apk"
        self.apk.parent.mkdir()
        self.apk.write_bytes(self.content)
        sha = hashlib.sha256(self.content).hexdigest()
        self.apk.with_suffix(".apk.sha256").write_text(f"{sha}  {self.apk.name}\n")
        (self.root / "releases").mkdir()
        (self.root / "releases/v1.2.3.md").write_text("## Title\n\n变更说明\n", encoding="utf-8")
        self.env = {"STARCHORD_PORTAL_BASE_URL": self.origin, "PORTAL_BASE_URL": self.origin + "/",
                    "PORTAL_PUBLISH_TOKEN": "test-publish-secret", "RELEASE_VERSION_CODE": "100",
                    "RELEASE_VERSION_NAME": "1.2.3", "RELEASE_APK_SHA256": sha, "FORCE_UPDATE": "true"}
        self.env["VERIFIED_PORTAL_SHA256"] = release.check_build(self.env, config)
        r2_config = self.root / "R2BuildConfig.java"
        r2_config.write_text(portal_field + 'public static final String APK_ORIGINS = "https://cdn.example";')
        self.r2 = {"STARCHORD_APK_ORIGINS": "https://CDN.example:443/",
                   "R2_ACCOUNT_ID": "a" * 32, "R2_BUCKET": "test-bucket", "R2_ACCESS_KEY_ID": "test-key",
                   "R2_SECRET_ACCESS_KEY": "test-secret", "R2_PUBLIC_BASE_URL": "https://cdn.example/media/"}
        self.r2["VERIFIED_PORTAL_SHA256"] = release.check_build({**self.env, **self.r2}, r2_config)

    def test_build_requires_two_explicit_matching_https_origins(self):
        for key in ("STARCHORD_PORTAL_BASE_URL", "PORTAL_BASE_URL"):
            for value in ("", "http://portal.example", "https://other.example", self.origin + "/other",
                          self.origin + "?a", "https://user@portal.example", self.origin + "#", self.origin + ":80",
                          "https://portal.example\\@other.example", self.origin + "\n", self.origin + ":65536"):
                with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                    release.check_build({**self.env, key: value}, self.config)
        self.env["PORTAL_BASE_URL"] = "https://PORTAL.example:443/"
        self.assertEqual(self.env["VERIFIED_PORTAL_SHA256"], release.check_build(self.env, self.config))

    def test_actual_buildconfig_override_rejected(self):
        for value in ("", 'public static final String PORTAL_BASE_URL = "https://other.example";',
                      f'public static final String PORTAL_BASE_URL = "{self.origin}";'):
            self.config.write_text(value)
            with self.assertRaises(ValueError):
                release.check_build(self.env, self.config)

    def test_download_origins_must_be_explicit_and_match_build(self):
        with self.assertRaises(release.ReleaseError):
            release.check_build({**self.env, **self.r2}, self.config)
        self.assertEqual({"https://cdn.example", "https://192.0.2.1:8443"},
                         release.apk_origins(" https://cdn.example,https://192.0.2.1:8443, https://CDN.example:443/"))
        for value in ("https://*", "https://cdn.example/media", "https://cdn.example,", "http://cdn.example",
                      "https://user@cdn.example", "https://cdn.example.", "https://127.1", "https://256.0.0.1",
                      "https://010.0.0.1", "https://cdn.example:0", "https://" + ".".join(["x" * 63] * 4)):
            with self.subTest(value=value), self.assertRaises(release.ReleaseError):
                release.apk_origins(value)

    def test_reject_unbound_or_invalid_cdn_before_network(self):
        with patch.object(release.subprocess, "run") as aws, patch.object(release, "post") as post:
            for value in ("https://cdn.example.other", "https://cdn.example:444", "http://cdn.example",
                          "https://cdn.example/../files", "https://cdn.example?x", "https://cdn.example/#",
                          "https://cdn.example/" + "x" * 500):
                with self.subTest(value=value), self.assertRaises(release.ReleaseError):
                    release.publish({**self.env, **self.r2, "R2_PUBLIC_BASE_URL": value}, self.root)
            with self.assertRaises(release.ReleaseError):
                release.publish({**self.env, **self.r2, "STARCHORD_APK_ORIGINS": "https://other.example"}, self.root)
            aws.assert_not_called()
            post.assert_not_called()

    def test_preview_is_offline_for_both_download_modes(self):
        self.env.pop("PORTAL_PUBLISH_TOKEN")
        with patch.object(release.subprocess, "run") as aws, patch.object(release, "post") as post:
            cdn = "https://cdn.example/media/releases/" + self.env["RELEASE_APK_SHA256"] + "/"
            for extra, prefix in (({}, self.origin + "/downloads/"), (self.r2, cdn)):
                metadata = release.publish({**self.env, **extra}, self.root, preview=True)
                self.assertEqual(prefix + self.apk.name, metadata["downloadUrl"])
                self.assertEqual(len(self.content), metadata["sizeBytes"])
                self.assertEqual(self.env["RELEASE_APK_SHA256"], metadata["sha256"])
            aws.assert_not_called()
            post.assert_not_called()

    def test_size_and_digest_fail_closed_before_upload(self):
        with patch.object(release.subprocess, "run") as aws, patch.object(release, "post") as post:
            for env in (self.env, {**self.env, **self.r2}):
                with patch.object(release, "MAX_APK_BYTES", len(self.content)):
                    self.assertEqual(len(self.content), release.publish(env, self.root, preview=True)["sizeBytes"])
                with patch.object(release, "MAX_APK_BYTES", len(self.content) - 1), self.assertRaises(release.ReleaseError):
                    release.publish(env, self.root)
                with self.assertRaises(release.ReleaseError):
                    release.publish({**env, "RELEASE_APK_SHA256": ""}, self.root)
            self.apk.write_bytes(b"")
            empty_sha = hashlib.sha256(b"").hexdigest()
            self.apk.with_suffix(".apk.sha256").write_text(f"{empty_sha}  {self.apk.name}\n")
            with self.assertRaises(release.ReleaseError):
                release.publish({**self.env, "RELEASE_APK_SHA256": empty_sha}, self.root)
            aws.assert_not_called()
            post.assert_not_called()

    def test_no_token_access_before_binding_and_integrity_checks(self):
        class Guarded(dict):
            def get(self, key, default=None):
                if key == "PORTAL_PUBLISH_TOKEN":
                    raise AssertionError("Credential accessed before validation")
                return super().get(key, default)

        with patch.object(release, "post") as post:
            for values in ({"PORTAL_BASE_URL": ""}, {"VERIFIED_PORTAL_SHA256": "changed"},
                           {"PORTAL_BASE_URL": "http://portal.example"}, {"PORTAL_BASE_URL": "https://other.example"},
                           {"RELEASE_APK_SHA256": "changed"}):
                with self.assertRaises(ValueError):
                    release.publish(Guarded(self.env, **values), self.root)
            self.apk.with_suffix(".apk.sha256").write_text("wrong")
            with self.assertRaises(ValueError):
                release.publish(Guarded(self.env), self.root)
            post.assert_not_called()

    def portal(self, origin, path, body, token, headers):
        self.assertEqual(self.origin, origin)
        self.assertEqual(self.env["PORTAL_PUBLISH_TOKEN"], token)
        if path == "/admin/app/upload":
            self.assertEqual(self.content, body)
            self.assertEqual(self.apk.name, headers["X-Filename"])
            self.assertEqual(self.env["RELEASE_APK_SHA256"], headers["X-Expected-SHA256"])
            return {"ok": True, "sha256": headers["X-Expected-SHA256"], "sizeBytes": len(body),
                    "downloadPath": "/downloads/" + self.apk.name}
        self.assertEqual("/admin/app/latest", path)
        data = json.loads(body)
        self.assertEqual("1.2.3", data["versionName"])
        self.assertEqual(100, data["versionCode"])
        self.assertEqual("变更说明", data["notes"])
        self.assertEqual(self.env["RELEASE_APK_SHA256"], data["sha256"])
        self.assertIs(type(data["sizeBytes"]), int)
        self.assertEqual(len(self.content), data["sizeBytes"])
        self.assertIs(data["forceUpdate"], self.env["FORCE_UPDATE"] == "true")
        return {"ok": True, "release": data}

    def test_auto_tag_self_hosted_upload_then_metadata(self):
        self.env["FORCE_UPDATE"] = "false"
        with patch.object(release, "post", side_effect=self.portal) as post:
            release.publish(self.env, self.root)
            self.assertEqual(2, post.call_count)
            self.assertEqual(self.origin + "/downloads/" + self.apk.name,
                             json.loads(post.call_args.args[2])["downloadUrl"])

    def test_binary_checksum_marker_and_exact_filename(self):
        sha = self.env["RELEASE_APK_SHA256"]
        checksum = self.apk.with_suffix(".apk.sha256")
        with patch.object(release, "post", side_effect=self.portal) as post:
            checksum.write_text(f"{sha} *{self.apk.name}\n")
            release.publish(self.env, self.root)
            checksum.write_text(f"{sha} *another.apk\n")
            with self.assertRaises(ValueError):
                release.publish(self.env, self.root)
            self.assertEqual(2, post.call_count)

    def test_manual_force_update_r2_credentials_are_separate(self):
        with patch.object(release.subprocess, "run") as aws, patch.object(release, "post", side_effect=self.portal) as post:
            release.publish({**self.env, **self.r2}, self.root)
            self.assertEqual(2, aws.call_count)
            for call in aws.call_args_list:
                self.assertNotIn("PORTAL_PUBLISH_TOKEN", call.kwargs["env"])
                self.assertNotIn("R2_SECRET_ACCESS_KEY", call.kwargs["env"])
                self.assertIn("AWS_SECRET_ACCESS_KEY", call.kwargs["env"])
                self.assertIn("--endpoint-url", call.args[0])
            self.assertEqual(1, post.call_count)
            key = "releases/" + self.env["RELEASE_APK_SHA256"] + "/" + self.apk.name
            self.assertIn("s3://test-bucket/" + key, aws.call_args_list[0].args[0])
            self.assertIn("s3://test-bucket/" + key + ".sha256", aws.call_args_list[1].args[0])
            self.assertEqual("https://cdn.example/media/" + key, json.loads(post.call_args.args[2])["downloadUrl"])

    def test_same_filename_with_new_content_keeps_previous_r2_object(self):
        env = {**self.env, **self.r2}
        original = release.publish(env, self.root, preview=True)
        content = b"new build under the same release name"
        self.apk.write_bytes(content)
        digest = hashlib.sha256(content).hexdigest()
        self.apk.with_suffix(".apk.sha256").write_text(f"{digest}  {self.apk.name}\n")
        changed = release.publish({**env, "RELEASE_APK_SHA256": digest}, self.root, preview=True)
        self.assertNotEqual(original["downloadUrl"], changed["downloadUrl"])
        self.assertIn(digest, changed["downloadUrl"])

    def test_failed_or_incomplete_r2_upload_never_publishes(self):
        with patch.object(release.subprocess, "run") as aws, patch.object(release, "post") as post:
            with self.assertRaises(ValueError):
                release.publish({**self.env, "R2_ACCOUNT_ID": "bad"}, self.root)
            aws.assert_not_called()
            aws.side_effect = [None, OSError("upload failed")]
            with self.assertRaises(OSError):
                release.publish({**self.env, **self.r2}, self.root)
            post.assert_not_called()

    def test_missing_portal_credential_stops_before_any_upload(self):
        self.env.pop("PORTAL_PUBLISH_TOKEN")
        with patch.object(release.subprocess, "run") as aws, patch.object(release, "post") as post:
            for target in (self.env, {**self.env, **self.r2}):
                for token in (None, "", "  ", "bad\nvalue"):
                    config = target if token is None else {**target, "PORTAL_PUBLISH_TOKEN": token}
                    with self.subTest(target="R2" if "R2_BUCKET" in config else "portal", token=token):
                        with self.assertRaises(release.ReleaseError):
                            release.publish(config, self.root)
            aws.assert_not_called()
            post.assert_not_called()

    def test_bad_upload_response_stops_before_metadata(self):
        valid = {"ok": True, "sha256": self.env["RELEASE_APK_SHA256"], "sizeBytes": len(self.content),
                 "downloadPath": "/downloads/" + self.apk.name}
        for changed in ({"sha256": "wrong"}, {"sizeBytes": None}, {"sizeBytes": 1},
                        {"sizeBytes": float(len(self.content))}, {"downloadPath": "/downloads/other.apk"}):
            with self.subTest(changed=changed), patch.object(release, "post", return_value={**valid, **changed}) as post:
                with self.assertRaises(release.ReleaseError):
                    release.publish(self.env, self.root)
                self.assertEqual(1, post.call_count)

    def test_published_size_must_be_preserved_as_integer(self):
        def changed_size(*args):
            result = self.portal(*args)
            if "release" in result:
                result["release"]["sizeBytes"] = float(len(self.content))
            return result

        with patch.object(release, "post", side_effect=changed_size), self.assertRaises(release.ReleaseError):
            release.publish(self.env, self.root)

    def test_no_redirect_and_no_bearer_or_response_body_in_errors(self):
        with patch.object(release.http.client, "HTTPSConnection") as client:
            resp = client.return_value.getresponse.return_value
            resp.status = 307
            resp.read.return_value = b"test-publish-secret"
            with self.assertRaises(ValueError) as error:
                release.publish(self.env, self.root)
            self.assertNotIn("test-publish-secret", str(error.exception))
            self.assertEqual(1, client.call_count)
            resp.read.assert_not_called()

    def test_transient_failure_retries_on_same_origin(self):
        with patch.object(release.http.client, "HTTPSConnection") as client, patch.object(release.time, "sleep"):
            response = client.return_value.getresponse.return_value
            response.status = 200
            response.read.return_value = b'{"ok":true}'
            client.return_value.request.side_effect = [TimeoutError(), None]
            self.assertTrue(release.post(self.origin, "/admin/app/latest", b"{}", "dummy", {})["ok"])
            self.assertEqual(["portal.example", "portal.example"], [c.args[0] for c in client.call_args_list])
