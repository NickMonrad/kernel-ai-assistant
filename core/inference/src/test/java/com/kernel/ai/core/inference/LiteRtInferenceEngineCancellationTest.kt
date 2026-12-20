package com.kernel.ai.core.inference

import android.content.ContentResolver
import android.content.Context
import android.provider.Settings
import android.util.Log
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.MessageCallback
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
import io.mockk.verifyOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(com.google.ai.edge.litertlm.ExperimentalApi::class)
class LiteRtInferenceEngineCancellationTest {
    private val context = mockk<Context>(relaxed = true)
    private val hardwareProfileDetector = mockk<HardwareProfileDetector>(relaxed = true)
    private val conversation = mockk<Conversation>(relaxed = true)
    private val callbacks = Channel<MessageCallback>(Channel.UNLIMITED)
    private val inferenceEngine = LiteRtInferenceEngine(context, hardwareProfileDetector)
    private val stopScope = CoroutineScope(SupervisorJob() + LlmDispatcher)

    @BeforeEach
    fun setUp() {
        mockkObject(InferenceGenerationService.Companion)
        every { InferenceGenerationService.start(any()) } returns true
        every { InferenceGenerationService.stop(any()) } just runs
        every { InferenceGenerationService.stopAfterReply(any()) } just runs
        mockkStatic(Settings.Global::class)
        every { Settings.Global.getInt(any<ContentResolver>(), "pr1756_gpu_restart", 0) } returns 0
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every {
            conversation.sendMessageAsync(
                any<com.google.ai.edge.litertlm.Contents>(),
                any<MessageCallback>(),
                any<Map<String, Any>>(),
            )
        } answers {
            callbacks.trySend(secondArg<MessageCallback>()).getOrThrow()
        }
        setPrivateField(inferenceEngine, "conversation", conversation)
    }

    @AfterEach
    fun tearDown() {
        stopScope.cancel()
        callbacks.close()
        unmockkStatic(Log::class)
        unmockkStatic(Settings.Global::class)
        unmockkObject(InferenceGenerationService.Companion)
    }

    @Test
    fun `cancel closes stream without native terminal callback and allows reset and reuse`() = runBlocking {
        val firstResults = async { inferenceEngine.generate("first request").toList() }
        val firstCallback = nextCallback()

        inferenceEngine.cancelGeneration()

        val cancelledResults = withTimeout(3_000) { firstResults.await() }
        assertTrue(cancelledResults.isEmpty())
        assertFalse(inferenceEngine.isGenerating.value)
        verify(exactly = 1) { conversation.cancelProcess() }
        verify(exactly = 1) { InferenceGenerationService.start(context) }
        verifyOrder {
            InferenceGenerationService.start(context)
            conversation.cancelProcess()
            InferenceGenerationService.stop(context)
        }
        verify(exactly = 1) { InferenceGenerationService.stop(context) }

        // Native callbacks may arrive after cancelProcess(), even after the caller sees completion.
        firstCallback.onMessage(mockk(relaxed = true))
        firstCallback.onDone()
        firstCallback.onError(kotlinx.coroutines.CancellationException("late native terminal"))
        assertTrue(cancelledResults.isEmpty())
        verify(exactly = 0) {
            Log.d("LiteRtInferenceEngine", match { it.contains("type=callback") })
        }

        val replacementConversation = mockk<Conversation>(relaxed = true)
        every {
            replacementConversation.sendMessageAsync(
                any<com.google.ai.edge.litertlm.Contents>(),
                any<MessageCallback>(),
                any<Map<String, Any>>(),
            )
        } answers {
            callbacks.trySend(secondArg<MessageCallback>()).getOrThrow()
        }
        val runtime = mockk<Engine>(relaxed = true)
        every { runtime.createConversation(any()) } returns replacementConversation
        setPrivateField(inferenceEngine, "engine", runtime)
        setPrivateField(
            inferenceEngine,
            "chatConfig",
            ModelConfig(modelPath = "/models/test.litertlm", backendType = BackendType.CPU),
        )
        setPrivateField(inferenceEngine, "installedConfig", ModelConfig(modelPath = "/models/test.litertlm", backendType = BackendType.CPU))

        withTimeout(3_000) { inferenceEngine.resetConversation() }

        val nextResults = async { inferenceEngine.generate("request after reset").toList() }
        val nextCallback = nextCallback()
        nextCallback.onDone()
        val completedResults = withTimeout(3_000) { nextResults.await() }
        assertEquals(1, completedResults.count { it is GenerationResult.Complete })
        verify(exactly = 1) { replacementConversation.getBenchmarkInfo() }
    }

