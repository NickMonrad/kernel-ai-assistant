package com.kernel.ai.core.skills.natives

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Date replies to the create_calendar_event date slot (#2453), read by [resolveCalendarDateReply] on a fixed clock.
 * Times are mid-afternoon in Auckland, so the local day is the day in the test name.
 */
class CalendarDateRepliesTest {

    private fun onDay(date: String): Clock = Clock.fixed(Instant.parse("${date}T01:00:00Z"), ZoneId.of("Pacific/Auckland"))

    /** Friday 11 December 2026: the day most replies are read on. */
    private val friday = onDay("2026-12-11")

    private fun assertResolves(expected: String, reply: String, clock: Clock = friday) {
        assertEquals(LocalDate.parse(expected), resolveCalendarDateReply(reply, clock), "reply \"$reply\"")
    }

    @Test
    fun `tonight is today`() {
        assertResolves("2026-12-11", "tonight")
    }

    @Test
    fun `the 5th is the next 5th, rolling to next month once this month's has passed`() {
        assertResolves("2027-01-05", "the 5th")
    }

    @Test
    fun `the 15th is this month when it has not yet passed`() {
        assertResolves("2026-12-15", "the 15th")
    }

    @Test
    fun `the 5th is today when today is the 5th`() {
        assertResolves("2026-12-05", "the 5th", onDay("2026-12-05"))
    }

    @Test
    fun `the 31st skips months that are too short for it`() {
        // 11 December to 31 December is still this month; on 1 February the 31st is March.
        assertResolves("2026-12-31", "the 31st")
        assertResolves("2027-03-31", "the 31st", onDay("2027-02-01"))
    }

    @Test
    fun `Tues and Tue are the next Tuesday, like the full name`() {
        assertResolves("2026-12-15", "Tues")
        assertResolves("2026-12-15", "Tue")
        assertResolves("2026-12-15", "Tuesday")
    }

    @Test
    fun `Weds, Thur and Thurs are the next such weekday`() {
        assertResolves("2026-12-16", "Weds")
        assertResolves("2026-12-17", "Thur")
        assertResolves("2026-12-17", "Thurs")
    }

    @Test
    fun `this weekend is the coming Saturday`() {
        assertResolves("2026-12-12", "this weekend")
    }

    @Test
    fun `this weekend is today on a Saturday or a Sunday`() {
        assertResolves("2026-12-12", "this weekend", onDay("2026-12-12"))
        assertResolves("2026-12-13", "this weekend", onDay("2026-12-13"))
    }

    @Test
    fun `Christmas is 25 December this year before the 25th`() {
        assertResolves("2026-12-25", "Christmas")
    }

    @Test
    fun `Christmas after the 25th is next year`() {
        assertResolves("2027-12-25", "Christmas", onDay("2026-12-26"))
    }

    @Test
    fun `25 slash 12 is 25 December this year before the 25th`() {
        assertResolves("2026-12-25", "25/12")
    }

    @Test
    fun `25 slash 12 after the 25th rolls to next year`() {
        assertResolves("2027-12-25", "25/12", onDay("2026-12-26"))
    }

    @Test
    fun `a day and month that does not exist resolves to nothing`() {
        assertNull(resolveCalendarDateReply("31/2", friday))
        assertNull(resolveCalendarDateReply("12/25", friday))
    }

    @Test
    fun `a bare number without an ordinal suffix is not a date`() {
        assertNull(resolveCalendarDateReply("5", friday))
    }

    @Test
    fun `a named day and month after it has passed this year is next year`() {
        val afterChristmas = onDay("2026-12-26")
        assertResolves("2027-12-25", "25 December", afterChristmas)
        assertResolves("2027-12-25", "25 Dec", afterChristmas)
        assertResolves("2027-12-25", "December 25", afterChristmas)
    }

    @Test
    fun `a named day and month still to come this year is this year`() {
        assertResolves("2026-12-25", "25 December")
        assertResolves("2026-12-25", "December 25")
    }

    @Test
    fun `5 January on 11 December is next year`() {
        assertResolves("2027-01-05", "5 January")
        assertResolves("2027-01-05", "5th of January")
    }

    @Test
    fun `replies already accepted still resolve`() {
        assertResolves("2026-12-12", "tomorrow")
        assertResolves("2026-12-18", "next friday")
        assertResolves("2026-12-25", "2026-12-25")
        assertResolves("2026-12-13", "Sunday at 3:00 p.m.")
    }
}
