package com.kernel.ai.core.voice.kokoro

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KokoroTailCutTest {
    private val ticks = KokoroTts.TICKS_PER_DURATION

    // [BOS pad, phoneme, phoneme, EOS pad]: two real phonemes, the EOS allocation is the last duration.
    private val tokens = longArrayOf(0, 12, 34, 0)

    @Test
    fun `keeps the EOS allocation after the last phoneme instead of cutting at its predicted end`() {
        val durations = intArrayOf(2, 3, 4, 5)
        val modelOutput = durations.sum() * ticks

        val keep = KokoroTts.keepThroughEos(modelOutput, durations, tokens, tokens.size)

        // The old cut ended at the last phoneme (2 + 3 + 4 ticks) and dropped the 5-tick EOS allocation.
        assertEquals(14 * ticks, keep)
        assertTrue(keep > (2 + 3 + 4) * ticks)
    }

    @Test
    fun `a chunk ending in punctuation keeps its pad allocation too`() {
        val punctuated = longArrayOf(0, 12, 4, 0)
        val durations = intArrayOf(2, 3, 6, 5)

        assertEquals(16 * ticks, KokoroTts.keepThroughEos(16 * ticks, durations, punctuated, punctuated.size))
    }

    @Test
    fun `the cut is capped by the model output when it is shorter than the allocation`() {
        val durations = intArrayOf(2, 3, 4, 5)

        assertEquals(6_000, KokoroTts.keepThroughEos(6_000, durations, tokens, tokens.size))
    }

    @Test
    fun `durations of padding after the EOS token are not kept`() {
        val padded = longArrayOf(0, 12, 34, 0, 0)
        val durations = intArrayOf(2, 3, 4, 5, 9)

        assertEquals(14 * ticks, KokoroTts.keepThroughEos(23 * ticks, durations, padded, padded.size))
    }

    // The engine's call site: finishChunk is the whole post-synthesis path, so a cut re-added there fails these.
    @Test
    fun `finishChunk keeps a loud letter-final tail through the EOS allocation`() {
        val audio = FloatArray(14 * ticks) { 0.5f }

        val out = KokoroTts.finishChunk(audio, intArrayOf(2, 3, 4, 5), tokens, tokens.size, lastPhoneme = "t")

        // The old second cut kept 9 ticks (2 + 3 + 4) and dropped the loud EOS allocation.
        assertEquals(14 * ticks, out.size)
    }

    @Test
    fun `finishChunk keeps the EOS allocation and appends the full stop pause`() {
        val audio = FloatArray(14 * ticks) { 0.5f }

        val out = KokoroTts.finishChunk(audio, intArrayOf(2, 3, 4, 5), tokens, tokens.size, lastPhoneme = ".")

        assertEquals(14 * ticks + 375 * 24, out.size)
    }
}
