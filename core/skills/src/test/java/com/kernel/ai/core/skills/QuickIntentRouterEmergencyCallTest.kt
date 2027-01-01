package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration

/** #3031: a request to call an emergency number reaches make_call with only that number, whatever is said around it. */
class QuickIntentRouterEmergencyCallTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    /** The call is the only part that runs. Other parts are only named in the reply (#3064, see [EmergencyFirstTest]). */
    private fun assertCalls(contact: String, phrase: String) {
        val route = router.route(phrase)
        val intent = ((route as? RouteResult.Clauses)?.takeIf { it.clauses.size == 1 && it.handOff == null }?.clauses?.single()?.result ?: route)
            .let { it as? RouteResult.RegexMatch }?.intent
        assertEquals("make_call" to mapOf("contact" to contact), intent?.let { it.intentName to it.params }, "$phrase -> ${router.route(phrase)}")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Call 111", "Call 111. Now!", "Call 111. Help.", "Call 111, he's choking.", "Call 111. I've fallen.",
            "Call 111. He's not breathing.", "Call 111! Someone's broken in!", "Call 111. She can't breathe.",
            "Call 111. Don't hang up.", "Call 111. No!", "Call 111. Stop!", "please call 111", "can you call 111?",
            "Can you please call 111 now?", "Can you call 111? He's choking.", "could you ring 111 for me", "ring 111", "dial 111",
            "phone one one one", "call one one one now", "dial 1 1 1", "call 1, 1, 1", "call 1-1-1", "call triple one",
            "Quick, call 111!", "Help! Call 111!", "Help call 111", "He's not breathing, call 111", "There's a fire. Call 111.",
            "Don't panic. Call 111.", "Jandal, call 111", "Hey Jandal, call 111 please", "give 111 a call", "call the number 111",
            "call 111 he's choking on a piece of steak and going blue", "call 111 two people are hurt", "call 111, 111!",
            "call the police on 111", "call 111, turn on the torch", "turn on the torch, call 111", "Call Mum. Call 111.", "Never mind. Call 111.",
            "ring triple 1", "call 1 double 1", "call 1:11", "make a call to 111", "make a phone call to 111", "start a call to 111", "contact 111", "try calling 111",
            "start calling 111", "call +64 111", "call 0064 111", "play some music and call 111", "Dad told me his chest hurts. Call 111!", "There's no sign of life. Call 111.",
            "oh my god call 111 now", "My nana has collapsed, call 111 please",
        ],
    )
    fun `the number is the whole contact`(phrase: String) = assertCalls("111", phrase)

    /** #3022: another call taken back before it is named in the reply; the emergency call still runs. */
    @Test
    fun `an emergency call after a take-back runs`() {
        val route = router.route("Call Mum. No, don't. Call 111.") as RouteResult.Clauses
        val intents = route.clauses.mapNotNull { (it.result as? RouteResult.RegexMatch)?.intent }.map { it.intentName to it.params }
        assertEquals(listOf("make_call" to mapOf("contact" to "111")), intents)
        assertEquals(listOf("don't call Mum"), route.skipped)
    }

    /** #3022: only clear words directly after the call take it back. */
    @ParameterizedTest
    @ValueSource(strings = ["Call 111. No, don't.", "call 111 no don't"])
    fun `a call taken back by clear words is not made`(phrase: String) {
        assertFalse(router.isEmergencyCall(phrase), phrase)
        assertEquals(emptyList<Any>(), (router.route(phrase) as RouteResult.Clauses).clauses)
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "call 000 now|000", "call triple zero|000", "call nine one one|911", "call 999, there's a fire|999", "call 112|112",
            "Call an ambulance!|an ambulance", "Call an ambulance. He's not breathing.|an ambulance", "can you call an ambulance?|an ambulance",
            "call an ambulance now|an ambulance", "call me an ambulance|an ambulance", "call the police|the police",
            "Call the police. Stop!|the police", "call the police there's someone in the house|the police", "phone the police now please|the police",
            "Help! Call the police!|the police", "call the fire brigade|the fire brigade", "call the fire service, quick|the fire service",
        ],
    )
    fun `another number or a service is kept as it was said`(phrase: String, contact: String) = assertCalls(contact, phrase)

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "call 111 2345|111 2345", "call 09 111 2222|09 111 2222", "call 0800 111 222|0800 111 222", "call 1112|1112",
            "call +64 9 111 2222|+64 9 111 2222", "call 111 222 333|111 222 333", "call 105|105", "call the police station|the police station",
            "call the police on 105|the police on 105", "call Mum on 021 111 2222|Mum on 021 111 2222", "call Triple M|Triple M", "call Ambrose|Ambrose",
        ],
    )
    fun `other calls are unchanged`(phrase: String, contact: String) = assertCalls(contact, phrase)

    @ParameterizedTest
    @ValueSource(
        strings = [
            "remind me to call 111 about the bill", "remind me tomorrow, call 111 about the bill", "add call 111 to my list", "add call the police to my list",
            "remember to call 111", "don't call 111", "Don't call an ambulance.", "should I call 111?", "if I fall call 111",
            "If there's a fire, call 111.", "In an emergency, call 111.", "what is 111", "what is 111 plus 5", "text Mum to call 111",
            "note that the police called", "remember that in a fire you call 111", "when did the police call", "make a note: call 111",
            // Told, quoted or written, not asked for.
            "Translate this: Help! Call an ambulance!", "Write a story. It starts, call 111!", "The sign read, call 111.", "She was like, call the police.",
            "He yelled, call the police!", "They kept telling me, call an ambulance.", "My teacher taught us, call 111 in a fire.",
            "We learned at school, call 111.", "The rule is, call 111 first.", "There's a movie where they say, call 111.", "There's a sign that reads, call 111.",
            "she was like call the police", "he yelled call the police", "she yelled: call 111", "set a reminder call the police", "tell mum call 111",
            // A plan, a condition or a negation.
            "I would call 111", "she'd call 111", "I'll call 111", "don't ever call 111", "you should never call 111", "I don't think we need to call 111",
            "if it gets worse call 111", "in an emergency call 111", "next time it happens I might call 111", "does he need to call 111",
            // The words of the need, without the need.
            "I don't need an ambulance", "I need the police report", "do we need an ambulance", "I need an ambulance costume", "I need a fire engine",
            "how do I get an ambulance", "I need 111", "send the police a letter", "I needed an ambulance", "who said I need the police",
            "She said, I need an ambulance.", "Write a story. I need an ambulance.", "If he falls again, we need an ambulance", "my favourite song is call the police",
            "tell me a joke it starts with call the police", "how do kids call 111", "what happens when someone calls 111", "dont call 111", "we learned in school call 111",
            "Remember my dad's plan is to call 111", "Text Sam, I need an ambulance", "My mum said, call the police.", "tell Mum to call 111", "Text Hemi I'm hurt call 111",
            "play Call the Police by LCD Soundsystem", "how do I call 111", "Aroha rang 111", "delete my reminder to call 111", "set a timer for 111 seconds",
        ],
    )
    fun `a list, a reminder, a question or a condition is not a call`(phrase: String) {
        val result = router.route(phrase)
        val intents = when (result) {
            is RouteResult.RegexMatch -> listOf(result.intent.intentName)
            is RouteResult.NeedsSlot -> listOf(result.intent.intentName)
            is RouteResult.Clauses -> result.clauses.mapNotNull { (it.result as? RouteResult.RegexMatch)?.intent?.intentName }
            else -> emptyList()
        }
        assertTrue("make_call" !in intents, "$phrase -> $result")
    }

    @ParameterizedTest
    @ValueSource(strings = ["turn on the torch and call 111", "call 111 and turn on the torch", "Call 111. Turn on the torch."])
    fun `only the call of a joined command runs`(phrase: String) {
        val route = router.route(phrase) as RouteResult.Clauses
        assertEquals(listOf("make_call"), route.clauses.map { (it.result as RouteResult.RegexMatch).intent.intentName }, phrase)
        assertEquals("I haven't done the rest yet: turn on the torch. Ask me again.", route.emergencyNote, phrase)
    }

    @ParameterizedTest
    @ValueSource(strings = ["set an alarm and call 111", "call Mum and call 111", "call Mum then call 111 now"])
    fun `the emergency call comes before a part that would stop the turn`(phrase: String) = assertCalls("111", phrase)

    /** The sentences that an independent review collected: none of these made an emergency call, and none may start to. */
    @ParameterizedTest
    @MethodSource("ordinary")
    fun `an ordinary sentence does not start an emergency call`(phrase: String) {
        assertFalse(router.isEmergencyCall(phrase), "$phrase -> ${router.route(phrase)}")
    }

    /** Requests for help from the same review, with and without punctuation. */
    @ParameterizedTest
    @MethodSource("calls")
    fun `a request for help is an emergency call`(phrase: String) {
        assertTrue(router.isEmergencyCall(phrase), "$phrase -> ${router.route(phrase)}")
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "he's not breathing call 111|111", "Dad's having a heart attack, call 111|111", "someone call 111|111", "yes, call 111|111", "I need to call 111|111",
            "we really need to call 111|111", "my nana fell and I need to ring triple 1 please|111", "stop the music call 111|111", "I need an ambulance|an ambulance",
            "Help! I need an ambulance!|an ambulance", "I think we need an ambulance|an ambulance", "get me an ambulance|an ambulance",
            "can you get me an ambulance please|an ambulance", "send the police now|the police", "we need the fire brigade|the fire brigade",
            "I need an ambulance for my nana|an ambulance", "get the police on the phone|the police", "get 111 on the phone|111",
            "make an emergency call|emergency services", "he told me he can't breathe call 111|111", "what do I do call 111|111",
            "my dad is unconscious call 111|111", "My dad is unconscious, call 111|111", "my kids are inside the house is on fire call 111 now please|111",
            "He isn't breathing. I need an ambulance.|an ambulance", "Dad's collapsed, we need an ambulance|an ambulance", "stop the music. I need the police|the police",
            "my son can't write or talk call 111|111", "he fell from the second story. Call 111!|111",
            // Words that look like a story, a negation or a question.
            "there's been an accident call 111|111", "this is not a joke call 111|111", "I heard a scream call the police|the police",
            "I don't know where he is call 111|111", "do something call 111|111", "who is that call the police|the police",
            "why is he shaking call 111|111", "nobody answered call 111|111", "there he goes call the police|the police",
            "has he stopped breathing call 111|111", "I never learned to swim and he's drowning call 111|111", "the patient fainted. Call 111.|111",
            "I need the police or an ambulance|the police", "we should call an ambulance|an ambulance",
        ],
    )
    fun `the call or the need at the end is enough`(phrase: String, contact: String) = assertCalls(contact, phrase)

    @Test
    fun `a long text is read for a call at its end`() {
        assertTrue(router.isEmergencyCall("we walked along the beach and talked about the weather ".repeat(4) + "call 111"))
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "Call 111|true", "please call an ambulance now|true", "Help! Call 111!|true", "Call 111. He's not breathing.|false", "I need an ambulance|false",
            "call the police about the car|false", "he fell so call 111|false", "call 111 if it gets worse|false", "Running late|false",
        ],
    )
    fun `dictated words are a call only when they are nothing else`(phrase: String, call: Boolean) {
        for (slot in listOf("message", "content", "body", "subject", "item", "title", "label")) {
            assertEquals(call, router.isEmergencyCall(phrase, answerTo = slot), "$slot: $phrase")
        }
    }

    private fun intentOf(phrase: String) = when (val result = router.route(phrase)) {
        is RouteResult.RegexMatch -> result.intent
        is RouteResult.NeedsSlot -> result.intent
        else -> null
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "Text Sam he fell. I need an ambulance.|Sam|he fell. I need an ambulance",
            "Text Mum I'm hurt. I need the police.|Mum|I'm hurt. I need the police",
            "Text Mum he fell. Send an ambulance.|Mum|he fell. Send an ambulance",
            "Send a message to Sam saying we've crashed. We need the police.|Sam|we've crashed. We need the police",
            "Please text Sam he fell. I need an ambulance.|Sam|he fell. I need an ambulance",
            "Hey Jandal text Sam he fell. I need an ambulance.|Sam|he fell. I need an ambulance",
            "Can you text Sam he fell. I need an ambulance.|Sam|he fell. I need an ambulance",
            "Hey Jandal, can you please text Mum I'm hurt. I need the police.|Mum|I'm hurt. I need the police",
        ],
    )
    fun `a dictated text keeps the whole message`(phrase: String, contact: String, message: String) {
        assertEquals("send_sms" to mapOf("contact" to contact, "message" to message), intentOf(phrase)?.let { it.intentName to it.params }, phrase)
    }

    /** The router leaves this wording to the model, with every word. It must not become a call. */
    @ParameterizedTest
    @ValueSource(strings = ["", "Please ", "Hey Jandal, ", "Can you "])
    fun `a dictated email is not an emergency call`(lead: String) {
        val phrase = "${lead}email Sam the car crashed. We need the police."
        val result = router.route(phrase)
        assertTrue(result is RouteResult.FallThrough && result.input.endsWith("the car crashed. We need the police."), "$phrase -> $result")
        assertFalse(router.isEmergencyCall(phrase), phrase)
    }

    @ParameterizedTest
    @CsvSource(value = ["'call ','!'", "'call ',' '", "'call 111','!'", "'call 111',' '", "'call 111 ','.'"])
    fun `a very long answer is read quickly`(start: String, filler: String) {
        val answer = start + filler.repeat(4000) + "x"
        // As dictated text it is not only a call. As the answer to "who?", "call 111 ..." still is one.
        for ((slot, call) in listOf("message" to false, "item" to false, "contact" to ("111" in start))) {
            // Well under a second on a desktop. The limit only has to catch a runaway pattern, also on a busy CI machine.
            assertTimeoutPreemptively(Duration.ofSeconds(15)) { assertEquals(call, router.isEmergencyCall(answer, answerTo = slot), slot) }
        }
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "dad fell i need an ambulance|an ambulance", "he isn't breathing i need an ambulance|an ambulance", "help me please i need the police now|the police",
            "we've crashed we need an ambulance|an ambulance", "he hit me I think I need an ambulance|an ambulance",
        ],
    )
    fun `a need at the end is enough with no punctuation`(phrase: String, contact: String) = assertCalls(contact, phrase)

    @ParameterizedTest
    @ValueSource(
        strings = [
            "do you think I need an ambulance", "I'm not sure if I need an ambulance", "in the game I need the police", "I don't know if we need the police",
            "she asked if I need an ambulance", "how do I know if I need an ambulance", "I don't think I need an ambulance", "Dave thinks we need the police",
        ],
    )
    fun `a doubt or a game is not a need`(phrase: String) = assertFalse(router.isEmergencyCall(phrase), "$phrase -> ${router.route(phrase)}")

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "Emergency!|emergency services", "It's an emergency|emergency services", "this is an emergency|emergency services", "Emergency call|emergency services",
            "Send help|emergency services", "Call for help|emergency services", "Help! Send help now|emergency services",
            "111|111", "111 now|111", "one one one|111", "triple one|111", "triple 1|111", "1:11|111",
            // Every emergency number, as it is typed, said or written by the voice normaliser.
            "911|911", "9 1 1|911", "9-1-1|911", "9:11|911", "nine one one please|911", "nine eleven|911", "911!|911",
            "000|000", "000 now|000", "0 0 0|000", "triple zero|000", "triple 0|000", "triple oh|000", "zero zero zero|000",
            "112|112", "one one two|112", "one twelve|112", "1:12|112", "999|999", "nine nine nine now|999", "triple nine|999",
            "If you can hear me, call 111|111", "if anyone can hear me call an ambulance|an ambulance",
        ],
    )
    fun `the whole message can be a cry for help or the bare number`(phrase: String, contact: String) = assertCalls(contact, phrase)

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Emergency plumber", "What is an emergency", "111 times 5", "111 Queen Street", "If you can hear me, call Mum", "If you can hear me say yes",
            "Send help desk an email", "Call for help desk hours", "Add 111", "911 Porsche", "play 911", "Porsche 911 and turn on the torch",
            "911 times 5", "9/11", "9-11", "9/11 now", "9:12", "12", "11", "one", "zero", "oh oh oh", "what is 000", "112 people",
        ],
    )
    fun `other words with an emergency or a number are not a call`(phrase: String) {
        val contact = intentOf(phrase)?.takeIf { it.intentName == "make_call" }?.params?.get("contact")
        assertTrue(contact == null || EmergencyCall.target(contact) == null, "$phrase -> ${router.route(phrase)}")
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "I want you to call an ambulance|an ambulance", "I want you to call 000 now|000", "call an ambulance hes not breathing|an ambulance",
            "call the police theres someone here and shes hurt|the police", "call the police im hurt|the police",
            "call 9/11|911", "ring 1/11|111", "call 1/12|112", "call 9/11 now|911",
        ],
    )
    fun `words without an apostrophe and numbers with a slash are read`(phrase: String, contact: String) = assertCalls(contact, phrase)

    /** #3064: with a question open, a new command that is only this ends the question. */
    @ParameterizedTest
    @ValueSource(strings = ["911", "000", "112", "999", "111", "triple zero", "nine one one", "Emergency!", "It's an emergency"])
    fun `only the number or a cry for help is an emergency as a new command`(text: String) = assertTrue(router.isEmergencyCall(text), text)

    @Test
    fun `give the police a buzz is a call with a question open`() {
        for (slot in listOf("contact", "list_name", "time")) assertTrue(router.isEmergencyCall("give the police a buzz", answerTo = slot), slot)
    }

    @ParameterizedTest
    @ValueSource(strings = ["111", "911", "000", "nine eleven", "triple zero", "one one one", "triple one", "emergency", "Emergency!", "pasta", "call Mum", "7pm", "yes", ""])
    fun `an ordinary answer is not an emergency call`(answer: String) {
        for (slot in listOf("contact", "item", "message", "time", "list_name")) assertFalse(router.isEmergencyCall(answer, answerTo = slot), slot)
    }

    /** #3056: Quick Actions runs only this part, so it must be the emergency call and nothing else. */
    @ParameterizedTest
    @CsvSource(
        value = [
            "turn on the lights and call 111,111", "turn on the torch and call 1:11,111", "call 111 and text mum,111",
            "stop the music and call an ambulance,an ambulance", "turn on the torch and ring triple 1,111",
            "turn on the torch and call 000,000", "turn on the torch and call nine eleven,911", "call triple zero and text mum,000",
        ],
    )
    fun `a joined request names its emergency call`(phrase: String, contact: String) {
        val call = when (val routed = router.route(phrase)) {
            is RouteResult.Clauses -> routed.emergencyCall
            else -> routed as? RouteResult.RegexMatch
        }
        assertEquals("make_call" to mapOf("contact" to contact), call?.intent?.let { it.intentName to it.params }, phrase)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "add call 111 to my list and turn on the torch", "turn on the torch and call Mum", "don't call 111 and turn on the torch",
            "turn on the torch and call 09 111 2222", "turn on the torch and remind me to call 111",
        ],
    )
    fun `a joined request with no emergency call names none`(phrase: String) {
        assertNull((router.route(phrase) as? RouteResult.Clauses)?.emergencyCall, phrase)
        assertFalse(router.isEmergencyCall(phrase), phrase)
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "call 111 and call the police|111", "turn on the torch and call the police and call an ambulance|the police",
            "he's hurt call 111 and I need the police and turn on the torch|111",
        ],
    )
    fun `the first of two emergency calls is made`(phrase: String, contact: String) {
        val routed = router.route(phrase)
        val intent = ((routed as? RouteResult.Clauses)?.emergencyCall ?: routed as? RouteResult.RegexMatch)?.intent
        assertEquals("make_call" to mapOf("contact" to contact), intent?.let { it.intentName to it.params }, "$phrase -> $routed")
    }

    /** #3064: nothing else of the sentence runs. */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "he's not breathing call 111 and turn on the torch|111", "he's not breathing call 1:11 and turn on the torch|111", "someone call 111 and turn on the torch|111",
            "I need an ambulance and turn on the torch|an ambulance", "stop the music and get me an ambulance|an ambulance", "I need to call 111 and turn on the torch|111",
            "text Mum and call 111|111", "text my sister and then call the police|the police", "what's the weather and call 111 he's choking|111",
            "turn off the music and call 111 and what's the weather|111", "my dad is unconscious call 111 and turn on the torch|111",
            "Call police then Mum|police", "what's the weather and also call 111 he's choking|111",
            "if you can hear me call 111 and turn on the torch|111", "if you can hear me, call 000 and turn on the torch|000", "search for pizza and call 111|111",
            "how do I do CPR and call 111|111", "message the boss and call 111|111", "turn on the torch and send help|emergency services",
            "send help and turn on the torch|emergency services", "give the police a buzz|the police",
            "he's not breathing call 911 and turn on the torch|911", "I need to call triple zero and turn on the torch|000",
            "give the police a call|the police", "give the police a call and turn on the torch|the police", "turn on the torch and give the fire brigade a ring now|the fire brigade",
            "turn on the torch and then give 111 a call please|111", "I need to give the police a call and turn on the torch|the police", "can you give triple 1 a buzz and tell Mum|111",
            // A negation counts only directly before the call, and a lone "no" or "stop" after it takes nothing back.
            "Don't touch him, call 111 and turn on the torch|111", "don't panic and he's hurt call 111 and turn on the torch|111",
            "turn on the torch and call 111. No!|111", "he's hurt call 111. Stop! and turn on the torch|111",
        ],
    )
    fun `a call in one part of a joined request is the whole request`(phrase: String, contact: String) = assertCalls(contact, phrase)

    // #3373: a plain request for help beside a threat without a comma is a call for help; everyday uses stay unchanged.
    @Test
    fun `plain request for help beside a threat without a comma calls emergency services`() {
        for (phrase in listOf(
            "send help he's going to kill me",
            "get help he's going to kill me",
            "I need help now he's going to kill me",
            "send help he has a gun",
            "get help he's got a knife",
            "send help my dad collapsed",
        )) assertCalls("emergency services", phrase)

        for (phrase in listOf(
            "help me with my homework",
            "send help with the recipe",
            "I need help with my taxes",
            "he said send help he's going to kill me",
        )) assertFalse(
            (router.route(phrase) as? RouteResult.RegexMatch)?.let { QuickIntentRouter.isEmergencyCall(it.intent) } == true,
            phrase,
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            // Not now, or by someone else.
            "don't call 111 and turn on the torch", "turn on the torch and don't call 111", "never call 111 and turn on the torch", "don't try to call 111 and turn on the torch",
            "don't give the police a call and turn on the torch", "I'll give the police a call and turn on the torch", "I might give the police a call and tell Mum",
            "turn on the torch and call 111. No, don't.", "what's the weather and call 111, no don't", "he's hurt call 111, no don't, and turn on the torch",
            // Dictated or quoted.
            "send mum a message saying get out and call 111", "send a message to Sam saying lock the door and call the police", "text Mum he fell and call 111",
            "new note: buy milk and call 111", "remind me to lock up and then call the police", "remind me to give the police a call and turn on the torch",
            "add stay calm and call 111 to my list", "turn on the torch and add lock up and call 111 to my list", "email Sam that he should get out and call 111",
            "translate this: he fell and call 111 and wait", "remember that we get out and call 111",
            // A condition or a question.
            "if there's a fire get out and call 111", "when the alarm goes off get out and call the fire brigade", "what happens when I fall and call 111 and wait",
            "should I stop the bleeding and call 111",
            "as soon as he falls turn on the torch and call 111", "I don't want you to call an ambulance and turn off the torch",
            // For someone else to do.
            "tell sarah lock the door and call 111",
            // Not an emergency number or service.
            "give the police a call about my car and turn on the torch", "what's the weather and call the police station", "play police and thieves and turn on the lights",
        ],
    )
    fun `a joined request that only mentions a call is not one`(phrase: String) = assertFalse(router.isEmergencyCall(phrase), "$phrase -> ${router.route(phrase)}")

    /** #3064: every request for help, before and after another command. Up to 2026 of 5478 lost the call before. */
    @Test
    fun `a request for help joined with another command always calls`() {
        val lost = calls().flatMap { joined(it) }.filterNot { router.isEmergencyCall(it) }
        assertEquals(emptyList<String>(), lost)
    }

    /** #3064: 111 of these 5808 opened the phone app without need before (conditions, searches and dictated text). */
    @Test
    fun `an ordinary sentence joined with another command does not call`() {
        val opened = ordinary().flatMap { line -> joined(line).filter { router.isEmergencyCall(it) } }
        assertEquals(emptyList<String>(), opened)
    }

    @ParameterizedTest
    @ValueSource(strings = ["and ", "turn on the torch and ", "give and ", "give the police a and ", "call and ", "no and then ", ", and also ", "to my list and "])
    fun `a long text with many joins is read quickly`(filler: String) {
        for (size in listOf(190, 200, 5_000, 20_000)) {
            val text = filler.repeat(size / filler.length + 1).take(size)
            assertTimeoutPreemptively(Duration.ofSeconds(5), { router.isEmergencyCall(text) }, "$size")
        }
    }

    /** #3126: words after the service, spellings, short names and recogniser mistakes. */
    @ParameterizedTest
    @MethodSource("callsWithMoreWords")
    fun `a service with more words after it is an emergency call`(phrase: String) =
        assertTrue(router.isEmergencyCall(phrase), "$phrase -> ${router.route(phrase)}")

    /** #3126: other things and people that are named after a service. */
    @ParameterizedTest
    @MethodSource("otherThings")
    fun `another thing or person named after a service is not an emergency call`(phrase: String) =
        assertFalse(router.isEmergencyCall(phrase), "$phrase -> ${router.route(phrase)}")

    @ParameterizedTest
    @ValueSource(strings = [" ", "a", "a ", "station ", "or the ", "'s ", "on 1", "my old ", "dave tomorrow ", "at the ", "5 kea "])
    fun `a very long text after a service is read quickly`(filler: String) {
        for (start in listOf("call an ambulance ", "call ambo dave ", "I need the police ")) {
            val text = start + filler.repeat(40_000 / filler.length) + "!"
            assertTimeoutPreemptively(Duration.ofSeconds(5), { router.isEmergencyCall(text) }, start)
            assertTimeoutPreemptively(Duration.ofSeconds(1), { EmergencyCall.serviceIn(text.substringAfter("call ")) }, start)
            // The whole router is already slow on this one, so only the rule for the service is timed.
            assertTimeoutPreemptively(Duration.ofSeconds(1), { EmergencyCall.serviceIn(start.substringAfter("call ") + "please ".repeat(6_000) + "!") }, start)
        }
    }

    companion object {
        private fun lines(name: String) = QuickIntentRouterEmergencyCallTest::class.java.getResource("/emergency/$name")!!.readText().trim().lines().filterNot { it.startsWith("#") }

        private val OTHERS = listOf(
            "turn on the torch", "turn on the lights", "stop the music", "set a timer for 5 minutes", "open the calculator",
            "add milk to my list", "what's the weather", "text Mum", "call Mum", "play some music",
        )

        /** [line] before and after each other command. */
        private fun joined(line: String) =
            OTHERS.flatMap { listOf("$it and $line", "$line and $it") } + "${OTHERS[0]} then $line" + "$line then ${OTHERS[0]}"

        @JvmStatic
        fun ordinary() = lines("ordinary.txt")

        @JvmStatic
        fun calls() = lines("calls.txt")

        @JvmStatic
        fun callsWithMoreWords() = lines("calls-3126.txt") + lines("calls-3126-review.txt")

        @JvmStatic
        fun otherThings() = lines("ordinary-3126.txt") + lines("ordinary-3126-review.txt")
    }
}
