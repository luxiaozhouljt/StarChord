"""Test the installer functions on synthetic files. No root, daemon or network required."""
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parent
RELAY = (ROOT / "vps-oneclick.sh").read_text(encoding="utf-8")
PORTAL = (ROOT / "vps-https-feedback-setup.sh").read_text(encoding="utf-8")
COMPOSE = (ROOT / "docker-compose.yml").read_text(encoding="utf-8")
BASH = shutil.which("bash") if os.name != "nt" else next(
    (str(p) for p in (Path("C:/PortableGit/bin/bash.exe"), Path("C:/Program Files/Git/bin/bash.exe"))
     if p.is_file()), None
)


class InstallerContracts(unittest.TestCase):
    def test_packaged_sources_match_both_pins(self):
        for name, path in (("PORTAL", "feedback-server/feedback_server.py"), ("HELPERS", "vps-oneclick.sh")):
            digest = hashlib.sha256((ROOT / path).read_bytes().replace(b"\r\n", b"\n")).hexdigest()
            self.assertIn(f'{name}_SHA256="{digest}"', PORTAL)
        self.assertLess(PORTAL.index("sha256sum -c -"), PORTAL.index('source "$stage/installer"'))
        self.assertLess(PORTAL.index('echo "$PORTAL_SHA256'), PORTAL.index("runpy.run_path"))
        self.assertLess(RELAY.index("sha256sum -c -"), RELAY.index("tar -xzf"))
        self.assertIn('cat > "$stage/service"', RELAY)
        for script in RELAY, PORTAL:
            self.assertLess(script.index('systemctl restart "$SERVICE.service"\n'), script.rindex("finish_install"))

    def test_compose_pins_health_gate_and_logs(self):
        self.assertEqual(2, len(re.findall(r"image: [^@\s]+:v?\d+\.\d+\.\d+@sha256:[0-9a-f]{64}$", COMPOSE, re.M)))
        self.assertEqual(2, COMPOSE.count("healthcheck:"))
        self.assertIn("condition: service_healthy", COMPOSE)
        self.assertIn("network_mode: service:navidrome", COMPOSE)
        self.assertIn('127.0.0.1:4533:4533', COMPOSE)
        self.assertLess(COMPOSE.index('firstTime'), COMPOSE.index("exec /usr/bin/frpc"))
        self.assertIn('max-size: "10m"', COMPOSE)
        self.assertIn('max-file: "3"', COMPOSE)
        self.assertIn("logging: *bounded-logs", COMPOSE)

    def test_readiness_waits_then_fails_closed(self):
        from unittest.mock import patch
        probe = PORTAL.split("<<'PY'\n", 1)[1].split("\nPY\n", 1)[0]
        self.assertLess(PORTAL.index(probe), PORTAL.rindex("finish_install"))
        with patch("http.client.HTTPConnection") as http, patch("time.sleep"), patch("sys.argv", ["-", "4534"]):
            http().getresponse().status = 503
            with self.assertRaises(SystemExit):
                exec(probe, {})
            self.assertGreater(http().request.call_count, 3)
            http().getresponse().status = 200
            exec(probe, {})
            http.assert_called_with("127.0.0.1", 4534, timeout=2)
            http().request.assert_called_with("GET", "/ready")


