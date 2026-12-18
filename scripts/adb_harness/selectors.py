"""
ADB Skill Harness — selector helpers for composable test filtering.

Provides ``_select_tests()`` used by both ``--dry-run`` and real execution,
and ``annotate_phases()`` that applies phase-level metadata defaults.
"""

from __future__ import annotations

import re
from dataclasses import field

from adb_harness.models import TestCase


def _parse_arg_list(val: str | None) -> list[str] | None:
    """Parse a comma-separated CLI argument into a list, or return None."""
    if val is None:
        return None
    return [v.strip() for v in val.split(",") if v.strip()]


PLACES_CALL_TAG = "places_call"
SETS_CLOCK_TAG = "sets_clock"
SETS_CALENDAR_TAG = "sets_calendar"
# A timer at or under this many seconds is short enough to run by default: it expires
# during the run and the teardown cancels it.
SHORT_TIMER_MAX_SECONDS = 10

_DURATION_IN_MESSAGE = re.compile(r"(\d+)\s*(seconds?|secs?|minutes?|mins?|hours?|hrs?)\b", re.IGNORECASE)
_UNIT_SECONDS = {"s": 1, "m": 60, "h": 3600}  # keyed by the unit's first letter
_SLOT_DURATION = re.compile(r"^\s*(\d+)\s*seconds?\s*$", re.IGNORECASE)


def places_real_call(tc: TestCase) -> bool:
    """True if running *tc* on a device would dial a real phone call."""
    return tc.expect_intent == "make_call" or PLACES_CALL_TAG in tc.tags


def _short_timer(tc: TestCase) -> bool:
    """True if *tc* sets a timer of at most SHORT_TIMER_MAX_SECONDS, from its message or slot replies."""
    if tc.expect_intent != "set_timer":
        return False
    replies = tc.effective_slot_replies
    if replies is not None:
        durations = [_SLOT_DURATION.match(r) for r in replies]
        return bool(durations) and all(m and int(m.group(1)) <= SHORT_TIMER_MAX_SECONDS for m in durations)
    m = _DURATION_IN_MESSAGE.search(tc.message)
    if m is None:
        return False
    seconds = int(m.group(1)) * _UNIT_SECONDS[m.group(2)[0].lower()]
    return seconds <= SHORT_TIMER_MAX_SECONDS


def sets_long_clock(tc: TestCase) -> bool:
    """True if *tc* creates an alarm or reminder, or a timer longer than SHORT_TIMER_MAX_SECONDS.

    These are excluded unless --allow-long-clock is passed: the run may not cancel them.
    """
    return SETS_CLOCK_TAG in tc.tags and not _short_timer(tc)


def sets_calendar(tc: TestCase) -> bool:
    """True if *tc* creates a calendar event (CalendarEventStore writes it; the teardown never removes it).

    These are excluded unless --allow-calendar is passed.
    """
    return SETS_CALENDAR_TAG in tc.tags


def _select_tests(
    phases: list[tuple[str, list[TestCase]]],
    phase_filter: list[str] | None = None,
    categories: list[str] | None = None,
    tags: list[str] | None = None,
    exclude_tags: list[str] | None = None,
    case_ids: list[str] | None = None,
    allow_real_calls: bool = False,
    allow_long_clock: bool = False,
    allow_calendar: bool = False,
) -> list[tuple[int, int, TestCase]]:
    """Filter *phases* by name and metadata selectors.

    Returns a list of ``(phase_idx, case_idx, test_case)`` tuples matching
    all active filters (logical AND across filter groups).

    Cases that would place a real call are dropped unless *allow_real_calls*
    is True; each dropped case is reported and counted as skipped, not failed.
    Cases that set a long timer, an alarm or a reminder are dropped unless
    *allow_long_clock* is True. Cases that create a calendar event are dropped unless
    *allow_calendar* is True.
    """
    phase_names = [name for name, _ in phases]
    result: list[tuple[int, int, TestCase]] = []
    skipped_calls = 0
    skipped_clock = 0
    skipped_calendar = 0

    for phase_idx, (phase_name, cases) in enumerate(phases):
        if phase_filter is not None and phase_name not in phase_filter:
            continue
        for case_idx, tc in enumerate(cases):
            if categories is not None and tc.category not in categories:
                continue
            if tags is not None and not any(t in tc.tags for t in tags):
                continue
            if exclude_tags is not None and any(t in tc.tags for t in exclude_tags):
                continue
            if case_ids is not None and tc.id not in case_ids:
                continue
            if not allow_real_calls and places_real_call(tc):
                print(f"  skipped: places a real call — {tc.id}: \"{tc.message}\"")
                skipped_calls += 1
                continue
            if not allow_long_clock and sets_long_clock(tc):
                skipped_clock += 1
                continue
            if not allow_calendar and sets_calendar(tc):
                skipped_calendar += 1
                continue
            result.append((phase_idx, case_idx, tc))

    if skipped_calls:
        print(f"  skipped {skipped_calls} case(s) that place a real call "
              f"(pass --allow-real-calls to include them; never on owner or test phones)")
        print()
    if skipped_clock:
        print(f"  skipped {skipped_clock} case(s) that set an alarm, a reminder or a timer over "
              f"{SHORT_TIMER_MAX_SECONDS} s (pass --allow-long-clock to include them; "
              f"the run may not cancel them)")
        print()
    if skipped_calendar:
        print(f"  skipped {skipped_calendar} case(s) that create a calendar event "
              f"(pass --allow-calendar to include them; the run does not delete the events it creates)")
        print()
    return result


