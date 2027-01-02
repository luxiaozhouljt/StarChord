"""Require a fresh non-empty run of each Android and Python test suite."""

import argparse
import os
import sys
import unittest
from pathlib import Path
from xml.etree import ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
JVM = {
    "core-music": (":core-music:test", "core-music/build/test-results/test"),
    "app": (":app:testDebugUnitTest", "app/build/test-results/testDebugUnitTest"),
}
PYTHON = {
    "ci": (".github/scripts", "test_*.py"),
    "portal": ("deploy/feedback-server", "test_*.py"),
    "publish": ("deploy", "test_publish_update.py"),
    "installer": ("deploy", "test_linux_deploy.py"),
    "tools": ("tools", "test_*.py"),
}


def report(name, executed, skipped, passed, summary):
    line = f"{name}: {executed} executed, {skipped} skipped — {'PASS' if passed else 'FAIL'}"
    print(line)
    if summary:
        with Path(summary).open("a", encoding="utf-8") as out:
            print("- " + line, file=out)


def run_suite(name, suite, summary, *, no_skips=False):
    result = unittest.TextTestRunner().run(suite)
    executed = max(0, result.testsRun - len(result.skipped))
    passed = result.wasSuccessful() and executed > 0 and not (no_skips and result.skipped)
    report(name, executed, len(result.skipped), passed, summary)
    return passed


def count_jvm(directory):
    tests = skipped = 0
    for path in directory.glob("TEST-*.xml"):
        root = ET.parse(path).getroot()
        cases = root.findall("testcase")
        ignored = sum(case.find("skipped") is not None for case in cases)
        if (root.tag != "testsuite" or int(root.attrib["tests"]) != len(cases)
                or int(root.attrib["skipped"]) != ignored
                or int(root.attrib["failures"]) or int(root.attrib["errors"])
                or root.find(".//failure") is not None or root.find(".//error") is not None):
            raise ValueError(f"failed or inconsistent JUnit report: {path.name}")
        tests += len(cases)
        skipped += ignored
    return tests - skipped, skipped


def check_jvm(log, root, summary):
    # Gradle --console=plain with --rerun emits the bare task name on execution.
    # Reject NO-SOURCE, cache hits etc. even if an old XML report is still present.
    lines = set(log.read_text(encoding="utf-8").splitlines())
    passed = True
    for name, (task, directory) in JVM.items():
        executed = skipped = 0
        try:
            if f"> Task {task}" not in lines:
                raise ValueError(f"{task} did not run successfully")
            executed, skipped = count_jvm(root / directory)
        except (OSError, ET.ParseError, KeyError, ValueError) as error:
            print(error, file=sys.stderr)
        report(name, executed, skipped, executed > 0, summary)
        passed &= executed > 0
    return passed


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("suite", choices=[*PYTHON, "jvm"])
    parser.add_argument("--gradle-log", type=Path)
    parser.add_argument("--results-root", type=Path, default=ROOT)
    parser.add_argument("--no-skips", action="store_true", help="Require all Python tests to run")
    args = parser.parse_args()
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if args.suite == "jvm":
        if args.no_skips:
            parser.error("--no-skips applies to Python suites")
        if not args.gradle_log:
            parser.error("jvm requires --gradle-log")
        return check_jvm(args.gradle_log, args.results_root, summary)
    directory, pattern = PYTHON[args.suite]
    tests = unittest.TestLoader().discover(str(ROOT / directory), pattern=pattern)
    return run_suite(args.suite, tests, summary, no_skips=args.no_skips)


if __name__ == "__main__":
    sys.exit(0 if main() else 1)
