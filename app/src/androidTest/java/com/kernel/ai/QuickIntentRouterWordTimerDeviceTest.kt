package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2357 on device: written-out set_timer durations ("set a timer for ten minutes") through the regex layer of
 * [QuickIntentRouter], run on the Android regex engine (ICU). asr4all writes durations as words, so these must route
 * by regex with the right duration_seconds, not fall through to the classifier or the LLM. A null classifier means
 * every RegexMatch comes from a pattern.
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentRouterWordTimerDeviceTest {

    private val router = QuickIntentRouter()

    private fun assertWrittenTimer(input: String, seconds: String) {
        val result = router.route(input)
        assertTrue("\"$input\" did not match a regex: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals(input, "set_timer", intent.intentName)
        assertEquals(input, seconds, intent.params["duration_seconds"])
        assertEquals("\"$input\" must not take the duration words as a label", null, intent.params["label"])
    }

    @Test
    fun writtenDurationsRouteByRegexWithTheirSeconds() {
        assertWrittenTimer("set a timer for ten minutes", "600")
        assertWrittenTimer("set a timer for forty five seconds", "45")
        assertWrittenTimer("set a timer for half an hour", "1800")
        assertWrittenTimer("start a timer for eleven minutes", "660")
        assertWrittenTimer("create a timer for thirty-five seconds", "35")
        assertWrittenTimer("set a timer for ten minutes and thirty seconds", "630")
        assertWrittenTimer("set a timer for an hour and a half", "5400")
        assertWrittenTimer("SET A TIMER FOR TEN MINUTES", "600")
    }
}
