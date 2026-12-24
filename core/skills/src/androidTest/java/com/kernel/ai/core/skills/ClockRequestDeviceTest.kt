package com.kernel.ai.core.skills

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** Issue #3141: the patterns of [ClockRequest] on Android ICU (see #1968). Mirrors rows of ClockRequestTest. */
@RunWith(AndroidJUnit4::class)
class ClockRequestDeviceTest {

    /** A Thursday. */
    private val clock = Clock.fixed(Instant.parse("2026-12-24T01:00:00Z"), ZoneOffset.UTC)

    @Test
    fun requestsRun() {
        val requests = listOf(
            "wake me at 7", "I need to be up at 6", "don't let me forget the oven in 10 minutes", "give me a nudge at 3", "egg timer, 6 minutes",
            "make sure I leave by 5", "the eggs are on for 6 minutes", "are you able to wake me at 6?", "I have a flight on Friday, wake me at 4",
        )
        assertEquals(emptyList<String>(), requests.filterNot { ClockRequest.mayRun(it, null, null) })
    }

    @Test
    fun statementsAndQuestionsDoNotRun() {
        val others = listOf(
            "I have a dentist visit on Tuesday at 3. What should I do so I don't forget?", "The kids wake me at 5 every day.", "They didn't wake me at 7.",
            "I don't need a reminder.", "tell me about sleep cycles", "thanks", "Tuesday is bin day.", "Mum\u2019s birthday is on Tuesday.",
        )
        assertEquals(emptyList<String>(), others.filter { ClockRequest.mayRun(it, null, null) })
    }

    @Test
    fun theNamedDayIsUsedOrAskedAbout() {
        fun day(text: String) = ClockRequest.withNamedDay("set_alarm", mapOf("time" to "07:00"), text, null, null, clock)
        assertEquals("2026-12-29", day("wake me at 7 on Tuesday")["day"])
        assertEquals("2027-01-05", day("remind me on 5 January at 3")["day"])
        assertEquals("2026-12-27", day("wake me at 7 in 3 days")["day"])
        assertEquals("Should that be for Friday?", day("I have a flight on Friday, wake me at 4")[DAY_CONFLICT_PARAM])
    }

    @Test
    fun claimsAreTold() {
        assertEquals(true, ClockRequest.claimsSet("I have set a reminder for 15:00, but please check the day."))
        assertEquals(false, ClockRequest.claimsSet(ClockRequest.FALLBACK_REPLY))
    }
}
