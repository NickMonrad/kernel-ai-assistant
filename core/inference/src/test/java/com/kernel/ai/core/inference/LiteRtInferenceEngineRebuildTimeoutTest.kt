package com.kernel.ai.core.inference

import android.content.ContentResolver
import android.provider.Settings
import android.util.Log
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.Engine
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * #2562: a native conversation create or close that never returns must not hold generationMutex, and must not be
 * re-initialised automatically. The fake native calls hang on demand until the test releases them. A release lets the
 * queued engine close run, and each test waits for that close before tearDown unmocks Log.
 */
@OptIn(com.google.ai.edge.litertlm.ExperimentalApi::class)
class LiteRtInferenceEngineRebuildTimeoutTest {
    private val context = mockk<android.content.Context>(relaxed = true)
    private val hardwareProfileDetector = mockk<HardwareProfileDetector>(relaxed = true)
    private val inferenceEngine = LiteRtInferenceEngine(context, hardwareProfileDetector)
    private val config = ModelConfig(
        modelPath = "/models/test.litertlm",
        backendType = BackendType.CPU,
        systemPrompt = "system prompt A",
    )
    private val engineFake = mockk<Engine>(relaxed = true)
    private var releaseHang = CountDownLatch(1)
    private val releaseClose = CountDownLatch(1)
    private val hangingCreates = AtomicInteger(1)
    private val creates = AtomicInteger(0)
    private val engineCloses = Channel<Unit>(Channel.UNLIMITED)

