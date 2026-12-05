package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2374 on device: STT pause-comma commands ("Turn off, do not disturb.") through the regex layer of
 * [QuickIntentRouter], run on the Android regex engine (ICU). Positives must match by regex. Corrections and
 * compound commands with a second comma must keep their pre-#2374 routing: the comma stays, so the regex does not
 * apply. A null classifier means every RegexMatch comes from a pattern.
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentRouterSttPauseCommaDeviceTest {

    private val router = QuickIntentRouter()

    private fun assertRegexIntent(input: String, intentName: String, duration: String? = null) {
        val result = router.route(input)
        assertTrue("\"$input\" did not match a regex: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals(input, intentName, intent.intentName)
        if (duration != null) assertEquals(input, duration, intent.params["duration_seconds"])
    }

    private fun assertFallsThrough(input: String) {
        val result = router.route(input)
        assertTrue("\"$input\" must fall through, got $result", result is QuickIntentRouter.RouteResult.FallThrough)
    }

    @Test
    fun pauseCommaCommandsMatchByRegex() {
        assertRegexIntent("Turn off, do not disturb.", "toggle_dnd_off")
        assertRegexIntent("Turn on, do not disturb.", "toggle_dnd_on")
        assertRegexIntent("Turn off, do not disturb?", "toggle_dnd_off")
        assertRegexIntent("Set a timer, 10 minutes.", "set_timer", duration = "600")
        assertRegexIntent("Turn on, the flashlight.", "toggle_flashlight_on")
        assertRegexIntent("Turn off, the torch.", "toggle_flashlight_off")
    }

    @Test
    fun politeTailPauseCommaCommandsMatchByRegex() {
        assertRegexIntent("Turn off, do not disturb, please.", "toggle_dnd_off")
        assertRegexIntent("Set a timer, 10 minutes, please.", "set_timer", duration = "600")
    }

    @Test
    fun correctionsWithASecondCommaFallThrough() {
        assertFallsThrough("Turn off, do not disturb, wait no, keep it on.")
        assertFallsThrough("Turn on, Bluetooth? No, I mean wifi.")
        assertFallsThrough("Set a timer, 10 minutes, no, 20 minutes.")
        assertFallsThrough("Turn off, actually, never mind.")
    }

    @Test
    fun sentenceSplitCorrectionsFallThrough() {
        assertFallsThrough("Turn off, do not disturb. Wait no keep it on.")
        assertFallsThrough("Turn on, Bluetooth? No I mean wifi.")
        assertFallsThrough("Set a timer, 10 minutes. No 20 minutes.")
    }

    @Test
    fun compoundCommandStillRoutesTheTimer() {
        assertRegexIntent("Turn on, the torch, and set a timer for 5 minutes.", "set_timer", duration = "300")
        assertRegexIntent("Turn on, the torch. And set a timer for 5 minutes.", "set_timer", duration = "300")
    }
}
