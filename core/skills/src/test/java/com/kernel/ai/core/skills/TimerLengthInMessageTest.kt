package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Issue #3347: the one length that a timer message gives, and the reply that must say it. */
class TimerLengthInMessageTest {

    private fun length(text: String?, previousReply: String? = null): Long? = ClockRequest.timerLengthInMessage(text, previousReply)

    @Test
    fun `a length is read in the forms that name a timer's length`() {
        for ((text, seconds) in listOf(
            "Setus 17 mine timer" to 1020L,
            "set us a 17 min timer" to 1020L,
            "set a 17-minute timer" to 1020L,
            "seventeen minute egg timer" to 1020L,
            "Setus 17 mine timer, how long do I boil eggs" to 1020L,
            "Setus 17 mine timer. What's the capital of France?" to 1020L,
            "start an hour timer" to 3600L,
            "thirty second timer please" to 30L,
            "set a timer for 90 seconds" to 90L,
            "set a timer for about forty five minutes" to 2700L,
            "set a timer for an hour, thanks" to 3600L,
            "set a timer for 10 minutes for the pasta" to 600L,
            "set a second timer for 10 minutes" to 600L,
            "set a timer for 17" to 1020L,
            "set a timer for seventeen please" to 1020L,
            "set a timer for 17, thanks." to 1020L,
            "actually make the timer longer, make it 20 minutes" to 1200L,
        )) {
            assertEquals(seconds, length(text), text)
        }
    }

    @Test
    fun `a whole message that is a length needs a reply that asks how long the timer should be`() {
        assertEquals(1020L, length("17 minutes", "How long should the timer be?"))
        assertEquals(3600L, length("an hour please", "How long for the timer? Say a length."))
        assertNull(length("an hour please", "How long for? Say a length."))
        assertNull(length("17 minutes"))
        assertNull(length("3 minutes", "How long have the eggs already been on?"))
        assertNull(length("3 minutes", "Timer set for 7 minutes."))
        assertNull(length("3 minutes", "How long should the pasta cook?"))
    }

    @Test
    fun `a hundred and another number give no length`() {
        assertNull(length("set a hundred and twenty minute timer"))
        assertNull(length("a hundred and twenty minute timer please"))
        assertNull(length("set a hundred minute timer"))
    }

    @Test
    fun `make it needs a timer in the message or in the reply before`() {
        assertEquals(1020L, length("make it 17 minutes", "Timer set for 7 minutes."))
        assertNull(length("make it 17 minutes", "The meeting is half an hour."))
        assertNull(length("make it 17 minutes"))
        assertNull(length("make it 5 minutes sooner", "Timer set for 7 minutes."))
    }

    @Test
    fun `everything else gives no length`() {
        for (text in listOf(
            "extend it by 5 minutes",
            "give it 5 minutes on top",
            "put 5 minutes on it",
            "reduce it by 5 minutes",
            "take 2 minutes off that",
            "bump it up by 5 minutes",
            "the eggs have been on for 3 minutes, time them",
            "the eggs have been on for 3 minutes start timer",
            "I've been waiting 20 minutes, set a timer for an egg",
            "the recipe says 40 minutes, check it at the midpoint",
            "roast takes 40 minutes, set a timer for halfway",
            "the chicken needs an hour, it's had 20 minutes, set a timer for the rest",
            "set a timer for 3 eggs",
            "I need a timer for 2 pizzas",
            "set a timer for the 2 pizzas, 12 minutes",
            "set 2 timers for an hour",
            "set 17 minute timers",
            "set a second timer",
            "set a 3 egg timer",
            "set a timer for 1½ hours",
            "set a timer for 1 1/2 hours",
            "set a timer for 1.5 hours",
            "a 17.5 minute timer",
            "an hour and a half timer",
            "set a timer for an hour and a half",
            "set a timer for a quarter of an hour",
            "set a timer for half of 30 minutes",
            "2 hours 15 minutes timer",
            "2 lots of 10 minutes timer",
            "add 5 minutes to my 10 minute timer",
            "5 minute and 10 minute timer",
            "set a timer for 17 minutes, not 20",
            "set a timer for 17 minutes before the pasta",
            "set a timer for 17 minutes longer",
            "set a timer for 5 pm",
            "timer 2",
            "17",
            "set a timer",
            "that timer is mine",
            "mine 17 blocks",
            "timer for 0 minutes",
            "timer for 99999999999 seconds",
            "timer for 999999999 hours",
            "   ",
            null,
        )) {
            assertNull(length(text), text)
        }
    }

