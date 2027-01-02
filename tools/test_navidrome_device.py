"""断网模拟器上的 Navidrome 回归检查。仅使用合成曲库和临时设备。

检查连接、同步、502 恢复以及下载完成后直接离线播放。仅使用仓库的静音文件。
在仓库根目录运行，先确认账号场景的模拟器环境可用。
    python -B .agents/skills/verify-starchord/scripts/verify.py doctor --scenario accounts
    python -B tools/test_navidrome_device.py app/build/outputs/apk/debug/app-debug.apk

保留 Android 11 默认镜像。这一版 Android 与桌面 JVM 解析时区偏移的行为不同。
"""
import argparse
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re
import sys
from threading import Lock, Thread
from urllib.parse import parse_qs, urlsplit

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / ".agents/skills/verify-starchord/scripts"))
import verify
from local_audio import TRACK
from playlist import ADD, ADDRESS, Player, label
from upgrade import expand, install, isolate, verify_offline


class Catalog(ThreadingHTTPServer):
    def __init__(self):
        super().__init__(("127.0.0.1", 0), Handler)
        self.lock = Lock()
        self.phase = "connect"
        self.calls = {}
        self.scan = "2027-01-02T04:07:12.247+08:00"

    def count(self):
        with self.lock:
            return self.calls.get(self.phase, Counter()).copy()

    def reply(self, url):
        method = url.path.rsplit("/", 1)[-1].removesuffix(".view")
        if method not in ("ping", "getScanStatus", "search3", "getStarred2", "stream") or url.path != f"/rest/{method}.view":
            method = "unexpected"
        with self.lock:
            phase = self.phase
            counts = self.calls.setdefault(phase, Counter())
            counts[method] += 1
            if phase == "outage" or (phase == "connect" and method == "ping" and counts[method] == 1):
                return 502, b""
            scan = self.scan
        if method == "stream":
            query = parse_qs(url.query)
            if phase != "download" or query.get("id") != ["1"] or query.get("format") != ["raw"]:
                return 502, b""
            return 200, (Path(verify.__file__).resolve().parents[1] / "fixtures" / (TRACK + ".flac")).read_bytes()
        result = dict(status="ok", version="1.16.1", type="navidrome", openSubsonic=True)
        if method == "getScanStatus":
            result["scanStatus"] = dict(count=4, folderCount=1, scanning=False, lastScan=scan)
        elif method == "search3":
            query = parse_qs(url.query)
            offset = max(0, int(query["songOffset"][0]))
            songs = [dict(id=str(i), title=TRACK if i == 1 else f"Sample {i}", duration=120, suffix="flac", artist="StarChord")
                     for i in range(offset + 1, min(4, offset + int(query["songCount"][0])) + 1)]
            result["searchResult3"] = dict(song=songs)
        elif method == "getStarred2":
            result["starred2"] = dict(song=[{"id": "1"}])
        elif method != "ping":
            return 404, b""
        return 200, json.dumps({"subsonic-response": result}).encode()


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass  # Do not log URLs containing Subsonic authentication parameters.

    def do_GET(self):
        code, body = self.server.reply(urlsplit(self.path))
        self.send_response(code)
        self.send_header("Content-Type", "audio/flac" if body.startswith(b"fLaC") else "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def exercise(ui, server):
    ui.launch()
    ui.click("自定义服务器")
    ui.click(ADD)
    ui.wait("Navidrome", "服务器地址")
    ui.enter("服务器地址", ADDRESS)
    ui.hide_keyboard()
    consent, = [n for n in ui.nodes if n.get("class") == "android.widget.CheckBox" and n.get("checkable") == "true"]
    ui.tap(consent, "允许测试实例的本地 HTTP")
    ui.wait("账号")
    ui.enter("账号", "localFixture")
    ui.hide_keyboard()
    ui.wait("保存", check=lambda _: any(label(n) == "保存" and n.get("enabled") == "true" for n in ui.nodes))

    def sync(phase, action, expected, scan=None):
        with server.lock:
            server.phase = phase
            if scan is not None:
                server.scan = scan
        ui.click(action)

        def completed(labels):
            if phase == "outage":
                return any(s.startswith("4 首") and "502" in s and "同步未完成" in s for s in labels)
            return server.count()["getStarred2"] and any(s.startswith("4 首") and "在线" in s for s in labels)

        ui.wait(ADDRESS, "同步", check=completed)
        ui.snapshot(phase)
        actual = dict(server.count())
        if actual != expected:
            raise AssertionError(f"{phase}: expected {expected}, got {actual}")

    quick = dict(ping=1, getScanStatus=1, getStarred2=1)
    full = dict(quick, getScanStatus=2, search3=2)
    sync("connect", "保存", dict(full, ping=2))
    sync("unchanged", "同步", quick)
    sync("changed", "同步", full, "2027-01-02T04:07:12.248+08:00")
    sync("force", "完整同步", full)
    sync("outage", "同步", dict(ping=2))
    sync("recovered", "同步", quick)
    sync("noVersion", "同步", full, "")
    sync("noVersionAgain", "同步", full)
    offline_playback(ui, server)


def offline_playback(ui, server):
    # Keep Android offline. The explicit download alone can fetch the silent fixture via adb reverse.
    with server.lock:
        server.phase = "preview"
    ui.shell("am", "force-stop", ui.package)
    ui.launch()
    ui.click("我的")
    ui.click("我喜欢")
    ui.click(TRACK)
    expand(ui, playing=False)
    ui.wait("重试", "下载")
    ui.snapshot("before-download")
    if server.count()["stream"] or not any(label(n) == "未连接网络" for n in ui.nodes):
        raise AssertionError("Expected offline warning without a stream request")

    with server.lock:
        server.phase = "download"
    ui.click("下载")
    ui.wait("已下载", "播放", check=lambda labels: "重试" not in labels and "暂停" not in labels)
    ui.snapshot("downloaded")
    if server.count()["stream"] != 1:
        raise AssertionError("Expected a single manual download")
    with server.lock:
        server.phase = "cached"
    ui.click("播放")
    ui.wait("暂停", "已下载", check=lambda labels: any(re.fullmatch(r"00:(?:0[2-9]|[1-5][0-9])", t) for t in labels))
    ui.snapshot("playing")
    ui.click("暂停")
    ui.wait("播放", "已下载")
    if server.count()["stream"]:
        raise AssertionError("Re-requested audio after a completed download")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("candidate", metavar="apk", type=Path)
    parser.set_defaults(previous=None, bundle=None)
    args = parser.parse_args()
    with verify.package_snapshot(args):
        check_apk(args.candidate)


def check_apk(apk):
    tools = verify.toolchain(None)
    verify.check_port(tools[1], 5582)
    metadata = verify.apk_metadata(tools[0], "debug", apk)
    out = verify.new_evidence("navidrome-")
    print("Evidence", out, flush=True)
    result = dict(status="FAIL", image=verify.DEFAULT_IMAGE, sha256=metadata["sha256"])
    try:
        with verify.fresh_emulator(tools, 5582, out) as adb:
            ui = Player(adb, out)
            ui.shell("settings put global animator_duration_scale 0; settings put global transition_animation_scale 0; "
                     "settings put global window_animation_scale 0; settings put secure show_ime_with_hard_keyboard 0; "
                     "wm density 355; wm dismiss-keyguard")
            verify.wait_for_home(ui)
            isolate(ui)
            install(ui, apk, metadata["version"])
            with Catalog() as server:
                result["counts"] = server.calls
                adb("reverse", "tcp:18762", f"tcp:{server.server_port}")
                worker = Thread(target=server.serve_forever, daemon=True)
                worker.start()
                try:
                    exercise(ui, server)
                    verify_offline(ui)
                finally:
                    server.shutdown()
                    worker.join()
                    adb("reverse", "--remove", "tcp:18762")
        result["status"] = "PASS"
        print("PASS", out / "summary.json")
    finally:
        (out / "summary.json").write_text(json.dumps(result, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
