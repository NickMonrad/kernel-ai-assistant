package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.bareHourIn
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
import java.time.LocalTime
import java.time.ZoneId

/**
 * Bare hours on calendar events (#2479, #2510), two-digit years and past dates (#2483). Every clock is fixed, so the day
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
        fun `am as a word after the hour is not a cue`() {
            assertTime("15:00", "Tues at 3 if I am free")
            assertTime("15:00", "tomorrow at 3 if I am free")
        }

        @Test
        fun `morning and afternoon cues read the hour as am and pm`() {
            assertTime("07:00", "tomorrow morning at 7")
            assertTime("03:00", "Tues at 3 in the morning")
            assertTime("03:00", "tomorrow at 3 in the morning")
            assertTime("15:00", "tomorrow afternoon at 3")
            assertTime("15:00", "Tuesday afternoon at 3")
            assertTime("15:00", "Tues at 3 in the afternoon")
            assertTime("15:00", "Tues afternoon at 3")
            assertTime("12:00", "Tues afternoon at 12")
        }

        @Test
        fun `an evening cue reads the hour as pm`() {
            assertTime("19:00", "tomorrow evening at 7")
            assertTime("19:00", "Tues evening at 7")
        }

        @Test
        fun `a day part in the title does not decide the time`() {
            assertTime("15:00", "afternoon tea on Tuesday at 3")
            assertTime("15:00", "morning tea on Tuesday at 3")
            assertTime("19:00", "night shift on Tuesday at 7")
        }

        @Test
        fun `tonight at 3 is asked for, not guessed`() {
            assertNull(readCalendarDateReply("tonight at 3", friday))
            assertNull(readCalendarDateReply("tonight at 1", friday))
            assertNull(readCalendarDateReply("tonight at 4", friday))
        }

        @Test
        fun `tonight at 12 is asked for, not guessed`() {
            assertNull(readCalendarDateReply("tonight at 12", friday))
        }

        @Test
        fun `tonight at 5 to 11 is pm`() {
            assertTime("17:00", "tonight at 5")
            assertTime("19:00", "tonight at 7")
            assertTime("23:00", "tonight at 11")
        }

        @Test
        fun `tonight at 3 with an explicit pm is 15 00`() {
            assertDate("2026-12-11", "tonight at 3 pm")
            assertTime("15:00", "tonight at 3 pm")
        }

        @Test
        fun `a bare hour next to an evening cue is flagged so the extractor asks, and the time is not filled`() {
            val params = QuickIntentRouter.extractCalendarHints("tonight at 3", friday)
            assertEquals("true", params[CalendarSlotExtractor.AMBIGUOUS_TIME_KEY])
            assertNull(params["time"])
            assertEquals("true", QuickIntentRouter.extractCalendarHints("tomorrow evening at 3", friday)[CalendarSlotExtractor.AMBIGUOUS_TIME_KEY])
        }

        @Test
        fun `this evening at 7 is today at 19 00`() {
            assertDate("2026-12-11", "this evening at 7")
            assertTime("19:00", "this evening at 7")
        }

        @Test
        fun `this evening at 3 is asked for`() {
            assertNull(readCalendarDateReply("this evening at 3", friday))
        }

        @Test
        fun `this evening with no time is today with no time, as tonight is`() {
            assertDate("2026-12-11", "this evening")
            assertTime(null, "this evening")
            assertDate("2026-12-11", "tonight")
            assertTime(null, "tonight")
        }

        @Test
        fun `the full sentence forms from the device run read the same time`() {
            assertEquals("15:00", QuickIntentRouter.extractCalendarHints("add dentist on Tues at 3 to my calendar", friday)["time"])
            assertEquals("15:00", QuickIntentRouter.extractCalendarHints("add dentist tomorrow afternoon at 3 to my calendar", friday)["time"])
            assertEquals("15:00", QuickIntentRouter.extractCalendarHints("add afternoon tea on Tuesday at 3 to my calendar", friday)["time"])
            assertEquals("15:00", QuickIntentRouter.extractCalendarHints("add dentist on Tues at 3 if I am free to my calendar", friday)["time"])
            assertEquals("true", QuickIntentRouter.extractCalendarHints("add dentist tonight at 3 to my calendar", friday)[CalendarSlotExtractor.AMBIGUOUS_TIME_KEY])
        }

        @Test
        fun `the router path reads the same bare hour as the extractor`() {
            val routed = QuickIntentRouter().route("add dentist on Tues at 3 to my calendar")
            val params = (routed as QuickIntentRouter.RouteResult.NeedsSlot).intent.params
            assertEquals("15:00", params["time"], "router params: $params")
        }

        @Test
        fun `a model bare hour with no am or pm follows the calendar rule, 1 to 7 pm`() {
            assertEquals("15:00", calendarModelTime("3", null))
            assertEquals("15:00", calendarModelTime("3", "Tues at 3"))
            assertEquals("15:00", calendarModelTime("3", "Tues at 3 if I am free"))
            assertEquals("09:00", calendarModelTime("9", null))
            assertEquals("12:00", calendarModelTime("12", null))
        }

        @Test
        fun `a model bare hour follows the user's own bare hour, by the calendar rule`() {
            assertEquals("15:00", calendarModelTime("3", "Tues at 3"))
            assertEquals("09:00", calendarModelTime("9", "at 9 on Friday"))
            assertEquals("12:00", calendarModelTime("12", "at 12"))
            assertEquals("19:00", calendarModelTime("7", "tonight at 7"))
        }

        @Test
        fun `a model time with a colon is 24-hour, so 7 00 after breakfast at 7am stays 07 00`() {
            assertEquals("7:00", calendarModelTime("7:00", "breakfast at 7am"))
            assertEquals(LocalTime.of(7, 0), resolveTime("7:00"))
            assertEquals("15:00", calendarModelTime("15:00", "Tues at 3"))
        }

        @Test
        fun `a model bare hour with an explicit am in the user's text is 24-hour as written, 03 00`() {
            assertEquals("03:00", calendarModelTime("3", "at 3am"))
            assertEquals(LocalTime.of(3, 0), resolveTime(calendarModelTime("3", "at 3am")!!))
            assertEquals("03:00", calendarModelTime("3", "at 3 a.m."))
            assertEquals("15:00", calendarModelTime("3", "at 3pm"))
            assertEquals("12:00", calendarModelTime("12", "at 12pm"))
            assertEquals("00:00", calendarModelTime("12", "at 12am"))
        }

        @Test
        fun `a model time with a leading zero, a 24-hour time or am pm is kept as given`() {
            assertEquals("03:00", calendarModelTime("03:00", "Tues at 3"))
            assertEquals("15:00", calendarModelTime("15:00", null))
            assertEquals("3pm", calendarModelTime("3pm", "Tues at 3"))
            assertNull(calendarModelTime(null, "Tues at 3"))
            assertNull(calendarModelTime("  ", "Tues at 3"))
        }

        @Test
        fun `a day with an evening cue is read as the day, so Friday this evening is 18 Dec`() {
            // Regression (#2510): the evening split finds no time here, so the day is read as before.
            assertEquals(LocalDate.of(2026, 12, 18), readCalendarDateReply("Friday this evening", friday)?.date)
            assertEquals(LocalDate.of(2026, 12, 18), readCalendarDateReply("Friday tonight", friday)?.date)
            assertNull(readCalendarDateReply("tonight at 12am", friday))
        }

        @Test
        fun `this afternoon and this morning are today, like this evening`() {
            assertEquals(LocalDate.of(2026, 12, 11), resolveCalendarDate("this afternoon", friday))
            assertEquals(LocalDate.of(2026, 12, 11), resolveCalendarDate("this morning", friday))
            assertEquals(LocalDate.of(2026, 12, 11), resolveCalendarDate("this evening", friday))
        }

        @Test
        fun `alarms and timers keep the plain reading of a bare hour`() {
            // Alarms ask morning or evening (#2229) and never take the calendar rule. The clock-time parser is unchanged.
            assertEquals("3:00", QuickIntentRouter.parseAlarmTime("3")["time"])
            assertEquals("7:00", QuickIntentRouter.parseAlarmTime("7")["time"])
        }

        @Test
        fun `bareHourIn reads a bare 3 as hour 3, not the calendar rule`() {
            // Reminders read the hour with bareHourIn, which is not the calendar rule: 3 stays hour 3.
            assertEquals(3, bareHourIn("3", evening = false)?.hour)
        }

        @Test
        fun `the calendar bare-hour helper returns null for anything that is not a bare hour`() {
            assertNull(CalendarSlotExtractor.calendarBareHour("3 pm"))
            assertNull(CalendarSlotExtractor.calendarBareHour("13"))
            assertNull(CalendarSlotExtractor.calendarBareHour("0"))
            assertNull(CalendarSlotExtractor.calendarBareHour("07"))
            assertNull(CalendarSlotExtractor.calendarBareHour("tonight"))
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
        fun `tonight at 3 in the validator asks am or pm, not the day`() {
            val validator = CalendarDateValidator("What day is Dentist for?", friday)
            val result = validator.validate("create_calendar_event", "date", "tonight at 3")
            assertFalse(result.isValid)
            assertEquals("Is that am or pm? Say the time with am or pm, or in 24-hour form.", result.errorMessage)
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
    }
}
