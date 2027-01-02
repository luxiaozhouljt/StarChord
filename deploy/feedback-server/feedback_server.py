#!/usr/bin/env python3
"""
StarChord Lightweight Self-Hosted Portal & Feedback Server (Zero third-party dependencies).

Capabilities:
  1. POST /api/feedback                     - Bug reports & Missing-Song wishlists (per-IP rate limit, SQLite + JSONL, Webhook)
  2. GET  /api/client-config                - Public dynamic library URL & registration capability config for App clients
  3. POST /api/register                     - Invite-code gated self-registration relayed to local Navidrome Admin API (isAdmin=false)
                                              Supports both SQLite one-time/limited/expiring invite codes and optional static INVITE_CODE env
  4. GET  /api/app/latest                   - Public latest Android APK release metadata (versionCode, notes, downloadUrl, sha256, sizeBytes)
  5. GET  /downloads/<file>.apk             - Optional static APK download serving from FEEDBACK_DATA_DIR/downloads/
  6. GET  /admin/feedback                   - Token-protected web console:
                                              * view/filter/mark-done/delete/clear feedback
                                              * generate/copy/revoke/delete one-time invite codes
                                              * publish/update latest Android release config
     POST /admin/feedback/delete            - Delete single feedback record by id (JSON or form)
     POST /admin/feedback/status            - Toggle open/done feedback status by id (JSON or form)
     POST /admin/feedback/clear             - Clear all or filtered feedback records (JSON or form)
     GET  /admin/feedback/invites           - List invite codes as JSON (alias: /admin/invites)
     POST /admin/feedback/invites/create    - Generate one-time / multi-use invite code(s) (alias: /admin/invites/create)
     POST /admin/feedback/invites/revoke    - Revoke an invite code (alias: /admin/invites/revoke)
     POST /admin/feedback/invites/delete    - Delete an invite code (alias: /admin/invites/delete)
     POST /admin/feedback/invites/clear     - Clear used/expired/revoked or all invite codes (alias: /admin/invites/clear)
     GET  /admin/operations                 - Aggregate service health and in-memory counters (admin only)
     GET  /api/feedback/health, /health     - Liveness
     GET  /api/feedback/ready, /ready       - Local readiness
     POST /admin/app/upload                 - Upload signed APK to FEEDBACK_DATA_DIR/downloads/ with SHA-256 verification
     POST /admin/app/latest                 - Publish/update latest Android release metadata (JSON or form)

Environment variables:
  FEEDBACK_BIND               Bind host (default: 127.0.0.1)
  FEEDBACK_PORT               Bind port (default: 4534)
  FEEDBACK_DATA_DIR           Data directory (default: /var/lib/starchord-feedback)
  ADMIN_TOKEN_FILE            Private admin login and emergency management credential
  PUBLISH_TOKEN_FILE          Separate Bearer credential for POST /admin/app/upload and /admin/app/latest
  WEBHOOK_URL_FILE            Optional protected webhook configuration file
  FEEDBACK_PROXY_MODE         caddy (loopback default), cloudflared or direct
  RATE_LIMIT_MAX              Max feedback submissions per IP per window (default: 5)
  RATE_LIMIT_WINDOW           Feedback rate-limit window in seconds (default: 600)
  WEBHOOK_URL                 Optional outbound webhook URL (DingTalk / Feishu / WeCom / Generic)

  LIBRARY_BASE_URL            Public Navidrome URL pushed to clients via /api/client-config
  LIBRARY_NAME                Display name for the built-in cloud library (default: 星弦云曲库)
  NAVIDROME_INTERNAL_URL      Local Navidrome URL used by backend for user creation (default: http://127.0.0.1:4533)
  NAVIDROME_ADMIN_USER        Navidrome admin username (VPS-only secret, never exposed)
  NAVIDROME_ADMIN_PASS        Navidrome admin password (VPS-only secret, never exposed)
  NAVIDROME_LIBRARY_IDS       Unset uses defaultNewUsers. Otherwise require a non-empty CSV of positive library IDs.
  INVITE_CODE                 Optional static reusable invite code(s), comma-separated (leave empty to use only DB one-time codes)
  INVITE_CODE_REQUIRED        Whether registration requires an invite code (default: true; set false only for open registration)
  REGISTRATION_ENABLED        Explicit true/false override (default: true when NAVIDROME_ADMIN_USER & PASS are set)
  REGISTER_RATE_LIMIT_MAX     Max registration attempts per IP per window (default: 5)
  REGISTER_RATE_LIMIT_WINDOW  Registration rate-limit window in seconds (default: 3600)

  ACCOUNT_MAIL_CONFIG        Private SMTP settings JSON for optional verified recovery mail
  STARCHORD_PORTAL_BASE_URL   Explicit HTTPS portal origin for local /downloads/ APKs
  STARCHORD_APK_ORIGINS       Comma-separated extra trusted HTTPS origins (e.g. Cloudflare R2)
  APP_LATEST_VERSION_CODE     Optional env fallback for /api/app/latest when app_release.json is absent
  APP_LATEST_VERSION_NAME     Optional env fallback versionName
  APP_LATEST_DOWNLOAD_URL     Optional env fallback APK URL (Cloudflare R2 / VPS / mirror)
  APP_LATEST_SHA256           Required digest when using an env fallback release
  APP_LATEST_SIZE_BYTES       Byte length for an env fallback release
  APP_LATEST_NOTES            Optional env fallback release notes
  APP_LATEST_FORCE            Optional env fallback forceUpdate (true/false)
"""

import argparse
import collections
import datetime
import hashlib
import hmac
import html
import http.client
import http.cookies
import ipaddress
import json
import os
import queue
import re
import secrets
import shutil
import socket
import sqlite3
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from contextlib import closing, contextmanager
from functools import lru_cache
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

BIND_HOST = os.environ.get("FEEDBACK_BIND", "127.0.0.1")
BIND_PORT = int(os.environ.get("FEEDBACK_PORT", "4534"))
DATA_DIR = os.environ.get("FEEDBACK_DATA_DIR", "/var/lib/starchord-feedback")


def read_secret_file(variable: str) -> str:
    path = os.environ.get(variable)
    if not path:
        return ""
    file = Path(path)
    if not file.is_file() or file.is_symlink() or (os.name == "posix" and file.stat().st_mode & 0o077):
        raise ValueError(f"{variable} must name a private regular file")
    value = file.read_text(encoding="utf-8").strip()
    if not value or not value.isascii() or not value.isprintable() or " " in value:
        raise ValueError(f"{variable} contains an invalid secret")
    return value


def load_credentials() -> tuple[str, str]:
    admin = read_secret_file("ADMIN_TOKEN_FILE")
    publisher = read_secret_file("PUBLISH_TOKEN_FILE")
    if any(value and len(value) < 32 for value in (admin, publisher)):
        raise ValueError("Portal credentials require at least 32 characters")
    if admin and admin == publisher:
        raise ValueError("Admin and publishing credentials must be different")
    return admin, publisher


ADMIN_TOKEN, PUBLISH_TOKEN = load_credentials()
SESSION_COOKIE = "__Secure-starchord-admin"
SESSION_TTL = 20 * 60
_sessions: dict[str, tuple[float, str]] = {}
_session_lock = threading.Lock()

PROXY_MODE = os.environ.get("FEEDBACK_PROXY_MODE", "caddy" if BIND_HOST in ("127.0.0.1", "::1") else "direct")
if PROXY_MODE not in {"caddy", "cloudflared", "direct"}:
    raise SystemExit("FEEDBACK_PROXY_MODE must be caddy, cloudflared or direct")
MAX_RATE_BUCKETS = 4096
RATE_LIMIT_MAX = int(os.environ.get("RATE_LIMIT_MAX", "5"))
RATE_LIMIT_WINDOW = int(os.environ.get("RATE_LIMIT_WINDOW", "600"))
WEBHOOK_URL = os.environ.get("WEBHOOK_URL", "").strip() or read_secret_file("WEBHOOK_URL_FILE")

LIBRARY_BASE_URL = os.environ.get("LIBRARY_BASE_URL", "").strip().rstrip("/")
LIBRARY_NAME = os.environ.get("LIBRARY_NAME", "星弦云曲库").strip() or "星弦云曲库"
NAVIDROME_INTERNAL_URL = os.environ.get("NAVIDROME_INTERNAL_URL", "http://127.0.0.1:4533").strip().rstrip("/")
NAVIDROME_ADMIN_USER = os.environ.get("NAVIDROME_ADMIN_USER", "").strip()
NAVIDROME_ADMIN_PASS = os.environ.get("NAVIDROME_ADMIN_PASS", "").strip()
NAVIDROME_LIBRARY_IDS_RAW = os.environ.get("NAVIDROME_LIBRARY_IDS")
STATIC_INVITE_CODES = [c.strip() for c in os.environ.get("INVITE_CODE", "").split(",") if c.strip()]
_INVITE_REQ_ENV = os.environ.get("INVITE_CODE_REQUIRED", "true").strip().lower()
INVITE_CODE_REQUIRED = _INVITE_REQ_ENV not in ("0", "false", "no", "off")

_REG_ENV = os.environ.get("REGISTRATION_ENABLED", "").strip().lower()
if _REG_ENV in ("1", "true", "yes", "on"):
    REGISTRATION_ENABLED = bool(NAVIDROME_ADMIN_USER and NAVIDROME_ADMIN_PASS)
elif _REG_ENV in ("0", "false", "no", "off"):
    REGISTRATION_ENABLED = False
else:
    REGISTRATION_ENABLED = bool(NAVIDROME_ADMIN_USER and NAVIDROME_ADMIN_PASS)

REGISTER_RATE_LIMIT_MAX = int(os.environ.get("REGISTER_RATE_LIMIT_MAX", "5"))
REGISTER_RATE_LIMIT_WINDOW = int(os.environ.get("REGISTER_RATE_LIMIT_WINDOW", "3600"))

MAX_PUBLIC_BODY_BYTES = 8192
MAX_ADMIN_BODY_BYTES = 32768
MAX_APK_UPLOAD_BYTES = 64 * 1024 * 1024
MAX_REJECT_DRAIN_BYTES = 1024 * 1024
REJECT_DRAIN_TIMEOUT = 0.25
KEEP_APKS_COUNT = max(int(os.environ.get("KEEP_APKS_COUNT", "3")), 1)
USERNAME_PATTERN = re.compile(r"^[A-Za-z0-9_.-]{3,32}$")
RESERVED_USERNAMES = {"admin", "administrator", "root", "system", "starchord", "navidrome", "support", "null", "undefined"}
APK_NAME_PATTERN = re.compile(r"^[A-Za-z0-9._-]+\.apk$")
# Unambiguous uppercase alphabet (excludes 0/O/1/I) for comfortable phone typing
INVITE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

DOWNLOADS_DIR = os.path.join(DATA_DIR, "downloads")
DB_PATH = os.path.join(DATA_DIR, "feedback.db")
JSONL_PATH = os.path.join(DATA_DIR, "feedback.jsonl")
RELEASE_JSON_PATH = os.path.join(DATA_DIR, "app_release.json")

_db_lock = threading.Lock()
_release_lock = threading.Lock()
_rate_lock = threading.Lock()
_ip_hits: dict[str, collections.deque[float]] = {}
_register_hits: dict[str, collections.deque[float]] = {}


def utc_now_str(offset_hours: int = 0) -> str:
    dt = datetime.datetime.now(datetime.timezone.utc)
    if offset_hours:
        dt = dt + datetime.timedelta(hours=offset_hours)
    return dt.strftime("%Y-%m-%d %H:%M:%S")


@contextmanager
def database():
    # The SQLite transaction context alone leaves the file handle open until GC.
    with closing(sqlite3.connect(DB_PATH)) as conn, conn:
        yield conn