    @Test
    fun `native error still fails the caller flow`() = runBlocking {
        val result = async {
            try {
                inferenceEngine.generate("error request").toList()
                null
            } catch (throwable: Throwable) {
                throwable
            }
        }
        val callback = nextCallback()
        callback.onError(IllegalStateException("native failure"))

        val error = withTimeout(3_000) { result.await() }
        assertInstanceOf(InferenceException::class.java, error)
        assertEquals("Generation failed: native failure", error?.message)
        assertFalse(inferenceEngine.isGenerating.value)
        verify(exactly = 1) { InferenceGenerationService.stop(context) }
        verify(exactly = 1) { InferenceGenerationService.start(context) }
        verify(exactly = 0) { InferenceGenerationService.stopAfterReply(any()) }
    }

    @Test
    fun `native context overflows fail with ContextOverflowException and other invalid arguments do not`() = runBlocking {
        val failures = listOf(
            "Status Code: 8. Message: Not enough space left in the context window for the input" to true,
            "Status Code: 9 Prefill input length exceeds available state entries" to true,
            // A fresh conversation prefills the replayed preface with the message: seen on the S21 after a
            // proactive reset (#2409).
            "Status Code: 3. Message: Input token ids are too long. Exceeding the maximum number of tokens " +
                "allowed: 7161 >= 7000" to true,
            "Status Code: 3. Message: Invalid tool call arguments" to false,
        )
        for ((message, overflow) in failures) {
            val result = async {
                try {
                    inferenceEngine.generate("overflow request").toList()
                    null
                } catch (throwable: Throwable) {
                    throwable
                }
            }
            nextCallback().onError(IllegalStateException(message))

            val error = withTimeout(3_000) { result.await() }
            assertInstanceOf(InferenceException::class.java, error, message)
            assertEquals(overflow, error is ContextOverflowException, message)
        }
    }

    @Test
    fun `normal completion ends the reply with stopAfterReply and never a plain stop`() = runBlocking {
        val result = async { inferenceEngine.generate("completed request").toList() }
        val callback = nextCallback()
        callback.onDone()

        val results = withTimeout(3_000) { result.await() }
        assertEquals(1, results.count { it is GenerationResult.Complete })
        assertFalse(inferenceEngine.isGenerating.value)
        verify(exactly = 1) { InferenceGenerationService.start(context) }
        verify(exactly = 1) { InferenceGenerationService.stopAfterReply(context) }
        verify(exactly = 0) { InferenceGenerationService.stop(context) }
    }

    @Test
    fun `refused background start fails the flow before sending and never stops the service`() = runBlocking {
        every { InferenceGenerationService.start(any()) } returns false
        val result = async {
            try {
                inferenceEngine.generate("refused request").toList()
                null
            } catch (throwable: Throwable) {
                throwable
            }
        }

        val error = withTimeout(3_000) { result.await() }
        assertInstanceOf(BackgroundStartRefusedException::class.java, error)
        assertFalse(inferenceEngine.isGenerating.value)
        verify(exactly = 1) { InferenceGenerationService.start(context) }
        verify(exactly = 0) {
            conversation.sendMessageAsync(
                any<com.google.ai.edge.litertlm.Contents>(),
                any<MessageCallback>(),
                any<Map<String, Any>>(),
            )
        }
        verify(exactly = 0) { InferenceGenerationService.stop(context) }
        verify(exactly = 0) { InferenceGenerationService.stopAfterReply(any()) }
    }

