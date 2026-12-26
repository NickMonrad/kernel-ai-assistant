package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDateTime

/**
 * #2229: a bare hour in a set_alarm request asks "Morning or evening?"; an explicit clock, a day part, an evening
 * cue, or a wake phrase sets the time directly. Reminder phrasing keeps its existing routing (#2142).
 */
class QuickIntentRouterAlarmBareHourTest {

    private val router = QuickIntentRouter(clock = { LocalDateTime.of(2026, 11, 27, 9, 0) })

    private fun asked(input: String): QuickIntentRouter.RouteResult.NeedsSlot {
        val result = router.route(input)
        assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result, "Expected ask for '$input', got $result")
        val needs = result as QuickIntentRouter.RouteResult.NeedsSlot
        assertEquals("set_alarm", needs.intent.intentName, "Wrong intent for '$input'")
        assertEquals(TIME_OF_DAY_SLOT, needs.missingSlot.name, "Wrong missing slot for '$input'")
        return needs
    }

    /** #2863: a "remind me" turn is a reminder, asking its item when the task is absent; its time params are kept. */
    private fun reminderParams(input: String): Map<String, String> {
        val intent = when (val result = router.route(input)) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent
            else -> throw AssertionError("Expected a reminder for '$input', got $result")
        }
        assertEquals("add_reminder", intent.intentName, "Wrong intent for '$input'")
        return intent.params
    }

    private fun direct(input: String): Map<String, String> {
        val result = router.route(input)
        assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, "Expected direct set for '$input', got $result")
        val matched = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("set_alarm", matched.intentName, "Wrong intent for '$input'")
        return matched.params
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "set an alarm for 7",
            "set an alarm for 7 o'clock",
            "set an alarm for seven",
            "set an alarm for 7:30",
            "set an alarm for half past 7",
        ],
    )
    fun `bare hour asks morning or evening`(input: String) {
        val needs = asked(input)
        assertEquals("Morning or evening?", needs.missingSlot.promptTemplate)
        assertNull(needs.intent.params["time"], "Bare hour must not set a time for '$input'")
    }

    @Test
    fun `bare 12 asks midday or midnight`() {
        val needs = asked("set an alarm for 12")
        assertEquals("Midday or midnight?", needs.missingSlot.promptTemplate)
        assertNull(needs.intent.params["time"])
    }

    @Test
    fun `bare hour with a tomorrow day keeps the day while asking`() {
        val needs = asked("set an alarm for tomorrow at 6")
        assertEquals("tomorrow", needs.intent.params["day"])
    }

    @Test
    fun `quarter to one asks with the spoken hour kept`() {
        val needs = asked("set an alarm for quarter to 1")
        assertEquals("quarter to 1", needs.intent.params["bare_spoken"])
    }

    @Test
    fun `evening cue sets the pm time directly`() {
        assertEquals("19:00", direct("set an alarm for 7 tonight")["time"])
        assertEquals("19:00", direct("set an alarm for tonight at 7")["time"])
    }

    @Test
    fun `tomorrow night is an evening day part, not a label`() {
        val params = direct("set an alarm for 9 tomorrow night")
        assertEquals("21:00", params["time"])
        assertEquals("tomorrow", params["day"])
    }

    @Test
    fun `small evening hour under tonight asks whether it is the night`() {
        val needs = asked("set an alarm for tonight at 2")
        assertEquals("tonight", needs.intent.params["day"])
    }

    @Test
    fun `explicit meridiem sets directly`() {
        assertEquals("7:00", direct("set an alarm for 7am")["time"])
        assertEquals("19:00", direct("set an alarm for 7pm")["time"])
    }

    @Test
    fun `day part sets directly`() {
        assertEquals("7:00", direct("set an alarm for 7 in the morning")["time"])
        assertEquals("19:00", direct("set an alarm for 7 in the evening")["time"])
        assertEquals("7:00", direct("set an alarm for tomorrow morning at 7")["time"])
    }

    @Test
    fun `24 hour and leading zero forms set directly`() {
        assertEquals("19:00", direct("set an alarm for 19:00")["time"])
        assertEquals("7:00", direct("set an alarm for 0700")["time"])
    }

    @Test
    fun `spoken 24 hour forms set directly`() {
        assertEquals("19:30", direct("set an alarm for nineteen thirty")["time"])
        assertEquals("23:00", direct("set an alarm for twenty three hundred")["time"])
        assertEquals("7:00", direct("set an alarm for oh seven hundred")["time"])
        assertEquals("7:00", direct("set an alarm for seven hundred hours")["time"])
    }

    @Test
    fun `wake phrases set the morning time directly`() {
        assertEquals("6:30", direct("wake me up at 6:30")["time"])
        assertEquals("7:00", direct("wake me at 7")["time"])
        assertEquals("6:00", direct("wake me up tomorrow at 6")["time"])
    }

    @Test
    fun `wake phrase with an evening cue sets the pm time`() {
        assertEquals("23:00", direct("wake me at 11 tonight")["time"])
    }

    @Test
    fun `remind me phrasing reads a bare hour by the calendar rule`() {
        assertEquals("19:00", reminderParams("remind me at 7")["time"])
        assertEquals("09:00", reminderParams("remind me tomorrow at 9")["time"])
        assertEquals("tomorrow", reminderParams("remind me tomorrow at 9")["day"])
    }

    @Test
    fun `remind me with an evening cue reads the pm time`() {
        assertEquals("19:00", reminderParams("remind me at 7 tonight")["time"])
        assertEquals("19:00", reminderParams("remind me tonight at 7")["time"])
    }
}
