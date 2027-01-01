package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Issue #3347: the one length that a timer message gives, which a model's set_timer call must not contradict. */
class TimerLengthInMessageTest {

    private fun length(text: String?): Long? = ClockRequest.timerLengthInMessage(text)

    @Test
    fun `a bare number before mine timer is minutes`() {
        assertEquals(1020L, length("Setus 17 mine timer"))
        assertEquals(1020L, length("set us 17 mine timer"))
    }

    @Test
    fun `a bare number after timer for is minutes when the message ends or only please or thanks follows`() {
        assertEquals(1020L, length("set a timer for 17"))
        assertEquals(1020L, length("set a timer for 17 please"))
        assertEquals(1020L, length("set a timer for 17, thanks"))
        assertEquals(1020L, length("set a timer for seventeen"))
    }

    @Test
    fun `a number with a unit is its length`() {
        assertEquals(1020L, length("set us a 17 min timer"))
        assertEquals(1020L, length("set a 17 minute timer"))
        assertEquals(1020L, length("set a seventeen minute timer"))
        assertEquals(90L, length("set a timer for 90 seconds"))
        assertEquals(45L, length("set a timer for forty five seconds"))
        assertEquals(7200L, length("set a timer for 2 hours"))
        assertEquals(3600L, length("set an hour timer"))
        assertEquals(3600L, length("set a timer for an hour"))
        assertEquals(1020L, length("timer for 17 mins"))
    }

    @Test
    fun `a sum, a fraction, a change or a reference gives no length`() {
        for (text in listOf(
            "an hour and a half timer",
            "2 hours 15 minutes timer",
            "set a timer for half of 30 minutes",
            "set the same timer again",
            "2 lots of 10 minutes timer",
            "add 5 minutes to the timer",
            "make the timer twice as long",
            "5 minutes and 10 minutes timer",
            "set a timer for 17 minutes and 30 seconds",
            "set a timer for 17 minutes, then 10",
            "set a second timer for 10 minutes",
            "set the timer for 17 minutes, not 20",
            "set a timer for 3 times 5 minutes",
            "set a timer for 1\u00bd hours",
            "set a timer for 1\u00bc hours",
            "set a timer for 3\u00be minutes",
            "set a timer for 1 1/2 hours",
            "take 2 minutes off that",
            "bump it up by 5 minutes",
            "set a timer for 17 minutes ago",
            "set a timer for 17 minutes already",
            "set a timer for 17 minutes early",
            "set a timer for 17 minutes before the pasta",
            "set a timer for 17 minutes left",
            "set a timer for 17 minutes more",
            "set a timer for 17 minutes extra",
            "set a timer for 17 minutes longer",
            "set another timer for 17 minutes",
            "set a timer for 17 minutes down",
        )) {
            assertNull(length(text), text)
        }
    }

    @Test
    fun `a number that is not a length gives no length`() {
        for (text in listOf(
            "set a timer for the 2 pizzas, 12 minutes",
            "set a timer for 2 pizzas",
            "I need a timer for 2 pizzas",
            "set a timer for 3 eggs",
            "set a timer for 17 pasta please, thanks",
            "timer 2",
            "set a timer for level 5",
            "set a timer until 5pm",
            "set a timer for 5 pm",
            "set a timer for 17.5",
            "set a 5 pasta timer",
            "set a 3 egg timer",
            "set 2 timers for an hour",
            "set 2 mine timers",
            "17 mine timers",
            "that timer is mine",
            "mine 17 blocks",
        )) {
            assertNull(length(text), text)
        }
    }

    @Test
    fun `the coordinator's cases that must not set a length`() {
        assertNull(length("set a timer for 3 eggs"))
        assertNull(length("I need a timer for 2 pizzas"))
        assertNull(length("set 2 timers for an hour"))
        assertNull(length("the chicken needs an hour, it's had 20 minutes, set a timer for the rest"))
        assertNull(length("roast takes 40 minutes, set a timer for halfway"))
        assertNull(length("take 2 minutes off that"))
        assertNull(length("bump it up by 5 minutes"))
        assertNull(length("set a timer for 1\u00bd hours"))
    }

    @Test
    fun `an answer with only a number, or no number, gives no length`() {
        assertNull(length("17"))
        assertNull(length("17 please"))
        assertNull(length("set a timer"))
        assertNull(length("set a timer for the pasta"))
    }

    @Test
    fun `odd input gives no length and does not crash`() {
        assertNull(length(null))
        assertNull(length(""))
        assertNull(length("   "))
        assertNull(length("timer for 0 minutes"))
        assertNull(length("timer for 99999999999 seconds"))
        assertNull(length("timer " + "x".repeat(2_000)))
    }
}
