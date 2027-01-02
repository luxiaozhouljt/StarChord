"""Regression checks for the test, signing and publication job boundaries."""
import re
import unittest
from pathlib import Path

import check_apk


ROOT = Path(__file__).resolve().parents[2]
WORKFLOW = (ROOT / ".github/workflows/build-android.yml").read_text(encoding="utf-8")
PARTS = re.split(r"^  ([a-z][a-z-]+):\n", WORKFLOW.split("\njobs:\n", 1)[1], flags=re.M)
JOBS = dict(zip(PARTS[1::2], PARTS[2::2]))


class ReleaseWorkflowTest(unittest.TestCase):
    def test_portal_runs_on_minimum_and_runner_python_with_the_same_fixture(self):
        build = JOBS["test-lint-and-build"]
        self.assertIn("python-version: '3.10'", build)
        self.assertIn("update-environment: false", build)
        self.assertIn('"$PYTHON310" -m compileall -q deploy/feedback-server', build)
        self.assertRegex(build, r"uses: actions/setup-python@[0-9a-f]{40}")
        self.assertIn("PYTHON310: ${{ steps.py310.outputs.python-path }}", build)
        for python in ("python3", '"$PYTHON310"'):
            self.assertIn(f'ND_TEST_BINARY="$FIXTURE/navidrome" {python} -B '
                          '.github/scripts/check_tests.py portal --no-skips', build)

    def test_read_only_checks_include_tools_and_never_receive_release_secrets(self):
        build = JOBS["test-lint-and-build"]
        self.assertIn("permissions:\n  contents: read", WORKFLOW.split("jobs:", 1)[0])
        self.assertNotIn("secrets.", build)
        self.assertNotRegex(build, r"(?m)^\s*environment\s*:")
        for suite in ("ci", "portal", "publish", "jvm", "tools"):
            self.assertIn("check_tests.py " + suite, build)
        self.assertIn("--require-hashes --only-binary=:all:", build)
        self.assertIn("tools/requirements-handbook.txt", build)
        for suite in ("ci", "publish", "installer", "tools"):
            self.assertIn(f"check_tests.py {suite} --no-skips", build)
        self.assertIn("name: StarChord-Handbook", build)
        self.assertIn(":core-music:test --rerun :app:testDebugUnitTest --rerun", build)
        self.assertIn("name: StarChord-Unsigned-APK", build)
        self.assertIn("name: StarChord-Debug-APK", build)
        for kind in ("debug", "unsigned", "store"):
            self.assertIn(f"check_apk.py {kind} ", build)
        self.assertIn(":app:bundleStore", build)
        self.assertIn("check_bundle.py app/build/outputs/bundle/store/app-store.aab", build)
        self.assertIn(":app:lintStore", build)
        self.assertNotIn("name: StarChord-Release-APK", build)

    def test_public_links_are_built_then_verified_in_the_store_artifact(self):
        job = JOBS["test-lint-and-build"]
        for variable in ("STARCHORD_PRIVACY_POLICY_URL", "STARCHORD_ACCOUNT_DELETION_URL"):
            self.assertEqual(2, job.count("vars." + variable))
        self.assertIn("--require-public-links", job)
        self.assertIn('"${STORE_CHECKS[@]}"', job)
        self.assertEqual(4, job.count("--build-config"))
        self.assertIn("StarChord-Store-Test-Only-Unsigned-AAB", job)
        self.assertIn("publicLinksChecked", job)

    def test_release_key_used_only_to_sign_and_no_debug_fallback(self):
        sign = JOBS["sign-release"]
        self.assertIn("needs: test-lint-and-build", sign)
        self.assertIn("github.event_name != 'pull_request'", sign)
        self.assertIn("startsWith(github.ref, 'refs/tags/v')", sign)
        self.assertIn("github.event_name == 'workflow_dispatch' && inputs.publish_update && github.ref == 'refs/heads/main'", sign)
        self.assertIn("environment: android-signing", sign)
        for forbidden in ("actions/checkout", "gradlew", "$GITHUB_ENV", "keytool", "SIGNING_STORE_PASSWORD"):
            self.assertNotIn(forbidden, sign)
        key_step = sign.split("- name: Sign with", 1)[1].split("- name:", 1)[0]
        for field in ("KEYSTORE_BASE64", "KEYSTORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD"):
            self.assertEqual(1, WORKFLOW.count("secrets." + field))
            self.assertIn("secrets." + field, key_step)
            self.assertIn('-z "$' + field + '"', key_step)
        self.assertIn("--ks-pass env:KEYSTORE_PASSWORD --key-pass env:KEY_PASSWORD", key_step)
        self.assertIn("outputs.candidate_sha256", sign)
        self.assertIn("name: StarChord-Unsigned-APK", sign)
        self.assertNotIn("name: StarChord-Debug-APK", sign)
        self.assertIn(f'EXPECTED_CERT="{check_apk.RELEASE_CERT}"', sign)
        for field in ("Number of signers: 1", "Verified using v2 ", "Verified using v3 "):
            self.assertIn(field, sign)
        self.assertLess(sign.index('if [[ "$ACTUAL_CERT" != "$EXPECTED_CERT" ]]'),
                        sign.index("name: StarChord-Release-APK"))

    def test_tag_release_and_manual_portal_keep_separate_permissions_and_same_digest(self):
        github = JOBS["github-release"]
        portal = JOBS["publish-update"]
        self.assertEqual(1, WORKFLOW.count("contents: write"))
        self.assertIn("contents: write", github)
        self.assertIn("if: startsWith(github.ref, 'refs/tags/v')", github)
        self.assertIn("gh release create", github)
        self.assertNotIn("--clobber", github)
        self.assertNotIn("gh release upload", github)
        self.assertIn("gh release download", github)
        self.assertIn('cmp "$APK"', github)
        self.assertIn('cmp "$APK.sha256"', github)
        self.assertIn("environment: portal-release", portal)
        self.assertIn("!cancelled() && needs.sign-release.result == 'success'", portal)
        self.assertIn("needs.github-release.result == 'success'", portal)
        self.assertIn("needs.github-release.result == 'skipped' && github.ref == 'refs/heads/main'", portal)
        self.assertIn("needs.test-lint-and-build.outputs.portal_sha256 != ''", portal)
        self.assertIn("vars.STARCHORD_GITHUB_ONLY != 'true'", JOBS["test-lint-and-build"])
        for name in ("PORTAL_PUBLISH_TOKEN", "R2_SECRET_ACCESS_KEY"):
            self.assertIn("secrets." + name, portal)
            self.assertEqual(1, WORKFLOW.count("secrets." + name))
        for job in (github, portal):
            self.assertIn("name: StarChord-Release-APK", job)
            self.assertIn("needs.sign-release.outputs.apk_sha256", job)
            self.assertNotIn("StarChord-Unsigned-APK", job)
            self.assertNotIn("StarChord-Debug-APK", job)

    def test_actions_and_gradle_distribution_are_pinned(self):
        actions = re.findall(r"uses:\s+(\S+)", WORKFLOW)
        self.assertTrue(actions)
        for action in actions:
            self.assertRegex(action, r"@[a-f0-9]{40}$")
        self.assertEqual(WORKFLOW.count("uses: actions/checkout@"), WORKFLOW.count("persist-credentials: false"))
        properties = (ROOT / "gradle/wrapper/gradle-wrapper.properties").read_text(encoding="utf-8")
        self.assertRegex(properties, r"(?m)^distributionSha256Sum=[a-f0-9]{64}$")

    def test_signer_version_and_live_portal_fixture_are_pinned(self):
        sign = JOBS["sign-release"]
        self.assertNotIn("sort -V", sign)
        self.assertIn('sdkmanager "build-tools;37.0.0"', sign)
        self.assertEqual(2, sign.count("/build-tools/37.0.0/apksigner"))
        build = JOBS["test-lint-and-build"]
        self.assertIn("navidrome_0.66.0_linux_amd64.tar.gz", build)
        self.assertRegex(build, r"[a-f0-9]{64}  navidrome.tar.gz")
        self.assertLess(build.index("sha256sum --check"), build.index("tar -xzf"))
        self.assertIn("check_tests.py portal --no-skips", build)


