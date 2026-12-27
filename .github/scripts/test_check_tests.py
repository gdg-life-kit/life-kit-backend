from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import check_tests


class SplitSuiteTest(unittest.TestCase):
    def setUp(self):
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)

    def report(self, part, tests, skipped=0, failures=0, suite="Example", extra_case=""):
        rows = "".join(f'<testcase name="case{part}_{i}"/>' for i in range(tests))
        if extra_case:
            rows += extra_case
            tests += 1
        (self.root / f"TEST-{part}.xml").write_text(
            f'<testsuite name="{suite}" tests="{tests}" skipped="{skipped}" '
            f'failures="{failures}" errors="0">{rows}</testsuite>', encoding="utf-8"
        )

    def check(self):
        with patch.object(check_tests, "REQUIRED", {"Example": 3}), redirect_stdout(StringIO()):
            return check_tests.check(self.root)

    def test_combines_parts_of_one_suite(self):
        self.report(1, 1)
        self.report(2, 2)
        self.assertTrue(self.check())

    def test_other_suite_cannot_fill_the_gap(self):
        self.report(1, 1)
        self.report(2, 1)
        self.report(3, 3, suite="Another")
        self.assertFalse(self.check())

    def test_bad_part_fails_even_after_minimum_is_met(self):
        self.report(1, 3)
        for field in ("skipped", "failures"):
            with self.subTest(field=field):
                self.report(2, 1, **{field: 1})
                self.assertFalse(self.check())

    def test_signup_requires_lock_wait_in_the_correct_suite(self):
        suite = "com.lifekit.backend.auth.service.SignupServiceTest"
        case = '<testcase name="rejectsProofExpiredDuringSignupLockWait()"/>'
        with patch.object(check_tests, "REQUIRED", {suite: 6}), redirect_stdout(StringIO()):
            self.report(1, 6, suite=suite)
            self.report(2, 0, suite="Another", extra_case=case)
            self.assertFalse(check_tests.check(self.root))
            self.report(2, 0, suite=suite, extra_case=case)
            self.assertTrue(check_tests.check(self.root))

    def test_signup_requires_six_tests_and_a_successful_lock_wait(self):
        suite = check_tests.SIGNUP_SUITE
        case = f'<testcase name="{check_tests.LOCK_TEST}">{{}}</testcase>'
        with patch.object(check_tests, "REQUIRED", {suite: 6}), redirect_stdout(StringIO()):
            self.report(1, 4, suite=suite, extra_case=case.format(""))
            self.assertFalse(check_tests.check(self.root))
            self.report(1, 5, suite=suite, extra_case=case.format(""))
            self.assertTrue(check_tests.check(self.root))
            for tag in ("skipped", "failure", "error"):
                with self.subTest(tag=tag):
                    self.report(1, 6, suite=suite, extra_case=case.format(f"<{tag}/>"))
                    self.assertFalse(check_tests.check(self.root))

    def test_handover_requires_successful_full_scenario_in_its_own_suite(self):
        suite = check_tests.HANDOVER_SUITE
        case = f'<testcase name="{check_tests.HANDOVER_TEST}">{{}}</testcase>'
        with patch.object(check_tests, "REQUIRED", {suite: 1}), redirect_stdout(StringIO()):
            self.report(1, 1, suite=suite)
            self.report(2, 0, suite="Another", extra_case=case.format(""))
            self.assertFalse(check_tests.check(self.root))
            self.report(3, 0, suite=suite, extra_case=case.format(""))
            self.assertTrue(check_tests.check(self.root))
            for tag in ("skipped", "failure", "error"):
                with self.subTest(tag=tag):
                    self.report(3, 0, suite=suite, extra_case=case.format(f"<{tag}/>"))
                    self.assertFalse(check_tests.check(self.root))
