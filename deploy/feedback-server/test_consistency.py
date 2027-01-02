import sqlite3
import subprocess
import sys
import uuid
from concurrent.futures import ThreadPoolExecutor
from email.message import Message
from pathlib import Path
from unittest.mock import patch

import test_registration
from test_feedback import PortalCase


class RegistrationReceiptTest(test_registration.RegistrationCase):
    upstream = test_registration.AuthorizationTest.upstream

    def setUp(self):
        super().setUp()
        self.catalog = self.targets = [{"id": 3, "defaultNewUsers": True}]
        self.user = {"userName": "sample", "id": "new-uid", "isAdmin": False}
        self.endpoint = "/api/user/new-uid"
        self.overrides, self.calls = {}, []
        mock = patch.object(self.portal, "_navidrome_json_request", side_effect=self.upstream)
        mock.start()
        self.addCleanup(mock.stop)
        self.payload = {"username": "sample", "password": self.secret, "inviteCode": self.invite["code"],
                        "requestId": str(uuid.uuid4())}

    def test_replay_after_restart_is_one_creation_debit_and_event(self):
        with patch.object(self.portal, "send_webhook_text_async") as notify:
            response = self.request("/api/register", self.payload, auth=False)
            self.portal.init_db()
            self.assertEqual(response, self.request("/api/register", self.payload, auth=False))
            self.assertEqual(1, notify.call_count)
        self.request("/api/register", dict(self.payload, username="other"), auth=False, status=409)
        self.assertEqual(1, sum(path == "/api/user" for _, path, _ in self.calls))
        self.assertEqual(1, self.used())
        self.assertNotIn(self.secret.encode(), self.db.read_bytes())

    def test_unknown_result_is_held_even_after_restart_and_replay(self):
        self.overrides["PUT", self.endpoint] = TimeoutError()
        self.request("/api/register", self.payload, status=503, auth=False)
        self.portal.init_db()
        self.request("/api/register", self.payload, status=503, auth=False)
        self.assertEqual(1, sum(path == "/api/user" for _, path, _ in self.calls))
        self.assertEqual(0, self.used())
        self.overrides["GET", "/api/user"] = (200, [dict(self.user, libraries=self.targets)], None)
        with patch.object(self.portal, "REGISTRATION_ENABLED", False):
            self.portal.reconcile_registration("sample", active=True)
        self.assertTrue(self.request("/api/register", self.payload, auth=False)["ok"])
        self.assertEqual(1, self.used())
        self.assertEqual([], self.pending())

    def test_existing_pending_row_migration_is_repeatable_and_preserves_uid(self):
        with self.portal.database() as db:
            db.execute("DROP TABLE registration_pending")
            db.execute("""CREATE TABLE registration_pending(username TEXT PRIMARY KEY COLLATE NOCASE,
                       invite_id INTEGER UNIQUE, user_id TEXT, library_ids TEXT, stage TEXT, created_at TEXT)""")
            db.execute("INSERT INTO registration_pending VALUES('sample', ?, 'user', '[3]', 'activating', 'old')",
                       (self.invite["id"],))
        self.portal.init_db()
        pending = self.portal.pending_registrations()
        self.portal.init_db()
        self.assertEqual(pending, self.portal.pending_registrations())
        self.assertTrue(pending[0]["request_id"])
        self.assertEqual([("sample", "user", "activating")], self.pending())
        self.assertEqual("pending", self.portal.list_invite_codes()[0]["state"])
        self.assertEqual(0, self.used())

    def test_late_settlement_cannot_release_next_application_for_same_name(self):
        old, new = str(uuid.uuid4()), str(uuid.uuid4())
        self.assertTrue(self.portal.begin_registration("sample", self.invite["id"], [3], old))
        self.portal.finish_registration("sample", activated=False, request_id=old)
        self.assertTrue(self.portal.begin_registration("sample", self.invite["id"], [3], new))
        with self.assertRaises(sqlite3.IntegrityError):
            self.portal.finish_registration("sample", activated=False, request_id=old)
        with self.assertRaises(sqlite3.IntegrityError):
            self.portal.registration_stage("sample", "uid", "authorizing", old)
        self.assertEqual([("sample", "", "creating")], self.pending())

    def test_independent_processes_cannot_both_settle_after_restart(self):
        request = self.payload["requestId"]
        self.assertTrue(self.portal.begin_registration("sample", self.invite["id"], [3], request))
        self.portal.registration_stage("sample", "uid", "authorizing", request)
        self.portal.registration_stage("sample", "uid", "activating", request)
        script = """
import os, sqlite3, sys
sys.path.insert(0, sys.argv[1])
os.environ.update(ADMIN_TOKEN_FILE='', PUBLISH_TOKEN_FILE='', WEBHOOK_URL_FILE='',
                  FEEDBACK_DATA_DIR=sys.argv[2], WEBHOOK_URL='')
import feedback_server as service
try:
    service.finish_registration('sample', activated=True, request_id=sys.argv[3])
except sqlite3.IntegrityError:
    sys.exit(3)
"""
        def settle(_):
            return subprocess.run([sys.executable, "-B", "-c", script, str(Path(__file__).resolve().parent),
                                   str(self.data), request], timeout=12, cwd=self.root).returncode
        with ThreadPoolExecutor(max_workers=2) as pool:
            self.assertEqual([0, 3], sorted(pool.map(settle, range(2))))
        self.assertEqual(1, self.used())
        self.assertEqual([], self.pending())

    def test_indexed_case_lookup_and_ambiguous_legacy_codes(self):
        code = self.invite["code"]
        self.assertTrue(self.portal.check_invite_code(code.lower())[0])
        with self.portal.database() as db:
            plan = db.execute("EXPLAIN QUERY PLAN " + self.portal.INVITE_LOOKUP, (code,)).fetchall()
            self.assertTrue(any("SEARCH i" in r[-1] and "invite_code_nocase" in r[-1] for r in plan), plan)
            db.execute("DROP INDEX invite_code_nocase")
            db.execute("INSERT INTO invite_codes(code, created_at) VALUES (?, 'old')", (code.lower(),))
        self.portal.init_db()
        self.assertFalse(self.portal.check_invite_code(code)[0])
        self.assertEqual(2, len(self.portal.list_invite_codes()))


