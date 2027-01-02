import re

from local_audio import TRACK, api, audio_permission, seed_audio
from playlist import PACKAGE, Player, center, label
from privacy import open_privacy, tap_system_permission
from upgrade import expand


CHANNEL = "starchord_media_controls_v2"
CHANNEL_NAMES = ("Playback Controls", "播放控制")


def channel_switch(nodes):
    if not any(label(n) in CHANNEL_NAMES for n in nodes):
        return None
    switches = (n for n in nodes if n.get("class") == "android.widget.Switch"
                and n.get("checkable") == "true" and n.get("enabled") == "true")
    return min(switches, key=lambda n: center(n)[1], default=None)


def set_channel(ui, settings, enabled):
    ui.shell("am start -W -a android.settings.CHANNEL_NOTIFICATION_SETTINGS "
             f"--es android.provider.extra.APP_PACKAGE {ui.package} "
             f"--es android.provider.extra.CHANNEL_ID {CHANNEL}")

    def checked(value):
        switch = channel_switch(settings.nodes)
        return switch is not None and switch.get("checked") == str(value).lower()

    settings.wait(check=lambda _: checked(not enabled))
    if not enabled:
        settings.snapshot("02-channel")
    settings.tap(channel_switch(settings.nodes), f"playback channel = {enabled}")
    settings.wait(check=lambda _: checked(enabled))
    ui.shell("input keyevent KEYCODE_BACK")


def notification_row(nodes, expected):
    titles = [n for n in nodes if label(n) == "通知管理"]
    if len(titles) != 1:
        return False
    x, y = center(titles[0])
    for node in nodes:
        if label(node) == expected:
            left, top, _, bottom = map(int, re.findall(r"-?\d+", node.get("bounds")))
            if left > x and top <= y < bottom:
                return True
    return False


def channel_importance(state):
    values = {int(m[1]) for line in state.splitlines() if f"mId='{CHANNEL}'" in line
              if (m := re.search(r"\bmImportance=(-?\d+)", line))}
    if len(values) != 1:
        raise AssertionError(f"Ambiguous playback channel importance: {values}")
    return values.pop()


def notification_settings(labels, package):
    apps = {PACKAGE: ("StarChord Debug", "星弦·测试"), "com.starchord.app": ("StarChord", "星弦")}
    return any(t in labels for t in apps[package]) and any(t in labels for t in CHANNEL_NAMES)


def verify_notifications(ui, expected):
    ui.wait("音频访问", "通知管理", expected, check=lambda _: notification_row(ui.nodes, expected))
    if "android.permission.POST_NOTIFICATIONS: granted=true" not in ui.shell("dumpsys", "package", ui.package):
        raise AssertionError("App-wide notification grant was lost")
    state = ui.shell(f"dumpsys notification | grep -F {CHANNEL} || true")
    importance = channel_importance(state)
    if importance < 0 or (importance > 0) != (expected == "已开启"):
        raise AssertionError(f"System channel importance {importance} disagrees with {expected}")
    ui.log(f"App-wide permission granted, channel importance={importance}, notification status: {expected}")
    return importance


def channels(ui):
    if api(ui) < 33:
        raise ValueError("Use an Android 13 or later image for the channels scenario")
    seed_audio(ui)
    ui.shell("pm", "grant", ui.package, audio_permission(ui))
    ui.launch()
    ui.click("我的")
    ui.click("全部曲库")
    ui.wait(TRACK)
    title, = [n for n in ui.nodes if n.get("text") == TRACK]
    ui.tap(title, "play local track")
    expand(ui, playing=True)
    ui.click("暂停")
    ui.wait("播放", TRACK, "02:00")
    ui.shell("am", "force-stop", ui.package)
    ui.launch()
    open_privacy(ui)
    ui.click("通知管理")
    tap_system_permission(ui, True)
    original = verify_notifications(ui, "已开启")
    ui.snapshot("01-granted")

    settings = Player(ui.adb, ui.evidence, "com.android.settings")
    set_channel(ui, settings, False)
    disabled = verify_notifications(ui, "未开启")
    ui.snapshot("03-disabled")
    ui.click("通知管理")
    settings.wait(check=lambda labels: notification_settings(labels, ui.package))
    activity = ui.shell("dumpsys activity activities | grep -iE "
                        "'mResumedActivity|topResumedActivity|android.settings.APP_NOTIFICATION_SETTINGS' || true")
    if "AppNotificationSettings" not in activity and "android.settings.APP_NOTIFICATION_SETTINGS" not in activity:
        raise AssertionError("Notification entry did not open the app notification settings")
    settings.snapshot("04-settings")
    ui.shell("input keyevent KEYCODE_BACK")
    verify_notifications(ui, "未开启")
    set_channel(ui, settings, True)
    restored = verify_notifications(ui, "已开启")
    ui.snapshot("05-restored")
    return {"appPermission": True, "channel": CHANNEL, "disabledDetected": True,
            "settingsOpened": True, "restored": True, "importance": [original, disabled, restored]}