def annotate_phases(phases: list[tuple[str, list[TestCase]]]) -> None:
    """Apply default category/tag metadata to test cases based on phase and intent.

    Individual TestCase declarations can still override any field — this
    catches the common case so 200+ hand-edits aren't needed.
    """
    _PHASE_DEFAULTS: dict[str, dict | None] = {
        "alarm_timer": {"tags": ["deterministic_core"]},
        "weather": {"tags": ["deterministic_core"]},
        "media": None,
        "lists": {"tags": ["deterministic_core"]},
        "smart_home": {"tags": ["deterministic_core"]},
        "memory": {"tags": ["deterministic_core"]},
        "navigation": None,
        "system": None,
        "misc": None,
        "slot_fill": {"category": "slot_fill", "tags": ["slot_fill"]},
        "orchestrator_recovery": {"category": "recovery", "tags": ["orchestrator_recovery"]},
        "false_positives": {"category": "false_positive", "tags": ["false_positive", "safe_smoke", "s21_usb_safe", "s23u_tcp_safe"]},
    }
    _INTENT_OVERRIDES: dict[str, dict] = {
        "pause_media":    {"category": "fixture", "tags": ["fixture_required", "media_context"]},
        "stop_media":     {"category": "fixture", "tags": ["fixture_required", "media_context"]},
        "next_track":     {"category": "fixture", "tags": ["fixture_required", "media_context"]},
        "previous_track": {"category": "fixture", "tags": ["fixture_required", "media_context"]},
        "podcast_skip_forward": {"category": "fixture", "tags": ["fixture_required", "media_context"]},
        "podcast_skip_back":    {"category": "fixture", "tags": ["fixture_required", "media_context"]},
        "podcast_speed":        {"category": "fixture", "tags": ["fixture_required", "media_context"]},
        "set_volume":     {"category": "device_state", "tags": ["device_state"]},
        "toggle_wifi":    {"category": "device_state", "tags": ["device_state", "destructive"]},
        "toggle_hotspot": {"category": "device_state", "tags": ["device_state", "destructive"]},
        "toggle_airplane_mode": {"category": "device_state", "tags": ["device_state", "destructive"]},
        "toggle_dnd_on":  {"category": "device_state", "tags": ["device_state"]},
        "toggle_dnd_off": {"category": "device_state", "tags": ["device_state"]},
        "set_brightness": {"category": "device_state", "tags": ["device_state"]},
        "toggle_flashlight_on":  {"category": "device_state", "tags": ["device_state"]},
        "toggle_flashlight_off": {"category": "device_state", "tags": ["device_state"]},
        "get_weather": {"category": "fixture", "tags": ["fixture_required", "location_context"]},
        "find_nearby": {"category": "fixture", "tags": ["fixture_required", "location_context"], "fixture": "location:nearby_or_gps_required"},
        "navigate_to": {"category": "fixture", "tags": ["fixture_required", "location_context"], "fixture": "location:maps_or_gps_required"},
    }

    for phase_name, phase_cases in phases:
        defaults = _PHASE_DEFAULTS.get(phase_name)
        for tc in phase_cases:
            intent_ov = _INTENT_OVERRIDES.get(tc.expect_intent) or {}
            if defaults:
                for key, val in defaults.items():
                    current = getattr(tc, key, None)
                    if key == "tags" and (current == [] or not current):
                        setattr(tc, key, val)
                    elif key == "category" and (current == "deterministic" or current is None):
                        setattr(tc, key, val)
                    elif current is None:
                        setattr(tc, key, val)
            if intent_ov:
                for key, val in intent_ov.items():
                    if key == "tags":
                        existing = list(tc.tags)
                        for t in val:
                            if t not in existing:
                                existing.append(t)
                        setattr(tc, key, existing)
                    else:
                        setattr(tc, key, val)
