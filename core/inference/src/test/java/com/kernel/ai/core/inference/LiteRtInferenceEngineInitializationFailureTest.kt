package com.kernel.ai.core.inference

import android.content.ContentResolver
import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import com.google.ai.edge.litertlm.Engine
import com.kernel.ai.core.inference.diagnostics.JANDAL_EVENT_MAX_FIELDS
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class LiteRtInferenceEngineInitializationFailureTest {
    private val context = mockk<Context>(relaxed = true)
    private val powerManager = mockk<PowerManager>()
    private val hardwareProfileDetector = mockk<HardwareProfileDetector>()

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
        // 16 GB keeps FLOAT32 activations (#2392); below 10 GiB the attempt list has no FLOAT32 step.
        every { hardwareProfileDetector.profile } returns profileWithRam(16L * 1024 * 1024 * 1024)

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
        every { anyConstructed<Engine>().initialize() } throws CancellationException("native init cancelled")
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
    fun `native init cancellation closes failed candidates before backend fallback`() = runTest {
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        var failure: Throwable? = null
        val mark = mark()

        try {
            engine.initialize(
                ModelConfig(
                    modelPath = "/models/gemma-4-E4B-it.litertlm",
                    backendType = BackendType.GPU,
                    speculativeDecodingEnabled = false,
                ),
            )
        } catch (error: Throwable) {
            failure = error
        }

        assertTrue(failure is InferenceException)
        assertTrue(
            failure?.message?.contains("native init cancelled") == true,
            "Expected the backend cancellation detail in the final error, got: $failure",
        )
        // FLOAT32 GPU, default-precision GPU retry (#2137), then CPU: each candidate is closed.
        verify(exactly = 3) { anyConstructed<Engine>().close() }
        assertEquals(1, initStageCount(mark, "FAILED"))
    }

    @Test
    fun `a load outlives its cancelled caller and the next caller reuses it`() = runTest {
        // #3264: a chat closed during the load. The load used to be thrown away at its end.
        val mark = mark()
        val enteredInitialize = CountDownLatch(1)
        val finishInitialize = CountDownLatch(1)
        every { anyConstructed<Engine>().initialize() } answers {
            enteredInitialize.countDown()
            finishInitialize.await()
        }
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        val initJob = launch {
            engine.initialize(
                ModelConfig(
                    modelPath = "/models/gemma-4-E4B-it.litertlm",
                    backendType = BackendType.GPU,
                    speculativeDecodingEnabled = false,
                ),
            )
        }

        val next = try {
            assertTrue(withContext(Dispatchers.IO) { enteredInitialize.await(5, TimeUnit.SECONDS) })
            initJob.cancel()
            async { engine.initialize(testConfig()) }.also { runCurrent() }
        } finally {
            finishInitialize.countDown()
        }
        initJob.join()
        next.await()

        assertTrue(initJob.isCancelled)
        assertTrue(engine.isReady.value)
        verify(exactly = 0) { anyConstructed<Engine>().close() }
        verify(exactly = 1) { anyConstructed<Engine>().initialize() }
        assertEquals(0, initStageCount(mark, "CANCELLED"))
    }

    @Test
    fun `duplicate initialization waits for the active attempt and reuses its ready engine`() = runTest {
        val enteredInitialize = CountDownLatch(1)
        val finishInitialize = CountDownLatch(1)
        val initializeCalls = AtomicInteger()
        every { anyConstructed<Engine>().initialize() } answers {
            initializeCalls.incrementAndGet()
            enteredInitialize.countDown()
            finishInitialize.await()
        }
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        val config = testConfig()
        val first = async { engine.initialize(config) }
        runCurrent()

        try {
            assertTrue(withContext(Dispatchers.IO) { enteredInitialize.await(5, TimeUnit.SECONDS) })
            val duplicate = async { engine.initialize(config) }
            runCurrent()
            assertFalse(duplicate.isCompleted, "A duplicate caller must wait for the active initialization")

            finishInitialize.countDown()
            first.await()
            duplicate.await()
            assertTrue(engine.isReady.value)
            assertEquals(1, initializeCalls.get())
        } finally {
            finishInitialize.countDown()
        }
    }

    @Test
    fun `cancelling a GPU restart caller still completes initialization and allows later init`() = runTest {
        enablePeriodicRestartForTest()
        val enteredRestartInitialize = CountDownLatch(1)
        val finishRestartInitialize = CountDownLatch(1)
        val initializeCalls = AtomicInteger()
        every { anyConstructed<Engine>().initialize() } answers {
            if (initializeCalls.incrementAndGet() == 2) {
                enteredRestartInitialize.countDown()
                finishRestartInitialize.await()
            }
        }
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        val config = testConfig()
        engine.initialize(config)
        engine.gpuResetCount = 4
        val reset = launch { engine.resetConversation() }
        runCurrent()

        try {
            assertTrue(withContext(Dispatchers.IO) { enteredRestartInitialize.await(5, TimeUnit.SECONDS) })
            reset.cancel()
        } finally {
            finishRestartInitialize.countDown()
        }
        reset.join()

        assertTrue(reset.isCancelled)
        assertTrue(engine.isReady.value, "The non-cancellable restart must reach ready before returning")
        engine.initialize(config)
        assertEquals(2, initializeCalls.get(), "A later init must not be blocked or reload a ready engine")
    }

    @Test
    fun `eager init waits behind cancelled restart caller without duplicate native allocation`() = runTest {
        enablePeriodicRestartForTest()
        val enteredRestartInitialize = CountDownLatch(1)
        val finishRestartInitialize = CountDownLatch(1)
        val initializeCalls = AtomicInteger()
        every { anyConstructed<Engine>().initialize() } answers {
            if (initializeCalls.incrementAndGet() == 2) {
                enteredRestartInitialize.countDown()
                finishRestartInitialize.await()
            }
        }
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        val config = testConfig()
        engine.initialize(config)
        engine.gpuResetCount = 4
        val reset = launch { engine.resetConversation() }
        runCurrent()

        try {
            assertTrue(withContext(Dispatchers.IO) { enteredRestartInitialize.await(5, TimeUnit.SECONDS) })
            reset.cancel()
            val eagerInitialization = async { engine.initialize(config) }
            runCurrent()
            assertFalse(
                eagerInitialization.isCompleted,
                "Eager initialization must wait while the cancelled caller's restart is still active",
            )

            finishRestartInitialize.countDown()
            reset.join()
            eagerInitialization.await()
        } finally {
            finishRestartInitialize.countDown()
        }

        assertTrue(reset.isCancelled)
        assertTrue(engine.isReady.value)
        assertEquals(2, initializeCalls.get(), "The waiting eager caller must reuse the restarted engine")
    }

    @Test
    fun `retry after failed conversation recreation closes stale engine before allocating replacement`() = runTest {
        val staleEngine = mockk<Engine>(relaxed = true)
        val staleConversation = mockk<com.google.ai.edge.litertlm.Conversation>(relaxed = true)
        every { anyConstructed<Engine>().initialize() } just runs
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        setPrivateField(engine, "engine", staleEngine)
        setPrivateField(engine, "conversation", staleConversation)

        engine.initialize(testConfig())

        verify(exactly = 1) { staleConversation.close() }
        verify(exactly = 1) { staleEngine.close() }
        assertTrue(engine.isReady.value)
    }

    @Test
    fun `restart failure is returned as retryable error and a later initialization succeeds`() = runTest {
        enablePeriodicRestartForTest()
        val initializeCalls = AtomicInteger()
        every { anyConstructed<Engine>().initialize() } answers {
            if (initializeCalls.incrementAndGet() == 2) {
                throw IllegalStateException("GPU context lost")
            }
        }
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        val config = testConfig(BackendType.CPU)
        engine.initialize(config)
        setPrivateField(engine, "_activeBackend", kotlinx.coroutines.flow.MutableStateFlow(BackendType.GPU))
        engine.gpuResetCount = 4

        val failure = runCatching { engine.resetConversation() }.exceptionOrNull()

        assertTrue(failure is InferenceException)
        assertTrue(failure?.message?.contains("retry model initialization") == true)
        assertFalse(engine.isReady.value)

        engine.initialize(config)
        assertTrue(engine.isReady.value)
        assertEquals(3, initializeCalls.get())
    }

    @Test
    fun `a model file swapped between two loads in one process does not reuse the old caches`(@TempDir dir: File) = runTest {
        val cache = File(dir, "cache").also { it.mkdirs() }
        every { context.cacheDir } returns cache
        val model = File(dir, "gemma-4-E4B-it.litertlm").also { it.writeText("old") }
        // As the native engine does: one weight file in the folder it was given, under a name that never changes.
        val cacheFolders = mutableListOf<File>()
        every { anyConstructed<Engine>().initialize() } answers {
            val folder = File(cache, "litertlm/${model.name}").listFiles().orEmpty().single()
            cacheFolders += folder
            assertFalse(File(folder, "weights.bin").exists(), "old weights must not be there")
            File(folder, "weights.bin").writeText(model.readText())
        }
        val config = testConfig().copy(modelPath = model.absolutePath)
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)

        engine.initialize(config)
        engine.shutdown()
        model.writeText("new model")
        engine.initialize(config)

        assertTrue(engine.isReady.value)
        assertEquals(2, cacheFolders.distinct().size)
        assertFalse(cacheFolders.first().exists())
        assertEquals("new model", File(cacheFolders.last(), "weights.bin").readText())
    }

    private val s23uMemTotalBytes = 11_309_736L * 1024

    @Test
    fun `S23U MemTotal plans FLOAT32 first and closes each failed GPU candidate before CPU`() = runTest {
        every { hardwareProfileDetector.profile } returns profileWithRam(s23uMemTotalBytes)
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)

        try {
            engine.initialize(testConfig())
        } catch (error: InferenceException) {
            assertTrue(error.message?.contains("native init cancelled") == true, "got: $error")
        }

        // FLOAT32 GPU, default-precision GPU, then CPU: three candidates, each closed when it fails.
        verify(exactly = 3) { anyConstructed<Engine>().close() }
    }

    @Test
    fun `READY event reports GPU, FLOAT32 and 16384 MB total RAM on an Honor-class phone`() = runTest {
        every { anyConstructed<Engine>().initialize() } just runs
        val mark = mark()

        LiteRtInferenceEngine(context, hardwareProfileDetector).initialize(testConfig())

        val ready = readyLineSince(mark)
        assertTrue(ready.contains("backend=GPU"), ready)
        assertTrue(ready.contains("activation=FLOAT32"), ready)
        assertTrue(ready.contains("reason=NORMAL"), ready)
        assertTrue(ready.contains("total_ram_mb=16384"), ready)
    }

    @Test
    fun `READY event reports GPU, FLOAT32, NORMAL and 11044 MB total RAM on the S23U`() = runTest {
        every { hardwareProfileDetector.profile } returns profileWithRam(s23uMemTotalBytes)
        every { anyConstructed<Engine>().initialize() } just runs
        val mark = mark()

        LiteRtInferenceEngine(context, hardwareProfileDetector).initialize(testConfig())

        val ready = readyLineSince(mark)
        assertTrue(ready.contains("backend=GPU"), ready)
        assertTrue(ready.contains("activation=FLOAT32"), ready)
        assertTrue(ready.contains("reason=NORMAL"), ready)
        assertTrue(ready.contains("total_ram_mb=11044"), ready)
    }

    @Test
    fun `READY event keeps all seven fields, including mem_after_mb, under the event field cap`() = runTest {
        every { hardwareProfileDetector.profile } returns profileWithRam(s23uMemTotalBytes)
        every { anyConstructed<Engine>().initialize() } just runs
        val mark = mark()

        LiteRtInferenceEngine(context, hardwareProfileDetector).initialize(testConfig())

        val ready = readyLineSince(mark)
        val readyKeys = listOf(
            "stage=READY", "backend=", "activation=", "reason=", "total_ram_mb=", "mem_before_mb=", "mem_after_mb=",
        )
        readyKeys.forEach { assertTrue(ready.contains(it), ready) }
        assertTrue(ready.split(' ').any { it.startsWith("mem_after_mb=") }, ready)
        val fieldCount = ready.substringAfter("init_stage").split(' ').count { '=' in it }
        assertTrue(fieldCount <= JANDAL_EVENT_MAX_FIELDS, "READY kept $fieldCount fields: $ready")
    }

    private fun profileWithRam(totalRamBytes: Long) = HardwareProfile(
        tier = HardwareTier.FLAGSHIP,
        totalRamBytes = totalRamBytes,
        socManufacturer = "Qualcomm",
        socModel = "SM8550",
        recommendedBackend = BackendType.GPU,
    )

    private fun enablePeriodicRestartForTest() {
        every { Settings.Global.getInt(any<ContentResolver>(), "pr1756_gpu_restart", 0) } returns 1
    }

    private fun testConfig(backend: BackendType = BackendType.GPU) = ModelConfig(
        modelPath = "/models/gemma-4-E4B-it.litertlm",
        backendType = backend,
        speculativeDecodingEnabled = false,
    )

    private fun setPrivateField(target: Any, fieldName: String, value: Any?) {
        target.javaClass.getDeclaredField(fieldName).apply {
            isAccessible = true
            set(target, value)
        }
    }

    private fun mark(): Long = (System.nanoTime() % 999_999_999L).also { JandalEvents.record("test", "mark", "id" to it) }

    private fun eventsSince(mark: Long): List<String> {
        JandalEvents.awaitWritesForTest()
        val exported = JandalEvents.exportLines()
        return exported.drop(exported.indexOfLast { " test mark " in it && "id=$mark" in it } + 1)
    }

    private fun initStageCount(mark: Long, stage: String): Int =
        eventsSince(mark).count { it.contains("engine init_stage stage=$stage") }

    private fun readyLineSince(mark: Long): String =
        checkNotNull(eventsSince(mark).lastOrNull { it.contains("engine init_stage stage=READY") }) { "no READY event" }

}
