"""Check the Android build's portal binding, then publish a verified release in a separate CI job."""
import argparse
import hashlib
import http.client
import ipaddress
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
from urllib.parse import urlsplit


BUILD_CONFIG = Path("app/build/generated/source/buildConfig/release/com/starchord/app/BuildConfig.java")
R2_KEYS = ("R2_ACCOUNT_ID", "R2_ACCESS_KEY_ID", "R2_SECRET_ACCESS_KEY", "R2_BUCKET", "R2_PUBLIC_BASE_URL")
MAX_APK_BYTES = 64 * 1024 * 1024


class ReleaseError(ValueError):
    """A diagnostic safe for CI logs, without raw configuration or response contents."""


def https_origin(value: str) -> str:
    """Accept HTTPS DNS/IPv4 origins with an optional port and a single trailing slash."""
    match = re.fullmatch(r"https://([A-Za-z0-9.-]+)(?::([0-9]{1,5}))?/?", value, re.ASCII | re.IGNORECASE)
    if not match or len(match[1]) > 253 or any(
        not re.fullmatch(r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?", part)
        for part in match[1].lower().split(".")
    ):
        raise ReleaseError("Expected an explicit HTTPS origin")
    if re.fullmatch(r"[0-9]+|0[xX][a-fA-F0-9]+", match[1].split(".")[-1]):
        try:
            ipaddress.IPv4Address(match[1])
        except ValueError:
            raise ReleaseError("Invalid IPv4 origin") from None
    port = int(match[2] or 443)
    if not 1 <= port <= 65535:
        raise ReleaseError("Invalid HTTPS port")
    return "https://" + match[1].lower() + (f":{port}" if port != 443 else "")


def apk_origins(value: str) -> set:
    return {https_origin(item.strip()) for item in value.split(",")} if value.strip() else set()


def binding(portal: str, origins: set) -> str:
    # Bind the portal separately from download-only origins. They must never receive the bearer.
    return hashlib.sha256("\n".join([portal, *sorted(origins)]).encode()).hexdigest()


def check_build(env, config: Path) -> str:
    build = https_origin(env.get("STARCHORD_PORTAL_BASE_URL", ""))
    target = https_origin(env.get("PORTAL_BASE_URL", ""))
    source = config.read_text("utf-8")
    values = re.findall(r'public static final String PORTAL_BASE_URL = "([^"]*)";', source)
    if len(values) != 1 or https_origin(values[0]) != build or build != target:
        raise ReleaseError("Build and publishing origins must match")
    origins = apk_origins(env.get("STARCHORD_APK_ORIGINS", ""))
    values = re.findall(r'public static final String APK_ORIGINS = "([^"]*)";', source)
    if len(values) != 1 or apk_origins(values[0]) != origins:
        raise ReleaseError("APK download origins differ from the generated build")
    return binding(build, origins)


def post(portal, path, payload, token, headers):
    # HTTPSConnection never follows a redirect. Do not log responses or put the bearer in argv.
    for attempt in range(4):
        try:
            conn = http.client.HTTPSConnection(urlsplit(portal).netloc, timeout=120)
            try:
                conn.request("POST", path, body=payload, headers={**headers, "Authorization": "Bearer " + token})
                response = conn.getresponse()
                if 200 <= response.status < 300:
                    result = json.loads(response.read(128 * 1024))
                    if not isinstance(result, dict) or result.get("ok") is not True:
                        raise ReleaseError("Portal refused the release")
                    return result
                if response.status not in (408, 429, 500, 502, 503, 504):
                    raise ReleaseError(f"Portal rejected {path} (HTTP {response.status})")
            finally:
                conn.close()
        except (OSError, http.client.HTTPException):
            if attempt == 3:
                raise ReleaseError("Failed to reach the verified portal") from None
        if attempt < 3:
            time.sleep(3)
    raise ReleaseError("Portal unavailable after retries")


def r2_public_base(value: str, allowed: set) -> str:
    if not re.fullmatch(r"https://[A-Za-z0-9.:-]+(?:/[A-Za-z0-9._~-]+)*/?", value):
        raise ReleaseError("Invalid public R2 URL")
    parts = urlsplit(value.rstrip("/"))
    origin = https_origin(f"https://{parts.netloc}")
    if origin not in allowed:
        raise ReleaseError("R2 origin must be included in the APK build via STARCHORD_APK_ORIGINS")
    if any(segment in (".", "..") for segment in parts.path.split("/")):
        raise ReleaseError("Invalid public R2 path")
    return origin + parts.path


def upload_r2(env, apk, prefix):
    if not all(env.get(key) for key in R2_KEYS):
        raise ReleaseError("Incomplete R2 configuration")
    account = env["R2_ACCOUNT_ID"]
    bucket = env["R2_BUCKET"]
    if not re.fullmatch(r"[a-fA-F0-9]{32}", account) or not re.fullmatch(r"[a-z0-9-]{3,63}", bucket):
        raise ReleaseError("Invalid R2 account or bucket")
    aws_env = {key: env[key] for key in ("PATH", "HOME", "TMPDIR", "SYSTEMROOT") if key in env}
    aws_env.update(AWS_ACCESS_KEY_ID=env["R2_ACCESS_KEY_ID"], AWS_SECRET_ACCESS_KEY=env["R2_SECRET_ACCESS_KEY"],
                   AWS_DEFAULT_REGION="auto", AWS_EC2_METADATA_DISABLED="true",
                   AWS_REQUEST_CHECKSUM_CALCULATION="when_required", AWS_RESPONSE_CHECKSUM_VALIDATION="when_required")
    checksum = apk.with_suffix(".apk.sha256")
    for file, content_type in ((apk, "application/vnd.android.package-archive"), (checksum, "text/plain; charset=utf-8")):
        subprocess.run(["aws", "s3", "cp", str(file), f"s3://{bucket}/{prefix}/{file.name}",
                        "--endpoint-url", f"https://{account}.r2.cloudflarestorage.com",
                        "--content-type", content_type, "--cache-control", "public, max-age=31536000, immutable"],
                       env=aws_env, check=True)


def publish(env, root: Path, *, preview=False):
    portal = https_origin(env.get("PORTAL_BASE_URL", ""))
    origins = apk_origins(env.get("STARCHORD_APK_ORIGINS", ""))
    if binding(portal, origins) != env.get("VERIFIED_PORTAL_SHA256"):
        raise ReleaseError("Portal or APK origins differ from the verified build")
    version = env["RELEASE_VERSION_NAME"]
    code = int(env["RELEASE_VERSION_CODE"])
    if not 1 <= code <= 2_147_483_647 or not re.fullmatch(r"[a-zA-Z0-9._-]{1,32}", version):
        raise ReleaseError("Invalid release version")
    apk = root / "dist" / f"StarChord-{version}-release.apk"
    with apk.open("rb") as stream:
        content = stream.read(MAX_APK_BYTES + 1)
    if not 1 <= len(content) <= MAX_APK_BYTES:
        raise ReleaseError("APK must be non-empty and at most 64 MiB")
    digest = hashlib.sha256(content).hexdigest()
    if digest != env["RELEASE_APK_SHA256"]:
        raise ReleaseError("APK checksum differs from the signed build")
    checksum = apk.with_suffix(".apk.sha256").read_text("utf-8").strip()
    if checksum not in (f"{digest}  {apk.name}", f"{digest} *{apk.name}"):
        raise ReleaseError("Mismatched APK checksum file")

    use_r2 = bool(env.get("R2_PUBLIC_BASE_URL")) if preview else any(env.get(key) for key in R2_KEYS)
    if use_r2:
        public = r2_public_base(env.get("R2_PUBLIC_BASE_URL", ""), origins | {portal})
        # Do not overwrite an immutable object still referenced by a previous manifest.
        prefix = f"releases/{digest}"
        download = f"{public}/{prefix}/{apk.name}"
    else:
        download = f"{portal}/downloads/{apk.name}"
    if len(download) > 512:
        raise ReleaseError("APK download URL exceeds the metadata limit")

    notes_file = root / "releases" / f"v{version}.md"
    lines = notes_file.read_text("utf-8").splitlines() if notes_file.is_file() else []
    if lines and lines[0].lstrip().startswith("## "):
        lines = lines[1:]
    metadata = {"versionCode": code, "versionName": version, "downloadUrl": download,
                "sha256": digest, "sizeBytes": len(content),
                "forceUpdate": env.get("FORCE_UPDATE", "").lower() == "true", "notes": "\n".join(lines).strip()[:4000].rstrip()}
    if preview:
        return metadata

    token = env.get("PORTAL_PUBLISH_TOKEN", "")
    if not re.fullmatch(r"[!-~]+", token):
        raise ReleaseError("Missing or invalid PORTAL_PUBLISH_TOKEN")
    if use_r2:
        upload_r2(env, apk, prefix)
    else:
        result = post(portal, "/admin/app/upload", content, token, {
            "Content-Type": "application/vnd.android.package-archive", "X-Filename": apk.name,
            "X-Expected-SHA256": digest,
        })
        if (result.get("sha256") != digest or result.get("downloadPath") != f"/downloads/{apk.name}" or
                type(result.get("sizeBytes")) is not int or result["sizeBytes"] != len(content)):
            raise ReleaseError("Portal upload verification failed")

    result = post(portal, "/admin/app/latest", json.dumps(metadata, ensure_ascii=False).encode(), token,
                  {"Content-Type": "application/json; charset=utf-8"})
    release = result.get("release")
    if not isinstance(release, dict) or any(type(release.get(k)) is not type(v) or release[k] != v
                                             for k, v in metadata.items()):
        raise ReleaseError("Portal returned inconsistent release metadata")
    print(f"Published client update v{version} ({code}).")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["check", "preview", "publish"])
    try:
        action = parser.parse_args().action
        if action == "check":
            print("portal_sha256=" + check_build(os.environ, BUILD_CONFIG))
        elif action == "preview":
            print(json.dumps(publish(os.environ, Path.cwd(), preview=True), ensure_ascii=False, indent=2))
        else:
            publish(os.environ, Path.cwd())
    except ReleaseError as error:
        print(f"::error::{error}", file=sys.stderr)
        sys.exit(1)
    except (KeyError, OSError, ValueError, subprocess.CalledProcessError) as error:
        # Inputs and HTTP response bodies may contain credentials.
        print(f"::error::Release {type(error).__name__}. Check HTTPS origins, artifacts and publishing configuration.",
              file=sys.stderr)
        sys.exit(1)
