package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate

/**
 * #2863, #2869 round 1 review: a "remind me" turn with no "to" head is a reminder, never an alarm. A clock or day the router cannot
 * place asks the time or falls through. "to" forms keep their existing reads. The clock is Friday 2026-11-27 at 14:00.
 */
class QuickIntentRouterRemindNoToTest {

    private val router = QuickIntentRouter(
        intentContractRegistry = IntentContractRegistry(),
        clock = { LocalDate.of(2026, 11, 27).atTime(14, 0) },
    )

    private fun reminder(text: String): QuickIntentRouter.MatchedIntent {
        val result = router.route(text)
        val match = assertInstanceOf(RouteResult.RegexMatch::class.java, result, "route('$text')")
        assertEquals("add_reminder", match.intent.intentName, text)
        return match.intent
    }

    private fun askedTime(text: String, item: String?) {
        val result = router.route(text)
        val slot = assertInstanceOf(RouteResult.NeedsSlot::class.java, result, "route('$text')")
        assertEquals("add_reminder", slot.intent.intentName, text)
        assertEquals("time", slot.missingSlot.name, text)
        if (item != null) assertEquals(item, slot.intent.params["item"], text)
    }

    private fun fallsThrough(text: String) {
        val result = router.route(text)
        assertInstanceOf(RouteResult.FallThrough::class.java, result, "route('$text')")
    }

    private fun notAlarm(text: String) {
        val result = router.route(text)
        if (result is RouteResult.RegexMatch) assertNotEquals("set_alarm", result.intent.intentName, text)
        if (result is RouteResult.NeedsSlot) assertNotEquals("set_alarm", result.intent.intentName, text)
    }

    @Test
    fun `a clock with a task is a reminder with the task verbatim`() {
        assertEquals("call mum", reminder("remind me at 5 call mum").params["item"])
        assertEquals("17:00", reminder("remind me at 5 call mum").params["time"])
        assertEquals("16:45", reminder("remind me at 4:45pm call mum").params["time"])
        assertEquals("16:30", reminder("remind me at 4.30 call mum").params["time"])
        assertEquals("17:00", reminder("remind me at 5 o'clock call mum").params["time"])
        assertEquals("17:00", reminder("remind me at 5 this arvo call mum").params["time"])
        assertEquals("21:00", reminder("remind me at 9 at night call mum").params["time"])
        assertEquals("12:00", reminder("remind me at noon call mum").params["time"])
        assertEquals("the bins go out", reminder("remind me at 5 that the bins go out").params["item"])
        assertEquals("call mum and dad", reminder("remind me at 5 call mum and dad").params["item"])
        assertEquals("tell Sam the plan", reminder("remind me at 5 tell Sam the plan").params["item"])
    }

    @Test
    fun `a day before the clock is the day, and a day part is never the day`() {
        val tomorrow = reminder("remind me tomorrow at 6 call mum")
        assertEquals("tomorrow", tomorrow.params["day"])
        assertEquals("18:00", tomorrow.params["time"])
        assertEquals(null, reminder("remind me at 5 this arvo that the bins go out").params["day"])
    }

    @Test
    fun `a time and a task with a day, a date or a duration in between falls through`() {
        listOf(
            "remind me at 5 tomorrow call mum",
            "remind me at 5 on Friday call mum",
            "remind me at 5 next Monday call mum",
            "remind me at 5 this Friday call mum",
            "remind me at 5 in 2 days call mum",
            "remind me at 5 in a week call mum",
            "remind me at 5 next week call mum",
            "remind me at 5 next month call mum",
            "remind me at 5 the day after tomorrow call mum",
            "remind me at 5 every day call mum",
            "remind me at 5 every morning call mum",
            "remind me at 5 on the 20th call mum",
            "remind me at 5 20 December call mum",
            "remind me at 5 December 20 call mum",
            "remind me at 5 christmas day call mum",
            "remind me at 5 this weekend call mum",
            "remind me at 5 minutes call mum",
            "remind me at 5 hours call mum",
            "remind me at 5pm tomorrow call mum",
        ).forEach { fallsThrough(it) }
    }

    @Test
    fun `a correction or a second number after the clock falls through`() {
        listOf(
            "remind me at 5 actually 6 call mum",
            "remind me at 5 sorry 6 call mum",
            "remind me at 5 no 6 call mum",
            "remind me at 5 or 6 call mum",
            "remind me at 5 and 6 call mum",
            "remind me at 5 call mum at 6",
            "remind me at 5ish call mum",
            "remind me at 5 call mum and set a timer",
        ).forEach { fallsThrough(it) }
    }

    @Test
    fun `a full clock reads the whole clock, or asks when it cannot`() {
        assertEquals("16:45", reminder("remind me at 4:45 pm call mum").params["time"])
        askedTime("remind me at 10 30 call mum", "call mum")
        askedTime("remind me at 5 30 pm call mum", "call mum")
    }

    @Test
    fun `an afternoon hour of 9 or more with no placeable time asks`() {
        askedTime("remind me at 9 this arvo call mum", "call mum")
        askedTime("remind me at 10 arvo call mum", "call mum")
    }

    @Test
    fun `a clock or day the router cannot place falls through, never an alarm`() {
        listOf(
            "remind me at lunch call mum",
            "remind me at work call mum",
            "remind me at the shop buy milk",
            "remind me at 9 in the morning call mum",
            "remind me at 1645 call mum",
        ).forEach { notAlarm(it) }
        fallsThrough("remind me at lunch call mum")
        fallsThrough("remind me at 9 in the morning call mum")
    }

