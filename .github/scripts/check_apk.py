"""Check a packaged StarChord APK with Android build-tools, without installing it."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import subprocess
from typing import NamedTuple
from zipfile import BadZipFile, ZIP_STORED, ZipFile

from public_pages import check_link_config, check_links, public_links


ROOT = Path(__file__).resolve().parents[2]
PACKAGE = "com.starchord.app"
RELEASE_CERT = "9b6ea432cd6f14fc0ff7c47644990fed80f931f532b037c00939bb2a0f7957ad"
MAX_BYTES = 64 * 1024 * 1024


class Identity(NamedTuple):
    package: str
    code: int
    version: str
    cert: str | None


def latest(history):
    code, version = 0, ""
    for line in history.splitlines():
        match = re.fullmatch(r"([1-9]\d*)=(\d+\.\d+\.\d+)", line, flags=re.ASCII)
        if not match or not code < int(match[1]) <= 2_100_000_000:
            raise ValueError("Invalid or non-increasing versionCode")
        if version and tuple(map(int, match[2].split("."))) <= tuple(map(int, version.split("."))):
            raise ValueError("Non-increasing versionName")
        code, version = int(match[1]), match[2]
    if not code:
        raise ValueError("Missing version history")
    return code, version


def expected_permissions(package, kind):
    permissions = {f"android.permission.{p}": None for p in (
        "INTERNET", "ACCESS_NETWORK_STATE", "WAKE_LOCK", "FOREGROUND_SERVICE",
        "FOREGROUND_SERVICE_MEDIA_PLAYBACK", "FOREGROUND_SERVICE_DATA_SYNC",
        "POST_NOTIFICATIONS", "READ_MEDIA_AUDIO")}
    permissions["android.permission.READ_EXTERNAL_STORAGE"] = "32"
    permissions[f"{package}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"] = None
    if kind in ("release", "unsigned"):
        permissions["android.permission.REQUEST_INSTALL_PACKAGES"] = None
    return permissions


def check_elf(data):
    if len(data) < 64 or data[:4] != b"\x7fELF" or data[4] not in (1, 2) or data[5] != 1:
        raise ValueError("Not a supported Android ELF library")
    wide = data[4] == 2
    offset, = struct.unpack_from("<Q" if wide else "<I", data, 32 if wide else 28)
    size, count = struct.unpack_from("<HH", data, 54 if wide else 42)
    header = struct.Struct("<II6Q" if wide else "<8I")
    if size != header.size or offset + count * size > len(data):
        raise ValueError("Invalid ELF program header table")
    loads = 0
    for index in range(count):
        fields = header.unpack_from(data, offset + index * size)
        if fields[0] != 1:  # PT_LOAD
            continue
        loads += 1
        file_offset, address = fields[2:4] if wide else fields[1:3]
        align = fields[-1]
        if align < 16384 or align & (align - 1) or (address - file_offset) % align:
            raise ValueError("ELF load segment incompatible with 16 KB pages")
    if not loads:
        raise ValueError("Missing ELF load segments")


def check_archive(archive, *, store, bundle=False):
    if bundle:
        manifests = [name for name in archive.namelist() if name.endswith("/manifest/AndroidManifest.xml")]
        if manifests != ["base/manifest/AndroidManifest.xml"]:
            raise ValueError("Expected only the base module")
    for entry in archive.infolist():
        if entry.filename.endswith(".so"):
            if not bundle and entry.compress_type != ZIP_STORED:
                raise ValueError(f"Unexpected compressed native library: {entry.filename}")
            try:
                check_elf(archive.read(entry))
            except ValueError as exc:
                raise ValueError(f"{entry.filename}: {exc}") from exc
        if store and entry.filename.endswith((".dex", ".arsc", "resources.pb")):
            content = archive.read(entry)
            for marker in (b"MANAGE_UNKNOWN_APP_SOURCES", b"application/vnd.android.package-archive",
                           b"/api/app/latest", "自动检查更新".encode(), "立即安装".encode()):
                if marker in content or marker.decode().encode("utf-16-le") in content:
                    raise ValueError(f"Unexpected self-updater in {entry.filename}: {marker.decode()}")


def compare_payload(unsigned, signed):
    before, after = set(unsigned.namelist()), set(signed.namelist())
    if len(before) != len(unsigned.infolist()) or len(after) != len(signed.infolist()):
        raise ValueError("Duplicate entries in APK payload")
    signature = re.compile(r"META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC))", re.IGNORECASE)
    if not before or before - after or any(not signature.fullmatch(name) for name in after - before):
        raise ValueError("APK payload file list changed during signing")
    for name in before:
        if unsigned.read(name) != signed.read(name):
            raise ValueError(f"APK payload changed during signing: {name}")
    return len(before)


def manifest(badging, kind, *, historical=False):
    debug = kind == "debug"
    package = PACKAGE + (".debug" if debug else "")
    found = re.match(r"package: name='([^']+)' versionCode='([1-9]\d*)' versionName='([^']+)'", badging)
    if not found or found[1] != package or ("application-debuggable" in badging.splitlines()) != debug:
        raise ValueError("Wrong package or debuggable flag")
    if not re.search(r"^launchable-activity: name='com\.starchord\.app\.MainActivity'", badging, re.M):
        raise ValueError("Missing StarChord launch activity")
    if not historical:
        if "sdkVersion:'26'" not in badging.splitlines() or "targetSdkVersion:'36'" not in badging.splitlines():
            raise ValueError("Unexpected minimum or target SDK")
        permissions = {
            f"uses-permission: name='{name}'" + (f" maxSdkVersion='{limit}'" if limit else "")
            for name, limit in expected_permissions(package, kind).items()
        }
        actual = [line for line in badging.splitlines() if line.startswith("uses-permission")]
        if sorted(permissions) != sorted(actual):
            raise ValueError(f"Unexpected APK permission changes or duplicates: {sorted(permissions ^ set(actual))}")
    return package, int(found[2]), found[3]


def certificate(report, kind):
    certs = re.findall(r"certificate SHA-256 digest: ([0-9a-fA-F]{64})$", report, re.M)
    if "Number of signers: 1" not in report.splitlines() or not certs or len(set(certs)) != 1:
        raise ValueError("Expected one APK signer")
    cert = certs[0].lower()
    if kind == "debug" and cert == RELEASE_CERT:
        raise ValueError("The debug APK must not use the production certificate")
    if kind == "release":
        if cert != RELEASE_CERT:
            raise ValueError("APK signing certificate differs from the published StarChord certificate")
        for scheme in ("v2", "v3"):
            if not re.search(rf"^Verified using {scheme} .*: true$", report, re.M):
                raise ValueError(f"Missing verified {scheme} signature")
    return cert


def check_upgrade(before, after):
    if before.package != after.package or not before.cert or before.cert != after.cert:
        raise ValueError("Package or signer mismatch. Keep the installed app and its data.")
    if before.code >= after.code:
        raise ValueError("Upgrade must increase versionCode")


def build_tools():
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk:
        raise ValueError("Set ANDROID_HOME to the Android SDK directory")
    return Path(sdk) / "build-tools" / "37.0.0"


def inspect(path, kind, *, historical=False):
    tools = build_tools()
    path = path.resolve(strict=True)
    if kind != "debug" and not 0 < path.stat().st_size <= MAX_BYTES:
        raise ValueError("Production APK must be non-empty and at most 64 MiB")

    def tool(name, *args, check=True):
        if os.name == "nt":
            name += ".bat" if name == "apksigner" else ".exe"
        return subprocess.run([tools / name, *args], capture_output=True, text=True, encoding="utf-8",
                              errors="replace", check=check, timeout=90)

    package, code, version = manifest(tool("aapt", "dump", "badging", path).stdout, kind, historical=historical)
    if not historical:
        tree = tool("aapt", "dump", "xmltree", path, "AndroidManifest.xml").stdout
        disabled = r"\(.*?\)=\(type 0x12\)0x0$"
        if not re.search("android:allowBackup" + disabled, tree, re.M) or (
                "android:testOnly(" in tree and not re.search("android:testOnly" + disabled, tree, re.M)):
            raise ValueError("Application backup and testOnly must be disabled")
        if (package + ".fileprovider" in tree) != (kind in ("release", "unsigned")):
            raise ValueError("Unexpected APK installer file provider")
        if kind != "debug":
            tool("zipalign", "-c", "-P", "16", "4", path)
            with ZipFile(path) as archive:
                check_archive(archive, store=kind == "store")

    unsigned = kind in ("unsigned", "store")
    signed = tool("apksigner", "verify", "--verbose", "--print-certs", path, check=not unsigned)
    if unsigned:
        errors = [line for line in (signed.stdout + signed.stderr).splitlines() if line.startswith("ERROR:")]
        if signed.returncode != 1 or errors != ["ERROR: Missing META-INF/MANIFEST.MF"]:
            raise ValueError("Expected an unsigned build. Check the signing configuration and APK integrity.")
    return Identity(package, code, version, None if unsigned else certificate(signed.stdout, kind))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("kind", choices=("debug", "unsigned", "store", "release"))
    parser.add_argument("apk", type=Path)
    parser.add_argument("--previous", type=Path, help="Signed APK to upgrade from")
    parser.add_argument("--unsigned", type=Path, help="Exact direct-distribution APK supplied to the signer")
    parser.add_argument("--tag", help="Expected release tag")
    parser.add_argument("--checksum", type=Path)
    parser.add_argument("--build-config", type=Path, help="Generated BuildConfig.java for this APK")
    args = parser.parse_args()
    if args.unsigned and args.kind != "release":
        parser.error("--unsigned is only valid when checking a signed release")
    current = inspect(args.apk, args.kind)
    code, version = latest((ROOT / "releases/versions.properties").read_text("utf-8"))
    name = version + ("-debug" if args.kind == "debug" else "")
    if (current.code, current.version) != (code, name):
        raise ValueError("APK differs from releases/versions.properties")
    if args.tag and args.tag != f"v{version}":
        raise ValueError("Tag and packaged version differ")
    if not (ROOT / "releases" / f"v{version}.md").read_text("utf-8").strip():
        raise ValueError("Missing release notes")
    report = {**current._asdict(), "kind": args.kind}
    if args.build_config:
        links = public_links(os.environ, required=False)
        check_link_config(args.build_config.read_text("utf-8"), links)
        with ZipFile(args.apk) as archive:
            check_links(archive, links)
        report["publicLinksChecked"] = bool(links)
    if args.unsigned:
        original = inspect(args.unsigned, "unsigned")
        if original != current._replace(cert=None):
            raise ValueError("Signed and unsigned APK identities differ")
        with ZipFile(args.unsigned) as unsigned, ZipFile(args.apk) as signed:
            report["payloadEntries"] = compare_payload(unsigned, signed)
        report["unsignedSha256"] = hashlib.sha256(args.unsigned.read_bytes()).hexdigest()
    if args.previous:
        previous = inspect(args.previous, args.kind, historical=True)
        check_upgrade(previous, current)
        report["previous"] = {**previous._asdict(), "sha256": hashlib.sha256(args.previous.read_bytes()).hexdigest()}
    digest = hashlib.sha256(args.apk.read_bytes()).hexdigest()
    if args.checksum and args.checksum.read_text("utf-8").strip() not in (
        f"{digest}  {args.apk.name}", f"{digest} *{args.apk.name}"
    ):
        raise ValueError("APK checksum or filename mismatch")
    print(json.dumps({**report, "sha256": digest}))


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, BadZipFile, subprocess.SubprocessError) as error:
        raise SystemExit(f"APK verification failed: {error}") from None
