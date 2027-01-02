package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDateTime

/** #3295: a short request routes the same with and without the punctuation that speech recognition puts at its end. */
class BareRequestPunctuationRouterTest {

    private val router = QuickIntentRouter(clock = { LocalDateTime.of(2026, 12, 14, 9, 0) })

    /** What runs or is asked, without the input text that a fall-through carries. */
    private fun outcome(phrase: String): String = when (val result = router.route(phrase)) {
        is RouteResult.RegexMatch -> "run ${result.intent}"
        is RouteResult.NeedsSlot -> "ask ${result.missingSlot.name} ${result.intent}"
        is RouteResult.FallThrough -> "model ${result.frame}"
        else -> result.toString()
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Set alarm", "Create an alarm", "Set me an alarm", "Set up an alarm", "Set another alarm", "Set a new alarm", "Set a timer", "Start a timer", "Set a reminder", "Remind me", "Cancel my alarm",
            "Cancel the timer", "Stop the timer", "Make a list", "Create a new list", "Add milk to my list", "Put eggs on the list",
            "Chuck bread on my list", "Add to my list", "Add to my shopping list", "Send a text", "Text someone", "Send an email", "Email someone",
            "Make a call", "Call someone", "Launch an app", "Start my workout playlist", "Play next", "Turn off the music", "Skip back", "Take a note",
            "Write something down", "Remember something", "Set do not disturb on", "Set do not disturb off", "Start the hotspot",
            "Show my important dates", "What's nearby",
        ],
    )
    fun `closing punctuation changes nothing, with or without a polite start`(request: String) {
        for (lead in listOf("", "Can you ", "Could you please ", "I want to ", "I'd like to ", "Hey Jandal, ")) {
            val phrase = lead + if (lead.isEmpty()) request else request.replaceFirstChar(Char::lowercase)
            val expected = outcome(phrase)
            assertTrue(!expected.startsWith("model"), "$phrase goes to the model")
            for (end in listOf(".", "!", "?", "...", "\u2026", " .")) assertEquals(expected, outcome(phrase + end), phrase + end)
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["Skip", "Unmute", "Louder", "Torch", "Battery", "Email"])
    fun `one word with a full stop is the request, and with a question mark it is not`(word: String) {
        assertEquals(outcome(word), outcome("$word."))
        assertEquals("model null", outcome("$word?"))
        assertEquals(outcome(word), outcome("Can you ${word.lowercase()}?"))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Did you delete an alarm", "How do I set an alarm", "Don't set an alarm", "Do not set an alarm", "Should I set an alarm", "Who set an alarm",
            "I set an alarm", "Did you send a text", "How do I make a list", "Don't make a list", "Don't make a call", "Don't skip", "How do I mute",
            "Do you remember something",
        ],
    )
    fun `a real question, a refusal and a statement still run and ask nothing`(phrase: String) {
        for (end in listOf("", ".", "?", "!")) assertTrue(outcome(phrase + end).startsWith("model"), phrase + end)
    }

    /** The frame must stay null: a framed turn is read-only, and then the model could not set the alarm for 6. */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "I need to be up at 6. Set alarm.", "I need to be up at 6. Set me an alarm.", "I need to be up at 6. Set up an alarm", "The baby is asleep. Skip.",
            "The baby's asleep. Turn off the music.", "We need milk. Add milk to my list.", "I'm tired. Louder.",
        ],
    )
    fun `beside a statement the model gets the whole message and may act`(message: String) {
        assertEquals("model null", outcome(message))
    }

    @ParameterizedTest
    @ValueSource(strings = ["Good morning. %s", "Hi there. %s", "Thanks for that. %s", "%s Thanks.", "%s Good morning."])
    fun `a greeting or thanks beside one bare request is set aside`(message: String) {
        for (request in listOf("Set alarm.", "Set me an alarm.", "Skip.", "Make a list.", "Turn off the music.")) {
            assertEquals(outcome(request), outcome(message.format(request)), message.format(request))
        }
    }

    @Test
    fun `beside another request both are read`() {
        val result = router.route("Turn on the torch. Make a list.") as RouteResult.Clauses
        assertEquals("list_name", (result.clauses.last().result as RouteResult.NeedsSlot).missingSlot.name)
    }

    @ParameterizedTest
    @ValueSource(strings = ["Remember something. Actually, don't.", "Remember something. Never mind.", "Remember something. No, don't save that."])
    fun `a save that is taken back saves nothing`(message: String) {
        val result = router.route(message) as RouteResult.Clauses
        assertTrue(result.clauses.isEmpty() && result.skipped.isNotEmpty(), message)
    }

    @Test
    fun `an alarm that has its time keeps it`() {
        assertEquals(outcome("Set an alarm for 7 am"), outcome("Set an alarm for 7 am."))
        assertTrue(outcome("Set an alarm for 7 am.").startsWith("run"))
    }

    @Test
    fun `the closing punctuation helper`() {
        assertEquals("create an alarm", RouterLeads.withoutClosingPunctuation("create an alarm ?!", politeQuestion = false))
        assertEquals("skip", RouterLeads.withoutClosingPunctuation("skip?", politeQuestion = true))
        assertNull(RouterLeads.withoutClosingPunctuation("skip?", politeQuestion = false))
        assertNull(RouterLeads.withoutClosingPunctuation("skip ", politeQuestion = false))
        assertNull(RouterLeads.withoutClosingPunctuation("...", politeQuestion = false))
    }
}
