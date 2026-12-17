package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.IntentClassifier
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * ADR-0023 frames 9 (message), 10a and 10b (notes and list adds) and 11 (conditional), #2637. The payload of each frame
 * is read, never run: the message body, the note text, the list item and the conditional's action never reach a command.
 * A spy classifier records every call, so each framed clause can be shown never to reach it.
 */
@DisplayName("Router frames 9, 10a, 10b and 11 (#2637)")
class RouterFramesMessageTest {

    /** Matches every input with a confident intent and records the argument of each call. */
    private class SpyClassifier : IntentClassifier {
        val calls = mutableListOf<String>()
        override fun classify(input: String): IntentClassifier.Classification? {
            calls += input
            return IntentClassifier.Classification("cancel_alarm", 0.99f)
        }
    }

    private lateinit var spy: SpyClassifier
    private lateinit var router: QuickIntentRouter

    @BeforeEach
    fun setUp() {
        spy = SpyClassifier()
        router = QuickIntentRouter(classifier = spy)
    }

    private fun assertDraft(input: String, intent: String, params: Map<String, String>) {
        val result = router.route(input)
        assertTrue(result is RouteResult.RegexMatch, "'$input' should draft $intent, got $result")
        val match = (result as RouteResult.RegexMatch).intent
        assertEquals(intent, match.intentName, "intent for '$input'")
        params.forEach { (key, value) -> assertEquals(value, match.params[key], "$key for '$input'") }
        assertTrue(spy.calls.isEmpty(), "classifier was called for '$input': ${spy.calls}")
    }

    private fun assertFramed(input: String, expected: FallThroughFrame) {
        val result = router.route(input)
        assertTrue(result is RouteResult.FallThrough, "'$input' should fall through, got $result")
        val fall = result as RouteResult.FallThrough
        assertEquals(expected, fall.frame, "frame for '$input'")
        assertNull(fall.bestGuess, "a framed fall-through has no best guess for '$input'")
        assertTrue(spy.calls.isEmpty(), "classifier was called for framed input '$input': ${spy.calls}")
    }

    @Test
    fun `a text with a body drafts a message and the body never runs`() {
        assertDraft(
            "text mum that I'll cancel the alarm", "send_sms",
            mapOf("contact" to "mum", "message" to "I'll cancel the alarm"),
        )
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = ["tell Sarah to set an alarm for 6", "ask Sarah to set an alarm for 6", "text Sarah saying set an alarm for 6"])
    fun `a tell or ask to a named person drafts a text`(input: String) {
        assertDraft(input, "send_sms", mapOf("contact" to "Sarah", "message" to "set an alarm for 6"))
    }

    @Test
    fun `fresh wordings draft a text to the named person`() {
        assertDraft("text Aroha that I'm running late", "send_sms", mapOf("contact" to "Aroha", "message" to "I'm running late"))
        assertDraft("message Sam to grab milk", "send_sms", mapOf("contact" to "Sam", "message" to "grab milk"))
        assertDraft("text Nikau I'll cancel the alarm", "send_sms", mapOf("contact" to "Nikau", "message" to "I'll cancel the alarm"))
    }

    @Test
    fun `a text with no keyword to a named person still drafts`() {
        assertDraft("text Sarah hey are you free", "send_sms", mapOf("contact" to "Sarah", "message" to "hey are you free"))
    }

    @Test
    fun `an email that to a named person keeps the body and asks for the subject`() {
        val result = router.route("email Aroha that the report is late")
        assertTrue(result is RouteResult.NeedsSlot, "got $result")
        val slot = result as RouteResult.NeedsSlot
        assertEquals("send_email", slot.intent.intentName)
        assertEquals("the report is late", slot.intent.params["body"])
        assertEquals("subject", slot.missingSlot.name)
        assertTrue(spy.calls.isEmpty())
    }

    @Test
    fun `a text with no recipient asks who, and the body still never runs`() {
        val result = router.route("tell someone to set an alarm for 6")
        assertTrue(result is RouteResult.NeedsSlot, "got $result")
        assertEquals("send_sms", (result as RouteResult.NeedsSlot).intent.intentName)
        assertEquals("contact", result.missingSlot.name)
        assertEquals("set an alarm for 6", result.intent.params["message"])
        assertTrue(spy.calls.isEmpty())
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = ["tell the plumber I'm running late", "tell Nikau dinner's ready", "ask Mum what time she's coming"])
    fun `a message head with a clause and no keyword is framed and runs nothing`(input: String) {
        assertFramed(input, FallThroughFrame.Message)
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = ["tell me a joke", "tell me about Wellington", "ask me later", "ask Jandal what time it is", "can you tell me the weather"])
    fun `tell me, ask me and ask Jandal are not message heads`(input: String) {
        val result = router.route(input)
        assertTrue(!(result is RouteResult.FallThrough && result.frame == FallThroughFrame.Message), "'$input' framed as a message: $result")
        val intent = (result as? RouteResult.RegexMatch)?.intent?.intentName
        assertTrue(intent != "send_sms" && intent != "send_email", "'$input' drafted a message: $result")
    }

    @Test
    fun `tell me the time is the time command`() {
        assertDraft("tell me the time", "get_time", emptyMap())
    }

    @Test
    fun `save a note to cancel the alarm keeps the text as a note`() {
        assertDraft("save a note to cancel the alarm", "create_note", mapOf("content" to "cancel the alarm"))
    }

    @Test
    fun `write down and make a note keep the text as a note`() {
        assertDraft("write down turn off the heater", "create_note", mapOf("content" to "turn off the heater"))
        assertDraft("make a note to stop the timer", "create_note", mapOf("content" to "stop the timer"))
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = ["write down anything", "save a note about something"])
    fun `a placeholder note keeps the older path and asks what to write`(input: String) {
        val result = router.route(input)
        assertTrue(!(result is RouteResult.RegexMatch && result.intent.params["content"] in setOf("anything", "something")), "got $result")
        assertTrue(spy.calls.isEmpty())
    }

    @Test
    fun `add a command to a named list adds it as an item and never runs it`() {
        assertDraft("add cancel the alarm to my to-do list", "add_to_list", mapOf("item" to "cancel the alarm", "list_name" to "to-do list"))
    }

    @Test
    fun `a conditional is a framed Conditional fall-through and its action never runs`() {
        assertFramed("if it rains tomorrow set an alarm for 6", FallThroughFrame.Conditional)
        assertFramed("when I get back from the beach set an alarm for seven", FallThroughFrame.Conditional)
        assertFramed("once you've finished, turn on the lights", FallThroughFrame.Conditional)
    }

    @Test
    fun `when is my next alarm is not a conditional`() {
        val result = router.route("when is my next alarm")
        assertTrue(!(result is RouteResult.FallThrough && result.frame == FallThroughFrame.Conditional), "got $result")
    }
}