class ExportTest(PortalCase):
    def setUp(self):
        super().setUp()
        self.payload = dict(type="bug", title="case", detail="details", requestId=str(uuid.uuid4()))

    def test_export_failure_keeps_committed_row_and_retry_id(self):
        with patch.object(self.portal, "JSONL_PATH", str(self.data / "absent" / "feedback.jsonl")), \
                patch.object(self.portal, "send_webhook_text_async") as notify:
            original = self.request("/api/feedback", self.payload, auth=False)
            self.portal.export_jobs.join()
            result = self.request("/admin/feedback?format=json")
            self.assertEqual(1, result["count"])
            self.assertGreater(result["exportLag"], 0)
            self.portal.init_db()
            self.assertEqual(original, self.request("/api/feedback", self.payload, auth=False))
            self.assertEqual(1, notify.call_count)
        self.portal.rebuild_jsonl()
        self.assertEqual(0, self.request("/admin/feedback?format=json")["exportLag"])
        self.assertEqual([original["id"]], [r["id"] for r in self.exported(self.data)])

    def test_changed_payload_and_deleted_id_never_recreate_feedback(self):
        first = self.request("/api/feedback", self.payload, auth=False)
        self.request("/api/feedback", dict(self.payload, title="different"), status=409, auth=False)
        self.assertEqual(1, len(self.rows()))
        self.request("/admin/feedback/delete", {"id": first["id"]})
        self.request("/api/feedback", self.payload, status=409, auth=False)
        self.assertEqual([], self.rows())

    def test_two_submissions_with_same_id_insert_once(self):
        def attempt(_):
            return self.request("/api/feedback", self.payload, auth=False)["id"]
        with ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(attempt, range(2)))
        self.assertEqual(1, len(set(results)))
        self.assertEqual(1, len(self.rows()))

    def test_invalid_request_ids_do_not_mutate(self):
        for value in ("", "invalid", [], None):
            self.request("/api/feedback", dict(self.payload, requestId=value), status=400, auth=False)
        self.assertEqual([], self.rows())

    def test_exporter_rejects_stale_snapshot_and_preserves_old_file(self):
        self.submit()
        self.portal.export_jobs.join()
        original = self.jsonl.read_bytes()
        write_export = self.portal.write_export
        def delayed(*args):
            write_export(*args)
            with self.portal.database() as db:
                db.execute("UPDATE feedback SET status='done'")
                self.portal.mark_export_dirty(db)
        with patch.object(self.portal, "write_export", side_effect=delayed):
            self.assertFalse(self.portal.rebuild_jsonl())
        self.assertEqual(original, self.jsonl.read_bytes())
        self.assertTrue(self.portal.rebuild_jsonl())
        self.assertEqual("done", self.exported(self.data)[0]["status"])


class ClientAddressTest(PortalCase):
    def client_ip(self, mode, peer, *headers):
        handler = object.__new__(self.portal.FeedbackHandler)
        handler.client_address = (peer, 12345)
        handler.headers = Message()
        for k, v in headers:
            handler.headers[k] = v
        with patch.object(self.portal, "PROXY_MODE", mode):
            return handler._client_ip()

    def test_proxy_mode_and_peer_must_match(self):
        xff = ("X-Forwarded-For", "192.0.2.41")
        cf = ("CF-Connecting-IP", "192.0.2.42")
        peer = "127.0.0.1"
        self.assertEqual("192.0.2.41", self.client_ip("caddy", peer, xff, cf))
        self.assertEqual("192.0.2.42", self.client_ip("cloudflared", peer, xff, cf))
        self.assertEqual(peer, self.client_ip("direct", peer, xff, cf))
        self.assertEqual("192.0.2.2", self.client_ip("caddy", "192.0.2.2", xff, cf))
        self.assertEqual(peer, self.client_ip("caddy", peer, xff, xff))
        self.assertEqual(peer, self.client_ip("caddy", peer, (xff[0], "192.0.2.3, 192.0.2.4")))
        self.assertEqual("192.0.2.41", self.client_ip("caddy", peer, (xff[0], "::ffff:192.0.2.41")))

    def test_bucket_capacity_expiry_and_window(self):
        buckets = {}
        def accept(key):
            return self.portal._check_bucket_rate_limit(buckets, key, 2, 10)
        with patch.object(self.portal, "MAX_RATE_BUCKETS", 2), patch.object(self.portal.time, "monotonic") as now:
            now.return_value = 0
            self.assertTrue(accept("first"))
            self.assertTrue(accept("second"))
            self.assertFalse(accept("third"))
            now.return_value = 4
            self.assertTrue(accept("first"))
            self.assertFalse(accept("first"))
            now.return_value = 10
            self.assertTrue(accept("third"))
            self.assertNotIn("second", buckets)
            self.assertTrue(accept("first"))
            self.assertFalse(accept("first"))
            now.return_value = 20
            self.assertTrue(accept("next"))
            self.assertEqual(["next"], list(buckets))
