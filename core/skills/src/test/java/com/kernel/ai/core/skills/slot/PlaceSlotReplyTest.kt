package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2979 review: how a destination or weather-place question reads its reply. Real router with the production contracts.
 * Rule (round 4): the answer is the place unless the reply clearly has the shape of a command and the router reads that
 * intent. Every name here is made up, or a public NZ place.
 */
class PlaceSlotReplyTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    private fun runsOther(reply: String, pending: String = "navigate_to", slot: String = "destination"): Boolean =
        placeReplyRunsOtherCommand(reply, router.route(reply), pending, slot)

    // ── Cleaning ─────────────────────────────────────────────────────────────────────────────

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
    fun `a bare command word gives an empty place, so the validator asks again`() {
        for (reply in listOf("navigate", "navigate to", "directions", "take me to", "drive to", "get me to")) {
            assertEquals("", normalizeDestinationReply(reply), reply)
        }
    }

    @Test
    fun `a weather place takes off in, for or at, and a closing please`() {
        assertEquals("Taupo", normalizeLocationReply("in Taupo"))
        assertEquals("Taupo", normalizeLocationReply("for Taupo"))
        assertEquals("Taupo", normalizeLocationReply("at Taupo please"))
        assertEquals("Torch Bay", normalizeLocationReply("weather in Torch Bay"))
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

    // ── The answer is the place ──────────────────────────────────────────────────────────────

    @Test
    fun `a place name that starts with a command word stays the place`() {
        val places = listOf(
            "Ring Road", "Ring Road Cafe", "Call Street", "Phone Street", "Dial Street", "Remember Me Cafe",
            "Note Street", "Kill Devil Hill", "Open Bay Islands", "open home", "Start Street", "Play Street",
            "Pause Cafe", "Time Street", "Torch Bay", "Alarm Road", "Weather Station Road", "Text Street",
            "Message Bay", "Road to Nowhere Cafe", "the Waitomo turn off", "Turn Off Tap Bar", "Turn on Red Bar",
            "Light on the Hill", "airport drop off", "Waitomo turn off",
        )
        for (name in places) {
            assertFalse(runsOther(name), "'$name' must stay the place (${router.route(name)::class.simpleName})")
        }
    }

    @Test
    fun `a call, text or email to a saved name stays the place, since the router cannot see the contact list`() {
        for (reply in listOf("call mum", "text mum", "call mum at work", "email sam about work", "Call Me Sam", "Ring Pizza")) {
            assertFalse(runsOther(reply), "'$reply' stays the place")
        }
    }

    @Test
    fun `a call to the, my, home or work, or to an emergency service, is a command`() {
        for (reply in listOf("call home", "ring work", "call the school", "ring the hospital", "ring my wife",
            "call an ambulance", "call the police")) {
            assertTrue(runsOther(reply), "'$reply' routes ${router.route(reply)::class.simpleName}")
        }
    }

    // ── Commands with their shape ────────────────────────────────────────────────────────────

    @Test
    fun `a timer, alarm, weather, time or list command with a command verb or question word runs`() {
        for (reply in listOf("set a timer for 5 minutes", "what's the weather", "what time is it", "add milk to my list")) {
            assertTrue(runsOther(reply), "'$reply' routes ${router.route(reply)::class.simpleName}")
        }
    }

    @Test
    fun `a smart-home or torch command runs, and a place that only names a device stays the place`() {
        for (reply in listOf("turn on the torch", "switch off the heater", "turn on the heater at home", "lights off", "heater off")) {
            assertTrue(runsOther(reply), "'$reply' routes ${router.route(reply)::class.simpleName}")
        }
    }

    @Test
    fun `a cancel of something that exists runs`() {
        assertTrue(runsOther("delete all my alarms"), "delete all my alarms routes ${router.route("delete all my alarms")::class.simpleName}")
    }

    @Test
    fun `a longer save or note runs, and a short one or a preposition place stays the place`() {
        for (reply in listOf("remember that the gate code is 4417", "note to self buy milk")) {
            assertTrue(runsOther(reply), "'$reply' routes ${router.route(reply)::class.simpleName}")
        }
        for (reply in listOf("Remember Me Florist", "Note Taker", "Take Note Ponsonby", "Remember Me Music",
            "Remember Me at Takapuna Beach")) {
            assertFalse(runsOther(reply), "'$reply' stays the place")
        }
    }

    @Test
    fun `open or play of a known service runs, and an unknown name stays the place`() {
        assertTrue(runsOther("open Spotify"), "open Spotify routes ${router.route("open Spotify")::class.simpleName}")
        assertFalse(runsOther("Open Air Gym"))
        assertFalse(runsOther("Play It Again Sports"))
        assertFalse(runsOther("Pause Yoga"))
    }

    @Test
    fun `a same-intent destination reply fills the question`() {
        assertFalse(runsOther("navigate to Taupo"))
        assertFalse(runsOther("take me home"))
    }

    @Test
    fun `a weather command runs for the weather place, and a place answer fills it`() {
        assertTrue(runsOther("what's the weather tomorrow", pending = "get_weather", slot = "location"))
        assertFalse(runsOther("weather in Taupo", pending = "get_weather", slot = "location"))
        assertFalse(runsOther("Ring Road", pending = "get_weather", slot = "location"))
    }

    @Test
    fun `a joined request fills the question as the place`() {
        assertFalse(runsOther("turn on the torch and set a timer for 5 minutes"))
    }
}
