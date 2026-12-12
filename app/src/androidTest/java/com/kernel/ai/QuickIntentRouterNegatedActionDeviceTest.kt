package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2566 on device: a negated action clause ("can't set a timer", "didn't set my alarm") must fall through, and the
 * positive forms must still route, through the regex layer of [QuickIntentRouter] on the Android regex engine (ICU).
 * A null classifier means every RegexMatch comes from a pattern. The curly apostrophe and the clause-end lookahead
 * are the parts of the negation guard that ICU must accept.
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentRouterNegatedActionDeviceTest {

    private val router = QuickIntentRouter()

    private fun assertFallsThrough(input: String) {
        val result = router.route(input)
        assertTrue("\"$input\" must fall through, was $result", result is QuickIntentRouter.RouteResult.FallThrough)
    }

    private fun assertRegexIntent(input: String, intentName: String) {
        val result = router.route(input)
        assertTrue("\"$input\" did not match a regex: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        assertEquals(input, intentName, (result as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName)
    }

    @Test
    fun negatedActionClausesFallThrough() {
        assertFallsThrough("can't set a timer for 5 minutes")
        assertFallsThrough("Jandal won’t set a timer for 5 minutes")
        assertFallsThrough("Jandal didn't set my alarm for 7am")
        assertFallsThrough("Jandal didn't set my alarm for 7:30am")
        assertFallsThrough("it isn't playing music")
        assertFallsThrough("don't text dad, call mum")
    }

    @Test
    fun positiveFormsStillRoute() {
        assertRegexIntent("set a timer for 5 minutes", "set_timer")
        assertRegexIntent("set an alarm for 7am", "set_alarm")
        assertRegexIntent("play Don't Stop Me Now", "play_media")
    }
}
