package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.natives.SavedNameCheck
import kotlinx.coroutines.runBlocking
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

    /** A fake contact list: only these spoken names are saved contacts. */
    private fun savedNames(vararg names: String) = SavedNameCheck { name -> name in names }

    private fun runsOther(
        reply: String,
        pending: String = "navigate_to",
        slot: String = "destination",
        contacts: SavedNameCheck = savedNames(),
    ): Boolean = runBlocking { placeReplyRunsOtherCommand(reply, router.route(reply), pending, slot, contacts) }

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
        assertTrue(isHerePlaceReply("near me"))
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
        for (back in listOf("No, don't.", "no don't", "No, don’t do that", "Don't.", "Actually no.", "Nah, don't bother", "Cancel that.")) assertTrue(isPlaceCancelReply(back), back)
        for (place in listOf("no", "Stop", "Nowhere Else", "No Mans Land", "Dont Tell Mama", "Cancel Bay")) assertFalse(isPlaceCancelReply(place), place)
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
    fun `a call, text or email to a family word is a command, with or without a contact list`() {
        for (reply in listOf("call mum", "text mum", "call dad", "email nan", "call mum at work", "text Mum I'm late",
            "call mummy", "ring grandma", "text my boss", "call my wife")) {
            assertTrue(runsOther(reply), "'$reply' runs (${router.route(reply)::class.simpleName})")
        }
    }

    @Test
    fun `a call, text or email to a saved name runs, and to an unsaved name stays the place`() {
        val contacts = savedNames("Nicola", "Sam", "Mum")
        for (reply in listOf("call Nicola", "email Sam about work", "text Sam", "call Nicola Reid")) {
            assertTrue(runsOther(reply, contacts = contacts), "'$reply' runs")
        }
        for (reply in listOf("call Nicolas", "ring Pizza", "call Bella")) {
            assertFalse(runsOther(reply, contacts = contacts), "'$reply' stays the place")
        }
    }

    @Test
    fun `a saved name is not looked up unless the reply starts with a call, text or email verb`() {
        var lookups = 0
        val counting = SavedNameCheck { lookups++; true }
        assertFalse(runsOther("Nicola Street", contacts = counting), "a street stays the place")
        assertFalse(runsOther("take me to Nicola", contacts = counting), "a navigation reply stays the place")
        assertEquals(0, lookups, "no lookup for a reply that does not start with a call, text or email verb")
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

    // ── Round 6 (Opus round 4): leads, locked gate, numbers, timers, partial matches ───────────

    @Test
    fun `a polite or chatty lead before a command still runs the command`() {
        for (reply in listOf("please call mum", "hey call mum", "can you call mum", "please turn off the lights",
            "can you set a timer for 5 minutes")) {
            assertTrue(runsOther(reply), "'$reply' runs (${router.route(reply)::class.simpleName})")
        }
    }

    @Test
    fun `give a call, and send a text to, a family word run`() {
        for (reply in listOf("give mum a call", "send a text to mum")) {
            assertTrue(runsOther(reply), "'$reply' runs (${router.route(reply)::class.simpleName})")
        }
    }

    @Test
    fun `a call to a number of digits, spaces and plus signs runs`() {
        assertTrue(runsOther("call 021 555 0199"), "digits run (${router.route("call 021 555 0199")::class.simpleName})")
        assertTrue(runsOther("call +64 21 555 0199"), "plus number runs")
    }

    @Test
    fun `stop or start a timer or alarm runs`() {
        for (reply in listOf("stop the timer", "stop the alarm", "start a timer")) {
            assertTrue(runsOther(reply), "'$reply' runs (${router.route(reply)::class.simpleName})")
        }
    }

    @Test
    fun `an alarm or reminder ending in a place word still runs`() {
        for (reply in listOf("wake me up at 7 for work", "remind me to call mum when I get home")) {
            assertTrue(runsOther(reply), "'$reply' runs (${router.route(reply)::class.simpleName})")
        }
    }

    @Test
    fun `a locked phone does not look up contacts, and a call, text or email verb is a command`() {
        var lookups = 0
        val counting = SavedNameCheck { lookups++; false }
        LockedActionGate.install(locked = { true }, optIn = { false })
        try {
            assertTrue(runsOther("call Zelda", contacts = counting), "a locked call runs as a command")
            assertTrue(runsOther("call Nicola", contacts = counting), "a locked call to a saved name runs too")
            assertEquals(0, lookups, "the saved-name check is never asked while locked")
        } finally {
            LockedActionGate.install(locked = { false }, optIn = { false })
        }
    }

    @Test
    fun `a call that only partly matches a saved name, before a place word, stays the place`() {
        val contacts = savedNames("Nelson", "Victoria", "Hamilton")
        for (reply in listOf("Phone Victoria Street", "Ring Nelson Street", "Call Hamilton Gardens")) {
            assertFalse(runsOther(reply, contacts = contacts), "'$reply' stays the place")
        }
    }

    @Test
    fun `a call to the whole saved name before a preposition is still a call`() {
        assertTrue(runsOther("call Nelson at work", contacts = savedNames("Nelson")), "a family-less call with a preposition runs")
    }

    @Test
    fun `a command that is taken back drops the question and has nothing to run`() {
        // #3022: the router answers it with "OK, I haven't done anything.", so it is not a place either.
        for (reply in listOf("call mum, no don't", "delete all my alarms, no don't", "Cancel my alarm. No, don't.")) {
            assertTrue(runsOther(reply), "'$reply' drops the question")
            val route = router.route(reply) as QuickIntentRouter.RouteResult.Clauses
            assertTrue(route.clauses.isEmpty() && route.replyOnly != null, "'$reply' runs nothing")
        }
    }

    @Test
    fun `a delete, cancel or remove lead, and remember that or note to self, run their command`() {
        for (reply in listOf("delete all my alarms", "cancel the timer", "remember that I parked on level 3",
            "note to self buy bread")) {
            assertTrue(runsOther(reply), "'$reply' runs (${router.route(reply)::class.simpleName})")
        }
    }

    // ── #3031 / A1: an emergency call is a command, before any other check ───────────────────

    @Test
    fun `an emergency call as the answer to a place question is a command, also in a joined request`() {
        val calls = listOf("call 111", "call one one one", "call triple one", "call 112", "call 911", "call 000",
            "help! call 111", "call 111 and unlock the door", "turn on the lights and call 111", "he's not breathing call 1:11",
            "I need an ambulance", "call the police")
        for (reply in calls) {
            assertTrue(runsOther(reply), "'$reply' is an emergency call (${router.route(reply)::class.simpleName})")
        }
    }

    @Test
    fun `a number or service that is a place stays the place`() {
        for (reply in listOf("111 Queen Street", "Police Museum", "Fire Station Cafe", "Emergency Services Memorial")) {
            assertFalse(runsOther(reply), "'$reply' stays the place (${router.route(reply)::class.simpleName})")
        }
    }

    @Test
    fun `round 5 - parts that had no failing test`() {
        for (r in listOf("call nanna", "call granddad", "call 021-555-0199", "call (09) 555 0199",
            "lights off please", "remember the gate code is 4417", "remember that song")) assertTrue(runsOther(r), r)
        for (r in listOf("call Mary Jane at work", "call Mary Jane on speaker"))
            assertTrue(runsOther(r, contacts = savedNames("Mary Jane")), r)
        for (r in listOf("Phone Pa Road", "Call 42", "What Time Is It Cafe", "Is It Raining Cafe", "Make a List Cafe",
            "tell mum I'm late")) assertFalse(runsOther(r), r)
        var lookups = 0
        assertFalse(runsOther("tell Nicola I'm late", contacts = SavedNameCheck { lookups++; true }))
        assertEquals(0, lookups)
    }
}
