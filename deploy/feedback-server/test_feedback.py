import hashlib
import http.client
import json
import os
import sqlite3
import tempfile
import threading
import unittest
from contextlib import closing
from pathlib import Path
from unittest.mock import patch
from urllib.parse import urlencode

from feedback_snapshot import snapshot


class PortalCase(unittest.TestCase):
    admin = "admin-test-" + "a" * 32
    publisher = "publish-test-" + "b" * 32

    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.tmp.cleanup)
        with patch.dict(os.environ, {"FEEDBACK_DATA_DIR": cls.tmp.name, "ADMIN_TOKEN_FILE": "",
                                     "PUBLISH_TOKEN_FILE": "", "WEBHOOK_URL_FILE": "",
                                     "WEBHOOK_URL": "", "RATE_LIMIT_MAX": "1000", "REGISTER_RATE_LIMIT_MAX": "1000",
                                     "INVITE_CODE_REQUIRED": "true", "INVITE_CODE": ""}):
            import feedback_server as portal
        cls.portal = portal
        cls.server = portal.PortalServer(("127.0.0.1", 0), portal.FeedbackHandler)
        cls.addClassCleanup(cls.server.server_close)
        thread = threading.Thread(target=cls.server.serve_forever, args=(0.02,), daemon=True)
        thread.start()
        cls.addClassCleanup(thread.join)
        cls.addClassCleanup(cls.server.shutdown)

    def setUp(self):
        self.root = Path(tempfile.mkdtemp(dir=self.tmp.name))
        self.data = self.root / "live"
        self.data.mkdir()
        (self.data / "downloads").mkdir()
        self.db = self.data / "feedback.db"
        self.jsonl = self.data / "feedback.jsonl"
        paths = patch.multiple(self.portal, DB_PATH=str(self.db), JSONL_PATH=str(self.jsonl),
                               ADMIN_TOKEN=self.admin, PUBLISH_TOKEN=self.publisher, _sessions={},
                               RELEASE_JSON_PATH=str(self.data / "app_release.json"),
                               DOWNLOADS_DIR=str(self.data / "downloads"))
        paths.start()
        self.addCleanup(paths.stop)
        self.addCleanup(self.portal.export_jobs.join)
        self.portal.init_db()

    def request(self, path, body=None, status=200, form=False, auth=True):
        headers = {"X-Forwarded-Proto": "https"}
        if auth:
            headers["Authorization"] = "Bearer " + self.admin
        if body is not None:
            headers["Content-Type"] = "application/x-www-form-urlencoded" if form else "application/json"
            if not isinstance(body, str):
                body = urlencode(body) if form else json.dumps(body)
        with closing(http.client.HTTPConnection(*self.server.server_address, timeout=5)) as conn:
            conn.request("GET" if body is None else "POST", path, body, headers)
            resp = conn.getresponse()
            content = resp.read().decode()
            self.assertEqual(status, resp.status, content)
            return json.loads(content) if "json" in resp.getheader("Content-Type", "") else content

    def submit(self, kind="bug"):
        return self.request("/api/feedback", {
            "type": kind, "title": "标题", "detail": "内容", "contact": "私密",
            "appVersion": "4.9.3", "androidVersion": "系统", "deviceModel": "机型",
            "currentTrackTitle": "曲目", "currentTrackArtist": "艺人", "currentTrackSource": "来源",
        }, auth=False)["id"]

    def clear(self, body, **kwargs):
        return self.request("/admin/feedback/clear", body, **kwargs)

    def rows(self):
        return self.request("/admin/feedback?format=json")["items"]

    def exported(self, folder):
        self.portal.export_jobs.join()
        return [json.loads(line) for line in (folder / "feedback.jsonl").read_text("utf-8").splitlines()]


