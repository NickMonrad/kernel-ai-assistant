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

    /** The full stop was the whole memory. Without it, "save that" always went to the model. */
    @Test
    fun `save that with a full stop saves no memory of a full stop`() {
        for (said in listOf("Save that.", "save that!", "By the way, save that.", "Please keep that."))
            org.junit.jupiter.api.Assertions.assertTrue(QuickIntentRouter().route(said) is QuickIntentRouter.RouteResult.FallThrough, said)
        val saved = QuickIntentRouter().route("Save that the bin goes out on Tuesday.") as QuickIntentRouter.RouteResult.RegexMatch
        assertEquals("save_memory", saved.intent.intentName)
    }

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

    // #2450 review: the save_memory lookahead rejects a following preposition or a short noun, so "that" is never
    // stored as content together with its destination or object.
    @ParameterizedTest(name = "anaphoric save with destination is not save_memory: {0}")
    @ValueSource(
        strings = [
            "save that as a new note",
            "save that to a new note",
            "save that to my to do list",
            "save that to my grocery shopping list",
            "save that to my notebook",
            "save that to my journal",
            "save that to my memory",
            "save that in my phone",
            "save that in my reminders",
            "save that for later",
            "keep that in mind",
            "save that note to my notes",
            "save that list to my notes",
            "save that one",
            "save that answer",
            "save that recipe to my notes",
        ],
    )
    fun `anaphoric save with a destination or object is not save_memory`(input: String) {
        val result = router.route(input)
        val intentName = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName
        assertNotEquals("save_memory", intentName, input)
    }

    @ParameterizedTest(name = "existing save_memory still routes: {0}")
    @ValueSource(
        strings = [
            "remember that my wifi password is 12345",
            "save to memory: important note",
            "save to memory that I like green tea",
            "save that I prefer dark mode",
            "save that my notes are in the drawer",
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
