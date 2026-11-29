package com.kernel.ai.core.skills.natives

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import com.kernel.ai.core.datetime.DateFormatChoice
import com.kernel.ai.core.datetime.DateTimeStyle

class CalendarEventRepliesTest {
    @BeforeEach
    fun installJvmDatePatterns() = JvmDatePatterns.install()

    @AfterEach
    fun restoreAndroidDatePatterns() = JvmDatePatterns.restore()

    private val utc = ZoneId.of("UTC")
    private val PAUSE = com.kernel.ai.core.skills.SpeechPause.MARKER
    private val nz = ZoneId.of("Pacific/Auckland")
    private val west = ZoneId.of("America/New_York")
    private val style = DateTimeStyle(twentyFourHour = false, date = DateFormatChoice.DAY_MONTH_YEAR, locale = Locale.ENGLISH)

    /** All-day rows are stored as UTC midnight of their calendar date (CalendarContract convention). */
    private fun allDay(date: LocalDate) = CalendarEventRecord(
        eventId = 1L,
        title = "Holiday",
        beginMillis = date.atStartOfDay(utc).toInstant().toEpochMilli(),
        endMillis = date.plusDays(1).atStartOfDay(utc).toInstant().toEpochMilli(),
        allDay = true,
        calendarName = "Holidays",
        location = null,
    )

    private fun timed(zone: ZoneId, date: LocalDate, startHour: Int, endHour: Int) = CalendarEventRecord(
        eventId = 1L,
        title = "Meeting",
        beginMillis = date.atTime(startHour, 0).atZone(zone).toInstant().toEpochMilli(),
        endMillis = date.atTime(endHour, 0).atZone(zone).toInstant().toEpochMilli(),
        allDay = false,
        calendarName = "Work",
        location = null,
    )

    private fun instant(zone: ZoneId, date: LocalDate, hour: Int): Instant =
        date.atTime(hour, 0).atZone(zone).toInstant()

    @Nested
    @DisplayName("all-day events match the local day in every time zone")
    inner class AllDayDays {

        @Test
        @DisplayName("NZ (UTC+13): an all-day event on the local day is in today's window")
        fun nzTodayIncludesTodaysAllDay() {
            val today = LocalDate.of(2025, 11, 20)
            val window = CalendarEventReplies.readWindow(CalendarRange.TODAY, false, today, nz, instant(nz, today, 9))
            assertTrue(CalendarEventReplies.isInWindow(allDay(today), window))
        }

        @Test
        @DisplayName("NZ: yesterday's all-day event is not in today's window")
        fun nzYesterdayExcluded() {
            val today = LocalDate.of(2025, 11, 20)
            val window = CalendarEventReplies.readWindow(CalendarRange.TODAY, false, today, nz, instant(nz, today, 9))
            assertFalse(CalendarEventReplies.isInWindow(allDay(today.minusDays(1)), window))
        }

        @Test
        @DisplayName("west of UTC: an all-day event for tomorrow is not in today's window, and is in tomorrow's")
        fun westTomorrowAllDay() {
            val today = LocalDate.of(2025, 11, 20)
            val tomorrow = today.plusDays(1)
            val todayWindow = CalendarEventReplies.readWindow(CalendarRange.TODAY, false, today, west, instant(west, today, 22))
            val tomorrowWindow = CalendarEventReplies.readWindow(CalendarRange.TOMORROW, false, today, west, instant(west, today, 22))
            assertFalse(CalendarEventReplies.isInWindow(allDay(tomorrow), todayWindow))
            assertTrue(CalendarEventReplies.isInWindow(allDay(tomorrow), tomorrowWindow))
        }

        @Test
        @DisplayName("UTC: a range end is exclusive, so the day after the window is excluded")
        fun exclusiveEnd() {
            val today = LocalDate.of(2025, 11, 20)
            val thisWeek = CalendarEventReplies.readWindow(CalendarRange.THIS_WEEK, false, today, utc, instant(utc, today, 9))
            assertFalse(CalendarEventReplies.isInWindow(allDay(thisWeek.toDateExclusive), thisWeek))
            assertTrue(CalendarEventReplies.isInWindow(allDay(thisWeek.toDateExclusive.minusDays(1)), thisWeek))
        }
    }

