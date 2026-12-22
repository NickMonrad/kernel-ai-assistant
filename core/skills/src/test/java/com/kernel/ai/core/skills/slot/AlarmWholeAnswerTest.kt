package com.kernel.ai.core.skills.slot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

/**
 * #3003 follow-up (Opus review): a worked-out alarm time is kept only when the whole reply is a clock phrase. Any other
 * reply that mentions a number is refused, not stored: it is never read as a time, and the reply asks again or cancels.
 */
class AlarmWholeAnswerTest {

    private val clocks = listOf("14:00", "23:30", "00:05")

    private fun at(clock: String): LocalDateTime {
        val (h, m) = clock.split(":").map { it.toInt() }
        return LocalDateTime.of(2026, 11, 27, h, m)
    }

    private fun schedule(message: String, clock: String) =
        bareAlarmTimeSchedule("set_alarm", "time", message, at(clock), emptyMap())

    /** Each of these is refused at every clock: no schedule is returned, so nothing is stored. */
    private val refused = listOf(
        "cancel the 8pm one",
        "not 20",
        "not 8pm, 9pm",
        "20 or 21",
        "20 percent",
        "text mum at 5pm",
        "call 0800 123 456",
        "set a timer for 20",
        "8pm on the 3rd",
        "20 march at 5pm",
        "yesterday at 8pm",
        "every friday at 8pm",
        "8pm or 9pm",
    )

    @Test
    fun `an answer that is not a whole clock phrase is refused at every clock`() {
        val stored = mutableListOf<String>()
        for (clock in clocks) for (reply in refused) {
            if (schedule(reply, clock) != null) stored += "'$reply' at $clock"
        }
        assertEquals(emptyList<String>(), stored)
    }

    /** The answers that were right before the review stay right: each keeps its time at every clock. */
    @Test
    fun `a whole clock phrase keeps its time`() {
        val expected = mapOf(
            "1900 hours" to "19:00",
            "at 1900 hours" to "19:00",
            "20 o'clock" to "20:00",
            "half 5 tonight" to "17:30",
            "half 5 pm" to "17:30",
            "20 please" to "20:00",
            "make it 8pm" to "20:00",
        )
        val wrong = mutableListOf<String>()
        for (clock in clocks) for ((reply, time) in expected) {
            val params = schedule(reply, clock)
            if (params == null || params["time"] != time || params.containsKey("label")) {
                wrong += "'$reply' at $clock: $params, want $time"
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** "tomorrow at 20" and "tonight at 12" keep their day; "tonight at 12" is midnight at the end of tonight, never noon. */
    @Test
    fun `the day word is kept and tonight at 12 is midnight`() {
        val tomorrow = schedule("tomorrow at 20", "14:00")
        assertEquals("tomorrow", tomorrow?.get("day"))
        assertEquals("20:00", tomorrow?.get("time"))
        val midnight = schedule("tonight at 12", "14:00")
        assertEquals("tomorrow", midnight?.get("day"))
        assertEquals("00:00", midnight?.get("time"))
    }

    /** A cancel word ends the question, with or without a clock after it. The refusal says so for the filler. */
    @Test
    fun `a cancel-led reply is refused so the filler cancels it`() {
        assertNull(schedule("stop, 8pm", "14:00"))
        assertNull(schedule("never mind, 8pm", "14:00"))
        assertNull(schedule("cancel the 8pm one", "14:00"))
    }
}
