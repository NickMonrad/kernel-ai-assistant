package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.ClockRequest.Decision
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** #3149: a calendar event for another day than the one the user named is asked about. */
class CalendarEventDayTest {

    /** Thursday 24 December 2026, 10:42 am, as in the log of the issue. */
    private val clock = Clock.fixed(Instant.parse("2026-12-24T10:42:00Z"), ZoneOffset.UTC)

    private fun decide(text: String?, date: String? = "tomorrow", time: String? = "15:00") = CalendarEventRequest.decideDay(
        buildMap { put("title", "Dentist"); date?.let { put("date", it) }; time?.let { put("time", it) } }, text, clock = clock,
    )

    private fun day(text: String?, date: String? = "tomorrow", time: String? = "15:00"): String =
        (decide(text, date, time) as? Decision.Ask)?.held?.getValue("date") ?: "run"

    @Test
    fun `the call of the issue is asked about with the user's Tuesday`() {
        val args = mapOf("title" to "Dentist Tuesday", "date" to "tomorrow", "time" to "15:00", "duration_minutes" to "60")
        val ask = CalendarEventRequest.decideDay(args, "Dentist Tuesday at 3, put it in the diary", clock = clock) as Decision.Ask
        assertEquals("Did you mean Tuesday 29 December, 3 pm?", ask.question)
        assertEquals(args + ("date" to "2026-12-29"), ask.held)
    }

    @Test
    fun `one other day is asked about, and the same day runs`() {
        val expected = mapOf(
            "add dentist on Tuesday at 3 to my calendar" to "2026-12-29", "schedule a meeting about the budget on 5 January" to "2027-01-05",
            "book the dentist for the day after tomorrow at 3" to "2026-12-26", "pop golf in the calendar for R\u0101t\u016b" to "2026-12-29",
        )
        assertEquals(expected, expected.keys.associateWith { day(it) })
        assertEquals(expected, expected.keys.associateWith { day(it, date = "sometime soon") })
        assertEquals("run", day("add dentist on Tuesday at 3", date = null), "the action asks for a missing date")
        assertEquals(emptyList<String>(), expected.filterNot { (text, date) -> day(text, date) == "run" }.keys.toList())
    }

    @Test
    fun `an unclear day is asked about with the day of the call`() {
        listOf("add golf on Monday or Tuesday at 3", "add dentist next Friday at 3", "add prep the day before Tuesday at 3")
            .forEach { assertEquals("2026-12-30", day(it, date = "2026-12-30"), it) }
        assertEquals("Did you mean Friday 25 December?", (decide("add golf next Friday", time = null) as Decision.Ask).question)
    }

    @Test
    fun `with no other day the call stays as it is`() {
        for (text in listOf(null, "yes please", "add gym at 3", "add gym tomorrow at 3")) assertEquals("run", day(text), "$text")
        assertEquals("run", day("add dentist on Thursday at 3", date = "today"), "today's own weekday")
        assertEquals("run", day("add gym today at 9", time = "09:00"), "9 am has passed")
    }

    @Test
    fun `a time inside the call's date is kept`() {
        for ((date, time) in listOf("tomorrow at 3pm" to "3pm", "2026-12-25T15:00" to "15:00")) {
            val held = (decide("add dentist on Tuesday at 3", date = date, time = null) as Decision.Ask).held
            assertEquals("2026-12-29" to time, held["date"] to held["time"], date)
        }
    }

    @Test
    fun `an answer to an offer of a day gets the day of the offer`() {
        fun answer(text: String, date: String) = CalendarEventRequest.decideDay(
            mapOf("title" to "Dentist", "date" to date, "time" to "15:00"), text, "Want me to add the dentist on Tuesday to your calendar?", clock,
        )
        for (text in listOf("yes please", "rightio", "at 3")) {
            assertEquals("Did you mean Tuesday 29 December, 3 pm?", (answer(text, "tomorrow") as Decision.Ask).question, text)
            assertEquals(Decision.Run, answer(text, "tuesday"), text)
        }
        assertEquals(Decision.Run, answer("add golf at 3 to my calendar", "tomorrow"))
    }
}
