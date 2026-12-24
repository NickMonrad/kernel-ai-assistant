package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2979: a refused destination, weather place, alarm day or timer label opens its question, so the next message is the
 * answer. A value that is accepted, or no value, opens nothing. All places here are made up or public NZ towns.
 */
class DestinationAndPlaceQuestionTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())
    private val tooLong = "one two three four five six seven eight nine ten eleven twelve thirteen"

    @Test
    fun `a refused destination opens the destination question with no other params kept`() {
        val pending = router.pendingSlotFor("navigate_to", mapOf("destination" to tooLong))

        assertEquals("destination", pending?.missingSlot?.name)
        assertEquals("Where would you like to go?", pending?.missingSlot?.promptTemplate)
        assertTrue(pending!!.existingParams.isEmpty(), "no other params: ${pending.existingParams}")
    }

    @Test
    fun `an accepted destination opens no question`() {
        assertNull(router.pendingSlotFor("navigate_to", mapOf("destination" to "Taupo")))
        assertNull(router.pendingSlotFor("navigate_to", mapOf("destination" to "5 Kea Street Taupo")))
    }

    @Test
    fun `a destination routed by regex that is too long opens the destination question`() {
        val route = router.route("navigate to $tooLong")

        val intent = (route as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("navigate_to", intent.intentName)
        assertEquals("destination", router.pendingSlotFor(intent.intentName, intent.params)?.missingSlot?.name)
    }

    @Test
    fun `the regex routes that work now still route to navigate_to with no question`() {
        for ((phrase, destination) in listOf(
            "navigate to Taupo" to "Taupo",
            "take me home" to "home",
            "directions to Taupo" to "Taupo",
            "navigate to 5 Kea Street Taupo" to "5 Kea Street Taupo",
            "navigate to mum's place" to "mum's place",
        )) {
            val intent = (router.route(phrase) as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(destination, intent.params["destination"], phrase)
            assertNull(router.pendingSlotFor(intent.intentName, intent.params), phrase)
        }
    }

    @Test
    fun `a bare navigate still asks for the destination through its regex, as before`() {
        val route = router.route("navigate")

        assertEquals("destination", (route as QuickIntentRouter.RouteResult.NeedsSlot).missingSlot.name)
    }

    @Test
    fun `weather with no place asks nothing, and a place that is accepted asks nothing`() {
        assertNull(router.pendingSlotFor("get_weather", emptyMap()))
        assertNull(router.pendingSlotFor("get_weather", mapOf("location" to "Taupo")))
    }

    @Test
    fun `a refused weather place opens the place question`() {
        val pending = router.pendingSlotFor("get_weather", mapOf("location" to "1"))

        assertEquals("location", pending?.missingSlot?.name)
        assertEquals("Which city or area would you like the weather for?", pending?.missingSlot?.promptTemplate)
    }

    @Test
    fun `a refused alarm day opens the day question and keeps the time`() {
        val pending = router.pendingSlotFor("set_alarm", mapOf("time" to "7:00", "day" to "funday"))

        assertEquals("day", pending?.missingSlot?.name)
        assertEquals(mapOf("time" to "7:00"), pending?.existingParams)
    }

    @Test
    fun `an accepted alarm day, and no day, open nothing`() {
        assertNull(router.pendingSlotFor("set_alarm", mapOf("time" to "7:00", "day" to "monday")))
        assertNull(router.pendingSlotFor("set_alarm", mapOf("time" to "7:00")))
    }

    @Test
    fun `a blank timer label opens the label question and keeps the duration`() {
        val pending = router.pendingSlotFor("set_timer", mapOf("duration_seconds" to "300", "label" to "   "))

        assertEquals("label", pending?.missingSlot?.name)
        assertEquals(mapOf("duration_seconds" to "300"), pending?.existingParams)
    }
}
