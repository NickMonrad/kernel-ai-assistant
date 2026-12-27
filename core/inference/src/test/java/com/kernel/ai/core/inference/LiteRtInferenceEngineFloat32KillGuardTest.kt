package com.kernel.ai.core.inference

import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import com.google.ai.edge.litertlm.ActivationDataType
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.MessageCallback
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * #2665: the engine-side kill-guard wiring. The prefs fake is stateful (a real in-memory map), so
 * a re-init reads what the previous init wrote, like SharedPreferences on device. The FLOAT32
 * attempt commits the marker before native init (a SIGKILL leaves no exception). READY alone does
 * not clear it (M3): the first completed FLOAT32 generation or the survival timer does. A marker
 * found at startup plans default precision with the FLOAT32_PREVIOUS_INIT_DIED READY reason,
 * counts at most one clean launch per process (M2), and an active guard survives handled failures
 * and cancels (M1). A marker this process wrote is not a kill, so a lazy re-init retries FLOAT32
 * (MEDIUM), and a stale survival timer is cancelled with the engine it belonged to (MEDIUM).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiteRtInferenceEngineFloat32KillGuardTest {
    private val context = mockk<Context>(relaxed = true)
    private val powerManager = mockk<PowerManager>()
    private val hardwareProfileDetector = mockk<HardwareProfileDetector>()
    private val conversation = mockk<Conversation>(relaxed = true)
    private val callbacks = Channel<MessageCallback>(Channel.UNLIMITED)

    /** Stateful prefs fake: writes land in this map, reads come back from it (#2665 round 2). */
    private val killGuardStore = mutableMapOf<String, Any?>()
    private val prefs = mockk<SharedPreferences>()
    private val editor = mockk<SharedPreferences.Editor>()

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
        every { prefs.getBoolean(any(), any()) } answers { killGuardStore[firstArg<String>()] as? Boolean ?: secondArg() }
        every { prefs.getLong(any(), any()) } answers { killGuardStore[firstArg<String>()] as? Long ?: secondArg() }
        every { prefs.getInt(any(), any()) } answers { killGuardStore[firstArg<String>()] as? Int ?: secondArg() }
        every { editor.putBoolean(any(), any()) } answers { killGuardStore[firstArg<String>()] = secondArg(); editor }
        every { editor.putLong(any(), any()) } answers { killGuardStore[firstArg<String>()] = secondArg(); editor }
        every { editor.putInt(any(), any()) } answers { killGuardStore[firstArg<String>()] = secondArg(); editor }
        every { editor.commit() } returns true
        every { editor.apply() } just runs
        val packageInfo = mockk<PackageInfo>()
        every { packageInfo.longVersionCode } returns 42L
        every { context.packageManager.getPackageInfo(any<String>(), any<Int>()) } returns packageInfo

        mockkObject(InferenceLoadingService.Companion)
        every { InferenceLoadingService.start(any()) } just runs
        every { InferenceLoadingService.stop(any()) } just runs
        mockkObject(InferenceGenerationService.Companion)
        every { InferenceGenerationService.start(any()) } returns true
        every { InferenceGenerationService.stop(any()) } just runs
        every { InferenceGenerationService.stopAfterReply(any()) } just runs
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
        callbacks.close()
        unmockkConstructor(Engine::class)
        unmockkStatic(Log::class)
        unmockkStatic(Settings.Global::class)
        unmockkObject(QuantizationVerifier, InferenceLoadingService.Companion, InferenceGenerationService.Companion)
    }

    @Test
    fun `FLOAT32 attempt commits the kill guard marker before native init and READY alone does not clear it`() = runTest {
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        engine.float32KillGuardSurvivalOverrideMs = 3_600_000L

        engine.initialize(testConfig())

        assertTrue(engine.isReady.value)
        assertEquals(true, killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED])
        // The marker reaches disk (commit, not apply) before the FLOAT32 native init can be killed.
        verifyOrder {
            editor.putBoolean(FLOAT32_KILL_GUARD_INIT_STARTED, true)
            editor.putLong(FLOAT32_KILL_GUARD_VERSION_CODE, 42L)
            editor.commit()
            anyConstructed<Engine>().initialize()
        }
        // M3: READY alone is not proof of survival — nothing is cleared here.
        verify(exactly = 0) { editor.apply() }
    }

    @Test
    fun `marker set at startup plans default precision, logs the new READY reason and counts a clean launch`() = runTest {
        seedGuard()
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
        assertEquals(1, killGuardStore[FLOAT32_KILL_GUARD_CLEAN_LAUNCHES])
    }

    @Test
    fun `a failed init with the guard active does not clear the marker`() = runTest {
        seedGuard()
        every { anyConstructed<Engine>().initialize() } throws IllegalStateException("init failed")
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)

        val failure = runCatching { engine.initialize(testConfig()) }.exceptionOrNull()

        assertTrue(failure is InferenceException, "got: $failure")
        // M1: an ACTIVE guard survives a handled failure — the next launch stays guarded.
        assertEquals(true, killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED])
        verify(exactly = 0) { editor.apply() }
        verify(exactly = 0) { editor.commit() }
    }

    @Test
    fun `a cancel while the guard is active does not clear the marker`() = runTest {
        seedGuard()
        val enteredInitialize = CountDownLatch(1)
        val finishInitialize = CountDownLatch(1)
        every { anyConstructed<Engine>().initialize() } answers {
            enteredInitialize.countDown()
            finishInitialize.await()
        }
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        val initJob = launch { engine.initialize(testConfig()) }

        try {
            assertTrue(withContext(Dispatchers.IO) { enteredInitialize.await(5, TimeUnit.SECONDS) })
            initJob.cancel()
        } finally {
            finishInitialize.countDown()
        }
        initJob.join()

        assertTrue(initJob.isCancelled)
        // M1: the active guard survives a cancelled caller. The load itself ran to READY (#3264), so it counts as a clean launch.
        assertEquals(true, killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED])
        assertEquals(1, killGuardStore[FLOAT32_KILL_GUARD_CLEAN_LAUNCHES])
    }

    @Test
    fun `FLOAT32 failing in code and falling back to default precision leaves the marker set`() = runTest {
        val initializeCalls = AtomicInteger()
        every { anyConstructed<Engine>().initialize() } answers {
            if (initializeCalls.incrementAndGet() == 1) error("FLOAT32 init failed")
        }
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)

        engine.initialize(testConfig())

        assertTrue(engine.isReady.value)
        // The marker was committed before the FLOAT32 attempt...
        verify(exactly = 1) { editor.commit() }
        // ...and M3 does not clear it at READY: the fallback engine is not FLOAT32, so neither the
        // generation hook nor the survival timer can prove that init survived. The coordinator
        // accepts this as conservative: the next launch stays guarded until the guard clears.
        verify(exactly = 0) { editor.apply() }
        assertEquals(true, killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED])
    }

    @Test
    fun `a mid-session re-init does not count a second clean launch`() = runTest {
        seedGuard()
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)

        engine.initialize(testConfig())
        assertTrue(engine.isReady.value)
        assertEquals(1, killGuardStore[FLOAT32_KILL_GUARD_CLEAN_LAUNCHES])

        // M2: a mid-session re-init (memory-pressure release then lazy reload) must not count again.
        engine.shutdown()
        engine.initialize(testConfig())

        assertTrue(engine.isReady.value)
        // T1: with the stateful fake, the clean-launch write happens exactly once across the two inits.
        verify(exactly = 1) { editor.putInt(FLOAT32_KILL_GUARD_CLEAN_LAUNCHES, 1) }
        verify(exactly = 0) { editor.putInt(FLOAT32_KILL_GUARD_CLEAN_LAUNCHES, 2) }
        assertEquals(1, killGuardStore[FLOAT32_KILL_GUARD_CLEAN_LAUNCHES])
    }

    @Test
    fun `the survival timer clears the kill guard marker after a FLOAT32 READY`() = runBlocking {
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        engine.float32KillGuardSurvivalOverrideMs = 200

        engine.initialize(testConfig())

        assertTrue(engine.isReady.value)
        verify(exactly = 1) { editor.commit() }
        // The timer runs on LlmDispatcher; poll for the clear.
        val deadline = System.currentTimeMillis() + 5_000
        var cleared = false
        while (System.currentTimeMillis() < deadline && !cleared) {
            cleared = runCatching { verify(exactly = 1) { editor.apply() } }.isSuccess
            if (!cleared) Thread.sleep(25)
        }
        assertTrue(cleared, "the survival timer must clear the marker")
        verify { editor.putBoolean(FLOAT32_KILL_GUARD_INIT_STARTED, false) }
        // L1: a successful FLOAT32 run resets the back-off retries.
        verify { editor.putInt(FLOAT32_KILL_GUARD_RETRIES, 0) }
        assertEquals(false, killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED])
    }

    @Test
    fun `the first completed generation on a FLOAT32 engine clears the kill guard marker`() = runBlocking {
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        setPrivateField(engine, "conversation", conversation)
        setPrivateField(engine, "killGuardFloat32ProofPending", true)
        setPrivateField(engine, "activeEngineActivation", ActivationDataType.FLOAT32)
        every {
            conversation.sendMessageAsync(any<Contents>(), any<MessageCallback>(), any<Map<String, Any>>())
        } answers { callbacks.trySend(secondArg<MessageCallback>()).getOrThrow() }

        val results = async { engine.generate("hello").toList() }
        val callback = nextCallback()
        callback.onDone()
        val completed = withTimeout(5_000) { results.await() }

        assertEquals(1, completed.count { it is GenerationResult.Complete })
        // M3: the completed generation is the survival proof — the marker clears, retries reset (L1).
        verify(exactly = 1) { editor.apply() }
        verify { editor.putBoolean(FLOAT32_KILL_GUARD_INIT_STARTED, false) }
        verify { editor.putInt(FLOAT32_KILL_GUARD_RETRIES, 0) }
        assertEquals(false, killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED])
    }

    @Test
    fun `a re-init after shutdown retries FLOAT32 because this process wrote the marker`() = runTest {
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        engine.float32KillGuardSurvivalOverrideMs = 3_600_000L

        engine.initialize(testConfig())
        assertTrue(engine.isReady.value)
        assertEquals(true, killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED])

        engine.shutdown()
        engine.initialize(testConfig())

        assertTrue(engine.isReady.value)
        // MEDIUM: the marker is this process's own, so the re-init is not guarded — FLOAT32 is
        // retried (a second marker commit) and no clean launch is counted. (The L1 release/shutdown
        // persist writes clean_launches=0; the count of 1 is what a guarded launch would write.)
        verify(exactly = 2) { editor.commit() }
        verify(exactly = 0) { editor.putInt(FLOAT32_KILL_GUARD_CLEAN_LAUNCHES, 1) }
    }

    @Test
    fun `a re-init after a memory-pressure release retries FLOAT32`() = runTest {
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        engine.float32KillGuardSurvivalOverrideMs = 3_600_000L

        engine.initialize(testConfig())
        assertTrue(engine.isReady.value)

        engine.releaseForMemoryPressure()
        // The teardown is fire-and-forget on LlmDispatcher; wait for it to release the engine.
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && getPrivateField(engine, "engine") != null) {
            Thread.sleep(25)
        }
        assertEquals(null, getPrivateField(engine, "engine"), "the teardown must release the engine")

        engine.initialize(testConfig())

        assertTrue(engine.isReady.value)
        // MEDIUM: the marker is this process's own, so the re-init retries FLOAT32, not the guard.
        // (The L1 release/shutdown persist writes clean_launches=0; the count of 1 is what a
        // guarded launch would write.)
        verify(exactly = 2) { editor.commit() }
        verify(exactly = 0) { editor.putInt(FLOAT32_KILL_GUARD_CLEAN_LAUNCHES, 1) }
    }

    @Test
    fun `a kill soon after a reload does not guard the next launch once FLOAT32 was proven in the process`() = runBlocking {
        // #3264: reply, release in the background, return (reload), leave again, Android kills the cached app.
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        engine.float32KillGuardSurvivalOverrideMs = 3_600_000L
        every { anyConstructed<Engine>().createConversation(any()) } returns conversation
        every {
            conversation.sendMessageAsync(any<Contents>(), any<MessageCallback>(), any<Map<String, Any>>())
        } answers { callbacks.trySend(secondArg<MessageCallback>()).getOrThrow() }
        engine.initialize(testConfig())
        assertEquals(true, killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED])
        val results = async { engine.generate("hello").toList() }
        nextCallback().onDone()
        withTimeout(5_000) { results.await() }

        engine.releaseForMemoryPressure()
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && getPrivateField(engine, "engine") != null) Thread.sleep(25)
        assertEquals(null, getPrivateField(engine, "engine"), "the teardown must release the engine")
        engine.initialize(testConfig())
        assertTrue(engine.isReady.value)
        assertEquals(false, killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED], "the reload must not write the marker again")

        // The process dies here: a new engine on the same prefs is the next launch.
        val mark = mark()
        val nextLaunch = LiteRtInferenceEngine(context, hardwareProfileDetector)
        nextLaunch.float32KillGuardSurvivalOverrideMs = 3_600_000L
        nextLaunch.initialize(testConfig())
        val ready = readyLineSince(mark)
        assertTrue(ready.contains("activation=FLOAT32"), ready)
        // Launch-kill-launch protection stays: the new process has proven nothing yet, so it writes the marker.
        assertEquals(true, killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED])
    }

    @Test
    fun `S21 lock screen, cold start exact, locked reload at default precision, typed after unlock exact again`() = runTest {
        var locked = true
        s21 { locked }
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        engine.float32KillGuardSurvivalOverrideMs = 3_600_000L

        val cold = mark()
        engine.initialize(testConfig())
        assertTrue(readyLineSince(cold).contains("activation=FLOAT32"), "a cold start stays exact, also on a locked phone")

        // A question before any release: the loaded engine stays.
        engine.initialize(testConfig())
        verify(exactly = 1) { anyConstructed<Engine>().initialize() }

        releaseAndAwait(engine)
        val guard = killGuardStore.toMap()
        val lockedReload = mark()
        engine.initialize(testConfig())
        val ready = readyLineSince(lockedReload)
        assertTrue(ready.contains("activation=DEFAULT"), ready)
        assertTrue(ready.contains("reason=LOCKED_RELOAD"), ready)
        verify { Log.i("KernelAI", match { "activation=default reason=locked reload" in it }) }
        assertEquals(guard, killGuardStore, "the kill guard must not change")
        verify(exactly = 1) { editor.commit() } // the cold start only

        // Still locked: a load now would give the same precision, so the engine stays.
        assertEquals(false, engine.needsReloadForTypedMessage())
        engine.initialize(testConfig())
        verify(exactly = 2) { anyConstructed<Engine>().initialize() }
        // Unlocked: a typed message replaces it (#3299). So does an unlocked reload after a release.
        locked = false
        assertTrue(engine.needsReloadForTypedMessage())
        val typed = mark()
        engine.initialize(testConfig())
        assertTrue(readyLineSince(typed).contains("activation=FLOAT32"))
        releaseAndAwait(engine)
        val unlockedReload = mark()
        engine.initialize(testConfig())
        assertTrue(readyLineSince(unlockedReload).contains("activation=FLOAT32"))
    }

    @Test
    fun `isReducedPrecisionLoad is set before ready for a locked reload only, and cleared on release and shutdown`() = runBlocking {
        var locked = true
        s21 { locked }
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        engine.float32KillGuardSurvivalOverrideMs = 3_600_000L
        // What a job sees at the moment the engine turns ready.
        val atReady = mutableListOf<Boolean>()
        val watcher = launch(Dispatchers.Unconfined) { engine.isReady.collect { if (it) atReady += engine.isReducedPrecisionLoad } }

        engine.initialize(testConfig()) // cold start
        releaseAndAwait(engine)
        engine.initialize(testConfig()) // locked reload
        assertTrue(engine.isReducedPrecisionLoad && engine.canGetNumbersWrong)
        releaseAndAwait(engine)
        assertEquals(false, engine.isReducedPrecisionLoad || engine.canGetNumbersWrong)
        engine.initialize(testConfig()) // locked reload
        engine.shutdown()
        assertEquals(false, engine.isReducedPrecisionLoad)
        locked = false
        engine.initialize(testConfig()) // unlocked reload
        assertEquals(false, engine.canGetNumbersWrong)
        watcher.cancel()

        assertEquals(listOf(false, true, true, false), atReady)
    }

    @Test
    fun `a default precision load for short memory is not a locked reload`() = runTest {
        s21 { true }
        val activityManager = mockk<ActivityManager>()
        every { activityManager.getMemoryInfo(any()) } answers { firstArg<ActivityManager.MemoryInfo>().availMem = 3L shl 30 }
        every { context.getSystemService(Context.ACTIVITY_SERVICE) } returns activityManager
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        engine.initialize(testConfig())
        releaseAndAwait(engine)

        val mark = mark()
        engine.initialize(testConfig())
        assertTrue(readyLineSince(mark).contains("reason=MEMORY_SHORT"))
        assertEquals(false, engine.isReducedPrecisionLoad)
        assertTrue(engine.canGetNumbersWrong) // summaries are checked then too
    }

    @Test
    fun `a locked reload leaves an active kill guard set and does not count as a clean launch`() = runTest {
        s21 { true }
        seedGuard()
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        engine.initialize(testConfig()) // guarded: counts the one clean launch
        releaseAndAwait(engine)
        val guard = killGuardStore.toMap()
        assertEquals(true, guard[FLOAT32_KILL_GUARD_INIT_STARTED])

        val mark = mark()
        engine.initialize(testConfig())
        assertTrue(readyLineSince(mark).contains("reason=LOCKED_RELOAD"))
        assertEquals(guard, killGuardStore)
    }

    @Test
    fun `a load already running at FLOAT32 keeps its precision when the phone locks or a spoken request comes`() = runTest {
        var locked = false
        s21 { locked }
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        engine.float32KillGuardSurvivalOverrideMs = 3_600_000L
        engine.initialize(testConfig())
        releaseAndAwait(engine)

        val entered = CountDownLatch(1)
        val finish = CountDownLatch(1)
        every { anyConstructed<Engine>().initialize() } answers {
            entered.countDown()
            finish.await()
        }
        val mark = mark()
        val reload = launch { engine.initialize(testConfig()) }
        val question = try {
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
            locked = true
            async { engine.initialize(testConfig().copy(spokenRequest = true)) }
        } finally {
            finish.countDown()
        }
        reload.join()
        question.await()

        assertTrue(readyLineSince(mark).contains("activation=FLOAT32"))
        verify(exactly = 2) { anyConstructed<Engine>().initialize() } // the cold start and one reload
    }

    @Test
    fun `S21 unlocked, spoken load at default precision, voice follow-up keeps it, typed message exact again`() = runTest {
        s21 { false }
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        engine.float32KillGuardSurvivalOverrideMs = 3_600_000L
        val spoken = testConfig().copy(spokenRequest = true)

        for (release in listOf(false, true)) { // the first load of the process, then a load after a release
            if (release) releaseAndAwait(engine)
            val load = mark()
            engine.initialize(spoken)
            val ready = readyLineSince(load)
            assertTrue(ready.contains("activation=DEFAULT") && ready.contains("reason=SPOKEN_REQUEST"), ready)
            verify { Log.i("KernelAI", match { "activation=default reason=spoken request" in it }) }
            assertTrue(engine.isReducedPrecisionLoad)

            val followUp = mark()
            engine.initialize(spoken)
            assertTrue(eventsSince(followUp).none { "stage=READY" in it }, "a voice follow-up keeps the loaded model")

            val old = getPrivateField(engine, "engine")
            assertTrue(engine.needsReloadForTypedMessage())
            val typed = mark()
            engine.initialize(testConfig())
            assertTrue(readyLineSince(typed).contains("activation=FLOAT32"))
            assertTrue(getPrivateField(engine, "engine") !== old)
            assertEquals(false, engine.isReducedPrecisionLoad)
            assertEquals(false, engine.needsReloadForTypedMessage())

            // Loaded at FLOAT32: neither a spoken request nor a typed message loads again.
            val loaded = mark()
            engine.initialize(spoken)
            engine.initialize(testConfig())
            assertTrue(eventsSince(loaded).none { "stage=READY" in it })
        }
    }

    @Test
    fun `a typed message waits for a running reply before it replaces the engine, and leaves a held engine alone`() = runTest {
        s21 { false }
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        engine.initialize(testConfig().copy(spokenRequest = true))
        val old = getPrivateField(engine, "engine")

        engine.beginEngineHold() // a meal plan between two of its calls
        assertEquals(false, engine.needsReloadForTypedMessage())
        engine.initialize(testConfig())
        assertTrue(getPrivateField(engine, "engine") === old)
        engine.endEngineHold()

        val reply = getPrivateField(engine, "generationMutex") as Mutex
        reply.lock()
        val typed = launch(Dispatchers.IO) { engine.initialize(testConfig()) }
        try {
            withContext(Dispatchers.IO) { Thread.sleep(300) }
            assertTrue(engine.isReady.value, "the engine of a running reply must stay")
            assertTrue(getPrivateField(engine, "engine") === old)
        } finally {
            reply.unlock()
        }
        typed.join()
        assertTrue(engine.isReady.value)
        assertTrue(getPrivateField(engine, "engine") !== old)
    }

    @Test
    fun `the default precision flag stays set until the replacing engine is ready, and short memory does not loop`() = runTest {
        s21 { false }
        var availMem = 6L shl 30
        val activityManager = mockk<ActivityManager>()
        every { activityManager.getMemoryInfo(any()) } answers { firstArg<ActivityManager.MemoryInfo>().availMem = availMem }
        every { context.getSystemService(Context.ACTIVITY_SERVICE) } returns activityManager
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        engine.initialize(testConfig().copy(spokenRequest = true))

        val duringLoad = mutableListOf<Boolean>()
        every { anyConstructed<Engine>().initialize() } answers { duringLoad += engine.isReducedPrecisionLoad }
        availMem = 3L shl 30 // FLOAT32 does not fit now
        val typed = mark()
        engine.initialize(testConfig())
        assertEquals(listOf(true), duringLoad)
        assertTrue(readyLineSince(typed).contains("reason=MEMORY_SHORT"))
        assertEquals(false, engine.isReducedPrecisionLoad)

        engine.initialize(testConfig()) // the next typed message
        assertEquals(1, duringLoad.size, "it must not load again")
    }

    @Test
    fun `S21 with Hey Jandal on loads at default precision for typed messages too, and a change of the switch waits`() = runTest {
        s21 { false }
        var on = true
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector) { on }
        engine.float32KillGuardSurvivalOverrideMs = 3_600_000L

        for (config in listOf(testConfig(), testConfig().copy(spokenRequest = true))) {
            val load = mark()
            engine.initialize(config) // the first load of the process, then a load after a release
            val ready = readyLineSince(load)
            assertTrue(ready.contains("activation=DEFAULT"), ready)
            assertTrue(ready.contains(if (config.spokenRequest) "reason=SPOKEN_REQUEST" else "reason=HEY_JANDAL_ON"), ready)
            assertTrue(engine.isReducedPrecisionLoad)
            assertEquals(false, engine.needsReloadForTypedMessage())
            val typed = mark()
            engine.initialize(testConfig())
            assertTrue(eventsSince(typed).none { "stage=READY" in it }, "a typed message keeps the model")
            if (!config.spokenRequest) releaseAndAwait(engine)
        }

        on = false // the switch alone loads nothing; the next typed message may load the exact model
        assertTrue(engine.isReady.value && engine.isReducedPrecisionLoad)
        assertTrue(engine.needsReloadForTypedMessage())
        val exact = mark()
        engine.initialize(testConfig())
        assertTrue(readyLineSince(exact).contains("activation=FLOAT32"))

        on = true // the loaded exact model stays until the next load
        assertEquals(false, engine.needsReloadForTypedMessage())
        val kept = mark()
        engine.initialize(testConfig())
        assertTrue(eventsSince(kept).none { "stage=READY" in it })
        releaseAndAwait(engine)
        val next = mark()
        engine.initialize(testConfig())
        assertTrue(readyLineSince(next).contains("reason=HEY_JANDAL_ON"))
    }

    @Test
    fun `a spoken request on a phone with 12 GB or more loads at FLOAT32`() = runTest {
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector) { true } // Hey Jandal on
        val mark = mark()
        engine.initialize(testConfig().copy(spokenRequest = true))
        assertTrue(readyLineSince(mark).contains("activation=FLOAT32"))
        assertEquals(false, engine.needsReloadForTypedMessage())
    }

    @Test
    fun `a stale survival timer from a previous engine does not clear the new engine's marker`() = runBlocking {
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        engine.float32KillGuardSurvivalOverrideMs = 100

        engine.initialize(testConfig()) // engine 1: FLOAT32 READY; its timer fires 100 ms later
        assertTrue(engine.isReady.value)

        engine.shutdown()
        // MEDIUM: shutdown cancels the survival timer, so it cannot fire into engine 2's session.
        assertTrue((getPrivateField(engine, "killGuardSurvivalJob") as Job?)?.isCancelled == true)

        engine.float32KillGuardSurvivalOverrideMs = 500
        engine.initialize(testConfig()) // engine 2: FLOAT32 READY; its timer fires 500 ms later
        assertTrue(engine.isReady.value)
        assertEquals(true, killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED])

        // Wait past engine 1's stale fire time. A stale timer would have cleared engine 2's
        // marker here, leaving a kill in engine 2's first prefill unguarded.
        Thread.sleep(300)

        assertEquals(true, killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED], "a stale timer must not clear the new engine's marker")
    }

    @Test
    fun `a createConversation failure with the guard active does not clear the marker`() = runTest {
        seedGuard()
        every { anyConstructed<Engine>().createConversation(any()) } throws IllegalStateException("conversation failed")
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)

        val failure = runCatching { engine.initialize(testConfig()) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException, "got: $failure")
        // L3: the active guard survives the handled createConversation failure.
        assertEquals(true, killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED])
        verify(exactly = 0) { editor.apply() }
    }

    @Test
    fun `a shutdown before the survival proof clears the marker but keeps the back-off`() = runTest {
        killGuardStore[FLOAT32_KILL_GUARD_VERSION_CODE] = 42L
        killGuardStore[FLOAT32_KILL_GUARD_RETRIES] = 1
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        engine.float32KillGuardSurvivalOverrideMs = 3_600_000L

        engine.initialize(testConfig())
        assertTrue(engine.isReady.value)
        assertEquals(true, killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED])

        engine.shutdown()

        // L1: the shutdown cancels the survival timer before the M3 proof completes. A later
        // cached-process kill is not an FP32-init kill, so the marker clears; the back-off stays.
        assertEquals(false, killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED])
        assertEquals(1, killGuardStore[FLOAT32_KILL_GUARD_RETRIES])
    }

    @Test
    fun `a release before the survival proof clears the marker but keeps the back-off`() = runTest {
        killGuardStore[FLOAT32_KILL_GUARD_VERSION_CODE] = 42L
        killGuardStore[FLOAT32_KILL_GUARD_RETRIES] = 1
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)
        engine.float32KillGuardSurvivalOverrideMs = 3_600_000L

        engine.initialize(testConfig())
        assertTrue(engine.isReady.value)

        engine.releaseForMemoryPressure()
        // The teardown is fire-and-forget on LlmDispatcher; wait for it to release the engine.
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && getPrivateField(engine, "engine") != null) {
            Thread.sleep(25)
        }
        assertEquals(null, getPrivateField(engine, "engine"), "the teardown must release the engine")

        // L1: the release cancels the survival timer before the M3 proof completes; the marker
        // clears and the back-off stays.
        assertEquals(false, killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED])
        assertEquals(1, killGuardStore[FLOAT32_KILL_GUARD_RETRIES])
    }

    @Test
    fun `all attempts failing with no guard active clears the marker and keeps the back-off`() = runTest {
        killGuardStore[FLOAT32_KILL_GUARD_VERSION_CODE] = 42L
        killGuardStore[FLOAT32_KILL_GUARD_RETRIES] = 1
        every { anyConstructed<Engine>().initialize() } throws IllegalStateException("init failed")
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)

        val failure = runCatching { engine.initialize(testConfig()) }.exceptionOrNull()

        assertTrue(failure is InferenceException, "got: $failure")
        // The FLOAT32 attempt wrote the marker (one commit), then the handled all-attempts-fail
        // cleared it. L2: the back-off retries stay.
        verify(exactly = 1) { editor.commit() }
        assertEquals(false, killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED])
        assertEquals(1, killGuardStore[FLOAT32_KILL_GUARD_RETRIES])
    }

    @Test
    fun `a createConversation failure with no guard active clears the marker and keeps the back-off`() = runTest {
        killGuardStore[FLOAT32_KILL_GUARD_VERSION_CODE] = 42L
        killGuardStore[FLOAT32_KILL_GUARD_RETRIES] = 1
        every { anyConstructed<Engine>().createConversation(any()) } throws IllegalStateException("conversation failed")
        val engine = LiteRtInferenceEngine(context, hardwareProfileDetector)

        val failure = runCatching { engine.initialize(testConfig()) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException, "got: $failure")
        // The FLOAT32 attempt wrote the marker (one commit), then the handled createConversation
        // failure cleared it. L2: the back-off retries stay.
        verify(exactly = 1) { editor.commit() }
        assertEquals(false, killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED])
        assertEquals(1, killGuardStore[FLOAT32_KILL_GUARD_RETRIES])
    }

    /** The S21: MID_RANGE, 8 GB, enough free memory for FLOAT32. */
    private fun s21(locked: () -> Boolean) {
        every { hardwareProfileDetector.profile } returns HardwareProfile(
            tier = HardwareTier.MID_RANGE,
            totalRamBytes = 7_550_726_144L,
            socManufacturer = "Samsung",
            socModel = "Exynos 2100",
            recommendedBackend = BackendType.GPU,
        )
        val keyguard = mockk<KeyguardManager>()
        every { keyguard.isKeyguardLocked } answers { locked() }
        every { context.getSystemService(KeyguardManager::class.java) } returns keyguard
    }

    /** The teardown is fire-and-forget on LlmDispatcher; waits for it to release the engine. */
    private fun releaseAndAwait(engine: LiteRtInferenceEngine) {
        engine.releaseForMemoryPressure()
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && getPrivateField(engine, "engine") != null) Thread.sleep(25)
        assertEquals(null, getPrivateField(engine, "engine"), "the teardown must release the engine")
    }

    /** Seeds the store as if a previous launch had committed the FLOAT32 marker on version 42. */
    private fun seedGuard() {
        killGuardStore[FLOAT32_KILL_GUARD_INIT_STARTED] = true
        killGuardStore[FLOAT32_KILL_GUARD_VERSION_CODE] = 42L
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

    private suspend fun nextCallback(): MessageCallback = withTimeout(3_000) { callbacks.receive() }

    private fun setPrivateField(target: Any, fieldName: String, value: Any?) {
        target.javaClass.getDeclaredField(fieldName).apply {
            isAccessible = true
            set(target, value)
        }
    }

    private fun getPrivateField(target: Any, fieldName: String): Any? =
        target.javaClass.getDeclaredField(fieldName).apply { isAccessible = true }.get(target)
}