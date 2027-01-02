"""Verify StarChord in a fresh, disposable Android emulator."""

import argparse
from contextlib import contextmanager
from datetime import datetime
import hashlib
import json
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import tempfile
import time
import uuid
from zipfile import ZipFile

from catalog import catalog
from channels import channels
from compact import compact
from playlist import DISPLAY_DENSITY, DISPLAY_HEIGHT, DISPLAY_WIDTH, PACKAGE, Player
from privacy import privacy
from store import check_arm_splits, install_store, store
from upgrade import install, isolate, upgrade

ROOT = Path(__file__).resolve().parents[4]
sys.path.insert(0, str(ROOT / "tools"))
sys.path.insert(0, str(ROOT / ".github/scripts"))
from android_env import EXE, WIN, android_env
from check_apk import latest

DEFAULT_IMAGE = "system-images;android-30;google_apis;x86_64"
MATRIX = {
    "privacy-26": ("privacy", "debug"),
    "privacy-36": ("privacy", "debug"),
    "channels-36": ("channels", "debug"),
    "channels-release-36": ("channels", "release"),
    "channels-store-36": ("channels", "store"),
    "compact-36": ("compact", "debug"),
    "accounts-30": ("accounts", "debug"),
    "anonymous-30": ("anonymous", "debug"),
    "upgrade-26": ("upgrade", "release"),
    "upgrade-30": ("upgrade", "release"),
    "upgrade-36": ("upgrade", "release"),
    "upgrade-37.1": ("upgrade", "release"),
    "store-36": ("store", "store"),
    "store-37.1": ("store", "store"),
}
FLAGS = subprocess.CREATE_NO_WINDOW if WIN else 0
LOCAL = "https://127.0.0.1:18763"
BASELINE = "272889f048c6c0717d71dd5f1b3c03951734c497"


def run(*args, env=None, timeout=60, **kwargs):
    p = subprocess.run(args, cwd=ROOT, env=env, capture_output=True, timeout=timeout,
                       creationflags=FLAGS, **kwargs)
    if p.returncode:
        reason = (p.stdout + p.stderr).decode("utf-8", "replace")
        raise RuntimeError(f"{args[0]} failed ({p.returncode}): {reason[-1500:]}")
    return p.stdout


def toolchain(emulator_sdk, image_id=DEFAULT_IMAGE):
    if not re.fullmatch(r"system-images;android-\d{2}(?:\.\d+)?;(?:default|google_apis(?:_ps16k)?);x86_64", image_id):
        raise ValueError("Select an installed Android x86_64 system image")
    env, sdk = android_env()
    emu = Path(emulator_sdk or env.get("STARCHORD_EMULATOR_SDK") or sdk).resolve()
    adb = sdk / "platform-tools" / ("adb" + EXE)
    manager = emu / "cmdline-tools/latest/bin" / ("avdmanager.bat" if WIN else "avdmanager")
    emulator = emu / "emulator" / ("emulator" + EXE)
    image = emu.joinpath(*image_id.split(";"), "system.img")
    required = [adb, emulator, manager, image, sdk / "platforms/android-37.1/android.jar",
                sdk / "build-tools/37.0.0" / ("aapt" + EXE)]
    missing = [str(p) for p in required if not p.is_file()]
    if missing or not shutil.which("java", path=env["PATH"]):
        raise RuntimeError(f"Check JAVA_HOME, Android SDK and --emulator-sdk. Missing: {missing}")
    print("SDK", sdk, "| emulator", emu, "| image", image_id, flush=True)
    return env, adb, manager, emulator, image_id