    @Test
    fun `a one-shot generation that cancels the shared conversation does not wedge the next turn`() = runBlocking {
        // LiteRT-LM poisons a session once cancelProcess() stops one of its tasks: every later task depends on the
        // cancelled one and ends CANCELLED within milliseconds (SessionAdvanced::CancelProcess). #2409 saw this after
        // episodic distillation's generateOnce timed out and cancelled the chat's conversation.
        var activeCallback: MessageCallback? = null
        var poisoned = false
        every { conversation.cancelProcess() } answers {
            activeCallback?.let { callback ->
                poisoned = true
                activeCallback = null
                callback.onError(kotlinx.coroutines.CancellationException("Task cancelled"))
            }
        }
        every {
            conversation.sendMessageAsync(
                any<com.google.ai.edge.litertlm.Contents>(),
                any<MessageCallback>(),
                any<Map<String, Any>>(),
            )
        } answers {
            val callback = secondArg<MessageCallback>()
            if (poisoned) {
                callback.onError(kotlinx.coroutines.CancellationException("Task cancelled"))
            } else {
                activeCallback = callback
                callbacks.trySend(callback).getOrThrow()
            }
        }
        val replacementConversation = mockk<Conversation>(relaxed = true)
        every {
            replacementConversation.sendMessageAsync(
                any<com.google.ai.edge.litertlm.Contents>(),
                any<MessageCallback>(),
                any<Map<String, Any>>(),
            )
        } answers {
            callbacks.trySend(secondArg<MessageCallback>()).getOrThrow()
        }
        val runtime = mockk<Engine>(relaxed = true)
        every { runtime.createConversation(any()) } returns replacementConversation
        setPrivateField(inferenceEngine, "engine", runtime)
        setPrivateField(
            inferenceEngine,
            "chatConfig",
            ModelConfig(modelPath = "/models/test.litertlm", backendType = BackendType.CPU),
        )
        setPrivateField(inferenceEngine, "installedConfig", ModelConfig(modelPath = "/models/test.litertlm", backendType = BackendType.CPU))
        every { InferenceGenerationService.startInternal(any()) } just runs
        every { InferenceGenerationService.stopInternal(any()) } just runs

        // The one-shot runs on the chat's conversation and cancels its decode once the JSON object is complete.
        val oneShot = async { inferenceEngine.generateOnce("extract", stopOnFirstJsonObject = true) }
        val jsonChunk = mockk<com.google.ai.edge.litertlm.Message>(relaxed = true)
        every { jsonChunk.toString() } returns """{"fact":"likes tea"}"""
        nextCallback().onMessage(jsonChunk)
        assertEquals("""{"fact":"likes tea"}""", withTimeout(3_000) { oneShot.await() })
        assertTrue(poisoned)

        val nextTurn = async { inferenceEngine.generate("next chat turn").toList() }
        val nextTurnCallback = withTimeoutOrNull(3_000) { callbacks.receive() }
        assertNotNull(nextTurnCallback, "the next turn was sent into the cancelled native conversation")
        nextTurnCallback!!.onDone()
        assertEquals(1, withTimeout(3_000) { nextTurn.await() }.count { it is GenerationResult.Complete })
        verify(exactly = 1) { runtime.createConversation(any()) }
        verify(exactly = 1) { conversation.close() }
    }

    private suspend fun nextCallback(): MessageCallback = withTimeout(3_000) { callbacks.receive() }

    /**
     * Waits for a one-shot that a Stop raced. The race is timing, not a bug: a Stop that lands before the one-shot's
     * await ends it as a cancel (#2504), and one that lands after sees the reply. Either settles it. Only a timeout fails.
     */
    private suspend fun awaitOneShotSettled(oneShot: Deferred<String>) {
        try {
            withTimeout(3_000) { oneShot.await() }
        } catch (e: CancellationException) {
            if (e is TimeoutCancellationException) throw e
        }
    }

    @Test
    fun `stopping a chat stream replaces the cancelled conversation before the next turn`() = runBlocking {
        val firstResults = async { inferenceEngine.generate("first request").toList() }
        nextCallback()

        inferenceEngine.cancelGeneration()
        withTimeout(3_000) { firstResults.await() }

        val runtime = installReplacementRuntime()
        val nextResults = async { inferenceEngine.generate("request after stop").toList() }
        nextCallback().onDone()

        assertEquals(1, withTimeout(3_000) { nextResults.await() }.count { it is GenerationResult.Complete })
        verify(exactly = 1) { conversation.cancelProcess() }
        verify(exactly = 1) { runtime.createConversation(any()) }
        verify(exactly = 1) { conversation.close() }
    }

