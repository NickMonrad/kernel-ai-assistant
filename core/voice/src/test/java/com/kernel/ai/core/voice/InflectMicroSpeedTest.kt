package com.kernel.ai.core.voice

import android.content.Context
import com.kernel.ai.core.voice.kokoro.KokoroMemorySnapshot
import com.kernel.ai.core.voice.kokoro.KokoroWarmUpMemoryGate
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import java.io.File
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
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

    @AfterEach
    fun teardown() {
        unmockkObject(InflectPhonemizer)
    }

    @BeforeEach
    fun setup() {
        every { context.getExternalFilesDir("models") } returns File(root, "models")
        every { context.filesDir } returns File(root, "files")
        every { voiceOutputPreferences.voiceGain } returns flowOf(1f)
        every { voiceOutputPreferences.voicePitch } returns flowOf(1f)
        every { voiceOutputPreferences.kokoroSpeechSpeed } returns flowOf(1.3f)
        every { voiceOutputPreferences.selectedSherpaVoice } returns flowOf(SherpaPiperVoice.JennyDioco)
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(
            lowMemory = false,
            memAvailableBytes = 4L * 1024 * 1024 * 1024,
            availMemBytes = 4L * 1024 * 1024 * 1024,
        )
        mockkObject(InflectPhonemizer)
        val voiceDir = SherpaPiperVoice.JennyDioco.voiceDir(context)
        File(voiceDir, SHERPA_MODEL_ONNX_FILE).apply { parentFile?.mkdirs(); writeText("x") }
        File(voiceDir, SHERPA_TOKENS_FILE).writeText("x")
        File(voiceDir, SHERPA_ESPEAK_DATA_DIR).mkdirs()
        InflectMicroModelSpec.requiredModels.forEach { model ->
            InflectMicroModelSpec.modelFile(context, model).apply { parentFile?.mkdirs(); writeText("x") }
        }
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
    fun `an Inflect reply synthesises at the Settings speech speed through the runner (#2509)`() = runBlocking {
        val runner = mockk<InflectMicroOnnxRunner>(relaxed = true)
        every { runner.synthesize(any(), any(), any(), any()) } returns InflectOnnxSynthesis(
            phonemeText = "həloʊ",
            tokenCount = 5,
            durationMeanShape = longArrayOf(1),
            durationMaskShape = longArrayOf(1),
            waveform = FloatArray(4_800),
            waveformShape = longArrayOf(1, 4_800),
            synthesisMs = 1L,
        )
        every { InflectPhonemizer.phonemize(any(), any()) } returns "həloʊ"
        val controller = InflectMicroVoiceOutputController(context, voiceOutputPreferences, memoryGate).apply {
            runnerFactory = { runner }
        }

        withTimeout(10_000) {
            controller.warmUp()
            val reply = controller.openStreamingSession(VoiceSpeakRequest(text = "Hello there, this is a reply."))
            reply.append("Hello there, this is a reply.", isFinal = true)
        }

        verify(atLeast = 1) { runner.synthesize(any(), 1.3f, any(), any()) }
        // The warm-up prime runs at the default speed (#2501); the reply itself never synthesises at 1.0.
        verify(exactly = 1) { runner.synthesize(any(), 1.0f, any(), any()) }
    }
}
