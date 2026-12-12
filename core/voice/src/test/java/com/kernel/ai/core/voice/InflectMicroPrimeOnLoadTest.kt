package com.kernel.ai.core.voice

import android.content.Context
import com.kernel.ai.core.voice.kokoro.KokoroMemorySnapshot
import com.kernel.ai.core.voice.kokoro.KokoroWarmUpMemoryGate
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A fresh Inflect load runs one silent priming synthesis in the background (#2501). */
class InflectMicroPrimeOnLoadTest {
    @TempDir
    lateinit var root: File

    private val context: Context = mockk()
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk()
    private val memoryGate: KokoroWarmUpMemoryGate = mockk()
    private val synthesisCalls = AtomicInteger(0)

    @BeforeEach
    fun setup() {
        every { context.getExternalFilesDir("models") } returns File(root, "models")
        every { context.filesDir } returns File(root, "files")
        every { voiceOutputPreferences.selectedSherpaVoice } returns flowOf(SherpaPiperVoice.JennyDioco)
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(
            lowMemory = false,
            memAvailableBytes = 4L * 1024 * 1024 * 1024,
            availMemBytes = 4L * 1024 * 1024 * 1024,
        )
        InflectMicroModelSpec.requiredModels.forEach { model ->
            InflectMicroModelSpec.modelFile(context, model).apply { parentFile?.mkdirs(); writeText("x") }
        }
        val voiceDir = SherpaPiperVoice.JennyDioco.voiceDir(context)
        File(voiceDir, SHERPA_MODEL_ONNX_FILE).apply { parentFile?.mkdirs(); writeText("x") }
        File(voiceDir, SHERPA_TOKENS_FILE).writeText("x")
        File(voiceDir, SHERPA_ESPEAK_DATA_DIR).mkdirs()
    }

    @Test
    fun priming_runs_once_per_fresh_load_and_not_on_a_warm_call() = runBlocking {
        val controller = controllerWithRunner(synthesisReturns = true)

        assertEquals(VoiceOutputResult.Spoken, controller.warmUp())
        awaitSynthesisCalls(1)
        assertEquals(VoiceOutputResult.Spoken, controller.warmUp())
        delay(200)
        assertEquals(1, synthesisCalls.get())

        controller.unloadEngine()
        assertEquals(VoiceOutputResult.Spoken, controller.warmUp())
        awaitSynthesisCalls(2)
    }

    @Test
    fun a_failed_priming_synthesis_does_not_fail_the_load() = runBlocking {
        val controller = controllerWithRunner(synthesisReturns = false)

        assertEquals(VoiceOutputResult.Spoken, controller.warmUp())
        awaitSynthesisCalls(1)
    }

    private fun controllerWithRunner(synthesisReturns: Boolean): InflectMicroVoiceOutputController {
        val runner = mockk<InflectMicroOnnxRunner>(relaxed = true)
        every { runner.synthesize(any(), any(), any(), any()) } answers {
            synthesisCalls.incrementAndGet()
            if (synthesisReturns) mockk(relaxed = true) else throw IllegalStateException("priming failed in test")
        }
        return InflectMicroVoiceOutputController(context, voiceOutputPreferences, memoryGate).apply {
            runnerFactory = { runner }
            phonemizer = { _, _ -> "həlˈoʊ." }
        }
    }

    private suspend fun awaitSynthesisCalls(expected: Int) {
        withTimeout(5_000) {
            while (synthesisCalls.get() < expected) delay(10)
        }
        assertTrue(synthesisCalls.get() >= expected)
    }
}