    @Nested
    @DisplayName("timed events use exact instants")
    inner class TimedEvents {

        @Test
        @DisplayName("an event that ends exactly at the window start is excluded")
        fun endingAtStartExcluded() {
            val today = LocalDate.of(2025, 11, 20)
            val window = CalendarEventReplies.readWindow(CalendarRange.TODAY, false, today, utc, instant(utc, today, 12))
            val startOfToday = today.atStartOfDay(utc).toInstant().toEpochMilli()
            val endsAtMidnight = CalendarEventRecord(
                eventId = 1L,
                title = "Late",
                beginMillis = startOfToday - 3_600_000L,
                endMillis = startOfToday,
                allDay = false,
                calendarName = "Work",
                location = null,
            )
            assertFalse(CalendarEventReplies.isInWindow(endsAtMidnight, window))
        }

        @Test
        @DisplayName("upcoming starts at now: an event that already ended is excluded, one in progress is included")
        fun upcomingStartsAtNow() {
            val today = LocalDate.of(2025, 11, 20)
            val now = instant(utc, today, 12)
            val window = CalendarEventReplies.readWindow(CalendarRange.UPCOMING, false, today, utc, now)
            assertFalse(CalendarEventReplies.isInWindow(timed(utc, today, 9, 10), window))
            assertTrue(CalendarEventReplies.isInWindow(timed(utc, today, 11, 13), window))
        }

        @Test
        @DisplayName("a multi-day all-day block is in the window of every day it covers")
        fun multiDayAllDayOverlapsWindow() {
            val monday = LocalDate.of(2025, 11, 17)
            val wednesday = monday.plusDays(2)
            val block = allDay(monday).copy(endMillis = monday.plusDays(5).atStartOfDay(utc).toInstant().toEpochMilli())
            val window = CalendarEventReplies.readWindow(CalendarRange.TODAY, false, wednesday, utc, instant(utc, wednesday, 9))
            assertTrue(CalendarEventReplies.isInWindow(block, window))
        }

        @Test
        @DisplayName("an all-day event that ends at the window start day is excluded")
        fun allDayEndingAtWindowStartExcluded() {
            val monday = LocalDate.of(2025, 11, 17)
            val wednesday = monday.plusDays(2)
            val mondayOnly = allDay(monday).copy(endMillis = wednesday.atStartOfDay(utc).toInstant().toEpochMilli())
            val window = CalendarEventReplies.readWindow(CalendarRange.TODAY, false, wednesday, utc, instant(utc, wednesday, 9))
            assertFalse(CalendarEventReplies.isInWindow(mondayOnly, window))
        }

        @Test
        @DisplayName("NZ across DST: upcoming (7 days from 25 Sep 2026) keeps day 6 and drops day 7")
        fun upcomingDstBoundaryDropsDaySeven() {
            val today = LocalDate.of(2026, 9, 25)
            val window = CalendarEventReplies.readWindow(CalendarRange.UPCOMING, false, today, nz, instant(nz, today, 12))
            val daySix = LocalDate.of(2026, 10, 1)
            val daySeven = LocalDate.of(2026, 10, 2)
            assertTrue(CalendarEventReplies.isInWindow(timed(nz, daySix, 23, 23), window))
            assertFalse(CalendarEventReplies.isInWindow(timed(nz, daySeven, 0, 1), window))
            assertFalse(CalendarEventReplies.isInWindow(allDay(daySeven), window))
        }

        @Test
        @DisplayName("keyword search without a range starts at now and looks ahead a year")
        fun keywordWindow() {
            val today = LocalDate.of(2025, 11, 20)
            val now = instant(utc, today, 12)
            val window = CalendarEventReplies.readWindow(null, true, today, utc, now)
            assertEquals(now.toEpochMilli(), window.fromMillis)
            assertEquals(today.plusDays(365), window.toDateExclusive)
        }
    }

    @Nested
    @DisplayName("keyword matching")
    inner class Keywords {

        @Test
        @DisplayName("matches title, calendar name or location, case-insensitively")
        fun matchesAnyField() {
            val event = CalendarEventRecord(
                eventId = 1L,
                title = "Dentist check",
                beginMillis = 0,
                endMillis = 1,
                allDay = false,
                calendarName = "Family",
                location = "Riverside Clinic",
            )
            assertTrue(CalendarEventReplies.matchesKeyword(event, "DENTIST"))
            assertTrue(CalendarEventReplies.matchesKeyword(event, "family"))
            assertTrue(CalendarEventReplies.matchesKeyword(event, "riverside"))
            assertFalse(CalendarEventReplies.matchesKeyword(event, "gym"))
        }
    }

