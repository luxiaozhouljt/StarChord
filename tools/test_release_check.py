import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import android_env
import release_check


class ReleaseCheckTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.reports = self.root / "app/build/reports"
        self.reports.mkdir(parents=True)

    def test_release_secrets_do_not_reach_checks(self):
        secret_names = {
            "SIGNING_STORE_FILE", "SIGNING_KEY_PASSWORD", "KEY_ALIAS", "KEYSTORE_PASSWORD",
            "KEYSTORE_BASE64", "KEY_PASSWORD", "R2_SECRET_ACCESS_KEY", "PORTAL_PUBLISH_TOKEN",
            "ORG_GRADLE_PROJECT_starchord.signRelease", "GH_TOKEN", "GITHUB_TOKEN", "GITHUB_STEP_SUMMARY",
        }
        incoming = {name: "marker" for name in secret_names}
        incoming.update(ANDROID_HOME=str(self.root), PATH="path", STARCHORD_PORTAL_BASE_URL="https://example.org")
        with patch.dict(os.environ, incoming, clear=True), patch.object(android_env, "TOOLS", self.root):
            env, sdk = android_env.android_env()
            self.assertEqual(self.root.resolve(), sdk)
            self.assertEqual("https://example.org", env["STARCHORD_PORTAL_BASE_URL"])
            self.assertNotIn("marker", env.values())
            self.assertEqual("marker", os.environ["KEYSTORE_PASSWORD"])

    def test_portable_sdk_and_jdk_override_external_installation(self):
        sdk = self.root / "sdk"
        sdk.mkdir()
        java = self.root / "jdk/temurin/bin" / ("java" + android_env.EXE)
        java.parent.mkdir(parents=True)
        java.touch()
        with patch.object(android_env, "TOOLS", self.root), patch.dict(
                os.environ, {"JAVA_HOME": "old", "ANDROID_HOME": "old", "ANDROID_SDK_ROOT": "old"}):
            env, selected = android_env.android_env()
            self.assertEqual(sdk, selected)
            self.assertEqual(str(java.parents[1]), env["JAVA_HOME"])
            self.assertEqual(str(java.parent), env["PATH"].split(os.pathsep)[0])
            self.assertEqual(str(sdk), env["ANDROID_SDK_ROOT"])
            self.assertEqual(str(sdk), env["ANDROID_HOME"])

    def write_report(self, variant, body):
        (self.reports / f"lint-results-{variant}.xml").write_text(body, encoding="utf-8")

    def test_all_three_current_reports_are_required(self):
        for variant in ("debug", "release", "store"):
            with self.assertRaises(FileNotFoundError):
                release_check.lint_summary(self.root)
            self.write_report(variant, '<issues><issue id="Check" severity="Warning"/></issues>')
        self.assertEqual({"debug": ["Check"], "release": ["Check"], "store": ["Check"]},
                         release_check.lint_summary(self.root))
        with self.assertRaises(FileNotFoundError):
            release_check.lint_summary(self.root / "next")

    def test_fail_on_wrong_xml_type_missing_severity_or_error(self):
        for variant in release_check.VARIANTS:
            self.write_report(variant, "<issues/>")
        for body in ("<testsuite/>", "<issues><issue/></issues>",
                     '<issues><issue id="Bad" severity="Error"/></issues>',
                     '<issues><issue id="Bad" severity="Fatal"/></issues>'):
            self.write_report("store", body)
            with self.subTest(body=body), self.assertRaises(ValueError):
                release_check.lint_summary(self.root)
