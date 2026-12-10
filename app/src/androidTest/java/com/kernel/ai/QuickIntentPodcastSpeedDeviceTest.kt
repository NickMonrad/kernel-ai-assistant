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

    @Test
    fun fasterInProseDoesNotRouteToPodcastSpeed() {
        assertFallsThrough("The train was faster than the bus so I summarise this")
        assertFallsThrough("Would it be faster to walk there")
    }

    @Test
    fun longPasteWithFasterAndSlowerFallsThrough() {
        val paste = "The quarterly review found that the new process was faster than expected, but the approval " +
            "queue stayed slower than the team wanted. ".repeat(12) + "summarise this"
        assertFallsThrough(paste)
    }
}
