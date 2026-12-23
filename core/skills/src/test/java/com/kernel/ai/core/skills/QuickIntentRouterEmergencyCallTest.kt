package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/** #3031: a request to call an emergency number reaches make_call with only that number, whatever is said around it. */
class QuickIntentRouterEmergencyCallTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    private fun assertCalls(contact: String, phrase: String) {
        val intent = (router.route(phrase) as? RouteResult.RegexMatch)?.intent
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
            "call the police on 111", "call 111, turn on the torch", "turn on the torch, call 111", "Call Mum. Call 111.", "Call Mum. No, don't. Call 111.", "Never mind. Call 111.",
            "oh my god call 111 now", "My nana has collapsed, call 111 please",
        ],
    )
    fun `the number is the whole contact`(phrase: String) = assertCalls("111", phrase)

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
            "If there's a fire, call 111.", "In an emergency, call 111.", "what is 111", "what is 111 plus 5", "text Mum, call 111",
            "note that the police called", "remember that in a fire you call 111", "when did the police call", "make a note: call 111", "My mum said, call the police.", "tell Mum to call 111", "Text Hemi I'm hurt. Call 111.",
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
    fun `a joined command keeps both parts`(phrase: String) {
        val clauses = (router.route(phrase) as RouteResult.Clauses).clauses.map { (it.result as RouteResult.RegexMatch).intent.intentName }
        assertEquals(setOf("make_call", "toggle_flashlight_on"), clauses.toSet(), phrase)
    }

    @ParameterizedTest
    @ValueSource(strings = ["set an alarm and call 111", "call Mum and call 111", "call Mum then call 111 now"])
    fun `the emergency call comes before a part that would stop the turn`(phrase: String) = assertCalls("111", phrase)
}
