package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2475 on device: question or list-context follow-ups ("what's the next one", "back one page") must fall through
 * to the LLM, while plain skip commands keep routing to next_track / previous_track. The regex layer runs on the
 * Android ICU engine here, which the JVM unit tests cannot cover (#1968).
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentMediaListFollowUpDeviceTest {

    private val router = QuickIntentRouter()

    private fun assertRegexRoute(input: String, expectedIntent: String) {
        val result = router.route(input)
        assertTrue("\"$input\" did not match a regex: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        assertEquals(expectedIntent, (result as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName)
    }

    private fun assertFallsThrough(input: String) {
        val result = router.route(input)
        assertTrue("\"$input\" should fall through but routed: $result", result is QuickIntentRouter.RouteResult.FallThrough)
    }

    @Test
    fun nextOneQuestionsAndListFollowUpsFallThroughToTheModel() {
        assertFallsThrough("and the next one?")
        assertFallsThrough("what's the next one")
        assertFallsThrough("the next one on the list")
        assertFallsThrough("next one on my list")
        assertFallsThrough("next one from the list")
    }

    @Test
    fun previousOneQuestionsAndListFollowUpsFallThroughToTheModel() {
        assertFallsThrough("and the previous one?")
        assertFallsThrough("what was the previous one")
        assertFallsThrough("previous one in the list")
        assertFallsThrough("back one page")
        assertFallsThrough("go back one step")
        assertFallsThrough("last song I added to the list")
        assertFallsThrough("what was the last song")
    }

    @Test
    fun plainSkipCommandsStillRouteToTrackChanges() {
        assertRegexRoute("next one", "next_track")
        assertRegexRoute("next song", "next_track")
        assertRegexRoute("next song?", "next_track")
        assertRegexRoute("skip", "next_track")
        assertRegexRoute("skip the track", "next_track")
        assertRegexRoute("skip the song?", "next_track")
        assertRegexRoute("skip one", "next_track")
        assertRegexRoute("previous one", "previous_track")
        assertRegexRoute("previous track", "previous_track")
        assertRegexRoute("go back one song", "previous_track")
        assertRegexRoute("back one", "previous_track")
        assertRegexRoute("last song", "previous_track")
        assertRegexRoute("last track", "previous_track")
    }
}