    @Nested
    inner class CalendarNames {
        private val day = LocalDate.of(2026, 6, 1)

        private fun timedIn(calendar: String) = CalendarEventRecord(
            eventId = 1L,
            title = "Dentist",
            beginMillis = day.atTime(9, 0).atZone(utc).toInstant().toEpochMilli(),
            endMillis = day.atTime(10, 0).atZone(utc).toInstant().toEpochMilli(),
            allDay = false,
            calendarName = calendar,
            location = null,
        )

        @Test
        fun readReplyOmitsGoogleAccountEmailCalendarName() {
            val reply = CalendarEventReplies.formatRead(
                CalendarRange.TODAY, null, listOf(timedIn("nick.monrad@gmail.com")), utc,
            )
            assertFalse(reply.contains("@"), reply)
            assertFalse(reply.contains("gmail"), reply)
            assertFalse(reply.contains(" on "), reply)
            assertTrue(reply.contains("Dentist"), reply)
        }

        @Test
        fun readReplyKeepsPlainCalendarName() {
            val reply = CalendarEventReplies.formatRead(
                CalendarRange.TODAY, null, listOf(timedIn("Work")), utc,
            )
            assertTrue(reply.contains(", on Work"), reply)
        }

        @Test
        fun createdReplyOmitsEmailCalendarName() {
            val begin = day.atTime(9, 0).atZone(utc).toInstant().toEpochMilli()
            val reply = CalendarEventReplies.formatCreated(
                title = "Dentist",
                beginMillis = begin,
                endMillis = begin + 3_600_000L,
                allDay = false,
                calendarName = "nick.monrad@gmail.com",
                zone = utc,
            )
            assertFalse(reply.contains("@"), reply)
            assertFalse(reply.contains(" to nick"), reply)
        }

        @Test
        fun spokenCalendarNameDropsEmailShapedAndBlankNames() {
            assertEquals(null, CalendarEventReplies.spokenCalendarName("  "))
            assertEquals(null, CalendarEventReplies.spokenCalendarName("Work (me@example.com)"))
            assertEquals("Work", CalendarEventReplies.spokenCalendarName(" Work "))
        }
    }

