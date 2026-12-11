package com.kernel.ai.core.voice.kokoro

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Kokoro's 296-tick duration cap squeezes long chunks back toward 1.0x at slow speeds (#2509). Chunks are cut by a
 * phoneme budget that shrinks with speed, so a slow reply is split finer instead of being capped.
 */
class KokoroSpeedChunkLimitTest {

    @Test
    fun `the phoneme limit is the full 126 at speed 1_0 and above`() {
        assertEquals(126, KokoroTts.phonemeLimitForSpeed(1.0f))
        assertEquals(126, KokoroTts.phonemeLimitForSpeed(1.4f))
    }

    @Test
    fun `the phoneme limit shrinks in proportion below 1_0`() {
        assertEquals(88, KokoroTts.phonemeLimitForSpeed(0.7f))
    }

    @Test
    fun `at 0_7 a long sentence splits into chunks no longer than the shrunken limit`() {
        val sentence = "həloʊ wɜːld ".repeat(40).trim()
        val limit = KokoroTts.phonemeLimitForSpeed(0.7f)

        val slow = KokoroTts.partition(sentence, limit)
        val full = KokoroTts.partition(sentence, KokoroTts.phonemeLimitForSpeed(1.0f))

        assertTrue(slow.all { it.length <= limit }, "a chunk exceeded $limit: ${slow.map { it.length }}")
        assertTrue(slow.size > full.size, "slow speech should split finer: slow=${slow.size} full=${full.size}")
    }
}
