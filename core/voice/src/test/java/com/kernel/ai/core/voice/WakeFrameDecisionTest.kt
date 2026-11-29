package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Frame routing for the wake detector (#2018).
 *
 * Scores at or above the high threshold activate without STT verification. Scores in
 * [low, high) go to the verifier when one is wired. Everything else is ignored.
 *
 * The production high threshold is the owner's interim pick from the sweep table produced by
 * `scripts/wake_threshold_sweep.py` on the #2012 corpus (see
 * docs/evidence/wake-verifier/fast-path-sweep-2018.md). The pin test below guards against an
 * accidental edit; re-sweep and update it deliberately rather than editing it by hand.
 * The routing tests derive their scores from the constants so they stay valid after a re-sweep.
 */
class WakeFrameDecisionTest {

    private val low = WAKE_WORD_DEFAULT_LOW_THRESHOLD
    private val high = WAKE_WORD_DEFAULT_THRESHOLD

    @Test
    fun `production fast path threshold is the owner-selected sweep value`() {
        assertEquals(0.75f, WAKE_WORD_DEFAULT_THRESHOLD)
    }

    @Test
    fun `score in the verifier band below the fast path is verified, not accepted`() {
        val midBand = (low + high) / 2f
        assertEquals(
            WakeFrameDecision.VERIFY,
            decideWakeFrame(confidence = midBand, highThreshold = high, lowThreshold = low, verifierWired = true),
        )
    }

    @Test
    fun `score at the production fast path threshold is accepted without the verifier`() {
        assertEquals(
            WakeFrameDecision.FAST_ACCEPT,
            decideWakeFrame(confidence = high, highThreshold = high, lowThreshold = low, verifierWired = true),
        )
        assertEquals(
            WakeFrameDecision.FAST_ACCEPT,
            decideWakeFrame(confidence = 0.95f, highThreshold = high, lowThreshold = low, verifierWired = false),
        )
    }

    @Test
    fun `score just below the fast path threshold never bypasses verification`() {
        val justBelow = Math.nextDown(high)
        assertEquals(
            WakeFrameDecision.VERIFY,
            decideWakeFrame(confidence = justBelow, highThreshold = high, lowThreshold = low, verifierWired = true),
        )
    }

    @Test
    fun `low band boundary is inclusive and scores below it are ignored`() {
        assertEquals(
            WakeFrameDecision.VERIFY,
            decideWakeFrame(confidence = low, highThreshold = high, lowThreshold = low, verifierWired = true),
        )
        assertEquals(
            WakeFrameDecision.IGNORE,
            decideWakeFrame(confidence = Math.nextDown(low), highThreshold = high, lowThreshold = low, verifierWired = true),
        )
    }

    @Test
    fun `without a verifier the band below the fast path is ignored`() {
        val midBand = (low + high) / 2f
        assertEquals(
            WakeFrameDecision.IGNORE,
            decideWakeFrame(confidence = midBand, highThreshold = high, lowThreshold = low, verifierWired = false),
        )
    }
}
