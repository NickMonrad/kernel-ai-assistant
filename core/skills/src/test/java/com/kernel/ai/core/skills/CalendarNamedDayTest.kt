package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.natives.CalendarEventRecord
import com.kernel.ai.core.skills.natives.CalendarEventStore
import com.kernel.ai.core.skills.natives.JvmDatePatterns
import com.kernel.ai.core.skills.natives.readCalendarEvents
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** #3242: "What's on my calendar on Wednesday?" showed today's events. The clock is 3 pm on Monday 14 December 2026. */
class CalendarNamedDayTest {

    @BeforeEach
    fun installJvmDatePatterns() = JvmDatePatterns.install()

    @AfterEach
    fun restoreAndroidDatePatterns() = JvmDatePatterns.restore()

    private val monday = LocalDateTime.parse("2026-12-14T15:00:00")
    private val zone = ZoneId.of("Pacific/Auckland")

    /** An hour at noon on every day the reader asks for, so a wrong day shows. */
    private val store = mockk<CalendarEventStore> {
        every { hasReadPermission() } returns true
        every { queryInstances(any(), any()) } answers {
            generateSequence(firstArg<LocalDate>()) { it.plusDays(1) }.takeWhile { it.isBefore(secondArg()) }.map(::event).toList()
        }
    }

    private fun event(day: LocalDate): CalendarEventRecord {
        val start = day.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        return CalendarEventRecord(day.toEpochDay(), "Swim $day", start, start + 3_600_000, false, "Test", null)
    }

    private fun range(text: String, now: LocalDateTime = monday): String? {
        val route = QuickIntentRouter(clock = { now }).route(text) as RouteResult.RegexMatch
        assertEquals("read_calendar_events", route.intent.intentName)
        return route.intent.params["range"]
    }

    private fun read(range: String?, now: LocalDateTime = monday, from: CalendarEventStore = store) = readCalendarEvents(
        from, listOfNotNull(range?.let { "range" to it }).toMap(), now.toLocalDate(), zone, now.atZone(zone).toInstant(),
    )

    private fun reply(text: String, now: LocalDateTime = monday) = (read(range(text, now), now) as SkillResult.DirectReply).content

