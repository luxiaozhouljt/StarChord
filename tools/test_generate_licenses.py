"""Local fixtures for the Android release license inventory. No Gradle or network required."""
import hashlib
import io
import json
import tempfile
import unittest
import zipfile
from contextlib import redirect_stdout, redirect_stderr
from pathlib import Path
from unittest.mock import patch

if __package__:
    from . import generate_licenses as notices
else:
    import generate_licenses as notices


class LicenseInventoryTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = Path(tmp.name)
        self.cache = self.base / "cache"
        self.tsv = self.base / "input.tsv"
        self.jar = self.base / "sample-1.jar"
        self.line = f"sample\tchild\t1\t{self.jar}\n"
        self.tsv.write_text(self.line, "utf-8")
        self.pom("child", "1", """<parent><groupId>sample</groupId><artifactId>parent</artifactId>
                  <version>2</version></parent>""")
        self.pom("parent", "2", """<licenses><license><name>Example</name>
                  <url>https://example.invalid/license</url></license></licenses>""")
        with zipfile.ZipFile(self.jar, "w") as z:
            z.writestr("META-INF/LICENSE", "fixture license\n")
            z.writestr("FakeLicense.class", b"no binary data")
            z.writestr("unrelated.txt", "no unrelated data")

    def pom(self, name, version, body, location="one"):
        path = self.cache / "sample" / name / version / location / f"{name}-{version}.pom"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(f'<project xmlns="http://maven.apache.org/POM/4.0.0">{body}</project>', "utf-8")

    def test_nested_jar_in_aar_parent_and_content_deduplication(self):
        aar = self.base / "module.aar"
        with zipfile.ZipFile(aar, "w") as z:
            z.writestr("libs/library.jar", self.jar.read_bytes())
            z.writestr("META-INF/NOTICE.txt", "fixture notice\n")
            z.writestr("META-INF/COPYRIGHT", "fixture attribution\n")
        row = f"sample\tparent\t2\t{aar}\n"
        self.tsv.write_text(row + self.line * 2, "utf-8")
        output = notices.build(self.tsv, self.cache)
        self.tsv.write_text(self.line + row, "utf-8")
        self.assertEqual(output, notices.build(self.tsv, self.cache))
        manifest = json.loads(output[notices.MANIFEST])
        child, parent = manifest["artifacts"]
        self.assertEqual("sample:parent:2", child["licenses"][0]["source"])
        self.assertEqual(hashlib.sha256(self.jar.read_bytes()).hexdigest(), child["sha256"])
        self.assertEqual(3, len(manifest["texts"]))
        self.assertEqual(child["embedded"]["META-INF/LICENSE"], parent["embedded"]["libs/library.jar!/META-INF/LICENSE"])
        self.assertNotIn(str(self.base), output[notices.MANIFEST])
        text = output[notices.OFFLINE]
        for token in ("fixture license", "fixture notice", "fixture attribution"):
            self.assertEqual(1, text.count(token))
        self.assertNotIn("no binary data", text)
        self.assertNotIn("no unrelated data", text)

    def test_missing_parent_and_illegible_notice_are_explicit(self):
        self.pom("child", "1", """<parent><groupId>sample</groupId><artifactId>missing</artifactId>
                 <version>2</version></parent>""")
        with zipfile.ZipFile(self.jar, "w") as z:
            z.writestr("META-INF/NOTICE", b"\xff\xfe")
        output = notices.build(self.tsv, self.cache)
        record = json.loads(output[notices.MANIFEST])["artifacts"][0]
        self.assertFalse(record["licenses"])
        self.assertEqual(3, len(record["gaps"]))
        self.assertIn("sample:missing:2", output[notices.OFFLINE])
        self.assertIn("META-INF/NOTICE", output[notices.OFFLINE])

    def test_conflicting_metadata_is_not_resolved_arbitrarily(self):
        self.pom("parent", "2", "<licenses/>", "two")
        with self.assertRaises(ValueError):
            notices.build(self.tsv, self.cache)

    def test_only_exactly_matching_pom_can_share_standard_text(self):
        sample = b"license fixture for sharing"
        self.pom("parent", "2", """<licenses><license><name>Apache</name>
                 <url>https://www.apache.org/licenses/LICENSE-2.0.txt</url></license></licenses>""")
        with zipfile.ZipFile(self.jar, "w") as z:
            z.writestr("META-INF/NOTICE", "sample")
        with zipfile.ZipFile(self.base / "other.jar", "w") as z:
            z.writestr("LICENSE", sample)
        self.tsv.write_text(self.line + f"sample\tparent\t2\t{self.base / 'other.jar'}\n", "utf-8")
        with patch.object(notices, "APACHE_FULL", hashlib.sha256(sample).hexdigest()):
            manifest = json.loads(notices.build(self.tsv, self.cache)[notices.MANIFEST])
            child, parent = manifest["artifacts"]
            self.assertEqual(parent["embedded"]["LICENSE"], child["licenses"][0]["shared"])
            self.pom("child", "1", "<licenses><license><name>Other</name></license></licenses>")
            other = json.loads(notices.build(self.tsv, self.cache)[notices.MANIFEST])["artifacts"][0]
            self.assertNotIn("shared", other["licenses"][0])
            self.assertTrue(other["gaps"])

    def test_check_detects_changed_artifact_without_replacing_checked_in_data(self):
        argv = ["generate", str(self.tsv), "--cache", str(self.cache), "--root", str(self.base)]
        with patch.object(notices.sys, "argv", argv), redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
            self.assertEqual(0, notices.main())
            argv.append("--check")
            self.assertEqual(0, notices.main())
            manifest = self.base / notices.MANIFEST
            previous = manifest.read_bytes()
            with zipfile.ZipFile(self.jar, "a") as z:
                z.writestr("another.class", b"content changed")
            with self.assertRaises(SystemExit):
                notices.main()
            self.assertEqual(previous, manifest.read_bytes())
