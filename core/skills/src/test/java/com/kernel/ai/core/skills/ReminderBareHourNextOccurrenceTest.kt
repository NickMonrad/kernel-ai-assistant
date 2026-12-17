package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * #2615 owner rules (17 Dec). A reminder with a bare hour and no am/pm reads by the calendar's rule: 1 to 7 is pm,
 * 8 to 11 is am, 12 is noon. With no day, a time that has already passed moves to tomorrow. A named day uses the same
 * rule, and never moves. An explicit am or pm always wins. Fixed clock: Friday 27 Nov 2026, so "friday" is the next Friday.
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

    @ParameterizedTest(name = "no day, {0}:00 -> {1} {2}")
    @CsvSource("8,09:00,", "10,09:00,tomorrow", "22,09:00,tomorrow")
    fun `a bare hour with no day is the calendar time, moved to tomorrow once it has passed`(
        hour: Int,
        time: String,
        day: String?,
    ) {
        val p = params(hour, "remind me to call mum at 9")
        assertEquals(time, p["time"])
        assertEquals(day, p["day"])
    }

    @Test
    fun `at 4 said at 5 pm is 16 00 tomorrow, not 04 00`() {
        val p = params(17, "remind me to feed the cat at 4")
        assertEquals("16:00", p["time"])
        assertEquals("tomorrow", p["day"])
    }

    @Test
    fun `at 4 said at 10 am is 16 00 today`() {
        val p = params(10, "remind me to feed the cat at 4")
        assertEquals("16:00", p["time"])
        assertEquals(null, p["day"])
    }

    @ParameterizedTest(name = "tomorrow at {0} -> {1}")
    @CsvSource("2,14:00", "9,09:00", "12,12:00", "7,19:00", "11,11:00", "8,08:00")
    fun `a bare hour with tomorrow follows the calendar rule`(hour: Int, time: String) {
        val p = params(10, "remind me tomorrow at $hour to call mum")
        assertEquals(time, p["time"])
        assertEquals("tomorrow", p["day"])
    }

    @Test
    fun `an explicit am or pm on tomorrow always wins`() {
        assertEquals("2:00", params(10, "remind me tomorrow at 2am to call mum")["time"])
        assertEquals("14:00", params(10, "remind me tomorrow at 2pm to call mum")["time"])
    }

    @ParameterizedTest(name = "weekday at {0} -> {1}")
    @CsvSource("9,09:00", "2,14:00")
    fun `a bare hour with a weekday follows the calendar rule`(hour: Int, time: String) {
        val p = params(10, "remind me on friday at $hour to call mum")
        assertEquals(time, p["time"])
        assertEquals("friday", p["day"])
    }

    @Test
    fun `quarter to 1 tomorrow is 12 45 tomorrow`() {
        val p = params(10, "remind me tomorrow at quarter to 1 to call mum")
        assertEquals("12:45", p["time"])
        assertEquals("tomorrow", p["day"])
    }
}
