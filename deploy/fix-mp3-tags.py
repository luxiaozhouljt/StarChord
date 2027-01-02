#!/usr/bin/env python3
"""
StarChord MP3 ID3 Tag Mojibake Batch Cleaner (Source-level permanent fix for Navidrome / PC libraries).

Scans a music directory recursively, detects legacy non-UTF-8 MP3 ID3v1 / ID3v2.3 tags
(GBK / GB18030 / Big5 / Shift-JIS / EUC-KR / UTF-8-in-Latin1 / UTF-8-as-GBK), and
converts them cleanly to standard ID3v2.4 UTF-8 so Navidrome Web UI and every player
display titles, artists, albums, and lyrics accurately.

Usage:
  1. Install mutagen once (if not installed):
       pip install mutagen
  2. Preview changes first (safe read-only dry-run by default):
       python fix-mp3-tags.py "D:\\Music"
  3. Apply after review. Keep the printed backup receipts for per-file rollback:
       python fix-mp3-tags.py "D:\\Music" --apply
  4. Trigger a Navidrome Full Scan afterward to refresh the catalog.
  5. To undo one change:
       python fix-mp3-tags.py "D:\\Music" --restore "E:\\Backups\\receipt.json"
"""

import argparse
import hashlib
import shutil
import tempfile
import uuid
import json
import os
import sys
from pathlib import Path

CP1252_TO_BYTE = {
    "\u20ac": 0x80, "\u201a": 0x82, "\u0192": 0x83, "\u201e": 0x84,
    "\u2026": 0x85, "\u2020": 0x86, "\u2021": 0x87, "\u02c6": 0x88,
    "\u2030": 0x89, "\u0160": 0x8a, "\u2039": 0x8b, "\u0152": 0x8c,
    "\u017d": 0x8e, "\u2018": 0x91, "\u2019": 0x92, "\u201c": 0x93,
    "\u201d": 0x94, "\u2022": 0x95, "\u2013": 0x96, "\u2014": 0x97,
    "\u02dc": 0x98, "\u2122": 0x99, "\u0161": 0x9a, "\u203a": 0x9b,
    "\u0153": 0x9c, "\u017e": 0x9e, "\u0178": 0x9f,
}

EXTRA_ALLOWED_PUNCT = set("‐–—…·‘’“”°×÷±☆★♪♫♡♥")


def is_cjk_ideograph(ch: str) -> bool:
    c = ord(ch)
    return (0x4E00 <= c <= 0x9FFF) or (0x3400 <= c <= 0x4DBF)


def is_east_asian_script(ch: str) -> bool:
    c = ord(ch)
    return (
        is_cjk_ideograph(ch)
        or (0x3040 <= c <= 0x309F)
        or (0x30A0 <= c <= 0x30FF)
        or (0xAC00 <= c <= 0xD7AF)
    )


def is_allowed_punct(ch: str) -> bool:
    c = ord(ch)
    return (0x3000 <= c <= 0x303F) or (0xFF00 <= c <= 0xFFEF) or (ch in EXTRA_ALLOWED_PUNCT)


def is_single_byte_char(ch: str) -> bool:
    return ord(ch) <= 0xFF or ch in CP1252_TO_BYTE


def decode_if_valid_east_asian(raw_bytes: bytes, encoding: str, original: str, ratio: int, high_count: int) -> str | None:
    try:
        decoded = raw_bytes.decode(encoding, errors="strict")
    except Exception:
        return None
    if not decoded or decoded == original:
        return None

    script_count = 0
    punct_count = 0
    for ch in decoded:
        c = ord(ch)
        if c < 0x80:
            if c < 0x20 and ch not in ("\n", "\r", "\t"):
                return None
            continue
        if is_east_asian_script(ch):
            script_count += 1
        elif is_allowed_punct(ch):
            punct_count += 1
        else:
            return None

    if script_count == 0:
        return None
    if (script_count + punct_count) * ratio < high_count:
        return None
    return decoded


