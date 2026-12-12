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
    def setUp(self) -> None:
        runners._clock_set_sent = False
        runners._alarm_routes_run = 0

    def test_teardown_runs_after_abort_when_clock_case_was_sent(self) -> None:
        clock = TestCase("set a timer for 10 seconds", "set_timer")

        def boom(**_kwargs):
            runners._begin_case(clock, False)
            raise RuntimeError("aborted mid-run")

        with patch.object(runners, "_run_tests_body", side_effect=boom), \
                patch.object(runners, "_clock_teardown") as teardown:
            with self.assertRaises(RuntimeError):
                runners.run_tests(dry_run=False)
        teardown.assert_called_once()

    def test_no_teardown_when_no_clock_case_was_sent(self) -> None:
        plain = TestCase("what time is it", "get_time")

        def ok(**_kwargs):
            runners._begin_case(plain, False)
            return 0

        with patch.object(runners, "_run_tests_body", side_effect=ok), \
                patch.object(runners, "_clock_teardown") as teardown:
            runners.run_tests(dry_run=False)
        teardown.assert_not_called()

    def test_no_alarm_cancel_when_no_set_alarm_route_ran(self) -> None:
        with patch.object(runners, "_teardown_send", return_value="intent=cancel_timer") as send:
            runners._clock_teardown()
        self.assertEqual([c.args[0] for c in send.call_args_list], ["cancel all timers"])

    def test_alarm_cancels_bounded_by_routes_and_stop_on_no_alarms(self) -> None:
        runners._alarm_routes_run = 3
        replies = iter([
            "intent=cancel_timer",           # timers
            "intent=cancel_alarm",           # first alarm cancel
            "No app alarms to cancel intent=cancel_alarm",  # stop early
        ])
        with patch.object(runners, "_teardown_send", side_effect=lambda m, i: next(replies)) as send:
            runners._clock_teardown()
        msgs = [c.args[0] for c in send.call_args_list]
        self.assertEqual(msgs, ["cancel all timers", "cancel my alarm", "cancel my alarm"])
        self.assertNotIn("turn off all my alarms", msgs)

    def test_misroute_fails_non_call_case_but_allowed_case_passes(self) -> None:
        tc = TestCase("remind me to call the dentist", "add_reminder")
        log = "NativeIntentHandler.handle: intent=make_call"
        self.assertTrue(runners._misroute_call_detected(tc, log, allow_real_calls=False))
        allowed = TestCase("call voicemail", "make_call", tags=[PLACES_CALL_TAG])
        self.assertFalse(runners._misroute_call_detected(allowed, log, allow_real_calls=True))


class CallGuardDeviceTests(unittest.TestCase):
    """ENDCALL must be sent before any keep-alive tap when a make_call is dispatched."""

    MAKE_CALL = "NativeIntentHandler.handle: intent=make_call"

    def _run(self, fn) -> list[tuple]:
        import adb_harness.device as device
        calls: list[tuple] = []
        state = {"boundary": ""}

        def fake_run_adb(*args, **_kw):
            calls.append(args)
            if args[:2] == ("logcat", "-d"):
                return f"{state['boundary']}\n{self.MAKE_CALL}" if state["boundary"] else self.MAKE_CALL
            if args and str(args[-1]).startswith("__ADB_HARNESS_BOUNDARY_"):
                state["boundary"] = args[-1]
            return ""

        with patch.object(device, "run_adb", side_effect=fake_run_adb), \
                patch.object(device.time, "sleep", lambda *_a, **_k: None), \
                patch.object(device, "_tap_keepalive", side_effect=lambda: calls.append(("TAP",))):
            fn(device)
        return calls

    def _assert_hangup_before_taps(self, calls: list[tuple]) -> None:
        endcall = [i for i, c in enumerate(calls) if c[-1:] == ("KEYCODE_ENDCALL",)]
        taps = [i for i, c in enumerate(calls) if c == ("TAP",) or "tap" in c]
        self.assertTrue(endcall, "ENDCALL was not sent")
        if taps:
            self.assertLess(endcall[0], taps[0], "a tap happened before ENDCALL")

    def test_capture_loop_hangs_up_before_tapping(self) -> None:
        import adb_harness.device as device
        device.set_real_call_case_allowed(False)
        try:
            calls = self._run(lambda d: d.capture_fresh_logcat(
                lambda: None, timeout=5, expected="never", keep_foreground=True))
        finally:
            device.set_real_call_case_allowed(False)
        self._assert_hangup_before_taps(calls)

    def test_keep_foreground_loop_hangs_up_before_tapping(self) -> None:
        import adb_harness.device as device
        device.set_real_call_case_allowed(True)
        try:
            calls = self._run(lambda d: d._keep_foreground_until_inference_starts(timeout=5))
        finally:
            device.set_real_call_case_allowed(False)
        self._assert_hangup_before_taps(calls)


if __name__ == "__main__":
    unittest.main()