class SigningCheckTest(unittest.TestCase):
    workflow = (ROOT / ".github/workflows/verify-android-signing.yml").read_text(encoding="utf-8")

    def test_manual_main_only_with_no_publish_or_external_actions(self):
        header, jobs = self.workflow.split("\njobs:\n", 1)
        self.assertEqual("workflow_dispatch:", header.split("\non:\n")[1].split("\n\n")[0].strip())
        self.assertIn("permissions: {}", header)
        self.assertEqual(["verify-signing"], re.findall(r"^  ([\w-]+):$", jobs, re.M))
        self.assertIn("if: github.event_name == 'workflow_dispatch' && github.ref == 'refs/heads/main'", jobs)
        for forbidden in ("uses:", "permissions:", "portal-release", "publish_update", "gh release",
                          "upload-artifact", "gradlew", "curl ", "wget ", "GITHUB_TOKEN"):
            self.assertNotIn(forbidden, jobs)

    def test_signs_only_the_fixed_probe_and_matches_the_release_pin(self):
        self.assertIn("environment: android-signing", self.workflow)
        self.assertNotIn("sort -V", self.workflow)
        self.assertIn("/build-tools/37.0.0/apksigner", self.workflow)
        prepare, sign, verify = self.workflow.split("      - name: ")[1:]
        self.assertIn('android:hasCode="false" android:testOnly="true"', prepare)
        self.assertNotIn("secrets.", prepare + verify)
        self.assertCountEqual(re.findall(r"secrets\.(\w+)", sign),
                              ["KEYSTORE_BASE64", "KEYSTORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD"])
        self.assertIn("--ks-pass env:KEYSTORE_PASSWORD --key-pass env:KEY_PASSWORD", sign)
        self.assertIn("--out signed-probe.apk probe.apk", sign)
        self.assertIn('trap \'rm -f -- "$key"\' EXIT', sign)
        pin = re.search(r'EXPECTED_CERT="[a-f0-9]{64}"', JOBS["sign-release"]).group()
        self.assertIn(pin, verify)
        self.assertIn("verify --verbose --print-certs signed-probe.apk", verify)
        self.assertIn("Number of signers: 1", verify)
        self.assertLess(verify.index('if [[ "$actual" != "$EXPECTED_CERT" ]]'), verify.index("SIGNING_CERT_MATCH_OK"))