def score_gb18030(b: bytes) -> int:
    score, i = 0, 0
    while i < len(b):
        if b[i] < 0x80:
            i += 1
            continue
        if i + 1 >= len(b):
            break
        b0, b1 = b[i], b[i + 1]
        if (0xB0 <= b0 <= 0xD7 and 0xA1 <= b1 <= 0xFE) or (b0 in (0xA4, 0xA5) and 0xA1 <= b1 <= 0xFE) or (b0 == 0xA9 and b1 == 0x60):
            score += 4
        elif (0xD8 <= b0 <= 0xF7 and 0xA1 <= b1 <= 0xFE) or (0xA1 <= b0 <= 0xA3 and 0xA1 <= b1 <= 0xFE):
            score += 2
        else:
            score -= 1
        i += 2
    return score


def score_big5(b: bytes) -> int:
    score, i = 0, 0
    while i < len(b):
        if b[i] < 0x80:
            i += 1
            continue
        if i + 1 >= len(b):
            break
        b0, b1 = b[i], b[i + 1]
        if 0xA4 <= b0 <= 0xC6 and 0x40 <= b1 <= 0x7E:
            score += 4
        elif 0xA4 <= b0 <= 0xC6 and 0xA1 <= b1 <= 0xFE:
            score += 3
        elif 0xA1 <= b0 <= 0xA3 and (0x40 <= b1 <= 0x7E or 0xA1 <= b1 <= 0xFE):
            score += 2
        else:
            score -= 1
        i += 2
    return score


def score_sjis(decoded: str) -> int:
    score = 0
    for ch in decoded:
        c = ord(ch)
        if 0x3040 <= c <= 0x30FF:
            score += 4
        elif 0x4E00 <= c <= 0x9FFF:
            score += 2
        elif 0xFF61 <= c <= 0xFF9F:
            score -= 4
    return score


def has_adjacent_double_byte(b: bytes) -> bool:
    i = 0
    while i < len(b) - 1:
        b0, b1 = b[i], b[i + 1]
        is_gb_kr = 0x81 <= b0 <= 0xFE and 0xA1 <= b1 <= 0xFE
        is_big5 = 0xA1 <= b0 <= 0xF9 and (0x40 <= b1 <= 0x7E or 0xA1 <= b1 <= 0xFE)
        is_sjis = (0x81 <= b0 <= 0x9F or 0xE0 <= b0 <= 0xFC) and (0x80 <= b1 <= 0xFC and b1 != 0x7F)
        if is_gb_kr or is_big5 or is_sjis:
            return True
        i += 1
    return False


def repair_single_byte_segment(seg: str) -> str:
    if len(seg) < 2:
        return seg
    raw_bytes = bytearray()
    high_count = 0
    for ch in seg:
        c = ord(ch)
        if c <= 0xFF:
            b = c
        elif ch in CP1252_TO_BYTE:
            b = CP1252_TO_BYTE[ch]
        else:
            return seg
        if b >= 0x80:
            high_count += 1
        raw_bytes.append(b)

    if high_count < 2:
        return seg

    b_bytes = bytes(raw_bytes)
    utf8 = decode_if_valid_east_asian(b_bytes, "utf-8", seg, 3, high_count)
    if utf8 is not None:
        return utf8

    if not has_adjacent_double_byte(b_bytes):
        return seg

    gb = decode_if_valid_east_asian(b_bytes, "gb18030", seg, 2, high_count)
    b5 = decode_if_valid_east_asian(b_bytes, "big5", seg, 2, high_count)
    sj = decode_if_valid_east_asian(b_bytes, "shift_jis", seg, 2, high_count)

    best_text = None
    best_score = 0
    if gb is not None:
        sc = score_gb18030(b_bytes)
        if sc > best_score:
            best_text, best_score = gb, sc
    if b5 is not None:
        sc = score_big5(b_bytes)
        if sc > best_score:
            best_text, best_score = b5, sc
    if sj is not None:
        sc = score_sjis(sj)
        if sc > best_score:
            best_text, best_score = sj, sc
    if best_text is not None:
        return best_text

    kr = decode_if_valid_east_asian(b_bytes, "cp949", seg, 2, high_count)
    if kr is not None and any(0xAC00 <= ord(ch) <= 0xD7AF for ch in kr):
        return kr
    return seg


