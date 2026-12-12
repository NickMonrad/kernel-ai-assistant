#!/usr/bin/env python3
"""Clock-item safety for the ADB harness.

Every case that creates an alarm, timer or reminder carries the ``sets_clock`` tag. Without
``--allow-long-clock`` the run skips those cases, except a timer of 10 s or less, which expires
during the run. The teardown clears timers, reminders and the alarms the run set.
"""

from __future__ import annotations

import contextlib
import io
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
SCRIPT_DIR = HERE.parent
sys.path.insert(0, str(SCRIPT_DIR))

from adb_harness.cases import PHASES  # noqa: E402
from adb_harness.models import TestCase  # noqa: E402
from adb_harness.selectors import SETS_CLOCK_TAG, _select_tests, sets_long_clock  # noqa: E402
import adb_harness.runners as runners  # noqa: E402

CLOCK_SETTING_INTENTS = {"set_alarm", "set_timer", "add_reminder"}
SAFE_SHORT_TIMERS = ["set a timer for 10 seconds"]
LONG_CLOCK_CASES = [
    "set an alarm for 11pm",
    "start a 2 hour timer",
    "remind me to call the dentist Monday",
    "countdown 2 hours",
]
EXPECTED_TAGGED = 24


def _all_cases() -> list[TestCase]:
    return [tc for _, cases in PHASES for tc in cases]


def _selected(**kwargs) -> list[TestCase]:
    with contextlib.redirect_stdout(io.StringIO()):
        return [tc for _, _, tc in _select_tests(PHASES, **kwargs)]


def _adb_tool_complete(intent: str, result: str) -> str:
    return f"ADB_TOOL_COMPLETE commandId=7 intent={intent} result={result}"


class SetsClockTagTests(unittest.TestCase):
    def test_every_clock_setting_case_is_tagged(self) -> None:
        for tc in _all_cases():
            sets_clock_intent = tc.expect_intent in CLOCK_SETTING_INTENTS or any(
                a in CLOCK_SETTING_INTENTS for a in (tc.allowed_intents or []))
            if sets_clock_intent:
                self.assertIn(SETS_CLOCK_TAG, tc.tags, tc.message)

    def test_tagged_cases_are_the_known_clock_setters(self) -> None:
        tagged = [tc.message for tc in _all_cases() if SETS_CLOCK_TAG in tc.tags]
        self.assertEqual(len(tagged), EXPECTED_TAGGED)
        for message in LONG_CLOCK_CASES + SAFE_SHORT_TIMERS + ["set an alarm", "set a timer",
                                                              "Set a 5 minute egg timer"]:
            self.assertIn(message, tagged)

    def test_non_clock_cases_are_not_tagged(self) -> None:
        for tc in _all_cases():
            if tc.expect_intent in {"cancel_alarm", "cancel_timer", "list_timers", "send_sms"}:
                self.assertNotIn(SETS_CLOCK_TAG, tc.tags, tc.message)


class DefaultExclusionTests(unittest.TestCase):
    def test_long_timers_alarms_and_reminders_excluded_by_default(self) -> None:
        selected = {tc.message for tc in _selected()}
        for message in LONG_CLOCK_CASES:
            self.assertNotIn(message, selected)

    def test_no_selected_case_sets_long_clock_by_default(self) -> None:
        self.assertFalse([tc.message for tc in _selected() if sets_long_clock(tc)])

    def test_short_timer_stays_selected_by_default(self) -> None:
        selected = {tc.message for tc in _selected()}
        for message in SAFE_SHORT_TIMERS:
            self.assertIn(message, selected)

    def test_slot_fill_timer_ten_seconds_stays_selected_by_default(self) -> None:
        selected = [tc for tc in _selected() if tc.message == "set a timer" and tc.slot_reply == "10 seconds"]
        self.assertEqual(len(selected), 1)

    def test_slot_fill_alarm_is_excluded_by_default(self) -> None:
        # The 7am reply creates a real alarm. The invalid-answer case ("later") creates none, so it stays selected.
        selected = [tc for tc in _selected() if tc.message == "set an alarm" and tc.slot_reply == "7am"]
        self.assertFalse(selected)
        invalid = [tc for tc in _selected() if tc.id == "slot_fill_alarm_invalid_reply"]
        self.assertEqual(len(invalid), 1)

    def test_tag_filter_cannot_reintroduce_long_clock(self) -> None:
        for tags in (["sets_clock"], ["deterministic_core"], ["fixture_required"]):
            self.assertFalse([tc for tc in _selected(tags=tags) if sets_long_clock(tc)], tags)

    def test_case_id_filter_cannot_reintroduce_long_clock(self) -> None:
        self.assertFalse(_selected(case_ids=["set_an_alarm_for_11pm"]))

    def test_skipped_clock_cases_are_reported(self) -> None:
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            _select_tests(PHASES, case_ids=["set_an_alarm_for_11pm"])
        self.assertIn("set an alarm, a reminder or a timer over 10 s", buf.getvalue())


class OptInTests(unittest.TestCase):
    def test_long_clock_cases_included_with_flag(self) -> None:
        selected = {tc.message for tc in _selected(allow_long_clock=True)}
        for message in LONG_CLOCK_CASES:
            self.assertIn(message, selected)

    def test_flag_adds_only_long_clock_cases(self) -> None:
        plain = {tc.message for tc in _selected()}
        opted = {tc.message for tc in _selected(allow_long_clock=True)}
        self.assertTrue(plain <= opted)
        self.assertEqual(opted - plain, {tc.message for tc in _all_cases() if sets_long_clock(tc)} - plain)

    def test_real_call_guard_is_independent_of_clock_flag(self) -> None:
        self.assertFalse([tc for tc in _selected(allow_long_clock=True) if tc.expect_intent == "make_call"])


