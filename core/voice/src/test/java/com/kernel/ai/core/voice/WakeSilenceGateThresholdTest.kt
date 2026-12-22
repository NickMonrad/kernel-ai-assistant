package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2961: the silence gate must let a quiet wake through after long silence, and keep room noise gated. */
class WakeSilenceGateThresholdTest {

    private val framesPer20s = 250 // 20 s / 80 ms

    private fun gate(threshold: Float = WAKE_WORD_DEFAULT_SILENCE_RMS_THRESHOLD) = WakeSilenceGate(
        rmsThreshold = threshold,
        hangoverFrames = secondsToFrames(WAKE_WORD_DEFAULT_SILENCE_HANGOVER_SECONDS),
        maxSkipFrames = secondsToFrames(WAKE_WORD_MAX_SILENCE_SKIP_SECONDS),
    )

    @Test
    fun `default threshold lets a quiet wake at RMS 190 count as voiced`() {
        assertEquals(150f, WAKE_WORD_DEFAULT_SILENCE_RMS_THRESHOLD)
        assertTrue(gate().onFrame(190.0))
    }

    @Test
    fun `quiet wake at RMS 190 after 20 s of quiet reaches the classifier`() {
        val gate = gate()
        var chunk = 0
        repeat(framesPer20s) { chunk++; gate.onFrame(100.0) }
        assertTrue(gate.isClosed)
        assertTrue(gate.shouldSkip(chunk))

        // The wake phrase: the first voiced frame reopens the gate, and every frame after it runs Stage 2/3.
        repeat(5) {
            chunk++
            assertTrue(gate.onFrame(190.0))
            assertFalse(gate.isClosed)
            assertFalse(gate.shouldSkip(chunk))
        }
    }

    @Test
    fun `room noise at RMS 100 still closes the gate after 20 s`() {
        val gate = gate()
        var chunk = 0
        repeat(framesPer20s) { chunk++; gate.onFrame(100.0) }
        repeat(framesPer20s) {
            chunk++
            assertFalse(gate.onFrame(100.0))
            assertTrue(gate.isClosed)
            // Only the periodic probe (every 13th chunk) runs Stage 2/3 while closed.
            assertEquals(chunk % 13 != 0, gate.shouldSkip(chunk))
        }
    }

    @Test
    fun `room noise at RMS 130 still closes the gate at the default threshold`() {
        val gate = gate()
        var chunk = 0
        repeat(framesPer20s) { chunk++; gate.onFrame(130.0) }
        assertTrue(gate.isClosed)
    }

    @Test
    fun `the old 300 threshold drops the same quiet wake, which is the bug`() {
        val oldGate = gate(threshold = 300f)
        var chunk = 0
        repeat(framesPer20s) { chunk++; oldGate.onFrame(100.0) }
        chunk++
        assertFalse(oldGate.onFrame(190.0))
        assertTrue(oldGate.isClosed)
        assertTrue(oldGate.shouldSkip(chunk))
    }
}
