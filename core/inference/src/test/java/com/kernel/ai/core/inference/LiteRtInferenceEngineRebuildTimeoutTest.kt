package com.kernel.ai.core.inference

import android.content.ContentResolver
import android.provider.Settings
import android.util.Log
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.Engine
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CompletableDeferred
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
 * #2562: a native conversation create that never returns must not hold generationMutex. The fake [Engine] hangs its
 * first createConversation until tearDown; the engine must abandon it within the bound, release the mutex, re-initialise
 * in the background, and then serve the next turn.
 */
@OptIn(com.google.ai.edge.litertlm.ExperimentalApi::class)
class LiteRtInferenceEngineRebuildTimeoutTest {
    private val context = io.mockk.mockk<android.content.Context>(relaxed = true)
    private val hardwareProfileDetector = mockk<com.kernel.ai.core.inference.hardware.HardwareProfileDetector>(relaxed = true)
    private val inferenceEngine = LiteRtInferenceEngine(context, hardwareProfileDetector)
    private val config = ModelConfig(
        modelPath = "/models/test.litertlm",
        backendType = BackendType.CPU,
        systemPrompt = "system prompt A",
    )
    private val engineFake = mockk<Engine>(relaxed = true)
    private val releaseHang = CountDownLatch(1)
    private val createCalls = AtomicInteger(0)

    @BeforeEach
    fun setUp() {
        mockkStatic(Settings.Global::class)
        every { Settings.Global.getInt(any<ContentResolver>(), any<String>(), any<Int>()) } returns 0
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { Log.e(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { engineFake.createConversation(any()) } answers {
            if (createCalls.incrementAndGet() == 1) {
                // The first rebuild hangs like a stuck native call; it returns only when the test ends.
                releaseHang.await(60, TimeUnit.SECONDS)
            }
            mockk<Conversation>(relaxed = true)
        }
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
        // Log stays mocked: the background re-initialisation may still log after the test body returns. Unmocking here
        // made that log throw on LlmDispatcher, and the uncaught exception failed the next test class in CI (#2562).
        unmockkStatic(Settings.Global::class)
    }

    @Test
    fun `hung rebuild is abandoned within the bound, releases generationMutex, and the next reset proceeds`() = runBlocking<Unit> {
        val recovered = CompletableDeferred<ModelConfig>()
        inferenceEngine.nativeRecoveryOverride = { cfg ->
            // Stands in for initialize(): a fresh engine and no conversation, then the engine is ready again.
            setPrivateField("engine", engineFake)
            setPrivateField("chatConfig", cfg)
            recovered.complete(cfg)
        }

        val started = System.nanoTime()
        val failure = runCatching { withTimeout(5_000) { inferenceEngine.resetConversation() } }.exceptionOrNull()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertInstanceOf(InferenceException::class.java, failure)
        assertTrue(elapsedMs < 5_000, "reset took ${elapsedMs}ms; the bound should be 200ms")
        assertFalse(generationMutexLocked(), "generationMutex must be released after an abandoned rebuild")

        withTimeout(5_000) { recovered.await() }
        withTimeout(5_000) { inferenceEngine.resetConversation() }

        assertEquals(2, createCalls.get())
    }

    @Test
    fun `turn during re-initialisation gets NotReady at once, not a wait on the stuck call`() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        inferenceEngine.nativeRecoveryOverride = { gate.await() }

        runCatching { withTimeout(5_000) { inferenceEngine.resetConversation() } }

        val outcome = withTimeout(2_000) { inferenceEngine.generateOnceOutcome("generate a title") }

        assertEquals(OneShotOutcome.NotReady, outcome)
        assertFalse(generationMutexLocked())
        gate.complete(Unit)
    }

    private fun generationMutexLocked(): Boolean {
        val field = LiteRtInferenceEngine::class.java.getDeclaredField("generationMutex")
        field.isAccessible = true
        return (field.get(inferenceEngine) as Mutex).isLocked
    }

    private fun setPrivateField(fieldName: String, value: Any?) {
        val field = LiteRtInferenceEngine::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        field.set(inferenceEngine, value)
    }
}
