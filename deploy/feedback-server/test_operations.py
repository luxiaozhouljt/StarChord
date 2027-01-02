import collections
import io
import os
import sqlite3
from contextlib import closing, redirect_stdout
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

from test_feedback import PortalCase


class OperationsTest(PortalCase):
    def setUp(self):
        super().setUp()
        self.server.next_probe = 0
        overrides = patch.multiple(self.portal, _events=collections.Counter(), _last_log={})
        overrides.start()
        self.addCleanup(overrides.stop)
        env = patch.dict(os.environ, {"APP_LATEST_VERSION_CODE": ""})
        env.start()
        self.addCleanup(env.stop)

    def check_unready(self, reason):
        self.server.next_probe = 0
        public = self.request("/api/feedback/ready", status=503, auth=False)
        self.assertEqual({"ok": False, "service": "starchord-portal"}, public)
        report = self.request("/admin/operations")
        self.assertFalse(report["ready"])
        self.assertFalse(report["checks"][reason])
        self.assertGreaterEqual(report["events"]["unready." + reason], 1)
        self.assertTrue(self.request("/api/feedback/health", auth=False)["ok"])

    def test_liveness_never_opens_database_and_readiness_reuses_probe(self):
        before = {p: p.read_bytes() for p in self.data.rglob("*") if p.is_file()}
        with patch.object(self.portal, "check_readiness", wraps=self.portal.check_readiness) as check:
            self.assertTrue(self.request("/health", auth=False)["ok"])
            self.assertTrue(self.request("/api/feedback/health", auth=False)["ok"])
            check.assert_not_called()
            self.assertTrue(self.request("/ready", auth=False)["ok"])
            self.assertTrue(self.request("/api/feedback/ready", auth=False)["ok"])
            report = self.request("/admin/operations")
            self.assertTrue(report["ready"])
            self.assertEqual(1, check.call_count)
            self.assertEqual(1, report["exportLag"])
            self.assertGreater(report["freeBytes"]["downloads"], 0)
            self.server.next_probe = 0
            self.assertTrue(self.request("/ready", auth=False)["ok"])
            self.assertEqual(2, check.call_count)
        self.assertEqual(before, {p: p.read_bytes() for p in self.data.rglob("*") if p.is_file()})

    def test_database_missing_locked_or_read_only(self):
        missing = self.data / "not-created.db"
        with patch.object(self.portal, "DB_PATH", str(missing)):
            self.check_unready("database")
            self.assertFalse(missing.exists())
        with closing(sqlite3.connect(self.db)) as db:
            db.execute("BEGIN IMMEDIATE")
            self.check_unready("database")
        with patch.object(os, "access", return_value=False):
            self.check_unready("database")
        self.server.next_probe = 0
        self.assertTrue(self.request("/ready", auth=False)["ok"])

    def test_download_directory_and_free_disk(self):
        missing = self.data / "absent"
        with patch.object(self.portal, "DOWNLOADS_DIR", str(missing)):
            self.check_unready("downloads")
            self.assertFalse(missing.exists())
        with patch.object(self.portal.shutil, "disk_usage", return_value=SimpleNamespace(free=0)):
            self.check_unready("data")
        with patch.object(self.portal.tempfile, "NamedTemporaryFile", side_effect=PermissionError()):
            self.check_unready("downloads")

    def test_bad_manifest_or_missing_local_apk(self):
        manifest = Path(self.portal.RELEASE_JSON_PATH)
        manifest.write_text("{bad", "utf-8")
        self.check_unready("release")
        with patch.dict(os.environ, {"STARCHORD_PORTAL_BASE_URL": "https://example.invalid"}):
            manifest.write_text('{"versionCode":1,"versionName":"v1","downloadUrl":'
                                '"https://example.invalid/downloads/a.apk","sha256":"' + "a" * 64 + '"}', "utf-8")
            self.check_unready("release")

    def test_admin_only_and_bounded_redacted_logs(self):
        self.request("/admin/operations", auth=False, status=401)
        with patch.object(self, "admin", self.publisher):
            self.request("/admin/operations", status=401)
        log = io.StringIO()
        with redirect_stdout(log), patch.object(self.portal, "save_feedback",
                                                 side_effect=sqlite3.OperationalError("private-error")):
            for _ in range(2):
                self.request("/api/feedback?note=private-query", {"type": "bug", "title": "private-body"},
                             auth=False, status=503)
            self.server.handle_error(None, ("192.0.2.1", 12345))
        report = self.request("/admin/operations")
        self.assertEqual(4, report["responses"])
        self.assertEqual(2, report["events"]["http.5xx"])
        self.assertEqual(1, report["events"]["handler.error"])
        self.assertEqual(0.5, report["serverErrorRate"])
        self.assertEqual(1, log.getvalue().count("http.5xx"))
        for private in ("private-", "192.0.2.1", "127.0.0.1", self.admin, self.publisher, str(self.data)):
            self.assertNotIn(private, log.getvalue() + str(report))
