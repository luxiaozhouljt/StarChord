"""Drive StarChord through Android's accessibility tree, without a test-only app API."""

import re
import time
from xml.etree import ElementTree as ET

from catalog import TITLES, USERS


PACKAGE = "com.starchord.app.debug"
DISPLAY_WIDTH, DISPLAY_HEIGHT, DISPLAY_DENSITY = 720, 1520, 240
COMPONENT = PACKAGE + "/com.starchord.app.MainActivity"
NAME = "StarMix"
ADDRESS = "http://127.0.0.1:18762"
ADD = "添加自定义服务器（Navidrome / WebDAV）"
KEPT = ("Alpha", "Cedar")


def label(node):
    return node.get("text") or node.get("content-desc", "")


def center(node):
    x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", node.get("bounds")))
    if x1 >= x2 or y1 >= y2:
        raise RuntimeError(f"Hidden control: {label(node)}")
    return (x1 + x2) // 2, (y1 + y2) // 2


def ime_above_navigation_bar(insets):
    primary = True
    ime_height, nav_height = None, 0
    for line in insets.splitlines():
        display = re.search(r"Display: mDisplayId=(\d+)", line)
        if display:
            primary = display[1] == "0"
        if not primary:
            continue
        kind = re.search(r"\bm?type=(?:ITYPE_)?(ime|navigation_?bars?)\b", line, re.I)
        if not kind:
            continue
        frame = re.search(r"\bm?frame=\[-?\d+,(-?\d+)]\[-?\d+,(-?\d+)]", line, re.I)
        visible = re.search(r"\bm?visible=true\b", line, re.I)
        height = max(0, int(frame[2]) - int(frame[1])) if frame and visible else 0
        if kind[1].lower() == "ime":
            ime_height = max(ime_height or 0, height)
        else:
            nav_height = max(nav_height, height)
    return ime_height is None or ime_height > nav_height


