package com.kernel.ai.core.voice

import android.content.Context
import com.kernel.ai.core.voice.kokoro.KokoroMemorySnapshot
import com.kernel.ai.core.voice.kokoro.KokoroWarmUpMemoryGate
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** The Settings speech speed reaches Inflect Micro's reply path and its synthesis call (#2509). */
class InflectMicroSpeedTest {
    @TempDir
    lateinit var root: File

    private val context: Context = mockk()
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk(relaxed = true)
    private val memoryGate: KokoroWarmUpMemoryGate = mockk()

    @BeforeEach
    fun setup() {
        every { context.getExternalFilesDir("models") } returns File(root, "models")
        every { context.filesDir } returns File(root, "files")
        every { voiceOutputPreferences.voiceGain } returns flowOf(1f)
        every { voiceOutputPreferences.voicePitch } returns flowOf(1f)
        every { voiceOutputPreferences.kokoroSpeechSpeed } returns flowOf(1.3f)
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(
            lowMemory = false,
            memAvailableBytes = 4L * 1024 * 1024 * 1024,
            availMemBytes = 4L * 1024 * 1024 * 1024,
        )
    }

    @Test
    fun `the reply speed reaches the Inflect runner's synthesis call`() = runBlocking {
        val runner = mockk<InflectMicroOnnxRunner>(relaxed = true)
        val controller = InflectMicroVoiceOutputController(context, voiceOutputPreferences, memoryGate)
        val prepared = PreparedSynthesis(runner, File(root, "espeak"), speed = 1.3f)

        controller.synthesizeChunk(prepared, "həloʊ", generation = 0L)

        verify(exactly = 1) { runner.synthesize("həloʊ", 1.3f, any(), any()) }
    }

    @Test
    fun `opening an Inflect reply reads the Settings speech speed (#2509)`() = runBlocking {
        val controller = InflectMicroVoiceOutputController(context, voiceOutputPreferences, memoryGate).apply {
            // The runner never loads in this test: the speed is read before the load, so the read is what is checked.
            runnerFactory = { error("no runner in this test") }
        }

        runCatching { withTimeout(10_000) { controller.openStreamingSession(VoiceSpeakRequest(text = "Hello there.")) } }

        verify(atLeast = 1) { voiceOutputPreferences.kokoroSpeechSpeed }
    }
}
