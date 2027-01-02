from contextlib import contextmanager
import json
import re
from socketserver import BaseRequestHandler, ThreadingTCPServer
from threading import Event, Thread
import time
from xml.etree import ElementTree as ET

from local_audio import TRACK, api, audio_permission, seed_audio
from playlist import ADD, COMPONENT, PACKAGE, center, label


class RejectTls(BaseRequestHandler):
    def handle(self):
        self.request.settimeout(5)
        try:
            if self.request.recv(1) == b"\x16":
                self.server.attempts.append(self.server.phase)
                self.server.observed.set()
        except OSError:
            pass


@contextmanager
def count_connections(ui):
    with ThreadingTCPServer(("127.0.0.1", 0), RejectTls) as server:
        server.observed = Event()
        server.attempts = []
        server.phase = "startup"
        ui.adb("reverse", "tcp:18763", f"tcp:{server.server_address[1]}")
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            yield server
        finally:
            server.shutdown()
            thread.join()
            ui.adb("reverse", "--remove", "tcp:18763")
            (ui.evidence / "connections.json").write_text(json.dumps(server.attempts), encoding="utf-8")


def tap_system_permission(ui, allow):
    action = "allow" if allow else "deny"
    deadline = time.monotonic() + 35
    while time.monotonic() < deadline:
        raw = ui.adb("exec-out", "uiautomator", "dump", "/dev/tty")
        start, end = raw.find(b"<?xml"), raw.find(b"</hierarchy>")
        if start >= 0 and end > start:
            tree = ET.fromstring(raw[start:end + len(b"</hierarchy>")])
            for node in tree.iter("node"):
                if (node.get("package", "").endswith((".permissioncontroller", ".packageinstaller"))
                        and node.get("resource-id", "").endswith(f":id/permission_{action}_button")):
                    ui.tap(node, f"system permission {action}")
                    return
        time.sleep(.4)
    raise TimeoutError(f"Missing Android permission {action} button")


def find_by_scrolling(ui, text, *, upwards=False):
    for _ in range(6):
        ui.read()
        if any(label(n) == text for n in ui.nodes):
            return
        if not ui.nodes:
            time.sleep(.5)
            continue
        bounds = [list(map(int, re.findall(r"\d+", n.get("bounds")))) for n in ui.nodes]
        width, height = max(b[2] for b in bounds), max(b[3] for b in bounds)
        top, bottom = height // 3, height * 3 // 4
        start, end = (top, bottom) if upwards else (bottom, top)
        ui.shell(f"input swipe {width // 2} {start} {width // 2} {end} 450")
    raise AssertionError(f"Could not find {text}")


def check_toggle(ui, title, selected):
    ui.wait(title)
    row, = [n for n in ui.nodes if label(n) == title]
    y = center(row)[1]
    choices = [n for n in ui.nodes if n.get("checkable") == "true"]
    if not choices:
        raise AssertionError(f"No checkable control for {title}")
    choice = min(choices, key=lambda n: abs(center(n)[1] - y))
    if choice.get("checked") != str(selected).lower():
        raise AssertionError(f"Expected {title} to be {selected}")
    ui.log(f"{title} = {selected}")


def open_privacy(ui):
    ui.click("我的")
    ui.click("设置")
    ui.wait("远程曲库")
    find_by_scrolling(ui, "隐私与权限")
    ui.click("隐私与权限")
    ui.wait("隐私与权限", "音频访问")


