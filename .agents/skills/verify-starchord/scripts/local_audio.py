from pathlib import Path
import time

TRACK = "StarProbe"


def api(ui):
    return int(ui.shell("getprop", "ro.build.version.sdk"))


def audio_permission(ui):
    name = "READ_MEDIA_AUDIO" if api(ui) >= 33 else "READ_EXTERNAL_STORAGE"
    return "android.permission." + name


def seed_audio(ui):
    audio = Path(__file__).resolve().parents[1] / "fixtures" / (TRACK + ".flac")
    destination = "/sdcard/Music/" + audio.name
    ui.adb("push", str(audio), destination)
    ui.shell("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
             "-d", "file://" + destination)
    if api(ui) >= 30:
        ui.shell("content", "call", "--uri", "content://media", "--method", "scan_file",
                 "--arg", "/storage/emulated/0/Music/" + audio.name)
    deadline = time.monotonic() + 40
    while time.monotonic() < deadline:
        rows = ui.shell("content", "query", "--uri", "content://media/external/audio/media",
                        "--projection", "title:duration")
        if f"title={TRACK}, duration=120000" in rows:
            ui.log("MediaStore indexed the two-minute silent local fixture")
            return
        time.sleep(1)
    raise AssertionError(f"Missing two-minute silent file in MediaStore: {rows[:150]}")
