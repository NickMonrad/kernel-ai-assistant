package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2406 on device: a bare "last one" is a list ordinal, not a track change, so it must fall through
 * to the LLM. Track phrasings with a media noun keep routing to previous_track. The regex layer runs
 * on the Android ICU engine here, which the JVM unit tests cannot cover (#1968).
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentPreviousTrackLastOneDeviceTest {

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
    fun bareLastOneFollowUpFallsThroughToTheModel() {
        assertFallsThrough("And the last one?")
        assertFallsThrough("what was the last one")
    }

    @Test
    fun lastSongAndLastTrackStillRouteToPreviousTrack() {
        assertRegexRoute("last song", "previous_track")
        assertRegexRoute("last track", "previous_track")
        assertRegexRoute("play the last track", "previous_track")
    }

    @Test
    fun previousOneAndBackOneStillRouteToPreviousTrack() {
        assertRegexRoute("previous one", "previous_track")
        assertRegexRoute("back one", "previous_track")
    }
}
