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

    private fun assertReadsAt(date: String, time: String?, reply: String, clock: Clock = friday) {
        assertEquals(CalendarDateReply(LocalDate.parse(date), time), readCalendarDateReply(reply, clock), "reply \"$reply\"")
    }

    @Test
    fun `Tues at 3pm is the next Tuesday at 15_00`() {
        assertReadsAt("2026-12-15", "15:00", "Tues at 3pm")
    }

    @Test
    fun `tonight at 7 is today at 19_00, a bare hour after tonight is evening`() {
        assertReadsAt("2026-12-11", "19:00", "tonight at 7")
    }

    @Test
    fun `tonight 7pm is today at 19_00`() {
        assertReadsAt("2026-12-11", "19:00", "tonight 7pm")
    }

    @Test
    fun `tonight at 3 is asked for the time, not guessed (#2510)`() {
        assertNull(readCalendarDateReply("tonight at 3", friday))
    }

    @Test
    fun `Christmas at 3pm is 25 December at 15_00`() {
        assertReadsAt("2026-12-25", "15:00", "Christmas at 3pm")
    }

    @Test
    fun `the 5th at 3pm is the next 5th at 15_00`() {
        assertReadsAt("2027-01-05", "15:00", "the 5th at 3pm")
    }

    @Test
    fun `25 slash 12 at 3pm is 25 December at 15_00`() {
        assertReadsAt("2026-12-25", "15:00", "25/12 at 3pm")
    }

    @Test
    fun `this weekend at 10am is the coming Saturday at 10_00`() {
        assertReadsAt("2026-12-12", "10:00", "this weekend at 10am")
    }

    @Test
    fun `a year after a date is not read as a time`() {
        assertReadsAt("2027-12-25", null, "Christmas 2027")
    }

    @Test
    fun `long forms with a time and bare forms still resolve`() {
        assertResolves("2026-12-15", "Tuesday at 3pm")
        assertResolves("2026-12-25", "25 December at 3pm")
        assertResolves("2026-12-11", "tonight")
        assertResolves("2026-12-15", "Tues")
        assertResolves("2026-12-25", "Christmas")
        assertResolves("2027-01-05", "the 5th")
        assertResolves("2026-12-25", "25/12")
        assertResolves("2026-12-12", "this weekend")
        assertReadsAt("2026-12-15", null, "Tuesday")
    }

    @Test
    fun `tonight at 12 is not guessed between noon and midnight`() {
        assertNull(readCalendarDateReply("tonight at 12", friday))
    }

    @Test
    fun `tonight at noon and tonight at midnight are not guessed`() {
        assertNull(readCalendarDateReply("tonight at noon", friday))
        assertNull(readCalendarDateReply("tonight at midnight", friday))
    }

    @Test
    fun `Christmas at noon is 25 December at 12_00`() {
        assertReadsAt("2026-12-25", "12:00", "Christmas at noon")
    }

    @Test
    fun `Christmas at midnight is the start of 25 December`() {
        assertReadsAt("2026-12-25", "00:00", "Christmas at midnight")
    }

    @Test
    fun `a bare hour without a cue is pm from 1 to 7 on a calendar event (#2479)`() {
        assertReadsAt("2027-01-05", "15:00", "the 5th at 3")
    }

    @Test
    fun `tonight at 12 is not guessed when a word after it contains am or pm`() {
        assertNull(readCalendarDateReply("tonight at 12 with sam", friday))
        assertNull(readCalendarDateReply("tonight at 12 for the game", friday))
    }

    @Test
    fun `tonight at 7 with words after the hour is still 19_00`() {
        assertReadsAt("2026-12-11", "19:00", "tonight at 7 for the game")
    }

    @Test
    fun `tonight at 12am is not guessed, like midnight`() {
        assertNull(readCalendarDateReply("tonight at 12am", friday))
    }

    @Test
    fun `trailing sentence punctuation is ignored`() {
        assertReadsAt("2026-12-25", "00:00", "Christmas at midnight.")
        assertReadsAt("2026-12-25", "12:00", "Christmas at noon!")
        assertReadsAt("2026-12-25", "15:00", "25/12 at 3pm?")
        assertReadsAt("2026-12-15", "15:00", "Tues at 3pm,")
    }

    // #2478: an explicit year is kept. Two digits are a year from 24 up, or with an apostrophe; below that they are an hour.

    @Test
    fun `Dec 25 2027 keeps the year`() {
        assertResolves("2027-12-25", "Dec 25 2027")
    }

    @Test
    fun `25 Dec 27 is a year, not an hour, and keeps the year`() {
        assertResolves("2027-12-25", "25 Dec 27")
    }

    @Test
    fun `an apostrophe marks a two digit year`() {
        assertResolves("2027-12-25", "25 Dec '27")
    }

    @Test
    fun `a four digit year after a named month is kept`() {
        assertResolves("2027-12-25", "25 December 2027")
    }

    @Test
    fun `an explicit past year is refused, so the slot asks again`() {
        assertNull(resolveCalendarDateReply("Dec 25 2025", friday))
        assertNull(resolveCalendarDateReply("25 Dec 2025", friday))
        assertNull(resolveCalendarDateReply("Christmas 2025", friday))
        assertNull(resolveCalendarDateReply("2025-12-25", friday))
        assertNull(readCalendarDateReply("Dec 25 2025 at 3pm", friday))
    }

    @Test
    fun `29 Feb 27 is refused, not moved to 28 February`() {
        assertNull(resolveCalendarDateReply("29 Feb 27", friday))
        assertNull(resolveCalendarDateReply("29 Feb 2027", friday))
    }

    @Test
    fun `a two digit 24 or 25 is a past year, refused like 2024 or 2025, and 99 is neither a year nor an hour`() {
        assertNull(resolveCalendarDateReply("Dec 25 24", friday))
        assertNull(resolveCalendarDateReply("Dec 25 25", friday))
        assertResolves("2026-12-25", "Dec 25 26")
        assertResolves("2030-06-05", "June 5 30")
        assertResolves("2027-06-05", "June 5 99")
    }

    @Test
    fun `June 5 3 and 5 June 10 are 5 June in the next year, their hours are read by the slot extractor`() {
        assertResolves("2027-06-05", "June 5 3")
        assertResolves("2027-06-05", "5 June 10")
    }

    @Test
    fun `a bare hour after a date is not read as a year`() {
        assertResolves("2026-12-25", "25 Dec 10")
        assertResolves("2026-12-25", "Dec 25 23")
    }

    @Test
    fun `already working date forms are unchanged`() {
        assertResolves("2026-12-25", "25/12")
        assertResolves("2026-12-25", "Christmas")
        assertResolves("2027-01-05", "the 5th")
        assertResolves("2026-12-15", "Tues")
        assertResolves("2026-12-11", "tonight")
        assertResolves("2026-12-25", "25 December")
    }
}
