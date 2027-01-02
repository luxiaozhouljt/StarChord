import re
import time

from local_audio import TRACK, api, audio_permission, seed_audio
from playlist import KEPT, NAME, Player, center, label
from privacy import check_toggle, find_by_scrolling


def isolate(ui):
    if api(ui) >= 30:
        ui.shell("cmd connectivity airplane-mode enable")
        ui.shell("svc wifi disable")
    elif ui.shell("settings get global airplane_mode_on") != "1":
        ui.shell("am start -W -a android.settings.AIRPLANE_MODE_SETTINGS")
        settings = Player(ui.adb, ui.evidence, "com.android.settings")
        settings.click("Airplane mode")
        ui.shell("input keyevent KEYCODE_HOME")
    ui.adb("emu", "gsm", "data", "off")
    verify_offline(ui)


def verify_offline(ui):
    deadline = time.monotonic() + 40
    while time.monotonic() < deadline:
        airplane = ui.shell("settings get global airplane_mode_on")
        wifi = ui.shell("dumpsys wifi | grep -iE '^Wi-?Fi is ' || true")
        network = ui.shell("dumpsys connectivity | grep -i 'active default network' || true")
        routes = [ui.shell(f"ip route get {host} 2>&1 || true") for host in ("192.0.2.1", "2001:db8::1")]
        if airplane == "1" and wifi.lower() in ("wi-fi is disabled", "wifi is disabled") and (
                "active default network: none" in network.lower()) and all(
                "unreachable" in result.lower() or "dev dummy0" in result for result in routes):
            ui.log("Airplane mode on, no default network or usable IPv4/IPv6 route, Wi-Fi disabled")
            return
        time.sleep(1)
    raise RuntimeError(f"Cannot confirm offline emulator: {airplane=} {wifi=} {network!r} {routes!r}")


def install(ui, apk, version, replace=False):
    flags = ["-r"] if replace else []
    if b"Success" not in ui.adb("install", *flags, "-t", str(apk)):
        raise RuntimeError("APK installation failed")
    info = ui.shell("dumpsys", "package", ui.package)
    if "versionName=" + version not in info.split():
        raise RuntimeError("Installed version does not match the build")
    ui.log(f"{'Upgraded' if replace else 'Installed'} {ui.package} {version} API {api(ui)}")
    return info


def expand(ui, playing):
    action = "暂停" if playing else "播放"
    ui.wait(TRACK, action)
    if not any(label(n) == "收起" for n in ui.nodes):
        mini = max((n for n in ui.nodes if n.get("text") == TRACK), key=lambda n: center(n)[1])
        ui.tap(mini, "mini player")
    ui.wait(TRACK, action, "收起", "02:00")


def paused_position(ui, name):
    ui.wait(TRACK, "播放", "取消喜欢", "收起", "02:00")
    labels = [label(n) for n in ui.nodes]
    if "暂停" in labels:
        raise AssertionError("Playback should be paused")
    ui.snapshot(name)
    elapsed, = [s for s in labels if re.fullmatch(r"\d\d:\d\d", s) and s != "02:00"]
    minutes, seconds = map(int, elapsed.split(":"))
    position = minutes * 60 + seconds
    ui.log(f"{name}: paused at {elapsed}, favourite is set")
    if not 3 <= position <= 110:
        raise AssertionError("Playback position does not identify a partially played track")
    return position


def upgrade(ui, dav, previous, old_version, apk, version):
    isolate(ui)
    seed_audio(ui)
    install(ui, previous, old_version)
    if api(ui) >= 33:
        ui.shell("pm", "grant", ui.package, "android.permission.POST_NOTIFICATIONS")
    ui.launch()
    ui.click("自定义服务器")
    ui.add_server(dav.owner, dav.password)
    ui.check_sync("01-original-server")
    ui.click("返回")
    ui.create_mix(KEPT)
    ui.verify_order("02-original-mix", KEPT, False)

    ui.shell("am", "force-stop", ui.package)
    ui.shell("pm", "grant", ui.package, audio_permission(ui))
    ui.launch()
    ui.click("我的")
    ui.click("全部曲库")
    ui.wait(TRACK)
    title, = [n for n in ui.nodes if n.get("text") == TRACK]
    ui.tap(title, "play local track")
    expand(ui, playing=True)
    ui.click("我喜欢")
    ui.wait("取消喜欢")
    ui.click("暂停")
    before = paused_position(ui, "03-original-position")
    ui.shell("input keyevent KEYCODE_HOME")
    time.sleep(3)
    ui.shell("am", "force-stop", ui.package)
    dav.stage("upgrade")
    info = install(ui, apk, version, replace=True)
    if audio_permission(ui) + ": granted=true" not in info:
        raise AssertionError("Audio permission was lost during upgrade")
    verify_offline(ui)
    ui.launch()
    expand(ui, playing=False)
    after = paused_position(ui, "04-upgraded-position")
    if abs(after - before) > 2:
        raise AssertionError("Lost playback progress")
    ui.click("收起")
    ui.click("我的")
    ui.click(NAME)
    ui.verify_order("05-upgraded-mix", KEPT, False)
    ui.open_servers()
    ui.check_sync("06-upgraded-server")
    dav.stage("restart")
    ui.restart_mix()
    ui.verify_order("07-restarted-mix", KEPT, False)
    ui.click("返回")
    ui.click("设置")
    ui.wait("远程曲库")
    find_by_scrolling(ui, "检查更新")
    find_by_scrolling(ui, "隐私与权限", upwards=True)
    ui.click("隐私与权限")
    ui.wait("音频访问", "已允许")
    find_by_scrolling(ui, "自动检查更新")
    check_toggle(ui, "自动检查更新", False)
    ui.snapshot("08-upgraded-privacy")
    if dav.errors:
        raise AssertionError(dav.errors)
    scans = {}
    for phase in ("initial", "upgrade", "restart"):
        scans[phase] = dav.requests.count((phase, "A", "scan"))
        if not scans[phase]:
            raise AssertionError(f"Missing authenticated scan after {phase}")
    return {"from": old_version, "to": version, "playlist": list(KEPT), "scans": scans, "password": bool(dav.password),
            "beforeSeconds": before, "afterSeconds": after, "favorite": True, "paused": True,
            "automaticUpdateChecks": False}
