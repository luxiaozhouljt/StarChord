from xml.etree import ElementTree as ET

from local_audio import TRACK, seed_audio
from privacy import check_toggle, count_connections, find_by_scrolling, tap_system_permission


def rotate(ui, rotation):
    ui.shell(f"settings put system user_rotation {rotation}")
    ui.wait(check=lambda _: ET.fromstring(ui.xml).get("rotation") == str(rotation))


def compact(ui, portal):
    ui.shell("settings put system accelerometer_rotation 0; settings put system user_rotation 0; "
             "wm size 720x1280; wm density 320; settings put system font_scale 1.3")
    if ("Override size: 720x1280" not in ui.shell("wm size") or "Override density: 320" not in ui.shell("wm density")
            or ui.shell("settings get system font_scale") != "1.3"):
        raise RuntimeError("Failed to configure a compact screen with large fonts")
    seed_audio(ui)
    with count_connections(ui) as server:
        ui.launch()
        ui.wait("扫描本机", "自定义服务器")
        ui.snapshot("01-compact")
        ui.click("扫描本机")
        tap_system_permission(ui, True)
        ui.wait("我的", check=lambda labels: "扫描本机" not in labels)
        ui.click("我的")
        ui.click("全部曲库")
        ui.wait(TRACK)
        ui.snapshot("02-scanned")
        ui.click("返回")
        ui.click("设置")
        ui.wait("远程曲库")
        find_by_scrolling(ui, "隐私与权限")
        ui.click("隐私与权限")
        ui.wait("音频访问", "已允许")
        find_by_scrolling(ui, "自动检查更新")
        check_toggle(ui, "自动检查更新", False)
        ui.snapshot("03-compact-privacy")
        find_by_scrolling(ui, "管理数据")
        ui.snapshot("04-data")
        for title, path, name in (("隐私政策", "/privacy", "05-policy"),
                                  ("申请删除云账号", "/delete-account", "06-delete-preview")):
            find_by_scrolling(ui, title)
            ui.click(title)
            ui.wait("打开网页", portal + path, "取消")
            if path == "/privacy":
                rotate(ui, 1)
                rotate(ui, 0)
                ui.wait("打开网页", portal + path, "取消")
            ui.snapshot(name)
            ui.click("取消")
            ui.wait("隐私与权限")
        ui.click("返回")
        find_by_scrolling(ui, "反馈与建议")
        ui.click("反馈与建议")

        draft = "LocalDraftOnly"
        hint = "遇到的问题或复现步骤"
        consent = "附带应用版本、Android 版本和机型"
        ui.enter(hint, draft)
        ui.hide_keyboard()
        ui.wait(draft)
        find_by_scrolling(ui, consent)
        check_toggle(ui, consent, False)
        ui.click(consent)
        check_toggle(ui, consent, True)
        ui.snapshot("07-draft")
        rotate(ui, 1)
        ui.snapshot("08-horizontal")
        rotate(ui, 0)
        ui.hide_keyboard()
        find_by_scrolling(ui, draft, upwards=True)
        find_by_scrolling(ui, consent)
        check_toggle(ui, consent, True)
        ui.snapshot("09-restored")
        find_by_scrolling(ui, "取消", upwards=True)
        ui.click("取消")
        ui.wait("设置")
        find_by_scrolling(ui, "反馈与建议")
        ui.click("反馈与建议")
        ui.wait(hint, check=lambda values: all(draft not in s for s in values))
        find_by_scrolling(ui, consent)
        check_toggle(ui, consent, False)
        ui.snapshot("10-reset")
        if server.attempts:
            raise AssertionError(f"Unexpected portal connections: {server.attempts}")
        return {"size": "720x1280", "density": 320, "fontScale": 1.3, "scanAfterGrant": True,
                "rotated": True, "draftRestored": True, "resetOnDismiss": True, "linkPreviews": 2,
                "portalConnections": 0}
