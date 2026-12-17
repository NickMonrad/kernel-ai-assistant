package com.kernel.ai.core.voice

import com.kernel.ai.core.voice.kokoro.KOKORO_SELECT_MAX_MEDIAN_RTF
import com.kernel.ai.core.voice.kokoro.KokoroSpeedResult
import com.kernel.ai.core.voice.kokoro.measureKokoroSpeed
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InflectMicroCopyTest {

    @Test
    fun `no chat model message names Inflect Micro and not Kokoro`() {
        assertTrue(INFLECT_NO_CHAT_MODEL_MESSAGE.contains("Inflect Micro"))
        assertFalse(INFLECT_NO_CHAT_MODEL_MESSAGE.contains("Kokoro"))
    }

    @Test
    fun `inflect select limit stays at 0_70 and is not tied to Kokoro's limit`() {
        // #2522 moved Kokoro's limit to 0.75 and left Inflect's own limit alone.
        assertEquals(0.70, INFLECT_SELECT_MAX_MEDIAN_RTF, 0.0)
        assertEquals(0.75, KOKORO_SELECT_MAX_MEDIAN_RTF, 0.0)
    }

    @Test
    fun `speed test refusals name Inflect Micro, not Kokoro`() {
        val silent = measureKokoroSpeed(
            engineName = "Inflect Micro",
            sentences = listOf("Hi."),
            splitText = { listOf(it) },
            synthesizeChunk = { FloatArray(0) },
            sampleRate = 24_000,
            peakMemoryMb = { null },
        ) as KokoroSpeedResult.Unavailable
        assertEquals("Inflect Micro produced no audio for the speed test.", silent.message)

        val failed = measureKokoroSpeed(
            engineName = "Inflect Micro",
            sentences = listOf("Hi."),
            splitText = { listOf(it) },
            synthesizeChunk = { throw IllegalStateException("boom") },
            sampleRate = 24_000,
            peakMemoryMb = { null },
        ) as KokoroSpeedResult.Unavailable
        assertEquals("Inflect Micro speed test failed: boom", failed.message)
        assertFalse(silent.message.contains("Kokoro") || failed.message.contains("Kokoro"))
    }
}
