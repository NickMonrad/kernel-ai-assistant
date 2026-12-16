package com.kernel.ai.core.inference

import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import com.google.ai.edge.litertlm.Engine
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import com.kernel.ai.core.inference.hardware.HardwareProfile
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.inference.hardware.QuantizationVerifier
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkConstructor
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File

/**
 * #2665: the engine-side kill-guard wiring. The FLOAT32 attempt commits the marker before native
 * init (a SIGKILL leaves no exception), READY clears it, and a marker found at startup plans default
 * precision with the FLOAT32_PREVIOUS_INIT_DIED READY reason.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiteRtInferenceEngineFloat32KillGuardTest {
    private val context = mockk<Context>(relaxed = true)
    private val powerManager = mockk<PowerManager>()
    private val hardwareProfileDetector = mockk<HardwareProfileDetector>()
    private val prefs = mockk<SharedPreferences>(relaxed = true)
    private val editor = mockk<SharedPreferences.Editor>(relaxed = true)

    @BeforeEach
    fun setUp() {
        every { powerManager.isInteractive } returns true
        mockkStatic(Settings.Global::class)
        every { Settings.Global.getInt(any<ContentResolver>(), "pr1756_gpu_restart", 0) } returns 0
        every { context.getSystemService(PowerManager::class.java) } returns powerManager
        every { context.getSystemService(Context.ACTIVITY_SERVICE) } returns null
        every { context.cacheDir } returns File("/tmp")
        // Empty dir: no debug_activation_precision file, so the #968 override stays off (#968).
        every { context.filesDir } returns File("/tmp/kernel-ai-test-files-968").also { it.mkdirs() }
        // 16 GB keeps FLOAT32 activations planned (#2392).
        every { hardwareProfileDetector.profile } returns HardwareProfile(
            tier = HardwareTier.FLAGSHIP,
            totalRamBytes = 16L * 1024 * 1024 * 1024,
            socManufacturer = "Qualcomm",
            socModel = "SM8550",
            recommendedBackend = BackendType.GPU,
        )
        every { context.getSharedPreferences(FLOAT32_KILL_GUARD_PREFS, Context.MODE_PRIVATE) } returns prefs
        every { prefs.edit() } returns editor
        every { prefs.getBoolean(FLOAT32_KILL_GUARD_INIT_STARTED, false) } returns false
        every { prefs.getLong(FLOAT32_KILL_GUARD_VERSION_CODE, 0L) } returns 0L
        every { prefs.getInt(FLOAT32_KILL_GUARD_CLEAN_LAUNCHES, 0) } returns 0
        val packageInfo = mockk<PackageInfo>()
        every { packageInfo.longVersionCode } returns 42L
        every { context.packageManager.getPackageInfo(any<String>(), any<Int>()) } returns packageInfo

        mockkObject(InferenceLoadingService.Companion)
        every { InferenceLoadingService.start(any()) } just runs
        every { InferenceLoadingService.stop(any()) } just runs
        mockkObject(QuantizationVerifier)
        every { QuantizationVerifier.verify(any(), any(), any()) } returns true
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        mockkConstructor(Engine::class)
        every { anyConstructed<Engine>().initialize() } just runs
        every { anyConstructed<Engine>().createConversation(any()) } returns mockk(relaxed = true)
        every { anyConstructed<Engine>().close() } just runs
    }

    @AfterEach
    fun tearDown() {
        unmockkConstructor(Engine::class)
        unmockkStatic(Log::class)
        unmockkStatic(Settings.Global::class)
        unmockkObject(QuantizationVerifier, InferenceLoadingService.Companion)
    }

    @Test
    fun `FLOAT32 attempt commits the kill guard marker before native init and READY clears it`() = runTest {
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)

        engine.initialize(testConfig())

        assertTrue(engine.isReady.value)
        // The marker reaches disk (commit, not apply) before the FLOAT32 native init can be killed.
        verifyOrder {
            editor.putBoolean(FLOAT32_KILL_GUARD_INIT_STARTED, true)
            editor.putLong(FLOAT32_KILL_GUARD_VERSION_CODE, 42L)
            editor.commit()
            anyConstructed<Engine>().initialize()
        }
        // READY clears the marker and the counter.
        verify(exactly = 1) { editor.apply() }
        verify { editor.putBoolean(FLOAT32_KILL_GUARD_INIT_STARTED, false) }
    }

    @Test
    fun `marker set at startup plans default precision, logs the new READY reason and counts a clean launch`() = runTest {
        every { prefs.getBoolean(FLOAT32_KILL_GUARD_INIT_STARTED, false) } returns true
        every { prefs.getLong(FLOAT32_KILL_GUARD_VERSION_CODE, 0L) } returns 42L
        val mark = mark()
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)

        engine.initialize(testConfig())

        assertTrue(engine.isReady.value)
        // No FLOAT32 attempt: only the default-precision GPU engine is constructed, no marker write.
        verify(exactly = 1) { anyConstructed<Engine>().initialize() }
        verify(exactly = 0) { editor.commit() }
        val ready = readyLineSince(mark)
        assertTrue(ready.contains("activation=DEFAULT"), ready)
        assertTrue(ready.contains("reason=FLOAT32_PREVIOUS_INIT_DIED"), ready)
        // The marker stays set; the clean-launch counter moves to 1.
        verify { editor.putInt(FLOAT32_KILL_GUARD_CLEAN_LAUNCHES, 1) }
    }

    private fun testConfig(backend: BackendType = BackendType.GPU) = ModelConfig(
        modelPath = "/models/gemma-4-E4B-it.litertlm",
        backendType = backend,
        speculativeDecodingEnabled = false,
    )

    private fun mark(): Long = (System.nanoTime() % 999_999_999L).also { JandalEvents.record("test", "mark", "id" to it) }

    private fun eventsSince(mark: Long): List<String> {
        JandalEvents.awaitWritesForTest()
        val exported = JandalEvents.exportLines()
        return exported.drop(exported.indexOfLast { " test mark " in it && "id=$mark" in it } + 1)
    }

    private fun readyLineSince(mark: Long): String =
        checkNotNull(eventsSince(mark).lastOrNull { it.contains("engine init_stage stage=READY") }) { "no READY event" }
}