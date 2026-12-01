package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2256 (review of #2279): route-level guards for fast-path labels that the classifier confuses.
 *
 * Each case goes through QuickIntentRouter.route(), so the regex stage runs first as in production. The classifier fake
 * returns the wrong label that the MiniLM measurement produced, so these guards hold whatever the phrase vectors do.
 */
class QuickIntentRouterFastPathAmbiguityTest {

    private class FixedClassifier(private val intentName: String?, private val confidence: Float) :
        QuickIntentRouter.IntentClassifier {
        override fun classify(input: String) =
            intentName?.let { QuickIntentRouter.IntentClassifier.Classification(it, confidence) }
    }

    private fun route(input: String, classifierIntent: String?, confidence: Float = 0.90f) =
        QuickIntentRouter(classifier = FixedClassifier(classifierIntent, confidence)).route(input)

    private fun assertRegexMatch(expected: String, result: QuickIntentRouter.RouteResult) {
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals(expected, match.intent.intentName)
    }

    private fun assertClassifierMatch(expected: String, needsConfirmation: Boolean, result: QuickIntentRouter.RouteResult) {
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.ClassifierMatch::class.java, result)
        assertEquals(expected, match.intent.intentName)
        assertEquals(needsConfirmation, match.needsConfirmation)
    }

    // ── Track direction: the classifier cannot tell "skip a track" from "skip back", so it must not run unconfirmed. ──

    @Test
    fun `skip back is previous track by regex even when the classifier says next`() {
        assertRegexMatch("previous_track", route("skip back", "next_track", 0.87f))
    }

    @Test
    fun `skip back a track is previous track by regex`() {
        assertRegexMatch("previous_track", route("skip back a track", "next_track", 0.87f))
    }

    @Test
    fun `skip backwards is previous track by regex`() {
        assertRegexMatch("previous_track", route("skip backwards", "next_track", 0.87f))
    }

    @Test
    fun `skip back one is previous track by regex`() {
        assertRegexMatch("previous_track", route("skip back one", "next_track", 0.87f))
    }

    @Test
    fun `skip a track that the classifier reads as previous asks for confirmation`() {
        assertClassifierMatch("previous_track", needsConfirmation = true, route("skip a track", "previous_track", 0.933f))
    }

    @Test
    fun `skip a track that the classifier reads as next still asks for confirmation`() {
        assertClassifierMatch("next_track", needsConfirmation = true, route("skip a track", "next_track", 0.872f))
    }

    @Test
    fun `skip forward a track that the classifier reads as previous asks for confirmation`() {
        assertClassifierMatch("previous_track", needsConfirmation = true, route("skip forward a track", "previous_track", 0.889f))
    }

    @Test
    fun `skip ahead a track that the classifier reads as previous asks for confirmation`() {
        assertClassifierMatch("previous_track", needsConfirmation = true, route("skip ahead a track", "previous_track", 0.889f))
    }

    @Test
    fun `play the next song is next track by regex even when the classifier says previous`() {
        assertRegexMatch("next_track", route("play the next song", "previous_track", 0.866f))
    }

    // ── Quiet mode on/off: "off" phrasings must never turn Do Not Disturb on. ──

    @Test
    fun `deactivate quiet mode is off by regex even when the classifier says on`() {
        assertRegexMatch("toggle_dnd_off", route("deactivate quiet mode", "toggle_dnd_on", 0.913f))
    }

    @Test
    fun `turn quiet mode off please is off by regex`() {
        assertRegexMatch("toggle_dnd_off", route("turn quiet mode off please", "toggle_dnd_on", 0.90f))
    }

    @Test
    fun `turn do not disturb off is off by regex`() {
        assertRegexMatch("toggle_dnd_off", route("turn do not disturb off", "toggle_dnd_on", 0.90f))
    }

    @Test
    fun `unmute my phone is off by regex`() {
        assertRegexMatch("toggle_dnd_off", route("unmute my phone", "toggle_dnd_on", 0.90f))
    }

    @Test
    fun `unmute notifications is off by regex`() {
        assertRegexMatch("toggle_dnd_off", route("unmute notifications", "toggle_dnd_on", 0.90f))
    }

    @Test
    fun `turn quiet mode on is still on by regex`() {
        assertRegexMatch("toggle_dnd_on", route("turn quiet mode on", "toggle_dnd_off", 0.90f))
    }

    @Test
    fun `verbless quiet mode off is off by regex even when the classifier says on`() {
        listOf("quiet mode off please", "quiet mode off now", "quiet mode off thanks", "quiet mode off for now").forEach {
            assertRegexMatch("toggle_dnd_off", route(it, "toggle_dnd_on", 0.876f))
        }
    }

    @Test
    fun `verbless quiet mode on and silent mode off are DND by regex`() {
        assertRegexMatch("toggle_dnd_on", route("quiet mode on", "toggle_dnd_off", 0.90f))
        assertRegexMatch("toggle_dnd_off", route("silent mode off", "toggle_dnd_on", 0.90f))
    }

    @Test
    fun `quiet and silent mode off with words before off stay off by regex`() {
        listOf(
            "turn quiet mode completely off",
            "turn quiet mode right off",
            "turn silent mode back off",
            "turn dnd fully off",
            "switch silent mode to off",
            "switch do not disturb to off",
        ).forEach { assertRegexMatch("toggle_dnd_off", route(it, "toggle_dnd_on", 0.90f)) }
    }

    @Test
    fun `unmute call wordings do not turn DND off, even when the classifier says so`() {
        listOf("unmute phone call", "unmute phone call please", "unmute phone call now").forEach {
            assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route(it, "toggle_dnd_off", 0.879f))
        }
        listOf("unmute my phone mic", "unmute my phone on this call", "unmute my phone's microphone").forEach {
            assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route(it, null))
        }
    }

    @Test
    fun `scheduled and question DND wordings are not DND by regex`() {
        listOf("do not disturb on weekends", "silent mode off at 7am", "quiet mode on or off", "do not disturb on?").forEach {
            val result = route(it, null)
            assertTrue(
                result !is QuickIntentRouter.RouteResult.RegexMatch ||
                    result.intent.intentName !in setOf("toggle_dnd_on", "toggle_dnd_off"),
                it,
            )
        }
    }

    @Test
    fun `turn silent mode all the way off is DND off by regex`() {
        assertRegexMatch("toggle_dnd_off", route("turn silent mode all the way off", "toggle_dnd_on", 0.90f))
    }

    @Test
    fun `turn on quiet mode until I turn it off is DND on by regex`() {
        assertRegexMatch("toggle_dnd_on", route("turn on quiet mode until I turn it off", "toggle_dnd_off", 0.90f))
    }

    @Test
    fun `compound requests that turn DND on and something else off stay DND on by regex`() {
        listOf("turn quiet mode on and the lights off", "switch quiet mode on and switch the tv off").forEach {
            assertRegexMatch("toggle_dnd_on", route(it, "toggle_dnd_off", 0.90f))
        }
    }

    @Test
    fun `self-corrections that end on off stay DND off by regex`() {
        listOf("turn quiet mode on, no wait, off", "put dnd on, actually off").forEach {
            assertRegexMatch("toggle_dnd_off", route(it, "toggle_dnd_on", 0.90f))
        }
    }

    @Test
    fun `plural call and mic wordings do not turn DND off, even when the classifier says so`() {
        listOf("unmute phone calls", "unmute my phone during calls").forEach {
            assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route(it, "toggle_dnd_off", 0.90f))
        }
    }

    @Test
    fun `classifier DND match asks for confirmation because its direction is a guess`() {
        assertClassifierMatch("toggle_dnd_on", needsConfirmation = true, route("get rid of quiet mode", "toggle_dnd_on", 0.899f))
        assertClassifierMatch("toggle_dnd_off", needsConfirmation = true, route("zebra quux frobnicate", "toggle_dnd_off", 0.95f))
    }

    // ── Flashlight: "light" alone is ambiguous with smart-home lights, so a classifier match must confirm. ──

    @Test
    fun `lights off please from the classifier as flashlight off asks for confirmation`() {
        assertClassifierMatch("toggle_flashlight_off", needsConfirmation = true, route("lights off please", "toggle_flashlight_off", 0.884f))
    }

    @Test
    fun `classifier flashlight match that names a torch still runs without confirmation`() {
        assertClassifierMatch("toggle_flashlight_on", needsConfirmation = false, route("zebra torch quux", "toggle_flashlight_on", 0.90f))
    }
}
