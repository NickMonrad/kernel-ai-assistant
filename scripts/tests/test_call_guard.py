#!/usr/bin/env python3
"""Guard tests: the ADB harness must never place a real call by default.

make_call cases dial immediately on a device, so they are only selected when
--allow-real-calls is passed. Covers every make_call case being tagged, the
default exclusion, and the explicit flag.
"""

from __future__ import annotations

import contextlib
import io
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
SCRIPT_DIR = HERE.parent
sys.path.insert(0, str(SCRIPT_DIR))

from adb_harness.cases import PHASES  # noqa: E402
from adb_harness.selectors import PLACES_CALL_TAG, _select_tests, places_real_call  # noqa: E402


def _all_selected(**kwargs) -> list:
    with contextlib.redirect_stdout(io.StringIO()):
        return [tc for _, _, tc in _select_tests(PHASES, **kwargs)]


class CallGuardTests(unittest.TestCase):
    def test_every_make_call_case_is_tagged(self) -> None:
        make_calls = [tc for _, cases in PHASES for tc in cases if tc.expect_intent == "make_call"]
        self.assertGreater(len(make_calls), 0)
        for tc in make_calls:
            self.assertIn(PLACES_CALL_TAG, tc.tags, tc.message)

    def test_no_untagged_case_places_a_call(self) -> None:
        for _, cases in PHASES:
            for tc in cases:
                if tc.expect_intent == "make_call":
                    self.assertTrue(places_real_call(tc), tc.message)

    def test_make_call_excluded_by_default(self) -> None:
        selected = _all_selected()
        self.assertFalse([tc for tc in selected if places_real_call(tc)])

    def test_make_call_included_only_with_flag(self) -> None:
        selected = _all_selected(allow_real_calls=True)
        self.assertTrue([tc for tc in selected if tc.expect_intent == "make_call"])

    def test_tag_filter_cannot_reintroduce_calls(self) -> None:
        selected = _all_selected(tags=["fixture_required"])
        self.assertFalse([tc for tc in selected if places_real_call(tc)])

    def test_skipped_cases_are_reported(self) -> None:
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            _select_tests(PHASES, case_ids=["call_voicemail"])
        self.assertIn("skipped: places a real call", buf.getvalue())

    def test_safe_smoke_has_no_long_timer_or_unclean_alarm(self) -> None:
        smoke = [tc.message for _, cases in PHASES for tc in cases if "safe_smoke" in tc.tags]
        self.assertNotIn("set a timer for 2 hours", smoke)
        self.assertIn("cancel the timer", smoke)
        self.assertIn("cancel my 11pm alarm", smoke)


if __name__ == "__main__":
    unittest.main()
