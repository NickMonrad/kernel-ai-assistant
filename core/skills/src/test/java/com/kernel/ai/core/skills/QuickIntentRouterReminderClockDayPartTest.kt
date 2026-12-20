package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import com.kernel.ai.core.skills.natives.resolveCalendarDate
import java.time.LocalDateTime
import java.time.ZoneId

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

    /** #2856: "quarter to <spoken hour> <day part> to <task>" reads the hour as its digit, and the task stays whole. */
    @Test
    fun `quarter to a spoken hour this arvo is 16 45 and the task is call mum exactly`() {
        val p = reminderParams("remind me at quarter to five this arvo to call mum")
        assertEquals("16:45", p["time"])
        assertEquals("call mum", p["item"])
    }

    @Test
    fun `quarter to a spoken hour reads the same with and without at, and with each day part`() {
        assertEquals("16:45", reminderParams("remind me quarter to five this arvo to ring Nan")["time"])
        assertEquals("4:45", reminderParams("remind me at quarter to five this morning to ring Nan")["time"])
        assertEquals("16:45", reminderParams("remind me at quarter to five this afternoon to call mum")["time"])
        assertEquals("19:45", reminderParams("remind me at quarter to eight this evening to call mum")["time"])
        assertEquals("call mum", reminderParams("remind me at quarter to eight this evening to call mum")["item"])
    }

    @Test
    fun `quarter to one this arvo is 12 45 not midnight`() {
        assertEquals("12:45", reminderParams("remind me at quarter to one this arvo to call mum")["time"])
        assertEquals("12:45", reminderParams("remind me at quarter to 1 this arvo to ring Nan")["time"])
    }

    @Test
    fun `a spoken hour and a digit hour read the same, and the task keeps its own case`() {
        assertEquals(
            reminderParams("remind me at quarter to 5 this arvo to call mum"),
            reminderParams("remind me at quarter to five this arvo to call mum"),
        )
        assertEquals("call Mum", reminderParams("remind me at quarter to five this arvo to call Mum")["item"])
    }

    @Test
    fun `half a spoken hour this arvo is half past the afternoon hour`() {
        assertEquals("17:30", reminderParams("remind me at half five this arvo to call mum")["time"])
        assertEquals("15:30", reminderParams("remind me at half three this arvo to call mum")["time"])
    }

    @Test
    fun `a spoken quarter to an hour the afternoon cannot place asks for the time`() {
        assertAsksForTime("remind me at quarter to nine this arvo to call mum")
    }

    /** The handler's date reader for a row's day, pinned to the same clock as the router (#2856 review). */
    private fun assertHandlerReadsDay(p: Map<String, String>) {
        val day = p["day"] ?: return
        val now = LocalDateTime.of(2026, 12, 20, 9, 0).atZone(ZoneId.systemDefault()).toInstant()
        assertNotNull(resolveCalendarDate(day, java.time.Clock.fixed(now, ZoneId.systemDefault())), "the handler cannot read day '$day'")
    }

    @Test
    fun `quarter to five this arvo sets no day and the handler has nothing to read`() {
        val p = reminderParams("remind me at quarter to five this arvo to call mum")
        assertNull(p["day"], "a day part is not a date: day was '${p["day"]}'")
        assertEquals("16:45", p["time"])
        assertEquals("call mum", p["item"])
        assertHandlerReadsDay(p)
    }

    @Test
    fun `a day part in front of the clock sets no day for any day part word`() {
        for (phrase in listOf(
            "remind me at quarter to five this morning to ring Nan",
            "remind me at quarter to five this afternoon to call mum",
            "remind me at quarter to eight this evening to call mum",
        )) {
            val p = reminderParams(phrase)
            // Only a real date may be the day: "today" (with the evening cue) is one, a day part word is not.
            assertFalse(p["day"]?.contains(Regex("morning|afternoon|evening|arvo")) == true, "day part leaked for '$phrase': '${p["day"]}'")
            assertHandlerReadsDay(p)
        }
    }

    @Test
    fun `tomorrow with a quarter to clock and a day part keeps tomorrow as the day`() {
        val p = reminderParams("remind me tomorrow at quarter to five this arvo to call mum")
        assertEquals("tomorrow", p["day"])
        assertEquals("16:45", p["time"])
        assertEquals("call mum", p["item"])
        assertHandlerReadsDay(p)
    }

    @Test
    fun `quarter to one this morning is 00 45 and quarter to one this arvo is 12 45 with full params`() {
        val morning = reminderParams("remind me at quarter to one this morning to ring Nan")
        assertEquals("0:45", morning["time"])
        assertNull(morning["day"])
        assertEquals("ring Nan", morning["item"])
        val arvo = reminderParams("remind me at quarter to one this arvo to call mum")
        assertEquals("12:45", arvo["time"])
        assertNull(arvo["day"])
    }

    @Test
    fun `quarter to 12 tonight is 23 45 and quarter to 9 tonight is 20 45`() {
        val midnight = reminderParams("remind me at quarter to 12 tonight to call mum")
        assertEquals("23:45", midnight["time"])
        assertEquals("call mum", midnight["item"])
        assertHandlerReadsDay(midnight)
        assertEquals("20:45", reminderParams("remind me at quarter to nine tonight to call mum")["time"])
    }

    @Test
    fun `a quarter to hour the day part cannot place asks, and the item is the task`() {
        assertAsksForTime("remind me at quarter to nine this arvo to call mum")
        assertAsksForTime("remind me at quarter to five this evening to call mum")
        val asked = result("remind me at quarter to nine this arvo to call mum") as QuickIntentRouter.RouteResult.NeedsSlot
        assertEquals("call mum", asked.intent.params["item"])
        assertNull(asked.intent.params["day"])
    }

    @Test
    fun `a clock command task asks its own time and keeps its task whole`() {
        val asked = result("remind me at quarter to five this arvo to cancel the timer") as QuickIntentRouter.RouteResult.NeedsSlot
        assertEquals("cancel the timer", asked.intent.params["item"])
        assertNull(asked.intent.params["day"])
        assertFalse(asked.intent.params.containsKey("time"))
    }

    @Test
    fun `half clocks keep their main readings with and without a day part`() {
        assertEquals("17:30", reminderParams("remind me at half five to call mum")["time"])
        assertEquals("13:30", reminderParams("remind me at half one to call mum")["time"])
        assertEquals("17:30", reminderParams("remind me tomorrow at half five to call mum")["time"])
        assertEquals("17:30", reminderParams("remind me at half five tonight to call mum")["time"])
        assertEquals("17:30", reminderParams("remind me at half five this arvo to call mum")["time"])
    }

    /** #2856 review round 2: the arvo band runs to quarter to 7 (18:45), digits and words alike. */
    @Test
    fun `quarter to seven this arvo is 18 45 by digit and by word, with full params`() {
        for (phrase in listOf(
            "remind me at quarter to seven this arvo to call mum",
            "remind me at quarter to 7 this arvo to call mum",
        )) {
            val p = reminderParams(phrase)
            assertEquals("18:45", p["time"], phrase)
            assertEquals("call mum", p["item"], phrase)
            assertNull(p["day"], phrase)
            assertNull(p["label"], phrase)
        }
    }

    /** #2856 review round 2: "next tuesday" is the day; it is not a label, and the handler reads it. */
    @Test
    fun `next tuesday at quarter to five this arvo keeps the day and sets no label`() {
        val p = reminderParams("remind me next Tuesday at quarter to five this arvo to call mum")
        assertEquals("next tuesday", p["day"])
        assertEquals("16:45", p["time"])
        assertEquals("call mum", p["item"])
        assertNull(p["label"], "a label leaked: ${p["label"]}")
        assertHandlerReadsDay(p)
    }

    /**
     * #2856 review round 3: a leading day the handler cannot read is never dropped, because dropping it booked today.
     * The route falls through to main, which does the same for these phrases.
     */
    @Test
    fun `a leading day the handler cannot read falls through and never books today at the clock`() {
        for (phrase in listOf(
            "remind me next week at quarter to five this arvo to call dad",
            "remind me in a fortnight at quarter to five this arvo to call mum",
            "remind me the day after tomorrow at quarter to five this arvo to call mum",
            "remind me on the 25th at quarter to five this arvo to call mum",
        )) {
            val r = result(phrase)
            assertTrue(r is QuickIntentRouter.RouteResult.FallThrough, "$phrase => $r")
        }
    }

    /** #2856 review round 3: the handler cannot read these days, so they must not be a day it resolves. */
    @Test
    fun `the days that do not resolve are not read by the handler`() {
        val clock = LocalDateTime.of(2026, 12, 20, 9, 0).atZone(ZoneId.systemDefault()).toInstant()
            .let { java.time.Clock.fixed(it, ZoneId.systemDefault()) }
        for (day in listOf("next week", "in a fortnight", "the day after tomorrow", "on the 25th")) {
            assertNull(resolveCalendarDate(day, clock), day)
        }
    }

    /** #2856 review round 3: a resolvable day still runs with its full params, and "the 25th" is the 25th. */
    @Test
    fun `the 25th at a clock time keeps the day with full params`() {
        val p = reminderParams("remind me on the 25th at 4:45pm to call mum")
        assertEquals("25th", p["day"])
        assertEquals("16:45", p["time"])
        assertEquals("call mum", p["item"])
        assertHandlerReadsDay(p)
    }

    /**
     * #2856 review round 4: a leading day cue the handler reads is the day, with full params. Main falls through on these
     * ("this weekend" and "on Christmas"), or asks with the day words in the item.
     */
    @Test
    fun `a leading day the handler reads becomes the day with full params`() {
        val cases = listOf(
            "remind me this weekend at quarter to five this arvo to call dad" to "this weekend",
            "remind me on Christmas at quarter to five this arvo to call dad" to "Christmas",
            "remind me next Weds at quarter to five this arvo to call dad" to "next Weds",
            "remind me next Thurs at quarter to five this arvo to call dad" to "next thurs",
            "remind me this Saturday at quarter to five this arvo to call dad" to "this saturday",
        )
        for ((phrase, day) in cases) {
            val p = reminderParams(phrase)
            assertEquals(day, p["day"], phrase)
            assertEquals("16:45", p["time"], phrase)
            assertEquals("call dad", p["item"], phrase)
            assertNull(p["label"], phrase)
            assertHandlerReadsDay(p)
        }
    }

    /** #2856 review round 4: a cue the handler cannot read ("on Boxing Day") falls through and is never dropped. */
    @Test
    fun `on Boxing Day falls through and never books today at the clock`() {
        val r = result("remind me on Boxing Day at quarter to five this arvo to call dad")
        assertTrue(r is QuickIntentRouter.RouteResult.FallThrough, "$r")
    }
}
