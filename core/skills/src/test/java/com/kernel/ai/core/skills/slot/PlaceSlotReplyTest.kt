package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2979 review: how a destination or weather-place reply is read. Real router with the production contracts. All places are made up or public NZ towns. */
class PlaceSlotReplyTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    @Test
    fun `a destination reply keeps only the place, whatever words come in front of it`() {
        val replies = mapOf(
            "navigate to Taupo" to "Taupo",
            "take me to Taupo" to "Taupo",
            "to Taupo" to "Taupo",
            "Taupo please" to "Taupo",
            "I want to go to Taupo" to "Taupo",
            "can you navigate to Taupo" to "Taupo",
            "directions to Taupo" to "Taupo",
            "drive me to Taupo" to "Taupo",
            "get me to Taupo" to "Taupo",
            "navigate to 5 Kea Street Taupo" to "5 Kea Street Taupo",
            "Taupō airport" to "Taupō airport",
        )
        for ((reply, place) in replies) {
            assertEquals(place, normalizeDestinationReply(reply), reply)
        }
    }

    @Test
    fun `a place that starts with To is kept whole when no space follows the To`() {
        assertEquals("Tokoroa", normalizeDestinationReply("Tokoroa"))
        assertEquals("Tokoroa", normalizeDestinationReply("Tokoroa please"))
    }

    @Test
    fun `a destination with nothing left after its lead words is kept as typed`() {
        assertEquals("please", normalizeDestinationReply("please"))
    }

    @Test
    fun `a weather place takes off in for or at, and a closing please`() {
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
        assertTrue(isHerePlaceReply("where I'm."))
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

    @Test
    fun `a reply that is another command runs as that command, and a same-intent reply gives its own value`() {
        val timer = router.route("set a timer for 5 minutes")
        assertTrue(placeReplyRunsOtherCommand(timer, "navigate_to"))
        assertNull(placeReplyValue(timer, "navigate_to", "destination"))

        val navigate = router.route("navigate to Taupo")
        assertFalse(placeReplyRunsOtherCommand(navigate, "navigate_to"))
        assertEquals("Taupo", placeReplyValue(navigate, "navigate_to", "destination"))

        val weather = router.route("what's the weather")
        assertTrue(placeReplyRunsOtherCommand(weather, "navigate_to"))
    }

    @Test
    fun `a plain place reply is not another command and gives no value of its own`() {
        val taupo = router.route("Taupo")
        assertTrue(taupo is QuickIntentRouter.RouteResult.FallThrough, "a bare place is not a regex command: $taupo")
        assertFalse(placeReplyRunsOtherCommand(taupo, "navigate_to"))
        assertNull(placeReplyValue(taupo, "navigate_to", "destination"))
    }
}
