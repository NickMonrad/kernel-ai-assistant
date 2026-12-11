package com.kernel.ai.core.voice.kokoro

import android.content.Context
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.voice.VoiceOutputPreferences
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class KokoroMeasureSpeedTest {
    private companion object {
        const val GIB = 1024L * 1024 * 1024
    }

    @TempDir
    lateinit var modelsDir: File

    private val context: Context = mockk()
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk()
    private val loadMarker: KokoroLoadMarker = mockk()
    private val memoryGate: KokoroWarmUpMemoryGate = mockk()
    private val inferenceEngine: InferenceEngine = mockk()
    private val conversationReady = MutableStateFlow(true)
    private val conversationGenerating = MutableStateFlow(false)

    @BeforeEach
    fun setup() {
        // Empty models dir: the speed test stops at the model-file check, before any native load.
        every { context.getExternalFilesDir("models") } returns modelsDir
        every { inferenceEngine.isReady } returns conversationReady
        every { inferenceEngine.isGenerating } returns conversationGenerating
        coEvery { inferenceEngine.shutdown() } just Runs
        every { voiceOutputPreferences.selectedKokoroVoice } returns flowOf(KokoroVoice.EMMA)
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(false, 4L * GIB, 4L * GIB)
    }

    private fun controller() = KokoroVoiceOutputController(
        context,
        voiceOutputPreferences,
        loadMarker,
        memoryGate,
        inferenceEngine,
    )

    @Test
    fun `an interrupted earlier load does not stop a user-tapped speed test before its model check`() = runBlocking {
        every { loadMarker.unfinishedAtLaunch } returns true

        val result = controller().measureSpeed()

        assertTrue(
            result is KokoroSpeedResult.Unavailable && result.message.startsWith("Download "),
            "expected the model-file check to answer, got $result",
        )
    }

    @Test
    fun `low memory still stops a speed test before any load`() = runBlocking {
        every { loadMarker.unfinishedAtLaunch } returns false
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(false, 1L * GIB, 1L * GIB)

        val result = controller().measureSpeed()

        assertTrue(
            result is KokoroSpeedResult.Unavailable && result.memoryShort && result.message == KOKORO_LOW_MEMORY_MESSAGE,
            "expected the low-memory answer, got $result",
        )
    }

    @Test
    fun a_loaded_conversation_model_is_shut_down_before_the_memory_gate_reads() = runBlocking {
        every { loadMarker.unfinishedAtLaunch } returns false
        // Gemma holds the memory until shutdown; the gate must read the freed figure, not the one before it.
        var released = false
        every { memoryGate.snapshot() } answers {
            if (released) KokoroMemorySnapshot(false, 4L * GIB, 4L * GIB) else KokoroMemorySnapshot(false, 1L * GIB, 1L * GIB)
        }
        coEvery { inferenceEngine.shutdown() } answers {
            released = true
            conversationReady.value = false
        }

        val result = controller().measureSpeed()

        coVerify(exactly = 1) { inferenceEngine.shutdown() }
        assertTrue(
            result is KokoroSpeedResult.Unavailable && !result.memoryShort && result.message.startsWith("Download "),
            "expected the gate to pass once Gemma was released, got $result",
        )
    }

    @Test
    fun a_generating_conversation_model_is_left_loaded_and_the_gate_still_applies() = runBlocking {
        every { loadMarker.unfinishedAtLaunch } returns false
        conversationGenerating.value = true
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(false, 1L * GIB, 1L * GIB)

        val result = controller().measureSpeed()

        coVerify(exactly = 0) { inferenceEngine.shutdown() }
        assertTrue(
            result is KokoroSpeedResult.Unavailable && result.memoryShort,
            "expected the memory refusal while a reply generates, got $result",
        )
    }
}
