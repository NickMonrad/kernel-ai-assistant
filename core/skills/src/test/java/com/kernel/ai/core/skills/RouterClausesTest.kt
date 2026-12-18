package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** ADR 0023 PR (a), #2638: the clause split and the framing-first gate. Probes are listed in the PR body. */
class RouterClausesTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    private fun split(text: String) = RouterClauses.split(text)

    // ── Splits: joined requests ─────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `joined direct requests split at a connector with a head`() {
        assertEquals(
            listOf("turn on the lights", "set a timer for 10 minutes"),
            split("turn on the lights and set a timer for 10 minutes"),
        )
        assertEquals(
            listOf("add milk to my list", "set an alarm for 7"),
            split("add milk to my list and set an alarm for 7"),
        )
        assertEquals(
            listOf("add eggs to my shopping list", "set an alarm for 7"),
            split("add eggs to my shopping list, then set an alarm for 7"),
        )
    }

    @Test
    fun `lower case unpunctuated transcripts split too`() {
        assertEquals(
            listOf("turn on the lights", "set a timer for 10 minutes"),
            split("turn on the lights and set a timer for 10 minutes"),
        )
        assertEquals(listOf("stop the timer", "turn off the lights"), split("stop the timer and turn off the lights"))
    }

    @Test
    fun `polite wrappers do not stop a split`() {
        assertEquals(
            listOf("turn on the lights", "could you set a timer for 5 minutes"),
            split("turn on the lights and could you set a timer for 5 minutes"),
        )
    }

    @Test
    fun `three clauses split, a fourth gives more than the limit`() {
        assertEquals(3, split("turn on the lights, then set a timer, and play some jazz").size)
        assertEquals(4, split("turn on the lights, then set a timer, and play jazz, and call mum").size)
    }

    // ── Not joins ───────────────────────────────────────────────────────────────────────────────────────────────────

    @ParameterizedTest
    @CsvSource(
        "play Stop and Stare",
        "rock and roll",
        "salt and pepper on my list",
        "fish and chips",
        "remind me to call Mum and Dad",
        "Tom and Jerry",
        "7 a.m. and 8 p.m.",
        "add milk, bread, and play dough to the shopping list",
        "tortilla chips, beef mince, and kidney beans",
        "set a timer for 5 no 10 minutes",
    )
    fun `non-joins stay whole`(phrase: String) {
        assertEquals(1, split(phrase).size, "split: ${split(phrase)}")
    }

    @Test
    fun `abbreviations and dotted times never split`() {
        assertEquals(1, split("set an alarm at 7:30 a.m. called rugby").size)
        assertEquals(1, split("set a reminder for the 6 p.m. alarm").size)
        assertEquals(1, split("navigate to St. Heliers").size)
        assertEquals(listOf("navigate to St. Heliers", "set a timer for 5 minutes"), split("navigate to St. Heliers and set a timer for 5 minutes"))
    }

    // ── Owning and payload frames ───────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a phone number before a joined command splits only at the connector`() {
        // "text <name> <body>" owns the rest (ADR frame 9): the number and "and call mum" are one draft body, never a dial.
        assertEquals(listOf("text 021 555 1234 and call mum"), split("text 021 555 1234 and call mum"))
    }

    @ParameterizedTest
    @CsvSource(
        "text mum that I'll pick up the kids then call the dentist",
        "text mum that I'll be late and then call the dentist",
        "note that the dog needs its tablets at six. Feed it before the walk",
        "note that we need to cancel the alarm",
        "remember that the bins go out on Tuesday, then ring the landlord",
        "remind me to turn off the oven and call mum",
        "remind me to pick up the kids then call mum",
        "remind me to ring Aroha and turn off the heater",
        "remember to buy milk and stop the timer",
        "remind me to call Mum and Dad",
    )
    fun `payload and owning frames keep their rest together`(phrase: String) {
        assertEquals(1, split(phrase).size, "clauses: ${split(phrase)}")
    }

    @Test
    fun `a payload ends at a comma-led connector followed by a head`() {
        assertEquals(
            listOf("remember to buy milk", "stop the timer"),
            split("remember to buy milk, and stop the timer"),
        )
        assertEquals(
            listOf("remind me to buy milk", "stop the timer"),
            split("remind me to buy milk, and stop the timer"),
        )
    }

    @Test
    fun `a payload never splits at a bare connector`() {
        assertEquals(1, split("remember to buy milk and stop the timer").size)
        assertEquals(1, split("remind me to ring Aroha and turn off the heater").size)
    }

    @Test
    fun `a bare comma is not a separator, so a comma before a head keeps one clause`() {
        assertEquals(1, split("at 5pm, remind me to buy milk").size)
        assertEquals(1, split("remember to clear the table, set a timer for 10 minutes").size)
        assertEquals(1, split("remember to buy milk, call mum").size)
        assertEquals(2, split("remember to clear the table; set a timer for 10 minutes").size)
    }

    @Test
    fun `a conditional head never splits`() {
        assertEquals(1, split("if it rains tomorrow, then set an alarm for 6").size)
    }

    @Test
    fun `a paste over 200 characters never splits`() {
        val paste = "Add the flour, then the eggs, and whisk. Set a timer for 10 minutes and bake. " +
            "Add the sugar, and stir well. Turn the oven on and set the heat to 180 degrees for the cake. " +
            "Let it cool on a rack, then add the icing and serve with fresh cream and berries on top."
        assertTrue(paste.length > RouterClauses.PASTE_CHARS)
        assertEquals(1, split(paste).size)
    }

    // ── Gate: framing before any clause runs ────────────────────────────────────────────────────────────────────────

    private fun fallFrame(phrase: String): FallThroughFrame? =
        (router.route(phrase) as? RouteResult.FallThrough)?.frame

    @Test
    fun `a payload with a joined command falls through, never runs the command`() {
        assertEquals(FallThroughFrame.UnsafeClauses, fallFrame("remind me to buy milk, and stop the timer"))
        assertEquals(FallThroughFrame.UnsafeClauses, fallFrame("remember to buy milk, and stop the timer"))
        // A note owns the rest of the input (ADR step 2): the note is one clause and nothing is cancelled or set.
        val note = router.route("note that we need to cancel the alarm, and set a timer")
        assertTrue(note !is RouteResult.RegexMatch || note.intent.intentName !in setOf("cancel_alarm", "set_timer"), "note ran: $note")
    }

    @Test
    fun `a negated clause with a command makes the strictest verdict`() {
        assertEquals(FallThroughFrame.Negation, fallFrame("don't cancel the alarm, and set a timer for 5 minutes"))
        assertEquals(FallThroughFrame.Negation, fallFrame("set a timer for 5 minutes, and don't cancel it"))
        assertEquals(FallThroughFrame.Negation, fallFrame("don't call mum. call dad"))
        assertEquals(FallThroughFrame.Question, fallFrame("should I set an alarm? set one for 7"))
        // A bare comma or "so" is not a separator: these are one clause, so no clause gate applies (main's routing).
        assertEquals(null, fallFrame("call mum, don't text her"))
    }

    @Test
    fun `more than three clauses is UnsafeClauses`() {
        assertEquals(
            FallThroughFrame.UnsafeClauses,
            fallFrame("turn on the lights, then set a timer, and play jazz, and call mum"),
        )
    }

    @Test
    fun `a fragment beside a framed clause makes the whole input unsafe`() {
        assertEquals(FallThroughFrame.UnsafeClauses, fallFrame("good morning, and remind me to buy milk"))
        assertEquals(null, fallFrame("can't sleep. play some rain sounds"))
    }

    @Test
    fun `joined direct requests keep today's routing`() {
        val result = router.route("turn on the lights and set a timer for 10 minutes")
        assertTrue(result !is RouteResult.FallThrough || (result as RouteResult.FallThrough).frame == null)
    }

    @Test
    fun `a remember payload with a joined command is saved, never run`() {
        for (phrase in listOf("remember to buy milk and set a timer for 10 minutes", "remember to buy milk and set an alarm for 7",
            "don't forget to buy milk and set a timer for 10 minutes", "remember to buy milk and stop the timer")) {
            val result = router.route(phrase)
            assertTrue(result is RouteResult.RegexMatch && result.intent.intentName == "save_memory", "$phrase -> $result")
        }
    }

    @Test
    fun `a message body keeps its embedded command, with or without punctuation`() {
        for (phrase in listOf("text dad happy birthday and call me later", "text dad happy birthday, and call me later",
            "tell mum I'm on my way and set a timer for 10 minutes", "tell mum i'm on my way and set a timer for 10 minutes",
            "text mum on my way. Call me if you need anything", "text mum on my way Call me if you need anything")) {
            val result = router.route(phrase)
            assertTrue(result is RouteResult.RegexMatch && result.intent.intentName == "send_sms", "$phrase -> $result")
        }
    }

    @Test
    fun `a list add joined to a command never runs the list command`() {
        for (phrase in listOf("add milk to my shopping list and then set a timer for 10 minutes",
            "add milk to my list and set a timer for 5 minutes", "add eggs to my shopping list, then set an alarm for 7")) {
            val result = router.route(phrase)
            assertTrue(result is RouteResult.FallThrough, "$phrase -> $result")
        }
    }

    @Test
    fun `a single clause is not gated`() {
        assertInstanceOf(RouteResult::class.java, router.route("set a timer for 10 minutes"))
    }
}
