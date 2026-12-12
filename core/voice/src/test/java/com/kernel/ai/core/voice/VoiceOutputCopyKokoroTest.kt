package com.kernel.ai.core.voice

import com.kernel.ai.core.voice.kokoro.KOKORO_LOW_MEMORY_MESSAGE
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The Kokoro sample copy (#2586): only the memory refusal gets the memory line; every other failure stays generic. */
class VoiceOutputCopyKokoroTest {
    @Test
    fun `only the memory gate's refusal is a memory refusal`() {
        assertTrue(VoiceOutputCopy.isKokoroMemoryRefusal(KOKORO_LOW_MEMORY_MESSAGE))
        assertFalse(VoiceOutputCopy.isKokoroMemoryRefusal("Kokoro engine is not initialized."))
        assertFalse(VoiceOutputCopy.isKokoroMemoryRefusal(null))
    }

    @Test
    fun `a memory refusal with the AI model loaded names the model and drops the advice`() {
        val line = VoiceOutputCopy.kokoroSampleFailure(KOKORO_LOW_MEMORY_MESSAGE, aiModelLoaded = true)

        assertEquals(VoiceOutputCopy.KOKORO_SAMPLE_MEMORY_MESSAGE, line)
        assertTrue(line.contains("while the AI model is loaded"))
        assertFalse(line.contains("closing other apps"))
    }

    @Test
    fun `a memory refusal with no AI model loaded drops the model clause`() {
        val line = VoiceOutputCopy.kokoroSampleFailure(KOKORO_LOW_MEMORY_MESSAGE, aiModelLoaded = false)

        assertEquals(VoiceOutputCopy.KOKORO_SAMPLE_MEMORY_IDLE_MESSAGE, line)
        assertFalse(line.contains("AI model"))
    }

    @Test
    fun `a non-memory failure keeps the generic line whether or not the model is loaded`() {
        assertEquals(
            VoiceOutputCopy.KOKORO_SAMPLE_FAILED_MESSAGE,
            VoiceOutputCopy.kokoroSampleFailure("Kokoro engine is not initialized.", aiModelLoaded = true),
        )
        assertEquals(
            VoiceOutputCopy.KOKORO_SAMPLE_FAILED_MESSAGE,
            VoiceOutputCopy.kokoroSampleFailure("Kokoro engine is not initialized.", aiModelLoaded = false),
        )
        assertEquals(VoiceOutputCopy.KOKORO_SAMPLE_FAILED_MESSAGE, VoiceOutputCopy.kokoroSampleFailure(null, aiModelLoaded = true))
    }
}
