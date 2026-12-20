package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.LocalDateTime

/**
 * #2698: a reminder's day and date reach the handler. "this <weekday>" keeps its word (so the handler reads a Thursday
 * as today on a Thursday), a dated phrase keeps its date ("on the 20th at 7", "on 3 January at 10", "christmas day"),
 * and the bare-hour rule (#2615) still gives the time. Fixed clocks, so every row is the same on any day.
 */
class ReminderDayDateRouterTest {

    /** Mon 21 Dec 2026 10:00. */
    private val monday10 = LocalDateTime.of(2026, 12, 21, 10, 0)
    /** Fri 18 Dec 2026 21:30. */
    private val friday2130 = LocalDateTime.of(2026, 12, 18, 21, 30)
    /** Fri 25 Dec 2026 10:00: a date earlier this month rolls to next month. */
    private val december25 = LocalDateTime.of(2026, 12, 25, 10, 0)
    /** Thu 31 Dec 2026 10:00: the last day of the month. */
    private val lastDay = LocalDateTime.of(2026, 12, 31, 10, 0)

    private fun params(now: LocalDateTime, phrase: String): Map<String, String> {
        val result = QuickIntentRouter(clock = { now }).route(phrase)
        return assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, "route('$phrase')")
            .intent.params
    }

    @Test
    fun `this friday at 3 on a Monday keeps this friday and reads 15 00`() {
        val p = params(monday10, "remind me this Friday at 3 to call mum")
        assertEquals("call mum", p["item"])
        assertEquals("this friday", p["day"])
        assertEquals("15:00", p["time"])
    }

    @Test
    fun `this thursday at 9 on a Thursday keeps this thursday for the handler, which reads it as today`() {
        val thursday10 = LocalDateTime.of(2026, 12, 17, 10, 0)
        val p = params(thursday10, "remind me this thursday at 9 to call mum")
        assertEquals("call mum", p["item"])
        assertEquals("this thursday", p["day"])
        assertEquals("09:00", p["time"])
    }

    @Test
    fun `this weekday is not absorbed into the task`() {
        assertEquals("ring Aroha", params(friday2130, "remind me to ring Aroha this Friday at 4")["item"])
        assertEquals("this friday", params(friday2130, "remind me to ring Aroha this Friday at 4")["day"])
        assertEquals("call mum", params(monday10, "could you remind me to call mum this friday at 4")["item"])
        assertEquals("call the dentist", params(monday10, "remind me to call the dentist this monday at 10")["item"])
    }

    @Test
    fun `today at 9 on a Friday at 21 30 keeps today, so the handler asks rather than moving it`() {
        val p = params(friday2130, "remind me today at 9 to take the bins out")
        assertEquals("today", p["day"])
        assertEquals("09:00", p["time"])
    }

    @Test
    fun `on the 20th at 7 keeps its date and reads the bare hour as pm`() {
        val p = params(december25, "remind me on the 20th at 7 to pay rent")
        assertEquals("pay rent", p["item"])
        assertEquals("20th", p["day"])
        assertEquals("19:00", p["time"])
    }

    @ParameterizedTest(name = "{0} -> item={1}, day={2}, time={3}")
    @CsvSource(
        "remind me to pay rent on the 20th at 7,pay rent,20th,19:00",
        "remind me to ring mum on the 20 at 7,ring mum,20th,19:00",
        "remind me to wash the car on the 2nd at 9 am,wash the car,2nd,9:00",
        "remind me to pay the power on 3 January at 10,pay the power,3rd January,10:00",
        "remind me on 3 January at 10 to pay the power,pay the power,3rd January,10:00",
        "remind me next Tuesday the 5th at 8 to renew the car rego,renew the car rego,5th,08:00",
        "please remind me on christmas day at 7 to buy a tree,buy a tree,Christmas,19:00",
    )
    fun `a dated phrase keeps its date in every word order`(phrase: String, item: String, day: String, time: String) {
        val p = params(december25, phrase)
        assertEquals(item, p["item"])
        assertEquals(day, p["day"])
        assertEquals(time, p["time"])
    }

    @Test
    fun `set a reminder for the 3rd of January at 10 with a task keeps the date`() {
        val p = params(monday10, "set a reminder for the 3rd of January at 10 to pay the power")
        assertEquals("pay the power", p["item"])
        assertEquals("3rd of January", p["day"])
        assertEquals("10:00", p["time"])
    }

    @Test
    fun `set a reminder for a date with no task asks for the item and keeps the date`() {
        val result = QuickIntentRouter(clock = { monday10 })
            .route("set a reminder for the 3rd of January at 10")
        val needs = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result)
        assertEquals("add_reminder", needs.intent.intentName)
        assertEquals("item", needs.missingSlot.name)
        assertEquals("3rd of January", needs.intent.params["day"])
        assertEquals("10:00", needs.intent.params["time"])
    }

    @Test
    fun `tomorrow at 2 is still 14 00 and still a reminder, never an alarm`() {
        val result = QuickIntentRouter(clock = { monday10 }).route("remind me tomorrow at 2")
        val intent = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result).intent
        assertEquals("add_reminder", intent.intentName)
        assertEquals("14:00", intent.params["time"])
        assertEquals("tomorrow", intent.params["day"])
    }

    @ParameterizedTest(name = "{0} stays as it was")
    @CsvSource(
        "remind me about the 20 dollars",
        "remind me to pay 20 dollars",
    )
    fun `a number that is not a date is not read as one`(phrase: String) {
        val result = QuickIntentRouter(clock = { monday10 }).route(phrase)
        val needs = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result)
        assertEquals("time", needs.missingSlot.name)
        assertEquals(null, needs.intent.params["day"])
    }

    @Test
    fun `a dated phrase on the last day of the month is still read as that date`() {
        val p = params(lastDay, "remind me to pay rent on the 2nd at 9")
        assertEquals("2nd", p["day"])
        assertEquals("09:00", p["time"])
    }

    @Test
    fun `this monday at 9 with no task asks what to remind, not a silent day`() {
        val result = QuickIntentRouter(clock = { monday10 }).route("remind me this Monday at 9")
        val slot = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result)
        assertEquals("add_reminder", slot.intent.intentName)
        assertEquals("item", slot.missingSlot.name)
    }

    @Test
    fun `remind me in 10 minutes still gives the relative time`() {
        val p = params(monday10, "remind me in 10 minutes to check the oven")
        assertEquals("10:10", p["time"])
    }

    @Test
    fun `set an alarm for 6 still asks morning or evening`() {
        val result = QuickIntentRouter(clock = { monday10 }).route("set an alarm for 6")
        val needs = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result)
        assertEquals("set_alarm", needs.intent.intentName)
        assertEquals("time_of_day", needs.missingSlot.name)
    }

    // ── #2698 review round 2 ─────────────────────────────────────────────────

    private fun conflictOf(now: LocalDateTime, phrase: String): String? =
        params(now, phrase)["day_conflict"]

    @Test
    fun `next wednesday the 5th on a Monday, where the 5th is a Tuesday, asks and names both days`() {
        assertEquals(
            "The 5th is a Tuesday. Did you mean Tuesday the 5th, or Wednesday the 6th?",
            conflictOf(monday10, "remind me next Wednesday the 5th at 8 to renew the car rego"),
        )
    }

    @Test
    fun `on monday the 5th asks, because the 5th is a Tuesday`() {
        assertEquals(
            "The 5th is a Tuesday. Did you mean Tuesday the 5th, or Monday the 4th?",
            conflictOf(monday10, "remind me on monday the 5th at 8 to call mum"),
        )
    }

    @Test
    fun `friday the 9th asks, because the 9th is a Saturday`() {
        assertEquals(
            "The 9th is a Saturday. Did you mean Saturday the 9th, or Friday the 8th?",
            conflictOf(monday10, "remind me to renew the rego on friday the 9th at 8"),
        )
    }

    @Test
    fun `a weekday that agrees with its date saves as before, with no question`() {
        val p = params(monday10, "remind me on tuesday the 5th at 8 to call mum")
        assertEquals(null, p["day_conflict"])
        assertEquals("5th", p["day"])
        assertEquals("call mum", p["item"])
        assertEquals("08:00", p["time"])
    }

    @ParameterizedTest(name = "{0} keeps its date")
    @CsvSource(
        "remind me to call mum at 7 on the 20th,call mum,20th,19:00",
        "remind me at 7 on the 20th to pay rent,pay rent,20th,19:00",
        "remind me to pay rent at 7 on christmas day,pay rent,Christmas,19:00",
        "remind me to pay rent 3 january at 10,pay rent,3rd January,10:00",
        "remind me to pay rent the 20th at 7,pay rent,20th,19:00",
    )
    fun `a date that is not introduced by on, or comes after the time, keeps its date`(
        phrase: String,
        item: String,
        day: String,
        time: String,
    ) {
        val p = params(monday10, phrase)
        assertEquals(item, p["item"])
        assertEquals(day, p["day"])
        assertEquals(time, p["time"])
        assertEquals(null, p["day_conflict"])
    }

    @Test
    fun `a compound request with a dated reminder and an alarm still asks for the reminder time`() {
        val result = QuickIntentRouter(clock = { monday10 })
            .route("remind me to call mum on the 20th at 7 and set an alarm for 6")
        val needs = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result)
        assertEquals("add_reminder", needs.intent.intentName)
        assertEquals("time", needs.missingSlot.name)
    }

    @Test
    fun `on the 20th at noon reads 12 00`() {
        assertEquals("12:00", params(monday10, "remind me to pay rent on the 20th at noon")["time"])
    }

    @Test
    fun `on the 20th at 9 tomorrow is two days, so it asks`() {
        assertEquals(
            "You named two days, the 20th and tomorrow. Which day did you mean?",
            conflictOf(monday10, "remind me to pay rent on the 20th at 9 tomorrow"),
        )
    }

    @ParameterizedTest(name = "unreadable date {0} is passed on for the handler to ask")
    @CsvSource(
        "remind me to pay rent on the 32nd at 9,32nd",
        "remind me to pay rent on 31 April at 9,31st April",
        "remind me to pay rent on 29th of February at 9,29th of February",
    )
    fun `an unreadable date is kept so the handler asks, and is not dropped`(phrase: String, day: String) {
        assertEquals(day, params(monday10, phrase)["day"])
    }

    @Test
    fun `an unreadable month name keeps its date for the handler to ask`() {
        assertEquals("Sept 3rd", params(monday10, "remind me to pay rent on sept 3 at 9")["day"])
    }

    /** Sun 1 Feb 2026 10:00: "friday the 13th" is a real Friday here (13 Feb 2026). */
    private val feb1 = LocalDateTime.of(2026, 2, 1, 10, 0)
    /** Mon 21 Dec 2026 10:00 is used for the rest. */

    @Test
    fun `dated on the 20th at 7 with an alarm task keeps the task as the item (not set_alarm)`() {
        val p = params(monday10, "remind me on the 20th at 7 to set an alarm for 6")
        assertEquals("set an alarm for 6", p["item"])
        assertEquals("20th", p["day"])
        assertEquals("19:00", p["time"])
    }

    @Test
    fun `dated with the date after an alarm task keeps the task as the item (not set_alarm)`() {
        val p = params(monday10, "remind me to set an alarm for 6 on the 20th at 7")
        assertEquals("set an alarm for 6", p["item"])
        assertEquals("20th", p["day"])
        assertEquals("19:00", p["time"])
    }

    @Test
    fun `dated on the 20th at 7 with a compound tail keeps the whole tail as the item`() {
        val p = params(monday10, "remind me on the 20th at 7 to call mum and set an alarm for 6")
        assertEquals("call mum and set an alarm for 6", p["item"])
        assertEquals("20th", p["day"])
        assertEquals("19:00", p["time"])
    }

    @Test
    fun `dated at 7 on the 20th with a compound tail keeps the whole tail as the item`() {
        val p = params(monday10, "remind me at 7 on the 20th to call mum and set an alarm for 6")
        assertEquals("call mum and set an alarm for 6", p["item"])
        assertEquals("20th", p["day"])
        assertEquals("19:00", p["time"])
    }

    @Test
    fun `friday the 13th of february in 2027 is a Saturday, so it asks and names the month`() {
        assertEquals(
            "The 13th of February is a Saturday. Did you mean Saturday the 13th of February, or Friday the 12th of February?",
            conflictOf(monday10, "remind me to pay rent on friday the 13th of february at 9"),
        )
    }

    @Test
    fun `friday the 13th of february said in February 2026 agrees and saves`() {
        val p = params(feb1, "remind me to pay rent on friday the 13th of february at 9")
        assertEquals("pay rent", p["item"])
        assertEquals("13th of February", p["day"])
        assertEquals(null, p["day_conflict"])
    }

    @Test
    fun `tuesday the 29th of february is a Tuesday in 2028, so it saves without asking`() {
        val p = params(monday10, "remind me to pay rent on tuesday the 29th of february at 9")
        assertEquals("pay rent", p["item"])
        assertEquals("29th of February", p["day"])
        assertEquals(null, p["day_conflict"])
    }

    @Test
    fun `friday the 13th with no month is kept as the day when it is a real Friday`() {
        val p = params(feb1, "remind me to pay rent on friday the 13th at 9")
        assertEquals("pay rent", p["item"])
        assertEquals("13th", p["day"])
        assertEquals(null, p["day_conflict"])
    }

    @Test
    fun `loosening guards keep plain numbers in the task`() {
        assertEquals("pay 20 dollars", params(monday10, "remind me to pay 20 dollars at 5")["item"])
        assertEquals("meet in room 20", params(monday10, "remind me to meet in room 20 at 5")["item"])
        assertEquals("check channel 5", params(monday10, "remind me to check channel 5 at 6")["item"])
        assertEquals("make 3 pies", params(monday10, "remind me to make 3 pies at 5")["item"])
        assertEquals("watch the 2nd half", params(monday10, "remind me to watch the 2nd half at 7")["item"])
    }
}
