package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate

/**
 * #2999 coordinator round 3: the trailing "at / by half N" is out of this PR. A reminder that ends in a time after its item
 * asks for the time, exactly as dev does, and keeps every word. The leading form is unchanged.
 */
class HalfTimeRound3Test {

    private fun route(sentence: String, clock: String = "14:00"): QuickIntentRouter.RouteResult {
        val (h, m) = clock.split(":").map { it.toInt() }
        return QuickIntentRouter(clock = { LocalDate.of(2026, 11, 27).atTime(h, m) }).route(sentence)
    }

    private fun timeOf(sentence: String, clock: String = "14:00"): String? =
        (route(sentence, clock) as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.params?.get("time")

    @Test
    fun `a trailing half after the item is not read as the reminder time`() {
        val sentences = listOf(
            "remind me to call mum before the shop shuts at half 5",
            "remind me to feed the cat at half 5",
            "remind me to put the bins out by half 7",
            "remind me to call mum tomorrow at half 5",
        )
        for (sentence in sentences) {
            assertEquals(sentence, ReminderHalfHour.asClock(sentence), "rewritten: $sentence")
            assertNull(timeOf(sentence), "a time was taken from the text: $sentence")
            assertTrue(route(sentence) is QuickIntentRouter.RouteResult.NeedsSlot, "asks the time: $sentence")
        }
    }

    @Test
    fun `the leading form is unchanged`() {
        assertEquals("remind me at 5:30 to feed the cat", ReminderHalfHour.asClock("remind me at half 5 to feed the cat"))
        assertEquals("remind me on friday at 5:30 to call mum", ReminderHalfHour.asClock("remind me on friday at half 5 to call mum"))
    }

    @Test
    fun `a typed clock in the same sentence wins over a trailing half`() {
        // Chat case: the own clock "3pm" is the time. The trailing "at half 5" stays in the words.
        assertEquals("15:00", timeOf("remind me at 3pm to ring mum at half 5"))
    }
}
