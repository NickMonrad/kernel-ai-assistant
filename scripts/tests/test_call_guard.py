#!/usr/bin/env python3
"""Guard tests: the ADB harness must never place a real call by default.

make_call cases dial immediately on a device, so they are only selected when
--allow-real-calls is passed. Covers every make_call case being tagged, the
default exclusion, and the explicit flag.
"""

from __future__ import annotations

import contextlib
import hashlib
import io
import re
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
SCRIPT_DIR = HERE.parent
sys.path.insert(0, str(SCRIPT_DIR))

from adb_harness.cases import PHASES  # noqa: E402
from adb_harness.models import TestCase  # noqa: E402
from adb_harness.selectors import PLACES_CALL_TAG, _select_tests, places_real_call  # noqa: E402
import adb_harness.runners as runners  # noqa: E402

# sha256 of the sorted deterministic_core case ids on origin/main (97 cases), with
# "set_a_timer_for_2_hours" renamed to "set_a_timer_for_10_seconds" (device-safe timer).
EXPECTED_DETERMINISTIC_CORE_SHA = "f6273affc36926bcb7aa46b14895ed643c22f0e3fe23d748dc34939ab8b97b4d"
_SHORT_SECONDS = re.compile(r"^\s*([1-9]|10)\s*seconds?\s*$", re.IGNORECASE)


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

    def test_deterministic_core_matches_main_with_nothing_removed(self) -> None:
        ids = sorted(tc.id for _, cases in PHASES for tc in cases if "deterministic_core" in tc.tags)
        self.assertEqual(len(ids), 97)
        digest = hashlib.sha256("\n".join(ids).encode()).hexdigest()
        self.assertEqual(digest, EXPECTED_DETERMINISTIC_CORE_SHA)

    def test_safe_smoke_clock_setting_cases_are_cleared(self) -> None:
        smoke = [tc for _, cases in PHASES for tc in cases if "safe_smoke" in tc.tags]
        for idx, tc in enumerate(smoke):
            if not runners._is_clock_setting(tc):
                continue
            later = smoke[idx + 1:]
            if tc.effective_slot_replies is not None:
                for reply in tc.effective_slot_replies:
                    self.assertRegex(reply, _SHORT_SECONDS, f"slot reply for {tc.message!r} sets a long clock item")
                continue
            if tc.expect_intent == "set_alarm":
                self.assertTrue(any(o.expect_intent == "cancel_alarm" for o in later),
                                f"{tc.message!r} sets an alarm with no safe_smoke cancel after it")
            elif tc.expect_intent == "set_timer":
                short = _SHORT_SECONDS.match(tc.message.split(" for ", 1)[-1]) if " for " in tc.message else None
                self.assertTrue(short or any(o.expect_intent == "cancel_timer" for o in later),
                                f"{tc.message!r} sets a timer with no safe_smoke cancel after it")

    def test_cancel_cases_stay_in_safe_smoke(self) -> None:
        smoke = [tc.message for _, cases in PHASES for tc in cases if "safe_smoke" in tc.tags]
        self.assertIn("cancel the timer", smoke)
        self.assertIn("cancel my 11pm alarm", smoke)


class TeardownAndMisrouteTests(unittest.TestCase):
    def test_teardown_runs_after_abort_when_clock_case_selected(self) -> None:
        clock = TestCase("set a timer for 10 seconds", "set_timer")

        def boom(**_kwargs):
            runners._note_clock_selection([(0, 0, clock)])
            raise RuntimeError("aborted mid-run")

        with patch.object(runners, "_run_tests_body", side_effect=boom), \
                patch.object(runners, "_clock_teardown") as teardown:
            with self.assertRaises(RuntimeError):
                runners.run_tests(dry_run=False)
        teardown.assert_called_once()

    def test_no_teardown_without_clock_case(self) -> None:
        plain = TestCase("what time is it", "get_time")

        def ok(**_kwargs):
            runners._note_clock_selection([(0, 0, plain)])
            return 0

        with patch.object(runners, "_run_tests_body", side_effect=ok), \
                patch.object(runners, "_clock_teardown") as teardown:
            runners.run_tests(dry_run=False)
        teardown.assert_not_called()

    def test_misroute_hangs_up_and_fails_non_call_case(self) -> None:
        tc = TestCase("remind me to call the dentist", "add_reminder")
        log = "NativeIntentHandler.handle: intent=make_call"
        with patch.object(runners, "run_adb") as adb:
            self.assertTrue(runners._misroute_call_detected(tc, log, allow_real_calls=False))
            self.assertTrue(runners._misroute_call_detected(tc, log, allow_real_calls=True))
        adb.assert_any_call("shell", "input", "keyevent", "KEYCODE_ENDCALL")

    def test_allowed_call_case_is_not_a_misroute(self) -> None:
        tc = TestCase("call voicemail", "make_call", tags=[PLACES_CALL_TAG])
        log = "NativeIntentHandler.handle: intent=make_call"
        with patch.object(runners, "run_adb") as adb:
            self.assertFalse(runners._misroute_call_detected(tc, log, allow_real_calls=True))
        adb.assert_not_called()


if __name__ == "__main__":
    unittest.main()
