package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.IntentClassifier
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration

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

    /** The pre-PR router (debug bypass on): the oracle for what main did. */
    private val prePr: QuickIntentRouter by lazy { QuickIntentRouter(classifier = spy, frameBypass = { true }) }

    private fun describe(r: RouteResult): String = when (r) {
        is RouteResult.RegexMatch -> "RegexMatch:${r.intent.intentName}"
        is RouteResult.NeedsSlot -> "NeedsSlot:${r.intent.intentName}"
        is RouteResult.FallThrough -> "FallThrough:${r.frame}"
        else -> r::class.simpleName ?: "?"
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
            "text mum saying I'll switch off the 7 o'clock alarm", "send_sms",
            mapOf("contact" to "mum", "message" to "I'll switch off the 7 o'clock alarm"),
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

    @Test
    fun `tell or ask to a recipient with a clause body drafts the message`() {
        assertDraft("tell the plumber I'm running late", "send_sms", mapOf("contact" to "the plumber", "message" to "I'm running late"))
        assertDraft("tell Nikau dinner's ready", "send_sms", mapOf("contact" to "Nikau", "message" to "dinner's ready"))
        assertDraft("ask Mere if she wants pizza", "send_sms", mapOf("contact" to "Mere", "message" to "if she wants pizza"))
        assertDraft("tell Sam happy birthday", "send_sms", mapOf("contact" to "Sam", "message" to "happy birthday"))
        assertDraft("tell Sarah good morning", "send_sms", mapOf("contact" to "Sarah", "message" to "good morning"))
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = ["tell Sarah cancel the alarm", "ask Nikau turn off the lights", "tell liam unlock the door", "tell sarah cancel the alarm"])
    fun `tell or ask to a recipient with a body that is not a clause is framed and runs nothing`(input: String) {
        assertFramed(input, FallThroughFrame.Message)
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = ["tell Siri to set an alarm for 6", "ask Alexa to set a timer"])
    fun `a named assistant is never a recipient and its body never runs`(input: String) {
        assertFramed(input, FallThroughFrame.Message)
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = ["text size bigger", "text the font bigger", "text messages from mum", "message notifications off", "tell stories about dogs", "text the group chat"])
    fun `a head with no recipient that parses never drafts a message`(input: String) {
        val result = router.route(input)
        val intent = (result as? RouteResult.RegexMatch)?.intent?.intentName ?: (result as? RouteResult.NeedsSlot)?.intent?.intentName
        assertTrue(intent != "send_sms" && intent != "send_email", "'$input' drafted a message: $result")
    }

    @Test
    fun `a two-word recipient needs its second word capitalised`() {
        assertDraft("text Aunt Mary I'm late", "send_sms", mapOf("contact" to "Aunt Mary", "message" to "I'm late"))
        assertDraft("text mum running late", "send_sms", mapOf("contact" to "mum", "message" to "running late"))
    }

    @Test
    fun `lowercase recipients with a clause body draft and never run the body`() {
        assertDraft("text sarah I'm running late", "send_sms", mapOf("contact" to "sarah", "message" to "I'm running late"))
        assertDraft("text liam running late", "send_sms", mapOf("contact" to "liam", "message" to "running late"))
        assertDraft("text sam cancel my alarm", "send_sms", mapOf("contact" to "sam", "message" to "cancel my alarm"))
        assertDraft("message sarah stop the timer", "send_sms", mapOf("contact" to "sarah", "message" to "stop the timer"))
    }

    @Test
    fun `a lowercase two-word name is not split into a recipient`() {
        val result = router.route("text aunt mary I'm late")
        val drafted = (result as? RouteResult.RegexMatch)?.intent?.intentName == "send_sms" ||
            (result as? RouteResult.NeedsSlot)?.intent?.intentName == "send_sms"
        assertTrue(!drafted, "'text aunt mary' drafted to 'aunt': $result")
        assertTrue(spy.calls.isEmpty())
    }

    @Test
    fun `a text with a phone number drafts to the number`() {
        assertDraft("text 021 555 1234 running late", "send_sms", mapOf("contact" to "021 555 1234", "message" to "running late"))
    }

    @Test
    fun `a text to a named person with a clause body drafts`() {
        assertDraft("text Sarah I'm running late", "send_sms", mapOf("contact" to "Sarah", "message" to "I'm running late"))
    }

    @Test
    fun `a condition with a named or nobody's subject is a conditional`() {
        assertFramed("if Sarah calls cancel the alarm", FallThroughFrame.Conditional)
        assertFramed("when mum gets home turn on the lights", FallThroughFrame.Conditional)
        assertFramed("if nobody's home turn off the lights", FallThroughFrame.Conditional)
        assertFramed("turn off the lights if nobody's home", FallThroughFrame.Conditional)
        assertFramed("when dad arrives unlock the door", FallThroughFrame.Conditional)
        assertFramed("if liam rings cancel the alarm", FallThroughFrame.Conditional)
        assertFramed("when liam rings, cancel the alarm", FallThroughFrame.Conditional)
        assertFramed("when sarah gets home turn on the lights", FallThroughFrame.Conditional)
        assertFramed("if you get home, turn on the lights", FallThroughFrame.Conditional)
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = ["if no one's home turn off the heater", "if no one is home turn off the heater", "turn off the heater if no one's home", "if no-one is home turn off the heater"])
    fun `no one is a condition subject`(input: String) {
        assertFramed(input, FallThroughFrame.Conditional)
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = [
        "if Sarah calls please cancel the alarm",
        "if Sarah calls, please cancel the alarm",
        "when mum gets home could you turn on the lights",
        "if it rains can you set an alarm for 6",
        "if liam rings would you turn off the heater",
        "if no one's home please turn off the heater",
        "when the kids are asleep please turn the lights off",
        "when the baby's asleep would you please turn off the lights",
        "after the movie ends please turn on the lights",
        "if mum says that's ok turn on the lights",
        "if it's not too much trouble for mum turn on the lights",
        "if it's possible that it rains set an alarm for 6",
        "if it rains then please set an alarm for 6",
        "cancel the alarm if Sarah calls please",
        "turn off the heater if no one's home please",
    ])
    fun `a real condition with a politeness word after its subject stays a conditional and never runs`(input: String) {
        assertFramed(input, FallThroughFrame.Conditional)
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = ["set an alarm for 6 if you can", "turn on the torch if you don't mind", "turn on the lights if you could", "play some music if you want", "when you're ready set an alarm for 6", "once you get a chance turn on the lights", "when you get a sec play some music", "if you get a sec set a timer for 5 minutes", "turn off the lights if you'd like", "if possible please turn on the lights", "when ready please set a timer for 5 minutes", "if possible could you turn on the lights", "if that's ok turn on the lights", "if you would turn on the lights", "if you please turn on the lights", "when you're able turn on the lights", "when you're done turn on the lights", "when you're done set a timer for 5 minutes", "if it's not too much trouble turn on the lights"])
    fun `a polite if or when is not a condition and the command still runs as on main`(input: String) {
        val result = router.route(input)
        assertTrue(!(result is RouteResult.FallThrough && result.frame == FallThroughFrame.Conditional), "'$input' is framed: $result")
        assertEquals(describe(prePr.route(input)), describe(result), "outcome for '$input' must match the pre-PR router")
    }

    /** Classifier that never matches: a fall-through here is a fall-through to the model, not a classifier run. */
    private val silentRouter: QuickIntentRouter by lazy {
        QuickIntentRouter(classifier = object : IntentClassifier {
            override fun classify(input: String): IntentClassifier.Classification? = null
        })
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = [
        "text reminders on", "text notifications on", "text alerts on", "message mode on",
        "text now I'm running late", "text again I'm late", "message again running late", "text quickly I'm outside",
        "text later cancel my alarm", "message back stop the timer",
    ])
    fun `adverbs and settings nouns are never recipients, so nothing drafts and nothing runs`(input: String) {
        val result = silentRouter.route(input)
        assertTrue(result is RouteResult.FallThrough, "'$input' should fall through to the model, got $result")
        assertNull((result as RouteResult.FallThrough).bestGuess, "'$input' has a best guess")
    }

    @Test
    fun `a bare list add with a command item asks for the list and never runs the command`() {
        val result = router.route("put cancel the alarm on my list")
        assertTrue(result is RouteResult.NeedsSlot, "got $result")
        assertEquals("add_to_list", (result as RouteResult.NeedsSlot).intent.intentName)
        assertEquals("list_name", result.missingSlot.name)
        assertTrue(spy.calls.isEmpty())
    }

    @Test
    fun `a named list keeps its name for creation`() {
        val result = router.route("add call mum to my to-do list")
        assertTrue(result is RouteResult.RegexMatch, "got $result")
        val params = (result as RouteResult.RegexMatch).intent.params
        assertEquals("to-do list", params["list_name"])
        assertEquals("to-do", params["list_name_for_creation"])
        assertEquals("call mum", params["item"])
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
        assertFramed("when I'm back home, switch off the 8 o'clock alarm", FallThroughFrame.Conditional)
        assertFramed("once you've finished, turn on the lights", FallThroughFrame.Conditional)
        assertFramed("set an alarm for 6 if it rains", FallThroughFrame.Conditional)
        assertFramed("remind me at 5 to call the bank if it's open", FallThroughFrame.Conditional)
    }

    // #3378: a condition inside a reason after a complete alarm or reminder request must not block the command.
    @Test
    fun `alarm or reminder with a reason containing if is not framed as conditional`() {
        for (input in listOf(
            "set an alarm for 6 am my boss will be annoyed if I'm late",
            "set an alarm for 6 am. My boss will be annoyed if I'm late",
            "remind me at 5 to call the bank they close early if it's quiet",
        )) {
            val result = router.route(input)
            assertTrue(!(result is RouteResult.FallThrough && result.frame == FallThroughFrame.Conditional), "'$input' is framed: $result")
        }
    }

    @Test
    fun `when is my next alarm is not a conditional`() {
        val result = router.route("when is my next alarm")
        assertTrue(!(result is RouteResult.FallThrough && result.frame == FallThroughFrame.Conditional), "got $result")
    }

    // ── #2806: "saying" is the keyword, never a recipient ───────────────────────────────────────────────────────

    private fun assertAsks(input: String, intent: String, missing: String, params: Map<String, String>) {
        val result = router.route(input)
        assertTrue(result is RouteResult.NeedsSlot, "'$input' should ask, got $result")
        val slot = result as RouteResult.NeedsSlot
        assertEquals(intent, slot.intent.intentName, "intent for '$input'")
        assertEquals(missing, slot.missingSlot.name, "slot asked for '$input'")
        assertEquals(params, slot.intent.params, "params for '$input'")
        assertTrue(spy.calls.isEmpty(), "classifier was called for '$input': ${spy.calls}")
    }

    private fun assertToModel(input: String) {
        val result = router.route(input)
        assertTrue(result is RouteResult.FallThrough, "'$input' should go to the model, got $result")
        assertNull((result as RouteResult.FallThrough).frame, "frame for '$input'")
        assertTrue(spy.calls.isEmpty(), "classifier was called for '$input': ${spy.calls}")
    }

    @Test
    fun `a text saying something to mum drafts to mum`() {
        assertDraft("text saying hello to mum", "send_sms", mapOf("contact" to "mum", "message" to "hello"))
        assertDraft("Text saying hello to Mum.", "send_sms", mapOf("contact" to "Mum", "message" to "hello"))
        assertDraft("can you text saying thanks for dinner to my boss", "send_sms", mapOf("contact" to "my boss", "message" to "thanks for dinner"))
        assertDraft("message saying hi, to nana", "send_sms", mapOf("contact" to "nana", "message" to "hi"))
        // The last "to" names the recipient, and a command in the body never runs.
        assertDraft("text saying I'm taking the dog to the vet to dad", "send_sms", mapOf("contact" to "dad", "message" to "I'm taking the dog to the vet"))
        assertDraft("text saying cancel the alarm to mum", "send_sms", mapOf("contact" to "mum", "message" to "cancel the alarm"))
        assertAsks("email saying the report is late to my boss", "send_email", "subject", mapOf("contact" to "my boss", "body" to "the report is late"))
    }

    @Test
    fun `a message saying something with no recipient asks who`() {
        assertAsks("message saying hi", "send_sms", "contact", mapOf("message" to "hi"))
        assertAsks("text saying i'll be ten minutes late", "send_sms", "contact", mapOf("message" to "i'll be ten minutes late"))
        assertAsks("text saying turn off the lights", "send_sms", "contact", mapOf("message" to "turn off the lights"))
        assertAsks("email saying the report is late", "send_email", "contact", mapOf("body" to "the report is late"))
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = [
        "text saying i'm outside to hana", "text saying I'm heading to Hamilton", "text saying I'm off to work", "text saying I'm on my way to the dentist",
        "text saying hi to mum and dad", "text saying I need to go now", "text saying", "email saying", "text saying to mum",
    ])
    fun `a saying message whose to may not name the recipient goes to the model`(input: String) {
        assertToModel(input)
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = [
        "text me when the timer ends", "can you text me when the washing is done", "text me once dinner's ready", "sms me as soon as the oven is hot",
        "email me when the timer ends",
    ])
    fun `the words that say when to text me are not the message`(input: String) {
        assertFramed(input, FallThroughFrame.Conditional)
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = [
        "email me the notes", "email me my shopping list", "email myself a reminder to buy milk", "email us the recipe", "email me tomorrow about the rent",
        "message me back saying ok", "text me back saying ok", "email me back saying ok",
    ])
    fun `what to send me is never part of the contact`(input: String) {
        assertToModel(input)
    }

    @Test
    fun `a request the router can answer is still answered after email me`() {
        assertDraft("email me the weather", "get_weather", emptyMap())
        assertDraft("email me the battery level", "get_battery", emptyMap())
        assertDraft("email me how long is left on my timer", "get_timer_remaining", emptyMap())
    }

    @Test
    fun `a self send and an email with its own slots keep their route`() {
        assertDraft("text me buy milk", "send_sms", mapOf("contact" to "myself", "message" to "buy milk"))
        assertDraft("text me saying wake up", "send_sms", mapOf("contact" to "myself", "message" to "wake up"))
        assertDraft("text mum when you get home call me", "send_sms", mapOf("contact" to "mum", "message" to "when you get home call me"))
        assertAsks("email me about the meeting", "send_email", "body", mapOf("contact" to "me", "subject" to "the meeting"))
        assertAsks("email me saying buy milk", "send_email", "subject", mapOf("contact" to "myself", "body" to "buy milk"))
        assertAsks("email myself a note saying buy milk", "send_email", "subject", mapOf("contact" to "myself", "body" to "buy milk"))
        assertAsks("email me and mum about the trip", "send_email", "body", mapOf("contact" to "me and mum", "subject" to "the trip"))
        assertAsks("email me", "send_email", "subject", mapOf("contact" to "me"))
        assertAsks("email dad about the car", "send_email", "body", mapOf("contact" to "dad", "subject" to "the car"))
        assertAsks("send a message saying hi", "send_sms", "contact", mapOf("message" to "hi"))
    }

    @Test
    fun `a long saying message is read in linear time`() {
        val long = "text saying " + "go to the shop and then to   the beach ".repeat(400)
        assertTimeoutPreemptively(Duration.ofSeconds(5)) {
            RouterFrames.messageFrame(long)
            RouterFrames.messageFrame("text saying hi" + " ".repeat(8000) + "to" + " ".repeat(8000) + "x")
            RouterFrames.conditional("text me when " + "the timer ends ".repeat(600))
        }
    }

    @Test
    fun `a command beside a message that only the model can read still runs`() {
        listOf(
            "set a timer for 5 minutes and text me when it's done" to "set_timer",
            "turn on the torch and email me the notes" to "toggle_flashlight_on",
            "turn on the torch and text saying i'm outside to hana" to "toggle_flashlight_on",
        ).forEach { (input, intent) ->
            val result = router.route(input)
            assertTrue(result is RouteResult.Clauses, "'$input' got $result")
            val (command, message) = (result as RouteResult.Clauses).clauses
            assertEquals("RegexMatch:$intent", describe(command.result), input)
            assertTrue(message.result is RouteResult.FallThrough, "'$input' got $message")
        }
    }

    @Test
    fun `a call for help beside a message for the model still says what is not done`() {
        listOf("call 111 and text me when they come" to "text me when they come", "call 111 and text saying i'm outside to hana" to "text saying i'm outside to hana")
            .forEach { (input, left) ->
                val result = router.route(input)
                assertTrue(result is RouteResult.Clauses, "'$input' got $result")
                assertEquals(listOf("RegexMatch:make_call"), (result as RouteResult.Clauses).clauses.map { describe(it.result) }, input)
                assertTrue(result.skipped.single().contains(left), "'$input' got ${result.skipped}")
            }
    }
}