    @ParameterizedTest
    @CsvSource(
        "What's on my calendar on Wednesday?, 2026-12-16, Wednesday 16 December",
        "what's on my calendar wednesday, 2026-12-16, Wednesday 16 December",
        "what's on my calendar for wed, 2026-12-16, Wednesday 16 December",
        "what's on my calendar next Wednesday, 2026-12-16, Wednesday 16 December",
        "what's in my schedule this friday, 2026-12-18, Friday 18 December",
        "what's on my agenda for friday at 3pm, 2026-12-18, Friday 18 December",
        "what's on my calendar on monday, 2026-12-21, Monday 21 December",
        "what's on my calendar in three days, 2026-12-17, Thursday 17 December",
        "what's on my calendar on the 3rd, 2027-01-03, Sunday 3 January",
        "what's on my calendar for the 3rd, 2027-01-03, Sunday 3 January",
        "what's on my calendar on 30 December?, 2026-12-30, Wednesday 30 December",
        "what's on my calendar on 14 January, 2027-01-14, Thursday 14 January",
        "what's on my calendar for January 14th, 2027-01-14, Thursday 14 January",
        "what's on my calendar on Christmas, 2026-12-25, Friday 25 December",
        "what's on my calendar on 3 December, 2027-12-03, Friday 3 December 2027",
        "what's on my calendar on New Year's Eve?, 2026-12-31, Thursday 31 December",
        "what's on my calendar for new years eve, 2026-12-31, Thursday 31 December",
        "what's on my calendar on New Year’s Day, 2027-01-01, Friday 1 January",
        "what's on my calendar on Boxing Day, 2026-12-26, Saturday 26 December",
        "what's on my calendar on Waitangi Day, 2027-02-06, Saturday 6 February",
        "what's on my calendar on Christmas Eve, 2026-12-24, Thursday 24 December",
        "what's on my calendar on Christmas Day, 2026-12-25, Friday 25 December",
    )
    fun `the day that was named`(text: String, date: String, day: String) {
        assertEquals(date, range(text))
        val reply = reply(text)
        assertTrue(reply.startsWith("You have 1 event on $day. "), reply)
        assertTrue("Swim $date" in reply, reply)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "what's on my calendar next month", "what's on my calendar in february", "what's on my calendar in two weeks",
            "what's on my calendar next weekend", "what's on my calendar wednesday week", "what's on my calendar on 31 february",
            "what's on my calendar for wednesday and thursday", "what's on my calendar the day before christmas",
            "what's on my calendar for mum's birthday", "what's on my calendar in 10 days",
            "What's on my calendar this month?", "what's on my calendar yesterday", "what's on my calendar last Friday",
            "what's on my calendar last week", "what's on my calendar the day after Boxing Day",
        ],
    )
    fun `a day that can't be read never shows today`(text: String) {
        assertTrue(reply(text).startsWith("I'm not sure which day you mean."), reply(text))
        verify(exactly = 0) { store.queryInstances(any(), any()) }
    }

    @ParameterizedTest
    @CsvSource(
        "what's on my calendar,",
        "what's on my calendar today, today",
        "what's on my calendar tonight, today",
        "what's on my calendar this monday, today",
        "what's on my calendar at 3pm,",
        "what's on my calendar tomorrow morning, tomorrow",
        "what's on my calendar the day after tomorrow, day_after_tomorrow",
        "what's on my calendar this week, this_week",
        "what's on my calendar for the rest of the week, this_week",
        "what's on my calendar next week, next_week",
        "what's on my calendar wednesday next week, next_week",
        "what's on my calendar for the next 7 days, upcoming",
        "what do I have coming up, upcoming",
    )
    fun `the other questions`(text: String, range: String?) = assertEquals(range, range(text))

    @ParameterizedTest
    @CsvSource(
        "2026-12-14T15:00:00, 2026-12-19, 2",
        "2026-12-19T09:00:00, 2026-12-19, 2",
        "2026-12-20T09:00:00, 2026-12-20, 1",
    )
    fun `this weekend`(now: LocalDateTime, first: String, count: Int) {
        val reply = reply("what's on my calendar this weekend", now)
        assertTrue(reply.startsWith("You have $count event${if (count == 1) "" else "s"} this weekend. "), reply)
        assertTrue("Swim $first" in reply && "Swim 2026-12-20" in reply && "Swim 2026-12-21" !in reply, reply)
    }

    @Test
    fun `an empty day is named, in the reply, the speech and the card`() {
        val empty = mockk<CalendarEventStore> {
            every { hasReadPermission() } returns true
            every { queryInstances(any(), any()) } returns emptyList()
        }
        val result = read(range("what's on my calendar on 30 December"), from = empty) as SkillResult.DirectReply
        assertEquals("Nothing on your calendar on Wednesday 30 December.", result.content)
        assertEquals("Nothing on your calendar on Wednesday 30 December.", result.spokenSummary)
        val card = result.presentation as ToolPresentation.CalendarAgenda
        assertEquals("Wednesday 30 December" to "Nothing on your calendar on Wednesday 30 December.", card.title to card.emptyMessage)
    }

    /** The model may pass the user's word, such as "wednesday". Other words are refused as before. */
    @Test
    fun `a day from the model`() {
        assertTrue((read("Wednesday") as SkillResult.DirectReply).content.startsWith("You have 1 event on Wednesday 16 December."))
        assertTrue((read("next month") as SkillResult.DirectReply).content.startsWith("I'm not sure which day you mean."))
        assertTrue(read("soon") is SkillResult.Failure)
    }
}