    @Nested
    @DisplayName("speech and card for a read (#1942)")
    inner class SpeechAndCard {

        private fun event(id: Long, title: String, startHour: Int, endHour: Int, date: LocalDate = LocalDate.of(2025, 11, 20)) =
            CalendarEventRecord(
                eventId = id,
                title = title,
                beginMillis = date.atTime(startHour, 30).atZone(utc).toInstant().toEpochMilli(),
                endMillis = date.atTime(endHour, 35).atZone(utc).toInstant().toEpochMilli(),
                allDay = false,
                calendarName = "Test calendar",
                location = "Room 2",
            )

        @Test
        @DisplayName("speech is one sentence per event with no dotted AM, no colon and no calendar or location")
        fun oneSentencePerEvent() {
            val events = listOf(event(1, "Dentist", 7, 7), event(2, "Standup", 9, 10))
            val spoken = CalendarEventReplies.formatSpokenRead(CalendarRange.TODAY, null, events, utc, style)
            assertEquals(
                "You have 2 events today.$PAUSE" + "7:30 to 7:35 am, Dentist. 9:30 to 10:35 am, Standup.",
                spoken,
            )
            assertFalse(spoken.contains("AM."))
            assertFalse(spoken.contains(":."))
            assertFalse(spoken.contains("Test calendar"), "calendar names stay on the card: $spoken")
            assertFalse(spoken.contains("Room 2"), "locations stay on the card: $spoken")
        }

        @Test
        @DisplayName("the count sentence is followed by exactly one pause, before the first event")
        fun pauseAfterCount() {
            val events = listOf(event(1, "Dentist", 7, 7), event(2, "Standup", 9, 10), event(3, "Gym", 17, 18))
            val spoken = CalendarEventReplies.formatSpokenRead(CalendarRange.TODAY, null, events, utc, style)
            val parts = spoken.split(PAUSE)
            assertEquals(2, parts.size, "one pause: $spoken")
            assertEquals("You have 3 events today.", parts[0])
            assertTrue(parts[1].startsWith("7:30 to 7:35 am, Dentist."), parts[1])
        }

        @Test
        @DisplayName("nothing to list has no pause")
        fun emptyReadHasNoPause() {
            val spoken = CalendarEventReplies.formatSpokenRead(CalendarRange.TODAY, null, emptyList(), utc)
            assertEquals("Nothing on your calendar today.", spoken)
        }

        @Test
        @DisplayName("times that cross a meridiem keep both suffixes")
        fun meridiemCrossing() {
            val events = listOf(event(1, "Lunch", 11, 12))
            assertEquals(
                "You have 1 event today.$PAUSE" + "11:30 am to 12:35 pm, Lunch.",
                CalendarEventReplies.formatSpokenRead(CalendarRange.TODAY, null, events, utc, style),
            )
        }

        @Test
        @DisplayName("multi-day speech names the day for each event")
        fun multiDayNamesDay() {
            val monday = LocalDate.of(2025, 11, 17)
            val events = listOf(event(1, "Review", 7, 8, monday))
            assertEquals(
                "You have 1 event this week.$PAUSE" + "On Mon 17 Nov 2025, 7:30 to 8:35 am, Review.",
                CalendarEventReplies.formatSpokenRead(CalendarRange.THIS_WEEK, null, events, utc, style),
            )
        }

        @Test
        @DisplayName("one invite in two calendars (different event ids, same UID and start) is listed once")
        fun dedupeSharedUidAcrossCalendars() {
            val organiser = event(7, "Planning", 9, 10).copy(uid = "abc@google.com", calendarName = "Work")
            val attendee = event(42, "Planning", 9, 10).copy(uid = "abc@google.com", calendarName = "Family")
            assertEquals(listOf(organiser.copy(mergedCalendarNames = listOf("Family"))), CalendarEventReplies.dedupeInstances(listOf(organiser, attendee)))
        }

        @Test
        @DisplayName("recurring instances share a UID but not a start, so each stays")
        fun dedupeKeepsRecurringInstances() {
            val monday = event(7, "Standup", 9, 10, LocalDate.of(2025, 11, 17)).copy(uid = "daily@x")
            val tuesday = event(7, "Standup", 9, 10, LocalDate.of(2025, 11, 18)).copy(uid = "daily@x")
            assertEquals(listOf(monday, tuesday), CalendarEventReplies.dedupeInstances(listOf(monday, tuesday)))
        }

        @Test
        @DisplayName("without a UID, different events at the same time both stay")
        fun dedupeWithoutUidKeepsDistinctEvents() {
            val a = event(7, "Dentist", 9, 10)
            val b = event(8, "School run", 9, 10)
            assertEquals(listOf(a, b), CalendarEventReplies.dedupeInstances(listOf(a, b)))
        }

        @Test
        @DisplayName("same title and times in two calendars with different UIDs collapse to one row (#1974)")
        fun dedupeSameTitleAndTimeWithDifferentUidsKeepsOne() {
            val work = event(7, "Dinner", 18, 19).copy(uid = "one@google.com", calendarName = "Work")
            val family = event(42, "Dinner", 18, 19).copy(uid = "two@google.com", calendarName = "Family")
            assertEquals(listOf(work.copy(mergedCalendarNames = listOf("Family"))), CalendarEventReplies.dedupeInstances(listOf(work, family)))
        }

        @Test
        @DisplayName("same title and times where one copy has no UID collapse to one row (#1974)")
        fun dedupeMissingUidOnOneCopyKeepsOne() {
            val withUid = event(7, "Dinner", 18, 19).copy(uid = "one@google.com", calendarName = "Work")
            val noUid = event(42, "Dinner", 18, 19).copy(uid = null, calendarName = "Family")
            assertEquals(listOf(withUid.copy(mergedCalendarNames = listOf("Family"))), CalendarEventReplies.dedupeInstances(listOf(withUid, noUid)))
        }

        @Test
        @DisplayName("same title and times with no UID on either copy collapse to one row (#1974)")
        fun dedupeNoUidOnEitherCopyKeepsOne() {
            val work = event(7, "Dinner", 18, 19).copy(calendarName = "Work")
            val family = event(42, "Dinner", 18, 19).copy(calendarName = "Family")
            assertEquals(listOf(work.copy(mergedCalendarNames = listOf("Family"))), CalendarEventReplies.dedupeInstances(listOf(work, family)))
        }

        @Test
        @DisplayName("recurring instance and its exception with the same title and times collapse to one row (#1974)")
        fun dedupeRecurringPlusExceptionSameTimeKeepsOne() {
            val series = event(7, "Gym", 6, 7).copy(uid = "gym@x")
            val exception = event(9, "Gym", 6, 7).copy(uid = null)
            assertEquals(listOf(series), CalendarEventReplies.dedupeInstances(listOf(series, exception)))
        }

        @Test
        @DisplayName("recurring exception moved to another time keeps both rows (#1974)")
        fun dedupeRecurringExceptionMovedKeepsBoth() {
            val series = event(7, "Gym", 6, 7).copy(uid = "gym@x")
            val moved = event(9, "Gym", 8, 9).copy(uid = "gym@x")
            assertEquals(listOf(series, moved), CalendarEventReplies.dedupeInstances(listOf(series, moved)))
        }

        @Test
        @DisplayName("same title and start but different end keeps both rows (#1974)")
        fun dedupeSameStartDifferentEndKeepsBoth() {
            val short = event(7, "Call", 9, 10)
            val long = event(42, "Call", 9, 11)
            assertEquals(listOf(short, long), CalendarEventReplies.dedupeInstances(listOf(short, long)))
        }

        @Test
        @DisplayName("title match ignores case and repeated whitespace (#1974)")
        fun dedupeNormalisesTitle() {
            val a = event(7, "Team  Sync ", 9, 10).copy(calendarName = "Work")
            val b = event(42, "team sync", 9, 10).copy(calendarName = "Family")
            assertEquals(listOf(a.copy(mergedCalendarNames = listOf("Family"))), CalendarEventReplies.dedupeInstances(listOf(a, b)))
        }

        @Test
        @DisplayName("untitled events with the same times and different UIDs both stay (#1974)")
        fun dedupeBlankTitlesWithDifferentUidsKeepBoth() {
            val busyA = event(7, "", 9, 10).copy(uid = "busy-a@x", calendarName = "Work")
            val busyB = event(42, "  ", 9, 10).copy(uid = "busy-b@x", calendarName = "Family")
            assertEquals(listOf(busyA, busyB), CalendarEventReplies.dedupeInstances(listOf(busyA, busyB)))
        }

        @Test
        @DisplayName("untitled events with the same times and no UID both stay (#1974)")
        fun dedupeBlankTitlesWithoutUidKeepBoth() {
            val busyA = event(7, "", 9, 10).copy(calendarName = "Work")
            val busyB = event(42, "", 9, 10).copy(calendarName = "Family")
            assertEquals(listOf(busyA, busyB), CalendarEventReplies.dedupeInstances(listOf(busyA, busyB)))
        }

        @Test
        @DisplayName("agenda row lists every calendar a merged event is in (#1974)")
        fun agendaRowShowsMergedCalendars() {
            val work = event(7, "Soccer", 9, 10).copy(calendarName = "Work")
            val family = event(42, "Soccer", 9, 10).copy(calendarName = "Family")
            val merged = CalendarEventReplies.dedupeInstances(listOf(work, family))
            val agenda = CalendarEventReplies.agendaPresentation(CalendarRange.TODAY, merged, utc, style)
            assertEquals("Work, Family \u00b7 Room 2", agenda.days.single().rows.single().detail)
        }

        @Test
        @DisplayName("same title and times on different days stay separate (#1974)")
        fun dedupeSameTitleDifferentDaysKeepsBoth() {
            val monday = event(7, "Standup", 9, 10, LocalDate.of(2025, 11, 17)).copy(uid = null)
            val tuesday = event(42, "Standup", 9, 10, LocalDate.of(2025, 11, 18)).copy(uid = null)
            assertEquals(listOf(monday, tuesday), CalendarEventReplies.dedupeInstances(listOf(monday, tuesday)))
        }

        @Test
        @DisplayName("card groups multi-day rows under day labels and keeps all rows for Show more")
        fun agendaGroupsByDay() {
            val monday = LocalDate.of(2025, 11, 17)
            val tuesday = LocalDate.of(2025, 11, 18)
            val events = listOf(event(1, "A", 7, 8, monday), event(2, "B", 9, 10, tuesday))
            val agenda = CalendarEventReplies.agendaPresentation(CalendarRange.THIS_WEEK, events, utc, style)
            assertEquals(2, agenda.days.size)
            assertEquals("Mon 17 Nov 2025", agenda.days[0].label)
            assertEquals("7:30 \u2013 8:35 am", agenda.days[0].rows[0].timeText)
            assertEquals("Test calendar \u00b7 Room 2", agenda.days[0].rows[0].detail)
            assertEquals(2, agenda.totalCount)
        }

        @Test
        @DisplayName("single-day card has one unlabelled group")
        fun agendaSingleDay() {
            val agenda = CalendarEventReplies.agendaPresentation(CalendarRange.TODAY, listOf(event(1, "A", 7, 8)), utc)
            assertEquals(1, agenda.days.size)
            assertEquals(null, agenda.days[0].label)
        }
    }
}