@unittest.skipUnless(BASH, "requires Bash with coreutils")
class IsolatedInstallation(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.main = self.root / "Caddyfile"
        self.site = self.root / "starchord.caddy"
        self.calls = self.root / "calls"
        self.unit = self.root / "test.service"
        self.unit.write_bytes(b"existing unit\n")
        (self.root / "feedback.db").write_bytes(b"feedback")
        (self.root / "admin.token").write_bytes(b"fixture")
        (self.root / "feedback_server.py").write_bytes(b"previous")

    def shell(self, script, success=True):
        # Execute only function definitions and the selected fixture. Never run an installer.
        helpers = RELAY.split("# END shared install helpers", 1)[0]
        self.assertNotIn("curl ", helpers)
        result = subprocess.run([BASH, "--noprofile", "--norc", "-s"], cwd=self.root,
                                input=helpers + "\n" + script, text=True, encoding="utf-8",
                                capture_output=True, timeout=30)
        self.assertEqual(success, result.returncode == 0, result.stderr + result.stdout)
        return result

    def install(self, portal=False, failure=""):
        source = PORTAL if portal else RELAY
        templates = (PORTAL.split("# BEGIN previous portal templates", 1)[1].split("# END previous portal templates", 1)[0]
                     if portal else 'cp "$stage/Caddyfile" "$stage/legacy-site"')
        site = source.split('cat > "$stage/Caddyfile" <<EOF\n', 1)[1].split("\nEOF", 1)[0]
        self.shell(
            'SERVICE=' + ("starchord-feedback" if portal else "xingxian-frps") + '\n'
            'failure=' + failure + '\n' + r"""
DOMAIN=music.example.com
MUSIC_PORT=4533
FEEDBACK_PORT=4534
NAVIDROME_UPSTREAM=127.0.0.1:4533
CADDYFILE="$PWD/Caddyfile"
UNIT="$PWD/test.service"
stage="$(mktemp -d "$PWD/stage.XXXXXX")"
# Git Bash 的临时目录没有 POSIX owner/mode，测试中仅模拟这三条属性操作。
if [[ "$OSTYPE" == msys* || "$OSTYPE" == cygwin* ]]; then
  install() { command cp -- "${@: -2}"; }
  cp() { command cp -- "${@: -2}"; }
  mkdir() { command mkdir -- "${!#}"; }
fi
systemctl() {
  echo "$*" >> calls
  if [[ "$1" == reload && "$failure" == reload && ! -e once ]]; then
    touch once
    return 1
  fi
}
caddy() {
  [[ "$failure" != validate || "${!#}" != "$CADDYFILE" ]]
}
cat > "$stage/Caddyfile" <<EOF
""" + site + r"""
EOF
printf '%s {\n    reverse_proxy %s\n}\n' "$DOMAIN" "$NAVIDROME_UPSTREAM" > "$stage/relay"
""" + templates + r"""
prepare_site
begin_install "$PWD/feedback_server.py" "$PWD/admin.token" "$PWD/publish.token"
touch "$stage/restarting"
printf changed > "$UNIT"
printf changed > feedback_server.py
printf changed > admin.token
printf changed > publish.token
if [[ "$failure" == readiness ]]; then exit 1; fi
finish_install
""", success=not failure)

    def test_existing_site_is_kept_with_one_import_after_two_runs(self):
        original = b"other.example.com {\n    respond 200\n}\n"
        self.main.write_bytes(original)
        self.install()
        first = self.main.read_bytes()
        self.install()
        self.assertEqual(first, self.main.read_bytes())
        self.assertTrue(first.startswith(original))
        self.assertEqual(1, first.count(b"import "))
        self.assertIn(b"music.example.com {", self.site.read_bytes())

    def test_legacy_relay_to_portal_and_no_downgrade(self):
        self.main.write_bytes(b"# StarChord relay\nmusic.example.com {\n    reverse_proxy 127.0.0.1:4533\n}\n")
        self.install(portal=True)
        site = self.site.read_bytes()
        self.assertIn(b"handle /api/app/*", site)
        self.assertIn(b"handle /admin/*", site)
        self.install(portal=True)
        self.install()
        self.assertEqual(site, self.site.read_bytes())
        self.assertEqual(1, self.main.read_bytes().count(b"import "))

    def test_upgrades_previous_registration_route(self):
        self.install(portal=True)
        content = self.site.read_bytes()
        matcher = b"@registration path /api/register /api/register/account\n    handle @registration {"
        self.assertIn(matcher, content)
        self.site.write_bytes(content.replace(matcher, b"handle /api/register {"))
        self.install(portal=True)
        self.assertEqual(content, self.site.read_bytes())

    def test_manual_same_domain_is_untouched(self):
        original = b"music.example.com {\n    respond 200\n}\n"
        self.main.write_bytes(original)
        self.install(portal=True, failure="custom")
        self.assertEqual(original, self.main.read_bytes())
        self.assertFalse(self.site.exists())
        self.assertFalse(self.calls.exists())

    def test_edited_fragment_is_untouched(self):
        self.install()
        self.site.write_bytes(b"manual edits")
        self.install(failure="custom")
        self.assertEqual(b"manual edits", self.site.read_bytes())

    def test_validation_and_readiness_failures_restore_original(self):
        for failure in ("validate", "readiness", "reload"):
            with self.subTest(failure=failure):
                previous = b"another.example.com {\n    respond 200\n}\n"
                self.main.write_bytes(previous)
                self.install(portal=True, failure=failure)
                self.assertEqual(previous, self.main.read_bytes())
                self.assertFalse(self.site.exists())
                self.assertEqual(b"existing unit\n", self.unit.read_bytes())
                self.assertEqual(b"feedback", (self.root / "feedback.db").read_bytes())
                self.assertEqual(b"previous", (self.root / "feedback_server.py").read_bytes())
                self.assertEqual(b"fixture", (self.root / "admin.token").read_bytes())
                self.assertFalse((self.root / "publish.token").exists())
                if failure != "validate":
                    self.assertIn(b"restart starchord-feedback.service", self.calls.read_bytes())
        self.assertEqual(2, self.calls.read_bytes().count(b"reload caddy"))


if __name__ == "__main__":
    unittest.main()
