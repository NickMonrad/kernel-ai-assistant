package com.kernel.ai.core.voice

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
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

    @BeforeEach
    fun setup() {
        every { context.getExternalFilesDir("models") } returns File(root, "models")
        every { context.filesDir } returns File(root, "files")
        every { voiceOutputPreferences.selectedSherpaVoice } returns flowOf(SherpaPiperVoice.JennyDioco)
        // The load is reached only after a passing Inflect speed check on this build (#2494).
        val packageManager: PackageManager = mockk()
        every { context.packageName } returns "ai.jandal.test"
        every { context.packageManager } returns packageManager
        every { packageManager.getPackageInfo("ai.jandal.test", 0) } returns PackageInfo()
        every { voiceOutputPreferences.inflectSpeedPass } returns flowOf(inflectSpeedCheckKey(context))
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
        val controller = InflectMicroVoiceOutputController(context, voiceOutputPreferences, mockk<KokoroWarmUpMemoryGate>(relaxed = true)).apply {
            loadBudgetMs = 300L
            runnerFactory = {
                release.await()
                error("the load was released after its budget")
            }
        }

        val result = withTimeout(10_000) { controller.warmUp() }

        assertEquals(INFLECT_WEDGED_MESSAGE, (result as VoiceOutputResult.Unavailable).message)
    }
}