    @Test
    fun `a time alone asks for the task`() {
        listOf("remind me at 5", "remind me at 9am").forEach { text ->
            val slot = assertInstanceOf(RouteResult.NeedsSlot::class.java, router.route(text), text)
            assertEquals("add_reminder", slot.intent.intentName, text)
            assertEquals("item", slot.missingSlot.name, text)
        }
    }

    @Test
    fun `to forms keep their reads`() {
        assertEquals("17:30", reminder("remind me at half past five to call mum").params["time"])
        assertEquals("call mum", reminder("remind me at 5 to call mum").params["item"])
        assertEquals("call mum", reminder("remind me by 5 to call mum").params["item"])
        assertEquals("the meeting", reminder("remind me at 5 about the meeting").params["item"])
        assertEquals("call mum", reminder("remind me at 5 every day to call mum").params["item"])
        askedTime("remind me at five this arvo to call mum", "call mum")
        askedTime("remind me at nine this morning to call mum", "call mum")
    }

    @Test
    fun `an inner to stays in a digit-clock task (#2893)`() {
        assertEquals("go to the shops", reminder("remind me at 5 go to the shops").params["item"])
        assertEquals("call mum to say happy birthday", reminder("remind me at 5 call mum to say happy birthday").params["item"])
        assertEquals("walk to school", reminder("remind me tomorrow at 5 walk to school").params["item"])
        assertEquals("tell Sam to ring back", reminder("remind me at 5 tell Sam to ring back").params["item"])
        assertEquals("go to the bank", reminder("remind me tomorrow at 9 go to the bank").params["item"])
        assertEquals("17:00", reminder("remind me at 5 go to the shops").params["time"])
        assertEquals("go to the gym", reminder("remind me at 5 go to the gym").params["item"])
    }

    @Test
    fun `a bare spoken hour with an inner to keeps the old read (#2893)`() {
        askedTime("remind me at one point to call mum", "call mum")
        askedTime("remind me at one stage to call mum", "call mum")
    }

    @Test
    fun `an N to M clock is read as its clock (#2898)`() {
        val ten = reminder("remind me at ten to 5 go to the shops")
        assertEquals("go to the shops", ten.params["item"])
        assertEquals("16:50", ten.params["time"])
        assertEquals("16:50", reminder("remind me at ten to 5 call mum").params["time"])
        assertEquals("call mum", reminder("remind me at ten to 5 call mum").params["item"])
        assertEquals("tomorrow", reminder("remind me tomorrow at ten to 5 call mum").params["day"])
        assertEquals("16:50", reminder("remind me tomorrow at ten to 5 call mum").params["time"])
        assertEquals("walk the dog", reminder("remind me at 5 to 6 walk the dog").params["item"])
        assertEquals("17:55", reminder("remind me at 5 to 6 walk the dog").params["time"])
    }

    @Test
    fun `an N to M clock the router cannot place falls through (#2898)`() {
        fallsThrough("remind me at 7 to 8 walk the dog")
    }

    @Test
    fun `a spoken minute of an N to M clock is read whole (#2898 round 2)`() {
        assertEquals("15:35", reminder("remind me at twenty five to four call mum").params["time"])
        assertEquals("call mum", reminder("remind me at twenty five to four call mum").params["item"])
        assertEquals("15:35", reminder("remind me at twenty-five to four call mum").params["time"])
        assertEquals("16:45", reminder("remind me at quarter to 5 walk the dog").params["time"])
        assertEquals("walk the dog", reminder("remind me at quarter to 5 walk the dog").params["item"])
        assertEquals("16:45", reminder("remind me at quarter to five walk the dog").params["time"])
        fallsThrough("remind me at twenty to one walk the dog")
    }

    @Test
    fun `a day after the N to M clock is the day (#2898 round 2)`() {
        val friday = reminder("remind me on Friday at 5 to 6 walk the dog")
        assertEquals("17:55", friday.params["time"])
        assertEquals("friday", friday.params["day"])
        assertEquals("walk the dog", friday.params["item"])
        val tomorrow = reminder("remind me at 5 to 6 tomorrow walk the dog")
        assertEquals("tomorrow", tomorrow.params["day"])
        assertEquals("17:55", tomorrow.params["time"])
        assertEquals("walk the dog", tomorrow.params["item"])
        fallsThrough("remind me at 5 to 6 this arvo walk the dog")
    }

    @Test
    fun `a day after the N to M clock with a to-task is the day and the task (#2898 round 3)`() {
        val friday = reminder("remind me at 5 to 6 on Friday to call mum")
        assertEquals("call mum", friday.params["item"])
        assertEquals("17:55", friday.params["time"])
        assertEquals("friday", friday.params["day"])
        val tonight = reminder("remind me at 5 to 6 tonight to call mum")
        assertEquals("call mum", tonight.params["item"])
        assertEquals("17:55", tonight.params["time"])
        assertEquals("08:50", reminder("remind me at ten to 9 tomorrow to go to the doctor").params["time"])
        assertEquals("go to the doctor", reminder("remind me at ten to 9 tomorrow to go to the doctor").params["item"])
        assertEquals("16:45", reminder("remind me at quarter to 5 tomorrow to call mum").params["time"])
    }

    @Test
    fun `a plain clock with an inner to keeps its verb (#2893 round 3)`() {
        assertEquals("go to the gym", reminder("remind me at 5 pm go to the gym").params["item"])
        assertEquals("go to the gym", reminder("remind me at 5 this arvo go to the gym").params["item"])
    }
}
