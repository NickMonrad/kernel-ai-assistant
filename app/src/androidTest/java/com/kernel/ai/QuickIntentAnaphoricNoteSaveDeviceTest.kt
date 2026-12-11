package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2450 on device: the anaphoric note/list save guard and the save_memory patterns of [QuickIntentRouter], run on the
 * Android regex engine (ICU). A null classifier means every RegexMatch comes from a pattern; a fall-through is asserted
 * where the phrase must reach the LLM, which has the previous answer as context.
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentAnaphoricNoteSaveDeviceTest {

    private val router = QuickIntentRouter()

    private fun assertFallsThrough(input: String) {
        val result = router.route(input)
        assertTrue("\"$input\" should fall through but routed: $result", result is QuickIntentRouter.RouteResult.FallThrough)
    }

    private fun assertRegexIntent(input: String, expectedIntent: String) {
        val result = router.route(input)
        assertTrue("\"$input\" did not match a regex: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        assertEquals(input, expectedIntent, (result as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName)
    }

    @Test
    fun anaphoricSaveToNotesFallsThroughToLlm() {
        assertFallsThrough("save that to my notes")
        assertFallsThrough("add that to my notes")
        assertFallsThrough("put that in my notes")
        assertFallsThrough("jot that down in my notes")
    }

    @Test
    fun anaphoricSaveToListFallsThroughToLlm() {
        assertFallsThrough("save that to my list")
        assertFallsThrough("save that to my shopping list")
        assertFallsThrough("put that on my shopping list")
    }

    // #2450 review: a destination or short object after "save/keep that" never becomes save_memory content.
    @Test
    fun anaphoricSaveWithDestinationOrObjectIsNotSaveMemory() {
        for (input in listOf(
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
        )) {
            val result = router.route(input)
            val intentName = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName
            assertTrue("\"$input\" must not be save_memory: $result", intentName != "save_memory")
        }
    }

    @Test
    fun existingSaveMemoryPositivesStillRouteToSaveMemory() {
        assertRegexIntent("remember that my wifi password is 12345", "save_memory")
        assertRegexIntent("save to memory: important note", "save_memory")
        assertRegexIntent("save to memory that I like green tea", "save_memory")
        assertRegexIntent("save that I prefer dark mode", "save_memory")
        assertRegexIntent("save that my notes are in the drawer", "save_memory")
    }
}
