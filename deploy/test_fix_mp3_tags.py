"""Synthetic metadata and sentinel bytes only. No real music files are opened."""
import importlib.util
import json
import tempfile
import unittest
from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
from unittest.mock import patch

if importlib.util.find_spec("mutagen") is None:
    raise unittest.SkipTest("Install mutagen==1.47.0 to run synthetic tag tests")

from mutagen.id3 import COMM, ID3, TIT2, USLT, Encoding

spec = importlib.util.spec_from_file_location("fix_mp3_tags", Path(__file__).with_name("fix-mp3-tags.py"))
tags = importlib.util.module_from_spec(spec)
spec.loader.exec_module(tags)


class TagRepairTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = Path(tmp.name).resolve()
        self.music = self.base / "Music"
        self.music.mkdir()
        self.track = self.music / "fixture.mp3"
        self.backups = self.base / "originals"
        self.report = self.base / "result.json"
        self.title = "春天测试"
        original = ID3()
        original.add(TIT2(encoding=Encoding.LATIN1, text=[self.title.encode().decode("latin1")]))
        original.add(COMM(encoding=Encoding.LATIN1, text=[self.title.encode().decode("latin1")], lang="eng"))
        original.add(USLT(encoding=Encoding.UTF16, text="line one\r\nline two\r\n", lang="eng"))
        original.save(str(self.track), v2_version=3)
        self.payload = b"fixture" * 401 + b"TAG" + b"z" * 125
        with self.track.open("ab") as out:
            out.write(self.payload)
        self.before = self.track.read_bytes()

    def cli(self, *options):
        with patch.object(tags.sys, "argv", ["fix", str(self.music), *map(str, options)]), redirect_stdout(StringIO()):
            return tags.main()

    def apply(self):
        self.assertEqual(0, self.cli("--apply", "--backup-dir", self.backups, "--report", self.report))
        return Path(json.loads(self.report.read_text("utf-8"))[0]["receipt"])

    def test_preview_does_not_touch_the_original_or_create_backups(self):
        self.assertEqual(0, self.cli())
        self.assertEqual(self.before, self.track.read_bytes())
        self.assertEqual([self.music], list(self.base.iterdir()))

    def test_verified_rewrite_retains_footer_and_exact_per_file_recovery(self):
        receipt = self.apply()
        after = ID3(str(self.track))
        self.assertEqual(self.title, str(after["TIT2"]))
        self.assertEqual([self.title], after.getall("COMM")[0].text)
        self.assertEqual("line one\r\nline two\r\n", after.getall("USLT")[0].text)
        self.assertEqual(self.payload, self.track.read_bytes()[tags.payload_offset(self.track):])
        self.assertEqual(self.before, receipt.with_suffix(".original").read_bytes())
        self.assertEqual(0, self.cli("--restore", receipt))
        self.assertEqual(self.before, self.track.read_bytes())
        self.assertEqual(0, self.cli("--restore", receipt))

    def test_bad_backup_or_external_edit_cannot_be_replaced(self):
        receipt = self.apply()
        after = self.track.read_bytes()
        self.track.write_bytes(after + b"external edit")
        with self.assertRaises(ValueError):
            tags.restore_track(self.music, receipt)
        self.assertEqual(after + b"external edit", self.track.read_bytes())
        self.track.write_bytes(after)
        receipt.with_suffix(".original").write_bytes(b"broken")
        with self.assertRaises(ValueError):
            tags.restore_track(self.music, receipt)
        self.assertEqual(after, self.track.read_bytes())

    def test_atomic_replace_failure_reports_file_and_preserves_source(self):
        with patch.object(tags.os, "replace", side_effect=OSError("Full")):
            self.assertEqual(1, self.cli("--apply", "--backup-dir", self.backups, "--report", self.report))
        self.assertEqual("Full", json.loads(self.report.read_text("utf-8"))[0]["error"])
        self.assertEqual(self.before, self.track.read_bytes())
        self.assertFalse(list(self.music.glob("*.pending")))

    def test_restore_path_must_stay_within_the_selected_library(self):
        receipt = self.apply()
        record = json.loads(receipt.read_text("utf-8"))
        target = self.base / "other.mp3"
        target.write_bytes(self.track.read_bytes())
        receipt.write_text(json.dumps(dict(record, file="../other.mp3")), "utf-8")
        with self.assertRaises(ValueError):
            tags.restore_track(self.music, receipt)
        self.assertEqual(self.track.read_bytes(), target.read_bytes())

    def test_unexpected_change_before_publish_is_preserved(self):
        real_copy = tags.write_copy

        def edit_during_copy(source, destination):
            real_copy(source, destination)
            source.write_bytes(self.before + b"changed")

        with patch.object(tags, "write_copy", side_effect=edit_during_copy):
            self.assertEqual(1, self.cli("--apply"))
        self.assertEqual(self.before + b"changed", self.track.read_bytes())