def build(env, evidence, root=ROOT):
    wrapper = root / ("gradlew.bat" if WIN else "gradlew")
    env = dict(env, STARCHORD_PRIVACY_POLICY_URL=LOCAL + "/privacy",
               STARCHORD_ACCOUNT_DELETION_URL=LOCAL + "/delete-account")
    isolate = Path(__file__).with_name("verification.gradle")
    output = root / "build/verify-starchord"
    print("Building isolated debug APK", flush=True)
    with (evidence / "build.log").open("wb") as log:
        subprocess.run([wrapper, "--init-script", isolate, "--project-cache-dir", output / "gradle-cache",
                        ":app:assembleDebug", "-Pstarchord.signRelease=false", "-Pstarchord.portalBaseUrl=" + LOCAL,
                        "-Pstarchord.defaultFeedbackUrl=" + LOCAL + "/api/feedback",
                        "--offline", "--console=plain", "--no-daemon", "--max-workers=2",
                        "-Pkotlin.compiler.execution.strategy=in-process"], cwd=root, check=True,
                       stdout=log, stderr=subprocess.STDOUT, env=env, creationflags=FLAGS, timeout=900)
    app_build = output / "app"
    folder = app_build / "outputs/apk/debug"
    meta = json.loads((folder / "output-metadata.json").read_text(encoding="utf-8"))
    [item] = meta["elements"]
    if meta["applicationId"] != PACKAGE or meta["variantName"] != "debug":
        raise RuntimeError("Unexpected application ID or build type")
    if root == ROOT:
        code, name = latest((root / "releases/versions.properties").read_text(encoding="utf-8"))
        if item["versionCode"] != code or item["versionName"] != name + "-debug":
            raise RuntimeError("Debug APK does not match version history")
    apk = folder / item["outputFile"]
    config = app_build / "generated/source/buildConfig/debug/com/starchord/app/BuildConfig.java"
    if f'PORTAL_BASE_URL = "{LOCAL}"' not in config.read_text(encoding="utf-8"):
        raise RuntimeError("The test build is not using the local portal URL")
    return apk, item["versionName"]


def build_previous(env, evidence):
    source = evidence / "previous"
    source.mkdir()
    # Generated Kotlin class paths can exceed MAX_PATH during Python's cleanup on Windows.
    prefix = "\\\\?\\" if WIN else ""
    with tempfile.TemporaryDirectory(dir=prefix + str(ROOT / "build"), prefix="sc-old-") as temp:
        root = Path(temp.removeprefix(prefix))
        archive = root / "source.zip"
        run("git", "archive", "--format=zip", "-o", archive, BASELINE)
        with ZipFile(archive) as files:
            files.extractall(root)
        if not WIN:
            (root / "gradlew").chmod(0o755)
        apk, version = build(env, source, root)
        if version != "4.10.1-debug":
            raise RuntimeError("Wrong baseline version")
        return shutil.copyfile(apk, source / "previous.apk")


def check_port(adb_path, port):
    if port % 2 or not 5554 <= port <= 5682:
        raise ValueError("Select an even emulator port in 5554..5682")
    if f"emulator-{port}" in run(adb_path, "devices").decode():
        raise RuntimeError(f"emulator-{port} is occupied. Use a different --port.")


def close_emulator(process, owned, adb, adb_path, serial):
    if process.poll() is None:
        try:
            if owned():
                adb("emu", "kill")
            else:
                process.terminate()
        except (OSError, RuntimeError, subprocess.TimeoutExpired):
            process.terminate()
        try:
            process.wait(timeout=60)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait(timeout=15)
    deadline = time.monotonic() + 20
    while serial in run(adb_path, "devices").decode():
        if time.monotonic() >= deadline:
            raise RuntimeError(f"{serial} is still occupied. Use a different --port.")
        time.sleep(.5)


def configure_display(profile):
    raw = profile.read_text(encoding="utf-8")
    for field, value in (("width", DISPLAY_WIDTH), ("height", DISPLAY_HEIGHT), ("density", DISPLAY_DENSITY)):
        raw, count = re.subn(r"(?m)^hw\.lcd\." + field + r"=.*$", f"hw.lcd.{field}={value}", raw)
        if count != 1:
            raise ValueError(f"Unexpected emulator display property: {field}")
    profile.write_text(raw, encoding="utf-8")


