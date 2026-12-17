import pathlib
import tempfile
import unittest

from scripts import junit_failure_summary as summary

XML = """<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="ChatTest" tests="3" failures="1" errors="1" skipped="0">
  <testcase classname="com.kernel.ai.feature.chat.A" name="passes()"/>
  <testcase classname="com.kernel.ai.feature.chat.A" name="fails()"><failure message="boom"/></testcase>
  <testcase classname="com.kernel.ai.feature.chat.B" name="errors()"><error message="npe"/></testcase>
</testsuite>
"""


class JUnitFailureSummaryTest(unittest.TestCase):
    def test_failing_and_errored_cases_are_listed_and_passes_are_not(self):
        cases = summary.failing_cases(XML)
        self.assertEqual(
            [("com.kernel.ai.feature.chat.A", "fails()", "failure"), ("com.kernel.ai.feature.chat.B", "errors()", "error")],
            cases,
        )

    def test_summary_reads_reports_under_the_root(self):
        with tempfile.TemporaryDirectory() as tmp:
            report_dir = pathlib.Path(tmp) / "feature/chat/build/test-results/testDebugUnitTest"
            report_dir.mkdir(parents=True)
            (report_dir / "TEST-ChatTest.xml").write_text(XML, encoding="utf-8")
            text = summary.summarise(tmp)
        self.assertIn("2 failing test(s) in 1 report(s)", text)
        self.assertIn("`com.kernel.ai.feature.chat.A` > fails() (failure)", text)

    def test_no_failures_says_none(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.assertIn("None in 0 report(s)", summary.summarise(tmp))


if __name__ == "__main__":
    unittest.main()
