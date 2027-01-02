"""Create or restore a private portal data snapshot. Pause APK publishing while copying."""
import argparse
import hashlib
import json
import os
import re
import shutil
import sqlite3
import tempfile
from contextlib import closing
from pathlib import Path
from urllib.parse import urlsplit


def digest(path):
    sha = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            sha.update(chunk)
    return sha.hexdigest()


def regular_file(path):
    if path.is_symlink() or not path.is_file():
        raise ValueError(f"Missing or unsafe file: {path.name}")
    return path


def database_info(path, export=None):
    with closing(sqlite3.connect(path.as_uri() + "?mode=ro", uri=True)) as db:
        if db.execute("PRAGMA integrity_check").fetchall() != [("ok",)]:
            raise ValueError("SQLite integrity check failed")
        counts = {
            "feedback": db.execute("SELECT count(*) FROM feedback").fetchone()[0],
            "invite_codes": db.execute("SELECT count(*) FROM invite_codes").fetchone()[0],
        }
        if export:
            db.row_factory = sqlite3.Row
            with export.open("x", encoding="utf-8") as out:
                for row in db.execute("""
                    SELECT id, created_at, type, title, detail, contact, app_version,
                           android_version, device_model, current_track, status
                    FROM feedback ORDER BY id
                """):
                    out.write(json.dumps(dict(row), ensure_ascii=False) + "\n")
        return counts


def release_files(root, require_release):
    release = root / "app_release.json"
    downloads = root / "downloads"
    if downloads.is_symlink() or not downloads.is_dir():
        raise ValueError("Missing or unsafe downloads directory")
    files = []
    if require_release or release.exists() or release.is_symlink():
        files.append(regular_file(release))
    for apk in sorted(downloads.iterdir()):
        if not apk.name.endswith(".apk"):
            continue
        if not re.fullmatch(r"[A-Za-z0-9._-]+\.apk", apk.name):
            raise ValueError("Invalid APK name")
        files.append(regular_file(apk))
    return files


def check_release(root, hashes):
    if "app_release.json" not in hashes:
        return
    release = json.loads((root / "app_release.json").read_text(encoding="utf-8"))
    url = release["downloadUrl"]
    if not url or not release["versionName"] or int(release["versionCode"]) <= 0:
        raise ValueError("Incomplete release metadata")
    path = urlsplit(url).path
    if path.startswith("/downloads/"):
        key = path[1:]
        if key not in hashes or hashes[key] != release.get("sha256", "").lower():
            raise ValueError("Missing local release APK or mismatched release SHA-256")


def snapshot(source, destination, *, restore=False, require_release=False):
    source = Path(source).resolve(strict=True)
    destination = Path(destination).absolute()
    if destination.exists() or destination.is_symlink() or destination.resolve().is_relative_to(source):
        raise ValueError("Choose a new destination outside the source directory")
    db = regular_file(source / "feedback.db")
    manifest_name = "manifest.json"
    if restore:
        expected = json.loads(regular_file(source / manifest_name).read_text(encoding="utf-8"))
    files = release_files(source, require_release)
    with tempfile.TemporaryDirectory(dir=destination.parent) as temp:
        stage = Path(temp) / "data"
        stage.mkdir(mode=0o700)
        (stage / "downloads").mkdir(mode=0o700)
        target = stage / db.name
        if restore:
            shutil.copyfile(db, target)
        else:
            with closing(sqlite3.connect(db.as_uri() + "?mode=ro", uri=True)) as live, \
                    closing(sqlite3.connect(target)) as copy:
                live.backup(copy, pages=256)
                copy.execute("PRAGMA journal_mode=DELETE")
        hashes = {db.name: digest(target)}
        for file in files:
            name = file.relative_to(source).as_posix()
            shutil.copyfile(file, stage / name)
            hashes[name] = digest(stage / name)
        if restore and hashes != expected["sha256"]:
            raise ValueError("Snapshot file list or SHA-256 mismatch")
        check_release(stage, hashes)
        counts = database_info(target, stage / "feedback.jsonl" if restore else None)
        manifest = {"format": 1, "counts": counts, "sha256": hashes}
        if restore:
            if manifest != expected:
                raise ValueError("Snapshot version or row counts mismatch")
        else:
            if files != release_files(source, require_release) or any(
                digest(f) != hashes[f.relative_to(source).as_posix()] for f in files
            ):
                raise ValueError("Release files changed during backup")
            (stage / manifest_name).write_text(json.dumps(manifest, indent=2), encoding="utf-8")
        stage.rename(destination)
        return manifest


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["create", "restore"])
    parser.add_argument("source", type=Path)
    parser.add_argument("destination", type=Path)
    parser.add_argument("--require-release", action="store_true", help="Require app_release.json")
    args = parser.parse_args()
    os.umask(0o077)
    result = snapshot(args.source, args.destination, restore=args.action == "restore",
                      require_release=args.require_release)
    print(json.dumps(result, indent=2))