@contextmanager
def fresh_emulator(tools, port, evidence):
    env, adb_path, manager, emulator, image_id = tools
    check_port(adb_path, port)
    serial = f"emulator-{port}"
    name = "sc" + uuid.uuid4().hex[:10]

    def adb(*args):
        return run(adb_path, "-s", serial, *args)

    def owned():
        try:
            return adb("emu", "avd", "name").decode().splitlines()[0] == name
        except (RuntimeError, IndexError):
            return False

    with tempfile.TemporaryDirectory(prefix=name) as path, (evidence / "boot.log").open("wb") as log:
        home = Path(path)
        for directory in ("prefs", "avd"):
            (home / directory).mkdir()
        env = dict(env, ANDROID_HOME=str(emulator.parents[1]), ANDROID_SDK_ROOT=str(emulator.parents[1]),
                   ANDROID_USER_HOME=str(home / "prefs"), ANDROID_EMULATOR_HOME=str(home / "prefs"),
                   ANDROID_AVD_HOME=str(home / "avd"))
        run(manager, "create", "avd", "-n", name, "-k", image_id, "-d", "pixel_4",
            env=env, input=b"no\n", timeout=120)
        configure_display(home / "avd" / (name + ".avd") / "config.ini")
        print("Starting", name, serial, flush=True)
        process = subprocess.Popen([emulator, "-avd", name, "-port", str(port), "-no-window",
                                    "-no-audio", "-no-boot-anim", "-no-snapshot", "-no-metrics",
                                    "-gpu", "swiftshader_indirect", "-camera-back", "none",
                                    "-camera-front", "none", "-memory", "2048", "-cores", "4"],
                                   env=env, creationflags=FLAGS, stdout=log, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 300
            while process.poll() is None and time.monotonic() < deadline:
                if f"{serial}\tdevice" in run(adb_path, "devices").decode():
                    if adb("shell", "getprop", "sys.boot_completed").strip() == b"1":
                        break
                time.sleep(2)
            else:
                raise RuntimeError("Emulator did not boot. See boot.log.")
            deadline = time.monotonic() + 45
            while not owned():
                if time.monotonic() > deadline:
                    raise RuntimeError(f"Refusing to use {serial}: cannot confirm the newly created AVD {name}")
                time.sleep(1)
            if not adb("shell", "pm", "path", "android").startswith(b"package:"):
                raise RuntimeError("Android Package Manager not ready")
            packages = adb("shell", "pm", "list", "packages", "--user", "0", "com.starchord.app").strip()
            if packages:
                raise RuntimeError(f"Expected an empty emulator, package check returned {packages[:160]!r}")
            actual = adb("shell", "getprop", "ro.build.version.sdk").decode().strip()
            if actual != image_id.split(";")[1].split("-")[1].split(".")[0]:
                raise RuntimeError(f"Wrong device API {actual} for {image_id}")
            yield adb
        finally:
            close_emulator(process, owned, adb, adb_path, serial)


def wait_for_home(ui):
    ui.shell("input keyevent KEYCODE_HOME")
    home = ui.shell("cmd package resolve-activity --brief -a android.intent.action.MAIN "
                    "-c android.intent.category.HOME")
    package = re.search(r"^([\w.]+)/[\w.$]+$", home, re.M)
    if not package:
        raise RuntimeError("Cannot identify the Android launcher")
    consecutive = 0
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        focus = ui.shell("dumpsys window | grep mCurrentFocus || true")
        stalled = re.search(r"Application Not Responding: ([\w.]+)", focus)
        if stalled:
            raise RuntimeError(f"Unresponsive process before installation: {stalled[1]}")
        consecutive = consecutive + 1 if f" {package[1]}/" in focus else 0
        if consecutive == 2:
            ui.log("Launcher has stable focus")
            return
        time.sleep(1)
    raise TimeoutError("Android launcher did not become ready")


def exercise(ui, apk, version, scenario, previous, old_version, env, channel):
    expected = [f"Physical size: {DISPLAY_WIDTH}x{DISPLAY_HEIGHT}", f"Physical density: {DISPLAY_DENSITY}"]
    actual = ui.shell("wm size; wm density")
    if [line.strip() for line in actual.splitlines() if line.strip()] != expected:
        raise RuntimeError(f"Unexpected emulator display: {actual}")
    ui.log(", ".join(expected))
    ui.shell("settings put global animator_duration_scale 0; settings put global transition_animation_scale 0; "
             "settings put global window_animation_scale 0; settings put secure show_ime_with_hard_keyboard 0; "
             "wm dismiss-keyguard")
    wait_for_home(ui)
    if scenario == "store":
        return store(ui, apk, version, env)
    if scenario != "upgrade":
        isolate(ui)
        if channel == "store":
            install_store(ui, apk, version, env)
        else:
            install(ui, apk, version)
    if scenario == "channels":
        return channels(ui)
    if scenario == "privacy":
        return privacy(ui)
    if scenario == "compact":
        return compact(ui, LOCAL)
    password = secrets.token_hex(8) if scenario == "upgrade" else ""
    with catalog(scenario in ("accounts", "upgrade"), password) as dav:
        ui.adb("reverse", "tcp:18762", f"tcp:{dav.server_port}")
        try:
            if scenario == "upgrade":
                return upgrade(ui, dav, previous, old_version, apk, version)
            ui.exercise(dav)
            return dav.check()
        finally:
            if dav.errors:
                ui.log(f"WebDAV unexpected account count: {len(dav.errors)}")
            ui.adb("reverse", "--remove", "tcp:18762")
            (ui.evidence / "requests.json").write_text(json.dumps(dav.requests, indent=2), encoding="utf-8")


def apk_metadata(env, kind, apk, previous=None):
    check = ROOT / ".github/scripts/check_apk.py"
    reference = ["--previous", previous] if previous else []
    return json.loads(run(sys.executable, "-B", check, kind, apk, *reference, env=env, timeout=240))


def artifact_kind(args):
    return "store" if args.bundle else "release" if args.candidate else "debug"


def check_inputs(expected, channel, result):
    actual = {channel: result["sha256"]}
    if result.get("previousSha256"):
        actual["previous"] = result["previousSha256"]
    for name, digest in actual.items():
        if name in expected and expected[name] != digest:
            raise ValueError(f"{name} artifact changed during verification")
    return actual


@contextmanager
def package_snapshot(args):
    originals = {name: getattr(args, name) for name in ("previous", "candidate", "bundle") if getattr(args, name)}
    if not originals:
        yield
        return
    with tempfile.TemporaryDirectory(prefix="starchord-inputs-") as tmp:
        try:
            for name, path in originals.items():
                suffix = ".aab" if name == "bundle" else ".apk"
                setattr(args, name, shutil.copyfile(path.resolve(strict=True), Path(tmp) / (name + suffix)))
            yield
        finally:
            for name, path in originals.items():
                setattr(args, name, path)


def new_evidence(prefix=""):
    folder = ROOT / "build/verification" / (prefix + datetime.now().strftime("%Y%m%d-%H%M%S-%f"))
    folder.mkdir(parents=True)
    return folder


def run_matrix(args, counts):
    cases = args.matrix
    steps = {}
    versions = {}
    images = {}
    for case in cases:
        scenario, channel = MATRIX[case]
        level = case.rsplit("-", 1)[1]
        tag = "google_apis_ps16k" if level == "37.1" else "google_apis"
        image = f"system-images;android-{level};{tag};x86_64"
        step = argparse.Namespace(**vars(args))
        step.action, step.scenario, step.image = "doctor", scenario, image
        if scenario != "upgrade":
            step.previous = None
        if channel != "release":
            step.candidate = None
        if channel != "store":
            step.bundle = None
        if image not in images:
            images[image] = toolchain(step.emulator_sdk, image)
            check_port(images[image][1], step.port)
        tools = images[image]
        check = (channel, bool(step.previous))
        if check not in versions:
            versions[check] = validate_and_run(step, tools, counts)
        steps[case] = (step, tools, channel)
    if len({v for v in versions.values() if v}) > 1:
        raise ValueError("Store and direct-release version names must match")
    if args.action == "doctor":
        return

    folder = new_evidence("matrix-")
    summary = folder / "summary.json"
    print("Matrix:", summary, flush=True)
    report = {"status": "RUNNING", "full": set(cases) == set(MATRIX),
              "runs": {case: {"status": "PENDING"} for case in cases}}
    hashes = {}

    def save():
        pending = summary.with_suffix(".tmp")
        pending.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        pending.replace(summary)

    for case, (step, tools, channel) in steps.items():
        current = report["runs"][case]
        try:
            action = argparse.Namespace(**vars(step))
            action.action = "run"
            action.evidence = new_evidence()
            current.update(status="RUNNING", evidence=action.evidence.name, artifact=channel)
            save()
            print("Running", case, flush=True)
            action.expected_input = hashes.copy()
            evidence, result = validate_and_run(action, tools, counts)
            current.update(evidence=evidence.name, version=result["version"], sha256=result["sha256"])
            if step.previous:
                current["previousSha256"] = result["previousSha256"]
            hashes.update(check_inputs(hashes, channel, result))
            if result["status"] != "PASS":
                raise RuntimeError(f"Unverified case: {case}")
            current["status"] = "PASS"
        except BaseException as exc:
            current["status"] = report["status"] = "FAIL"
            current["error"] = f"{type(exc).__name__}: {exc}".splitlines()[0][:500]
            save()
            raise
    report["status"] = "PASS"
    save()
    print("PASS", summary, flush=True)
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    counts = {"anonymous": 6, "accounts": 11, "privacy": 12, "upgrade": 8, "compact": 10,
              "store": 4, "channels": 5}
    parser.add_argument("action", choices=("doctor", "run"))
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--scenario", choices=counts, default="anonymous")
    mode.add_argument("--matrix", nargs="+", choices=("all", *MATRIX), help="Run selected release checks in order")
    parser.add_argument("--emulator-sdk", help="SDK containing emulator and the selected Android image")
    parser.add_argument("--image", help="Installed Android SDK system image identifier")
    parser.add_argument("--port", type=int, default=5582)
    parser.add_argument("--previous", type=Path, help="Older signed direct-distribution APK")
    parser.add_argument("--candidate", type=Path, help="Signed direct-distribution APK for upgrade or channels")
    parser.add_argument("--bundle", type=Path, help="Unsigned AAB for store or channels, tested with a disposable key")
    args = parser.parse_args()
    if args.matrix:
        if args.matrix == ["all"]:
            args.matrix = list(MATRIX)
        if args.image or "all" in args.matrix or len(set(args.matrix)) != len(args.matrix):
            parser.error("Select --matrix all or unique case names without --image")
        selected = [MATRIX[key] for key in args.matrix]
        kinds = {channel for _, channel in selected}
        if any(scenario == "upgrade" for scenario, _ in selected) != bool(args.previous):
            parser.error("Supply --previous exactly when the matrix includes an upgrade")
        if ("release" in kinds) != bool(args.candidate):
            parser.error("Supply --candidate exactly when the matrix uses a signed release")
        if ("store" in kinds) != bool(args.bundle):
            parser.error("Supply --bundle exactly when the matrix uses a store build")
        with package_snapshot(args):
            run_matrix(args, counts)
        return
    args.image = args.image or DEFAULT_IMAGE
    if args.scenario == "channels":
        if args.previous or (args.bundle and args.candidate):
            parser.error("Use --candidate or --bundle or neither for channels, without --previous")
        platform = re.match(r"system-images;android-(\d+)", args.image)
        if not platform or int(platform[1]) < 33:
            parser.error("--scenario channels requires an API 33 or newer --image")
    else:
        if (args.previous or args.candidate) and not (args.scenario == "upgrade" and args.previous and args.candidate):
            parser.error("Supply --previous and --candidate together for upgrade")
        if (args.scenario == "store") != bool(args.bundle):
            parser.error("Use --bundle for the store scenario")
    tools = toolchain(args.emulator_sdk, args.image)
    check_port(tools[1], args.port)
    with package_snapshot(args):
        validate_and_run(args, tools, counts)


def bundle_metadata(path, env):
    metadata = json.loads(run(sys.executable, "-B", ROOT / ".github/scripts/check_bundle.py",
                              path, "--offline", env=env, timeout=300))
    print("Checked unsigned AAB", metadata["sha256"], flush=True)
    return metadata


def validate_and_run(args, tools, counts):
    channel = artifact_kind(args)
    if args.action == "doctor":
        version = bundle_metadata(args.bundle, tools[0])["version"] if args.bundle else None
        if args.candidate:
            meta = apk_metadata(tools[0], channel, args.candidate, args.previous)
            version = meta["version"]
            print("Verified", meta["package"], meta.get("previous", {}).get("version", "fresh"), "to", version)
        print("OK: tools and selected image found, no device on port", args.port)
        return version

    evidence = getattr(args, "evidence", None) or new_evidence()
    print("Evidence:", evidence, flush=True)
    result = {"status": "FAIL", "scenario": args.scenario, "device": args.image, "artifact": channel}
    try:
        result["commit"] = run("git", "rev-parse", "HEAD").decode().strip()
        result["changes"] = run("git", "status", "--short", "-uall").decode().splitlines()
        previous = old_version = metadata = None
        package = PACKAGE
        if args.bundle:
            apk = args.bundle.resolve(strict=True)
            metadata = bundle_metadata(apk, tools[0])
        elif args.candidate:
            apk, previous = args.candidate.resolve(strict=True), args.previous
        else:
            apk, version = build(tools[0], evidence)
            if args.scenario == "upgrade":
                previous = build_previous(tools[0], evidence)
        if previous or args.candidate:
            metadata = apk_metadata(tools[0], channel, apk, previous)
        if metadata:
            package, version = metadata["package"], metadata["version"]
        if previous:
            old_version = metadata["previous"]["version"]
            result["previousSha256"] = hashlib.sha256(previous.read_bytes()).hexdigest()
            if result["previousSha256"] != metadata["previous"]["sha256"]:
                raise ValueError("Previous APK changed during verification")
        result.update(version=version, sha256=hashlib.sha256(apk.read_bytes()).hexdigest())
        if metadata and result["sha256"] != metadata["sha256"]:
            raise ValueError("Input artifact changed during verification")
        check_inputs(getattr(args, "expected_input", {}), channel, result)
        with fresh_emulator(tools, args.port, evidence) as adb:
            ui = Player(adb, evidence, package)
            result["component"] = ui.component
            page = ui.shell("getconf PAGE_SIZE 2>/dev/null || grep -m1 KernelPageSize /proc/self/smaps")
            result["pageSize"] = int(page.split()[1]) * 1024 if page.startswith("KernelPageSize:") else int(page)
            if "_ps16k" in args.image and result["pageSize"] != 16384:
                raise RuntimeError("16 KB page size was requested but not provided")
            try:
                key = {"privacy": "portal", "accounts": "scans", "anonymous": "scans"}.get(args.scenario, args.scenario)
                result[key] = exercise(ui, apk, version, args.scenario, previous, old_version, tools[0], channel)
            except Exception:
                ui.read()
                if ui.nodes and not any(n.get("class") == "android.widget.EditText" for n in ui.nodes):
                    ui.snapshot("failure")
                raise
        if args.scenario == "store":
            result["armSplitChecks"] = check_arm_splits(apk, tools[0])
        for suffix in (".png", ".xml"):
            if len(list(evidence.glob("[0-9][0-9]-*" + suffix))) != counts[args.scenario]:
                raise RuntimeError("Incomplete evidence")
        result["status"] = "PASS"
    except BaseException as exc:
        result["error"] = f"{type(exc).__name__}: {exc}"
        raise
    finally:
        (evidence / "summary.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
    print("PASS", evidence, flush=True)
    return evidence, result


if __name__ == "__main__":
    main()
