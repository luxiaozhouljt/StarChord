"""Locate the project-local Android toolchain, or use the caller's installation."""

import os
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT.parent / "toolchain"
WIN = os.name == "nt"
EXE = ".exe" if WIN else ""


def android_env():
    env = os.environ.copy()
    for key in list(env):
        name = key.upper()
        if name.startswith(("SIGNING_", "R2_")) or name in {
            "KEY_ALIAS", "KEYSTORE_BASE64", "KEYSTORE_PASSWORD", "KEY_PASSWORD", "PORTAL_PUBLISH_TOKEN",
            "ORG_GRADLE_PROJECT_STARCHORD.SIGNRELEASE", "GITHUB_STEP_SUMMARY", "GH_TOKEN", "GITHUB_TOKEN",
        }:
            del env[key]
    env.update(PYTHONUTF8="1", PYTHONDONTWRITEBYTECODE="1")
    if (TOOLS / "gradle").is_dir():
        env["GRADLE_USER_HOME"] = str(TOOLS / "gradle")
        env["ANDROID_USER_HOME"] = str(TOOLS / "android")
    jdks = sorted((TOOLS / "jdk").glob("*/bin/java" + EXE))
    if jdks:
        env["JAVA_HOME"] = str(jdks[0].parents[1])
    if "JAVA_HOME" in env:
        env["PATH"] = str(Path(env["JAVA_HOME"]) / "bin") + os.pathsep + env["PATH"]
    sdk = TOOLS / "sdk"
    if not sdk.is_dir():
        location = env.get("ANDROID_HOME") or env.get("ANDROID_SDK_ROOT")
        if not location:
            raise RuntimeError("Set ANDROID_HOME to your Android SDK directory")
        sdk = Path(location).resolve()
    env["ANDROID_HOME"] = env["ANDROID_SDK_ROOT"] = str(sdk)
    return env, sdk
