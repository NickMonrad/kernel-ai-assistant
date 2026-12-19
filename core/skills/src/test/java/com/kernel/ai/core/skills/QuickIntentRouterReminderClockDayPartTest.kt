package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

/**
 * #2824: a reminder time reads the alarm's clock idioms, "arvo" and the 12 to 6 afternoon window. A reminder hour the
 * afternoon cannot place asks for the time and never runs.
 */
class QuickIntentRouterReminderClockDayPartTest {

    private val router = QuickIntentRouter(
        intentContractRegistry = IntentContractRegistry(),
        clock = { LocalDateTime.of(2026, 12, 20, 9, 0) },
    )

    private fun result(input: String): QuickIntentRouter.RouteResult = router.route(input)

    private fun reminderParams(input: String): Map<String, String> {
        val r = result(input)
        assertEquals(
            QuickIntentRouter.RouteResult.RegexMatch::class,
            r::class,
            "expected a run for '$input', got $r",
        )
        return (r as QuickIntentRouter.RouteResult.RegexMatch).intent.params
    }

    /** The reminder asks for its time: a time slot, and no reminder runs. */
    private fun assertAsksForTime(input: String) {
        val r = result(input)
        assertEquals(
            QuickIntentRouter.RouteResult.NeedsSlot::class,
            r::class,
            "expected a time question for '$input', got $r",
        )
        val needs = r as QuickIntentRouter.RouteResult.NeedsSlot
        assertEquals("add_reminder", needs.intent.intentName)
        assertEquals("time", needs.missingSlot.name)
        assertFalse(needs.intent.params.containsKey("time"), "no time may be set for '$input'")
    }

    @Test
    fun `half 3 this arvo is 15 30 and the half does not leak into the item or a label`() {
        val p = reminderParams("remind me at half 3 this arvo to call mum")
        assertEquals("15:30", p["time"])
        assertEquals("call mum", p["item"])
        assertFalse(p.containsKey("label"), "label leaked: ${p["label"]}")
    }

    @Test
    fun `quarter to 5 this arvo is 16 45 with its item intact`() {
        val p = reminderParams("remind me at quarter to 5 this arvo to call mum")
        assertEquals("16:45", p["time"])
        assertEquals("call mum", p["item"])
    }

    @Test
    fun `a bare arvo with an hour the afternoon places is the afternoon`() {
        assertEquals("15:00", reminderParams("remind me at 3 arvo to call mum")["time"])
        assertEquals("18:00", reminderParams("remind me at 6 arvo to call mum")["time"])
    }

    @Test
    fun `a bare arvo hour outside the window asks for the time and never runs`() {
        assertAsksForTime("remind me at 10 arvo to call mum")
        assertAsksForTime("remind me at 7 arvo to call mum")
        assertAsksForTime("remind me at 9 this arvo to call mum")
        assertAsksForTime("remind me at quarter to 9 this arvo to call mum")
    }

    @Test
    fun `an afternoon hour outside the window asks when the reminder names a day`() {
        assertAsksForTime("remind me tomorrow at 10 arvo to call mum")
        assertEquals("15:30", reminderParams("remind me tomorrow at half 3 this arvo to call mum")["time"])
    }

    @Test
    fun `the same reading applies to a time said after the task`() {
        assertAsksForTime("remind me to call mum at 10 arvo")
    }

    @Test
    fun `an alarm with arvo reads the same afternoon window`() {
        val alarm = result("set an alarm at 3 arvo")
        assertEquals("15:00", (alarm as QuickIntentRouter.RouteResult.RegexMatch).intent.params["time"])
        assertEquals(
            QuickIntentRouter.RouteResult.NeedsSlot::class,
            result("set an alarm for 10 arvo")::class,
        )
    }
}
