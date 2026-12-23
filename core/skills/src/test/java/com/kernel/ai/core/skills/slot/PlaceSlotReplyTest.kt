package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2979 review rounds 1 and 2: how a destination or weather-place reply is read. Real router with the production contracts.
 * Every place is made up or a public NZ place. The sweep of place names and commands runs in the chat tests.
 */
class PlaceSlotReplyTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    private fun runsOther(reply: String, pending: String, slot: String = "destination"): Boolean =
        placeReplyRunsOtherCommand(reply, router.route(reply), pending, slot)

    // ── M3: the cleaned reply is the destination ───────────────────────────────────────────────

    @Test
    fun `a destination reply keeps only the place, whatever leads it`() {
        val replies = mapOf(
            "navigate to Taupo" to "Taupo",
            "navigate me to Taupo" to "Taupo",
            "take me to Taupo" to "Taupo",
            "take us to Taupo" to "Taupo",
            "to Taupo" to "Taupo",
            "Taupo please" to "Taupo",
            "I want to go to Taupo" to "Taupo",
            "I'd like to go to Taupo" to "Taupo",
            "let's go to Taupo" to "Taupo",
            "can you navigate to Taupo" to "Taupo",
            "directions to Taupo" to "Taupo",
            "drive me to Taupo" to "Taupo",
            "give me directions to Taupo" to "Taupo",
            "get me directions to Taupo" to "Taupo",
            "navigate to 5 Kea Street Taupo" to "5 Kea Street Taupo",
            "Taupō airport" to "Taupō airport",
        )
        for ((reply, place) in replies) {
            assertEquals(place, normalizeDestinationReply(reply), reply)
        }
    }

    @Test
    fun `a place whose words look like a lead is kept whole`() {
        assertEquals("Drive In Takeaways", normalizeDestinationReply("Drive In Takeaways"))
        assertEquals("Directions Health Centre", normalizeDestinationReply("Directions Health Centre"))
        assertEquals("Navigate Cafe", normalizeDestinationReply("Navigate Cafe"))
        assertEquals("Go To Market", normalizeDestinationReply("Go To Market"))
        assertEquals("Tokoroa", normalizeDestinationReply("Tokoroa"))
    }

    @Test
    fun `a bare To before a place is taken off, so To Kauwhata is Kauwhata`() {
        assertEquals("Kauwhata", normalizeDestinationReply("To Kauwhata"))
    }

    @Test
    fun `a bare command word is not a destination and asks again`() {
        for (reply in listOf("navigate", "navigate to", "directions", "take me to", "drive to", "get me to")) {
            assertFalse(destinationValidAsPlace(reply), reply)
        }
        assertTrue(destinationValidAsPlace("Taupo"))
    }

    @Test
    fun `a weather place takes off in, for or at, and a closing please`() {
        assertEquals("Taupo", normalizeLocationReply("in Taupo"))
        assertEquals("Taupo", normalizeLocationReply("for Taupo"))
        assertEquals("Taupo", normalizeLocationReply("at Taupo please"))
        assertEquals("Whakatāne", normalizeLocationReply("Whakatāne"))
    }

    @Test
    fun `here, my location and where I am are the phone's own place`() {
        assertTrue(isHerePlaceReply("here"))
        assertTrue(isHerePlaceReply("My location"))
        assertTrue(isHerePlaceReply("where I am"))
        assertFalse(isHerePlaceReply("Hereford"))
        assertFalse(isHerePlaceReply("Taupo"))
    }

    @Test
    fun `cancel navigation, changed my mind and nowhere end a place question`() {
        assertTrue(isPlaceCancelReply("cancel navigation"))
        assertTrue(isPlaceCancelReply("Cancel the directions, please"))
        assertTrue(isPlaceCancelReply("I changed my mind"))
        assertTrue(isPlaceCancelReply("nowhere"))
        assertFalse(isPlaceCancelReply("navigate to Taupo"))
        assertFalse(isPlaceCancelReply("Taupo"))
    }

    // ── H1: a place name that starts with a command word is still the place ─────────────────────

    @Test
    fun `a place name that starts with a command word is kept as the place, not run`() {
        val places = listOf(
            "Ring Road", "Ring Road Cafe", "Call Street", "Phone Street", "Dial Street", "Remember Me Cafe",
            "Note Street", "Kill Devil Hill", "Open Bay Islands", "open home", "Start Street", "Play Street",
            "Pause Cafe", "Waitomo turn off", "airport drop off",
            "Time Street", "Torch Bay", "Alarm Road", "Weather Station Road", "Text Street", "Message Bay",
        )
        for (name in places) {
            assertFalse(runsOther(name, "navigate_to"), "'$name' must stay the place")
        }
    }

    @Test
    fun `the two smart-home place endings route as smart-home and stay places`() {
        assertTrue(router.route("airport drop off") is QuickIntentRouter.RouteResult.RegexMatch)
        assertEquals("smart_home_off", (router.route("airport drop off") as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName)
        assertEquals("smart_home_off", (router.route("Waitomo turn off") as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName)
    }

    @Test
    fun `a command reply with no place word runs as that command`() {
        for (command in listOf("call mum", "set a timer for 5 minutes", "delete all my alarms", "what's the weather")) {
            assertTrue(runsOther(command, "navigate_to"), "'$command' must run")
        }
    }

    @Test
    fun `a smart-home command for another intent runs`() {
        for (command in listOf("turn on the torch", "switch off the heater")) {
            assertTrue(runsOther(command, "navigate_to"), "'$command' routes ${router.route(command)::class.simpleName}")
        }
    }

    @Test
    fun `a weather place reply that is a regex command runs its own place, and a place name stays a place`() {
        assertTrue(runsOther("what's the weather tomorrow", "get_weather", "location"))
        assertTrue(runsOther("weather in Taupo", "get_weather", "location"))
        assertFalse(runsOther("Ring Road", "get_weather", "location"))
    }

    @Test
    fun `a command with a preposition before a place-word ending runs as the command`() {
        assertTrue(runsOther("turn on the heater at home", "navigate_to"), "heater at home must run")
    }

    @Test
    fun `a place with a preposition inside it stays a place when the router does not read a command`() {
        assertFalse(runsOther("Road to Nowhere Cafe", "navigate_to"), "Road to Nowhere Cafe must stay a place")
        assertFalse(runsOther("the Waitomo turn off", "navigate_to"), "the Waitomo turn off must stay a place")
        assertFalse(runsOther("Open Bay Islands", "navigate_to"), "Open Bay Islands must stay a place")
    }

    @Test
    fun `a three-word save or note reply stays the place`() {
        for (reply in listOf("Remember Me Florist", "Note Taker", "Take Note Ponsonby", "Remember Me Music")) {
            assertFalse(runsOther(reply, "navigate_to"), "'$reply' must stay the place")
        }
    }

    @Test
    fun `a longer save or note reply runs as the command`() {
        for (reply in listOf("remember that the gate code is 4417", "note to self buy milk")) {
            assertTrue(runsOther(reply, "navigate_to"), "'$reply' routes ${router.route(reply)::class.simpleName}")
        }
    }

    @Test
    fun `a same-intent destination reply is not another command, so it fills the question`() {
        assertFalse(runsOther("navigate to Taupo", "navigate_to"))
        assertFalse(runsOther("take me home", "navigate_to"))
    }

    /** True when [reply] is a destination the validator accepts (the same check the slot uses). */
    private fun destinationValidAsPlace(reply: String): Boolean =
        SlotValidationRegistry().validate("navigate_to", "destination", normalizeDestinationReply(reply)).isValid
}