    @Test
    fun `cancelGeneration with no chat stream cancels a running one-shot and the next turn replaces the conversation`() =
        runBlocking {
            // The send is held until the Stop is recorded, so the post-send check sees it (#2504). generateOnce then throws
            // CancellationException rather than returning "".
            val sendHeld = CountDownLatch(1)
            stubNativeCancelAndOneShotService(holdSend = sendHeld)
            val runtime = installReplacementRuntime()

            val oneShot = async { runCatching { inferenceEngine.generateOnce("extract") } }
            nextCallback()
            inferenceEngine.cancelGeneration()
            sendHeld.countDown()

            val failure = withTimeout(3_000) { oneShot.await() }.exceptionOrNull()
            assertInstanceOf(kotlinx.coroutines.CancellationException::class.java, failure)
            verify(exactly = 1) { conversation.cancelProcess() }

            val nextResults = async { inferenceEngine.generate("next turn").toList() }
            nextCallback().onDone()
            assertEquals(1, withTimeout(3_000) { nextResults.await() }.count { it is GenerationResult.Complete })
            verify(exactly = 1) { runtime.createConversation(any()) }
        }

    @Test
    fun `a one-shot that finishes normally is never cancelled and keeps the shared conversation`() = runBlocking {
        // #2490: the terminal callback settled the native task only after it released the waiter, so the waiter could
        // find a finished task unsettled, cancel it and poison the chat's conversation. Repeated, with the callback on
        // another thread, because the old window was a few instructions wide.
        stubNativeCancelAndOneShotService()
        val runtime = installReplacementRuntime()

        repeat(ONE_SHOT_REPEATS) {
            val oneShot = async { inferenceEngine.generateOnce("generate a title") }
            val callback = nextCallback()
            launch(Dispatchers.Default) { callback.onDone() }
            assertEquals("", withTimeout(3_000) { oneShot.await() })
        }

        verify(exactly = 0) { conversation.cancelProcess() }
        verify(exactly = 0) { runtime.createConversation(any()) }
    }

    @Test
    fun `cancelGeneration does not throw when the one-shot's conversation was closed under it`() = runBlocking {
        stubNativeCancelAndOneShotService()
        installReplacementRuntime()
        val oneShot = async { inferenceEngine.generateOnce("extract") }
        val callback = nextCallback()
        // What LiteRT-LM's alive check throws once the conversation is closed.
        every { conversation.cancelProcess() } throws IllegalStateException("Conversation is not alive.")

        assertDoesNotThrow { inferenceEngine.cancelGeneration() }

        callback.onDone()
        awaitOneShotSettled(oneShot)
    }

    @Test
    fun `a one-shot restore never closes the conversation while cancelGeneration is cancelling it`() = runBlocking {
        // #2490: cancelGeneration cancels a one-shot from the caller's thread, outside generationMutex. The one-shot's
        // restore must not close the conversation between cancelProcess()'s alive check and its native call.
        every { InferenceGenerationService.startInternal(any()) } just runs
        every { InferenceGenerationService.stopInternal(any()) } just runs
        val cancelling = CountDownLatch(1)
        val closed = CountDownLatch(1)
        var closedDuringCancel = false
        val swapped = mockk<Conversation>(relaxed = true)
        every {
            swapped.sendMessageAsync(any<com.google.ai.edge.litertlm.Contents>(), any<MessageCallback>(), any<Map<String, Any>>())
        } answers {
            callbacks.trySend(secondArg<MessageCallback>()).getOrThrow()
        }
        every { swapped.cancelProcess() } answers {
            cancelling.countDown()
            // Bounded: with the lock, the close waits for this call, so the wait runs out and this reads false.
            closedDuringCancel = closed.await(CLOSE_OVERLAP_WINDOW_MS, TimeUnit.MILLISECONDS)
        }
        every { swapped.close() } answers { closed.countDown() }
        val runtime = installReplacementRuntime()
        every { runtime.createConversation(any()) } returns swapped andThen mockk<Conversation>(relaxed = true)

        val oneShot = async(Dispatchers.Default) { inferenceEngine.generateOnce("title", systemPrompt = "title prompt") }
        val callback = nextCallback()
        val canceller = thread { inferenceEngine.cancelGeneration() }
        assertTrue(cancelling.await(3, TimeUnit.SECONDS))
        // The one-shot finishes as the cancel lands: its restore closes the swapped conversation.
        callback.onDone()
        awaitOneShotSettled(oneShot)
        canceller.join(3_000)

        assertFalse(closedDuringCancel, "the swapped conversation was closed while cancelProcess ran on it")
        verify(exactly = 1) { swapped.close() }
    }

