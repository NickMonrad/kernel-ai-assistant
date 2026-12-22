package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.LocalDateTime

/**
 * #2736: an alarm takes no date, so an alarm phrase that names a day of the month never runs set_alarm. The turn falls
 * through (no regex match), and the time and label of the alarm are not read from the day words.
 *
 * #2737: a word clock in a dated reminder ("at seven on the twentieth") reads its time as the digit does ("at 7"), and
 * the day is kept. Each dated form is covered: on-date, date-first and at-on. Fixed clock: Fri 18 Dec 2026 21:30.
 */
class DatedAlarmWordClockRouterTest {

    private val friday2130 = LocalDateTime.of(2026, 12, 18, 21, 30)

    private val router = QuickIntentRouter(
        clock = { friday2130 },
        intentContractRegistry = IntentContractRegistry(),
    )

    private fun matched(phrase: String): QuickIntentRouter.RouteResult.RegexMatch {
        val result = router.route(phrase)
        return assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, "route('$phrase')")
    }

    private fun intentNameOf(result: QuickIntentRouter.RouteResult): String? = when (result) {
        is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
        is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
        else -> null
    }

    private fun isRegexSetAlarm(phrase: String): Boolean {
        val result = router.route(phrase)
        return result is QuickIntentRouter.RouteResult.RegexMatch && result.intent.intentName == "set_alarm"
    }

    @ParameterizedTest(name = "{0} does not run set_alarm")
    @CsvSource(
        "set an alarm for the 20th at 7",
        "set an alarm for 7 on the 20th",
        "set an alarm for the twentieth at 7",
        "set an alarm for 7 on the twentieth",
        "set an alarm for December 20 at 7",
        "set an alarm for 7 on the 20th of December",
        "create an alarm for the 20th at 7",
        "alarm for the 20th at 7",
        "wake me up at 7 on the 20th",
        "remind me at 7 on the 20th",
    )
    fun `an alarm phrase with a day of the month never runs set_alarm`(phrase: String) {
        assertFalse(isRegexSetAlarm(phrase), "route('$phrase') must not run set_alarm")
    }

    @Test
    fun `an alarm with a weekday or a relative day keeps its set_alarm route`() {
        assertEquals("set_alarm", intentNameOf(router.route("set an alarm for tomorrow at 7")))
        assertEquals("set_alarm", intentNameOf(router.route("set an alarm for Friday at 7")))
        assertEquals("set_alarm", intentNameOf(router.route("set an alarm for 7 tomorrow")))
    }

    @Test
    fun `a clock with am or pm is not a day of the month`() {
        assertEquals("7:00", matched("set an alarm for 7 am").intent.params["time"])
        assertEquals("10:00", matched("set an alarm for 10am").intent.params["time"])
    }

    @ParameterizedTest(name = "{0} -> time {1}")
    @CsvSource(
        "remind me to call the vet at seven on the twentieth,19:00",
        "remind me to call the vet at seven pm on the twentieth,19:00",
        "remind me to call the vet at half past seven on the twentieth,19:30",
        "remind me to call the vet at quarter past seven on the twentieth,19:15",
        "remind me to call the vet at twelve on the twentieth,12:00",
    )
    fun `at-on form reads a word clock as its digit`(phrase: String, time: String) {
        val p = matched(phrase).intent.params
        assertEquals("call the vet", p["item"])
        assertEquals("20th", p["day"])
        assertEquals(time, p["time"])
    }

    @ParameterizedTest(name = "{0} -> time {1}")
    @CsvSource(
        "remind me to call the vet on the twentieth at seven,19:00",
        "remind me to call the vet on the twentieth at half past seven,19:30",
        "remind me to call the vet on the twentieth at seven pm,19:00",
    )
    fun `on-date form reads a word clock as its digit`(phrase: String, time: String) {
        val p = matched(phrase).intent.params
        assertEquals("call the vet", p["item"])
        assertEquals("20th", p["day"])
        assertEquals(time, p["time"])
    }

    @ParameterizedTest(name = "{0} -> time {1}")
    @CsvSource(
        "remind me on the twentieth at seven to call the vet,19:00",
        "remind me at seven on the twentieth to call the vet,19:00",
        "remind me on the twentieth at half past seven to call the vet,19:30",
        "set a reminder for the twentieth at seven to call the vet,19:00",
    )
    fun `date-first form reads a word clock as its digit`(phrase: String, time: String) {
        val p = matched(phrase).intent.params
        assertEquals("call the vet", p["item"])
        assertEquals("20th", p["day"])
        assertEquals(time, p["time"])
    }

    @Test
    fun `a word clock reads the same params as its digit form`() {
        assertEquals(
            matched("remind me to call the vet at 7 on the twentieth").intent.params,
            matched("remind me to call the vet at seven on the twentieth").intent.params,
        )
    }

    @Test
    fun `a quarter to word clock reads the same as its digit form`() {
        assertEquals(
            matched("remind me to call the vet at quarter to 8 on the twentieth").intent.params["time"],
            matched("remind me to call the vet at quarter to eight on the twentieth").intent.params["time"],
        )
    }

    @Test
    fun `a word clock in a dated reminder leaves no label behind`() {
        val p = matched("remind me to call the vet at seven on the twentieth").intent.params
        assertFalse(p["item"].orEmpty().contains("seven"), "item was '${p["item"]}'")
        assertFalse(p["item"].orEmpty().contains("twentieth"), "item was '${p["item"]}'")
    }

    @ParameterizedTest(name = "{0} falls through, no save and no alarm")
    @CsvSource(
        "create an alarm for 7 on the 20th",
        "make an alarm for 7 on the twentieth",
        "alarm 7am the 20th",
        "set an alarm for 7 on 20 December",
        "set an alarm for 7 on the 20th please",
    )
    fun `a dated alarm falls through before any later pattern`(phrase: String) {
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, router.route(phrase), "route('$phrase')")
    }

    @ParameterizedTest(name = "{0} keeps set_alarm")
    @CsvSource(
        "wake me up at 6 for the first day of school",
        "set an alarm at 7 for the second time",
        "set an alarm at 6 for the 3 kids",
        "set an alarm at 7 so I can catch the 8",
        "set an alarm at 6 for the 7th inning",
        "set an alarm at 6 for the 2nd shift",
        "set an alarm for 7 30 train",
    )
    fun `an alarm with an ordinal word or a bare number is not a date`(phrase: String) {
        assertEquals("set_alarm", intentNameOf(router.route(phrase)), "route('$phrase')")
    }

    @ParameterizedTest(name = "{0} -> time {1}, day 3rd")
    @CsvSource(
        "remind me to call the vet at quarter to eight on the 3rd,19:45",
        "remind me to call the vet at quarter to 8 on the 3rd,19:45",
        "remind me to call the vet at ten to six on the 3rd,17:50",
        "remind me to call the vet at ten to 6 on the 3rd,17:50",
        "remind me to call the vet at ten to eight on the 3rd,19:50",
        "remind me to call the vet at quarter past seven on the 3rd,19:15",
        "remind me to call the vet at 7:45 on the 3rd,19:45",
        "remind me to call the vet at seven on the 3rd,19:00",
    )
    fun `every clock form in a dated reminder reads by one calendar rule and keeps the day`(phrase: String, time: String) {
        val p = matched(phrase).intent.params
        assertEquals("3rd", p["day"], "route('$phrase')")
        assertEquals(time, p["time"], "route('$phrase')")
    }

    @ParameterizedTest(name = "{0} keeps the day")
    @CsvSource(
        "remind me to call the vet at 5 on the 20th please,17:00",
        "remind me to call the vet on the 20th at seven thanks,19:00",
        "remind me to call the vet at seven on the 20th thank you,19:00",
    )
    fun `a trailing polite word does not drop the day or the time`(phrase: String, time: String) {
        val p = matched(phrase).intent.params
        assertEquals("20th", p["day"], "route('$phrase')")
        assertEquals(time, p["time"], "route('$phrase')")
    }

    @ParameterizedTest(name = "{0} falls through as a whole turn")
    @CsvSource(
        "set a timer for 5 minutes and set an alarm for 7 on the 20th",
        "set an alarm for 7 on the 20th and remind me to call mum",
        "set an alarm for 7 on the 20th then set a timer for 5 minutes",
    )
    fun `a turn with a dated alarm clause never runs only some clauses`(phrase: String) {
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, router.route(phrase), "route('$phrase')")
    }

    @ParameterizedTest(name = "{0} keeps set_alarm: the date is a reason, not the alarm's date")
    @CsvSource(
        "wake me up at 6am so I can call mum on the 20th",
        "set an alarm for 7am because the exam is on the 20th",
        "set an alarm for 6am for the trip on the 20th",
    )
    fun `a date in a reason clause is not the alarm date`(phrase: String) {
        assertEquals("set_alarm", intentNameOf(router.route(phrase)), "route('$phrase')")
    }

    @ParameterizedTest(name = "{0} -> time {1}, day 20th")
    @CsvSource(
        "remind me at 5 to pay the rent on the 20th,17:00",
        "remind me by 5 to pay the rent on the 20th,17:00",
        "remind me at 5 to call mum on the 20th please,17:00",
    )
    fun `a to-task reminder with a date after the task keeps the date`(phrase: String, time: String) {
        val p = matched(phrase).intent.params
        assertEquals("20th", p["day"], "route('$phrase')")
        assertEquals(time, p["time"], "route('$phrase')")
        assertFalse(p["item"].orEmpty().contains("20th"), "item was '${p["item"]}'")
    }

    @Test
    fun `remind me at 5 on the 20th that the bins go out is a dated reminder with the statement verbatim`() {
        val p = matched("remind me at 5 on the 20th that the bins go out").intent.params
        assertEquals("the bins go out", p["item"])
        assertEquals("20th", p["day"])
        assertEquals("17:00", p["time"])
    }

    @Test
    fun `add a reminder with a quarter to clock and a date is add_reminder on the date`() {
        val p = matched("add a reminder to call the vet at quarter to 8 on the 3rd").intent.params
        assertEquals("call the vet", p["item"])
        assertEquals("3rd", p["day"])
        assertEquals("19:45", p["time"])
    }

    @Test
    fun `a dotted clock keeps the date`() {
        val p = matched("remind me to call the vet at 7.30 on the 3rd").intent.params
        assertEquals("3rd", p["day"])
        assertEquals("19:30", p["time"])
    }

    @Test
    fun `half 5 reads 17 30 and keeps the date (#2999)`() {
        val result = router.route("remind me at half 5 on the 20th to call mum")
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals("17:30", match.intent.params["time"])
        assertEquals("20th", match.intent.params["day"])
        assertEquals("call mum", match.intent.params["item"])
    }
}
