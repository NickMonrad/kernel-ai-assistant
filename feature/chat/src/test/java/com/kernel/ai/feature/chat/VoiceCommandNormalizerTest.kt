package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2762: the shared voice normaliser and the Chat voice routing seam. The real router is used throughout. */
class VoiceCommandNormalizerTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    @Test
    fun `number words become digits`() {
        assertEquals("what is the square root of 21", VoiceCommandNormalizer.normalize("what is the square root of twenty one"))
    }

    @Test
    fun `list ellipsis gets its verb and list name`() {
        assertEquals("add milk to shopping list", VoiceCommandNormalizer.normalize("milk to shopping list"))
    }

    @Test
    fun `normaliser reports each change to the log callback`() {
        val logged = mutableListOf<String>()
        VoiceCommandNormalizer.normalize("what is the square root of twenty one") { logged += it }
        assertEquals(listOf("normalized voice command \"what is the square root of twenty one\" -> \"what is the square root of 21\""), logged)
    }

    @Test
    fun `chat voice square root routes calculate_arithmetic with sqrt`() {
        val result = VoiceCommandNormalizer.routeVoiceTranscript(router, "what is the square root of twenty one")
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals("calculate_arithmetic", match.intent.intentName)
        assertEquals("sqrt(21)", match.intent.params["expression"])
    }

    @Test
    fun `typed square root is unchanged and still falls through`() {
        // Typed Chat input routes the raw text with the plain router, as before #2762.
        val typed = router.route("what is the square root of twenty one")
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, typed)
    }

    @Test
    fun `chat voice SMS body keeps the spoken words`() {
        val spoken = "text Sam saying I'll be there in twenty minutes"
        val result = VoiceCommandNormalizer.routeVoiceTranscript(router, spoken)
        assertEquals(router.route(spoken), result)
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals("send_sms", match.intent.intentName)
        assertEquals("I'll be there in twenty minutes", match.intent.params["message"])
    }

    @Test
    fun `chat voice list item keeps the spoken words`() {
        // Normalising would make the item "20 eggs". A list item is a dictated payload, so the raw route is used.
        val spoken = "add twenty eggs to my shopping list"
        val result = VoiceCommandNormalizer.routeVoiceTranscript(router, spoken)
        assertEquals(router.route(spoken), result)
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals("add_to_list", match.intent.intentName)
        assertEquals("twenty eggs", match.intent.params["item"])
    }

    @Test
    fun `a voice fall-through with normalised text that routes nowhere stays raw`() {
        // "tell me about twenty eggs" normalises to "tell me about 20 eggs", which still falls through. The model gets the raw words.
        val spoken = "tell me about twenty eggs"
        assertEquals(router.route(spoken), VoiceCommandNormalizer.routeVoiceTranscript(router, spoken))
    }

    @Test
    fun `voice routing never returns a normalised payload from the router`() {
        val spoken = "remember that twenty dollars is my budget"
        val result = VoiceCommandNormalizer.routeVoiceTranscript(router, spoken)
        assertTrue(result == router.route(spoken)) { "payload route must equal the raw route: $result" }
    }
}