def repair_utf8_as_gbk(text: str) -> str:
    out = []
    i = 0
    n = len(text)
    while i < n:
        if not is_cjk_ideograph(text[i]):
            out.append(text[i])
            i += 1
            continue
        start = i
        while i < n and (is_cjk_ideograph(text[i]) or is_allowed_punct(text[i])):
            i += 1
        run = text[start:i]
        fixed = None
        if len(run) >= 3:
            try:
                dec = run.encode("gb18030", errors="strict").decode("utf-8", errors="strict")
                if 2 <= len(dec) < len(run):
                    scripts = sum(1 for ch in dec if is_east_asian_script(ch))
                    valid = all(ord(ch) >= 0x80 and (is_east_asian_script(ch) or is_allowed_punct(ch)) for ch in dec)
                    if valid and scripts >= 2:
                        fixed = dec
            except Exception:
                pass
        out.append(fixed if fixed is not None else run)
    return "".join(out)


def repair_mojibake(raw: str) -> str:
    if len(raw) < 2 or all(ord(ch) < 0x80 for ch in raw):
        return raw

    out = []
    i = 0
    n = len(raw)
    while i < n:
        if not is_single_byte_char(raw[i]):
            out.append(raw[i])
            i += 1
            continue
        start = i
        high = 0
        while i < n and is_single_byte_char(raw[i]):
            if ord(raw[i]) >= 0x80:
                high += 1
            i += 1
        seg = raw[start:i]
        out.append(repair_single_byte_segment(seg) if high >= 2 else seg)

    return repair_utf8_as_gbk("".join(out))


TEXT_FRAME_IDS = ("TIT2", "TPE1", "TPE2", "TALB", "TCON", "TCOM", "TIT1", "TIT3", "TPUB", "COMM")


def file_digest(path: Path, skip: int = 0) -> str:
    with path.open("rb") as stream:
        stream.seek(skip)
        digest = hashlib.sha256()
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
        return digest.hexdigest()


def payload_offset(path: Path) -> int:
    # Preserve everything after the original ID3v2 tag, including any ID3v1 footer.
    with path.open("rb") as stream:
        header = stream.read(10)
    if header[:3] != b"ID3":
        return 0
    if (len(header) != 10 or header[3] not in (2, 3, 4) or any(b >= 128 for b in header[6:]) or
            (header[3] == 4 and header[5] & 0x10)):
        raise ValueError("不支持或损坏的标签头，保留原件")
    size = 0
    for byte in header[6:]:
        size = (size << 7) | byte
    if size + 10 > path.stat().st_size:
        raise ValueError("标签长度超过文件大小")
    return size + 10


def ensure_track(root: Path, path: Path) -> None:
    if (path.suffix.lower() != ".mp3" or not path.is_file() or path.resolve() != path or
            not path.is_relative_to(root) or path.stat().st_nlink != 1):
        raise ValueError("仅处理曲库内的独立普通 MP3 文件，跳过链接")


def write_copy(source: Path, destination: Path) -> None:
    with source.open("rb") as src, destination.open("wb") as dst:
        shutil.copyfileobj(src, dst)
        dst.flush()
        os.fsync(dst.fileno())
    shutil.copystat(source, destination)


