import io
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path

import check_tests


class TestGate(unittest.TestCase):
    def test_installer_checks_are_discovered_separately_from_publishing(self):
        directory, pattern = check_tests.PYTHON["installer"]
        files = {p.name for p in (check_tests.ROOT / directory).glob(pattern)}
        self.assertEqual({"test_linux_deploy.py"}, files)

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.log = self.root / "tasks.log"
        self.tasks = "> Task :core-music:test\n> Task :app:testDebugUnitTest"
        self.log.write_text(self.tasks, encoding="utf-8")
        self.reports = {}
        for name, (_, directory) in check_tests.JVM.items():
            file = self.root / directory / "TEST-Fixture.xml"
            file.parent.mkdir(parents=True)
            self.reports[name] = file
            self.write(file, '<testcase name="ok"/>')

    @staticmethod
    def write(file, body, tests=1, skipped=0):
        file.write_text(
            f'<testsuite tests="{tests}" skipped="{skipped}" failures="0" errors="0">{body}</testsuite>',
            encoding="utf-8"
        )

    def check(self):
        with redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
            return check_tests.check_jvm(self.log, self.root, summary=None)

    def test_counts_both_suites_excluding_skips(self):
        self.write(self.reports["app"], "<testcase/><testcase><skipped/></testcase>", tests=2, skipped=1)
        summary = self.root / "summary.md"
        with redirect_stdout(io.StringIO()):
            self.assertTrue(check_tests.check_jvm(self.log, self.root, summary))
        result = summary.read_text(encoding="utf-8")
        self.assertIn("core-music: 1 executed, 0 skipped", result)
        self.assertIn("app: 1 executed, 1 skipped", result)

    def test_no_source_skipped_cached_or_absent_task_rejects_existing_reports(self):
        for outcome in (" NO-SOURCE", " SKIPPED", " UP-TO-DATE", " FROM-CACHE", " FAILED"):
            self.log.write_text(self.tasks + outcome, encoding="utf-8")
            self.assertFalse(self.check(), outcome)
        self.log.write_text("> Task :app:testDebugUnitTest", encoding="utf-8")
        self.assertFalse(self.check())

    def test_missing_or_empty_suite_cannot_borrow_other_suites_count(self):
        file = self.reports["app"]
        file.unlink()
        self.assertFalse(self.check())
        self.write(file, "", tests=0)
        self.assertFalse(self.check())
        self.write(file, "<testcase><skipped/></testcase>", skipped=1)
        self.assertFalse(self.check())

    def test_malformed_inconsistent_or_failed_report_fails_closed(self):
        file = self.reports["core-music"]
        file.write_text("<testsuite", encoding="utf-8")
        self.assertFalse(self.check())
        self.write(file, "<testcase/>", tests=2)
        self.assertFalse(self.check())
        self.write(file, "<testcase><failure/></testcase>")
        self.assertFalse(self.check())

    def test_python_requires_a_real_successful_test(self):
        def run(*cases, no_skips=False):
            with redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
                return check_tests.run_suite("sample", unittest.TestSuite(cases), summary=None, no_skips=no_skips)

        ok = unittest.FunctionTestCase(lambda: None)
        skipped = unittest.FunctionTestCase(lambda: self.skipTest("optional fixture"))
        failure = unittest.FunctionTestCase(lambda: self.fail("fixture"))
        self.assertFalse(run())
        self.assertFalse(run(skipped))
        self.assertFalse(run(failure))
        self.assertTrue(run(ok, skipped))
        self.assertFalse(run(ok, skipped, no_skips=True))
        self.assertTrue(run(ok, no_skips=True))