    @BeforeEach
    fun setUp() {
        mockkStatic(Settings.Global::class)
        every { Settings.Global.getInt(any<ContentResolver>(), any<String>(), any<Int>()) } returns 0
        mockkObject(InferenceGenerationService.Companion)
        every { InferenceGenerationService.start(any()) } returns true
        every { InferenceGenerationService.stop(any()) } just runs
        every { InferenceGenerationService.stopAfterReply(any()) } just runs
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { Log.e(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { engineFake.createConversation(any()) } answers {
            creates.incrementAndGet()
            // The first `hangingCreates` creates block until the test releases them, like a stuck native call.
            if (hangingCreates.getAndDecrement() > 0) releaseHang.await(60, TimeUnit.SECONDS)
            mockk<Conversation>(relaxed = true)
        }
        every { engineFake.close() } answers { engineCloses.trySend(Unit) }
        setPrivateField("engine", engineFake)
        setPrivateField("chatConfig", config)
        setPrivateField("installedConfig", config)
        setPrivateField("conversation", mockk<Conversation>(relaxed = true))
        setPrivateField("conversationDirty", true)
        inferenceEngine.nativeRebuildTimeoutOverrideMs = 200L
    }

    @AfterEach
    fun tearDown() {
        releaseHang.countDown()
        releaseClose.countDown()
        // Wait for any queued engine close, so no background Log call runs after Log is unmocked.
        runBlocking { withTimeout(5_000) { while (abandonedEngineOpen()) delay(10) } }
        unmockkStatic(Settings.Global::class)
        unmockkObject(InferenceGenerationService.Companion)
        unmockkStatic(Log::class)
    }

    @Test
    fun `hung create abandons the call, frees generationMutex, refuses re-init until the old engine closes, and does not re-init eagerly`() = runBlocking<Unit> {
        val started = System.nanoTime()
        val failure = runCatching { withTimeout(5_000) { inferenceEngine.resetConversation() } }.exceptionOrNull()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertInstanceOf(InferenceException::class.java, failure)
        assertTrue(elapsedMs < 5_000, "reset took ${elapsedMs}ms; the bound is 200ms")
        assertFalse(generationMutexLocked(), "generationMutex must be released after an abandoned create")
        assertFalse(inferenceEngine.isReady.value)
        assertTrue(nativeBroken())
        assertEquals(null, getPrivateField("engine"))

        // A turn that arrives while the stuck call is still running gets NotReady at once, without waiting on it.
        val outcome = withTimeout(2_000) { inferenceEngine.generateOnceOutcome("generate a title") }
        assertEquals(OneShotOutcome.NotReady, outcome)

        // Re-initialisation is refused while the abandoned engine is still open.
        val refused = runCatching { inferenceEngine.initialize(config) }.exceptionOrNull()
        assertInstanceOf(InferenceException::class.java, refused)
        assertTrue(refused?.message.orEmpty().contains("still releasing"))

        // No eager re-init: nothing creates a conversation on its own while the call is stuck.
        delay(300)
        assertEquals(1, createCalls())

        // When the stuck call returns, the queued close frees the old engine.
        releaseHang.countDown()
        awaitEngineClosed()
        assertFalse(abandonedEngineOpen())
    }

    @Test
    fun `hung conversation close abandons the call and the engine closes once it returns`() = runBlocking<Unit> {
        val hungClose = mockk<Conversation>(relaxed = true)
        every { hungClose.close() } answers { releaseClose.await(60, TimeUnit.SECONDS); Unit }
        setPrivateField("conversation", hungClose)

        val failure = runCatching { withTimeout(5_000) { inferenceEngine.resetConversation() } }.exceptionOrNull()

        assertInstanceOf(InferenceException::class.java, failure)
        assertFalse(generationMutexLocked())
        assertTrue(nativeBroken())
        assertEquals(0, createCalls(), "a stuck close must not reach the create")

        releaseClose.countDown()
        awaitEngineClosed()
        assertFalse(abandonedEngineOpen())
    }

    @Test
    fun `hung swap on a one-shot abandons the call, fails the one-shot, and frees generationMutex`() = runBlocking<Unit> {
        // generateOnce with a different system prompt swaps the shared conversation; the swap's create hangs.
        val failure = runCatching {
            withTimeout(5_000) { inferenceEngine.generateOnce("distil the chat", systemPrompt = "system prompt B") }
        }.exceptionOrNull()

        assertInstanceOf(InferenceException::class.java, failure)
        assertFalse(generationMutexLocked(), "a one-shot that hangs in its swap must release generationMutex")
        assertTrue(nativeBroken())

        releaseHang.countDown()
        awaitEngineClosed()
        assertFalse(abandonedEngineOpen())
    }

    @Test
    fun `a second hang leaves the engine unavailable until restart`() = runBlocking<Unit> {
        // First hang, released and closed.
        runCatching { withTimeout(5_000) { inferenceEngine.resetConversation() } }
        releaseHang.countDown()
        awaitEngineClosed()

        // Stand in for a successful re-initialisation: the engine is back and the broken flag is cleared.
        setPrivateField("engine", engineFake)
        setPrivateField("nativeBroken", false)
        setPrivateField("conversation", null)
        setPrivateField("conversationDirty", true)
        releaseHang = CountDownLatch(1)
        hangingCreates.set(1)

        // Second hang.
        val failure = runCatching { withTimeout(5_000) { inferenceEngine.resetConversation() } }.exceptionOrNull()
        assertInstanceOf(InferenceException::class.java, failure)
        assertEquals(2, nativeHangCount())

        releaseHang.countDown()
        awaitEngineClosed()

        // Even with the old engine closed, initialise is refused for good.
        val refused = runCatching { inferenceEngine.initialize(config) }.exceptionOrNull()
        assertInstanceOf(InferenceException::class.java, refused)
        assertTrue(refused?.message.orEmpty().contains("restart the app"))
        assertTrue(nativeBroken())
    }

    @Test
    fun `memory-pressure release is skipped while generationMutex is held by a stuck native call`() = runBlocking<Unit> {
        (getPrivateField("_isReady") as MutableStateFlow<Boolean>).value = true
        val mutex = getPrivateField("generationMutex") as Mutex
        assertTrue(mutex.tryLock())
        try {
            inferenceEngine.releaseForMemoryPressure()
            // Nothing is torn down and nothing is closed: the engine stays loaded for the next trim event.
            assertTrue(inferenceEngine.isReady.value)
            assertEquals(engineFake, getPrivateField("engine"))
            verify(exactly = 0) { engineFake.close() }
        } finally {
            mutex.unlock()
        }
    }

    /** Waits for the queued engine close, then for the flag that is cleared just after it. */
    private suspend fun awaitEngineClosed() {
        withTimeout(5_000) {
            engineCloses.receive()
            while (abandonedEngineOpen()) delay(5)
        }
    }

    private fun createCalls(): Int = creates.get()

    private fun nativeBroken(): Boolean = getPrivateField("nativeBroken") as Boolean

    private fun abandonedEngineOpen(): Boolean =
        (getPrivateField("abandonedEngineOpen") as java.util.concurrent.atomic.AtomicBoolean).get()

    private fun nativeHangCount(): Int =
        (getPrivateField("nativeHangCount") as java.util.concurrent.atomic.AtomicInteger).get()

    private fun generationMutexLocked(): Boolean = (getPrivateField("generationMutex") as Mutex).isLocked

    private fun getPrivateField(fieldName: String): Any? {
        val field = LiteRtInferenceEngine::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        return field.get(inferenceEngine)
    }

    private fun setPrivateField(fieldName: String, value: Any?) {
        val field = LiteRtInferenceEngine::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        field.set(inferenceEngine, value)
    }
}