class PortalTest(PortalCase):
    def test_admin_tables_show_empty_states_only_until_data_arrives(self):
        page = self.request("/admin/feedback")
        self.assertIn("暂无记录", page)
        self.assertIn("尚未生成动态邀请码", page)
        self.submit()
        self.portal.create_invite_codes(note="<review>")
        page = self.request("/admin/feedback")
        self.assertNotIn("暂无记录", page)
        self.assertNotIn("尚未生成动态邀请码", page)
        self.assertIn("<td>标题</td>", page)
        self.assertIn("<td>&lt;review&gt;</td>", page)

    def test_invalid_clear_keeps_db_and_export(self):
        self.submit()
        self.submit("missing_song")
        original = self.rows()
        self.portal.export_jobs.join()
        export = self.jsonl.read_bytes()
        self.clear({"scope": "done"}, status=401, auth=False)
        for body in ("", {}, {"scope": ""}, {"scope": " "}, {"scope": "wrong"}, {"scope": "all"},
                     {"scope": None}, {"scope": []}, {"scope": "ALL"},
                     {"scope": "all", "confirm": "false", "expected_count": 2, "last_id": 2},
                     '{"scope":"invalid","scope":"bug"}'):
            self.clear(body, status=400)
        for body in ("scope=", "scope=bug&scope=done", "scope=other", "return_type=bug"):
            self.clear(body, form=True, status=400)
        self.assertEqual(original, self.rows())
        self.assertEqual(export, self.jsonl.read_bytes())

    def test_scoped_clear_and_export(self):
        first, second, third = self.submit(), self.submit("missing_song"), self.submit()
        self.request("/admin/feedback/status", {"id": first, "status": "done"})
        self.clear({"scope": "done"}, form=True, status=303)
        self.assertEqual([second, third], [row["id"] for row in self.exported(self.data)])
        self.assertEqual(1, self.clear({"scope": "bug"})["deleted"])
        self.assertEqual([second], [row["id"] for row in self.rows()])
        self.assertEqual(1, self.clear({"scope": "missing_song"})["deleted"])
        self.assertEqual([], self.exported(self.data))
        self.assertEqual([], self.rows())

    def test_clear_all_stale_preview_and_monotonic_ids(self):
        old = self.submit()
        last = self.submit("missing_song")
        result = self.request("/admin/feedback?format=json&type=bug&limit=1")
        self.assertEqual(1, result["count"])
        self.assertEqual({"count": 2, "lastId": last}, result["clearPreview"])
        args = {"scope": "all", "confirm": True, "expected_count": 2, "last_id": last}
        new = self.submit()
        self.clear(args, status=409)
        self.request("/admin/feedback/delete", {"id": old})
        self.clear(args, status=409)
        self.assertEqual(2, len(self.rows()))
        self.assertEqual(2, self.clear(dict(args, last_id=new))["deleted"])
        self.assertEqual([], self.exported(self.data))
        self.assertGreater(self.submit(), new)

    def test_clear_all_form(self):
        self.submit()
        last = self.submit("missing_song")
        page = self.request("/admin/feedback?type=bug")
        self.assertIn("name='expected_count' value='2'", page)
        self.assertIn(f"name='last_id' value='{last}'", page)
        self.assertIn("name='confirm' value='yes' required", page)
        self.clear({"scope": "all", "confirm": "yes", "expected_count": 2, "last_id": last},
                   form=True, status=303)
        self.assertEqual([], self.rows())

    def test_legacy_song_fields_and_outbound_notifications(self):
        with patch.object(self.portal, "send_webhook_text_async") as send:
            bug = self.submit()
            send.assert_called_once_with("StarChord Bug 反馈", f"[StarChord · Bug 反馈] #{bug}",
                                         {"type": "bug", "id": bug})
            send.reset_mock()
            song = self.submit("missing_song")
            send.assert_called_once_with("StarChord 缺歌登记", f"[StarChord · 缺歌登记] #{song}",
                                         {"type": "missing_song", "id": song})
        missing, issue = self.rows()
        self.assertEqual("私密", issue["contact"])
        self.assertEqual("曲目 · 艺人 · 来源", issue["current_track"])
        for entry in (missing, self.exported(self.data)[1]):
            for key in ("contact", "app_version", "android_version", "device_model", "current_track"):
                self.assertEqual("", entry[key])

    def test_legacy_bug_without_context_drops_default_version(self):
        self.request("/api/feedback", {"type": "bug", "title": "legacy", "appVersion": "4.9.3",
                                       "androidVersion": "", "deviceModel": ""}, auth=False)
        self.assertEqual("", self.rows()[0]["app_version"])
        self.assertEqual("", self.exported(self.data)[0]["app_version"])

    def test_registration_notification_contains_only_event(self):
        code = self.portal.create_invite_codes(1)[0]["code"]
        with patch.object(self.portal, "REGISTRATION_ENABLED", True), \
                patch.object(self.portal, "create_navidrome_user", return_value=(True, 200, "ok")), \
                patch.object(self.portal, "send_webhook_text_async") as send:
            self.request("/api/register", {"username": "testuser", "password": "dummy123",
                                           "inviteCode": code}, auth=False)
            send.assert_called_once_with("StarChord 新用户注册", "[StarChord · 新用户注册]")

    def test_snapshot_while_writing_restore_content_and_hashes(self):
        self.submit()
        code = self.portal.create_invite_codes(1)[0]["code"]
        (self.data / ".admin_token").write_text("test-token")
        (self.data / "downloads" / "test.apk").write_bytes(b"test apk")
        sha = hashlib.sha256(b"test apk").hexdigest()
        (self.data / "app_release.json").write_text(json.dumps({
            "versionCode": 1, "versionName": "1", "sha256": sha,
            "downloadUrl": "https://portal.example/downloads/test.apk",
        }))
        backup = self.root / "backup"
        restored = self.root / "restored"
        self.portal.export_jobs.join()
        with closing(sqlite3.connect(self.db)) as writer:
            writer.execute("PRAGMA journal_mode=WAL")
            writer.execute("UPDATE feedback SET title='已提交'")
            writer.commit()
            writer.execute("UPDATE feedback SET title='进行中'")
            manifest = snapshot(self.data, backup, require_release=True)
            writer.commit()
        self.assertEqual("进行中", self.rows()[0]["title"])
        self.assertEqual({"feedback": 1, "invite_codes": 1}, manifest["counts"])
        self.assertEqual(sha, manifest["sha256"]["downloads/test.apk"])
        self.assertEqual(manifest, snapshot(backup, restored, restore=True))
        for name, checksum in manifest["sha256"].items():
            self.assertEqual(checksum, hashlib.sha256((restored / name).read_bytes()).hexdigest())
        for folder in (backup, restored):
            self.assertFalse((folder / ".admin_token").exists())
        with closing(sqlite3.connect(restored / "feedback.db")) as conn:
            self.assertEqual((code,), conn.execute("SELECT code FROM invite_codes").fetchone())
            self.assertEqual(("已提交", "私密"), conn.execute("SELECT title, contact FROM feedback").fetchone())
        exported = self.exported(restored)
        self.assertEqual("已提交", exported[0]["title"])
        self.assertNotIn("client_ip", exported[0])
        with patch.object(self.portal, "DB_PATH", str(restored / "feedback.db")):
            self.portal.init_db()
            self.request("/admin/feedback?format=json", auth=False, status=401)
            self.assertEqual("已提交", self.rows()[0]["title"])
        (backup / "downloads" / "test.apk").write_bytes(b"changed")
        with self.assertRaises(ValueError):
            snapshot(backup, self.root / "bad", restore=True)
        self.assertFalse((self.root / "bad").exists())

    def test_snapshot_rejects_missing_manifest_and_incorrect_counts(self):
        backup = self.root / "backup"
        target = self.root / "restored"
        manifest = snapshot(self.data, backup)
        path = backup / "manifest.json"
        manifest["counts"]["feedback"] += 1
        path.write_text(json.dumps(manifest))
        with self.assertRaises(ValueError):
            snapshot(backup, target, restore=True)
        path.unlink()
        with self.assertRaises(ValueError):
            snapshot(backup, target, restore=True)
        self.assertFalse(target.exists())

    def test_snapshot_missing_files_and_existing_target(self):
        target = self.root / "backup"
        with self.assertRaises(ValueError):
            snapshot(self.data, target, require_release=True)
        release = self.data / "app_release.json"
        release.write_text(json.dumps({"versionCode": 1, "versionName": "1",
                                       "downloadUrl": "/downloads/missing.apk", "sha256": "0" * 64}))
        with self.assertRaises(ValueError):
            snapshot(self.data, target)
        self.assertFalse(target.exists())
        release.unlink()
        snapshot(self.data, target)
        with self.assertRaises(ValueError):
            snapshot(target, self.data, restore=True)
        (target / "feedback.db").unlink()
        with self.assertRaises(ValueError):
            snapshot(target, self.root / "missing", restore=True)
        self.assertFalse((target / "feedback.db").exists())


if __name__ == "__main__":
    unittest.main()