def save_verified(path: Path, root: Path, tags, backup_dir: Path, expected: str) -> Path:
    from mutagen.id3 import ID3
    ensure_track(root, path)
    offset = payload_offset(path)
    backup_dir.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=backup_dir, suffix=".original", delete=False) as out:
        backup = Path(out.name)
    write_copy(path, backup)
    if file_digest(backup) != expected:
        raise ValueError("文件已变化或备份校验失败，已停止写入")

    with tempfile.NamedTemporaryFile(dir=path.parent, suffix=".pending", delete=False) as out:
        pending = Path(out.name)
    try:
        # Write a new ID3v2 header to an empty file, then copy the payload verbatim.
        tags.save(str(pending), v2_version=4)
        with backup.open("rb") as src, pending.open("ab") as dst:
            src.seek(offset)
            shutil.copyfileobj(src, dst)
            dst.flush()
            os.fsync(dst.fileno())
        restored = ID3(str(pending))
        if (restored.version[:2] != (2, 4) or
                any(str(restored.get(k)) != str(v) for k, v in tags.items() if v.FrameID in TEXT_FRAME_IDS + ("USLT",)) or
                file_digest(pending, payload_offset(pending)) != file_digest(backup, offset)):
            raise ValueError("标签或音频读回校验失败，已保留原件")
        shutil.copymode(backup, pending)
        receipt = backup.with_suffix(".json")
        with receipt.open("x", encoding="utf-8") as out:
            json.dump({"file": path.relative_to(root).as_posix(), "before": expected, "after": file_digest(pending)},
                      out, ensure_ascii=False)
            out.flush()
            os.fsync(out.fileno())
        ensure_track(root, path)
        if file_digest(path) != expected:
            raise ValueError("原文件在处理期间发生变化，已停止写入")
        os.replace(pending, path)
        return receipt
    finally:
        pending.unlink(missing_ok=True)


def restore_track(root: Path, receipt: Path) -> Path:
    if receipt.suffix.lower() != ".json" or receipt.is_symlink():
        raise ValueError("请选择单个备份凭条")
    record = json.loads(receipt.read_text("utf-8"))
    relative = Path(record["file"])
    if relative.is_absolute() or ".." in relative.parts or relative.drive:
        raise ValueError("无效备份路径")
    path = root / relative
    ensure_track(root, path)
    backup = receipt.with_suffix(".original")
    if not backup.is_file() or backup.is_symlink() or file_digest(backup) != record["before"]:
        raise ValueError("原件备份校验失败")
    if file_digest(path) == record["before"]:
        return path
    if file_digest(path) != record["after"]:
        raise ValueError("修复后文件已再次变化，拒绝覆盖")
    with tempfile.NamedTemporaryFile(dir=path.parent, suffix=".pending", delete=False) as out:
        pending = Path(out.name)
    try:
        write_copy(backup, pending)
        ensure_track(root, path)
        if file_digest(pending) != record["before"] or file_digest(path) != record["after"]:
            raise ValueError("恢复前校验失败")
        os.replace(pending, path)
        return path
    finally:
        pending.unlink(missing_ok=True)


def process_mp3(path: Path, root: Path, backup_dir: Path | None) -> tuple[list[dict], Path | None]:
    from mutagen.id3 import ID3, Encoding, ID3NoHeaderError

    ensure_track(root, path)
    expected = file_digest(path) if backup_dir else None
    try:
        tags = ID3(str(path))
    except ID3NoHeaderError:
        return [], None

    changes: list[dict] = []
    dirty = False

    for frame_id in TEXT_FRAME_IDS:
        for frame in tags.getall(frame_id):
            new_texts = []
            frame_changed = False
            for val in getattr(frame, "text", []):
                s = str(val)
                fixed = repair_mojibake(s)
                if fixed != s:
                    frame_changed = True
                    changes.append({"frame": frame_id, "before": s, "after": fixed})
                new_texts.append(fixed)
            if frame_changed:
                frame.text = new_texts
                frame.encoding = Encoding.UTF8
                dirty = True

    for frame in tags.getall("USLT"):
        if hasattr(frame, "text") and isinstance(frame.text, str):
            repaired_lines = "".join(repair_mojibake(line) for line in frame.text.splitlines(keepends=True))
            if repaired_lines != frame.text:
                changes.append({"frame": "USLT", "before": frame.text[:60], "after": repaired_lines[:60]})
                frame.text = repaired_lines
                frame.encoding = Encoding.UTF8
                dirty = True

    receipt = save_verified(path, root, tags, backup_dir, expected) if dirty and backup_dir else None
    return changes, receipt