def init_db() -> None:
    os.makedirs(DOWNLOADS_DIR, exist_ok=True)
    with database() as conn:
        conn.execute("BEGIN IMMEDIATE")
        conn.execute("""CREATE TABLE IF NOT EXISTS recovery_mail (
            account TEXT PRIMARY KEY, uid TEXT NOT NULL, created TEXT NOT NULL, mailbox TEXT NOT NULL
        )""")
        # Never infer ownership from an APK filename in an existing downloads directory.
        conn.execute(
            """CREATE TABLE IF NOT EXISTS managed_apks (
                filename TEXT PRIMARY KEY, size_bytes INTEGER NOT NULL, sha256 TEXT NOT NULL
            )"""
        )
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS feedback (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                created_at TEXT NOT NULL,
                client_ip TEXT NOT NULL,
                type TEXT NOT NULL,
                title TEXT NOT NULL,
                detail TEXT NOT NULL,
                contact TEXT NOT NULL,
                app_version TEXT NOT NULL,
                android_version TEXT NOT NULL,
                device_model TEXT NOT NULL,
                current_track TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'open'
            )
            """
        )
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS invite_codes (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                code TEXT NOT NULL UNIQUE,
                note TEXT NOT NULL DEFAULT '',
                max_uses INTEGER NOT NULL DEFAULT 1,
                used_count INTEGER NOT NULL DEFAULT 0,
                created_at TEXT NOT NULL,
                expires_at TEXT NOT NULL DEFAULT '',
                last_used_at TEXT NOT NULL DEFAULT '',
                used_by TEXT NOT NULL DEFAULT '',
                revoked INTEGER NOT NULL DEFAULT 0
            )
            """
        )
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS registration_pending (
                username TEXT PRIMARY KEY COLLATE NOCASE,
                invite_id INTEGER UNIQUE,
                user_id TEXT NOT NULL DEFAULT '',
                library_ids TEXT NOT NULL,
                stage TEXT NOT NULL,
                created_at TEXT NOT NULL
            )
            """
        )
        # Preserve all legacy rows including mixed-case or ambiguous invite codes.
        try:
            conn.execute("CREATE UNIQUE INDEX IF NOT EXISTS invite_code_nocase ON invite_codes(code COLLATE NOCASE)")
        except sqlite3.IntegrityError:
            conn.execute("CREATE INDEX IF NOT EXISTS invite_code_nocase ON invite_codes(code COLLATE NOCASE)")
        if "request_id" not in {r[1] for r in conn.execute("PRAGMA table_info(registration_pending)")}:
            conn.execute("ALTER TABLE registration_pending ADD COLUMN request_id TEXT")
        conn.execute("UPDATE registration_pending SET request_id=lower(hex(randomblob(16))) WHERE request_id IS NULL")
        conn.execute("CREATE UNIQUE INDEX IF NOT EXISTS pending_id ON registration_pending(request_id)")
        conn.execute("""CREATE TABLE IF NOT EXISTS registration_results (
            request_id TEXT PRIMARY KEY, username TEXT NOT NULL, status INTEGER NOT NULL, settled_at TEXT NOT NULL)""")
        conn.execute("""CREATE TABLE IF NOT EXISTS feedback_requests (
            request_id TEXT PRIMARY KEY, feedback_id INTEGER NOT NULL)""")
        conn.execute("""CREATE TABLE IF NOT EXISTS feedback_export (
            singleton INTEGER PRIMARY KEY CHECK(singleton=1), revision INTEGER NOT NULL, exported INTEGER NOT NULL)""")
        conn.execute("INSERT OR IGNORE INTO feedback_export VALUES(1, 1, 0)")


def request_key(data: dict) -> str:
    if "requestId" not in data:
        return str(uuid.uuid4())
    value = data["requestId"]
    if not isinstance(value, str) or str(uuid.UUID(value)) != value.lower():
        raise ValueError("Invalid request id")
    return value.lower()


# Only fixed categories. Never record URLs, client addresses, exceptions or request fields.
_events = collections.Counter()
_last_log = {}
_events_lock = threading.Lock()


def record_event(category: str, *, failure: bool = True):
    with _events_lock:
        _events[category] += 1
        now = time.monotonic()
        if not failure or now - _last_log.get(category, -60.0) < 60:
            return
        _last_log[category] = now
    print(f"{utc_now_str()} UTC portal {category}", flush=True)


class BackgroundJobs:
    """One worker per queue. Export requests coalesce, webhook delivery stays bounded."""
    def __init__(self, name: str, capacity: int):
        self.name = name
        self.tasks = queue.Queue(capacity)
        self.lock = threading.Lock()
        self.started = False

    def submit(self, task, *, coalesce=False):
        with self.lock:
            if not self.started:
                try:
                    threading.Thread(name=self.name, target=self.run, daemon=True).start()
                except RuntimeError:
                    record_event(self.name + ".unavailable")
                    return
                self.started = True
            try:
                self.tasks.put_nowait(task)
            except queue.Full:
                if not coalesce:
                    record_event(self.name + ".full")
                return False
            return True

    def run(self):
        while True:
            job = self.tasks.get()
            try:
                job()
            except Exception:
                record_event(self.name + ".failed")
            finally:
                self.tasks.task_done()

    def join(self):
        self.tasks.join()


export_jobs = BackgroundJobs("feedback.export", 1)
webhook_jobs = BackgroundJobs("feedback.webhook", 64)


def mark_export_dirty(conn):
    conn.execute("UPDATE feedback_export SET revision=revision+1 WHERE singleton=1")


def write_export(conn, out):
    last = 0
    conn.row_factory = sqlite3.Row
    while True:
        rows = conn.execute(
            """SELECT id, created_at, type, title, detail, contact, app_version, android_version,
                      device_model, current_track, status FROM feedback WHERE id>? ORDER BY id LIMIT 128""",
            (last,),
        ).fetchall()
        if not rows:
            return
        for row in rows:
            out.write(json.dumps(dict(row), ensure_ascii=False) + "\n")
        last = rows[-1]["id"]


def rebuild_jsonl() -> bool:
    # Page reads do not hold a long transaction. Publish only if the database revision still matches.
    with database() as conn:
        revision = conn.execute("SELECT revision FROM feedback_export").fetchone()[0]
        tmp = None
        try:
            with tempfile.NamedTemporaryFile("w", encoding="utf-8", delete=False, dir=Path(JSONL_PATH).parent,
                                             prefix=".feedback-", suffix=".tmp") as out:
                tmp = Path(out.name)
                write_export(conn, out)
                out.flush()
                os.fsync(out.fileno())
            conn.execute("BEGIN IMMEDIATE")
            updated = conn.execute("UPDATE feedback_export SET exported=? WHERE revision=?", (revision, revision))
            if updated.rowcount != 1:
                return False
            os.replace(tmp, JSONL_PATH)
            tmp = None
            return True
        finally:
            if tmp is not None:
                tmp.unlink(missing_ok=True)


def schedule_export():
    export_jobs.submit(rebuild_jsonl, coalesce=True)


INVITE_LOOKUP = """SELECT i.*, p.username AS pending_user FROM invite_codes i
                   LEFT JOIN registration_pending p ON p.invite_id = i.id
                   WHERE i.code = ? COLLATE NOCASE LIMIT 2"""


def _generate_random_invite_code() -> str:
    p1 = "".join(secrets.choice(INVITE_ALPHABET) for _ in range(4))
    p2 = "".join(secrets.choice(INVITE_ALPHABET) for _ in range(4))
    return f"SC-{p1}-{p2}"


def create_invite_codes(count: int = 1, max_uses: int = 1, expires_hours: int = 72, note: str = "") -> list[dict]:
    safe_count = min(max(int(count), 1), 20)
    safe_max_uses = min(max(int(max_uses), 1), 100)
    safe_hours = min(max(int(expires_hours), 0), 24 * 365)
    safe_note = str(note or "").strip()[:80]
    created_at = utc_now_str()
    expires_at = utc_now_str(offset_hours=safe_hours) if safe_hours > 0 else ""

    created: list[dict] = []
    with _db_lock, database() as conn:
        for _ in range(safe_count):
            for _attempt in range(10):
                code = _generate_random_invite_code()
                try:
                    cur = conn.execute(
                        """
                        INSERT INTO invite_codes (code, note, max_uses, used_count, created_at, expires_at)
                        VALUES (?, ?, ?, 0, ?, ?)
                        """,
                        (code, safe_note, safe_max_uses, created_at, expires_at),
                    )
                    created.append(
                        {
                            "id": cur.lastrowid,
                            "code": code,
                            "note": safe_note,
                            "max_uses": safe_max_uses,
                            "used_count": 0,
                            "created_at": created_at,
                            "expires_at": expires_at,
                            "last_used_at": "",
                            "used_by": "",
                            "revoked": 0,
                        }
                    )
                    break
                except sqlite3.IntegrityError:
                    continue
        conn.commit()
    return created


def list_invite_codes(limit: int = 100) -> list[dict]:
    now = utc_now_str()
    with _db_lock, database() as conn:
        conn.row_factory = sqlite3.Row
        rows = conn.execute(
            """SELECT i.*, p.username AS pending_user FROM invite_codes i
               LEFT JOIN registration_pending p ON p.invite_id = i.id ORDER BY i.id DESC LIMIT ?""",
            (min(max(int(limit), 1), 500),),
        ).fetchall()
    result = []
    for r in rows:
        item = dict(r)
        item["state"] = _invite_code_state(item, now)
        item.pop("pending_user", None)
        result.append(item)
    return result


def _invite_code_state(item: dict, now: str) -> str:
    if item.get("pending_user"):
        return "pending"
    if item.get("revoked"):
        return "revoked"
    if int(item.get("used_count", 0)) >= int(item.get("max_uses", 1)):
        return "used"
    exp = str(item.get("expires_at") or "").strip()
    if exp and exp <= now:
        return "expired"
    return "active"


def check_invite_code(candidate: str) -> tuple[bool, str, int | None]:
    if not INVITE_CODE_REQUIRED:
        return True, "", None
    cleaned = candidate.strip()
    if not cleaned:
        return False, "请输入邀请码", None
    if any(hmac.compare_digest(cleaned.encode(), code.encode()) for code in STATIC_INVITE_CODES):
        return True, "", None

    with database() as conn:
        conn.row_factory = sqlite3.Row
        rows = conn.execute(INVITE_LOOKUP, (cleaned,)).fetchall()
    if len(rows) != 1:
        return False, "邀请码不正确，请联系服主获取有效邀请码", None
    row = rows[0]
    state = _invite_code_state(dict(row), utc_now_str())
    errors = {
        "pending": "该邀请码有正在处理的注册，请稍后再试或联系服主",
        "revoked": "该邀请码已被作废，请联系服主重新获取",
        "used": "该邀请码已被使用，请联系服主获取新邀请码",
        "expired": "该邀请码已过期，请联系服主获取新邀请码",
    }
    if state in errors:
        return False, errors[state], None
    return True, "", row["id"]


def registration_message(status: int) -> str:
    return {200: "注册成功，正在连接曲库…", 400: "曲库拒绝创建账号，请检查注册信息",
            409: "该用户名已被注册，请换一个试试", 503: "注册结果待核对，请联系服主，勿重复提交"}[status]


def registration_receipt(request_id: str, username: str) -> int | None:
    with database() as conn:
        row = conn.execute("""SELECT username, status FROM registration_results WHERE request_id=?
                              UNION ALL
                              SELECT username, 503 FROM registration_pending WHERE request_id=?""",
                           (request_id, request_id)).fetchone()
    if row is None:
        return None
    return row[1] if row[0] == username else 409


def begin_registration(username: str, invite_id: int | None, ids: list[int], request_id: str | None = None) -> bool:
    # Recheck after the network preflight. A pending row guards both the name and dynamic code.
    with _db_lock, database() as conn:
        conn.execute("BEGIN IMMEDIATE")
        request_id = request_id or str(uuid.uuid4())
        if conn.execute("SELECT 1 FROM registration_results WHERE request_id=?", (request_id,)).fetchone():
            return False
        if invite_id is not None:
            valid = conn.execute(
                """SELECT 1 FROM invite_codes WHERE id = ? AND revoked = 0 AND used_count < max_uses
                   AND (expires_at = '' OR expires_at > ?)""", (invite_id, utc_now_str())
            ).fetchone()
            if not valid:
                return False
        cur = conn.execute(
            """INSERT INTO registration_pending (username, invite_id, library_ids, stage, created_at, request_id)
               VALUES (?, ?, ?, 'creating', ?, ?) ON CONFLICT DO NOTHING""",
            (username, invite_id, json.dumps(ids), utc_now_str(), request_id),
        )
        return cur.rowcount == 1


def registration_stage(username: str, uid: str, stage: str, request_id: str) -> None:
    previous = {"activating": "authorizing", "authorizing": "creating"}[stage]
    with _db_lock, database() as conn:
        cur = conn.execute(
            """UPDATE registration_pending SET user_id=?, stage=?
               WHERE username=? AND request_id=? AND stage=? AND (user_id='' OR user_id=?)""",
            (uid, stage, username, request_id, previous, uid),
        )
        if cur.rowcount != 1:
            raise sqlite3.IntegrityError("Missing pending registration")


def finish_registration(username: str, *, activated: bool, request_id: str, rejected: int = 409,
                        expected: dict | None = None) -> None:
    # Keep the pending row if the local debit fails after the remote password change.
    with _db_lock, database() as conn:
        conn.execute("BEGIN IMMEDIATE")
        conn.row_factory = sqlite3.Row
        row = conn.execute("SELECT * FROM registration_pending WHERE username=? AND request_id=?",
                           (username, request_id)).fetchone()
        if not row or (expected is not None and dict(row) != expected):
            raise sqlite3.IntegrityError("Unexpected registration state")
        if activated and row["stage"] != "activating":
            raise sqlite3.IntegrityError("Account activation not attempted")
        if activated and row["invite_id"] is not None:
            cur = conn.execute(
                """UPDATE invite_codes SET used_count = used_count + 1, last_used_at = ?,
                       used_by = substr(CASE WHEN used_by = '' THEN ? ELSE used_by || ', ' || ? END, 1, 240)
                   WHERE id = ? AND used_count < max_uses AND revoked = 0""",
                (utc_now_str(), username, username, row["invite_id"]),
            )
            if cur.rowcount != 1:
                raise sqlite3.IntegrityError("Invite unavailable")
        conn.execute("INSERT INTO registration_results VALUES(?,?,?,?)",
                     (request_id, username, 200 if activated else rejected, utc_now_str()))
        conn.execute("DELETE FROM registration_pending WHERE request_id=?", (request_id,))


def _check_bucket_rate_limit(
    buckets: dict[str, collections.deque[float]],
    key: str,
    limit: int,
    window_sec: int,
) -> bool:
    with _rate_lock:
        now = time.monotonic()
        # Keys are ordered by last accepted use. Reject overflow rather than evict live limits.
        while buckets:
            oldest = next(iter(buckets))
            if now - buckets[oldest][-1] < window_sec:
                break
            del buckets[oldest]
        dq = buckets.get(key)
        if dq is None:
            if len(buckets) >= MAX_RATE_BUCKETS:
                return False
            dq = collections.deque()
        while dq and now - dq[0] >= window_sec:
            dq.popleft()
        if len(dq) >= limit:
            return False
        dq.append(now)
        buckets.pop(key, None)
        buckets[key] = dq
        return True


def check_rate_limit(client_ip: str) -> bool:
    return _check_bucket_rate_limit(_ip_hits, client_ip, RATE_LIMIT_MAX, RATE_LIMIT_WINDOW)


def check_register_rate_limit(client_ip: str) -> bool:
    return _check_bucket_rate_limit(_register_hits, client_ip, REGISTER_RATE_LIMIT_MAX, REGISTER_RATE_LIMIT_WINDOW)


def send_webhook_text_async(title: str, text: str, extra: dict | None = None) -> None:
    if not WEBHOOK_URL:
        return

    def _send() -> None:
        try:
            url_lower = WEBHOOK_URL.lower()
            if "open.feishu.cn" in url_lower or "open.larksuite.com" in url_lower:
                body = {"msg_type": "text", "content": {"text": text}}
            elif "oapi.dingtalk.com" in url_lower or "qyapi.weixin.qq.com" in url_lower:
                body = {"msgtype": "text", "text": {"content": text}}
            else:
                body = {"title": title, "body": text, "extra": extra or {}}

            req = urllib.request.Request(
                WEBHOOK_URL,
                data=json.dumps(body, ensure_ascii=False).encode("utf-8"),
                headers={"Content-Type": "application/json; charset=utf-8"},
                method="POST",
            )
            with urllib.request.urlopen(req, timeout=8):
                pass
        except Exception:
            record_event("feedback.webhook.failed")

    webhook_jobs.submit(_send)


def notify_webhook_async(record: dict) -> None:
    tag = "Bug 反馈" if record["type"] == "bug" else "缺歌登记"
    send_webhook_text_async(
        f"StarChord {tag}",
        f"[StarChord · {tag}] #{record['id']}",
        {"type": record["type"], "id": record["id"]},
    )


def save_feedback(client_ip: str, values: tuple, request_id: str | None) -> tuple[int | None, bool]:
    with database() as conn:
        conn.execute("BEGIN IMMEDIATE")
        if request_id:
            receipt = conn.execute("SELECT feedback_id FROM feedback_requests WHERE request_id=?",
                                   (request_id,)).fetchone()
            if receipt:
                old = conn.execute("""SELECT type, title, detail, contact, app_version, android_version,
                                      device_model, current_track FROM feedback WHERE id=?""", receipt).fetchone()
                # Retain only a tombstone for deleted records, never their text or contact details.
                return (receipt[0] if old == values else None), False
        cur = conn.execute("""INSERT INTO feedback
            (created_at, client_ip, type, title, detail, contact, app_version, android_version, device_model, current_track)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", (utc_now_str(), client_ip, *values))
        if request_id:
            conn.execute("INSERT INTO feedback_requests VALUES(?,?)", (request_id, cur.lastrowid))
        mark_export_dirty(conn)
        return cur.lastrowid, True


