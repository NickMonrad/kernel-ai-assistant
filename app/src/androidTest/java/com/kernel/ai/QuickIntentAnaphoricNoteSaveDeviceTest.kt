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

    @Test
    fun existingSaveMemoryPositivesStillRouteToSaveMemory() {
        assertRegexIntent("remember that my wifi password is 12345", "save_memory")
        assertRegexIntent("save to memory: important note", "save_memory")
        assertRegexIntent("save to memory that I like green tea", "save_memory")
        assertRegexIntent("save that I prefer dark mode", "save_memory")
    }
}