    private fun reply(text: String, wrong: Long = 420, right: Long = 1020) = ClockRequest.withTimerLength(text, wrong, right)

    @Test
    fun `the timer's wrong length becomes the real one and the rest stays`() {
        for ((said, expected) in listOf(
            "A timer for 7 minutes has been set." to "A timer for 17 minutes has been set.",
            "Okay, I’ve set a 7-minute timer." to "Okay, I’ve set a 17 minute timer.",
            "I've set a timer for seven minutes and added milk to your list." to "I've set a timer for 17 minutes and added milk to your list.",
            "Timer set for 7." to "Timer set for 17 minutes.",
            "Timer's set, 7 minutes. Anything else?" to "Timer's set, 17 minutes. Anything else?",
            "Timer set for **7 minutes**, anything else?" to "Timer set for **17 minutes**, anything else?",
            "Your 7 minute timer is running. It'll ring in 7 minutes." to "Your 17 minute timer is running. It'll ring in 17 minutes.",
            "Timer set for 7 minutes. Boil them for 7 minutes, or 10 minutes for hard." to "Timer set for 17 minutes. Boil them for 7 minutes, or 10 minutes for hard.",
        )) {
            assertEquals(expected, reply(said), said)
            assertEquals(expected, reply(expected), "a second time")
        }
    }

    @Test
    fun `a reply that gives no length gets the app's line once`() {
        assertEquals("Timer set for 17 minutes.\n\nThe capital of France is Paris.", reply("The capital of France is Paris."))
        assertEquals("Timer set for 17 minutes.\n\nBoil them for 7 minutes.", reply("Boil them for 7 minutes."))
        assertEquals("Timer set for 17 minutes.", reply(""))
        assertEquals("Timer set for 17 minutes.\n\nDone!", reply(reply("Done!")))
        assertEquals("Timer set for 1 min 30 sec.", reply("Timer set for 1 min 30 sec.", right = 90))
    }

    @Test
    fun `the length of another or a still-running timer stays`() {
        assertEquals(
            "Timer set for 17 minutes.\n\nYour other timer has 7 minutes left.",
            reply("Your other timer has 7 minutes left."),
        )
        assertEquals(
            "Timer set for 17 minutes.\n\nYour still-running timer has 7 minutes left.",
            reply("Your still-running timer has 7 minutes left."),
        )
    }

    @Test
    fun `the length of another timer stays`() {
        assertEquals(
            "I've set a timer for 17 minutes. I've set a timer for 3 minutes.",
            reply("I've set a timer for 7 minutes. I've set a timer for 3 minutes."),
        )
    }

    @Test
    fun `a number with no time unit is flagged, and a unit is not`() {
        assertTrue(ClockRequest.hasNumberButNoTimeUnit("set a timer for 3 eggs"))
        assertTrue(ClockRequest.hasNumberButNoTimeUnit("set a timer for the 2 pizzas"))
        assertFalse(ClockRequest.hasNumberButNoTimeUnit("set a timer for 3 minutes"))
        assertFalse(ClockRequest.hasNumberButNoTimeUnit("set a timer"))
        assertFalse(ClockRequest.hasNumberButNoTimeUnit(null))
    }

    @Test
    fun `a reply with no usable length from the model gets the user's length for every timer sentence`() {
        val none = ClockRequest.NO_TIMER_LENGTH
        assertEquals("Timer set for 17 minutes.\n\nDone!", ClockRequest.withTimerLength("Done!", none, 1020))
        assertEquals("Timer set for 17 minutes.", ClockRequest.withTimerLength("", none, 1020))
        assertEquals("Timer set for 17 minutes.", ClockRequest.withTimerLength("Timer set for 7 minutes.", none, 1020))
        assertEquals(
            "Timer set for 17 minutes.\n\nYour other timer has 7 minutes left.",
            ClockRequest.withTimerLength("Your other timer has 7 minutes left.", none, 1020),
        )
    }
}
