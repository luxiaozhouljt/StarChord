"""Build and verify local candidates. This command never signs, installs or publishes."""

import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
from xml.etree import ElementTree as ET

from android_env import EXE, ROOT, TOOLS, WIN, android_env

SCRIPTS = ROOT / ".github/scripts"
sys.path.insert(0, str(SCRIPTS))
import check_apk
import check_bundle
import public_pages

ARTIFACTS = {
    "debug": "apk/debug/app-debug.apk",
    "unsigned": "apk/release/app-release-unsigned.apk",
    "store": "apk/store/app-store-unsigned.apk",
    "bundle": "bundle/store/app-store.aab",
}
VARIANTS = ("debug", "release", "store")
WRAPPER = ROOT / ("gradlew.bat" if WIN else "gradlew")
ND_SHA256 = "ff046c56bf9ecdc053e0732de3eb60145fd0186209e5a84629b6adfcf4cd8aff"


def doctor(env, sdk, offline):
    if sys.version_info < (3, 10):
        raise ValueError("Use Python 3.10 or newer")
    tools = sdk / "build-tools/37.0.0"
    required = [
        WRAPPER, sdk / "platforms/android-37.1/android.jar", tools / ("aapt" + EXE),
        tools / ("zipalign" + EXE), tools / ("apksigner.bat" if WIN else "apksigner"),
    ]
    git = Path(shutil.which("git", path=env["PATH"]) or "missing-git").resolve()
    required.append(git)
    if WIN:
        required.append(git.parents[1] / "bin/bash.exe")
    for path in required:
        if not path.is_file():
            raise ValueError(f"Missing required tool: {path}")
    java_exe = shutil.which("java", path=env["PATH"])
    if not java_exe:
        raise ValueError("Missing Java. Set JAVA_HOME to JDK 21")
    java = subprocess.check_output([java_exe, "--version"], env=env, text=True).splitlines()[0]
    if not re.match(r"^(?:openjdk|java) 21(?:\.|\s|$)", java):
        raise ValueError(f"Use JDK 21 (found {java})")
    if offline:
        check_bundle.bundletool(True)
    nd = TOOLS / "navidrome-0.66.0/navidrome.exe"
    if WIN and nd.is_file() and not env.get("ND_TEST_BINARY"):
        if hashlib.sha256(nd.read_bytes()).hexdigest() != ND_SHA256:
            raise ValueError("Unexpected portable Navidrome binary")
        env["ND_TEST_BINARY"] = str(nd)
    if env.get("ND_TEST_BINARY") and not Path(env["ND_TEST_BINARY"]).is_file():
        raise ValueError("ND_TEST_BINARY does not point to a file")
    code, version = check_apk.latest((ROOT / "releases/versions.properties").read_text("utf-8"))
    if not (ROOT / f"releases/v{version}.md").read_text("utf-8").strip():
        raise ValueError("Empty release notes")
    print(f"StarChord {version} ({code}) | {java} | Android SDK {sdk}", flush=True)
    print("Navidrome integration:", "enabled" if env.get("ND_TEST_BINARY") else "skipped (set ND_TEST_BINARY)")
    return {"java": java, "version": version, "code": code, "navidrome": bool(env.get("ND_TEST_BINARY"))}


def lint_summary(out):
    reports = {}
    for variant in VARIANTS:
        xml = ET.parse(out / f"app/build/reports/lint-results-{variant}.xml").getroot()
        issues = xml.findall("issue")
        if xml.tag != "issues" or any(not item.get("id") or not item.get("severity") for item in issues):
            raise ValueError(f"Invalid {variant} lint report")
        errors = [item.get("id") for item in issues if item.get("severity") in ("Fatal", "Error")]
        if errors:
            raise ValueError(f"{variant} lint failed: {errors}")
        reports[variant] = [item.get("id") for item in issues if item.get("severity") == "Warning"]
    return reports


