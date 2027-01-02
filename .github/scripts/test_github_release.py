import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import textwrap
import unittest

from test_release_workflow import JOBS


def bash_path():
    if os.name == "nt":
        git = Path(shutil.which("git.exe") or "git.exe").resolve()
        return git.parents[1] / "bin/bash.exe"
    return Path("/bin/bash")


SCRIPT = textwrap.dedent(JOBS["github-release"].split("        run: |\n", 1)[1])
FIXTURE = r"""
set -euo pipefail
export RUNNER_TEMP="$PWD"
gh() {
  echo "$1 $2" >> steps
  case "$1 $2" in
    "api --paginate")
      [[ "$MODE" != "api-failed" ]] || return 1
      echo v1.2.2
      if [[ "$MODE" != "new" ]]; then echo v1.2.3; fi
      ;;
    "release create")
      [[ "$MODE" == "new" ]] || return 1
      cp dist/* published/
      ;;
    "release view")
      [[ "$MODE" != "api-failed" ]] || return 1
      if [[ "$MODE" == "draft" ]]; then echo false; else echo true; fi
      ;;
    "release download")
      while [[ "$1" != "--dir" ]]; do shift; done
      cp published/* "$2/"
      ;;
    *) return 3 ;;
  esac
}
"""


class GithubReleaseTest(unittest.TestCase):
    def simulate(self, mode, *, expected_success):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for folder in ("releases", "dist", "published"):
                (root / folder).mkdir()
            (root / "releases/v1.2.3.md").write_text("fixture", "utf-8")
            digest = hashlib.sha256(b"new").hexdigest()
            name = "StarChord-1.2.3-release.apk"
            for folder in ("dist", "published"):
                if mode == "new" and folder == "published":
                    continue
                base = root / folder
                modified = mode == "different" and folder == "published"
                (base / name).write_bytes(b"old" if modified else b"new")
                invalid = mode == "checksum" and folder == "published"
                (base / (name + ".sha256")).write_bytes(
                    b"invalid\n" if invalid else f"{digest}  {name}\n".encode()
                )
            env = {key: os.environ[key] for key in ["SYSTEMROOT", "PATH", "TEMP", "TMP"] if key in os.environ}
            env.update(MODE=mode, VERSION_NAME="1.2.3", GITHUB_REF_NAME="v1.2.3", EXPECTED_SHA256=digest)
            result = subprocess.run([bash_path(), "--noprofile", "--norc", "-s"], cwd=root, env=env,
                                    input=(FIXTURE + SCRIPT).encode(), capture_output=True, timeout=25)
            self.assertEqual(expected_success, result.returncode == 0, result.stderr.decode(errors="replace"))
            steps = (root / "steps").read_text("utf-8").splitlines()
            self.assertEqual(1 if mode == "new" else 0, steps.count("release create"))
            self.assertEqual(mode not in ("api-failed", "draft"), "release download" in steps)

    def test_new_release_and_identical_retry_check_published_files(self):
        for mode in ("new", "existing"):
            with self.subTest(mode=mode):
                self.simulate(mode, expected_success=True)

    def test_fails_closed_on_lookup_error_draft_or_mismatched_files(self):
        for mode in ("api-failed", "draft", "different", "checksum"):
            with self.subTest(mode=mode):
                self.simulate(mode, expected_success=False)
