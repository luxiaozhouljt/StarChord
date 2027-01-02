"""Local account contract. No external network or delivery to real mailboxes."""
import json
import os
import secrets
import time
from concurrent.futures import ThreadPoolExecutor
from unittest.mock import patch

import configure_account_mail as configure
from feedback_snapshot import snapshot
from test_registration import RegistrationCase


class AccountTest(RegistrationCase):
    def setUp(self):
        super().setUp()
        self.base = "https://music.example.invalid"
        self.email = "case@example.invalid"
        self.profile = {"id": "u1", "userName": "Alice", "name": "旧昵称", "createdAt": "2025-04-01",
                        "email": "old@example.invalid", "scrobbleFilter": "old-profile", "isAdmin": False}
        self.sent = []
        self.changes = []
        self.settings = self.root / "mail.json"
        self.settings.write_text(json.dumps({"host": "mail.invalid", "port": 465, "tls": "ssl", "user": "fixture",
                                  "password": "fixture", "from": "sender@example.invalid", "secret": secrets.token_hex(32)}))
        self.settings.chmod(0o600)
        env = patch.dict(os.environ, {"ACCOUNT_MAIL_CONFIG": str(self.settings)})
        env.start()
        self.addCleanup(env.stop)
        self.mail_sender = self.portal.send_account_mail
        config = patch.multiple(self.portal, LIBRARY_BASE_URL=self.base, _account_limits={}, _mail_limits={},
                                _mail_hour={}, _codes={}, _navidrome_json_request=self.upstream,
                                send_account_mail=lambda conf, address, kind, code: self.sent.append((address, kind, code)))
        config.start()
        self.addCleanup(config.stop)
        self.addCleanup(self.portal._mail_jobs.join)

    def upstream(self, method, path, payload=None, token=None):
        if path == "/auth/login":
            if payload["username"] == "admin":
                return 200, {"isAdmin": True, "token": "admin"}, None
            if payload["password"] != self.secret:
                return 401, {}, None
            return 200, dict(self.profile, token="user"), None
        self.assertEqual("/api/user/u1", path)
        self.assertIn(token, ("user", "admin"))
        if method == "PUT":
            self.changes.append(payload)
        return 200, dict(self.profile), token

    def post(self, action, status=200, **kwargs):
        body = {"username": "Alice", "action": action, "libraryBaseUrl": self.base, **kwargs}
        return self.request("/api/register/account", body, auth=False, status=status)

    def send(self, reset=False):
        self.post("resetCode" if reset else "bindCode", email=self.email,
                  **({} if reset else {"currentPassword": self.secret}))
        self.portal._mail_jobs.join()
        self.assertEqual(self.sent[-1][:2], (self.email, "reset" if reset else "bind"))
        return self.sent[-1][-1]

    def bind(self):
        code = self.send()
        self.post("bind", currentPassword=self.secret, email=self.email, code=code)
        return code

    def test_existing_users_and_old_portal_data_do_not_need_mail_to_change(self):
        self.settings.unlink()
        self.assertFalse(self.post("info")["mailReady"])
        self.post("bindCode", 503, email=self.email, currentPassword=self.secret)
        self.post("change", currentPassword=self.secret, newPassword="new credential")
        self.assertNotIn("createdAt", self.changes[0])
        for field in ("userName", "name", "id", "email", "scrobbleFilter", "isAdmin"):
            self.assertEqual(self.changes[0][field], self.profile[field])
        self.assertEqual(0, self.used())

    def test_profile_email_is_never_automatically_trusted(self):
        first = self.post("resetCode", email=self.profile["email"])
        second = self.post("resetCode", username="Nobody", email=self.email)
        self.portal._mail_jobs.join()
        self.assertEqual(first, second)
        self.assertEqual([], self.sent)

    def test_binding_is_verified_and_not_in_plaintext(self):
        code = self.bind()
        self.assertIn("已绑定", self.post("status", currentPassword=self.secret)["message"])
        self.post("bind", 400, currentPassword=self.secret, email=self.email, code=code)
        self.portal.init_db()
        self.assertTrue(self.portal.binding_for("alice"))
        for field in (self.email, code, self.secret):
            self.assertNotIn(field.encode(), self.db.read_bytes())

    def test_existing_password_required_and_admin_excluded(self):
        self.post("change", 403, currentPassword="incorrect", newPassword="next valid")
        self.profile["isAdmin"] = True
        self.post("bindCode", 403, currentPassword=self.secret, email=self.email)
        self.post("change", 403, currentPassword=self.secret, newPassword="next valid")
        self.assertFalse(self.changes or self.sent)

    def test_purpose_owner_address_and_expiry(self):
        code = self.send()
        self.post("reset", 400, code=code, email=self.email, newPassword="new credential")
        self.post("bind", 400, currentPassword=self.secret, code=code, email="elsewhere@example.invalid")
        self.portal._codes[("alice", "bind")] = (time.monotonic() - 1, *self.portal._codes[("alice", "bind")][1:])
        self.post("bind", 400, currentPassword=self.secret, code=code, email=self.email)
        self.assertIsNone(self.portal.binding_for("alice"))

    def test_limit_delivery_and_consume_once(self):
        self.bind()
        code = self.send(True)
        self.post("resetCode", 429, email=self.email)
        self.post("reset", email=self.email, code=code, newPassword="new credential")
        self.post("reset", 400, email=self.email, code=code, newPassword="new credential")
        self.assertEqual(len(self.changes), 1)

    def test_recycled_name_or_new_admin_cannot_inherit_reset(self):
        self.bind()
        code = self.send(True)
        self.profile["createdAt"] = "2026-01-01"
        self.post("reset", 400, email=self.email, code=code, newPassword="new credential")
        self.assertEqual([], self.changes)

    def test_change_invalidates_old_reset(self):
        self.bind()
        code = self.send(True)
        self.post("change", currentPassword=self.secret, newPassword="new credential")
        self.post("reset", 400, email=self.email, code=code, newPassword="other credential")
        self.assertEqual(len(self.changes), 1)

    def test_only_one_concurrent_confirmation_commits(self):
        self.bind()
        code = self.send(True)
        def submit(_):
            try:
                self.portal.account_request(dict(action="reset", username="Alice", libraryBaseUrl=self.base,
                    email=self.email, code=code, newPassword="new credential"), "127.0.0.1")
                return True
            except self.portal.AccountProblem:
                return False
        with ThreadPoolExecutor(max_workers=2) as pool:
            self.assertEqual(1, sum(pool.map(submit, range(2))))
        self.assertEqual(1, len(self.changes))

    def test_invalid_configuration_and_destination(self):
        self.settings.write_text("{}")
        self.assertFalse(self.post("info")["mailReady"])
        self.post("resetCode", 503, email=self.email)
        self.post("change", 409, libraryBaseUrl="https://other.invalid", newPassword="new credential")
        self.assertFalse(self.changes)

    def test_wrong_codes_are_bounded(self):
        code = self.send()
        for _ in range(5):
            self.post("bind", 400, email=self.email, currentPassword=self.secret, code="invalid")
        self.post("bind", 400, email=self.email, currentPassword=self.secret, code=code)
        self.assertIsNone(self.portal.binding_for("alice"))

    def test_configuration_helper_preserves_existing_key_and_works_with_portal(self):
        original = self.settings.read_bytes()
        with self.assertRaises(SystemExit):
            configure.create(self.settings, 1234, 1234)
        self.assertEqual(original, self.settings.read_bytes())
        responses = ["smtp.example.invalid", "", "", "from@example.invalid", ""]
        with patch("builtins.input", side_effect=responses), patch("getpass.getpass", return_value="fixture"):
            settings = configure.prompt_settings()
        self.settings.write_text(json.dumps(settings))
        self.assertEqual(settings, self.portal.mail_settings())
        self.assertEqual((465, "ssl"), (settings["port"], settings["tls"]))

    def test_snapshot_and_restore_preserve_binding(self):
        self.bind()
        backup, restored = self.root / "backup", self.root / "restored"
        manifest = snapshot(self.data, backup)
        self.assertEqual(manifest, snapshot(backup, restored, restore=True))
        expected = self.portal.binding_for("alice")
        self.assertIsNotNone(expected)
        with patch.object(self.portal, "DB_PATH", str(restored / "feedback.db")):
            self.assertEqual(expected, self.portal.binding_for("alice"))

    def test_smtp_encryption_before_login(self):
        for mode in ("starttls", "ssl"):
            settings = self.portal.mail_settings()
            settings["tls"] = mode
            with patch("smtplib.SMTP") as plain, patch("smtplib.SMTP_SSL") as secure:
                self.mail_sender(settings, self.email, "bind", "00000001")
                client = (plain if mode == "starttls" else secure).return_value
                calls = [call[0] for call in client.method_calls]
                self.assertEqual((["starttls"] if mode == "starttls" else []) + ["login", "send_message"], calls)
                self.assertEqual(self.email, client.send_message.call_args.args[0]["To"])

    def test_delivery_failure_cancels_challenge(self):
        with patch.object(self.portal, "send_account_mail", side_effect=OSError()):
            self.post("bindCode", currentPassword=self.secret, email=self.email)
            self.portal._mail_jobs.join()
            self.assertFalse(self.portal._codes)

    def test_no_password_sent_to_unsecured_remote_library(self):
        with patch.object(self.portal, "NAVIDROME_INTERNAL_URL", "http://library.invalid"):
            self.post("change", 503, currentPassword=self.secret, newPassword="new credential")
            self.assertFalse(self.changes)