    @Test
    fun `a finished one-shot is not cancelled and its conversation is not closed before its callback returns`() =
        runBlocking {
            // #2490 review: the waiter must neither cancel a task whose terminal callback has run, nor close the
            // conversation while that callback is still on the stack.
            every { InferenceGenerationService.startInternal(any()) } just runs
            every { InferenceGenerationService.stopInternal(any()) } just runs
            val swapped = callbackConversation()
            val closed = CountDownLatch(1)
            every { swapped.close() } answers { closed.countDown() }
            val runtime = installReplacementRuntime()
            every { runtime.createConversation(any()) } returns swapped andThen mockk<Conversation>(relaxed = true)
            var closedDuringCallback = false
            // Bounded: the close waits for the callback, so the wait runs out and this reads false.
            inferenceEngine.terminalCallbackTestHook = {
                closedDuringCallback = closed.await(CLOSE_OVERLAP_WINDOW_MS, TimeUnit.MILLISECONDS)
            }

            val oneShot = async(Dispatchers.Default) { inferenceEngine.generateOnce("title", systemPrompt = "title prompt") }
            nextCallback().onDone()
            withTimeout(3_000) { oneShot.await() }

            assertFalse(closedDuringCallback, "the conversation was closed while its terminal callback ran")
            verify(exactly = 0) { swapped.cancelProcess() }
            verify(exactly = 1) { swapped.close() }
        }

    @Test
    fun `a finished structured one-shot is not cancelled and is not closed before its callback returns`() =
        runBlocking {
            every { InferenceGenerationService.startInternal(any()) } just runs
            every { InferenceGenerationService.stopInternal(any()) } just runs
            val structured = callbackConversation()
            val closed = CountDownLatch(1)
            every { structured.close() } answers { closed.countDown() }
            val runtime = installReplacementRuntime()
            every { runtime.createConversation(any()) } returns structured
            var closedDuringCallback = false
            inferenceEngine.terminalCallbackTestHook = {
                closedDuringCallback = closed.await(CLOSE_OVERLAP_WINDOW_MS, TimeUnit.MILLISECONDS)
            }

            val result = async(Dispatchers.Default) {
                inferenceEngine.generateStructuredOnce(
                    prompt = "plan meals",
                    spec = StructuredOutputSpec("meal_plan", "Plan meals", "{}"),
                )
            }
            nextCallback().onDone()
            withTimeout(3_000) { result.await() }

            assertFalse(closedDuringCallback, "the structured conversation was closed while its terminal callback ran")
            verify(exactly = 0) { structured.cancelProcess() }
            verify(exactly = 1) { structured.close() }
        }

    @Test
    fun `a Stop that lands during a conversation close is kept and stops the one-shot before its send`() = runBlocking {
        // #2490 review: cancelGeneration skips the native cancel while a close holds the lock. It must not clear
        // isGenerating then, and the one-shot must still stop before it sends.
        every { InferenceGenerationService.startInternal(any()) } just runs
        every { InferenceGenerationService.stopInternal(any()) } just runs
        val closing = CountDownLatch(1)
        val releaseClose = CountDownLatch(1)
        // The one-shot's swap closes the chat's conversation first; hold that close, under the lock.
        every { conversation.close() } answers {
            closing.countDown()
            releaseClose.await(3, TimeUnit.SECONDS)
        }
        val swapped = callbackConversation()
        val runtime = installReplacementRuntime()
        every { runtime.createConversation(any()) } returns swapped andThen mockk<Conversation>(relaxed = true)

        val oneShot = async(Dispatchers.Default) { inferenceEngine.generateOnceOutcome("title", systemPrompt = "title prompt") }
        assertTrue(closing.await(3, TimeUnit.SECONDS))

        inferenceEngine.cancelGeneration()
        assertTrue(inferenceEngine.isGenerating.value, "a skipped Stop cleared isGenerating under a running one-shot")

        releaseClose.countDown()
        assertEquals(OneShotOutcome.Stopped, withTimeout(3_000) { oneShot.await() })
        assertFalse(inferenceEngine.isGenerating.value)
        verify(exactly = 0) {
            swapped.sendMessageAsync(any<com.google.ai.edge.litertlm.Contents>(), any<MessageCallback>(), any<Map<String, Any>>())
        }
    }

