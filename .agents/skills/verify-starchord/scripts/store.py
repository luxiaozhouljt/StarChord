from contextlib import contextmanager
import json
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

from local_audio import TRACK, api, seed_audio
from playlist import DISPLAY_DENSITY, label
from privacy import find_by_scrolling, tap_system_permission
from upgrade import expand, isolate


def check_split_set(names, abi):
    required = {"splits/base-master.apk", "splits/base-" + abi.replace("-", "_") + ".apk"}
    if not required.issubset(names) or len(set(names)) != len(names):
        raise ValueError(f"Expected unique base and {abi} splits")


def check_parts(paths, env, sdk_version, abi):
    from android_env import EXE, WIN
    from check_apk import PACKAGE, certificate, check_archive

    tools = Path(env["ANDROID_HOME"]) / "build-tools/37.0.0"

    def run(name, *args):
        suffix = ".bat" if WIN and name == "apksigner" else EXE
        return subprocess.check_output([tools / (name + suffix), *args], env=env, timeout=60,
                                       stderr=subprocess.STDOUT, encoding="utf-8", errors="replace")

    certs, libraries = set(), []
    for path in paths:
        run("zipalign", "-c", "-P", "16", "4", path)
        report = run("apksigner", "verify", "--print-certs", "--verbose", "--min-sdk-version", str(sdk_version),
                     "--max-sdk-version", str(sdk_version), path)
        if "StarChord Disposable Test" not in report or not re.search(r"Verified using v[23] .*: true", report):
            raise ValueError("Expected a verified disposable test signature")
        certs.add(certificate(report, "debug"))
        manifest = run("aapt", "dump", "xmltree", path, "AndroidManifest.xml")
        if f'package="{PACKAGE}"' not in manifest or "REQUEST_INSTALL_PACKAGES" in manifest:
            raise ValueError("Wrong split package or unexpected installer permission")
        with ZipFile(path) as archive:
            check_archive(archive, store=True)
            libraries.extend(name for name in archive.namelist() if name.endswith(".so"))
    if len(certs) != 1 or not libraries or any(not name.startswith(f"lib/{abi}/") for name in libraries):
        raise ValueError(f"Incorrect {abi} library selection or inconsistent test signatures")
    return libraries


@contextmanager
def verified_splits(bundle, env, sdk_version, abi, density, locales):
    from check_bundle import bundletool

    jar = bundletool(offline=True)
    keytool = shutil.which("keytool", path=env["PATH"])
    if not keytool:
        raise RuntimeError("The store scenario needs a JDK with keytool")
    with tempfile.TemporaryDirectory(prefix="starchord-store-") as tmp:
        home = Path(tmp)
        (home / ".android").mkdir()
        env = dict(env, USERPROFILE=tmp, HOME=tmp, ANDROID_USER_HOME=str(home / ".android"),
                   ANDROID_PREFS_ROOT=tmp)
        key = home / "ephemeral.p12"
        password = home / "password"
        password.write_text(secrets.token_hex(24), encoding="ascii")
        subprocess.run([keytool, "-genkeypair", "-noprompt",
                        "-keyalg", "RSA", "-keysize", "2048", "-validity", "1",
                        "-dname", "CN=StarChord Disposable Test", "-alias", "test", "-keystore", key,
                        "-storetype", "PKCS12", "-storepass:file", password],
                       env=env, cwd=home, check=True, capture_output=True, timeout=60)
        spec = home / "spec.json"
        spec.write_text(json.dumps({"supportedAbis": [abi], "supportedLocales": locales,
                                    "screenDensity": density, "sdkVersion": sdk_version}), encoding="ascii")
        output = home / "local.apks"
        subprocess.run([shutil.which("java", path=env["PATH"]), "-Xmx384m", f"-Duser.home={home}",
                        "-jar", jar, "build-apks", f"--device-spec={spec}", f"--bundle={bundle}",
                        f"--output={output}", f"--ks={key}", "--ks-key-alias=test",
                        f"--ks-pass=file:{password}", f"--key-pass=file:{password}"],
                       env=env, cwd=home, check=True, capture_output=True, timeout=180)
        with ZipFile(output) as package:
            names = sorted(n for n in package.namelist() if n.startswith("splits/") and n.endswith(".apk"))
            check_split_set(names, abi)
            paths = []
            for index, name in enumerate(names):
                p = home / f"split{index}.apk"
                p.write_bytes(package.read(name))
                paths.append(str(p))
        yield names, paths, check_parts(paths, env, sdk_version, abi)


def check_arm_splits(bundle, env):
    results = []
    for level, abi, density, locales in ((26, "armeabi-v7a", 320, ["zh-CN"]),
                                          (36, "arm64-v8a", 480, ["en-US", "zh-CN"]),
                                          (37, "arm64-v8a", 420, ["zh-CN"])):
        with verified_splits(bundle, env, level, abi, density, locales) as (names, _, libraries):
            results.append({"api": level, "abi": abi, "dpi": density, "locales": locales,
                            "splits": names, "nativeLibraries": libraries})
            print(f"Checked {len(names)} splits for API {level} {abi} (static only)", flush=True)
    return results


def install_store(ui, bundle, version, env):
    with verified_splits(bundle, env, api(ui), "x86_64", DISPLAY_DENSITY, ["en-US", "zh-CN"]) as (names, paths, _):
        if b"Success" not in ui.adb("install-multiple", "-t", *paths):
            raise RuntimeError("The store splits did not install")
    info = ui.shell("dumpsys", "package", ui.package)
    if "versionName=" + version not in info.split() or "android.permission.REQUEST_INSTALL_PACKAGES" in info:
        raise ValueError("Installed store version or permissions did not match")
    if len(ui.shell("pm", "path", ui.package).splitlines()) != len(names):
        raise ValueError("Wrong installed split count")
    ui.log(f"Installed {len(names)} store APKs signed only with a disposable key")
    return names


def store(ui, bundle, version, env):
    isolate(ui)
    names = install_store(ui, bundle, version, env)
    seed_audio(ui)
    ui.launch()
    ui.wait("扫描本机")
    ui.snapshot("01-store")
    ui.click("我的")
    ui.click("设置")
    ui.wait("远程曲库")
    find_by_scrolling(ui, "关于星弦")
    ui.wait("反馈与建议", "关于星弦")
    if any(label(n) == "检查更新" for n in ui.nodes):
        raise AssertionError("Found the direct updater in the store build")
    ui.snapshot("02-store-settings")
    find_by_scrolling(ui, "隐私与权限", upwards=True)
    ui.click("隐私与权限")
    ui.wait("音频访问", "音乐与账号")
    if any(label(n) in ("自动检查更新", "版本更新") for n in ui.nodes):
        raise AssertionError("Found automatic direct updates in the store build")
    ui.snapshot("03-store-privacy")
    ui.shell("am", "force-stop", ui.package)
    ui.launch()
    ui.click("扫描本机")
    tap_system_permission(ui, True)
    ui.wait("我的", check=lambda labels: "扫描本机" not in labels)
    ui.click("我的")
    ui.click("全部曲库")
    ui.wait(TRACK)
    title, = [n for n in ui.nodes if n.get("text") == TRACK]
    ui.tap(title, "play local track")
    expand(ui, playing=True)
    ui.click("暂停")
    ui.wait("播放", TRACK, "02:00")
    ui.snapshot("04-store-playback")
    return {"splits": names, "signing": "disposable test only", "selfUpdate": False, "played": True}
