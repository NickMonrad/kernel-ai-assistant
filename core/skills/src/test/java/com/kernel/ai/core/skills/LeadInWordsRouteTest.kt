package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration
import java.time.LocalDateTime

/** #3024: a command's own words are not its value, and an ordinary sentence starts no navigation. */
class LeadInWordsRouteTest {

    private fun route(text: String) = QuickIntentRouter(clock = { LocalDateTime.parse("2026-12-14T15:00:00") }).route(text)

    private fun value(text: String, intent: String, slot: String): String? {
        val route = route(text)
        assertTrue(route is RouteResult.RegexMatch, "$text: $route")
        val match = (route as RouteResult.RegexMatch).intent
        assertEquals(intent, match.intentName, text)
        return match.params[slot]
    }

    @ParameterizedTest
    @CsvSource(
        "drive me to Taupo, Taupo",
        "navigate us to Taupo, Taupo",
        "get me directions to Taupo, Taupo",
        "take me back to the hotel, the hotel",
        "take me straight to the airport, the airport",
        "navigate back to the car, the car",
        "drive me home, home",
        "take me back home, home",
        "take me home now, home",
        "take me to Taupo right now, Taupo",
        "directions from Hamilton to Taupo, Taupo",
        "navigate from Taupo to Napier, Napier",
        "directions to the airport from here, the airport",
        "take me to Taupo, Taupo",
        "take me to the nearest petrol station, the nearest petrol station",
        "take me downtown, downtown",
        "take me into town, into town",
        "take me there, there",
        "drive home, home",
        "navigate Taupo, Taupo",
        "navigate 14 Rimu Street, 14 Rimu Street",
        "drive me 14 Rimu Street, 14 Rimu Street",
        "directions Te Papa, Te Papa",
        "directions home, home",
        "find a way to the airport, the airport",
        "find a way to Taupo, Taupo",
        "find a way home, home",
        "find my way to the airport, the airport",
        "take me down to the beach, the beach",
        "drive me over to Mum's, Mum's",
        "drive up to the lookout, the lookout",
        "take me out to the beach, the beach",
        "get me directions home, home",
        "Take me to Far from the Tree cafe, Far from the Tree cafe",
    )
    fun `the destination is the place alone`(text: String, place: String) = assertEquals(place, value(text, "navigate_to", "destination"))

