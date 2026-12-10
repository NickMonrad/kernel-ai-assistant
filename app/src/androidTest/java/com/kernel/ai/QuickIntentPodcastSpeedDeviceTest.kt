package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2455 on device: the podcast_speed regexes and the long-input guard of [QuickIntentRouter], run on the Android regex
 * engine (ICU). A null classifier means every RegexMatch comes from a pattern; a fall-through is asserted where the
 * phrase must reach the LLM.
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentPodcastSpeedDeviceTest {

    private val router = QuickIntentRouter()

    private fun assertRegexRate(input: String, expectedRate: String) {
        val result = router.route(input)
        assertTrue("\"$input\" did not match a regex: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals(input, "podcast_speed", intent.intentName)
        assertEquals(input, expectedRate, intent.params["rate"])
    }

    private fun assertFallsThrough(input: String) {
        val result = router.route(input)
        assertTrue("\"$input\" should fall through but routed: $result", result is QuickIntentRouter.RouteResult.FallThrough)
    }

    @Test
    fun podcastSpeedCommandsRouteWithTheirRate() {
        assertRegexRate("play faster", "1.5")
        assertRegexRate("play slower", "0.75")
        assertRegexRate("speed up the podcast", "1.5")
        assertRegexRate("slow down the podcast", "0.75")
        assertRegexRate("normal speed", "1.0")
        assertRegexRate("play at 1.5x", "1.5")
    }

    // #2455 review follow-up: the play-at, set-playback, trailing-please and common phrasings.
    @Test
    fun playAtNormalSpeedRoutesToPodcastSpeed() {
        assertRegexRate("play at normal speed", "1.0")
        assertRegexRate("play at normal speed please", "1.0")
    }

    @Test
    fun setPlaybackToNormalSpeedRoutesToPodcastSpeed() {
        assertRegexRate("set podcast playback to normal speed", "1.0")
        assertRegexRate("set playback to normal speed", "1.0")
    }

    @Test
    fun trailingPleaseWorksOnPodcastSpeedPatterns() {
        assertRegexRate("speed up the podcast please", "1.5")
        assertRegexRate("slow down the audio please", "0.75")
        assertRegexRate("set speed to 1.5x please", "1.5")
    }

    @Test
    fun commonSpeedPhrasingsRouteToPodcastSpeed() {
        assertRegexRate("speed it up", "1.5")
        assertRegexRate("slow it down", "0.75")
        assertRegexRate("make it faster", "1.5")
        assertRegexRate("make it slower", "0.75")
        assertRegexRate("make it a bit faster", "1.5")
        assertRegexRate("can you play this a bit faster", "1.5")
        assertRegexRate("double speed", "2.0")
        assertRegexRate("half speed", "0.5")
        assertRegexRate("play at 1.25x", "1.25")
        assertRegexRate("play at 1.5 x", "1.5")
    }

    // Round 2 (#2455): rate range, bare conversational forms and the request tail of a long paste.
    @Test
    fun outOfRangeRatesAndBareSpeedWordsDoNotRouteToPodcastSpeed() {
        for (input in listOf("set speed to 0", "set the speed to 100", "set it to 50", "play at 50x", "Much faster.", "a bit slower")) {
            val result = router.route(input)
            assertTrue(
                "\"$input\" must not route to podcast_speed: $result",
                result !is QuickIntentRouter.RouteResult.RegexMatch || result.intent.intentName != "podcast_speed",
            )
        }
    }

    @Test
    fun longPasteEndingInARequestFallsThrough() {
        val body = "the team agreed that the new process is quicker than the old one but the approval queue is " +
            "still slow and the budget review needs more detail from finance before the end of the quarter. "
        assertFallsThrough("Remember that " + body.repeat(3) + "summarise this")
        assertFallsThrough("Text from the meeting: " + body.repeat(3) + "summarise this")
    }

    // #2455 review: an out-of-range play-at rate is not a play_media query, and the widened request tail falls through.
    @Test
    fun outOfRangePlayAtDoesNotReachPlayMedia() {
        for (input in listOf("play at 4x", "play at 0.25x", "play at .x")) {
            assertFallsThrough(input)
        }
    }

    @Test
    fun widenedRequestTailsFallThroughOnALongPaste() {
        val body = "the team agreed that the new process is quicker than the old one but the approval queue is " +
            "still slow and the budget review needs more detail from finance before the end of the quarter. "
        val lead = body.repeat(3)
        for (tail in listOf(
            "summarise this for me please",
            "translate this into French",
            "summarise in three bullet points",
            "sum this up",
            "give me the key points",
            "summarize this, thank you",
            "summarise this \uD83D\uDE4F",
            "What are the action items",
        )) {
            assertFallsThrough(lead + tail)
        }
    }

    @Test
    fun fasterInProseDoesNotRouteToPodcastSpeed() {
        assertFallsThrough("The train was faster than the bus so I summarise this")
        assertFallsThrough("Would it be faster to walk there")
    }

    @Test
    fun longPasteWithFasterAndSlowerFallsThrough() {
        // The repeated unit holds both words, so "faster" and "slower" repeat across the 400-word paste.
        val unit = "The quarterly review found that the new process was faster than expected, " +
            "but the approval queue stayed slower than the team wanted. "
        val paste = unit.repeat(18) + "summarise this"
        assertTrue("paste must be long", paste.split(" ").size >= 300)
        assertFallsThrough(paste)
    }
}
