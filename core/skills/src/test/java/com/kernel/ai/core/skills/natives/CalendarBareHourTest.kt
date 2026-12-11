package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.CalendarSlotExtractor
import com.kernel.ai.core.skills.slot.CalendarDateValidator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Bare hours on calendar events (#2479) and two-digit years and past dates (#2483). Every clock is fixed, so the day
 * names and the year window do not move with the real date. Friday 11 December 2026 is the day most cases read on.
 *
 * The time a reply gives is read as the handler reads it: the reply's own time from [readCalendarDateReply], else the
 * time the calendar extractor finds, as [resolveCalendarSchedule] does.
 */
class CalendarBareHourTest {

    private fun onDay(date: String): Clock = Clock.fixed(Instant.parse("${date}T01:00:00Z"), ZoneId.of("Pacific/Auckland"))

    private val friday = onDay("2026-12-11")

    /** The "HH:mm" a calendar reply means, or null when the reply names none, as the handler reads it. */
    private fun timeOf(reply: String, clock: Clock = friday): String? =
        readCalendarDateReply(reply, clock)?.time
            ?: QuickIntentRouter.extractCalendarHints(reply, clock)["time"]?.takeIf { it.isNotBlank() }

    private fun assertTime(expected: String?, reply: String, clock: Clock = friday) {
        assertEquals(expected, timeOf(reply, clock), "time of \"$reply\"")
    }

    private fun assertDate(expected: String, reply: String, clock: Clock = friday) {
        assertEquals(LocalDate.parse(expected), readCalendarDateReply(reply, clock)?.date, "date of \"$reply\"")
    }

    @Nested
    @DisplayName("#2479 bare hours on calendar events")
    inner class BareHours {

        @Test
        fun `a bare 1 to 7 is pm, so Tues at 3 reads as three pm`() {
            assertDate("2026-12-15", "Tues at 3")
            assertTime("15:00", "Tues at 3")
        }

        @Test
        fun `the day name and the day-of-month forms read the same way`() {
            assertTime("15:00", "Tuesday at 3")
            assertTime("15:00", "the 5th at 3")
            assertDate("2027-01-05", "the 5th at 3")
            assertTime("15:00", "tomorrow at 3")
            assertTime("19:00", "tomorrow at 7")
        }

        @Test
        fun `a bare 8 to 11 stays am`() {
            assertTime("08:00", "Tues at 8")
            assertTime("09:00", "Tues at 9")
            assertTime("11:00", "Tues at 11")
        }

        @Test
        fun `a bare 12 is noon`() {
            assertTime("12:00", "Tues at 12")
        }

        @Test
        fun `a bare hour with minutes follows the same rule`() {
            assertTime("19:30", "Tues at 7:30")
            assertTime("08:30", "Tues at 8:30")
        }

        @Test
        fun `explicit am or pm always wins`() {
            assertTime("03:00", "Tues at 3am")
            assertTime("15:00", "Tues at 3 pm")
            assertTime("03:00", "Tues at 3 a.m.")
        }

        @Test
        fun `a 24-hour time always wins`() {
            assertTime("15:00", "Tues at 15:00")
            assertTime("07:00", "Tues at 07:00")
            assertTime("01:30", "Tues at 01:30")
        }

        @Test
        fun `a morning or evening cue always wins over the bare-hour rule`() {
            assertTime("07:00", "tomorrow morning at 7")
            assertTime("19:00", "tomorrow evening at 7")
            assertTime("19:00", "Tues evening at 7")
        }

        @Test
        fun `tonight at 3 is three pm, since tonight already sets pm`() {
            assertDate("2026-12-11", "tonight at 3")
            assertTime("15:00", "tonight at 3")
        }

        @Test
        fun `tonight at 7 is still 19_00`() {
            assertTime("19:00", "tonight at 7")
        }

        @Test
        fun `this evening at 7 is today at 19_00`() {
            assertDate("2026-12-11", "this evening at 7")
            assertTime("19:00", "this evening at 7")
        }

        @Test
        fun `this evening with no time is today with no time, as tonight is`() {
            assertDate("2026-12-11", "this evening")
            assertTime(null, "this evening")
            assertDate("2026-12-11", "tonight")
            assertTime(null, "tonight")
        }

        @Test
        fun `alarms and timers keep the plain reading of a bare hour`() {
            // Alarms ask morning or evening (#2229) and never take the calendar rule. The clock-time parser is unchanged.
            assertEquals("3:00", QuickIntentRouter.parseAlarmTime("3")["time"])
            assertEquals("7:00", QuickIntentRouter.parseAlarmTime("7")["time"])
        }

        @Test
        fun `the calendar bare-hour helper returns null for anything that is not a bare hour`() {
            assertNull(CalendarSlotExtractor.calendarBareHour("3 pm"))
            assertNull(CalendarSlotExtractor.calendarBareHour("13"))
            assertNull(CalendarSlotExtractor.calendarBareHour("0"))
            assertNull(CalendarSlotExtractor.calendarBareHour("07"))
            assertNull(CalendarSlotExtractor.calendarBareHour("tonight"))
            assertNull(CalendarSlotExtractor.calendarBareHour("12", eveningCue = true))
        }
    }

    @Nested
    @DisplayName("#2483 two-digit years and past dates")
    inner class YearsAndPastDates {

        private val jan2 = onDay("2027-01-02")

        @Test
        fun `a two-digit year in the past reads as a past date, as a four-digit one does`() {
            // On 2 January 2027, "Dec 25 26" is 25 December 2026 (past), not 25 December 2027.
            assertTrue(isPastCalendarDateReply("Dec 25 26", jan2))
            assertTrue(isPastCalendarDateReply("Dec 25 2026", jan2))
            assertNull(readCalendarDateReply("Dec 25 26", jan2))
            assertNull(readCalendarDateReply("Dec 25 2026", jan2))
        }

        @Test
        fun `a two-digit year two years back is still read, as the four-digit form is`() {
            assertTrue(isPastCalendarDateReply("Dec 25 25", friday))
            assertTrue(isPastCalendarDateReply("Dec 25 2025", friday))
        }

        @Test
        fun `a two-digit year ahead is read as the year it names`() {
            assertDate("2027-12-25", "Dec 25 27", jan2)
            assertDate("2027-12-25", "Dec 25 2027", jan2)
        }

        @Test
        fun `a future date is not reported as past`() {
            assertFalse(isPastCalendarDateReply("Dec 25 2027", friday))
            assertFalse(isPastCalendarDateReply("Tues at 3", friday))
        }

        @Test
        fun `a past date is named as passed in the validator, not as a parse failure`() {
            val validator = CalendarDateValidator("What day is Dentist for?", friday)
            val result = validator.validate("create_calendar_event", "date", "Dec 25 2025")
            assertFalse(result.isValid)
            assertEquals("That date has already passed. What day is Dentist for?", result.errorMessage)
        }

        @Test
        fun `a reply that is not a date is still a parse failure in the validator`() {
            val validator = CalendarDateValidator("What day is Dentist for?", friday)
            val result = validator.validate("create_calendar_event", "date", "sometime soon")
            assertFalse(result.isValid)
            assertEquals("Sorry, I didn't catch that. What day is Dentist for?", result.errorMessage)
        }

        @Test
        fun `a valid future reply is accepted`() {
            val validator = CalendarDateValidator("What day is Dentist for?", friday)
            assertTrue(validator.validate("create_calendar_event", "date", "Tues at 3").isValid)
        }

        @Test
        fun `the handler's message for a past date is the passed message`() {
            assertEquals("That date has already passed", CALENDAR_DATE_PASSED)
        }
    }
}
