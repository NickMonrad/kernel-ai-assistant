package com.kernel.ai.core.skills

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.ClockRequest.Decision
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** Issue #3141: the patterns of [ClockRequest] and [RequestedDay] on Android ICU (see #1968). Mirrors rows of ClockRequestTest. */
@RunWith(AndroidJUnit4::class)
class ClockRequestDeviceTest {

    /** Thursday 24 December 2026, 1 pm. */
    private val clock = Clock.fixed(Instant.parse("2026-12-24T13:00:00Z"), ZoneOffset.UTC)

    private fun outcome(text: String, reply: String? = null): String =
        when (val decision = ClockRequest.decide("set_alarm", mapOf("time" to "15:00"), text, reply, clock)) {
            is Decision.Ask -> decision.held.getValue("day")
            else -> if (decision == Decision.Run) "run" else "no"
        }

    @Test
    fun runAskOrNo() {
        val expected = mapOf(
            "wake me at 3" to "run", "give me a nudge at 3" to "run", "cake's in, 25 minutes" to "run", "don\u2019t wake me until 3" to "run",
            "wake me at 3 on Tuesday" to "2026-12-29", "remind me on 5 January at 3" to "2027-01-05", "wake me at 3 in 3 days" to "2026-12-24",
            "remind me on R\u0101t\u016b at 3" to "2026-12-29", "remind me on the twenty ninth at 3" to "2026-12-29", "wake me at 3 next Friday" to "2026-12-24",
            "I have a dentist visit on Tuesday at 3. What should I do so I don\u2019t forget?" to "2026-12-29", "thanks" to "no", "I don't need a reminder" to "no",
        )
        assertEquals(expected, expected.keys.associateWith { outcome(it) })
        assertEquals("run", outcome("make it 3", "Alarm set for Tue 29 Dec 2026 at 7:00 am."))
    }

    @Test
    fun calendarDay() {
        val decision = CalendarEventRequest.decideDay(
            mapOf("title" to "Dentist", "date" to "tomorrow", "time" to "15:00"), "Dentist Tuesday at 3, put it in the diary", clock = clock,
        )
        assertEquals("2026-12-29", (decision as Decision.Ask).held["date"])
    }

    @Test
    fun yesAndClaims() {
        assertEquals(listOf(true, true, false, false), listOf("Yes please!", "ok great, thanks", "yes but at 4", "thanks").map(ClockRequest::isYes))
        assertEquals("I haven\u2019t set anything.", ClockRequest.withoutClaims("I\u2019ve set an alarm for 3 p.m. on Tuesday. I haven\u2019t set anything."))
    }
}
