#!/usr/bin/env python3
"""Calendar-event safety for the ADB harness.

Every case that creates a calendar event carries the ``sets_calendar`` tag. Without
``--allow-calendar`` the run skips those cases, because the teardown does not delete the
events they create. Run with ``python3 -m unittest scripts/tests/test_calendar_safety.py``.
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
from adb_harness.models import TestCase  # noqa: E402
from adb_harness.selectors import SETS_CALENDAR_TAG, _select_tests, sets_calendar  # noqa: E402

CALENDAR_INTENT = "create_calendar_event"
MISC_CALENDAR_CASES = [
    "create a meeting for tomorrow at 2pm",
    "schedule a dentist appointment Friday at 10",
    "book a dentist appointment for next Thursday at 2pm",
    "add a meeting to my calendar for Friday at 3pm",
]
ORCHESTRATOR_CALENDAR_CASES = [
    "__orchtest:create_calendar_event:schedule a dentist visit next Thursday at 2pm",
    "__orchtest:create_calendar_event:schedule a meeting",
    "__orchtest:create_calendar_event:book a meetup at noon tomorrow",
    "__orchtest:create_calendar_event:set up a morning huddle for 9am Monday",
]
EXPECTED_TAGGED = len(MISC_CALENDAR_CASES) + len(ORCHESTRATOR_CALENDAR_CASES)


def _all_cases() -> list[TestCase]:
    return [tc for _, cases in PHASES for tc in cases]


def _selected(**kwargs) -> list[TestCase]:
    with contextlib.redirect_stdout(io.StringIO()):
        return [tc for _, _, tc in _select_tests(PHASES, **kwargs)]


class SetsCalendarTagTests(unittest.TestCase):
    def test_every_calendar_creating_case_is_tagged(self) -> None:
        for tc in _all_cases():
            if tc.expect_intent == CALENDAR_INTENT or tc.message in ORCHESTRATOR_CALENDAR_CASES:
                self.assertIn(SETS_CALENDAR_TAG, tc.tags, tc.message)

    def test_tagged_cases_are_the_known_calendar_creators(self) -> None:
        tagged = [tc.message for tc in _all_cases() if SETS_CALENDAR_TAG in tc.tags]
        self.assertEqual(len(tagged), EXPECTED_TAGGED)
        for message in MISC_CALENDAR_CASES + ORCHESTRATOR_CALENDAR_CASES:
            self.assertIn(message, tagged)

    def test_orchestrator_cases_keep_their_phase_tag(self) -> None:
        for tc in _all_cases():
            if tc.message in ORCHESTRATOR_CALENDAR_CASES:
                self.assertIn("orchestrator_recovery", tc.tags, tc.message)

    def test_non_calendar_cases_are_not_tagged(self) -> None:
        for tc in _all_cases():
            if tc.expect_intent in {"send_email", "send_sms", "get_weather"}:
                self.assertNotIn(SETS_CALENDAR_TAG, tc.tags, tc.message)

    def test_sets_calendar_reads_only_the_tag(self) -> None:
        self.assertTrue(sets_calendar(TestCase("book a meeting", CALENDAR_INTENT, tags=[SETS_CALENDAR_TAG])))
        self.assertFalse(sets_calendar(TestCase("book a meeting", CALENDAR_INTENT)))


class DefaultExclusionTests(unittest.TestCase):
    def test_calendar_cases_excluded_by_default(self) -> None:
        selected = {tc.message for tc in _selected()}
        for message in MISC_CALENDAR_CASES + ORCHESTRATOR_CALENDAR_CASES:
            self.assertNotIn(message, selected)

    def test_no_selected_case_creates_calendar_event_by_default(self) -> None:
        self.assertFalse([tc.message for tc in _selected() if sets_calendar(tc)])

    def test_tag_filter_cannot_reintroduce_calendar_cases(self) -> None:
        for tags in ([SETS_CALENDAR_TAG], ["orchestrator_recovery"], ["misc"], ["deterministic_core"]):
            self.assertFalse([tc for tc in _selected(tags=tags) if sets_calendar(tc)], tags)

    def test_case_id_filter_cannot_reintroduce_calendar_cases(self) -> None:
        self.assertFalse(_selected(case_ids=["create_a_meeting_for_tomorrow_at_2pm"]))

    def test_skipped_calendar_cases_are_reported(self) -> None:
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            _select_tests(PHASES, case_ids=["create_a_meeting_for_tomorrow_at_2pm"])
        self.assertIn("create a calendar event", buf.getvalue())
        self.assertIn("--allow-calendar", buf.getvalue())


class OptInTests(unittest.TestCase):
    def test_calendar_cases_included_with_flag(self) -> None:
        selected = {tc.message for tc in _selected(allow_calendar=True)}
        for message in MISC_CALENDAR_CASES + ORCHESTRATOR_CALENDAR_CASES:
            self.assertIn(message, selected)

    def test_flag_adds_only_calendar_cases(self) -> None:
        plain = {tc.message for tc in _selected()}
        opted = {tc.message for tc in _selected(allow_calendar=True)}
        self.assertTrue(plain <= opted)
        self.assertEqual(opted - plain, {tc.message for tc in _all_cases() if sets_calendar(tc)} - plain)

    def test_calendar_flag_does_not_enable_long_clock_cases(self) -> None:
        selected = _selected(allow_calendar=True)
        self.assertFalse([tc for tc in selected if tc.expect_intent == "make_call"])


if __name__ == "__main__":
    unittest.main()
