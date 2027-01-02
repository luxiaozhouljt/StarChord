from io import BytesIO
import struct
import unittest
from zipfile import ZIP_DEFLATED, ZipFile

import check_apk as apk


class ApkTest(unittest.TestCase):
    def test_signed_payload_must_match_verified_build_except_v1_signatures(self):
        payload = {"classes.dex": b"abc", "res/raw/config": b"123", "META-INF/version": b"1"}
        signatures = {"META-INF/MANIFEST.MF": b"sig", "META-INF/CERT.SF": b"sf", "META-INF/CERT.RSA": b"key"}

        def archive(files):
            handle = ZipFile(BytesIO(), "w")
            self.addCleanup(handle.close)
            for name, content in files.items():
                handle.writestr(name, content)
            return handle

        before = archive(payload)
        self.assertEqual(3, apk.compare_payload(before, archive({**payload, **signatures})))
        for changed in ({"classes.dex": b"x"}, {"META-INF/version": b"2"}, {"classes2.dex": b"extra"},
                        {"META-INF/something/config.SF": b"extra"}):
            with self.subTest(changed=changed), self.assertRaisesRegex(ValueError, "payload"):
                apk.compare_payload(before, archive({**payload, **signatures, **changed}))
        with self.assertRaisesRegex(ValueError, "payload"):
            apk.compare_payload(before, archive({"classes.dex": b"abc"}))

    def test_native_segments_must_support_16_kb_pages(self):
        for wide in (False, True):
            def elf(align, address=0):
                header = bytearray(64)
                header[:6] = b"\x7fELF" + bytes([2 if wide else 1, 1])
                if wide:
                    struct.pack_into("<Q", header, 32, 64)
                    struct.pack_into("<HH", header, 54, 56, 1)
                    return header + struct.pack("<II6Q", 1, 0, 0, address, 0, 0, 0, align)
                struct.pack_into("<I", header, 28, 64)
                struct.pack_into("<HH", header, 42, 32, 1)
                return header + struct.pack("<8I", 1, 0, address, 0, 0, 0, 0, align)

            apk.check_elf(elf(16384))
            for invalid in (elf(4096), elf(16384, 8192), elf(17000), elf(16384)[:-8], b"not an ELF"):
                with self.subTest(wide=wide), self.assertRaises(ValueError):
                    apk.check_elf(invalid)

    def test_store_cannot_ship_self_update_code(self):
        for name in ("classes2.dex", "base/dex/classes.dex", "resources.arsc", "base/resources.pb"):
            with ZipFile(BytesIO(), "w") as archive:
                archive.writestr(name, b"Landroid/settings/MANAGE_UNKNOWN_APP_SOURCES")
                with self.assertRaises(ValueError):
                    apk.check_archive(archive, store=True)
                apk.check_archive(archive, store=False)

    def test_extra_module_in_a_store_bundle_fails(self):
        with ZipFile(BytesIO(), "w") as archive:
            archive.writestr("base/manifest/AndroidManifest.xml", b"base")
            archive.writestr("extra/manifest/AndroidManifest.xml", b"extra")
            with self.assertRaisesRegex(ValueError, "module"):
                apk.check_archive(archive, store=True, bundle=True)

    def test_android_apk_ships_uncompressed_native_libraries(self):
        with ZipFile(BytesIO(), "w") as archive:
            archive.writestr("lib/x86_64/library.so", b"compressed", compress_type=ZIP_DEFLATED)
            with self.assertRaisesRegex(ValueError, "compressed"):
                apk.check_archive(archive, store=False)

    def setUp(self):
        self.badging = "\n".join([
            "package: name='com.starchord.app' versionCode='36' versionName='4.11.0'",
            "sdkVersion:'26'", "targetSdkVersion:'36'",
            *[f"uses-permission: name='android.permission.{p}'" for p in (
                "INTERNET", "ACCESS_NETWORK_STATE", "WAKE_LOCK", "FOREGROUND_SERVICE",
                "FOREGROUND_SERVICE_MEDIA_PLAYBACK", "FOREGROUND_SERVICE_DATA_SYNC",
                "POST_NOTIFICATIONS", "READ_MEDIA_AUDIO", "REQUEST_INSTALL_PACKAGES")],
            "uses-permission: name='android.permission.READ_EXTERNAL_STORAGE' maxSdkVersion='32'",
            "uses-permission: name='com.starchord.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION'",
            "launchable-activity: name='com.starchord.app.MainActivity'",
        ])
        self.signature = "\n".join([
            "Verified using v2 scheme (APK Signature Scheme v2): true",
            "Verified using v3 scheme (APK Signature Scheme v3): true",
            "Number of signers: 1",
            f"V3.0 Signer: certificate SHA-256 digest: {apk.RELEASE_CERT}",
        ])

    def test_rejects_changed_application_or_access(self):
        self.assertEqual(("com.starchord.app", 36, "4.11.0"), apk.manifest(self.badging, "unsigned"))
        for badging in (
            self.badging.replace("com.starchord.app'", "com.starchord.app.debug'"),
            self.badging.replace(":'26'", ":'27'"), self.badging.replace(":'36'", ":'35'"),
            self.badging.replace(" maxSdkVersion='32'", ""),
            self.badging.replace("READ_MEDIA_AUDIO", "READ_MEDIA_VIDEO"),
            self.badging + "\napplication-debuggable",
            self.badging + "\nuses-permission: name='android.permission.CAMERA'",
            self.badging.replace("MainActivity", "OtherActivity"),
        ):
            with self.subTest(badging=badging), self.assertRaises(ValueError):
                apk.manifest(badging, "unsigned")

    def test_store_has_no_installer_permission(self):
        with self.assertRaises(ValueError):
            apk.manifest(self.badging, "store")
        store = self.badging.replace("uses-permission: name='android.permission.REQUEST_INSTALL_PACKAGES'\n", "")
        self.assertEqual(("com.starchord.app", 36, "4.11.0"), apk.manifest(store, "store"))
        with self.assertRaises(ValueError):
            apk.manifest(store, "release")
        debug = store.replace("com.starchord.app'", "com.starchord.app.debug'").replace(
            "com.starchord.app.DYNAMIC", "com.starchord.app.debug.DYNAMIC"
        ) + "\napplication-debuggable"
        self.assertEqual(("com.starchord.app.debug", 36, "4.11.0"), apk.manifest(debug, "debug"))
        with self.assertRaises(ValueError):
            apk.manifest(debug + "\nuses-permission: name='android.permission.REQUEST_INSTALL_PACKAGES'", "debug")

    def test_only_the_published_signer_and_both_schemes_pass(self):
        self.assertEqual(apk.RELEASE_CERT, apk.certificate(self.signature, "release"))
        with self.assertRaisesRegex(ValueError, "debug"):
            apk.certificate(self.signature, "debug")
        self.assertEqual("b" * 64, apk.certificate(self.signature.replace(apk.RELEASE_CERT, "b" * 64), "debug"))
        for output in (
            self.signature.replace(apk.RELEASE_CERT, "f" * 64),
            self.signature.replace("signers: 1", "signers: 2"),
            self.signature.replace("v2): true", "v2): false"),
            self.signature.replace("v3): true", "v3): false"),
            self.signature + "\nSigner #2 certificate SHA-256 digest: " + "f" * 64,
        ):
            with self.subTest(output=output), self.assertRaises(ValueError):
                apk.certificate(output, "release")

    def test_upgrade_requires_matching_package_signer_and_newer_code(self):
        before = apk.Identity("com.starchord.app", 35, "4.10.1", apk.RELEASE_CERT)
        after = apk.Identity("com.starchord.app", 36, "4.11.0", apk.RELEASE_CERT)
        apk.check_upgrade(before, after)
        for changed in (before, after._replace(code=34), after._replace(cert=None),
                        after._replace(cert="a" * 64), after._replace(package="com.starchord.app.debug")):
            with self.subTest(changed=changed), self.assertRaises(ValueError):
                apk.check_upgrade(before, changed)

    def test_release_history_cannot_reuse_a_version_or_step_backwards(self):
        self.assertEqual((36, "4.11.0"), apk.latest("35=4.10.1\n36=4.11.0"))
        for invalid in ("", "35=4.10.1\n35=4.11.0", "35=4.10.1\n36=4.10.1",
                        "35=4.10.1\n34=4.11.0", "35=4.10.1\n36=4.9.0", "1=../bad"):
            with self.subTest(history=invalid), self.assertRaises(ValueError):
                apk.latest(invalid)
