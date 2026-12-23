package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate

/**
 * #2999 coordinator round 2: a trailing "at / by half N" is the reminder time only when it is the time. It is not the time
 * when the item passes on a message or is a booking, or when the item stops on a hanging word.
 */
class HalfTimeRound2Test {

    private fun route(sentence: String, clock: String = "14:00"): QuickIntentRouter.RouteResult {
        val (h, m) = clock.split(":").map { it.toInt() }
        return QuickIntentRouter(clock = { LocalDate.of(2026, 11, 27).atTime(h, m) }).route(sentence)
    }

    private fun timedParams(sentence: String, clock: String = "14:00"): Map<String, String>? =
        (route(sentence, clock) as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.params

    @Test
    fun `a trailing half in a message or a booking is not the reminder time`() {
        val sentences = listOf(
            "remind me to tell mum the bus leaves at half six",
            "remind me to text sam I'll be there at half 5",
            "remind me to email the school the bus is at half 8",
            "remind me to book a table for tomorrow at half 7",
            "remind me the bus is at half 6",
            "remind me to say the party is by half 5",
        )
        // The rewrite is off for these. The router's own parse of a typed "at half six" is a separate fault (filed), not checked here.
        for (sentence in sentences) {
            assertEquals(sentence, ReminderHalfHour.asClock(sentence), "not rewritten: $sentence")
        }
    }

    @Test
    fun `a trailing half in a reminder is the time`() {
        assertEquals("17:30", timedParams("remind me to feed the cat at half 5")?.get("time"))
        assertEquals("17:30", timedParams("remind me to call mum tomorrow at half 5")?.get("time"))
        assertEquals("tomorrow", timedParams("remind me to call mum tomorrow at half 5")?.get("day"))
        assertEquals("19:30", timedParams("remind me to put the bins out by half 7")?.get("time"))
    }

    @Test
    fun `the reminder time after the lead works with on friday, pm, tonight and in the morning`() {
        assertEquals("17:30", timedParams("remind me on friday at half 5 to call mum")?.get("time"))
        assertEquals("friday", timedParams("remind me on friday at half 5 to call mum")?.get("day"))
        assertEquals("17:30", timedParams("remind me at half 5 pm to call mum")?.get("time"))
        assertEquals("17:30", timedParams("remind me at half 5 tonight to call mum")?.get("time"))
        assertEquals("5:30", timedParams("remind me at half 5 in the morning to call mum")?.get("time"))
    }

    @Test
    fun `a half in a message is kept in the item and the question is asked`() {
        val sentence = "remind me to tell sam at half 5 the party is on"
        assertEquals(sentence, ReminderHalfHour.asClock(sentence))
        val r = route(sentence)
        assertTrue(r is QuickIntentRouter.RouteResult.NeedsSlot, "asks the time: $r")
        val slot = r as QuickIntentRouter.RouteResult.NeedsSlot
        assertEquals("add_reminder", slot.intent.intentName)
        assertEquals("time", slot.missingSlot.name)
        assertEquals("tell sam at half 5 the party is on", slot.intent.params["item"], "full item: ${slot.intent.params}")
    }
}
