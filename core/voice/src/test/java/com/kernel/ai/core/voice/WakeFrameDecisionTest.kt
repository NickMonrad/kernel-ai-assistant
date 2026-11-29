package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Frame routing for the wake detector (#2018).
 *
 * Scores at or above the high threshold activate without STT verification. Scores in
 * [low, high) go to the verifier when one is wired. Everything else is ignored. The
 * production default high threshold must keep the 0.65–0.88 band verified: #2018 measured
 * that the old 0.65 fast path accepted 90/700 near-miss phrases unverified.
 */
class WakeFrameDecisionTest {

    private val low = WAKE_WORD_DEFAULT_LOW_THRESHOLD
    private val high = WAKE_WORD_DEFAULT_THRESHOLD

    @Test
    fun `score above the old fast path but below the production fast path is verified, not accepted`() {
        assertEquals(
            WakeFrameDecision.VERIFY,
            decideWakeFrame(confidence = 0.70f, highThreshold = high, lowThreshold = low, verifierWired = true),
        )
        assertEquals(
            WakeFrameDecision.VERIFY,
            decideWakeFrame(confidence = 0.87f, highThreshold = high, lowThreshold = low, verifierWired = true),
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
        assertEquals(
            WakeFrameDecision.IGNORE,
            decideWakeFrame(confidence = 0.70f, highThreshold = high, lowThreshold = low, verifierWired = false),
        )
    }
}
