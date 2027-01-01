package com.kernel.ai.core.skills

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.CalendarSlotExtractor
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** #3347, #3368, #3369: the patterns of [TimerWording], [RouterClauses.commaRequests], [joinSplitMeridiem] and the event clock on Android ICU (#1968). */
@RunWith(AndroidJUnit4::class)
class TimerWordingDeviceTest {

    @Test
    fun timers() {
        val expected = mapOf(
            "Setus 17 mine timer" to "set a 1020 second timer", "chuck on a ten minute timer" to "set a 600 second timer",
            "let\u2019s do a five minute timer" to "set a 300 second timer", "set a timer for an hour thirty" to "set a timer for 5400 seconds",
            "set a timer for 1h30m" to "set a timer for 5400 seconds", "set a timer for one thirty" to "set a timer", "set my ten minute timer to 15" to null, "extend my 10 minute timer by 5 minutes" to null, "that timer is mine" to null,
        )
        assertEquals(expected, expected.keys.associateWith(TimerWording::plain))
        assertEquals(1200L, TimerWording.secondsOf("twenty"))
        assertEquals(900L, TimerWording.newLengthOf("set my ten minute timer to fifteen minutes"))
    }

    @Test
    fun clocks() {
        assertEquals("at 9 pm Tuesday", joinSplitMeridiem("at 9 p. m. Tuesday"))
        assertEquals("at 9 I am leaving", joinSplitMeridiem("at 9 I am leaving"))
        assertEquals("dentist tomorrow at 7:30", CalendarSlotExtractor.withClockColon("dentist tomorrow at 7 30"))
        assertEquals("dentist on 20 january at 7:30", CalendarSlotExtractor.withClockColon("dentist on 20 january 7 30"))
    }

    @Test
    fun commaRequests() {
        val result = QuickIntentRouter().route("set us a 17 min timer, turn on the torch") as RouteResult.Clauses
        assertEquals(listOf("set_timer", "toggle_flashlight_on"), result.clauses.map { (it.result as RouteResult.RegexMatch).intent.intentName })
    }
}
