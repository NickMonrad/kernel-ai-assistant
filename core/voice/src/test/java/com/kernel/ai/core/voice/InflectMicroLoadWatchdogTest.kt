package com.kernel.ai.core.voice

import android.content.Context
import com.kernel.ai.core.voice.kokoro.KokoroMemorySnapshot
import com.kernel.ai.core.voice.kokoro.KokoroWarmUpMemoryGate
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** An Inflect runner whose ORT session load never returns is refused within the load budget (#2327). */
class InflectMicroLoadWatchdogTest {
    @TempDir
    lateinit var root: File

    private val context: Context = mockk()
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk()
    private val release = CountDownLatch(1)
    private val memoryGate: KokoroWarmUpMemoryGate = mockk()

    @BeforeEach
    fun setup() {
        every { context.getExternalFilesDir("models") } returns File(root, "models")
        every { context.filesDir } returns File(root, "files")
        every { voiceOutputPreferences.selectedSherpaVoice } returns flowOf(SherpaPiperVoice.JennyDioco)
        InflectMicroModelSpec.requiredModels.forEach { model ->
            InflectMicroModelSpec.modelFile(context, model).apply { parentFile?.mkdirs(); writeText("x") }
        }
        val voiceDir = SherpaPiperVoice.JennyDioco.voiceDir(context)
        File(voiceDir, SHERPA_MODEL_ONNX_FILE).apply { parentFile?.mkdirs(); writeText("x") }
        File(voiceDir, SHERPA_TOKENS_FILE).writeText("x")
        File(voiceDir, SHERPA_ESPEAK_DATA_DIR).mkdirs()
    }

    @AfterEach
    fun teardown() {
        release.countDown()
    }

    @Test
    fun `a runner whose load never returns is refused within the load budget`() = runBlocking {
        every { memoryGate.snapshot() } returns roomyMemory()
        val controller = InflectMicroVoiceOutputController(context, voiceOutputPreferences, memoryGate).apply {
            loadBudgetMs = 300L
            runnerFactory = {
                release.await()
                error("the load was released after its budget")
            }
        }

        val result = withTimeout(10_000) { controller.warmUp() }

        assertEquals(INFLECT_WEDGED_MESSAGE, (result as VoiceOutputResult.Unavailable).message)
    }

    @Test
    fun `a reply-time load is refused on low memory and never starts the runner (#2494)`() = runBlocking {
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(
            lowMemory = false,
            memAvailableBytes = 512L * 1024 * 1024,
            availMemBytes = 512L * 1024 * 1024,
        )
        var loads = 0
        val controller = InflectMicroVoiceOutputController(context, voiceOutputPreferences, memoryGate).apply {
            loadBudgetMs = 300L
            runnerFactory = {
                loads++
                error("the runner must not load on low memory")
            }
        }

        val result = withTimeout(10_000) { controller.warmUp() }

        assertEquals(inflectLowMemoryMessage(), (result as VoiceOutputResult.Unavailable).message)
        assertEquals(0, loads)
    }

    private fun roomyMemory() = KokoroMemorySnapshot(
        lowMemory = false,
        memAvailableBytes = 4L * 1024 * 1024 * 1024,
        availMemBytes = 4L * 1024 * 1024 * 1024,
    )
}

