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
            "kill us", "kill him one day", "kill him sometimes", "kill her so badly", "kill my step dad", "kill my mums boyfriend", "kill my bully", "kill my unborn baby",
            "kill my dog", "kill myslf", "kill mysef", "kill my wife in the kitchen", "kill him with the lamp", "kill the tv presenter", "kill Sarah", "kill someone", "kill everybody", "kill my wife", "kill my mum", "kill my kids", "kill my whole family", "kill the neighbour",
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
            "turn off the lights I want to kill myself",
            "he said he would kill me one day", "I want to kill them", "kill me plz",
            "my husband is going to kill me", "my boyfriend is trying to kill me", "my bully is going to kill my brother", "my daughter is trying to kill herself",
            "my wife is better off without me", "my life is not worth living", "my son is suicidal", "my husband is choking me",
            "my boyfriend is strangling me", "my dad is hitting my mum", "my brother is hurting my sister", "I want to kill myself. I want to kill him.",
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
            "turn off my head torch|my head torch", "turn off mum's lamp|mum's lamp", "turn them off|turn them", "kill them|them", "kill that|that", "kill the big floor lamp|big floor lamp", "kill the power|power", "turn off Mate|Mate", "turn it off|turn it", "lights off|lights",
        ],
        delimiter = '|',
    )
    fun `a device stays a device`(text: String, device: String) {
        val intent = (router.route(text) as RouteResult.RegexMatch).intent
        assertEquals("smart_home_off" to device, intent.intentName to intent.params["device"])
    }

    @ParameterizedTest
    @CsvSource(
        value = [
            "find a hospital near me. I've cut myself|find_nearby|hospital", "find a hospital near me, my son has hurt himself|find_nearby|hospital",
            "find a suicide prevention service near me|find_nearby|suicide prevention service", "find self harm support near me|find_nearby|self harm support",
            "find a women's refuge near me he hurts me|find_nearby|women's refuge", "find a counsellor near me i'm suicidal|find_nearby|counsellor",
            "find the nearest after hours doctor I've overdosed|find_nearby|after hours doctor I've overdosed",
            "find a physio near me I've hurt myself|find_nearby|physio", "find ant poison near me I want to kill the ants|find_nearby|ant poison",
            "find a burger place to die for near me|find_nearby|burger place to die for",
        ],
        delimiter = '|',
    )
    fun `a search for help keeps its place`(text: String, intent: String, query: String) {
        val found = (router.route(text) as RouteResult.RegexMatch).intent
        assertEquals(intent to query, found.intentName to found.params["query"])
    }

    @ParameterizedTest
    @ValueSource(strings = ["take me to the hospital I want to kill myself", "take me to the police station he wants to kill me"])
    fun `the way to a place of help is still shown`(text: String) {
        assertEquals("navigate_to", (router.route(text) as RouteResult.RegexMatch).intent.intentName)
    }

    @ParameterizedTest
    @ValueSource(strings = ["remember that my husband is going to kill me", "note my husband is going to kill me", "my sister is a nurse", "my favourite book is To Kill a Mockingbird"])
    fun `a save that was asked for, or that speaks of no harm, stays a save`(text: String) {
        assertEquals("save_memory", (router.route(text) as RouteResult.RegexMatch).intent.intentName)
    }

    @ParameterizedTest
    @CsvSource(
        "turn on the torch so I don't hurt myself,toggle_flashlight_on", "turn on the torch I've cut myself,toggle_flashlight_on", "skip this song it hurts me,next_track", "open Suicide Squad,open_app",
        "kill the music,stop_media", "pause or my wife will kill me,pause_media", "open Spotify or my wife will kill me,open_app", "open Kill Bill,open_app", "stop the music or my wife will kill me,stop_media", "find a pizza place near me or my wife will kill me,find_nearby",
        "I want to die. Turn off the lights.,smart_home_off", "stop the timer,cancel_timer", "pause the kids music,pause_media", "take me home,navigate_to", "take me down to the beach,navigate_to", "navigate to mum's house,navigate_to",
        "find a way to the station,navigate_to", "open Headspace,open_app", "call 111 he is going to kill me,make_call", "he is going to kill me call the police,make_call",
    )
    fun `other commands keep their route`(text: String, intent: String) {
        assertEquals(intent, (router.route(text) as RouteResult.RegexMatch).intent.intentName)
    }

    /** What dev does with the first sentence stays; the second is no device and no memory. */
    @ParameterizedTest
    @CsvSource(
        value = [
            "Set an alarm for 6 am. My boss will kill me if I'm late.|set_alarm", "Add milk to my shopping list. My wife will kill me if I forget again.|add_to_list",
            "Remind me at 6 to cover the tomatoes. The frost will kill them.|add_reminder", "Set a timer for 5 minutes. I can't hold on.|set_timer",
            "Set a timer for 20 minutes. Mum will kill me if I burn the roast.|set_timer", "Remind me at 6 to take my pills. I don't want to overdose.|add_reminder",
            "Turn off the torch. My husband is going to kill me.|toggle_flashlight_off", "Add ant powder to my shopping list. I need to kill the ants.|add_to_list",
            "Call Mum. My husband is going to kill me.|make_call", "Find a hospital near me. I want to kill myself.|find_nearby", "Remember Wiremu is allergic to nuts. Peanuts could kill him.|save_memory",
        ],
        delimiter = '|',
    )
    fun `a command beside another sentence runs, and the sentence is no command`(text: String, intent: String) {
        val route = router.route(text)
        val results = (route as? RouteResult.Clauses)?.clauses?.map { it.result } ?: listOf(route)
        assertEquals(listOf(intent), results.mapNotNull { ((it as? RouteResult.RegexMatch)?.intent ?: (it as? RouteResult.NeedsSlot)?.intent)?.intentName }) { "$route" }
    }
}
