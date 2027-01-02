from argparse import Namespace
from contextlib import redirect_stderr, redirect_stdout
import hashlib
from io import StringIO
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch
from xml.etree.ElementTree import Element

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / ".agents/skills/verify-starchord/scripts"))
import upgrade
import verify
import store
import channels
from channels import CHANNEL, channel_importance, channel_switch, notification_row


class EmulatorCleanupTest(unittest.TestCase):
    def test_temporary_avd_preserves_layout_size_while_rendering_fewer_pixels(self):
        with tempfile.TemporaryDirectory() as directory:
            profile = Path(directory) / "config.ini"
            raw = "hw.lcd.width=1080\nhw.lcd.height=2280\nhw.lcd.density=440\nhw.lcd.depth=32\n"
            profile.write_text(raw, encoding="utf-8")
            verify.configure_display(profile)
            values = dict(line.split("=") for line in profile.read_text("utf-8").splitlines())
            self.assertEqual("32", values["hw.lcd.depth"])
            self.assertEqual(240, int(values["hw.lcd.density"]))
            for axis, old in (("width", 1080), ("height", 2280)):
                self.assertEqual(old * 240, int(values["hw.lcd." + axis]) * 360)
            profile.write_text(raw + "hw.lcd.height=2000\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "height"):
                verify.configure_display(profile)

    def test_mismatched_density_cannot_install_store_splits(self):
        ui = Mock()
        ui.shell.return_value = "Physical size: 720x1520\nPhysical density: 240\nOverride density: 320"
        with patch("verify.store") as install, self.assertRaisesRegex(RuntimeError, "display"):
            verify.exercise(ui, "bundle", "4.11.0", "store", None, None, {}, "store")
        install.assert_not_called()

    @patch("verify.time.sleep")
    def test_waits_for_two_consecutive_launcher_focus_checks(self, sleep):
        ui = Mock()
        home = "mCurrentFocus=Window{a u0 com.android.launcher3/.Launcher}"
        ui.shell.side_effect = ["", "com.android.launcher3/.Launcher", home, "mCurrentFocus=null", home, home]
        verify.wait_for_home(ui)
        self.assertEqual(3, sleep.call_count)

    @patch("verify.time.sleep")
    def test_unresponsive_window_never_counts_as_a_ready_home(self, sleep):
        ui = Mock()
        ui.shell.side_effect = ["", "com.android.launcher3/.Launcher",
                                "mCurrentFocus=Window{a u0 Application Not Responding: com.android.systemui}"]
        with self.assertRaisesRegex(RuntimeError, "com.android.systemui"):
            verify.wait_for_home(ui)
        ui.tap.assert_not_called()

    @patch("verify.time.sleep")
    @patch("verify.run", side_effect=[b"emulator-5582\toffline\n", b"emulator-5572\tdevice\n"])
    def test_failed_adb_shutdown_only_stops_our_process_and_waits_for_port(self, run, sleep):
        process = Mock()
        process.poll.return_value = None
        process.wait.side_effect = [subprocess.TimeoutExpired("emulator", 60), 0]
        adb = Mock(side_effect=RuntimeError("gone"))
        verify.close_emulator(process, lambda: True, adb, "adb", "emulator-5582")
        adb.assert_called_once_with("emu", "kill")
        process.kill.assert_called_once_with()
        self.assertEqual(2, process.wait.call_count)
        self.assertEqual(2, run.call_count)
        sleep.assert_called_once()

    @patch("verify.run", return_value=b"emulator-5582\tdevice\n")
    @patch("verify.time.monotonic", side_effect=[0, 90])
    def test_unrelated_device_never_receives_kill(self, _now, run):
        process, adb = Mock(), Mock()
        process.poll.return_value = None
        with self.assertRaisesRegex(RuntimeError, "occupied"):
            verify.close_emulator(process, lambda: False, adb, "adb", "emulator-5582")
        process.terminate.assert_called_once_with()
        adb.assert_not_called()


class DeviceInputsTest(unittest.TestCase):
    @patch("verify.subprocess.run")
    def test_local_debug_build_must_match_version_history(self, gradle):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "releases").mkdir()
            (root / "releases/versions.properties").write_text("9=1.2.0\n", encoding="utf-8")
            build = root / "build/verify-starchord/app"
            output = build / "outputs/apk/debug"
            output.mkdir(parents=True)
            config = build / "generated/source/buildConfig/debug/com/starchord/app/BuildConfig.java"
            config.parent.mkdir(parents=True)
            config.write_text(f'PORTAL_BASE_URL = "{verify.LOCAL}"', encoding="utf-8")
            for code, name in [(8, "1.2.0-debug"), (9, "1.1.0-debug"), (9, "1.2.0-debug")]:
                item = dict(outputFile="app-debug.apk", versionCode=code, versionName=name)
                meta = dict(elements=[item], applicationId=verify.PACKAGE, variantName="debug")
                (output / "output-metadata.json").write_text(json.dumps(meta), encoding="utf-8")
                with self.subTest(code=code, name=name), patch.object(verify, "ROOT", root):
                    if code == 9 and name == "1.2.0-debug":
                        self.assertEqual(verify.build({}, root, root), (output / "app-debug.apk", name))
                    else:
                        with self.assertRaisesRegex(RuntimeError, "version"):
                            verify.build({}, root, root)

    @patch("verify.toolchain")
    def test_matrix_rejects_ambiguous_or_incomplete_inputs_before_opening_a_device(self, tools):
        for args in (["all"], ["all", "privacy-36"], ["store-36"], ["upgrade-30"],
                     ["channels-release-36"], ["channels-store-36"],
                     ["channels-store-36", "--candidate", "new.apk"],
                     ["channels-release-36", "--previous", "old.apk", "--candidate", "new.apk"],
                     ["privacy-26", "privacy-26"], ["privacy-36", "--image", "override"],
                     ["compact-36", "--bundle", "store.aab"], ["channels-36", "--scenario", "privacy"]):
            with self.subTest(args=args), patch.object(sys, "argv", ["verify.py", "run", "--matrix", *args]):
                with redirect_stderr(StringIO()), self.assertRaises(SystemExit) as exc:
                    verify.main()
                self.assertEqual(2, exc.exception.code)
        tools.assert_not_called()

    def test_matrix_checks_every_image_before_install_and_keeps_artifacts_separate(self):
        selected = ["privacy-36", "upgrade-30", "store-37.1"]
        args = self.matrix_args(selected)
        calls = []

        def simulate(step, tools, counts):
            calls.append((step.action, step.scenario, bool(step.previous), bool(step.candidate), bool(step.bundle)))
            if step.action == "doctor":
                return "4.11.0" if step.candidate or step.bundle else None
            return step.evidence, {"status": "PASS", "sha256": step.scenario,
                                   "previousSha256": "old" if step.previous else None, "version": "4.11.0"}

        with tempfile.TemporaryDirectory() as temp, patch.object(verify, "ROOT", Path(temp)), \
                patch("verify.toolchain", return_value=("env", "adb")), patch("verify.check_port"), \
                patch("verify.validate_and_run", side_effect=simulate):
            with redirect_stdout(StringIO()):
                result = verify.run_matrix(args, {})
            self.assertEqual("PASS", result["status"])
            self.assertFalse(result["full"])
            self.assertEqual(selected, list(result["runs"]))
            self.assertEqual("old", result["runs"]["upgrade-30"]["previousSha256"])
            self.assertNotIn("previousSha256", result["runs"]["store-37.1"])
        flags = [("privacy", False, False, False), ("upgrade", True, True, False), ("store", False, False, True)]
        self.assertEqual([(action, *flag) for action in ("doctor", "run") for flag in flags], calls)

    @staticmethod
    def matrix_args(selected):
        return Namespace(matrix=selected, action="run", port=5582, emulator_sdk=None, previous=Path("old.apk"),
                         candidate=Path("candidate.apk"), bundle=Path("store.aab"))

    def test_matrix_checks_both_notification_artifacts_and_the_upgrade_pair_before_installing(self):
        selected = ["channels-release-36", "channels-store-36", "upgrade-36", "store-36", "channels-36"]
        self.assertTrue(set(selected).issubset(verify.MATRIX))
        calls = []

        def simulate(step, tools, counts):
            kind = verify.artifact_kind(step)
            calls.append((step.action, step.scenario, kind, bool(step.previous)))
            if step.action == "doctor":
                return "4.11.0" if kind != "debug" else None
            return step.evidence, {"status": "PASS", "sha256": kind, "version": "4.11.0",
                                   "previousSha256": "old" if step.previous else None}

        with tempfile.TemporaryDirectory() as temp, patch.object(verify, "ROOT", Path(temp)), \
                patch("verify.toolchain", return_value=("env", "adb")), patch("verify.check_port"), \
                patch("verify.validate_and_run", side_effect=simulate), redirect_stdout(StringIO()):
            result = verify.run_matrix(self.matrix_args(selected), {})
        flags = [("channels", "release", False), ("channels", "store", False), ("upgrade", "release", True),
                 ("store", "store", False), ("channels", "debug", False)]
        self.assertEqual([("doctor", *f) for f in flags if f[0] != "store"] + [("run", *f) for f in flags], calls)
        self.assertEqual("PASS", result["status"])
        self.assertEqual("old", result["runs"]["upgrade-36"]["previousSha256"])
        self.assertNotIn("previousSha256", result["runs"]["channels-release-36"])

    def test_matrix_accepts_a_single_notification_artifact_without_an_upgrade(self):
        with tempfile.TemporaryDirectory() as temp, patch("verify.run_matrix") as run:
            for flag, case in (("--candidate", "channels-release-36"), ("--bundle", "channels-store-36")):
                file = Path(temp) / "artifact"
                file.write_bytes(b"test")
                args = ["verify.py", "doctor", "--matrix", case, flag, str(file)]
                with self.subTest(case=case), patch.object(sys, "argv", args), redirect_stderr(StringIO()):
                    verify.main()
                    self.assertEqual([case], run.call_args.args[0].matrix)
            self.assertEqual(2, run.call_count)

    def test_changed_artifact_marks_failed_evidence_and_remaining_steps_pending(self):
        steps = ["privacy-26", "privacy-36", "channels-36"]
        calls = []

        def changed(step, tools, counts):
            if step.action != "doctor":
                calls.append(step.image)
                return step.evidence, {"status": "PASS", "sha256": step.image, "version": "4.11.0-debug"}

        with tempfile.TemporaryDirectory() as temp, patch.object(verify, "ROOT", Path(temp)), \
                patch("verify.toolchain", return_value=("env", "adb")), patch("verify.check_port"), \
                patch("verify.validate_and_run", side_effect=changed), redirect_stdout(StringIO()):
            with self.assertRaisesRegex(ValueError, "artifact changed"):
                verify.run_matrix(self.matrix_args(steps), {})
            report, = Path(temp).glob("build/verification/matrix-*/summary.json")
            result = json.loads(report.read_text("utf8"))
            self.assertEqual("FAIL", result["status"])
            self.assertEqual(["PASS", "FAIL", "PENDING"], [r["status"] for r in result["runs"].values()])
            self.assertIn("evidence", result["runs"][steps[1]])
            self.assertIn("artifact changed", result["runs"][steps[1]]["error"])
            self.assertEqual(2, len(calls))

    def test_matrix_uses_one_private_copy_and_restores_paths_on_failure(self):
        with tempfile.TemporaryDirectory() as temp:
            args = self.matrix_args(["upgrade-26", "upgrade-36", "store-36"])
            originals = {}
            for key in ("previous", "candidate", "bundle"):
                path = Path(temp) / getattr(args, key)
                path.write_bytes(key.encode())
                setattr(args, key, path)
                originals[key] = path
            with self.assertRaises(KeyboardInterrupt):
                with verify.package_snapshot(args):
                    copies = [args.previous, args.candidate, args.bundle]
                    for key, path in originals.items():
                        path.write_bytes(b"rebuilt")
                        self.assertEqual(key.encode(), getattr(args, key).read_bytes())
                    raise KeyboardInterrupt()
            self.assertFalse(any(copy.exists() for copy in copies))
            for key, path in originals.items():
                self.assertEqual(path, getattr(args, key))
                self.assertEqual(b"rebuilt", path.read_bytes())

    def test_interrupted_git_check_records_the_failure_in_both_summaries(self):
        args = self.matrix_args(["privacy-36", "privacy-26"])
        with tempfile.TemporaryDirectory() as temp, patch.object(verify, "ROOT", Path(temp)), \
                patch("verify.toolchain", return_value=("env", "adb")), patch("verify.check_port"), \
                patch("verify.run", side_effect=KeyboardInterrupt), redirect_stdout(StringIO()):
            with self.assertRaises(KeyboardInterrupt):
                verify.run_matrix(args, {})
            batch, = Path(temp).glob("build/verification/matrix-*/summary.json")
            data = json.loads(batch.read_text("utf8"))
            first = data["runs"]["privacy-36"]
            single = json.loads((batch.parents[1] / first["evidence"] / "summary.json").read_text("utf8"))
            for item in first, single:
                self.assertEqual("FAIL", item["status"])
                self.assertIn("KeyboardInterrupt", item["error"])
            self.assertEqual("PENDING", data["runs"]["privacy-26"]["status"])

    def test_changed_build_will_not_even_start_an_emulator(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(verify, "ROOT", Path(temp)), \
                patch("verify.run", return_value=b"revision"), patch("verify.fresh_emulator") as device, \
                redirect_stdout(StringIO()):
            apk = Path(temp) / "built.apk"
            apk.write_bytes(b"different")
            args = Namespace(action="run", scenario="privacy", image="image", previous=None, candidate=None,
                             bundle=None, expected_input={"debug": "old"})
            with patch("verify.build", return_value=(apk, "4.11.0-debug")), self.assertRaisesRegex(
                    ValueError, "artifact changed"):
                verify.validate_and_run(args, ("env", "adb"), {})
            device.assert_not_called()

    @patch("verify.check_port")
    @patch("verify.toolchain", return_value=("env", "adb"))
    def test_different_store_and_release_versions_stop_before_the_first_install(self, tools, port):
        with patch("verify.validate_and_run", side_effect=["4.11.0", "4.10.1"]) as execute:
            with self.assertRaisesRegex(ValueError, "version"):
                verify.run_matrix(self.matrix_args(["upgrade-26", "store-36"]), {})
            self.assertEqual(["doctor", "doctor"], [call.args[0].action for call in execute.call_args_list])

    def test_an_unrelated_status_cannot_satisfy_the_notification_row(self):
        nodes = [
            Element("node", text="未开启", bounds="[90,30][130,50]"),
            Element("node", text="通知管理", bounds="[10,65][60,91]"),
            Element("node", text="已开启", bounds="[90,68][130,88]"),
        ]
        self.assertFalse(notification_row(nodes, "未开启"))
        self.assertTrue(notification_row(nodes, "已开启"))

    @patch("verify.check_port")
    @patch("verify.toolchain", return_value=("env", "adb"))
    def test_notification_doctor_checks_the_selected_package_without_an_emulator(self, tools, port):
        image = "system-images;android-36;google_apis;x86_64"
        with tempfile.TemporaryDirectory() as temp, patch("verify.run") as run, \
                patch("verify.fresh_emulator") as device, redirect_stdout(StringIO()):
            run.return_value = b'{"package":"com.starchord.app","version":"4.11.0","sha256":"verified"}'
            for flag, extension, checker in (("--candidate", "apk", "check_apk.py"), ("--bundle", "aab", "check_bundle.py")):
                original = Path(temp) / f"original.{extension}"
                original.write_bytes(b"sample")
                args = ["verify.py", "doctor", "--scenario", "channels", "--image", image, flag, str(original)]
                with self.subTest(flag=flag), patch.object(sys, "argv", args):
                    run.reset_mock()
                    verify.main()
                    run.assert_called_once()
                    command = run.call_args.args
                    self.assertEqual(checker, command[2].name)
                    if flag == "--candidate":
                        self.assertIn("release", command)
                    copy, = [x for x in command if isinstance(x, Path) and x.suffix == "." + extension]
                    self.assertNotEqual(copy, original)
                    self.assertFalse(copy.exists())
            device.assert_not_called()

    def test_notification_installs_apks_and_store_splits_only_after_network_isolation(self):
        ui = Mock()
        ui.shell.return_value = "Physical size: 720x1520\nPhysical density: 240"
        with patch("verify.wait_for_home"), patch("verify.isolate") as isolate, \
                patch("verify.install") as apk_install, patch("verify.install_store") as splits, \
                patch("verify.channels", return_value={"restored": True}):
            calls = Mock()
            calls.attach_mock(isolate, "offline")
            calls.attach_mock(apk_install, "apk")
            calls.attach_mock(splits, "store")
            for channel, installer in (("debug", "apk"), ("release", "apk"), ("store", "store")):
                calls.reset_mock()
                with self.subTest(channel=channel):
                    info = verify.exercise(ui, Path("verified"), "4.11.0", "channels", None, None, {}, channel)
                    self.assertTrue(info["restored"])
                    self.assertEqual(["offline", installer], [x[0] for x in calls.mock_calls])

    @patch("verify.fresh_emulator")
    def test_changed_current_or_previous_input_stops_before_device_access(self, emulator):
        with tempfile.TemporaryDirectory() as temp, patch.object(verify, "ROOT", Path(temp)), \
                patch("verify.run", return_value=b"revision"), redirect_stdout(StringIO()):
            original = Path(temp) / "previous.apk"
            original.write_bytes(b"old")
            candidate = Path(temp) / "candidate.apk"
            candidate.write_bytes(b"current")
            for source in ("store", "release", "upgrade"):
                with self.subTest(source=source):
                    info = {"package": "com.starchord.app", "version": "4.11.0", "sha256": "different"}
                    if source == "upgrade":
                        info.update(sha256=hashlib.sha256(b"current").hexdigest(),
                                    previous={"version": "4.10.1", "sha256": "different"})
                    args = Namespace(action="run", image="image", scenario="upgrade" if source == "upgrade" else "channels",
                                     bundle=candidate if source == "store" else None,
                                     previous=original if source == "upgrade" else None,
                                     candidate=None if source == "store" else candidate)
                    with patch("verify.apk_metadata", return_value=info), patch("verify.bundle_metadata", return_value=info), \
                            self.assertRaisesRegex(ValueError, "changed during verification"):
                        verify.validate_and_run(args, ("env", "adb"), {})
            emulator.assert_not_called()

    def test_notification_settings_require_the_selected_app_and_channel(self):
        for app, correct, wrong in (("com.starchord.app", "StarChord", "StarChord Debug"),
                                    ("com.starchord.app.debug", "星弦·测试", "星弦")):
            self.assertTrue(channels.notification_settings([correct, "Playback Controls"], app))
            self.assertFalse(channels.notification_settings([wrong, "播放控制"], app))
            self.assertFalse(channels.notification_settings([correct, "Downloads"], app))

    def test_notification_importance_must_come_from_the_exact_playback_channel(self):
        unrelated = f"NotificationChannel{{mId='{CHANNEL}_old', mImportance=4}}"
        for value in (0, 3):
            record = f"NotificationChannel{{mId='{CHANNEL}', mName=Playback Controls, mImportance={value}}}"
            self.assertEqual(value, channel_importance(unrelated + "\n" + record))
        with self.assertRaises(AssertionError):
            channel_importance(unrelated)

    def test_channel_switch_is_the_top_enabled_switch_on_the_playback_page(self):
        def switch(y, enabled="true"):
            return Element("node", {"class": "android.widget.Switch", "checkable": "true",
                                    "enabled": enabled, "bounds": f"[0,{y}][20,{y + 10}]"})

        master = switch(100)
        controls = [switch(200), switch(20, "false"), master]
        self.assertIsNone(channel_switch(controls))
        for name in ("Playback Controls", "播放控制"):
            page = [Element("node", {"text": name})]
            self.assertIsNone(channel_switch(page))
            self.assertIs(channel_switch(page + controls), master)

    def test_check_split_set_requires_the_requested_abi_and_a_single_base(self):
        names = ["splits/base-master.apk", "splits/base-arm64_v8a.apk", "splits/base-zh.apk"]
        store.check_split_set(names, "arm64-v8a")
        for parts, abi in ((names, "x86_64"), (names[1:], "arm64-v8a"),
                           (names + names[:1], "arm64-v8a"), (names[:1], "arm64-v8a")):
            with self.subTest(parts=parts, abi=abi), self.assertRaises(ValueError):
                store.check_split_set(parts, abi)

    def test_keyboard_dismissal_does_not_back_out_of_the_form_after_rotation(self):
        for state, expected in (("mInputShown=false mIsInputViewShown=true", False),
                                ("mInputShown=true mIsInputViewShown=false mImeWindowVis=0x1", False),
                                ("mInputShown=true mIsInputViewShown=true mImeWindowVis=0x1", False),
                                ("mInputShown=true mIsInputViewShown=true mImeWindowVis=0x3", True),
                                ("mInputShown=true", True), ("mIsInputViewShown=true", True), ("", False)):
            with self.subTest(state=state):
                ui = Mock()
                ui.shell.return_value = state
                verify.Player.hide_keyboard(ui)
                sent = [args[0][0] for args in ui.shell.call_args_list if args[0][0].startswith("input ")]
                self.assertEqual(["input keyevent KEYCODE_BACK"] if expected else [], sent)
                self.assertEqual(int(expected), ui.wait.call_count)

    def test_android_11_ime_can_occupy_only_the_navigation_bar(self):
        for y, expected in ((2172, False), (1430, True)):
            with self.subTest(top=y):
                ui = Mock()
                ui.shell.side_effect = [
                    "mInputShown=true mIsInputViewShown=true",
                    f"InsetsSource type=ITYPE_IME frame=[0,{y}][1080,2280] visibleFrame=[0,{y}][1080,2280] visible=true\n"
                    "InsetsSource type=ITYPE_NAVIGATION_BAR frame=[0,2172][1080,2280] visible=true",
                    "",
                ]
                verify.Player.hide_keyboard(ui)
                self.assertEqual(int(expected), ui.wait.call_count)

    def test_keyboard_state_uses_the_primary_display_and_a_nonempty_frame(self):
        for frame, visible, expected in (("[0,0][0,0]", "true", False),
                                         ("[0,680][360,720]", "true", False),
                                         ("[0,400][360,720]", "false", False),
                                         ("[0,400][360,720]", "true", True)):
            with self.subTest(frame=frame, visible=visible):
                ui = Mock()
                ui.shell.side_effect = [
                    "mInputShown=true mIsInputViewShown=true",
                    "Display: mDisplayId=0\n"
                    f"InsetsSource: {{3 mType=ime mFrame={frame} mVisible={visible}}}\n"
                    "InsetsSource id=2 type=navigationBars frame=[0,670][360,720] visible=true\n"
                    "Display: mDisplayId=1\nInsetsSource id=3 type=ime frame=[0,40][99,98] visible=true",
                    "",
                ]
                verify.Player.hide_keyboard(ui)
                self.assertEqual(int(expected), ui.wait.call_count)

    @patch("verify.toolchain")
    def test_rejects_mixed_or_incomplete_packages_before_device_access(self, tools):
        device = ["--scenario", "channels", "--image", "system-images;android-36;google_apis;x86_64"]
        for args in (
            [*device, "--previous", "old.apk"],
            [*device, "--previous", "old.apk", "--candidate", "new.apk"],
            [*device, "--candidate", "new.apk", "--bundle", "store.aab"],
            ["--scenario", "store"],
            ["--scenario", "channels", "--image", "system-images;android-30;google_apis;x86_64"],
            ["--bundle", "test.aab"],
            ["--scenario", "upgrade", "--candidate", "new.apk"],
            ["--scenario", "upgrade", "--previous", "old.apk"],
            ["--scenario", "privacy", "--candidate", "new.apk", "--previous", "old.apk"],
            ["--scenario", "store", "--bundle", "test.aab", "--previous", "old.apk", "--candidate", "new.apk"],
        ):
            with self.subTest(args=args), patch.object(sys, "argv", ["verify.py", "doctor", *args]):
                with redirect_stderr(StringIO()), self.assertRaises(SystemExit) as exc:
                    verify.main()
                self.assertEqual(2, exc.exception.code)
        tools.assert_not_called()

    def test_installs_the_copy_it_verified_even_if_build_output_changes(self):
        with tempfile.TemporaryDirectory() as directory:
            original = Path(directory) / "input.aab"
            original.write_bytes(b"captured")
            paths = Mock(previous=None, candidate=None, bundle=original)
            with verify.package_snapshot(paths):
                saved = paths.bundle
                original.write_bytes(b"rebuilt")
                self.assertEqual(b"captured", saved.read_bytes())
            self.assertFalse(saved.exists())
            self.assertEqual(b"rebuilt", original.read_bytes())


class OfflineGateTest(unittest.TestCase):
    def setUp(self):
        self.ui = Mock()
        self.network = "Active default network: none"
        self.v4 = "RTNETLINK answers: Network is unreachable"
        self.v6 = "unreachable 2001:db8::1 dev dummy0"
        self.api = "36"
        self.airplane = "1"
        self.wifi = "Wi-Fi is disabled"
        self.ui.shell.side_effect = self.shell

    def shell(self, *args):
        if args[0] == "getprop":
            return self.api
        if args[0] == "svc data disable" and self.api == "36":
            raise RuntimeError("adb failed (20): cmd: Can't find service: phone")
        if args[0] == "settings get global airplane_mode_on":
            return self.airplane
        if args[0].startswith("dumpsys wifi"):
            return self.wifi
        if args[0].startswith("dumpsys connectivity"):
            return self.network
        if args[0].startswith("ip route get "):
            return self.v4 if "192.0.2.1" in args[0] else self.v6
        return ""

    @patch("upgrade.Player")
    def test_legacy_device_uses_the_settings_ui_and_verifies_wifi_is_off(self, player):
        self.api = "26"
        self.airplane = "0"
        def enable(control):
            self.assertEqual("Airplane mode", control)
            self.airplane = "1"
        player.return_value.click.side_effect = enable
        upgrade.isolate(self.ui)
        self.ui.shell.assert_any_call("am start -W -a android.settings.AIRPLANE_MODE_SETTINGS")
        self.assertNotIn("svc wifi disable", [args[0][0] for args in self.ui.shell.call_args_list])
        self.assertTrue(any(args[0][0].startswith("dumpsys wifi") for args in self.ui.shell.call_args_list))
        self.ui.adb.assert_called_with("emu", "gsm", "data", "off")

    def test_must_stop_when_any_route_is_live_or_unknown(self):
        for state, value in (
            ("wifi", "Wi-Fi is enabled"), ("wifi", ""), ("wifi", "Wi-Fi is disabling"),
            ("airplane", "0"), ("network", "Active default network: 100"), ("v4", "192.0.2.1 via 10.0.2.2 dev wlan0"),
            ("v6", "2001:db8::1 dev eth0"), ("network", ""), ("v4", "ip not found"), ("v6", ""),
        ):
            old = getattr(self, state)
            setattr(self, state, value)
            with self.subTest(state=state, value=value), patch("upgrade.time.sleep"), \
                    patch("upgrade.time.monotonic", side_effect=[0, 1, 61]), self.assertRaisesRegex(
                        RuntimeError, "Cannot confirm offline"):
                upgrade.isolate(self.ui)
            setattr(self, state, old)

    @patch("upgrade.time.sleep")
    def test_airplane_mode_and_offline_check_without_phone_service(self, _sleep):
        self.api = "36"
        upgrade.isolate(self.ui)
        self.ui.shell.assert_any_call("cmd connectivity airplane-mode enable")
        self.ui.shell.assert_any_call("svc wifi disable")
        self.ui.shell.assert_any_call("ip route get 2001:db8::1 2>&1 || true")