def check(args, env, info):
    start = datetime.now(timezone.utc)
    out = ROOT / "build/release-check" / start.strftime("%Y%m%dT%H%M%S-%fZ")
    out.mkdir(parents=True)
    print("Evidence:", out, flush=True)
    report = {**info, "build": "unsigned", "started": start.isoformat(), "status": "FAIL"}
    python = [sys.executable, "-B"]
    outputs = out / "app/build/outputs"

    def run(name, command):
        print("Checking", name, flush=True)
        log = out / f"{name}.log"
        errors = out / f"{name}.stderr"
        with log.open("wb") as stream, errors.open("wb") as stderr:
            result = subprocess.run(command, env=env, cwd=ROOT, stdout=stream, stderr=stderr)
        text = log.read_text("utf-8", errors="replace")
        if result.returncode:
            detail = errors.read_text("utf-8", errors="replace")
            raise RuntimeError(f"{name} failed. See {log} and {errors}\n{text[-600:]}\n{detail[-1000:]}")
        return text

    try:
        report["commit"] = run("commit", ["git", "rev-parse", "HEAD"]).strip()
        report["changed"] = run("changes", ["git", "status", "--short", "-uall"]).splitlines()
        report["suites"] = []
        suites = ["ci", "portal", "publish"]
        if args.docs:
            suites.extend(("tools", "installer"))
        for name in suites:
            command = [*python, SCRIPTS / "check_tests.py", name]
            if name != "portal" or args.require_navidrome:
                command.append("--no-skips")
            result = run(name, command)
            report["suites"].extend(line for line in result.splitlines() if "executed," in line)
        gradle = [WRAPPER, "--console=plain", f"--max-workers={args.workers}", "-Pstarchord.signRelease=false",
                  "--init-script", ROOT / "tools/release-output.gradle", f"-Pstarchord.checkId={out.name}",
                  "--project-cache-dir", out / "gradle-cache", "--no-daemon", "-Pkotlin.compiler.execution.strategy=in-process"]
        if args.offline:
            gradle.append("--offline")
        run("gradle", [*gradle, ":core-music:test", "--rerun", ":app:testDebugUnitTest", "--rerun",
                       ":app:lintDebug", ":app:lintRelease", ":app:lintStore", ":app:assembleDebug",
                       ":app:assembleRelease", ":app:assembleStore", ":app:bundleStore"])
        jvm = run("jvm", [*python, SCRIPTS / "check_tests.py", "jvm", "--gradle-log", out / "gradle.log",
                          "--results-root", out])
        report["suites"].extend(jvm.splitlines())
        report["lintWarnings"] = lint_summary(out)
        report["artifacts"] = {}
        for kind, relative in ARTIFACTS.items():
            path = outputs / relative
            variant = {"unsigned": "release", "bundle": "store"}.get(kind, kind)
            config = outputs.parent / f"generated/source/buildConfig/{variant}/com/starchord/app/BuildConfig.java"
            if kind == "bundle":
                command = [*python, SCRIPTS / "check_bundle.py", path]
                if args.offline:
                    command.append("--offline")
                if args.require_public_links:
                    command.append("--require-public-links")
            else:
                command = [*python, SCRIPTS / "check_apk.py", kind, path, "--tag", "v" + info["version"]]
            item = json.loads(run(kind, [*command, "--build-config", config]))
            report["artifacts"][kind] = {**item, "file": path.relative_to(ROOT).as_posix()}
        report["status"] = "PASS"
        print("\n".join(report["suites"]))
        print("PASS", out / "summary.json")
    finally:
        report["finished"] = datetime.now(timezone.utc).isoformat()
        (out / "summary.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("doctor", "check"))
    parser.add_argument("--offline", action="store_true", help="Use cached Gradle dependencies and bundletool")
    parser.add_argument("--workers", type=int, default=2, help="Maximum parallel Gradle workers")
    parser.add_argument("--docs", action="store_true", help="Also test the handbook, licenses, release tools and installers")
    parser.add_argument("--require-navidrome", action="store_true", help="Do not skip live integration tests")
    parser.add_argument("--require-public-links", action="store_true", help="Require public privacy and account deletion pages for store submission")
    args = parser.parse_args()
    if args.workers < 1:
        parser.error("--workers must be positive")
    env, sdk = android_env()
    links = public_pages.public_links(env, required=args.require_public_links)
    info = doctor(env, sdk, args.offline)
    print("Store pages:", "configured" if links else "missing (unsigned AAB for testing only)", flush=True)
    if args.require_navidrome and not info["navidrome"]:
        parser.error("Set ND_TEST_BINARY to a verified Navidrome v0.66.0 executable")
    if args.action == "check":
        check(args, env, info)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, RuntimeError, OSError, ET.ParseError, subprocess.SubprocessError) as error:
        raise SystemExit(str(error)) from None
