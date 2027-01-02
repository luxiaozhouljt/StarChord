import hashlib
from io import BytesIO
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import check_apk
import check_bundle as bundle
import public_pages as pages


class BundleVerificationTest(unittest.TestCase):
    def test_play_check_requires_both_public_https_links_without_private_parameters(self):
        links = {
            "STARCHORD_PRIVACY_POLICY_URL": "https://operator.org/privacy",
            "STARCHORD_ACCOUNT_DELETION_URL": "https://operator.org/delete-account",
        }
        self.assertEqual(tuple(links.values()), pages.public_links(links))
        for name in links:
            for value in ("", "http://operator.org", "HTTPS://operator.org/privacy", "https://localhost", "https://127.0.0.1/a",
                          "https://[::1]/", "https://10.0.0.4", "https://operator.invalid/terms",
                          "https://example.com/", "https://user:pw@operator.org/",
                          "https://operator.org/?id=private", "https://operator.org/#account",
                          "https://operator.org:99999/", "https://operator.org/ a"):
                with self.subTest(key=name, value=value), self.assertRaises(ValueError):
                    pages.public_links({**links, name: value})
        shared = links["STARCHORD_PRIVACY_POLICY_URL"]
        self.assertEqual((shared, shared), pages.public_links(dict.fromkeys(links, shared)))
        self.assertEqual((), pages.public_links({}, required=False))
        with self.assertRaisesRegex(ValueError, "ACCOUNT_DELETION_URL"):
            pages.public_links({"STARCHORD_PRIVACY_POLICY_URL": links["STARCHORD_PRIVACY_POLICY_URL"]}, required=False)

    def test_build_config_must_bind_each_url_to_the_right_button_or_leave_both_blank(self):
        def config(policy, deletion):
            return (f'  public static final String PRIVACY_POLICY_URL = "{policy}";\n'
                    f'  public static final String ACCOUNT_DELETION_URL = "{deletion}";\n')

        links = ("https://operator.org/privacy", "https://operator.org/delete")
        pages.check_link_config(config(*links), links)
        pages.check_link_config(config("", ""), ())
        for text in (config(*reversed(links)), config("", ""), "", config(*links) * 2):
            with self.assertRaises(ValueError):
                pages.check_link_config(text, links)
        with self.assertRaises(ValueError):
            pages.check_link_config(config("https://127.0.0.1", ""), ())

    def test_play_check_requires_packaged_links_even_when_the_environment_is_correct(self):
        policy = "https://operator.org/privacy"
        deletion = "https://operator.org/remove"
        def dex(s):
            return bytes([len(s)]) + s.encode() + b"\x00"

        for prefix in ("base/dex/", ""):
            with ZipFile(BytesIO(), "w") as archive:
                archive.writestr(prefix + "classes.dex", dex(policy))
                archive.writestr("base/assets/example.txt", dex(deletion))
                archive.writestr(prefix + "classes2.dex", dex(deletion + "-old") + dex("example " + deletion))
                with self.assertRaisesRegex(ValueError, "missing"):
                    pages.check_links(archive, (policy, deletion), bundle=bool(prefix))
                archive.writestr(prefix + "classes3.dex", dex(deletion))
                pages.check_links(archive, (policy, deletion), bundle=bool(prefix))
        self.assertEqual(b"\x82\x01" + b"x"*130 + b"\x00", pages.dex_string("x"*130))

    def test_checks_real_manifest_fields_after_bundletool_decode(self):
        permissions = "".join(
            f'<uses-permission android:name="{name}"' + (f' android:maxSdkVersion="{cap}"' if cap else "") + "/>"
            for name, cap in check_apk.expected_permissions("com.starchord.app", "store").items()
        )
        xml = (f'<manifest xmlns:android="http://schemas.android.com/apk/res/android" '
               f'package="com.starchord.app" android:versionCode="36" android:versionName="4.11.0">'
               f'<uses-sdk android:minSdkVersion="26" android:targetSdkVersion="36"/>{permissions}'
               '<application android:allowBackup="false">'
               '<activity android:name="com.starchord.app.MainActivity" android:exported="true"><intent-filter>'
               '<action android:name="android.intent.action.MAIN"/>'
               '<category android:name="android.intent.category.LAUNCHER"/>'
               '</intent-filter></activity></application></manifest>')
        bundle.check_manifest(xml, 36, "4.11.0")
        for broken in (
            xml.replace('package="com.starchord.app"', 'package="com.starchord.app.debug"'),
            xml.replace('versionCode="36"', 'versionCode="35"'),
            xml.replace('targetSdkVersion="36"', 'targetSdkVersion="35"'),
            xml.replace('android:maxSdkVersion="32"', ""),
            xml.replace('allowBackup="false"', 'allowBackup="true"'),
            xml.replace("<application ", '<application android:debuggable="true" '),
            xml.replace("<application ", '<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES"/><application '),
            xml.replace("</application>", '<provider android:authorities="com.starchord.app.fileprovider"/></application>'),
            xml.replace("</application>", '<provider android:authorities="a;b;com.starchord.app.fileprovider"/></application>'),
            xml.replace('LAUNCHER', 'BROWSABLE'),
            xml.replace('android:exported="true"', 'android:exported="false"'),
            xml.replace('<uses-permission ', '<uses-permission-sdk-23 ', 1),
            xml.replace('<application ', '<uses-permission android:name="android.permission.INTERNET"/><application '),
        ):
            with self.subTest(manifest=broken), self.assertRaises(ValueError):
                bundle.check_manifest(broken, 36, "4.11.0")

    def test_rejects_unverified_jar_before_invocation_including_offline(self):
        with tempfile.TemporaryDirectory() as tmp:
            jar = Path(tmp) / "bundletool.jar"
            with patch.dict("os.environ", BUNDLETOOL_JAR=str(jar)), patch.object(bundle, "urlopen") as fetch:
                with self.assertRaises(ValueError):
                    bundle.bundletool(True)
                jar.write_bytes(b"unverified")
                with self.assertRaises(ValueError):
                    bundle.bundletool(False)
                fetch.assert_not_called()
                with patch.object(bundle, "SHA256", hashlib.sha256(jar.read_bytes()).hexdigest()):
                    self.assertEqual(jar.resolve(), bundle.bundletool(True))
