#!/usr/bin/env python3
"""Guard tests: the ADB harness must never place a real call by default.

make_call cases dial immediately on a device, so they are only selected when
--allow-real-calls is passed. Covers case tagging, the default exclusion, the
device-side hang-up (boundary-aware, once per case, before any tap), the clock
teardown (driven by real ADB_TOOL_COMPLETE lines) and the misroute guard.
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
import adb_harness.device as device  # noqa: E402
import adb_harness.runners as runners  # noqa: E402

# sha256 of the sorted deterministic_core case ids on origin/main (97 cases), with
# "set_a_timer_for_2_hours" renamed to "set_a_timer_for_10_seconds" (device-safe timer).
EXPECTED_DETERMINISTIC_CORE_SHA = "f6273affc36926bcb7aa46b14895ed643c22f0e3fe23d748dc34939ab8b97b4d"
_SHORT_SECONDS = re.compile(r"^\s*([1-9]|10)\s*seconds?\s*$", re.IGNORECASE)

MAKE_CALL = "NativeIntentHandler.handle: intent=make_call"


def _all_selected(**kwargs) -> list:
    with contextlib.redirect_stdout(io.StringIO()):
        return [tc for _, _, tc in _select_tests(PHASES, **kwargs)]


def _adb_tool_complete(intent: str, result: str) -> str:
    """A real ADB_TOOL_COMPLETE line, as ChatViewModel logs it."""
    return f"ADB_TOOL_COMPLETE commandId=42 intent={intent} result={result}"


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
        self.assertFalse([tc for tc in _all_selected() if places_real_call(tc)])

    def test_make_call_included_only_with_flag(self) -> None:
        selected = _all_selected(allow_real_calls=True)
        self.assertTrue([tc for tc in selected if tc.expect_intent == "make_call"])

    def test_tag_filter_cannot_reintroduce_calls(self) -> None:
        self.assertFalse([tc for tc in _all_selected(tags=["fixture_required"]) if places_real_call(tc)])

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
        with patch.object(runners, "_teardown_send",
                          return_value=_adb_tool_complete("cancel_timer", "success")) as send:
            runners._clock_teardown()
        self.assertEqual([c.args[0] for c in send.call_args_list], ["cancel all timers"])

    def test_teardown_waits_for_the_result_line_not_the_handle_line(self) -> None:
        captured: dict = {}

        def fake_capture(action, timeout, expected, keep_foreground):
            captured["expected"] = expected
            return _adb_tool_complete("cancel_alarm", "success")

        with patch.object(runners, "capture_fresh_logcat", side_effect=fake_capture), \
                patch.object(runners, "send_text"):
            runners._teardown_send("cancel my alarm", "cancel_alarm")
        self.assertEqual(captured["expected"], "intent=cancel_alarm result=")

    def test_alarm_cancels_bounded_by_routes_and_stop_on_failure_no_llm(self) -> None:
        runners._alarm_routes_run = 3
        replies = iter([
            _adb_tool_complete("cancel_timer", "success"),
            _adb_tool_complete("cancel_alarm", "success"),
            _adb_tool_complete("cancel_alarm", "failure_no_llm"),  # none left: stop
        ])
        with patch.object(runners, "_teardown_send", side_effect=lambda m, i: next(replies)) as send:
            runners._clock_teardown()
        msgs = [c.args[0] for c in send.call_args_list]
        self.assertEqual(msgs, ["cancel all timers", "cancel my alarm", "cancel my alarm"])
        self.assertNotIn("turn off all my alarms", msgs)

    def test_missing_result_line_warns_and_stops(self) -> None:
        runners._alarm_routes_run = 2
        with patch.object(runners, "_teardown_send", side_effect=[
            _adb_tool_complete("cancel_timer", "success"),
            "NativeIntentHandler.handle: intent=cancel_alarm",  # no result line captured
        ]) as send:
            runners._clock_teardown()
        self.assertEqual(send.call_count, 2)

    def test_misroute_fails_non_call_case_but_allowed_case_passes(self) -> None:
        tc = TestCase("remind me to call the dentist", "add_reminder")
        with patch.object(runners, "run_adb") as adb:
            self.assertTrue(runners._misroute_call_detected(tc, MAKE_CALL, allow_real_calls=False))
        adb.assert_not_called()  # the device guard hangs up, not the runner
        allowed = TestCase("call voicemail", "make_call", tags=[PLACES_CALL_TAG])
        self.assertFalse(runners._misroute_call_detected(allowed, MAKE_CALL, allow_real_calls=True))


class CallGuardDeviceTests(unittest.TestCase):
    BOUNDARY = "__ADB_HARNESS_BOUNDARY_test__"

    def setUp(self) -> None:
        device.set_real_call_case_allowed(False)

    def tearDown(self) -> None:
        device.set_real_call_case_allowed(False)

    def _patched(self, logcat_text_for):
        """Patch run_adb and the keep-alive tap; record every adb call and tap in order."""
        calls: list[tuple] = []

        def fake_run_adb(*args, **_kw):
            calls.append(args)
            if args[:2] == ("logcat", "-d"):
                return logcat_text_for(calls)
            return ""

        return (
            patch.object(device, "run_adb", side_effect=fake_run_adb),
            patch.object(device.time, "sleep", lambda *_a, **_k: None),
            patch.object(device, "_tap_keepalive", side_effect=lambda: calls.append(("TAP",))),
            calls,
        )

    def _assert_hangup_before_taps(self, calls: list[tuple]) -> None:
        endcall = [i for i, c in enumerate(calls) if c[-1:] == ("KEYCODE_ENDCALL",)]
        taps = [i for i, c in enumerate(calls) if c == ("TAP",) or "tap" in c]
        self.assertTrue(endcall, "ENDCALL was not sent")
        if taps:
            self.assertLess(endcall[0], taps[0], "a tap happened before ENDCALL")

    def test_capture_loop_hangs_up_before_tapping(self) -> None:
        state = {"boundary": ""}

        def logcat(calls):
            # The boundary is the last argument of the "shell log -t KernelAI -p i <boundary>" call.
            for c in calls:
                if c[:2] == ("shell", "log"):
                    state["boundary"] = c[-1]
            return f"{state['boundary']}\n{MAKE_CALL}" if state["boundary"] else MAKE_CALL

        p_run, p_sleep, p_tap, calls = self._patched(logcat)
        with p_run, p_sleep, p_tap:
            device.capture_fresh_logcat(lambda: None, timeout=5, expected="never", keep_foreground=True)
        self._assert_hangup_before_taps(calls)

    def test_keep_foreground_post_boundary_make_call_hangs_up(self) -> None:
        device.set_real_call_case_allowed(True)  # allowed case: still hangs up at once
        p_run, p_sleep, p_tap, calls = self._patched(
            lambda _calls: f"{self.BOUNDARY}\n{MAKE_CALL}")
        with p_run, p_sleep, p_tap:
            device._keep_foreground_until_inference_starts(timeout=5, boundary=self.BOUNDARY)
        self._assert_hangup_before_taps(calls)

    def test_keep_foreground_stale_pre_boundary_make_call_is_ignored(self) -> None:
        p_run, p_sleep, p_tap, calls = self._patched(
            lambda _calls: f"{MAKE_CALL}\n{self.BOUNDARY}\nInferenceGenerationService started")
        with p_run, p_sleep, p_tap:
            device._keep_foreground_until_inference_starts(timeout=5, boundary=self.BOUNDARY)
        self.assertFalse([c for c in calls if c[-1:] == ("KEYCODE_ENDCALL",)])

    def test_no_boundary_skips_the_guard(self) -> None:
        p_run, p_sleep, p_tap, calls = self._patched(
            lambda _calls: f"{MAKE_CALL}\nInferenceGenerationService started")
        with p_run, p_sleep, p_tap:
            device._keep_foreground_until_inference_starts(timeout=5, boundary=None)
        self.assertFalse([c for c in calls if c[-1:] == ("KEYCODE_ENDCALL",)])

    def test_endcall_sent_once_per_case(self) -> None:
        with patch.object(device, "run_adb") as adb:
            device.set_real_call_case_allowed(False)
            self.assertTrue(device.hang_up_if_call_dialled(MAKE_CALL))
            self.assertTrue(device.hang_up_if_call_dialled(MAKE_CALL))
        endcalls = [c for c in adb.call_args_list if c.args[-1:] == ("KEYCODE_ENDCALL",)]
        self.assertEqual(len(endcalls), 1)
        with patch.object(device, "run_adb") as adb:
            device.set_real_call_case_allowed(False)  # new case re-arms
            device.hang_up_if_call_dialled(MAKE_CALL)
        self.assertEqual(len([c for c in adb.call_args_list if c.args[-1:] == ("KEYCODE_ENDCALL",)]), 1)


class LlmToolsArmingTest(unittest.TestCase):
    def test_two_misrouted_cases_in_one_llm_tools_run_each_send_endcall(self) -> None:
        import itertools
        from adb_harness.cases import LLM_TOOLS_CASES

        names = [tc.name for tc in LLM_TOOLS_CASES[:2]]
        self.assertEqual(len(names), 2)
        device.set_real_call_case_allowed(False)
        adb_calls: list[tuple] = []
        clock = itertools.count(10.0, 1.0)

        def fake_device_run_adb(*args, **_kw):
            adb_calls.append(args)
            return ""

        def misrouting_send_text(*_a, **_kw):
            # Each case's dispatch shows make_call in the log; the device guard must act.
            device.hang_up_if_call_dialled(MAKE_CALL)

        with (
            patch("adb_harness.runners.os.path.isfile", return_value=True),
            patch("adb_harness.runners.logcat_start"),
            patch("adb_harness.runners.run_adb"),
            patch("adb_harness.runners.dismiss_notifications"),
            patch("adb_harness.runners.clear_logcat"),
            patch("adb_harness.runners.send_text", side_effect=misrouting_send_text),
            patch("adb_harness.runners._keep_foreground_until_inference_starts"),
            patch("adb_harness.runners.cleanup_clock_alerts", return_value=True),
            patch("adb_harness.runners._clear_conversation"),
            patch("adb_harness.runners.logcat_wait", return_value=""),
            patch("adb_harness.runners.begin_local_llm_tools_capture", return_value=False),
            patch("adb_harness.runners._poll_for_all_markers", return_value=(dict.fromkeys(
                ("route", "native_tool", "legacy_tool", "skill_result", "message_saved",
                 "tool_chip", "tool_sequence")), "")),
            patch("adb_harness.runners.save_llm_tools_report", return_value=Path("report.json")),
            patch("adb_harness.runners.time.sleep"),
            patch("adb_harness.runners.time.monotonic", side_effect=lambda: next(clock)),
            patch.object(device, "run_adb", side_effect=fake_device_run_adb),
        ):
            runners.run_llm_tools(case_ids=names)

        endcalls = [a for a in adb_calls if a[-1:] == ("KEYCODE_ENDCALL",)]
        self.assertEqual(len(endcalls), 2, f"expected one ENDCALL per case, got {len(endcalls)}")


if __name__ == "__main__":
    unittest.main()