def privacy(ui):
    auto = "自动检查更新"
    with count_connections(ui) as server:
        ui.launch()
        ui.wait("扫描本机", "自定义服务器")
        time.sleep(3)
        ui.snapshot("01-first")
        for perm in ("READ_MEDIA_AUDIO", "READ_EXTERNAL_STORAGE", "POST_NOTIFICATIONS"):
            if f"android.permission.{perm}: granted=true" in ui.shell("dumpsys", "package", PACKAGE):
                raise AssertionError(f"Unexpected initial permission: {perm}")
        ui.click("扫描本机")
        tap_system_permission(ui, False)
        ui.wait("未开启音频访问", "去系统设置", "暂不开启")
        ui.snapshot("02-denied")
        ui.click("暂不开启")
        server.phase = "custom"
        ui.click("自定义服务器")
        ui.wait(ADD)
        ui.snapshot("03-custom")
        ui.click("返回")
        ui.wait("我的")
        server.phase = "resume"
        ui.shell("input keyevent KEYCODE_HOME")
        time.sleep(1)
        ui.shell("am start -W -n " + COMPONENT)
        open_privacy(ui)
        check_toggle(ui, auto, False)
        ui.snapshot("04-privacy")
        ui.click("返回")
        find_by_scrolling(ui, "反馈与建议")
        ui.click("反馈与建议")
        check_toggle(ui, "附带应用版本、Android 版本和机型", False)
        ui.snapshot("05-feedback")
        ui.click("取消")
        ui.wait("设置")
        if server.attempts:
            raise AssertionError(f"Unrequested portal access: {server.attempts}")

        server.phase = "manual"
        find_by_scrolling(ui, "检查更新")
        ui.click("检查更新")
        if not server.observed.wait(15):
            raise AssertionError("Manual update check failed to reach the loopback observer")
        ui.wait("检查更新", check=lambda labels: "检查中…" not in labels)
        ui.click("隐私与权限")
        check_toggle(ui, auto, False)
        server.phase = "enabled"
        server.observed.clear()
        ui.click(auto)
        check_toggle(ui, auto, True)
        if not server.observed.wait(15):
            raise AssertionError("Opting in should trigger the first eligible check")
        ui.snapshot("06-enabled")
        server.phase = "cooldown"
        count = len(server.attempts)
        ui.shell("am", "force-stop", PACKAGE)
        ui.launch()
        open_privacy(ui)
        check_toggle(ui, auto, True)
        if len(server.attempts) != count:
            raise AssertionError("Restart bypassed update cooldown")
        ui.click(auto)
        check_toggle(ui, auto, False)
        ui.shell("am", "force-stop", PACKAGE)
        ui.launch()
        open_privacy(ui)
        check_toggle(ui, auto, False)
        ui.snapshot("07-disabled")
        if api(ui) >= 33:
            ui.click("通知管理")
            tap_system_permission(ui, False)
            ui.wait("通知管理", "未开启")
            if "android.permission.POST_NOTIFICATIONS: granted=true" in ui.shell("dumpsys", "package", PACKAGE):
                raise AssertionError("Notifications granted after denial")
        seed_audio(ui)
        ui.click("音频访问")
        deadline = time.monotonic() + 15
        while "com.android.settings/" not in ui.shell("dumpsys", "window", "windows"):
            if time.monotonic() > deadline:
                raise TimeoutError("Cannot open app settings")
            time.sleep(.5)
        ui.shell("pm", "grant", PACKAGE, audio_permission(ui))
        ui.shell("input keyevent KEYCODE_BACK")
        ui.wait("音频访问", "已允许")
        ui.snapshot("08-granted")
        ui.click("返回")
        ui.click("返回")
        ui.click("全部曲库")
        ui.wait(TRACK)
        ui.snapshot("09-local")
        ui.shell("pm", "revoke", PACKAGE, audio_permission(ui))
        ui.shell("am", "force-stop", PACKAGE)
        ui.launch()
        ui.wait("扫描本机", check=lambda values: TRACK not in values)
        ui.snapshot("10-revoked")
        if len(server.attempts) != count:
            raise AssertionError("Unexpected automatic update after disabling")
        server.phase = "cloud"
        server.observed.clear()
        ui.click("登录 / 注册云曲库")
        if not server.observed.wait(15):
            raise AssertionError("Explicit cloud sign-in did not request configuration")
        ui.wait("重新获取配置")
        ui.snapshot("11-cloud-failed")
        server.phase = "retry"
        server.observed.clear()
        ui.click("重新获取配置")
        if not server.observed.wait(15):
            raise AssertionError("Cloud configuration retry did not make a request")
        ui.wait("重新获取配置")
        ui.snapshot("12-cloud-retry")
        return {"unrequested": 0, "manual": server.attempts.count("manual"),
                "enabled": server.attempts.count("enabled"), "cloud": server.attempts.count("cloud"),
                "retry": server.attempts.count("retry")}