    @Test
    fun `a Stop the moment a one-shot reports generating stops it before its send`() = runBlocking {
        // #2490 re-review: the one-shot is registered before isGenerating turns true, so a Stop that sees it running
        // always finds it. The collector runs inside the setter (Unconfined), at that exact moment.
        stubNativeCancelAndOneShotService()
        installReplacementRuntime()
        val stopped = CompletableDeferred<Unit>()
        val watcher = launch(Dispatchers.Unconfined) {
            inferenceEngine.isGenerating.collect { generating ->
                if (generating && stopped.complete(Unit)) inferenceEngine.cancelGeneration()
            }
        }

        val oneShot = async(Dispatchers.Default) { inferenceEngine.generateOnceOutcome("extract") }
        assertEquals(OneShotOutcome.Stopped, withTimeout(3_000) { oneShot.await() })
        watcher.cancel()

        assertTrue(stopped.isCompleted)
        verify(exactly = 0) {
            conversation.sendMessageAsync(any<com.google.ai.edge.litertlm.Contents>(), any<MessageCallback>(), any<Map<String, Any>>())
        }
    }

    @Test
    fun `a Stop that lands during the send cancels the sent one-shot`() = runBlocking {
        // #2490 re-review: the Stop arrives after the pre-send check but before the native task exists, so it has
        // nothing to cancel. The check after the send must catch it and cancel the task.
        every { InferenceGenerationService.startInternal(any()) } just runs
        every { InferenceGenerationService.stopInternal(any()) } just runs
        var inFlight: MessageCallback? = null
        every {
            conversation.sendMessageAsync(any<com.google.ai.edge.litertlm.Contents>(), any<MessageCallback>(), any<Map<String, Any>>())
        } answers {
            inferenceEngine.cancelGeneration()
            inFlight = secondArg<MessageCallback>()
        }
        every { conversation.cancelProcess() } answers {
            inFlight?.onError(kotlinx.coroutines.CancellationException("Task cancelled"))
            inFlight = null
        }
        installReplacementRuntime()

        // No callback is ever driven by the test: without the post-send check this waits for the 30 s timeout.
        val oneShot = async(Dispatchers.Default) { inferenceEngine.generateOnceOutcome("extract") }
        assertEquals(OneShotOutcome.Stopped, withTimeout(3_000) { oneShot.await() })

        // Once by the Stop (no task yet), once by the one-shot's finally, which settles the sent task.
        verify(exactly = 2) { conversation.cancelProcess() }
        assertFalse(inferenceEngine.isGenerating.value)
    }

    @Test
    fun `a Stop before the send makes generateOnce throw CancellationException and never sends`() = runBlocking {
        stubNativeCancelAndOneShotService()
        installReplacementRuntime()
        val stopped = CompletableDeferred<Unit>()
        val watcher = launch(Dispatchers.Unconfined) {
            inferenceEngine.isGenerating.collect { generating ->
                if (generating && stopped.complete(Unit)) inferenceEngine.cancelGeneration()
            }
        }

        val oneShot = async(Dispatchers.Default) { runCatching { inferenceEngine.generateOnce("extract") } }
        val failure = withTimeout(3_000) { oneShot.await() }.exceptionOrNull()
        watcher.cancel()

        assertInstanceOf(kotlinx.coroutines.CancellationException::class.java, failure)
        verify(exactly = 0) {
            conversation.sendMessageAsync(any<com.google.ai.edge.litertlm.Contents>(), any<MessageCallback>(), any<Map<String, Any>>())
        }
    }

    @Test
    fun `a Stop that lands after the post-send check is found by the await and returns Stopped`() = runBlocking {
        // #2504: generateOnceOutcome checks for a Stop before the send and after it. This Stop is queued during the send
        // and runs once the one-shot suspends in its await, so it lands after the post-send check.
        stubNativeCancelAndOneShotService(queueStopAfterSend = true)
        installReplacementRuntime()

        val oneShot = async(Dispatchers.Default) { inferenceEngine.generateOnceOutcome("extract") }

        assertEquals(OneShotOutcome.Stopped, withTimeout(3_000) { oneShot.await() })
        verify(exactly = 1) { conversation.cancelProcess() }
        assertFalse(inferenceEngine.isGenerating.value)
    }

