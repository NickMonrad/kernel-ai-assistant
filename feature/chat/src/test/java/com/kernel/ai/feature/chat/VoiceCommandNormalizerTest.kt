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

    /** #2762 review: a normalised route must never run a timer, alarm or DND action from a misheard or question transcript. */
    private fun assertRoutesAsRaw(spoken: String) {
        assertEquals(router.route(spoken), VoiceCommandNormalizer.routeVoiceTranscript(router, spoken), spoken)
    }

    @Test
    fun `misheard timer label keeps its words`() = assertRoutesAsRaw("sarah a timer for ten minutes called twenty one pilots")

    @Test
    fun `misheard timer label with the three bears keeps its words`() =
        assertRoutesAsRaw("sit a timer for five minutes called the three bears")

    @Test
    fun `misheard alarm phrase with a time keeps its words`() = assertRoutesAsRaw("set a twenty five minute time called two eggs")

    @Test
    fun `question about a timer does not set one`() = assertRoutesAsRaw("is a twenty minute timer enough for rice")

    @Test
    fun `how long question about a timer does not set one`() = assertRoutesAsRaw("how long is a forty five minute timer")

    @Test
    fun `why question about a timer does not set one`() = assertRoutesAsRaw("why is a forty five minute timer too long")

    @Test
    fun `misheard cancel of a song title does not cancel a timer`() = assertRoutesAsRaw("cancel the time of my life song")

    @Test
    fun `what-is question about a timer does not list timers`() = assertRoutesAsRaw("what is a forty five minute timer")

    @Test
    fun `what's-a question about a timer song does not set one`() = assertRoutesAsRaw("what's a good twenty minute timer song")

    @Test
    fun `weather place with a number word keeps its words`() = assertRoutesAsRaw("weather in one tree hill")

    @Test
    fun `place name that contains a number word keeps its words`() = assertRoutesAsRaw("what's the weather in Twentyman")

    @Test
    fun `street name with number words keeps its words`() = assertRoutesAsRaw("weather on twenty first street")
}
