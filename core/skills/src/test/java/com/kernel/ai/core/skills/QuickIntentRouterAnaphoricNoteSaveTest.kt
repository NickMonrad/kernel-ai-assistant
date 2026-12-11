package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * #2450 — "save that to my notes" must not become save_memory with "to my notes" as content.
 * The router cannot read the previous answer, so these fall through to Gemma, which has the chat context.
 *
 * Run with: ./gradlew :core:skills:testDebugUnitTest --tests "*.QuickIntentRouterAnaphoricNoteSaveTest"
 */
class QuickIntentRouterAnaphoricNoteSaveTest {

    private val router = QuickIntentRouter()

    @ParameterizedTest(name = "falls through to Gemma: {0}")
    @ValueSource(
        strings = [
            // The four phrasings from the issue.
            "save that to my notes",
            "add that to my notes",
            "put that in my notes",
            "jot that down in my notes",
            // Sibling destinations and variants.
            "save that to my list",
            "save that to my shopping list",
            "put that on my shopping list",
            "store that in the notes",
            "save this to my notes",
            "save it in my notes",
            "jot that down to my notes",
        ],
    )
    fun `anaphoric save to notes or list falls through`(input: String) {
        val result = router.route(input)
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, result, input)
    }

    @ParameterizedTest(name = "never save_memory with destination text: {0}")
    @ValueSource(
        strings = [
            "save that to my notes",
            "add that to my notes",
            "put that in my notes",
            "jot that down in my notes",
        ],
    )
    fun `anaphoric note save is never save_memory`(input: String) {
        val result = router.route(input)
        val intentName = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName
        assertNotEquals("save_memory", intentName, input)
        assertEquals(null, intentName, input)
    }

    @ParameterizedTest(name = "existing save_memory still routes: {0}")
    @ValueSource(
        strings = [
            "remember that my wifi password is 12345",
            "save to memory: important note",
            "save to memory that I like green tea",
            "save that I prefer dark mode",
            "note that my dog is called Biscuit",
        ],
    )
    fun `existing save_memory positives still route`(input: String) {
        val result = router.route(input)
        val intentName = when (result) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
            else -> null
        }
        assertEquals("save_memory", intentName, input)
    }

    // Sibling check (not changed by #2450): a bare "remember that" has no content, so no save_memory is produced.
    @ParameterizedTest(name = "bare remember-that is not save_memory: {0}")
    @ValueSource(strings = ["remember that", "remember that it"])
    fun `bare remember that does not store the anaphor as content`(input: String) {
        val result = router.route(input)
        val intentName = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName
        assertNotEquals("save_memory", intentName, input)
    }

    @Test
    fun `save a note that still creates a note`() {
        val result = router.route("save a note that buy milk")
        val intentName = when (result) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
            else -> null
        }
        assertEquals("create_note", intentName)
    }
}