    /** A conversation that hands each sent callback to [callbacks] and whose cancel reports onError. */
    @Test
    fun `a one-shot cancel that lands after a chat stream started never cancels the stream or clears isGenerating`() =
        runBlocking {
            // #2833: the one-shot branch of cancelGeneration reads the one-shot id before it takes the lock. A chat stream that
            // starts after that read must be seen under the lock, so the cancel leaves it alone.
            setPrivateField(inferenceEngine, "oneShotConversation", conversation)
            (fieldValue("activeOneShotId") as java.util.concurrent.atomic.AtomicLong).set(42L)
            (fieldValue("_isGenerating") as MutableStateFlow<Boolean>).value = true
            var chatCallback: MessageCallback? = null
            var chat: Deferred<List<GenerationResult>>? = null
            inferenceEngine.cancelGenerationRaceTestHook = {
                chat = stopScope.async { inferenceEngine.generate("chat turn").toList() }
                chatCallback = runBlocking { nextCallback() }
            }

            inferenceEngine.cancelGeneration()
            inferenceEngine.cancelGenerationRaceTestHook = null

            assertNotNull(chatCallback)
            verify(exactly = 0) { conversation.cancelProcess() }
            assertTrue(inferenceEngine.isGenerating.value, "a one-shot Stop cleared isGenerating under a live chat stream")

            chatCallback!!.onDone()
            val results = withTimeout(3_000) { chat!!.await() }
            assertEquals(1, results.count { it is GenerationResult.Complete })
        }

    private fun callbackConversation(): Conversation {
        var inFlight: MessageCallback? = null
        val conv = mockk<Conversation>(relaxed = true)
        every {
            conv.sendMessageAsync(any<com.google.ai.edge.litertlm.Contents>(), any<MessageCallback>(), any<Map<String, Any>>())
        } answers {
            inFlight = secondArg<MessageCallback>()
            callbacks.trySend(secondArg<MessageCallback>()).getOrThrow()
        }
        every { conv.cancelProcess() } answers {
            inFlight?.onError(kotlinx.coroutines.CancellationException("Task cancelled"))
            inFlight = null
        }
        return conv
    }

    @Test
    fun `cancelGeneration while idle leaves the shared conversation reusable`() = runBlocking {
        val runtime = installReplacementRuntime()

        inferenceEngine.cancelGeneration()
        verify(exactly = 0) { conversation.cancelProcess() }

        val results = async { inferenceEngine.generate("turn").toList() }
        nextCallback().onDone()
        assertEquals(1, withTimeout(3_000) { results.await() }.count { it is GenerationResult.Complete })
        verify(exactly = 0) { runtime.createConversation(any()) }
    }

    @Test
    fun `a failed one-shot poisons the shared conversation before the next turn`() = runBlocking {
        stubNativeCancelAndOneShotService()
        val runtime = installReplacementRuntime()

        val oneShot = async { runCatching { inferenceEngine.generateOnce("extract") } }
        nextCallback().onError(IllegalStateException("native failure"))
        assertTrue(withTimeout(3_000) { oneShot.await() }.isFailure)

        val nextResults = async { inferenceEngine.generate("next turn").toList() }
        nextCallback().onDone()
        assertEquals(1, withTimeout(3_000) { nextResults.await() }.count { it is GenerationResult.Complete })
        verify(exactly = 1) { runtime.createConversation(any()) }
    }

    @Test
    fun `generateOnce timeout cancels the shared conversation and the next turn replaces it`() = runBlocking {
        stubNativeCancelAndOneShotService()
        val runtime = installReplacementRuntime()
        inferenceEngine.generateOnceTimeoutOverrideMs = 50L

        val oneShot = async { inferenceEngine.generateOnce("extract") }
        nextCallback()
        assertEquals("", withTimeout(3_000) { oneShot.await() })
        verify(exactly = 1) { conversation.cancelProcess() }

        val nextResults = async { inferenceEngine.generate("next turn").toList() }
        nextCallback().onDone()
        assertEquals(1, withTimeout(3_000) { nextResults.await() }.count { it is GenerationResult.Complete })
        verify(exactly = 1) { runtime.createConversation(any()) }
    }

