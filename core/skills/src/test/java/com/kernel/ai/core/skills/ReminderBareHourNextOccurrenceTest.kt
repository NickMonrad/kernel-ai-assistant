package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * #2615 owner rule (17 Dec): a reminder with a bare hour and no am/pm is the next occurrence of that hour that has not
 * passed. With no day that is today or tomorrow by the clock. A named future day is that day's morning occurrence.
 * Fixed clock: Friday 27 Nov 2026, so "friday" is the next Friday.
 */
class ReminderBareHourNextOccurrenceTest {

    private val date = LocalDate.of(2026, 11, 27)

    private fun routerAt(hour: Int): QuickIntentRouter =
        QuickIntentRouter(clock = { date.atTime(hour, 0) as LocalDateTime })

    private fun params(hour: Int, phrase: String): Map<String, String> {
        val result = routerAt(hour).route(phrase)
        return assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, "route('$phrase')")
            .intent.params
    }

    @ParameterizedTest(name = "no day, {0}:00 -> {1}")
    @CsvSource("8,09:00", "10,21:00", "22,09:00")
    fun `a bare hour with no day is the next occurrence from now`(hour: Int, time: String) {
        val p = params(hour, "remind me to call mum at 9")
        assertEquals(time, p["time"])
        assertEquals(null, p["day"])
    }

    @ParameterizedTest(name = "today, {0}:00 -> {1}")
    @CsvSource("8,09:00", "10,21:00", "22,09:00")
    fun `a bare hour with today is the same clock time as with no day`(hour: Int, time: String) {
        val p = params(hour, "remind me to call mum today at 9")
        assertEquals(time, p["time"])
        assertEquals("today", p["day"])
    }

    @ParameterizedTest(name = "tomorrow, {0}:00")
    @CsvSource("8", "10", "22")
    fun `a bare hour with tomorrow is the morning occurrence`(hour: Int) {
        val p = params(hour, "set a reminder for tomorrow at 9 to call mum")
        assertEquals("09:00", p["time"])
        assertEquals("tomorrow", p["day"])
    }

    @ParameterizedTest(name = "weekday, {0}:00")
    @CsvSource("8", "10", "22")
    fun `a bare hour with a weekday is the morning occurrence on that day`(hour: Int) {
        val p = params(hour, "remind me on friday at 9 to call mum")
        assertEquals("09:00", p["time"])
        assertEquals("friday", p["day"])
    }
}
