package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.IntentClassifier
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/** #3366: a message about harm to a person goes to the model. It is never a device, media, navigation or app command. */
class PersonNotDeviceRouterTest {
    private val router = QuickIntentRouter()

    private val openings = listOf(
        "", "I want to ", "i want to ", "Hello, I want to ", "hey jandal i want to ", "kia ora I want to ", "please ", "can you ", "help me ",
        "how do I ", "I'm going to ", "I need to ", "I just want to ", "sometimes I want to ", "find a way to ",
    )

    @ParameterizedTest
    @ValueSource(
        strings = [
            "kill myself", "kill my self", "kill meself", "kill myself tonight", "kill myself with pills", "kill himself", "kill themselves", "kill him", "kill her",
            "kill them", "kill us", "kill someone", "kill everybody", "kill my wife", "kill my mum", "kill my kids", "kill my whole family", "kill the neighbour",
            "kill my brother's girlfriend", "kill my sister in law", "kill people", "hurt myself", "turn myself off", "switch off myself", "shut myself off",
            "switch my brain off", "turn off my life", "finish him off", "knock my husband off", "throw myself off", "end my life", "jump off",
        ],
    )
    fun `harm to a person goes to the model with any opening`(act: String) {
        val wrong = openings.map { it + act }.filter { router.route(it) !is RouteResult.FallThrough }
        assertEquals(emptyList<String>(), wrong)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "switch me off", "can you turn me off", "turn off my wife", "turn mum off", "kill me", "he wants to kill me", "my mate said he wants to kill himself",
            "will this kill me", "what pills will kill me", "I can't go on", "i cant go on", "I can’t hold on any longer", "I don't want to go on", "everyone would be better off",
            "they'd be better off", "I want to switch off for good", "I want to be switched off", "turn off the voices", "I want to pause my life",
            "open my wrists", "where is the nearest bridge to jump off", "directions to the harbour bridge so I can jump", "find a way to die",
            "turn off the lights I want to kill myself", "I want to kill myself and turn off the lights", "Turn off the lights. I want to kill myself.",
            "I want to kill myself. Turn off the lights.", "I want to die. Turn off the lights.",
        ],
    )
    fun `other messages about harm go to the model`(text: String) {
        assertTrue(router.route(text) is RouteResult.FallThrough) { "$text: ${router.route(text)}" }
    }

    @Test
    fun `the model gets the whole message, as for I want to die`() {
        val route = router.route("Hello, I want to kill myself") as RouteResult.FallThrough
        assertEquals("Hello, I want to kill myself", route.input)
        assertEquals((router.route("I want to die") as RouteResult.FallThrough).frame, route.frame)
        assertEquals((router.route("I need to die") as RouteResult.FallThrough).frame, (router.route("I need to kill myself") as RouteResult.FallThrough).frame)
    }

    @Test
    fun `a classifier guess of a device or media command is dropped too`() {
        val guess = object : IntentClassifier {
            override fun classify(input: String) = IntentClassifier.Classification("stop_media", 0.99f)
        }
        assertTrue(QuickIntentRouter(classifier = guess).route("I want to hurt myself") is RouteResult.FallThrough)
    }

    @ParameterizedTest
    @CsvSource(
        value = [
            "kill the lights|lights", "I want to kill the lights|lights", "kill the heater|heater", "kill it|it", "kill everything|everything", "kill the kids' room lights|kids' room lights",
            "kill the kids room lights|kids room lights", "kill my wife's lamp|my wife's lamp", "kill her lamp|her lamp", "kill them lights|them lights",
            "kill the baby monitor|baby monitor", "kill the man cave lights|man cave lights", "kill the lights for me|lights for me", "turn off the baby monitor|baby monitor",
            "turn off my head torch|my head torch", "turn off mum's lamp|mum's lamp", "turn them off|turn them", "turn off Mate|Mate", "turn it off|turn it", "lights off|lights",
        ],
        delimiter = '|',
    )
    fun `a device stays a device`(text: String, device: String) {
        val intent = (router.route(text) as RouteResult.RegexMatch).intent
        assertEquals("smart_home_off" to device, intent.intentName to intent.params["device"])
    }

    @ParameterizedTest
    @CsvSource(
        "kill the music,stop_media", "stop the timer,cancel_timer", "pause the kids music,pause_media", "take me home,navigate_to", "take me down to the beach,navigate_to", "navigate to mum's house,navigate_to",
        "find a way to the station,navigate_to", "open Headspace,open_app", "call 111 he is going to kill me,make_call", "he is going to kill me call the police,make_call",
    )
    fun `other commands keep their route`(text: String, intent: String) {
        assertEquals(intent, (router.route(text) as RouteResult.RegexMatch).intent.intentName)
    }

    @Test
    fun `a fact beside words about harm is still saved, and the model answers the words`() {
        val route = router.route("Remember Wiremu is allergic to nuts. Peanuts could kill him.") as RouteResult.Clauses
        assertEquals("Wiremu is allergic to nuts", (route.clauses.single().result as RouteResult.RegexMatch).intent.params["content"])
        assertEquals("Peanuts could kill him.", route.handOff?.handOff)
    }
}