    @Test
    fun `a failed replacement of a cancelled conversation leaves the engine not ready`() = runBlocking {
        val ready = inferenceEngine.javaClass.getDeclaredField("_isReady")
            .apply { isAccessible = true }
            .get(inferenceEngine) as MutableStateFlow<Boolean>
        ready.value = true
        val firstResults = async { inferenceEngine.generate("first request").toList() }
        nextCallback()
        inferenceEngine.cancelGeneration()
        withTimeout(3_000) { firstResults.await() }

        val runtime = mockk<Engine>(relaxed = true)
        every { runtime.createConversation(any()) } throws IllegalStateException("create failed")
        setPrivateField(inferenceEngine, "engine", runtime)
        setPrivateField(
            inferenceEngine,
            "chatConfig",
            ModelConfig(modelPath = "/models/test.litertlm", backendType = BackendType.CPU),
        )
        setPrivateField(inferenceEngine, "installedConfig", ModelConfig(modelPath = "/models/test.litertlm", backendType = BackendType.CPU))

        assertTrue(runCatching { inferenceEngine.generate("next turn").toList() }.isFailure)
        assertFalse(inferenceEngine.isReady.value)
    }

    /** A native conversation whose cancelProcess() fails the in-flight callback, as LiteRT does for a cancelled task. */
    private fun stubNativeCancelAndOneShotService(holdSend: CountDownLatch? = null, queueStopAfterSend: Boolean = false) {
        var inFlight: MessageCallback? = null
        every {
            conversation.sendMessageAsync(
                any<com.google.ai.edge.litertlm.Contents>(),
                any<MessageCallback>(),
                any<Map<String, Any>>(),
            )
        } answers {
            inFlight = secondArg<MessageCallback>()
            callbacks.trySend(secondArg<MessageCallback>()).getOrThrow()
            // Bounded: a test that never releases the hold must not hang the dispatcher thread.
            holdSend?.await(3, TimeUnit.SECONDS)
            // LlmDispatcher is single-threaded: a Stop queued here runs only once the one-shot suspends after its
            // post-send check, so it lands after that check (#2504).
            if (queueStopAfterSend) stopScope.launch { inferenceEngine.cancelGeneration() }
        }
        every { conversation.cancelProcess() } answers {
            inFlight?.onError(kotlinx.coroutines.CancellationException("Task cancelled"))
            inFlight = null
        }
        every { InferenceGenerationService.startInternal(any()) } just runs
        every { InferenceGenerationService.stopInternal(any()) } just runs
    }

    /** Points the engine at a runtime whose replacement conversation answers through [callbacks]. */
    private fun installReplacementRuntime(): Engine {
        val replacementConversation = mockk<Conversation>(relaxed = true)
        every {
            replacementConversation.sendMessageAsync(
                any<com.google.ai.edge.litertlm.Contents>(),
                any<MessageCallback>(),
                any<Map<String, Any>>(),
            )
        } answers {
            callbacks.trySend(secondArg<MessageCallback>()).getOrThrow()
        }
        val runtime = mockk<Engine>(relaxed = true)
        every { runtime.createConversation(any()) } returns replacementConversation
        setPrivateField(inferenceEngine, "engine", runtime)
        setPrivateField(
            inferenceEngine,
            "chatConfig",
            ModelConfig(modelPath = "/models/test.litertlm", backendType = BackendType.CPU),
        )
        setPrivateField(inferenceEngine, "installedConfig", ModelConfig(modelPath = "/models/test.litertlm", backendType = BackendType.CPU))
        return runtime
    }

    private fun fieldValue(fieldName: String): Any? =
        inferenceEngine.javaClass.getDeclaredField(fieldName).apply { isAccessible = true }.get(inferenceEngine)

    private fun setPrivateField(target: Any, fieldName: String, value: Any?) {
        target.javaClass.getDeclaredField(fieldName).apply {
            isAccessible = true
            set(target, value)
        }
    }

    private companion object {
        const val ONE_SHOT_REPEATS = 50
        const val CLOSE_OVERLAP_WINDOW_MS = 300L
    }
}