def feedback_preview(conn: sqlite3.Connection) -> dict:
    count, last_id = conn.execute("SELECT count(*), coalesce(max(id), 0) FROM feedback").fetchone()
    return {"count": count, "lastId": last_id}


def unique_fields(pairs: list) -> dict:
    fields = dict(pairs)
    if len(fields) != len(pairs):
        raise ValueError("Duplicate field")
    return fields


NO_RELEASE = {"versionCode": 0, "versionName": "", "notes": "", "downloadUrl": "",
              "sha256": "", "forceUpdate": False, "publishedAt": ""}


def apk_origin(value: str) -> str:
    """Match the build/publish HTTPS origin policy, including the effective port."""
    match = re.fullmatch(r"https://([A-Za-z0-9.-]+)(?::([0-9]{1,5}))?/?", value, re.ASCII | re.IGNORECASE)
    if not match or len(match[1]) > 253 or any(
        not re.fullmatch(r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?", part) for part in match[1].lower().split(".")
    ):
        raise ValueError("APK 来源须为有效 HTTPS 域名或 IPv4 地址")
    host, port = match[1].lower(), int(match[2] or 443)
    if re.fullmatch(r"[0-9]+|0x[a-f0-9]+", host.split(".")[-1]):
        try:
            ipaddress.IPv4Address(host)
        except ValueError:
            raise ValueError("APK 来源 IPv4 地址无效") from None
    if not 1 <= port <= 65535:
        raise ValueError("APK 来源端口无效")
    return f"https://{host}" + (f":{port}" if port != 443 else "")


def local_apk(url: str) -> Path | None:
    """Resolve only the portal's own files. Never fetch a remote URL on the server."""
    match = re.fullmatch(r"(https://[A-Za-z0-9.:-]+)((?:/[A-Za-z0-9._~-]+)+)", url, re.ASCII | re.IGNORECASE)
    if len(url) > 512 or not match or any(part in (".", "..") for part in match[2].split("/")):
        raise ValueError("请填写有效 HTTPS 下载直链，不附加查询参数或片段")
    origin = apk_origin(match[1])
    portal = os.environ.get("STARCHORD_PORTAL_BASE_URL", "").strip()
    portal = apk_origin(portal) if portal else ""
    origins = os.environ.get("STARCHORD_APK_ORIGINS", "").strip()
    extras = {apk_origin(v.strip()) for v in origins.split(",")} if origins else set()
    if origin != portal and origin not in extras:
        raise ValueError("APK 来源未列入允许的 HTTPS 站点")
    if origin == portal and match[2].startswith("/downloads/"):
        filename = match[2].removeprefix("/downloads/")
        if not APK_NAME_PATTERN.fullmatch(filename):
            raise ValueError("本站下载文件名无效")
        return Path(DOWNLOADS_DIR) / filename
    return None


@lru_cache(maxsize=8)
def _apk_hash(path: Path, identity: tuple) -> str:
    # Cache by inode, size and timestamps, never just by URL or filename.
    digest = hashlib.sha256()
    with path.open("rb") as apk:
        for chunk in iter(lambda: apk.read(65536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def apk_details(path: Path) -> tuple[int, str]:
    if path.is_symlink() or not path.is_file():
        raise ValueError("本站 APK 文件不存在或不是普通文件")
    info = path.stat()
    if not 0 < info.st_size <= MAX_APK_UPLOAD_BYTES:
        raise ValueError("本站 APK 不得为空或超过 64 MiB")
    return info.st_size, _apk_hash(path, (info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns))


def _release_source() -> dict | None:
    path = Path(RELEASE_JSON_PATH)
    if path.is_symlink():
        raise ValueError("版本清单不能为符号链接")
    if path.exists():
        raw = json.loads(path.read_text("utf-8"), object_pairs_hook=unique_fields)
        if not isinstance(raw, dict):
            raise ValueError("版本清单格式无效")
        return raw
    code = os.environ.get("APP_LATEST_VERSION_CODE", "").strip()
    if not code or code == "0":
        return None
    raw = {
        "versionCode": int(code),
        "versionName": os.environ.get("APP_LATEST_VERSION_NAME", ""),
        "notes": os.environ.get("APP_LATEST_NOTES", ""),
        "downloadUrl": os.environ.get("APP_LATEST_DOWNLOAD_URL", ""),
        "sha256": os.environ.get("APP_LATEST_SHA256", ""),
        "forceUpdate": os.environ.get("APP_LATEST_FORCE", "").strip().lower() in ("1", "true", "yes", "on"),
    }
    if "APP_LATEST_SIZE_BYTES" in os.environ:
        raw["sizeBytes"] = int(os.environ["APP_LATEST_SIZE_BYTES"])
    return raw


def validate_release(data: dict, *, publishing: bool) -> dict:
    code = data.get("versionCode")
    name = data.get("versionName")
    if (type(code) is not int or not 1 <= code <= 2_147_483_647
            or not isinstance(name, str) or not 1 <= len(name.strip()) <= 32):
        raise ValueError("请填写有效版本码和不超过 32 个字符的版本名")
    url = data.get("downloadUrl")
    if not isinstance(url, str):
        raise ValueError("缺少 APK 直链")
    path = local_apk(url)
    sha = data.get("sha256")
    if not isinstance(sha, str) or not re.fullmatch(r"[0-9A-Fa-f]{64}", sha):
        raise ValueError("请填写完整的 64 位十六进制 SHA-256")
    size = data.get("sizeBytes")
    if "sizeBytes" in data and (type(size) is not int or not 0 < size <= MAX_APK_UPLOAD_BYTES):
        raise ValueError("sizeBytes 须为正整数，最大 64 MiB")
    if path is not None:
        length, digest = apk_details(path)
        if sha.lower() != digest or (size is not None and size != length):
            raise ValueError("本站 APK 与所填 SHA-256 或大小不匹配")
        size = length
    elif publishing and size is None:
        raise ValueError("外部托管的 APK 必须填写文件字节数")
    force = data.get("forceUpdate", False)
    if not isinstance(force, bool):
        raise ValueError("forceUpdate 须为布尔值")
    record = {
        "versionCode": code, "versionName": name.strip(), "downloadUrl": url, "sha256": sha.lower(),
        "notes": str(data.get("notes") or "").strip()[:4000], "forceUpdate": force,
        "publishedAt": str(data.get("publishedAt") or ""),
    }
    # Legacy CDN manifests may omit length. The client still enforces the byte cap and hash.
    if size is not None:
        record["sizeBytes"] = size
    return record


def load_latest_release() -> dict:
    with _release_lock:
        raw = _release_source()
        return validate_release(raw, publishing=False) if raw is not None else NO_RELEASE


class ReleaseConflict(ValueError):
    pass


@contextmanager
def release_writer():
    # Serialize file mutations across portal processes as well as threads. Upload bodies are
    # streamed and verified before entering this short transaction.
    with _release_lock, database() as conn:
        conn.execute("BEGIN IMMEDIATE")
        yield conn


def _replace_release(record: dict, previous: dict | None) -> dict:
    # Store exactly one prior pointer in the same atomic rename. validate_release() only
    # exposes the public fields and strips any nested history supplied by a client.
    stored = dict(record)
    if previous is not None:
        stored["previousRelease"] = previous
    tmp = tempfile.NamedTemporaryFile("w", encoding="utf-8", dir=Path(RELEASE_JSON_PATH).parent,
                                      prefix=".release-", delete=False)
    try:
        with tmp:
            json.dump(stored, tmp, ensure_ascii=False, indent=2)
            tmp.flush()
            os.fsync(tmp.fileno())
        os.replace(tmp.name, RELEASE_JSON_PATH)
    finally:
        Path(tmp.name).unlink(missing_ok=True)
    return record


def save_latest_release(data: dict) -> dict:
    with release_writer():
        record = validate_release(data, publishing=True)
        raw = _release_source()
        current = validate_release(raw, publishing=False) if raw is not None else None
        if current is not None:
            if record["versionCode"] < current["versionCode"]:
                raise ReleaseConflict("版本码低于当前版本，已保留原清单")
            if record["versionCode"] == current["versionCode"]:
                if record["sha256"] != current["sha256"]:
                    raise ReleaseConflict("相同版本码对应不同 APK，请使用新版本码")
                return current
        record["publishedAt"] = utc_now_str()
        return _replace_release(record, current)


def backfill_release(expected: str) -> dict:
    """Offline only. The trusted build digest and the file on disk must agree."""
    with release_writer():
        data = _release_source()
        if (not Path(RELEASE_JSON_PATH).is_file() or not data or not isinstance(data.get("downloadUrl"), str)
                or local_apk(data["downloadUrl"]) is None):
            raise ValueError("仅支持已存在清单中本站托管的 APK")
        if data.get("sha256") not in (None, "") and str(data["sha256"]).lower() != expected.lower():
            raise ValueError("已有摘要与受信构建摘要不一致")
        record = validate_release({**data, "sha256": expected}, publishing=True)
        return _replace_release(record, data.get("previousRelease"))


def prune_apks(conn: sqlite3.Connection, uploaded: Path) -> None:
    # Only prune older, unchanged portal uploads. Pre-existing or manually copied files are
    # deliberately outside this registry. Missing or invalid metadata suspends cleanup.
    try:
        raw = _release_source()
        protected = {uploaded}
        if raw is not None:
            for item in (raw, raw.get("previousRelease")):
                if item is None:
                    continue
                if not isinstance(item, dict):
                    return
                path = local_apk(validate_release(item, publishing=False)["downloadUrl"])
                if path is not None:
                    protected.add(path)
        older = conn.execute(
            "SELECT filename, size_bytes, sha256 FROM managed_apks ORDER BY rowid DESC LIMIT -1 OFFSET ?",
            (KEEP_APKS_COUNT,),
        ).fetchall()
        for name, size, digest in older:
            if not APK_NAME_PATTERN.fullmatch(name):
                continue
            path = Path(DOWNLOADS_DIR) / name
            if path in protected:
                continue
            if path.is_file() and not path.is_symlink() and apk_details(path) == (size, digest):
                path.unlink()
            conn.execute("DELETE FROM managed_apks WHERE filename = ?", (name,))
    except (ValueError, OSError):
        # A failed cleanup must not invalidate a verified upload.
        return


class NoAdminRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def _navidrome_json_request(
    method: str,
    path: str,
    payload: dict | None = None,
    token: str | None = None,
) -> tuple[int, object, str | None]:
    url = f"{NAVIDROME_INTERNAL_URL}{path}"
    headers = {"Accept": "application/json"}
    data_bytes = None
    if payload is not None:
        headers["Content-Type"] = "application/json; charset=utf-8"
        data_bytes = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    if token:
        headers["x-nd-authorization"] = f"Bearer {token}"

    req = urllib.request.Request(url, data=data_bytes, headers=headers, method=method)
    try:
        with urllib.request.build_opener(NoAdminRedirect).open(req, timeout=10) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            refreshed = resp.headers.get("x-nd-authorization") or token
            if refreshed and refreshed.lower().startswith("bearer "):
                refreshed = refreshed[7:].strip()
            parsed = json.loads(raw) if raw.strip() else {}
            if path in ("/api/user", "/api/library") and method == "GET":
                total = resp.headers.get("x-total-count")
                if not isinstance(parsed, list) or total is None or int(total) != len(parsed):
                    raise ValueError("Incomplete Navidrome list")
            return resp.status, parsed, refreshed
    except urllib.error.HTTPError as err:
        with err:
            raw = err.read().decode("utf-8", errors="replace")
        try:
            parsed = json.loads(raw) if raw.strip() else {"error": raw}
        except Exception:
            parsed = {"error": raw}
        return err.code, parsed, token


class NavidromeAdmin:
    def __init__(self):
        status, body, _ = _navidrome_json_request(
            "POST", "/auth/login", {"username": NAVIDROME_ADMIN_USER, "password": NAVIDROME_ADMIN_PASS}
        )
        if (status != 200 or not isinstance(body, dict) or body.get("isAdmin") is not True
                or not isinstance(body.get("token"), str) or not body["token"].strip()):
            raise ValueError("Administrator login failed")
        self.token = body["token"].strip()

    def request(self, method: str, path: str, payload: dict | None = None):
        status, body, refreshed = _navidrome_json_request(method, path, payload, self.token)
        if refreshed:
            self.token = refreshed
        if status not in (200, 201):
            raise UpstreamError(status, body)
        return body


class UpstreamError(Exception):
    def __init__(self, status, body):
        super().__init__(f"Upstream HTTP {status}")
        self.status = status
        self.body = body


def library_ids(libraries: list) -> set[int]:
    if not isinstance(libraries, list):
        raise ValueError("Expected a list of libraries")
    ids = set()
    for library in libraries:
        key = library.get("id") if isinstance(library, dict) else None
        if type(key) is not int or key <= 0 or key in ids:
            raise ValueError("Invalid or duplicate library ID")
        ids.add(key)
    return ids


def catalog_policy(catalog: list) -> tuple[set[int], list[int]]:
    available = library_ids(catalog)
    if any(type(lib.get("defaultNewUsers")) is not bool for lib in catalog):
        raise ValueError("Missing default library policy")
    defaults = sorted(lib["id"] for lib in catalog if lib["defaultNewUsers"])
    return available, defaults


def registration_libraries(available: set[int], defaults: list[int]) -> list[int]:
    if NAVIDROME_LIBRARY_IDS_RAW is None:
        selected = defaults
    else:
        parts = [part.strip() for part in NAVIDROME_LIBRARY_IDS_RAW.split(",")]
        if not all(re.fullmatch(r"[1-9][0-9]{0,18}", part) for part in parts):
            raise ValueError("Invalid NAVIDROME_LIBRARY_IDS")
        selected = sorted(int(part) for part in parts)
    if not selected or len(set(selected)) != len(selected) or not available.issuperset(selected):
        raise ValueError("Missing, duplicate or unknown target libraries")
    return selected


def check_account(user: dict, uid: str, username: str) -> None:
    if (not isinstance(user, dict) or user.get("id") != uid or user.get("userName") != username
            or user.get("isAdmin") is not False):
        raise ValueError("Unexpected account identity")


def create_navidrome_user(username: str, password: str, display_name: str = "",
                          invite_id: int | None = None, request_id: str | None = None) -> tuple[bool, int, str]:
    request_id = request_id or str(uuid.uuid4())
    if not (NAVIDROME_ADMIN_USER and NAVIDROME_ADMIN_PASS):
        return False, 503, "服务端尚未配置曲库注册能力"

    try:
        admin = NavidromeAdmin()
        catalog = admin.request("GET", "/api/library")
    except (UpstreamError, OSError, ValueError, http.client.HTTPException):
        return False, 502, "无法核对曲库配置，请联系服主"
    try:
        ids = registration_libraries(*catalog_policy(catalog))
    except ValueError:
        return False, 503, "新用户曲库配置无效，请联系服主"
    try:
        if not begin_registration(username, invite_id, ids, request_id):
            return False, 409, "用户名或邀请码正在处理或已失效，请联系服主"
    except sqlite3.Error:
        return False, 503, "暂时无法记录注册申请，请稍后再试"

    profile = {"userName": username, "name": (display_name or username).strip()[:48], "isAdmin": False}
    try:
        # Navidrome grants its own defaults at creation. Only activate the chosen password
        # after both the association response and a separate read confirm the desired set.
        try:
            created = admin.request("POST", "/api/user", dict(profile, password=secrets.token_urlsafe(32)))
        except UpstreamError as err:
            if err.status not in (400, 409, 422):
                raise
            errors = err.body.get("errors") if isinstance(err.body, dict) else None
            taken = err.status == 409 or (isinstance(errors, dict) and errors.get("userName") == "ra.validation.unique")
            status = 409 if taken else 400
            finish_registration(username, activated=False, request_id=request_id, rejected=status)
            return False, status, registration_message(status)

        uid = created.get("id") if isinstance(created, dict) else None
        if not isinstance(uid, str) or not re.fullmatch(r"[a-zA-Z0-9_-]{1,128}", uid):
            raise ValueError("Missing new user ID")
        registration_stage(username, uid, "authorizing", request_id)
        path = f"/api/user/{uid}"
        check_account(admin.request("GET", path), uid, username)
        assigned = admin.request("PUT", path + "/library", {"libraryIds": ids})
        actual = admin.request("GET", path + "/library")
        if library_ids(assigned) != set(ids) or library_ids(actual) != set(ids):
            raise ValueError("Library assignment mismatch")
        registration_stage(username, uid, "activating", request_id)
        activated = admin.request("PUT", path, dict(profile, password=password))
        check_account(activated, uid, username)
        if library_ids(activated.get("libraries")) != set(ids):
            raise ValueError("Unexpected libraries after activation")
        finish_registration(username, activated=True, request_id=request_id)
    except (UpstreamError, OSError, ValueError, http.client.HTTPException, sqlite3.Error):
        return False, 503, registration_message(503)
    return True, 200, registration_message(200)



# Account recovery is a separate, opt-in mailbox, never inferred from Navidrome's
# optional profile email. Bind to a stable user ID, not just a reusable name.
class AccountProblem(Exception):
    def __init__(self, message, status=400):
        super().__init__(message)
        self.status = status


class MailDisabled(AccountProblem):
    def __init__(self):
        super().__init__("暂未启用邮件验证，请联系曲库管理员", 503)


def mailbox(value):
    local, sep, domain = value.strip().partition("@")
    if (not sep or len(local) > 64 or len(value) > 254 or not local
            or not re.fullmatch(r"[a-zA-Z0-9_+.%'-]+", local)
            or local.startswith(".") or local.endswith(".") or ".." in local
            or "." not in domain or not all(re.fullmatch(r"[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?", label)
                                             for label in domain.split("."))):
        raise AccountProblem("请填写有效的邮箱地址")
    return local + "@" + domain.lower()


def mail_settings():
    path = os.environ.get("ACCOUNT_MAIL_CONFIG", "")
    if not path:
        raise MailDisabled()
    try:
        file = Path(path)
        if not file.is_file() or file.is_symlink() or (os.name == "posix" and file.stat().st_mode & 0o077):
            raise MailDisabled()
        settings = json.loads(file.read_text(encoding="utf-8"), object_pairs_hook=unique_fields)
        for k in ("host", "user", "password", "from", "secret"):
            if not isinstance(settings[k], str) or not settings[k].strip():
                raise MailDisabled()
        if (settings["tls"] not in ("ssl", "starttls") or type(settings["port"]) is not int
                or not 1 <= settings["port"] <= 65535
                or not re.fullmatch(r"[0-9a-fA-F]{64}", settings["secret"])):
            raise MailDisabled()
        settings["from"] = mailbox(settings["from"])
        return settings
    except (KeyError, TypeError, ValueError, AccountProblem, OSError):
        raise MailDisabled() from None


def send_account_mail(settings, destination, purpose, code):
    import smtplib
    import ssl
    from email.message import EmailMessage
    action = "绑定找回邮箱" if purpose == "bind" else "重置密码"
    msg = EmailMessage()
    msg["Subject"] = "星弦 · " + action
    msg["From"], msg["To"] = settings["from"], destination
    msg.set_content(f"你正在{action}，验证码为 {code}。10 分钟内有效，仅可使用一次。\n"
                    "请勿转发验证码。如果你没有发起操作，请忽略此邮件。")
    context = ssl.create_default_context()
    args = (settings["host"], settings["port"])
    smtp = (smtplib.SMTP_SSL(*args, timeout=10, context=context)
            if settings["tls"] == "ssl" else smtplib.SMTP(*args, timeout=10))
    with smtp:
        if settings["tls"] == "starttls":
            smtp.starttls(context=context)
        smtp.login(settings["user"], settings["password"])
        smtp.send_message(msg)


def account_digest(settings, *parts):
    raw = json.dumps(parts, ensure_ascii=False, separators=(",", ":")).encode()
    return hmac.new(bytes.fromhex(settings["secret"]), raw, hashlib.sha256).hexdigest()


_account_limits = {}
_mail_limits = {}
_mail_hour = {}
_account_locks = [threading.Lock() for _ in range(64)]
_code_lock = threading.Lock()
_codes = {}
_mail_jobs = BackgroundJobs("account.mail", 32)
_INVALID_CODE = "验证码无效或已过期，请重新获取"
_BAD_LOGIN = "请核对普通曲库账号及当前密码"
_MAIL_SENT = "如账号与已验证邮箱匹配，验证码将发至该邮箱。未绑定请联系管理员"


def binding_for(key):
    with database() as conn:
        return conn.execute("SELECT uid, created, mailbox FROM recovery_mail WHERE account=?", (key,)).fetchone()


def account_lock(key):
    return _account_locks[int(hashlib.sha256(key.encode()).hexdigest()[:4], 16) % len(_account_locks)]


def issue_mail(settings, key, purpose, destination, identity):
    # Keep only a keyed verifier in RAM. Restarting the service invalidates all codes.
    marker = account_digest(settings, "mail", destination)
    code = f"{secrets.randbelow(100_000_000):08d}"
    slot = (key, purpose)
    now = time.monotonic()
    with _code_lock:
        for expired in [k for k, v in _codes.items() if v[0] <= now]:
            del _codes[expired]
        if len(_codes) >= 1024:
            raise AccountProblem("邮件队列繁忙，请稍后重试", 503)
        _codes[slot] = (now + 600, identity, marker, account_digest(settings, key, purpose, marker, code), 5)

    def deliver():
        with _code_lock:
            saved = _codes.get(slot)
            if not saved or saved[0] != now + 600 or saved[0] <= time.monotonic():
                return
        try:
            send_account_mail(settings, destination, purpose, code)
        except Exception:
            with _code_lock:
                if _codes.get(slot, (None,))[0] == saved[0]:
                    del _codes[slot]
            raise

    if not _mail_jobs.submit(deliver):
        with _code_lock:
            _codes.pop(slot, None)
        raise AccountProblem("邮件队列繁忙，请稍后重试", 503)


def consume_mail(settings, key, purpose, destination, code):
    slot = (key, purpose)
    marker = account_digest(settings, "mail", destination)
    with _code_lock:
        entry = _codes.get(slot)
        if entry is None or entry[0] <= time.monotonic():
            _codes.pop(slot, None)
            raise AccountProblem(_INVALID_CODE)
        expires, identity, target, expected, left = entry
        if not hmac.compare_digest(expected, account_digest(settings, key, purpose, marker, code)):
            if left == 1:
                del _codes[slot]
            else:
                _codes[slot] = (*entry[:-1], left - 1)
            raise AccountProblem(_INVALID_CODE)
        del _codes[slot]
        return identity, target


def plain_user(user, username, uid):
    if (not isinstance(user, dict) or user.get("id") != uid or user.get("isAdmin") is not False
            or str(user.get("userName", "")).casefold() != username.casefold()
            or not user.get("createdAt") or not isinstance(user.get("name"), str)):
        raise AccountProblem(_BAD_LOGIN, 403)
    return user


def signed_in_user(username, current):
    if not current or len(current) > 256:
        raise AccountProblem(_BAD_LOGIN, 403)
    status, auth, _ = _navidrome_json_request("POST", "/auth/login", {"username": username, "password": current})
    if (status != 200 or not isinstance(auth, dict) or auth.get("isAdmin") is not False
            or not isinstance(auth.get("id"), str) or not re.fullmatch(r"[a-zA-Z0-9_-]{1,128}", auth["id"])
            or not isinstance(auth.get("token"), str) or not auth["token"]):
        raise AccountProblem(_BAD_LOGIN, 403)
    uid = auth["id"]
    status, user, token = _navidrome_json_request("GET", "/api/user/" + uid, token=auth["token"])
    if status != 200:
        raise AccountProblem(_BAD_LOGIN, 403)
    return plain_user(user, username, uid), token or auth["token"]


def replace_password(user, password, token, current=None):
    # Never create or delete a user and never PUT a library assignment.
    path = "/api/user/" + user["id"]
    profile = {k: user[k] for k in ("id", "userName", "name", "email", "isAdmin", "scrobbleFilter") if k in user}
    profile["password"] = password
    if current is not None:
        profile["currentPassword"] = current
    status, updated, _ = _navidrome_json_request("PUT", path, profile, token)
    if status not in (200, 201):
        raise AccountProblem("曲库未确认修改，请核对密码或联系管理员", 409)
    check_account(updated, user["id"], user["userName"])


def account_request(data, ip):
    if any(not isinstance(v, str) for v in data.values()):
        raise AccountProblem("请检查输入内容")
    action = data.get("action", "")
    if action == "info":
        try:
            mail_settings()
            ready = True
        except MailDisabled:
            ready = False
        return {"version": 1, "mailReady": ready, "libraryBaseUrl": LIBRARY_BASE_URL}
    username = data.get("username", "").strip()
    key = username.casefold()
    if (action not in ("bindCode", "bind", "resetCode", "reset", "change", "status")
            or not username or len(username) > 128 or not username.isprintable()):
        raise AccountProblem("请核对账号和操作")
    target = urllib.parse.urlsplit(NAVIDROME_INTERNAL_URL)
    if not (target.scheme == "https" or
            (target.scheme == "http" and target.hostname in ("127.0.0.1", "::1", "localhost"))):
        raise AccountProblem("请管理员确认安全的曲库内部连接", 503)
    if (not LIBRARY_BASE_URL.startswith("https://") or data.get("libraryBaseUrl") != LIBRARY_BASE_URL):
        raise AccountProblem("曲库地址已变化，请刷新后重新确认", 409)
    if (not _check_bucket_rate_limit(_account_limits, "ip:" + ip, 30, 600)
            or not _check_bucket_rate_limit(_account_limits, "user:" + key, 15, 600)):
        raise AccountProblem("操作频繁，请稍后重试", 429)
    current = data.get("currentPassword", "")
    password = data.get("newPassword", "")
    if action in ("reset", "change"):
        if not 8 <= len(password) <= 64 or not password.strip() or password != password.strip():
            raise AccountProblem("新密码须为 8–64 位，首尾不能有空格")
        if action == "change" and current == password:
            raise AccountProblem("新密码不能与当前密码相同")
    with account_lock(key):
        if action not in ("resetCode", "reset"):
            user, token = signed_in_user(username, current)
            identity = (user["id"], user["createdAt"])
        if action == "change":
            with _code_lock:
                _codes.pop((key, "bind"), None)
                _codes.pop((key, "reset"), None)
            replace_password(user, password, token, current)
            return {"message": "密码已修改，请在其他设备重新登录"}
        settings = mail_settings()
        record = binding_for(key)
        if action == "status":
            return {"message": "已绑定并验证找回邮箱" if record and record[:2] == identity else "尚未绑定找回邮箱"}
        destination = mailbox(data.get("email", ""))
        marker = account_digest(settings, "mail", destination)
        if action in ("bindCode", "resetCode"):
            if (not _check_bucket_rate_limit(_mail_limits, action + ":" + key, 1, 60)
                    or not _check_bucket_rate_limit(_mail_hour, marker, 6, 3600)):
                raise AccountProblem("验证码发送频繁，请稍后重试", 429)
            if action == "resetCode":
                if record and hmac.compare_digest(marker, record[2]):
                    issue_mail(settings, key, "reset", destination, record[:2])
                return {"message": _MAIL_SENT}
            if record and record[:2] == identity:
                raise AccountProblem("已绑定找回邮箱，更换请联系管理员", 409)
            issue_mail(settings, key, "bind", destination, identity)
            return {"message": "验证邮件已排队，请查看收件箱及垃圾邮件"}
        if action == "bind":
            owner, verified = consume_mail(settings, key, "bind", destination, data.get("code", ""))
            if owner != identity or (record and record[:2] == identity):
                raise AccountProblem(_INVALID_CODE)
            with database() as conn:
                conn.execute("BEGIN IMMEDIATE")
                conn.execute("""INSERT INTO recovery_mail(account,uid,created,mailbox) VALUES(?,?,?,?)
                    ON CONFLICT(account) DO UPDATE SET uid=excluded.uid,created=excluded.created,mailbox=excluded.mailbox""",
                             (key, *identity, verified))
            return {"message": "找回邮箱已验证并绑定"}
        owner, verified = consume_mail(settings, key, "reset", destination, data.get("code", ""))
        if (not record or record != (*owner, verified) or not re.fullmatch(r"[a-zA-Z0-9_-]{1,128}", owner[0])):
            raise AccountProblem(_INVALID_CODE)
        admin = NavidromeAdmin()
        user = plain_user(admin.request("GET", "/api/user/" + owner[0]), username, owner[0])
        if user["createdAt"] != owner[1]:
            raise AccountProblem(_INVALID_CODE)
        with _code_lock:
            _codes.pop((key, "bind"), None)
        replace_password(user, password, admin.token)
        return {"message": "密码已重置，请使用新密码登录"}


def pending_registrations() -> list[dict]:
    path = Path(DB_PATH).resolve()
    if not path.exists():
        return []
    with closing(sqlite3.connect(path.as_uri() + "?mode=ro", uri=True)) as conn:
        if not conn.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='registration_pending'").fetchone():
            return []
        conn.row_factory = sqlite3.Row
        return [dict(row) for row in conn.execute("SELECT * FROM registration_pending ORDER BY created_at")]


def access_report() -> dict:
    """Read the current policy and existing associations without changing any accounts."""
    admin = NavidromeAdmin()
    catalog = admin.request("GET", "/api/library")
    available, defaults = catalog_policy(catalog)
    try:
        targets = registration_libraries(available, defaults)
    except ValueError:
        targets = None
    users = admin.request("GET", "/api/user")
    if not isinstance(users, list) or not users:
        raise ValueError("Invalid user list")
    accounts = []
    for user in users:
        if (not isinstance(user, dict) or type(user.get("isAdmin")) is not bool
                or not isinstance(user.get("id"), str) or not user["id"]
                or not isinstance(user.get("userName"), str) or not user["userName"]):
            raise ValueError("Invalid account")
        actual = sorted(library_ids(user.get("libraries", [])))
        if not available.issuperset(actual):
            raise ValueError("Inconsistent user libraries")
        accounts.append({"userName": user["userName"], "id": user["id"], "isAdmin": user["isAdmin"],
                         "libraries": actual, "matchesNewPolicy": None if user["isAdmin"] or not targets else actual == targets})
    return {"availableIds": sorted(available), "defaultIds": defaults, "targetIds": targets,
            "libraries": [{"id": lib["id"], "name": lib.get("name", "")} for lib in catalog],
            "accounts": accounts, "pending": pending_registrations()}


def reconcile_registration(username: str, *, active: bool) -> None:
    """Operator-only settlement with registrations paused. Never modify a Navidrome account."""
    if REGISTRATION_ENABLED:
        raise ValueError("Registration must be paused")
    report = access_report()
    row = next((r for r in report["pending"] if r["username"] == username), None)
    if row is None:
        raise ValueError("No pending application")
    matches = [u for u in report["accounts"]
               if u["id"] == row["user_id"] or u["userName"].casefold() == username.casefold()]
    if active:
        if len(matches) != 1 or row["stage"] != "activating":
            raise ValueError("Activation not established")
        user = matches[0]
        check_account(user, row["user_id"], username)
        if user["libraries"] != json.loads(row["library_ids"]):
            raise ValueError("Library mismatch")
    elif matches:
        raise ValueError("Account still exists")
    finish_registration(username, activated=active, request_id=row["request_id"], expected=row)


def check_readiness() -> dict:
    """Only local dependencies. No schema initialization, network fetch or durable row change."""
    checks = {"database": False, "data": False, "downloads": False, "release": False}
    free, lag = {}, None
    try:
        db = Path(DB_PATH).absolute()
        if db.is_file() and os.access(db, os.W_OK):
            # Do not recreate a missing database. Release the write reservation before file checks.
            with closing(sqlite3.connect(db.as_uri() + "?mode=rw", uri=True, timeout=0.25)) as conn:
                conn.execute("BEGIN IMMEDIATE")
                row = conn.execute("SELECT revision-exported FROM feedback_export WHERE singleton=1").fetchone()
                conn.execute("SELECT id, status FROM feedback LIMIT 0")
                conn.rollback()
                if row is not None:
                    lag, checks["database"] = row[0], True
    except (OSError, sqlite3.Error):
        pass
    for label, path in (("data", Path(DB_PATH).parent), ("downloads", Path(DOWNLOADS_DIR))):
        try:
            free[label] = shutil.disk_usage(path).free
            if free[label] > 0:
                with tempfile.NamedTemporaryFile(dir=path, prefix=".ready-") as probe:
                    probe.write(b"1")
                checks[label] = True
        except OSError:
            pass
    try:
        load_latest_release()  # A new portal with no published version is valid.
        checks["release"] = True
    except (OSError, ValueError, RecursionError):
        pass
    for name, passed in checks.items():
        if not passed:
            record_event("unready." + name)
    return {"ready": all(checks.values()), "checks": checks, "freeBytes": free, "exportLag": lag}


class PortalServer(ThreadingHTTPServer):
    """Bound concurrent request threads, including public downloads."""
    def __init__(self, *args, **kwargs):
        self.slots = threading.BoundedSemaphore(64)
        self.probe_lock = threading.Lock()
        self.next_probe = 0.0
        self.probe = {}
        super().__init__(*args, **kwargs)

    def readiness(self):
        with self.probe_lock:
            if time.monotonic() >= self.next_probe:
                self.probe = check_readiness()
                self.next_probe = time.monotonic() + 3.0
            return self.probe

    def handle_error(self, request, client_address):
        # socketserver's default traceback includes the peer and may include private data.
        record_event("handler.error")

    def process_request(self, request, client_address):
        request.settimeout(30)
        if not self.slots.acquire(blocking=False):
            record_event("http.5xx")
            try:
                request.sendall(b"HTTP/1.0 503 Service Unavailable\r\nContent-Length: 0\r\n\r\n")
            finally:
                self.shutdown_request(request)
            return
        try:
            super().process_request(request, client_address)
        except Exception:
            self.slots.release()
            raise

    def process_request_thread(self, request, client_address):
        try:
            super().process_request_thread(request, client_address)
        finally:
            self.slots.release()


class FeedbackHandler(BaseHTTPRequestHandler):
    server_version = "StarChordPortal/2.1"

    def log_message(self, format: str, *args) -> None:
        return

    def log_request(self, code="-", size="-"):
        if isinstance(code, int) and 200 <= code < 600:
            record_event(f"http.{code // 100}xx", failure=code >= 500)

    def _client_ip(self) -> str:
        peer = ipaddress.ip_address(self.client_address[0])
        peer = getattr(peer, "ipv4_mapped", None) or peer
        if not peer.is_loopback or PROXY_MODE == "direct":
            return str(peer)
        header = "CF-Connecting-IP" if PROXY_MODE == "cloudflared" else "X-Forwarded-For"
        values = self.headers.get_all(header, [])
        if len(values) == 1 and "%" not in values[0]:
            try:
                address = ipaddress.ip_address(values[0].strip())
                return str(getattr(address, "ipv4_mapped", None) or address)
            except ValueError:
                pass
        return str(peer)

    def _send_json(self, status: int, payload: dict) -> None:
        raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        reject_body = status >= 400 and self.command == "POST" and self._post_remaining > 0
        self.send_response(status)
        if reject_body:
            self.send_header("Connection", "close")
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(raw)
        if reject_body:
            self._finish_rejected_post()

    def _finish_rejected_post(self) -> None:
        # RFC 9112 §9.6. Unread request data can reset the connection before the client sees the error.
        try:
            self.wfile.flush()
            self.connection.shutdown(socket.SHUT_WR)
            deadline = time.monotonic() + REJECT_DRAIN_TIMEOUT
            remaining = min(self._post_remaining, MAX_REJECT_DRAIN_BYTES)
            while remaining and (timeout := deadline - time.monotonic()) > 0:
                self.connection.settimeout(timeout)
                block = self.rfile.read1(min(remaining, 65536))
                if not block:
                    break
                remaining -= len(block)
        except OSError:
            pass

    def _send_redirect(self, location: str, *, session: str | None = None) -> None:
        self.send_response(303)
        self.send_header("Location", location)
        self.send_header("Referrer-Policy", "no-referrer")
        if session is not None:
            ttl = SESSION_TTL if session else 0
            self.send_header("Set-Cookie", f"{SESSION_COOKIE}={session}; Path=/admin; Max-Age={ttl}; "
                             "Secure; HttpOnly; SameSite=Strict")
        self.send_header("Cache-Control", "no-store")
        self.end_headers()

    def _read_post_bytes(self, limit: int) -> bytes:
        block = self.rfile.read(min(limit, self._post_remaining))
        self._post_remaining -= len(block)
        return block

    def _read_post_data(self, max_bytes: int, *, unique: bool = False) -> tuple[dict | None, bool, int, str]:
        """Returns (data_dict, is_form, error_status, error_message)."""
        length = self._post_remaining
        if unique and length <= 0:
            return None, False, 400, "缺少请求参数"
        if length <= 0 or length > max_bytes:
            return None, False, 413, "内容长度无效或超出限制"

        raw_body = self._read_post_bytes(length)
        content_type = (self.headers.get("Content-Type") or "").lower()
        if "application/x-www-form-urlencoded" in content_type:
            parsed = urllib.parse.parse_qs(raw_body.decode("utf-8", errors="replace"), keep_blank_values=True)
            if unique and any(len(values) != 1 for values in parsed.values()):
                return None, True, 400, "请勿重复提交同一字段"
            flat = {k: (v[0] if v else "") for k, v in parsed.items()}
            return flat, True, 0, ""

        try:
            data = json.loads(raw_body.decode("utf-8"), object_pairs_hook=unique_fields if unique else None)
            if not isinstance(data, dict):
                raise ValueError("Payload must be object")
            return data, False, 0, ""
        except Exception:
            return None, False, 400, "JSON 格式无效"

    def _admin_https(self) -> bool:
        # Caddy/cloudflared must terminate TLS and overwrite the forwarding header.
        return (self.address_string() in ("127.0.0.1", "::1")
                and self.headers.get_all("X-Forwarded-Proto") == ["https"])

    def _same_origin(self) -> bool:
        host = self.headers.get("Host", "")
        return bool(host) and self.headers.get_all("Origin") == ["https://" + host]

    def _bearer(self, secret: str) -> bool:
        values = self.headers.get_all("Authorization", [])
        return (bool(secret) and len(values) == 1 and values[0].startswith("Bearer ")
                and hmac.compare_digest(values[0][7:].encode(), secret.encode()))

    def _session_id(self) -> str:
        cookie = http.cookies.SimpleCookie()
        try:
            cookie.load(self.headers.get("Cookie", ""))
        except http.cookies.CookieError:
            return ""
        return cookie[SESSION_COOKIE].value if SESSION_COOKIE in cookie else ""

    def _session_csrf(self) -> str:
        with _session_lock:
            session = _sessions.get(self._session_id())
            if session and session[0] > time.monotonic():
                return session[1]
        return ""

    def _is_admin(self, query: dict, body: dict | None = None, *, publish: bool = False) -> bool:
        if "token" in query or (body is not None and "token" in body):
            return False
        if "Authorization" in self.headers:
            return self._bearer(PUBLISH_TOKEN if publish else ADMIN_TOKEN)
        csrf = self._session_csrf()
        if not csrf:
            return False
        if self.command == "GET":
            return True
        value = (body or {}).get("csrf")
        return (self._same_origin() and isinstance(value, str)
                and hmac.compare_digest(value.encode(), csrf.encode()))

    def _deny_admin(self) -> None:
        status = 403 if self._session_csrf() and "Authorization" not in self.headers else 401
        self._send_json(status, {"ok": False, "message": "管理认证无效或已过期"})

    def _handle_login(self) -> None:
        if "Authorization" in self.headers or not self._same_origin():
            self._send_json(403, {"ok": False, "message": "请从本站管理页登录"})
            return
        data, form, _, _ = self._read_post_data(MAX_PUBLIC_BODY_BYTES, unique=True)
        if not (ADMIN_TOKEN and form and data and set(data) == {"credential"}
                and hmac.compare_digest(data["credential"].encode(), ADMIN_TOKEN.encode())):
            self._login_page(401)
            return
        now = time.monotonic()
        sid = secrets.token_urlsafe(32)
        with _session_lock:
            _sessions.pop(self._session_id(), None)
            for key, (expiry, _) in list(_sessions.items()):
                if expiry <= now:
                    del _sessions[key]
            if len(_sessions) >= 64:
                del _sessions[next(iter(_sessions))]
            _sessions[sid] = (now + SESSION_TTL, secrets.token_urlsafe(32))
        self._send_redirect("/admin/feedback", session=sid)

    def _handle_logout(self) -> None:
        data, _, _, _ = self._read_post_data(MAX_PUBLIC_BODY_BYTES, unique=True)
        if "Authorization" in self.headers or not self._is_admin({}, data):
            self._deny_admin()
            return
        with _session_lock:
            _sessions.pop(self._session_id(), None)
        self._send_redirect("/admin/feedback", session="")

    def _login_page(self, status: int = 200) -> None:
        notice = "<p role='alert'>管理凭据无效，请重试。</p>" if status == 401 else ""
        page = (
            "<!doctype html><html lang='zh-CN'><meta charset='utf-8'>"
            "<meta name='viewport' content='width=device-width,initial-scale=1'>"
            "<title>StarChord 管理登录</title>"
            "<style>body{background:#121116;color:#f3eff8;font:16px system-ui;margin:12vh auto;"
            "max-width:24rem;padding:1.25rem}h1{font-size:1.5rem}input,button{font:inherit;width:100%;"
            "padding:12px;box-sizing:border-box;border-radius:10px;margin:8px 0 16px;border:1px solid #413957}"
            "input{background:#1d1a26;color:inherit}button{background:#dfb5ff;cursor:pointer}</style>"
            f"<h1>StarChord 管理登录</h1>{notice}"
            "<form method='post' action='/admin/feedback/login'>"
            "<label>管理员凭据<input type='password' name='credential' autocomplete='current-password' required></label>"
            "<button>登录管理后台</button></form>登录后 20 分钟内有效。</html>"
        ).encode("utf-8")
        self._send_html(page, status)

    def _send_html(self, page: bytes, status: int = 200) -> None:
        self.send_response(status)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(page)))
        self.send_header("Cache-Control", "no-store")
        # With no-referrer, browsers post Origin: null even for local forms.
        self.send_header("Referrer-Policy", "same-origin")
        self.send_header("Content-Security-Policy", "frame-ancestors 'none'; form-action 'self'; base-uri 'none'")
        self.end_headers()
        self.wfile.write(page)

    def _admin_redirect_url(self, query: dict, body: dict, anchor: str = "") -> str:
        next_type = (query.get("type") or [""])[0].strip() or str(body.get("return_type") or "").strip()
        base = "/admin/feedback"
        if next_type in ("bug", "missing_song"):
            base += "?type=" + next_type
        return f"{base}#{anchor}" if anchor else base

    def _admin_transport_allowed(self, query: dict) -> bool:
        if not self._admin_https():
            self._send_json(403, {"ok": False, "message": "管理接口需要通过本机 HTTPS 代理访问"})
            return False
        if "token" in query:
            self._deny_admin()
            return False
        return True

    def do_GET(self) -> None:
        parsed = urllib.parse.urlparse(self.path)
        query = urllib.parse.parse_qs(parsed.query)

        if parsed.path in ("/api/feedback/health", "/health"):
            self._send_json(200, {"ok": True, "service": "starchord-portal"})
            return

        if parsed.path in ("/api/feedback/ready", "/ready"):
            ready = self.server.readiness()["ready"]
            self._send_json(200 if ready else 503, {"ok": ready, "service": "starchord-portal"})
            return

        if parsed.path == "/api/client-config":
            self._send_json(
                200,
                {
                    "ok": True,
                    "libraryBaseUrl": LIBRARY_BASE_URL,
                    "libraryName": LIBRARY_NAME,
                    "registrationEnabled": REGISTRATION_ENABLED,
                    "inviteCodeRequired": INVITE_CODE_REQUIRED,
                },
            )
            return

        if parsed.path == "/api/app/latest":
            try:
                rel = load_latest_release()
            except (OSError, ValueError):
                self._send_json(503, {"ok": False, "message": "当前更新清单不可用"})
                return
            self._send_json(200, {"ok": True, **rel})
            return

        if parsed.path.startswith("/downloads/"):
            filename = parsed.path[len("/downloads/"):]
            if not APK_NAME_PATTERN.fullmatch(filename):
                self._send_json(404, {"ok": False, "message": "Not Found"})
                return
            file_path = Path(DOWNLOADS_DIR) / filename
            try:
                if file_path.is_symlink() or not file_path.is_file():
                    raise FileNotFoundError()
                apk = file_path.open("rb")
            except OSError:
                self._send_json(404, {"ok": False, "message": "APK Not Found"})
                return
            # Stream from the same open file even if a later publication cleans up older downloads.
            with apk:
                size = os.fstat(apk.fileno()).st_size
                if not 0 < size <= MAX_APK_UPLOAD_BYTES:
                    self._send_json(404, {"ok": False, "message": "APK Not Found"})
                    return
                self.send_response(200)
                self.send_header("Content-Type", "application/vnd.android.package-archive")
                self.send_header("Content-Length", str(size))
                self.send_header("Content-Disposition", f'attachment; filename="{filename}"')
                self.send_header("Cache-Control", "public, max-age=3600")
                self.end_headers()
                for chunk in iter(lambda: apk.read(65536), b""):
                    self.wfile.write(chunk)
            return

        if parsed.path.startswith("/admin/") and not self._admin_transport_allowed(query):
            return

        if parsed.path == "/admin/operations":
            if not self._is_admin(query):
                self._deny_admin()
                return
            report = self.server.readiness()
            with _events_lock:
                counts = dict(_events)
            total = sum(v for k, v in counts.items() if k.startswith("http."))
            self._send_json(200, {
                "ok": True, **report, "events": counts, "responses": total,
                "serverErrorRate": counts.get("http.5xx", 0) / total if total else 0.0,
                "queued": {"export": export_jobs.tasks.qsize(), "webhook": webhook_jobs.tasks.qsize()},
            })
            return

        if parsed.path in ("/admin/feedback/invites", "/admin/invites"):
            if not self._is_admin(query):
                self._deny_admin()
                return
            invites = list_invite_codes(limit=200)
            self._send_json(
                200,
                {
                    "ok": True,
                    "count": len(invites),
                    "staticInviteCount": len(STATIC_INVITE_CODES),
                    "items": invites,
                },
            )
            return

        if parsed.path == "/admin/feedback":
            if not self._is_admin(query):
                if ("text/html" in self.headers.get("Accept", "") and "Authorization" not in self.headers
                        and "format" not in query and ADMIN_TOKEN):
                    self._login_page()
                else:
                    self._deny_admin()
                return
            filter_type = (query.get("type") or [""])[0].strip()
            filter_status = (query.get("status") or [""])[0].strip()
            fmt = (query.get("format") or ["html"])[0].strip().lower()
            try:
                limit = min(max(int((query.get("limit") or ["100"])[0]), 1), 500)
            except ValueError:
                limit = 100

            clauses = []
            args: list = []
            if filter_type in ("bug", "missing_song"):
                clauses.append("type = ?")
                args.append(filter_type)
            if filter_status in ("open", "done"):
                clauses.append("status = ?")
                args.append(filter_status)
            where_sql = f"WHERE {' AND '.join(clauses)}" if clauses else ""
            args.append(limit)

            with _db_lock, database() as conn:
                conn.row_factory = sqlite3.Row
                rows = conn.execute(
                    f"SELECT * FROM feedback {where_sql} ORDER BY id DESC LIMIT ?",
                    args,
                ).fetchall()

                preview = feedback_preview(conn)
                lag = conn.execute("SELECT revision-exported FROM feedback_export").fetchone()[0]

            items = [dict(r) for r in rows]
            if fmt == "json":
                self._send_json(200, {"ok": True, "count": len(items), "items": items, "clearPreview": preview,
                                      "exportLag": lag})
                return

            invites = list_invite_codes(limit=100)
            self._render_admin_html(items, invites, filter_type, preview)
            return

        self._send_json(404, {"ok": False, "message": "Not Found"})

    def _render_admin_html(self, items: list[dict], invites: list[dict], filter_type: str, preview: dict) -> None:
        csrf = self._session_csrf()
        csrf_input = f"<input type='hidden' name='csrf' value='{csrf}'>"
        ret_h = html.escape(filter_type)
        try:
            rel = load_latest_release()
            release_warning = ""
        except (OSError, ValueError):
            rel = NO_RELEASE
            release_warning = "<p>现有版本清单校验失败，已停止下发。请先用 --check-release 核对原始清单。</p>"

        rows_html = []
        for r in items:
            badge = "BUG" if r["type"] == "bug" else "缺歌"
            is_done = r.get("status") == "done"
            status_label = "已处理" if is_done else "待处理"
            next_status = "open" if is_done else "done"
            toggle_label = "重开" if is_done else "标为已处理"
            row_cls = "done" if is_done else ""
            env_parts = [p for p in [f"v{r['app_version']}" if r.get("app_version") else "", r.get("device_model", ""), r.get("android_version", "")] if p]
            env_text = " · ".join(env_parts)

            rows_html.append(
                f"<tr class='{row_cls}'>"
                f"<td>#{r['id']}</td>"
                f"<td>{html.escape(r['created_at'])}</td>"
                f"<td><b>{badge}</b><div class='sub'>{status_label}</div></td>"
                f"<td>{html.escape(r['title'])}</td>"
                f"<td><pre class='detail'>{html.escape(r['detail'])}</pre></td>"
                f"<td>{html.escape(r['current_track'])}</td>"
                f"<td>{html.escape(env_text)}</td>"
                "<td class='ops'>"
                f"<form method='post' action='/admin/feedback/status' style='display:inline'>"
                f"{csrf_input}"
                f"<input type='hidden' name='id' value='{r['id']}'>"
                f"<input type='hidden' name='status' value='{next_status}'>"
                f"<input type='hidden' name='return_type' value='{ret_h}'>"
                f"<button type='submit' class='btn'>{toggle_label}</button></form> "
                f"<form method='post' action='/admin/feedback/delete' style='display:inline' onsubmit=\"return confirm('确认删除 #{r['id']} ？')\">"
                f"{csrf_input}"
                f"<input type='hidden' name='id' value='{r['id']}'>"
                f"<input type='hidden' name='return_type' value='{ret_h}'>"
                f"<button type='submit' class='btn danger'>删除</button></form>"
                "</td></tr>"
            )

        invite_rows_html = []
        active_invite_count = 0
        for inv in invites:
            st = inv["state"]
            if st == "active":
                active_invite_count += 1
            st_badge = {
                "pending": "<span class='tag warn'>注册中 / 待核对</span>",
                "active": "<span class='tag ok'>可用</span>",
                "used": "<span class='tag muted'>已用完</span>",
                "expired": "<span class='tag warn'>已过期</span>",
                "revoked": "<span class='tag err'>已吊销</span>",
            }.get(st, st)
            code_h = html.escape(inv["code"])
            exp_text = html.escape(inv["expires_at"]) if inv.get("expires_at") else "永不过期"
            used_by_text = html.escape(inv.get("used_by") or "-")
            row_cls = "" if st == "active" else "done"
            ops_html = f"<button type='button' class='btn' onclick=\"copyCode('{code_h}', this)\">复制</button> "
            if st == "active":
                ops_html += (
                    "<form method='post' action='/admin/feedback/invites/revoke' style='display:inline' onsubmit=\"return confirm('确认作废此邀请码？')\">"
                    f"{csrf_input}"
                    f"<input type='hidden' name='id' value='{inv['id']}'>"
                    f"<input type='hidden' name='return_type' value='{ret_h}'>"
                    "<button type='submit' class='btn'>作废</button></form> "
                )
            ops_html += (
                "<form method='post' action='/admin/feedback/invites/delete' style='display:inline' onsubmit=\"return confirm('确认删除此邀请码记录？')\">"
                f"{csrf_input}"
                f"<input type='hidden' name='id' value='{inv['id']}'>"
                f"<input type='hidden' name='return_type' value='{ret_h}'>"
                "<button type='submit' class='btn danger'>删除</button></form>"
            )

            if st == "pending":
                ops_html = "请先核对账号授权"
            invite_rows_html.append(
                f"<tr class='{row_cls}'>"
                f"<td><code class='code'>{code_h}</code></td>"
                f"<td>{st_badge}</td>"
                f"<td>{inv['used_count']} / {inv['max_uses']}</td>"
                f"<td>{used_by_text}</td>"
                f"<td>{html.escape(inv.get('note') or '-')}</td>"
                f"<td>{exp_text}</td>"
                f"<td class='ops'>{ops_html}</td>"
                "</tr>"
            )

        feedback_body = "".join(rows_html) or (
            '<tr><td colspan=8 style="text-align:center;color:#9d96b0;padding:24px">暂无记录</td></tr>'
        )
        invite_body = "".join(invite_rows_html) or (
            '<tr><td colspan=7 style="text-align:center;color:#9d96b0;padding:18px">'
            '尚未生成动态邀请码，点击上方按钮即可一键生成</td></tr>'
        )
        lib_status = html.escape(LIBRARY_BASE_URL) if LIBRARY_BASE_URL else "未配置 LIBRARY_BASE_URL"
        reg_status = (
            f"已开启（可用动态码 {active_invite_count} 个" + (f" + 固定口令 {len(STATIC_INVITE_CODES)} 个）" if STATIC_INVITE_CODES else "）")
            if REGISTRATION_ENABLED
            else "未开启（检查 REGISTRATION_ENABLED 与曲库管理员配置）"
        )
        rel_summary = (
            f"v{html.escape(rel['versionName'])} (code {rel['versionCode']})"
            if rel["versionCode"] > 0
            else "尚未发布"
        )
        static_tip = (
            "<p class='sub' style='margin:0 0 12px'>提示：当前环境变量仍配置了 "
            f"{len(STATIC_INVITE_CODES)} 个固定共享口令（<code>INVITE_CODE</code>），如希望仅允许一次性邀请码，可从 <code>portal.conf</code> 移除该行后重启服务。</p>"
            if STATIC_INVITE_CODES
            else ""
        )

        page = (
            "<!doctype html><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>"
            "<title>StarChord 管理后台</title>"
            "<style>"
            "body{background:#121116;color:#f3eff8;font-family:system-ui,sans-serif;padding:22px;max-width:1360px;margin:0 auto}"
            "h2,h3{color:#f3eff8;margin:0 0 12px}a{color:#dfb5ff;margin-right:12px;text-decoration:none}"
            ".meta{display:flex;flex-wrap:wrap;gap:12px;margin:12px 0 18px;font-size:13px;color:#b8b2c7}"
            ".chip{background:#1d1a26;border:1px solid #2f2b3d;border-radius:10px;padding:6px 10px}"
            ".bar{display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:10px;margin-bottom:14px}"
            "table{width:100%;border-collapse:collapse;font-size:14px}th,td{border:1px solid #2b2836;padding:10px;text-align:left;vertical-align:top}"
            "th{background:#1d1a26;color:#dfb5ff}tr.done{opacity:.55}.sub{font-size:12px;color:#9d96b0;margin-top:4px}"
            ".detail{margin:0;white-space:pre-wrap;font-family:inherit}.ops{white-space:nowrap}"
            ".code{font-family:ui-monospace,SFMono-Regular,Consolas,monospace;font-size:14px;color:#dfb5ff;letter-spacing:.5px}"
            ".tag{display:inline-block;padding:2px 8px;border-radius:999px;font-size:12px;font-weight:600}"
            ".tag.ok{background:#183629;color:#7ef0b3}.tag.muted{background:#262330;color:#9d96b0}.tag.warn{background:#3a2d18;color:#ffd082}.tag.err{background:#3a1d27;color:#ffb4c4}"
            ".btn{background:#2b263b;color:#f3eff8;border:1px solid #413957;border-radius:8px;padding:5px 10px;cursor:pointer;font-size:12px}"
            ".btn.primary{background:#dfb5ff;color:#1b1525;border-color:#dfb5ff;font-weight:700;padding:7px 14px}"
            ".btn.danger{background:#3a1d27;color:#ffb4c4;border-color:#693042}"
            ".card{margin-top:26px;background:#181620;border:1px solid #2b2836;border-radius:14px;padding:18px}"
            ".grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(190px,1fr));gap:12px;margin-bottom:12px}"
            "label{display:block;font-size:12px;color:#b8b2c7;margin-bottom:4px}"
            "input[type=text],input[type=number],select,textarea{width:100%;box-sizing:border-box;background:#110f17;color:#f3eff8;border:1px solid #353047;border-radius:8px;padding:8px 10px;font-family:inherit}"
            "</style>"
            f"<h2>StarChord 管理后台（当前反馈 {len(items)} 条）</h2>"
            "<div class='meta'>"
            f"<span class='chip'>云曲库地址：{lib_status}</span>"
            f"<span class='chip'>自助注册：{html.escape(reg_status)}</span>"
            f"<span class='chip'>客户端最新推送：{rel_summary}</span>"
            "</div>"
            "<div class='bar'><div>"
            "<a href='/admin/feedback'>全部</a>"
            "<a href='?type=bug'>仅 Bug</a>"
            "<a href='?type=missing_song'>仅缺歌</a>"
            "<a href='?status=open'>仅待处理</a>"
            "<a href='?format=json'>JSON 导出</a>"
            "<a href='#invites'>↓ 邀请码管理</a>"
            "<a href='#release'>↓ 版本推送</a>"
            "<form method='post' action='/admin/feedback/logout' style='display:inline'>"
            f"{csrf_input}<button type='submit' class='btn'>退出登录</button></form>"
            "</div><div>"
            f"<form method='post' action='/admin/feedback/clear' style='display:inline' onsubmit=\"return confirm('确认清空所有已处理记录？')\">"
            f"{csrf_input}<input type='hidden' name='scope' value='done'>"
            f"<input type='hidden' name='return_type' value='{ret_h}'>"
            "<button type='submit' class='btn'>清空已处理</button></form> "
            f"<form method='post' action='/admin/feedback/clear' style='display:inline' onsubmit=\"return confirm('确认删除所有分类的 {preview['count']} 条记录？此操作无法撤销。')\">"
            f"{csrf_input}<input type='hidden' name='scope' value='all'>"
            f"<input type='hidden' name='return_type' value='{ret_h}'>"
            f"<input type='hidden' name='expected_count' value='{preview['count']}'>"
            f"<input type='hidden' name='last_id' value='{preview['lastId']}'>"
            f"<label><input type='checkbox' name='confirm' value='yes' required>确认删除全部分类共 {preview['count']} 条（含筛选外记录）</label>"
            "<button type='submit' class='btn danger'>清空全部记录</button></form>"
            "</div></div>"
            "<table><thead><tr><th>ID</th><th>时间 (UTC)</th><th>类型/状态</th><th>标题</th><th>详情</th><th>曲目上下文</th><th>环境</th><th>操作</th></tr></thead>"
            f"<tbody>{feedback_body}</tbody></table>"

            "<div class='card' id='invites'>"
            "<div class='bar' style='margin-bottom:8px'><h3>邀请码管理（一次性 / 限次）</h3>"
            f"<form method='post' action='/admin/feedback/invites/clear' style='display:inline' onsubmit=\"return confirm('确认清理所有已用完/已过期/已作废的邀请码？')\">"
            f"{csrf_input}<input type='hidden' name='scope' value='inactive'>"
            f"<input type='hidden' name='return_type' value='{ret_h}'>"
            "<button type='submit' class='btn'>清理已失效邀请码</button></form></div>"
            f"{static_tip}"
            "<form method='post' action='/admin/feedback/invites/create' style='margin-bottom:16px'>"
            f"{csrf_input}<input type='hidden' name='return_type' value='{ret_h}'>"
            "<div class='grid'>"
            "<div><label>备注（选填，如给谁用）</label><input type='text' name='note' placeholder='例如：给朋友小王'></div>"
            "<div><label>可用次数</label><select name='maxUses'><option value='1' selected>1 次（一次性，用完即废）</option><option value='3'>3 次</option><option value='5'>5 次</option><option value='10'>10 次</option></select></div>"
            "<div><label>有效期</label><select name='expiresHours'><option value='24'>24 小时</option><option value='72' selected>72 小时（3 天）</option><option value='168'>7 天</option><option value='0'>永不过期</option></select></div>"
            "<div><label>生成数量</label><input type='number' name='count' min='1' max='20' value='1'></div>"
            "</div>"
            "<button type='submit' class='btn primary'>一键生成邀请码</button>"
            "</form>"
            "<table><thead><tr><th>邀请码</th><th>状态</th><th>使用次数</th><th>注册用户</th><th>备注</th><th>过期时间 (UTC)</th><th>操作</th></tr></thead>"
            f"<tbody>{invite_body}</tbody></table>"
            "</div>"

            "<div class='card' id='release'><h3>客户端版本更新推送（GET /api/app/latest）</h3>"
            "<p>相同版本码和摘要只返回已发布清单。修改内容、下载地址或强制更新设置请发布更高版本。</p>"
            f"{release_warning}<form method='post' action='/admin/app/latest'>"
            f"{csrf_input}"
            f"<input type='hidden' name='return_type' value='{ret_h}'>"
            "<div class='grid'>"
            f"<div><label>Version Code（整数，须高于旧版）</label><input type='number' name='versionCode' min='1' required value='{rel['versionCode'] or ''}'></div>"
            f"<div><label>版本号（如 4.7.0）</label><input type='text' name='versionName' required value='{html.escape(rel['versionName'])}'></div>"
            f"<div><label>APK SHA-256（64 位十六进制）</label><input type='text' name='sha256' required pattern='[a-fA-F0-9]{{64}}' value='{html.escape(rel['sha256'])}'></div>"
            f"<div><label>APK 字节数（不超过 64 MiB，本站可留空）</label><input type='number' name='sizeBytes' min='1' max='{MAX_APK_UPLOAD_BYTES}' value='{rel.get('sizeBytes', '')}'></div>"
            "</div>"
            f"<div style='margin-bottom:12px'><label>APK 下载直链（受信 HTTPS 来源，本站使用 /downloads/xxx.apk）</label><input type='text' name='downloadUrl' required value='{html.escape(rel['downloadUrl'])}'></div>"
            f"<div style='margin-bottom:12px'><label>更新日志（展示在客户端更新弹窗中）</label><textarea name='notes' rows='4'>{html.escape(rel['notes'])}</textarea></div>"
            f"<label style='display:flex;align-items:center;gap:8px;margin-bottom:14px'><input type='checkbox' name='forceUpdate' value='true' {'checked' if rel['forceUpdate'] else ''}>强制更新（隐藏「忽略此版本」）</label>"
            "<button type='submit' class='btn primary'>发布 / 更新客户端版本配置</button>"
            "</form></div>"
            "<script>"
            "function copyCode(code,btn){"
            "if(navigator.clipboard){navigator.clipboard.writeText(code).then(function(){var old=btn.textContent;btn.textContent='已复制';setTimeout(function(){btn.textContent=old;},1200);}).catch(function(){prompt('复制邀请码：',code);});}"
            "else{prompt('复制邀请码：',code);}}"
            "</script>"
        ).encode("utf-8")

        self._send_html(page)

    def do_POST(self) -> None:
        try:
            self._post_remaining = max(0, int(self.headers.get("Content-Length", "0")))
        except ValueError:
            self._post_remaining = 0
        parsed = urllib.parse.urlparse(self.path)
        query = urllib.parse.parse_qs(parsed.query)

        if parsed.path == "/api/feedback":
            self._handle_feedback_submit()
            return

        if parsed.path == "/api/register/account":
            self._handle_account()
            return

        if parsed.path == "/api/register":
            self._handle_register()
            return

        if parsed.path.startswith("/admin/") and not self._admin_transport_allowed(query):
            return

        if parsed.path == "/admin/feedback/login":
            self._handle_login()
            return

        if parsed.path == "/admin/feedback/logout":
            self._handle_logout()
            return

        if parsed.path == "/admin/feedback/delete":
            self._handle_admin_delete(query)
            return

        if parsed.path == "/admin/feedback/status":
            self._handle_admin_status(query)
            return

        if parsed.path == "/admin/feedback/clear":
            self._handle_admin_clear(query)
            return

        if parsed.path in ("/admin/feedback/invites/create", "/admin/invites/create"):
            self._handle_admin_invite_create(query)
            return

        if parsed.path in ("/admin/feedback/invites/revoke", "/admin/invites/revoke"):
            self._handle_admin_invite_change(query, delete=False)
            return

        if parsed.path in ("/admin/feedback/invites/delete", "/admin/invites/delete"):
            self._handle_admin_invite_change(query, delete=True)
            return

        if parsed.path in ("/admin/feedback/invites/clear", "/admin/invites/clear"):
            self._handle_admin_invite_clear(query)
            return

        if parsed.path == "/admin/app/upload":
            self._handle_admin_upload_apk(query)
            return

        if parsed.path == "/admin/app/latest":
            self._handle_admin_publish_release(query)
            return

        self._send_json(404, {"ok": False, "message": "Not Found"})

    def _handle_feedback_submit(self) -> None:
        client_ip = self._client_ip()
        if not check_rate_limit(client_ip):
            self._send_json(429, {"ok": False, "message": "提交过于频繁，请 10 分钟后再试"})
            return

        data, _, err_code, err_msg = self._read_post_data(MAX_PUBLIC_BODY_BYTES)
        if data is None:
            self._send_json(err_code, {"ok": False, "message": err_msg})
            return

        fb_type = str(data.get("type", "")).strip().lower()
        if fb_type not in ("bug", "missing_song"):
            self._send_json(400, {"ok": False, "message": "无效的反馈类型"})
            return

        title = str(data.get("title", "")).strip()[:120]
        detail = str(data.get("detail", "")).strip()[:2000]
        if not title and not detail:
            self._send_json(400, {"ok": False, "message": "请填写具体内容"})
            return
        if not title:
            title = detail.splitlines()[0][:60]

        contact = app_version = android_version = device_model = current_track = ""
        if fb_type == "bug":
            contact = str(data.get("contact") or "").strip()[:80]
            android_version = str(data.get("androidVersion") or "").strip()[:64]
            device_model = str(data.get("deviceModel") or "").strip()[:80]
            # Older clients sent appVersion even when both device fields were explicitly blank.
            if data.get("androidVersion") != "" or data.get("deviceModel") != "":
                app_version = str(data.get("appVersion") or "").strip()[:32]
            track_parts = [
                str(data.get(key) or "").strip()
                for key in ("currentTrackTitle", "currentTrackArtist", "currentTrackSource")
            ]
            current_track = " · ".join(filter(None, track_parts))[:160]

        values = (fb_type, title, detail, contact, app_version, android_version, device_model, current_track)
        try:
            request_id = request_key(data) if "requestId" in data else None
            row_id, created = save_feedback(client_ip, values, request_id)
        except ValueError:
            self._send_json(400, {"ok": False, "message": "请求编号格式错误"})
            return
        except sqlite3.Error:
            self._send_json(503, {"ok": False, "message": "暂时无法保存，请稍后重试"})
            return
        if row_id is None:
            self._send_json(409, {"ok": False, "message": "该请求编号已使用，请核对提交记录"})
            return
        if created:
            schedule_export()
            notify_webhook_async({"id": row_id, "type": fb_type})
        msg = "Bug 反馈已提交，感谢反馈！" if fb_type == "bug" else "缺歌登记已收到！"
        self._send_json(200, {"ok": True, "id": row_id, "message": msg})

    def _handle_account(self) -> None:
        if (not self._admin_https() or self.headers.get_content_type() != "application/json"
                or self.path != "/api/register/account"):
            self._send_json(403, {"ok": False, "message": "需要安全的 HTTPS 连接"})
            return
        data, _, status, message = self._read_post_data(MAX_PUBLIC_BODY_BYTES, unique=True)
        if data is None:
            self._send_json(status, {"ok": False, "message": message})
            return
        try:
            result = account_request(data, self._client_ip())
        except AccountProblem as err:
            self._send_json(err.status, {"ok": False, "message": str(err)})
        except (ValueError, OSError, sqlite3.Error, UpstreamError, http.client.HTTPException):
            self._send_json(503, {"ok": False, "message": "曲库未能确认结果，请核对账号状态后再操作"})
        else:
            self._send_json(200, {"ok": True, **result})

    def _handle_register(self) -> None:
        if not REGISTRATION_ENABLED:
            self._send_json(403, {"ok": False, "message": "当前未开放自助注册，请联系服主获取账号"})
            return

        client_ip = self._client_ip()
        if not check_register_rate_limit(client_ip):
            self._send_json(429, {"ok": False, "message": "注册操作过于频繁，请稍后再试"})
            return

        data, _, err_code, err_msg = self._read_post_data(MAX_PUBLIC_BODY_BYTES)
        if data is None:
            self._send_json(err_code, {"ok": False, "message": err_msg})
            return

        if any(not isinstance(data.get(k, ""), str) for k in ("username", "password", "displayName", "inviteCode")):
            self._send_json(400, {"ok": False, "message": "注册信息格式错误"})
            return
        username = data.get("username", "").strip()
        password = data.get("password", "")
        display_name = data.get("displayName", "").strip()[:48]
        invite_code = data.get("inviteCode", "").strip()

        if not USERNAME_PATTERN.match(username) or username.lower() in RESERVED_USERNAMES:
            self._send_json(400, {"ok": False, "message": "用户名须为 3–32 位字母、数字、下划线或连字符"})
            return
        if len(password) < 6 or len(password) > 64:
            self._send_json(400, {"ok": False, "message": "密码长度须在 6–64 位之间"})
            return

        try:
            application = request_key(data)
            status = registration_receipt(application, username)
            if status is None:
                invite_ok, invite_err, invite_row_id = check_invite_code(invite_code)
                if not invite_ok:
                    self._send_json(403, {"ok": False, "message": invite_err})
                    return
                ok, status, msg = create_navidrome_user(username, password, display_name, invite_row_id, application)
                if ok:
                    send_webhook_text_async("StarChord 新用户注册", "[StarChord · 新用户注册]")
            else:
                ok, msg = status == 200, registration_message(status)
        except ValueError:
            self._send_json(400, {"ok": False, "message": "申请编号格式错误"})
            return
        except sqlite3.Error:
            self._send_json(503, {"ok": False, "message": "暂时无法核对申请，请稍后再试"})
            return
        if not ok:
            self._send_json(status, {"ok": False, "message": msg, "requestId": application})
            return
        self._send_json(
            200,
            {
                "ok": True,
                "message": msg,
                "requestId": application,
                "username": username,
                "libraryBaseUrl": LIBRARY_BASE_URL,
                "libraryName": LIBRARY_NAME,
            },
        )

    def _handle_admin_delete(self, query: dict) -> None:
        data, is_form, err_code, err_msg = self._read_post_data(MAX_PUBLIC_BODY_BYTES)
        if data is None:
            self._send_json(err_code, {"ok": False, "message": err_msg})
            return
        if not self._is_admin(query, data):
            self._deny_admin()
            return
        try:
            row_id = int(data.get("id", 0))
        except (TypeError, ValueError):
            row_id = 0
        if row_id <= 0:
            self._send_json(400, {"ok": False, "message": "Invalid id"})
            return

        with _db_lock, database() as conn:
            cur = conn.execute("DELETE FROM feedback WHERE id = ?", (row_id,))
            deleted = cur.rowcount
            mark_export_dirty(conn)
        schedule_export()

        if is_form:
            self._send_redirect(self._admin_redirect_url(query, data))
        else:
            self._send_json(200, {"ok": True, "deleted": deleted})

    def _handle_admin_status(self, query: dict) -> None:
        data, is_form, err_code, err_msg = self._read_post_data(MAX_PUBLIC_BODY_BYTES)
        if data is None:
            self._send_json(err_code, {"ok": False, "message": err_msg})
            return
        if not self._is_admin(query, data):
            self._deny_admin()
            return
        try:
            row_id = int(data.get("id", 0))
        except (TypeError, ValueError):
            row_id = 0
        new_status = str(data.get("status", "")).strip().lower()
        if row_id <= 0 or new_status not in ("open", "done"):
            self._send_json(400, {"ok": False, "message": "Invalid id or status"})
            return

        with _db_lock, database() as conn:
            cur = conn.execute("UPDATE feedback SET status = ? WHERE id = ?", (new_status, row_id))
            updated = cur.rowcount
            mark_export_dirty(conn)
        schedule_export()

        if is_form:
            self._send_redirect(self._admin_redirect_url(query, data))
        else:
            self._send_json(200, {"ok": True, "updated": updated, "status": new_status})

    def _handle_admin_clear(self, query: dict) -> None:
        data, is_form, err_code, err_msg = self._read_post_data(MAX_PUBLIC_BODY_BYTES, unique=True)
        if data is None:
            self._send_json(err_code, {"ok": False, "message": err_msg})
            return
        if not self._is_admin(query, data):
            self._deny_admin()
            return
        scope = data.get("scope")
        if scope not in ("done", "bug", "missing_song", "all"):
            self._send_json(400, {"ok": False, "message": "清理范围无效"})
            return
        if scope == "all":
            confirmed = data.get("confirm") == "yes" if is_form else data.get("confirm") is True
            if not confirmed or "expected_count" not in data or "last_id" not in data:
                self._send_json(400, {"ok": False, "message": "请预览并确认清空全部记录"})
                return

        with _db_lock, database() as conn:
            if scope == "all":
                conn.execute("BEGIN IMMEDIATE")
                preview = feedback_preview(conn)
                if (str(data["expected_count"]) != str(preview["count"])
                        or str(data["last_id"]) != str(preview["lastId"])):
                    conn.rollback()
                    self._send_json(409, {"ok": False, "message": "记录已变化，请刷新后重新确认"})
                    return
                cur = conn.execute("DELETE FROM feedback")
            elif scope == "done":
                cur = conn.execute("DELETE FROM feedback WHERE status = 'done'")
            else:
                cur = conn.execute("DELETE FROM feedback WHERE type = ?", (scope,))
            deleted = cur.rowcount
            mark_export_dirty(conn)
        schedule_export()

        print(f"{utc_now_str()} UTC feedback.clear scope={scope} deleted={deleted}", flush=True)
        if is_form:
            self._send_redirect(self._admin_redirect_url(query, data))
        else:
            self._send_json(200, {"ok": True, "deleted": deleted, "scope": scope})

    def _handle_admin_invite_create(self, query: dict) -> None:
        data, is_form, err_code, err_msg = self._read_post_data(MAX_PUBLIC_BODY_BYTES)
        if data is None:
            self._send_json(err_code, {"ok": False, "message": err_msg})
            return
        if not self._is_admin(query, data):
            self._deny_admin()
            return
        try:
            count = int(data.get("count", 1))
        except (TypeError, ValueError):
            count = 1
        try:
            max_uses = int(data.get("maxUses", 1))
        except (TypeError, ValueError):
            max_uses = 1
        try:
            expires_hours = int(data.get("expiresHours", 72))
        except (TypeError, ValueError):
            expires_hours = 72
        note = str(data.get("note", "")).strip()

        created = create_invite_codes(count=count, max_uses=max_uses, expires_hours=expires_hours, note=note)
        if is_form:
            self._send_redirect(self._admin_redirect_url(query, data, anchor="invites"))
        else:
            self._send_json(200, {"ok": True, "created": created})

    def _handle_admin_invite_change(self, query: dict, *, delete: bool) -> None:
        data, is_form, err_code, err_msg = self._read_post_data(MAX_PUBLIC_BODY_BYTES)
        if data is None:
            self._send_json(err_code, {"ok": False, "message": err_msg})
            return
        if not self._is_admin(query, data):
            self._deny_admin()
            return
        try:
            row_id = int(data.get("id", 0))
        except (TypeError, ValueError):
            row_id = 0
        if row_id <= 0:
            self._send_json(400, {"ok": False, "message": "Invalid id"})
            return

        with _db_lock, database() as conn:
            conn.execute("BEGIN IMMEDIATE")
            if conn.execute("SELECT 1 FROM registration_pending WHERE invite_id = ?", (row_id,)).fetchone():
                conn.rollback()
                self._send_json(409, {"ok": False, "message": "该邀请码有注册待核对"})
                return
            if delete:
                changed = conn.execute("DELETE FROM invite_codes WHERE id = ?", (row_id,)).rowcount
            else:
                changed = conn.execute("UPDATE invite_codes SET revoked = 1 WHERE id = ?", (row_id,)).rowcount

        if is_form:
            self._send_redirect(self._admin_redirect_url(query, data, anchor="invites"))
        else:
            key = "deleted" if delete else "revoked"
            self._send_json(200, {"ok": True, key: changed})

    def _handle_admin_invite_clear(self, query: dict) -> None:
        data, is_form, err_code, err_msg = self._read_post_data(MAX_PUBLIC_BODY_BYTES)
        if data is None:
            self._send_json(err_code, {"ok": False, "message": err_msg})
            return
        if not self._is_admin(query, data):
            self._deny_admin()
            return
        scope = str(data.get("scope", "inactive")).strip().lower()
        now = utc_now_str()
        with _db_lock, database() as conn:
            sql = """DELETE FROM invite_codes WHERE NOT EXISTS (
                         SELECT 1 FROM registration_pending WHERE invite_id = invite_codes.id
                     )"""
            if scope == "all":
                deleted = conn.execute(sql).rowcount
            else:
                deleted = conn.execute(
                    sql + " AND (revoked = 1 OR used_count >= max_uses OR (expires_at != '' AND expires_at <= ?))",
                    (now,),
                ).rowcount
            conn.commit()

        if is_form:
            self._send_redirect(self._admin_redirect_url(query, data, anchor="invites"))
        else:
            self._send_json(200, {"ok": True, "deleted": deleted, "scope": scope})

    def _handle_admin_upload_apk(self, query: dict) -> None:
        if not self._bearer(PUBLISH_TOKEN):
            self._deny_admin()
            return

        filename = (query.get("filename") or [""])[0].strip()
        if not filename:
            filename = self.headers.get("X-Filename", "").strip()
        if len(filename) > 255 or not APK_NAME_PATTERN.fullmatch(filename):
            self._send_json(400, {"ok": False, "message": "Invalid APK filename"})
            return

        expected_sha = (query.get("sha256") or [""])[0].strip().lower()
        if not expected_sha:
            expected_sha = self.headers.get("X-Expected-SHA256", "").strip().lower()
        if not re.fullmatch(r"[0-9a-f]{64}", expected_sha):
            self._send_json(400, {"ok": False, "message": "Invalid expected sha256"})
            return

        length = self._post_remaining
        if length <= 0 or length > MAX_APK_UPLOAD_BYTES:
            self._send_json(413, {"ok": False, "message": "APK size invalid or exceeds 64MB limit"})
            return

        target = Path(DOWNLOADS_DIR) / filename
        hasher = hashlib.sha256()
        written = 0
        part = None
        try:
            with tempfile.NamedTemporaryFile(dir=DOWNLOADS_DIR, suffix=".part", delete=False) as out:
                part = Path(out.name)
                while written < length:
                    chunk = self._read_post_bytes(65536)
                    if not chunk:
                        break
                    out.write(chunk)
                    hasher.update(chunk)
                    written += len(chunk)
            if written != length:
                self._send_json(400, {"ok": False, "message": "Incomplete upload body"})
                return

            actual_sha = hasher.hexdigest()
            if not hmac.compare_digest(actual_sha, expected_sha):
                self._send_json(400, {"ok": False, "message": "SHA-256 mismatch"})
                return

            with release_writer() as conn:
                # Repeating the same upload is safe. Never replace bytes at a published URL.
                if target.is_symlink() or (target.exists() and apk_details(target) != (written, actual_sha)):
                    raise ReleaseConflict("APK filename already in use")
                if not target.exists():
                    os.replace(part, target)
                    conn.execute("INSERT OR REPLACE INTO managed_apks(filename, size_bytes, sha256) VALUES(?,?,?)",
                                 (filename, written, actual_sha))
                prune_apks(conn, target)
        except ReleaseConflict as exc:
            self._send_json(409, {"ok": False, "message": str(exc)})
            return
        except (OSError, ValueError, sqlite3.Error):
            self._send_json(500, {"ok": False, "message": "Failed to store APK"})
            return
        finally:
            if part is not None:
                part.unlink(missing_ok=True)

        self._send_json(
            200,
            {
                "ok": True,
                "filename": filename,
                "size": written,
                "sizeBytes": written,
                "sha256": actual_sha,
                "downloadPath": f"/downloads/{filename}",
            },
        )

    def _handle_admin_publish_release(self, query: dict) -> None:
        data, is_form, err_code, err_msg = self._read_post_data(MAX_ADMIN_BODY_BYTES, unique=True)
        if data is None:
            self._send_json(err_code, {"ok": False, "message": err_msg})
            return
        if not self._is_admin(query, data, publish=True):
            self._deny_admin()
            return

        if is_form:
            try:
                data["versionCode"] = int(data.get("versionCode", ""))
                if data.get("sizeBytes"):
                    data["sizeBytes"] = int(data["sizeBytes"])
                else:
                    data.pop("sizeBytes", None)
                data["forceUpdate"] = data.get("forceUpdate", "").lower() in ("1", "true", "yes", "on")
            except ValueError:
                self._send_json(400, {"ok": False, "message": "请填写整数版本码和 APK 字节数"})
                return
        try:
            saved = save_latest_release(data)
        except ReleaseConflict as exc:
            self._send_json(409, {"ok": False, "message": str(exc)})
            return
        except ValueError as exc:
            self._send_json(400, {"ok": False, "message": str(exc)})
            return
        except (OSError, sqlite3.Error):
            self._send_json(500, {"ok": False, "message": "无法核对或存储版本清单"})
            return
        if is_form:
            self._send_redirect(self._admin_redirect_url(query, data, anchor="release"))
        else:
            self._send_json(200, {"ok": True, "release": saved})


if __name__ == "__main__":
    parser = argparse.ArgumentParser(allow_abbrev=False)
    actions = parser.add_mutually_exclusive_group()
    actions.add_argument("--check-release", action="store_true", help="Verify current metadata and local APK read-only")
    actions.add_argument("--backfill-release", metavar="SHA256", help="Complete local release offline using trusted digest")
    actions.add_argument("--check-access", action="store_true", help="Report library access without changing users")
    actions.add_argument("--confirm-active", metavar="USER", help="Settle a manually verified activation offline")
    actions.add_argument("--release-absent", metavar="USER", help="Release a pending request after verifying absence")
    actions.add_argument("--rebuild-export", action="store_true", help="Regenerate feedback.jsonl from SQLite")
    args = parser.parse_args()
    if args.rebuild_export:
        if not Path(DB_PATH).is_file():
            raise SystemExit("数据库不存在，未重新导出")
        try:
            if not rebuild_jsonl():
                raise SystemExit("导出期间数据有变化，请稍后重试")
        except (OSError, sqlite3.Error):
            raise SystemExit("导出失败，请检查磁盘权限及数据库版本") from None
        print("反馈已重新导出")
        raise SystemExit(0)
    if args.check_release or args.backfill_release is not None:
        try:
            release = load_latest_release() if args.check_release else backfill_release(args.backfill_release)
            if not release["versionCode"]:
                raise SystemExit("尚无版本清单")
            local = local_apk(release["downloadUrl"]) is not None
            print(json.dumps({k: release.get(k) for k in ("versionCode", "versionName", "sizeBytes", "sha256")}))
            print("本站 APK 已核验" if local else "仅核验外部托管的清单字段，请另行核对远端 APK")
        except (OSError, ValueError, sqlite3.Error) as exc:
            raise SystemExit(f"版本校验失败，请检查受信来源、清单及 APK 文件。{exc}") from None
        raise SystemExit(0)
    if args.check_access or args.confirm_active is not None or args.release_absent is not None:
        try:
            if args.check_access:
                report = access_report()
                print(json.dumps(report, ensure_ascii=False, indent=2))
                if not report["targetIds"]:
                    raise SystemExit("新用户授权配置无效或为空")
            else:
                reconcile_registration(args.confirm_active or args.release_absent, active=args.confirm_active is not None)
                print("已完成本地注册对账")
        except (UpstreamError, OSError, ValueError, sqlite3.Error, http.client.HTTPException):
            raise SystemExit("授权核对失败，请检查配置、曲库、账号状态及待处理记录")
        raise SystemExit(0)
    init_db()
    schedule_export()
    httpd = PortalServer((BIND_HOST, BIND_PORT), FeedbackHandler)
    print(f"StarChord portal & feedback server listening on http://{BIND_HOST}:{BIND_PORT}")
    httpd.serve_forever()
