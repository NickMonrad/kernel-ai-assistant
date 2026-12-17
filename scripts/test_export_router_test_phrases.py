#!/usr/bin/env python3
"""Fixture tests for the assertion parsing in export_router_test_phrases.py (#2647 L4). No pytest needed.

    python3 scripts/test_export_router_test_phrases.py

Each fixture is a small Kotlin test body. The checks cover NeedsSlot assertions, lenient helpers and `when` blocks
(`intent_or_slot`), `assertFalse` (which asserts the opposite), and per-variable attribution across several route()
calls in one method.
"""

import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import export_router_test_phrases as exp  # noqa: E402

LENIENT_HELPER_FILE = """
class NoteTest {
    private fun intentOf(r: RouteResult): String? = when (r) {
        is RouteResult.RegexMatch -> r.intent.intentName
        is RouteResult.NeedsSlot -> r.intent.intentName
        else -> null
    }
}
"""

STRICT_HELPER_FILE = """
class CalendarTest {
    private fun intentOf(r: RouteResult): String? = when (r) {
        is RouteResult.RegexMatch -> r.intent.intentName
        else -> null
    }
}
"""


def expectation(body, helpers=frozenset()):
    return exp.build_expectation(exp.read_body_assertions(body, helpers)).to_dict()


def test_needs_slot_cast_is_a_slot():
    body = """
        val bareAlarm = morning.route("set an alarm for eleven")
        val needsSlot = bareAlarm as QuickIntentRouter.RouteResult.NeedsSlot
        assertEquals("set_alarm", needsSlot.intent.intentName)
        assertEquals("11:00", needsSlot.intent.params["bare_time"])
    """
    assert expectation(body)["route"] == "slot", expectation(body)


def test_assert_true_is_needs_slot_is_recognised():
    body = """
        val result = router.route("set an alarm")
        assertTrue(result is QuickIntentRouter.RouteResult.NeedsSlot)
        assertEquals("set_alarm", (result as QuickIntentRouter.RouteResult.NeedsSlot).intent.intentName)
    """
    assert expectation(body)["route"] == "slot"


def test_lenient_helper_gives_intent_or_slot():
    lenient = exp.lenient_helper_names(LENIENT_HELPER_FILE)
    assert "intentOf" in lenient, lenient
    assert exp.lenient_helper_names(STRICT_HELPER_FILE) == set()
    body = 'assertEquals("create_note", intentOf(router.route("make a note that buy milk")))'
    assert expectation(body, lenient) == {"route": "intent_or_slot", "intent": "create_note"}


def test_strict_helper_stays_intent():
    lenient = exp.lenient_helper_names(STRICT_HELPER_FILE)
    body = 'assertEquals("set_timer", intentOf(router.route("set a timer for 5 minutes")))'
    assert expectation(body, lenient) == {"route": "intent", "intent": "set_timer"}


def test_lenient_when_variable_gives_intent_or_slot():
    body = """
        val result = router.route("make a note that buy milk")
        val intentName = when (result) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
            else -> null
        }
        assertEquals("create_note", intentName)
    """
    assert expectation(body)["route"] == "intent_or_slot"


def test_assert_false_is_not_a_fall_through():
    body = 'assertFalse(router.route("turn off Mate") is QuickIntentRouter.RouteResult.FallThrough)'
    assert "fallthrough" not in exp.read_body_assertions(body).kinds
    assert expectation(body) == {"route": None}


def test_per_variable_attribution_keeps_each_call_to_its_own_assertions():
    body = """
        val bareAlarm = morning.route("set an alarm for eleven")
        val needsSlot = bareAlarm as QuickIntentRouter.RouteResult.NeedsSlot
        assertEquals("set_alarm", needsSlot.intent.intentName)
        assertEquals("11:00", needsSlot.intent.params["bare_time"])
        val alarm = morning.route("wake me at eleven")
        assertEquals("set_alarm", (alarm as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName)
        assertEquals("11:00", (alarm as QuickIntentRouter.RouteResult.RegexMatch).intent.params["time"])
    """
    calls = exp.route_call_phrases(body)
    assert [phrase for phrase, _ in calls] == ["set an alarm for eleven", "wake me at eleven"], calls
    segments = dict(exp.attributed_segments(body, calls))
    first = exp.build_expectation(exp.read_body_assertions(segments["set an alarm for eleven"]))
    second = exp.build_expectation(exp.read_body_assertions(segments["wake me at eleven"]))
    assert first.route == "slot" and first.slots == {"bare_time": "11:00"}, first.to_dict()
    assert second.route == "intent" and second.slots == {"time": "11:00"}, second.to_dict()
    assert "needsSlot" not in segments["wake me at eleven"]


def main():
    tests = [v for k, v in sorted(globals().items()) if k.startswith("test_") and callable(v)]
    for test in tests:
        test()
        print(f"ok {test.__name__}")
    print(f"{len(tests)} export fixture tests passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