def main() -> int:
    parser = argparse.ArgumentParser(description="Batch-clean mojibake MP3 ID3 tags to standard ID3v2.4 UTF-8.")
    parser.add_argument("music_dir", help="Root music directory to scan recursively")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--restore", type=Path, help="Restore a single file using its verified backup receipt")
    parser.add_argument("--backup-dir", type=Path, help="Backup location outside the music tree")
    mode.add_argument("--apply", action="store_true", help="Write repaired UTF-8 tags to MP3 files (default is dry-run preview)")
    parser.add_argument("--report", default="", help="Optional JSON report path listing every repaired file")
    args = parser.parse_args()

    root = Path(args.music_dir).resolve()
    if not root.is_dir():
        print(f"目录不存在：{root}", file=sys.stderr)
        return 1
    if args.restore:
        try:
            print("已还原", restore_track(root, args.restore))
            return 0
        except (OSError, ValueError, KeyError, TypeError) as exc:
            print(f"还原失败：{exc}", file=sys.stderr)
            return 1

    backup_dir = None
    if args.apply:
        parent = (args.backup_dir or root.parent / (root.name + ".starchord-backups")).resolve()
        if parent.is_relative_to(root):
            parser.error("备份目录必须在曲库外")
        backup_dir = parent / uuid.uuid4().hex
        print(f"本批原件备份位置：{backup_dir}")
    if args.report and (Path(args.report).exists() or Path(args.report).suffix.lower() != ".json"):
        parser.error("请指定尚未存在的 JSON 报告文件")

    try:
        import mutagen  # noqa: F401
    except ImportError:
        print("缺少依赖 mutagen，请先运行：pip install mutagen", file=sys.stderr)
        return 2

    mode_label = "正式写入 (ID3v2.4 UTF-8)" if args.apply else "预览模式 (--dry-run，不修改任何文件)"
    print(f"=== StarChord MP3 标签乱码批量清洗 [{mode_label}] ===")
    print(f"扫描目录：{root}")

    scanned = 0
    failed = 0
    repaired_files = 0
    report_items = []

    def walk_error(exc: OSError) -> None:
        nonlocal failed
        failed += 1
        report_items.append({"file": exc.filename, "error": str(exc)})
        print(f"[skip] {exc}", file=sys.stderr)

    for dirpath, dirs, filenames in os.walk(root, onerror=walk_error):
        # Avoid following Windows junctions and directory links, including cycles.
        for name in dirs[:]:
            child = Path(dirpath) / name
            try:
                if child.is_symlink() or child.resolve() != child:
                    dirs.remove(name)
            except (OSError, RuntimeError) as exc:
                dirs.remove(name)
                walk_error(OSError(1, str(exc), str(child)))
        for fn in sorted(filenames):
            if not fn.lower().endswith(".mp3"):
                continue
            scanned += 1
            mp3_path = Path(dirpath) / fn
            try:
                changes, receipt = process_mp3(mp3_path, root, backup_dir)
            except Exception as exc:
                failed += 1
                report_items.append({"file": str(mp3_path.relative_to(root)), "error": str(exc)})
                print(f"[跳过] {mp3_path}: {exc}")
                continue
            if changes:
                repaired_files += 1
                rel = mp3_path.relative_to(root)
                print(f"\n[{repaired_files}] {rel}")
                for ch in changes:
                    print(f"    {ch['frame']}: {ch['before']}  -->  {ch['after']}")
                if receipt:
                    print(f"    还原凭条：{receipt}")
                report_items.append({"file": str(rel), "changes": changes, "receipt": str(receipt) if receipt else None})

    print("\n============================================================")
    print(f"共扫描 MP3：{scanned} 首；发现并{'已修复' if args.apply else '待修复'}：{repaired_files} 首")
    if not args.apply and repaired_files > 0:
        print("确认以上预览结果无误后，加 --apply 参数即可永久写入 UTF-8 标签，随后在 Navidrome 触发一次 Full Scan。")

    if args.report:
        with Path(args.report).open("x", encoding="utf-8") as output:
            json.dump(report_items, output, ensure_ascii=False, indent=2)
        print(f"已导出报告：{args.report}")
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
