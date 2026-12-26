package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * #2993: full sentences with "half N" keep what was said. Routes measured through the real [QuickIntentRouter] at 14:00 and
 * 23:30, before and after the half-clock change: none changed. Texts, list items and to-do items keep "half 5" as said;
 * a clock in an alarm or reminder sentence reads as before.
 */
class HalfClockSentenceRouteTest {

    private fun route(sentence: String, clock: String): QuickIntentRouter.RouteResult {
        val (h, m) = clock.split(":").map { it.toInt() }
        val at: LocalDateTime = LocalDate.of(2026, 11, 27).atTime(h, m)
        return QuickIntentRouter(clock = { at }).route(sentence)
    }

    @Test
    fun `a text message keeps half 5 as said`() {
        val match = route("text Mary I'll be there about half 5", "14:00") as QuickIntentRouter.RouteResult.RegexMatch
        assertEquals("send_sms", match.intent.intentName)
        assertEquals("I'll be there about half 5", match.intent.params["message"])
    }

    @Test
    fun `a shopping list item keeps half 5 as said`() {
        val match = route("add half 5 cups of flour to my shopping list", "14:00") as QuickIntentRouter.RouteResult.RegexMatch
        assertEquals("half 5 cups of flour", match.intent.params["item"])
    }

    @Test
    fun `a reminder task keeps half 5 as said, and asks for the time`() {
        val asked = route("remind me to call mum half 5 tonight", "14:00") as QuickIntentRouter.RouteResult.NeedsSlot
        assertEquals("add_reminder", asked.intent.intentName)
        assertEquals("call mum half 5 tonight", asked.intent.params["item"])
        assertEquals("time", asked.missingSlot.name)
        val about = route("remind me about half 5 to call mum", "14:00") as QuickIntentRouter.RouteResult.NeedsSlot
        assertEquals("half 5 to call mum", about.intent.params["item"])
    }

    @Test
    fun `a sentence with a clock word before half 5 keeps the alarm reading as before`() {
        for (clock in listOf("14:00", "23:30")) {
            val asked = route("set an alarm at half 5", clock) as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("set_alarm", asked.intent.intentName)
            assertEquals("05:30", asked.intent.params["bare_time"])
            assertEquals("time_of_day", asked.missingSlot.name)
        }
    }

    @Test
    fun `wake me at half 6 tomorrow is 6 30 tomorrow, as before`() {
        val match = route("wake me at half 6 tomorrow", "14:00") as QuickIntentRouter.RouteResult.RegexMatch
        assertEquals("tomorrow", match.intent.params["day"])
        assertEquals("6:30", match.intent.params["time"])
    }

    @Test
    fun `a sentence with a count in it is not a route change`() {
        assertTrue(route("buy half 2 cakes", "14:00") is QuickIntentRouter.RouteResult.FallThrough)
    }

    /**
     * Measured (#2993 review): the words form "half five" reads 17:30 inside a reminder sentence. The digit form "half 5" read
     * the same only from #2999: before it asked for the time, because the digit list was closed. Both read 17:30 now.
     */
    @Test
    fun `remind me at half five and at half 5 both read 17 30 (#2999)`() {
        val words = route("remind me at half five to feed the cat", "14:00") as QuickIntentRouter.RouteResult.RegexMatch
        assertEquals("17:30", words.intent.params["time"])
        val digits = route("remind me at half 5 to feed the cat", "14:00") as QuickIntentRouter.RouteResult.RegexMatch
        assertEquals("17:30", digits.intent.params["time"])
        assertEquals("feed the cat", digits.intent.params["item"])
    }
}
