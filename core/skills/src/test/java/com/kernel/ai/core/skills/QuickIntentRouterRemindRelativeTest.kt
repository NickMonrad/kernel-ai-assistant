package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * #2694 (ADR 0023 frame 5): a remind with a relative time. "remind me in 10 minutes to X" is a reminder at now plus the
 * duration, with X kept as the item and never run. "later" and a bare "in 5" have no time, so the reminder asks when.
 * "remind me in 10 minutes" with no task asks what. The router is pinned to 2026-11-27 09:00 unless a test says otherwise.
 */
class QuickIntentRouterRemindRelativeTest {

    private val day = LocalDate.of(2026, 11, 27)

    private fun routerAt(hour: Int, minute: Int = 0): QuickIntentRouter =
        QuickIntentRouter(clock = { day.atTime(hour, minute) as LocalDateTime })

    private val router = routerAt(9)

    private fun reminder(router: QuickIntentRouter, text: String): QuickIntentRouter.MatchedIntent {
        val result = router.route(text)
        return assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, "route('$text')").intent
            .also { assertEquals("add_reminder", it.intentName, "route('$text')") }
    }

    private fun asksFor(router: QuickIntentRouter, text: String, slot: String): QuickIntentRouter.RouteResult.NeedsSlot {
        val result = router.route(text)
        val needsSlot = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result, "route('$text')")
        assertEquals("add_reminder", needsSlot.intent.intentName, "route('$text')")
        assertEquals(slot, needsSlot.missingSlot.name, "route('$text')")
        return needsSlot
    }

    private fun routedIntent(router: QuickIntentRouter, input: String): String? =
        when (val result = router.route(input)) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.ClassifierMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
            else -> null
        }

    @Test
    fun `remind me in 10 minutes keeps the task and sets the time to now plus ten`() {
        val intent = reminder(router, "remind me in 10 minutes to check the oven")
        assertEquals("check the oven", intent.params["item"])
        assertEquals("9:10", intent.params["time"])
        assertFalse("day" in intent.params)
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" -> reminder for {1} keeping \"{2}\"")
    @ValueSource(
        strings = [
            "in 20 minutes remind me to move the car|9:20|move the car",
            "remind me in an hour to call dad|10:00|call dad",
            "remind us in half an hour to leave|9:30|leave",
            "could you remind me in 10 minutes to call mum|9:10|call mum",
            "please remind me in 10 minutes to call mum|9:10|call mum",
            "REMIND ME IN 10 MINUTES TO CALL MUM|9:10|CALL MUM",
            "remind me in 2 hours to take the bins out|11:00|take the bins out",
            "remind me in 10 minutes to cancel the alarm|9:10|cancel the alarm",
            "remind me in 10 minutes to set an alarm for 7|9:10|set an alarm for 7",
            "remind me in 10 minutes to set a timer for 5 minutes|9:10|set a timer for 5 minutes",
            "remind me in 10 minutes to ring Aroha on 021 555 1234|9:10|ring Aroha on 021 555 1234",
            "remind me in 10 minutes to text Aroha that I'm running late|9:10|text Aroha that I'm running late",
            "remind me in 10 minutes to ring Hemi and Kahu|9:10|ring Hemi and Kahu",
        ],
    )
    fun relativeRemindersKeepTheTask(row: String) {
        val (input, time, item) = row.split("|")
        val intent = reminder(router, input)
        assertEquals(time, intent.params["time"], input)
        assertEquals(item, intent.params["item"], input)
    }

    @Test
    fun `a relative reminder across midnight is tomorrow`() {
        val late = routerAt(23, 55)
        val intent = reminder(late, "remind me in 10 minutes to lock the back door")
        assertEquals("0:05", intent.params["time"])
        assertEquals("tomorrow", intent.params["day"])
    }

    @Test
    fun `a relative reminder before seven keeps the am reading`() {
        // 06:55 plus 10 minutes is 07:05, not the 7 pm the bare-hour rule would give.
        val early = routerAt(6, 55)
        val intent = reminder(early, "remind me in 10 minutes to feed the cat")
        assertEquals("7:05", intent.params["time"])
    }

    @Test
    fun `later asks when and keeps the task`() {
        val asked = asksFor(router, "remind me later to email the school", "time")
        assertEquals("email the school", asked.intent.params["item"])
    }

    @Test
    fun `a bare number of minutes with no unit asks when`() {
        val asked = asksFor(router, "remind me in 5 to take the washing out", "time")
        assertEquals("take the washing out", asked.intent.params["item"])
    }

    @Test
    fun `remind me in 10 minutes with no task asks what`() {
        val asked = asksFor(router, "remind me in 10 minutes", "item")
        assertFalse("item" in asked.intent.params)
        assertEquals("9:10", asked.intent.params["time"])
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" keeps its alarm or timer intent")
    @ValueSource(strings = ["set a timer for 10 minutes", "timer 10 minutes", "in 10 minutes"])
    fun `timers and a bare in-ten-minutes are not reminders`(input: String) {
        val routed = routedIntent(router, input)
        assertFalse(routed == "add_reminder", "\"$input\" routed to add_reminder")
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" never runs its task")
    @ValueSource(
        strings = [
            "if Sarah calls, remind me in 10 minutes to cancel the alarm",
            "remind me in 10 minutes to cancel the alarm for 7 tomorrow morning",
            "remind me in 10 minutes to stop the timer at 5pm",
        ],
    )
    fun `a relative reminder never runs an alarm or timer command from its task`(input: String) {
        val routed = routedIntent(router, input)
        assertFalse(routed in setOf("cancel_alarm", "cancel_timer", "cancel_timer_named", "set_alarm", "set_timer"), "\"$input\" routed to $routed")
    }

    @Test
    fun `cancel the reminder is not a new reminder`() {
        assertFalse(routedIntent(router, "cancel the reminder") == "add_reminder")
    }
}
