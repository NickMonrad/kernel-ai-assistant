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
}