    @ParameterizedTest
    @ValueSource(strings = ["directions to", "take me to", "navigate to", "drive to", "get me directions", "Directions to?", "navigate", "get directions"])
    fun `without a place it asks`(text: String) {
        val ask = route(text) as RouteResult.NeedsSlot
        assertEquals("navigate_to" to "Where would you like to go?", ask.intent.intentName to ask.missingSlot.promptTemplate)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "get me a coffee", "get me the news", "get me some milk", "get me a joke", "get me a taxi", "get me started", "get me up to speed", "get me a move on",
            "get me a list of good movies", "get me the list of good movies", "get me 2 large pizzas",
            "take me through the recipe", "take me off the list", "take me out for dinner", "take me seriously", "take me with you",
            "drive carefully", "drive safe", "drive me crazy", "directions on how to cook rice", "directions for the cake",
            "find a way to fix my wifi",
            "call me a cab", "call me later", "call me Sam", "call me back", "phone me when you're home",
        ],
    )
    fun `an ordinary sentence is no command`(text: String) = assertTrue(route(text) is RouteResult.FallThrough, "$text: ${route(text)}")

    @ParameterizedTest
    @CsvSource(
        "will it rain at 5,",
        "weather at 6pm,",
        "weather at 6 tonight,",
        "will it rain at half past 5,",
        "weather at 6 in the morning,",
        "will it rain at noon,",
        "weather at the moment,",
        "weather in Taupo at 6, Taupo",
        "weather at 6 in Taupo, Taupo",
        "will it rain in Taupo at 5pm tomorrow, Taupo",
        "weather in Taupo right now, Taupo",
        "what's the weather like in Taupo at the moment, Taupo",
        "weather at Mount Cook, Mount Cook",
        "weather at the airport, the airport",
        "weather at 90 Mile Beach, 90 Mile Beach",
        "weather at Noon Creek, Noon Creek",
        "weather in 0610, 0610",
        "weather in Taupo in the morning, Taupo",
        "is it going to rain at 6,",
        "uv index at noon,",
        "what's the weather in 1, 1",
    )
    fun `an hour is no weather place`(text: String, place: String?) = assertEquals(place, value(text, "get_weather", "location"))

    @ParameterizedTest
    @CsvSource(
        "play me some music, play_media, query, some music",
        "play me a song by Bic Runga, play_media, query, a song",
        "play me some jazz on spotify, play_spotify, query, some jazz",
        "play Me and My Shadow, play_media, query, Me and My Shadow",
        "play Me Too, play_media, query, Me Too",
        "open up Spotify, open_app, app_name, Spotify",
        "open up the camera, open_app, app_name, camera",
        "open Up, open_app, app_name, Up",
        "open upwork, open_app, app_name, upwork",
        "could you play me a song, play_media, query, a song",
        "play me something relaxing, play_media, query, something relaxing",
        "play me Fat Freddy's Drop, play_media, query, Fat Freddy's Drop",
        "can you open up the calculator, open_app, app_name, calculator",
        "start up Spotify, open_app, app_name, Spotify",
        "open up the settings app, open_app, app_name, settings",
        "call me an ambulance, make_call, contact, an ambulance",
        "call mum, make_call, contact, mum",
        "ring Mere, make_call, contact, Mere",
    )
    fun `me and up are not in the value`(text: String, intent: String, slot: String, expected: String) =
        assertEquals(expected, value(text, intent, slot))

    /** The command beside "call me later" still runs, as it does today, and the model gets the rest. */
    @ParameterizedTest
    @ValueSource(strings = ["turn on the torch and call me later", "call me at 6 and turn on the torch"])
    fun `a command beside call me still runs`(text: String) {
        val results = (route(text) as RouteResult.Clauses).clauses.map { it.result }
        assertEquals(listOf("toggle_flashlight_on"), results.filterIsInstance<RouteResult.RegexMatch>().map { it.intent.intentName })
        assertEquals(1, results.count { it is RouteResult.FallThrough })
    }

    /** A trip is a part of a joined request, so neither part is dropped without a word. What opens an app runs last (#3384). */
    @ParameterizedTest
    @CsvSource(
        "take me home and play some music, navigate_to=home, play_media=some music",
        "drive home and turn off the lights, smart_home_off=lights, navigate_to=home",
        "take me to Taupo and play me some jazz, navigate_to=Taupo, play_media=some jazz",
        "turn off the lights and drive me home, smart_home_off=lights, navigate_to=home",
        "call mum and take me to the airport, make_call=mum, navigate_to=the airport",
        "get me directions to Taupo and turn on the torch, toggle_flashlight_on=, navigate_to=Taupo",
        "Turn off the wifi and take me to the airport, toggle_wifi=off, navigate_to=the airport",
        "add milk to my shopping list and take me home, add_to_list=milk, navigate_to=home",
        "open Spotify and take me home, open_app=Spotify, navigate_to=home",
        "turn off the lights and take me down to the beach, smart_home_off=lights, navigate_to=the beach",
    )
    fun `a trip and another command both run`(text: String, first: String, second: String) {
        val said = (route(text) as RouteResult.Clauses).clauses.map { (it.result as RouteResult.RegexMatch).intent }
        assertEquals(listOf(first, second), said.map { "${it.intentName}=${it.params.values.firstOrNull().orEmpty()}" })
    }

    @ParameterizedTest
    @CsvSource(
        "remember to lock the door and drive home, add_to_list, item, lock the door and drive home",
        "remember I pick up the kids and drive to school, save_memory, content, I pick up the kids and drive to school",
        "make a note wash the car and drive to work, create_note, content, wash the car and drive to work",
        "text mum I'm on my way and take me home, send_sms, message, I'm on my way and take me home",
        "find a cafe nearby and take me to it, find_nearby, query, cafe",
        "take me to Pack and Save, navigate_to, destination, Pack and Save",
        "take me to the shops and the bank, navigate_to, destination, the shops and the bank",
        "Add a note pack the car and drive to Taupo, create_note, content, pack the car and drive to Taupo",
        "Call Dad to come and take me home, make_call, contact, Dad to come and take me home",
        "Call Dad and ask him to come and take me home, make_call, contact, Dad and ask him to come and take me home",
        "Set a 10 minute timer for packing and take me home, set_timer, label, packing and take me home",
    )
    fun `a trip inside a value stays there`(text: String, intent: String, slot: String, expected: String) =
        assertEquals(expected, value(text, intent, slot))

    /** Whatever holds a purpose, a name or a text keeps the trip: nothing opens Maps, and the time is still read. */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "Email Jo to come and take me home", "Email Jo the address and take me home",
            "Add an event on Friday at 3 to pick up Mum and drive to the airport", "Schedule an event on Friday at 3 to pick up Mum and drive to the airport",
            "Add pick up Mum and drive to the airport to my calendar on Friday at 3", "Set a timer for 10 minutes to pack up and drive to work",
            "Set the alarm for 6am to get up and drive to work", "Set me an alarm for 6am to get up and drive to work",
            "Set an alarm for 6am get up and drive to work", "Set an alarm for 6am called pack and drive to Taupo",
            "Set an alarm for 6am labelled pack and drive to Taupo",
        ],
    )
    fun `a trip in what a command is for opens no Maps`(text: String) = assertFalse(route(text) is RouteResult.Clauses, "${route(text)}")

    @ParameterizedTest
    @CsvSource(
        "Get me my shopping list, get_list_items, list_name, shopping list",
        "Get me the shopping list, get_list_items, list_name, shopping list",
        "Get me the list called movies, get_list_items, list_name, movies",
        "Get me the lights on, smart_home_on, device, lights",
        "Get me the lights off, smart_home_off, device, lights",
    )
    fun `get me the or my is get`(text: String, intent: String, slot: String, expected: String) = assertEquals(expected, value(text, intent, slot))

    @Test
    fun `long input stays fast`() {
        for (text in listOf("navigate from " + "to ".repeat(4000), "take me to " + "from now ".repeat(2000), "weather in " + "at 5 ".repeat(3000), "take me to " + "to ".repeat(4000) + "\nx")) {
            assertTimeoutPreemptively(Duration.ofSeconds(5)) { route(text) }
        }
    }

    /** #3220: a call beside a fact is the call, and the line names the fact. "Get me an ambulance" is no trip, and no unknown command either. */
    @ParameterizedTest
    @ValueSource(strings = ["Get me an ambulance.", "Get me the police.", "Call an ambulance."])
    fun `a call for help beside a fact`(call: String) {
        val route = route("Remember the bins go out on Tuesday. $call") as RouteResult.Clauses
        assertEquals("make_call", (route.clauses.single().result as RouteResult.RegexMatch).intent.intentName)
        assertEquals("I haven't done the rest yet: remember the bins go out on Tuesday. Ask me again.", route.emergencyNote)
    }

    /** The second sentence was a trip to "a recipe for pancakes". Now the model answers it, and the fact is saved as before. */
    @ParameterizedTest
    @ValueSource(strings = ["Get me a recipe for pancakes.", "Get me a coffee.", "Get me a list of good movies.", "Take me through the recipe."])
    fun `a fact is saved beside a request for the model`(request: String) {
        val route = route("Remember the bins go out on Tuesday. $request") as RouteResult.Clauses
        assertEquals("save_memory", (route.clauses.single().result as RouteResult.RegexMatch).intent.intentName)
        assertEquals(request, route.handOff?.handOff)
    }
}