class Player:
    def __init__(self, adb, evidence, package=PACKAGE):
        self.adb = adb
        self.evidence = evidence
        self.package = package
        self.component = package + "/com.starchord.app.MainActivity"
        self.nodes = []

    def log(self, text):
        print(text, flush=True)
        with (self.evidence / "actions.txt").open("a", encoding="utf-8") as f:
            print(time.strftime("%H:%M:%S"), text, file=f)

    def shell(self, *args):
        return self.adb("shell", *args).decode("utf-8", "replace").strip()

    def snapshot(self, name):
        self.log("capture " + name)
        (self.evidence / f"{name}.xml").write_bytes(self.xml)
        image = self.adb("exec-out", "screencap", "-p")
        if not image.startswith(b"\x89PNG\r\n\x1a\n"):
            raise RuntimeError("Invalid screencap")
        (self.evidence / f"{name}.png").write_bytes(image)

    def read(self):
        raw = self.adb("exec-out", "uiautomator", "dump", "/dev/tty")
        start, end = raw.find(b"<?xml"), raw.find(b"</hierarchy>")
        self.nodes = []
        if start < 0 or end < 0:
            return
        self.xml = raw[start:end + len(b"</hierarchy>")]
        self.nodes = [n for n in ET.fromstring(self.xml).iter("node") if n.get("package") == self.package]

    def wait(self, *labels, check=None, timeout=45):
        deadline = time.monotonic() + timeout
        while True:
            self.read()
            visible = [label(n) for n in self.nodes if label(n)]
            if visible and all(text in visible for text in labels) and (not check or check(visible)):
                return
            if time.monotonic() >= deadline:
                raise TimeoutError(f"Missing controls: {set(labels) - set(visible)}")
            time.sleep(.5)

    def tap(self, node, text):
        self.log("tap " + text)
        x, y = center(node)
        self.shell("input", "tap", str(x), str(y))
        self.nodes = []
        time.sleep(.45)

    def click(self, text, *, row=None):
        if not self.nodes or not any(label(n) == text for n in self.nodes):
            self.wait(text)
        targets = [n for n in self.nodes if label(n) == text]
        if row:
            title, = [n for n in self.nodes if label(n) == row]
            y = center(title)[1]
            targets = [min(targets, key=lambda n: abs(center(n)[1] - y))]
        target, = targets
        self.tap(target, f"{row} / {text}" if row else text)

    def enter(self, hint, value):
        self.click(hint)
        self.log("type " + value)
        self.shell("input", "text", value)
        self.wait(value)

    def hide_keyboard(self):
        state = self.shell("dumpsys input_method | grep -E 'mInputShown=|mIsInputViewShown=|mImeWindowVis=' || true")
        shown = re.findall(r"m(?:InputShown|IsInputViewShown)=(true|false)", state)
        window = re.search(r"mImeWindowVis=(0x[\da-fA-F]+|\d+)", state)
        self.log(f"IME shown={shown} window={window[1] if window else 'unknown'}")
        if not shown or "false" in shown or (window and not int(window[1], 0) & 2):
            return
        insets = self.shell("dumpsys window | grep -Ei "
                            "'Display: mDisplayId=|type=(ITYPE_)?(ime|navigation_?bar)' || true")
        if not ime_above_navigation_bar(insets):
            self.log("No keyboard above the navigation bar")
            return
        self.log("hide soft keyboard")
        self.shell("input keyevent KEYCODE_BACK")
        self.wait()

    def launch(self):
        self.log("start " + self.component)
        s = self.shell("am", "start", "-W", "-n", self.component)
        if "Status: ok" not in s:
            raise RuntimeError(s)
        try:
            self.wait("发现", "我的", timeout=90)
        except TimeoutError:
            focus = self.shell("dumpsys window | grep mCurrentFocus | head -n 1")
            component = re.search(r"(Application Not Responding: [\w.]+|[a-zA-Z][\w.]+/[\w.$]+)", focus)
            self.log("Focused component: " + (component[1] if component else "unknown"))
            self.log("App running: " + str(bool(self.shell(f"pidof {self.package} || true"))))
            raise

    def add_server(self, owner=None, password=""):
        self.click(ADD)
        self.click("WebDAV")
        self.enter("服务器地址", ADDRESS)
        self.hide_keyboard()
        consent, = [n for n in self.nodes if n.get("class") == "android.widget.CheckBox"
                    and n.get("checkable") == "true"]
        self.tap(consent, "允许测试实例的本地 HTTP")
        self.wait("保存", check=lambda _: any(n.get("class") == "android.widget.CheckBox"
                                             and n.get("checked") == "true" for n in self.nodes))
        if owner:
            self.click("账号")
            self.shell("input", "text", USERS[owner])
            self.wait("保存", check=lambda v: USERS[owner] in v)
            if password:
                self.click("密码")
                self.shell("input", "text", password)
                self.wait("保存")
            self.hide_keyboard()
        self.wait("保存", check=lambda _: any(label(n) == "保存" and n.get("enabled") == "true" for n in self.nodes))
        self.click("保存")

    def check_sync(self, name):
        self.wait(ADDRESS + "/", "移除", check=lambda v: any(s.startswith("4 首 · ") for s in v))
        self.snapshot(name)

    def open_servers(self):
        self.click("返回")
        self.click("设置")
        self.click("远程曲库")

    def remove_server(self):
        self.wait(ADDRESS + "/", "移除")
        self.click("移除")
        self.wait("移除「WebDAV」", "取消")
        self.click("移除")
        self.wait(ADD, check=lambda v: "移除" not in v)

    def back_to_mix(self):
        self.click("返回")
        self.click("返回")
        self.click(NAME)

    def create_mix(self, titles=TITLES):
        self.click("我的")
        self.click("全部曲库")
        for i, title in enumerate(titles):
            self.wait(*TITLES, "更多")
            self.click("更多", row=title)
            self.click("加入歌单")
            if i == 0:
                self.click("新建歌单")
                self.enter("输入歌单名称", NAME)
                self.click("创建并加入")
            else:
                self.click(NAME)
        self.wait(*TITLES, "返回")
        self.click("返回")
        self.click(NAME)

    def verify_order(self, name, titles, detached):
        count = f"{len(titles)} 首"
        if detached:
            count += f" · {len(titles)} 首不可用"
        self.wait(NAME, count, *titles)
        rows = [n for n in self.nodes if label(n) in TITLES]
        actual = [label(n) for n in sorted(rows, key=lambda n: center(n)[1])]
        self.snapshot(name)
        self.log(f"{name}: {actual}")
        if actual != list(titles):
            raise AssertionError(f"Expected {titles}, found {actual}")
        labels = [label(n) for n in self.nodes]
        for text in ("暂不可用 · 等待原账号同步", "移除", "更多"):
            present = not detached if text == "更多" else detached
            expected = len(titles) if present else 0
            if labels.count(text) != expected:
                raise AssertionError(f"Expected {expected} controls: {text}")
        if ("播放全部" in labels) == detached:
            raise AssertionError("Unexpected play-all state")

    def restart_mix(self):
        self.log("stop app and check cold start")
        self.shell("am", "force-stop", self.package)
        if self.shell(f"pidof {self.package} || true"):
            raise RuntimeError("Process did not stop")
        self.launch()
        self.click("我的")
        self.click(NAME)

    def exercise(self, dav):
        self.launch()
        self.click("自定义服务器")
        self.add_server(dav.owner)
        self.check_sync("01-sync")
        dav.stage("editing")
        self.click("返回")
        self.create_mix()
        self.verify_order("02-playlist", TITLES, False)
        self.click("更多", row="Delta")
        self.wait("从歌单移除")
        dav.stage("remove-delta")
        self.click("从歌单移除")
        self.verify_order("03-removed", TITLES[:3], False)
        dav.stage("detach")
        self.open_servers()
        self.remove_server()
        self.back_to_mix()
        self.verify_order("04-detached", TITLES[:3], True)
        dav.stage("remove-bravo")
        self.click("移除", row="Bravo")
        self.verify_order("05-removed", KEPT, True)
        dav.stage("detached")
        self.restart_mix()
        self.verify_order("06-restarted", KEPT, True)
        if dav.accounts:
            self.reconnect(dav)

    def reconnect(self, dav):
        self.open_servers()
        dav.stage("other", "B")
        self.add_server("B")
        self.check_sync("07-other-sync")
        self.back_to_mix()
        self.verify_order("08-other", KEPT, True)

        self.open_servers()
        self.remove_server()
        dav.stage("return", "A")
        self.add_server("A")
        if not dav.pending.wait(30):
            raise TimeoutError("Original account did not start its catalog scan")
        self.log("Original account verified, catalog held")
        try:
            self.back_to_mix()
            self.verify_order("09-pending", KEPT, True)
        finally:
            dav.release.set()
        self.log("Released catalog")
        self.verify_order("10-restored", KEPT, False)
        dav.stage("restart")
        self.restart_mix()
        self.verify_order("11-restored-restart", KEPT, False)
