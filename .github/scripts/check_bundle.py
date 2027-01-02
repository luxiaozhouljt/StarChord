"""Validate the unsigned store AAB with a checksum-pinned Google bundletool."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from urllib.request import urlopen
from xml.etree import ElementTree as ET
from zipfile import BadZipFile, ZipFile

from check_apk import PACKAGE, ROOT, check_archive, expected_permissions, latest
from public_pages import check_link_config, check_links, public_links

VERSION = "1.18.3"
FILENAME = f"bundletool-all-{VERSION}.jar"
SHA256 = "a099cfa1543f55593bc2ed16a70a7c67fe54b1747bb7301f37fdfd6d91028e29"
URL = f"https://github.com/google/bundletool/releases/download/{VERSION}/{FILENAME}"
ANDROID = "{http://schemas.android.com/apk/res/android}"


def bundletool(offline):
    portable = ROOT.parent / "toolchain" / FILENAME
    local = ROOT / "build/tools" / FILENAME
    jar = Path(os.environ.get("BUNDLETOOL_JAR") or (portable if portable.is_file() else local))
    if not jar.exists() and jar == local and not offline:
        local.parent.mkdir(parents=True, exist_ok=True)
        with urlopen(URL, timeout=120) as response:
            data = response.read(40 * 1024 * 1024)
        if hashlib.sha256(data).hexdigest() != SHA256:
            raise ValueError("Unexpected bundletool download digest")
        with tempfile.TemporaryDirectory(dir=local.parent) as temp:
            tmp = Path(temp) / FILENAME
            tmp.write_bytes(data)
            tmp.replace(local)
    if not jar.exists():
        raise ValueError(f"Missing {jar}. Set BUNDLETOOL_JAR or run once without --offline.")
    if hashlib.sha256(jar.read_bytes()).hexdigest() != SHA256:
        raise ValueError(f"Incorrect bundletool digest for {jar}")
    return jar.resolve()


def check_manifest(xml, code, version):
    root = ET.fromstring(xml)
    if (root.get("package"), root.get(ANDROID + "versionCode"), root.get(ANDROID + "versionName")) != (
            PACKAGE, str(code), version):
        raise ValueError("Store bundle identity differs from release history")
    sdk = root.find("uses-sdk")
    if sdk is None or sdk.get(ANDROID + "minSdkVersion") != "26" or sdk.get(ANDROID + "targetSdkVersion") != "36":
        raise ValueError("Store bundle SDK levels differ from the direct release")
    app = root.find("application")
    if (app is None or app.get(ANDROID + "allowBackup") != "false"
            or any(app.get(ANDROID + flag, "false") != "false" for flag in ("debuggable", "testOnly"))):
        raise ValueError("Unexpected backup or debug configuration")
    permissions = [(n.tag, n.get(ANDROID + "name"), n.get(ANDROID + "maxSdkVersion"))
                   for n in root if n.tag.startswith("uses-permission")]
    expected = {("uses-permission", name, limit) for name, limit in expected_permissions(PACKAGE, "store").items()}
    if len(permissions) != len(expected) or set(permissions) != expected:
        raise ValueError("Unexpected store bundle permissions")
    if any(PACKAGE + ".fileprovider" in n.get(ANDROID + "authorities", "").split(";") for n in app.findall("provider")):
        raise ValueError("Store bundle contains the APK installer provider")
    launchers = [
        activity.get(ANDROID + "name")
        for activity in app if activity.tag in ("activity", "activity-alias") and activity.get(ANDROID + "exported") == "true"
        for intent in activity.findall("intent-filter")
        if any(a.get(ANDROID + "name") == "android.intent.action.MAIN" for a in intent.findall("action"))
        and any(c.get(ANDROID + "name") == "android.intent.category.LAUNCHER" for c in intent.findall("category"))
    ]
    if launchers != [PACKAGE + ".MainActivity"]:
        raise ValueError("Expected exactly one exported StarChord launcher")


def verify(bundle, jar, links=()):
    java = shutil.which("java")
    if not java:
        raise ValueError("Cannot find Java")

    def tool(*args):
        return subprocess.check_output([java, "-Xmx384m", "-Dfile.encoding=UTF-8", "-jar", jar,
                                        *args, f"--bundle={bundle}"], timeout=120)

    tool("validate")
    code, version = latest((ROOT / "releases/versions.properties").read_text("utf-8"))
    check_manifest(tool("dump", "manifest", "--module=base"), code, version)
    config = json.loads(tool("dump", "config"))
    native = config.get("optimizations", {}).get("uncompressNativeLibraries", {})
    if native.get("enabled") is not True or native.get("alignment") != "PAGE_ALIGNMENT_16K":
        raise ValueError("Bundle lacks 16 KB native library alignment")
    with ZipFile(bundle) as archive:
        if any(n.upper().startswith("META-INF/") and n.upper().endswith((".SF", ".RSA", ".EC", ".DSA"))
               for n in archive.namelist()):
            raise ValueError("Expected an unsigned store bundle")
        check_archive(archive, store=True, bundle=True)
        check_links(archive, links, bundle=True)
    return dict(package=PACKAGE, code=code, version=version, kind="store-bundle",
                publicLinksChecked=bool(links),
                sha256=hashlib.sha256(bundle.read_bytes()).hexdigest(), bundletool=VERSION)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundle", type=Path)
    parser.add_argument("--offline", action="store_true", help="Require a locally cached bundletool")
    parser.add_argument("--require-public-links", action="store_true", help="Verify the operator's two public URLs in the AAB")
    parser.add_argument("--build-config", type=Path, help="Generated store BuildConfig.java")
    args = parser.parse_args()
    try:
        links = public_links(os.environ, required=args.require_public_links)
        if args.build_config:
            check_link_config(args.build_config.read_text("utf-8"), links)
        print(json.dumps(verify(args.bundle.resolve(strict=True), bundletool(args.offline), links)))
    except (OSError, ValueError, ET.ParseError, BadZipFile, subprocess.SubprocessError) as error:
        raise SystemExit(f"Bundle verification failed: {error}") from None