class ShortTimerTests(unittest.TestCase):
    def test_short_and_long_timers(self) -> None:
        self.assertFalse(sets_long_clock(TestCase("set a timer for 10 seconds", "set_timer",
                                                  tags=[SETS_CLOCK_TAG])))
        self.assertTrue(sets_long_clock(TestCase("set a timer for 11 seconds", "set_timer",
                                                 tags=[SETS_CLOCK_TAG])))
        self.assertTrue(sets_long_clock(TestCase("Set a 5 minute egg timer", "set_timer",
                                                 tags=[SETS_CLOCK_TAG])))

    def test_every_slot_reply_must_be_short(self) -> None:
        # Mutant guard: one short reply and one long reply must not count as a short timer.
        mixed = TestCase("set a timer", "set_timer", slot_replies=["10 seconds", "5 minutes"],
                         tags=[SETS_CLOCK_TAG])
        self.assertTrue(sets_long_clock(mixed))

    def test_alarm_and_reminder_are_long_clock_without_a_duration(self) -> None:
        self.assertTrue(sets_long_clock(TestCase("set an alarm for 11pm", "set_alarm", tags=[SETS_CLOCK_TAG])))
        self.assertTrue(sets_long_clock(TestCase("remind me to call mum", "add_reminder",
                                                 tags=[SETS_CLOCK_TAG])))

    def test_untagged_case_is_never_long_clock(self) -> None:
        self.assertFalse(sets_long_clock(TestCase("set an alarm for 11pm", "set_alarm")))


class ReminderTaskTests(unittest.TestCase):
    def test_task_text_is_extracted_from_reminder_prompts(self) -> None:
        cases = {
            "remind me to call the dentist Monday": "call the dentist",
            "remind me at 9am Monday to call the dentist": "call the dentist",
            "remind me to pick up dry cleaning tomorrow evening": "pick up dry cleaning",
            "remind me to buy milk at 5pm": "buy milk",
            "set a reminder to take out the bins": "take out the bins",
            "reminder to call mum next week": "call mum",
        }
        for message, task in cases.items():
            self.assertEqual(runners._reminder_task(message), task, message)

    def test_prompt_without_task_has_no_task(self) -> None:
        self.assertIsNone(runners._reminder_task("set an alarm for 11pm"))


class TeardownReminderTests(unittest.TestCase):
    def setUp(self) -> None:
        runners._clock_set_sent = False
        runners._alarm_routes_run = 0
        runners._reminder_tasks_run.clear()

    def tearDown(self) -> None:
        runners._reminder_tasks_run.clear()

    def test_reminder_cases_are_recorded_when_sent(self) -> None:
        with patch.object(runners, "set_real_call_case_allowed"):
            runners._begin_case(TestCase("remind me to buy milk at 5pm", "add_reminder",
                                         tags=["sets_clock"]), False)
        self.assertEqual(runners._reminder_tasks_run, ["buy milk"])

    def test_teardown_sends_one_removal_per_recorded_case(self) -> None:
        runners._reminder_tasks_run.extend(["buy milk", "buy milk", "take out the bins"])
        with patch.object(runners, "_teardown_send",
                          side_effect=lambda m, i: _adb_tool_complete("remove_from_list", "success")) as send:
            runners._clock_teardown()
        msgs = [c.args[0] for c in send.call_args_list]
        self.assertEqual(msgs, [
            "cancel all timers",
            "remove buy milk from my reminders",
            "remove buy milk from my reminders",
            "remove take out the bins from my reminders",
        ])

    def test_reminder_only_run_sends_removal_through_run_with_teardown(self) -> None:
        reminder = TestCase("remind me to buy milk at 5pm", "add_reminder", tags=["sets_clock"])

        def body(**_kwargs):
            with patch.object(runners, "set_real_call_case_allowed"):
                runners._begin_case(reminder, False)
            return 0

        with patch.object(runners, "_run_tests_body", side_effect=body), \
                patch.object(runners, "_teardown_send",
                             side_effect=lambda m, i: _adb_tool_complete(i, "success")) as send, \
                contextlib.redirect_stdout(io.StringIO()):
            runners.run_tests(dry_run=False)
        msgs = [c.args[0] for c in send.call_args_list]
        self.assertIn("remove buy milk from my reminders", msgs)

    def test_no_reminder_removal_when_no_reminder_ran(self) -> None:
        with patch.object(runners, "_teardown_send",
                          return_value=_adb_tool_complete("cancel_timer", "success")) as send:
            runners._clock_teardown()
        self.assertEqual([c.args[0] for c in send.call_args_list], ["cancel all timers"])

    def test_missing_reminder_result_warns_and_continues(self) -> None:
        runners._reminder_tasks_run.extend(["buy milk", "take out the bins"])
        replies = iter([
            _adb_tool_complete("cancel_timer", "success"),
            "NativeIntentHandler.handle: intent=remove_from_list",  # no result line
            _adb_tool_complete("remove_from_list", "direct_reply"),
        ])
        buf = io.StringIO()
        with patch.object(runners, "_teardown_send", side_effect=lambda m, i: next(replies)) as send, \
                contextlib.redirect_stdout(buf):
            runners._clock_teardown()
        self.assertEqual(send.call_count, 3)
        self.assertIn("reminder may remain", buf.getvalue())

    def test_run_with_teardown_resets_reminder_tasks(self) -> None:
        runners._reminder_tasks_run.append("stale task")
        with patch.object(runners, "_run_tests_body", return_value=0), \
                patch.object(runners, "_clock_teardown"):
            runners.run_tests(dry_run=True)
        self.assertEqual(runners._reminder_tasks_run, [])


if __name__ == "__main__":
    unittest.main()
