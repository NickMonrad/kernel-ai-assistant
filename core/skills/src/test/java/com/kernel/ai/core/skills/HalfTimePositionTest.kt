package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate

/**
 * #2999 review: only the one "half N" right after the reminder lead is rewritten. A "half N" anywhere else keeps its words,
 * the user's own sentence routes first, and the lead words ("please", "can you", "hey") are stripped the router's way.
 */
class HalfTimePositionTest {

    private fun route(sentence: String, clock: String = "14:00"): QuickIntentRouter.RouteResult {
        val (h, m) = clock.split(":").map { it.toInt() }
        return QuickIntentRouter(clock = { LocalDate.of(2026, 11, 27).atTime(h, m) }).route(sentence)
    }

    private fun timedParams(sentence: String, clock: String = "14:00"): Map<String, String>? =
        (route(sentence, clock) as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.params

    /** Sentences whose "half N" is not in the time position: the rewrite must leave them as they are. */
    private val notTimePosition = listOf(
        "ring at half 5", "the bus leaves at half six", "book the table at half 7", "text sam I'll be home by half 7",
        "park at half 10 street", "stop at half 5 laps", "the half 5 tonight show", "remind me to buy half 5 kilo bags",
        "remind me to tell sam at half 5 the party is on",
        "remind me at 3pm about the half 5 tonight show",
    )

    @Test
    fun `a half N outside the time position of a reminder keeps its words`() {
        for (sentence in notTimePosition) {
            assertEquals(sentence, ReminderHalfHour.asClock(sentence), sentence)
        }
    }

    /** #2999 round 3: a trailing "at half 5" after the item is not rewritten (#3035). The own time wins when there is one. */
    @Test
    fun `a trailing half after the item is not rewritten, and the own time wins`() {
        assertEquals("remind me to feed the cat at half 5", ReminderHalfHour.asClock("remind me to feed the cat at half 5"))
        assertEquals(
            "remind me at 3pm to ring mum at half 5",
            ReminderHalfHour.asClock("remind me at 3pm to ring mum at half 5"),
        )
        assertEquals("15:00", timedParams("remind me at 3pm to ring mum at half 5")?.get("time"))
        assertEquals(
            "ring mum at half 5",
            timedParams("remind me at 3pm to ring mum at half 5")?.get("item"),
        )
    }

    @Test
    fun `a rewritten sentence keeps the words after the time`() {
        assertEquals("remind me at 5:30 the bins go out", ReminderHalfHour.asClock("remind me at half 5 the bins go out"))
        assertEquals("remind me tomorrow at 5:30 to call mum", ReminderHalfHour.asClock("remind me tomorrow at half 5 to call mum"))
    }

    @Test
    fun `the user's own time wins over a half N that is not in the time position`() {
        val params = timedParams("remind me at 3 to ring at half 5")
        assertEquals("15:00", params?.get("time"), "own time: ${route("remind me at 3 to ring at half 5")}")
        assertTrue(params?.get("item")?.contains("half 5") == true, "item keeps its words: $params")
    }

    @Test
    fun `please, can you and hey before the reminder are stripped and the time is 17 30`() {
        for (lead in listOf("please ", "can you ", "hey ")) {
            val sentence = "${lead}remind me at half 5 to call mum"
            assertEquals("17:30", timedParams(sentence)?.get("time"), sentence)
        }
    }

    @Test
    fun `a leading half 5 keeps the words the own route drops (go to the gym)`() {
        val params = timedParams("remind me at half 5 go to the gym")
        assertEquals("17:30", params?.get("time"))
        assertEquals("go to the gym", params?.get("item"))
    }

    @Test
    fun `set reminder for half 5 reads 17 30`() {
        assertEquals("17:30", timedParams("set reminder for half 5 to call mum")?.get("time"))
    }

    @Test
    fun `a sentence that would drop its words is not rewritten into a reminder that loses them`() {
        val sentence = "remind me to tell sam at half 5 the party is on"
        val params = timedParams(sentence)
        if (params != null) {
            assertTrue(params["item"]?.contains("party is on") == true, "words kept: $params")
        }
    }
}
