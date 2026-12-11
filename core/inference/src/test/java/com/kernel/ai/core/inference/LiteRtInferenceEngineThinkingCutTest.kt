package com.kernel.ai.core.inference

import android.content.ContentResolver
import android.content.Context
import android.provider.Settings
import android.util.Log
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.Message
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #2419: a pass that thinks past [THINKING_BUDGET_TOKENS] with no visible text is cut by the timer watchdog, not from a
 * native callback. The cut cancels native work, ends the flow with [GenerationResult.Complete], and waits for the native
 * terminal callback before the next send can rebuild the conversation.
 */
@OptIn(com.google.ai.edge.litertlm.ExperimentalApi::class)
class LiteRtInferenceEngineThinkingCutTest {
    private val context = mockk<Context>(relaxed = true)
    private val hardwareProfileDetector = mockk<HardwareProfileDetector>(relaxed = true)
    private val callbacks = Channel<MessageCallback>(Channel.UNLIMITED)
    private val inferenceEngine = LiteRtInferenceEngine(context, hardwareProfileDetector)
    private val config = ModelConfig(modelPath = "/models/test.litertlm", backendType = BackendType.CPU, systemPrompt = "p")
    private val engineFake = mockk<Engine>(relaxed = true)
    private var lastCallback: MessageCallback? = null
    private val conversation = mockk<Conversation>(relaxed = true) {
        every {
            sendMessageAsync(any<Contents>(), any<MessageCallback>(), any<Map<String, Any>>())
        } answers {
            lastCallback = secondArg<MessageCallback>()
            callbacks.trySend(lastCallback!!).getOrThrow()
        }
        // LiteRT-LM reports a cancelled task through onError.
        every { cancelProcess() } answers { lastCallback?.onError(kotlinx.coroutines.CancellationException("cancelled")) }
    }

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
        every { engineFake.createConversation(any()) } returns mockk(relaxed = true)
        setPrivateField("engine", engineFake)
        setPrivateField("chatConfig", config)
        setPrivateField("installedConfig", config)
        setPrivateField("conversation", conversation)
    }

    @AfterEach
    fun tearDown() {
        callbacks.close()
        unmockkStatic(Log::class)
        unmockkStatic(Settings.Global::class)
        unmockkObject(InferenceGenerationService.Companion)
    }

    @Test
    fun `thinking past the budget with no visible text is cut and the native task is cancelled`() = runBlocking {
        val results = async(Dispatchers.Default) { inferenceEngine.generate("hi").toList() }
        val callback = withTimeout(3_000) { callbacks.receive() }
        callback.onMessage(thought(THINKING_BUDGET_TOKENS * THINKING_CHARS_PER_TOKEN + 1))

        val emitted = withTimeout(5_000) { results.await() }

        assertTrue(emitted.last() is GenerationResult.Complete, "cut ends with Complete: $emitted")
        assertTrue(emitted.none { it is GenerationResult.Token })
        verify(exactly = 1) { conversation.cancelProcess() }
        verify { Log.w(any<String>(), match<String> { it.startsWith("thinking_budget_exceeded") }) }
    }

    @Test
    fun `a pass whose visible text has started is never cut, however long its thinking`() = runBlocking {
        val results = async(Dispatchers.Default) { inferenceEngine.generate("hi").toList() }
        val callback = withTimeout(3_000) { callbacks.receive() }
        callback.onMessage(Message.model("Visible answer"))
        callback.onMessage(thought(THINKING_BUDGET_TOKENS * THINKING_CHARS_PER_TOKEN * 2))
        delay(THINKING_WATCHDOG_TICK_MS * 3)
        callback.onDone()

        val emitted = withTimeout(3_000) { results.await() }

        assertTrue(emitted.any { it is GenerationResult.Token })
        assertTrue(emitted.last() is GenerationResult.Complete)
        verify(exactly = 0) { conversation.cancelProcess() }
    }

    @Test
    fun `a thinking-off pass is never cut, even past the budget`() = runBlocking {
        val results = async(Dispatchers.Default) { inferenceEngine.generateWithoutThinking("hi").toList() }
        val callback = withTimeout(3_000) { callbacks.receive() }
        // On device the thinking-off retry still opens a thought channel in the raw text.
        callback.onMessage(Message.model("<|channel>thought\n" + "t".repeat(THINKING_BUDGET_TOKENS * THINKING_CHARS_PER_TOKEN * 2)))
        delay(THINKING_WATCHDOG_TICK_MS * 3)
        callback.onMessage(Message.model("<channel|>Visible answer"))
        callback.onDone()

        val emitted = withTimeout(3_000) { results.await() }

        assertTrue(emitted.any { it is GenerationResult.Token })
        verify(exactly = 0) { conversation.cancelProcess() }
    }

    @Test
    fun `thinking under the budget is not cut`() = runBlocking {
        val results = async(Dispatchers.Default) { inferenceEngine.generate("hi").toList() }
        val callback = withTimeout(3_000) { callbacks.receive() }
        callback.onMessage(thought(THINKING_BUDGET_TOKENS * THINKING_CHARS_PER_TOKEN))
        delay(THINKING_WATCHDOG_TICK_MS * 3)
        callback.onMessage(Message.model("Visible answer"))
        callback.onDone()

        val emitted = withTimeout(3_000) { results.await() }

        assertTrue(emitted.any { it is GenerationResult.Token })
        verify(exactly = 0) { conversation.cancelProcess() }
    }

    @Test
    fun `the send after a cut rebuilds the conversation only after the cut native task settled`() = runBlocking {
        val rebuilt = mockk<Conversation>(relaxed = true) {
            every {
                sendMessageAsync(any<Contents>(), any<MessageCallback>(), any<Map<String, Any>>())
            } answers { callbacks.trySend(secondArg<MessageCallback>()).getOrThrow() }
        }
        every { engineFake.createConversation(any()) } returns rebuilt

        val first = async(Dispatchers.Default) { inferenceEngine.generate("hi").toList() }
        withTimeout(3_000) { callbacks.receive() }.onMessage(thought(THINKING_BUDGET_TOKENS * THINKING_CHARS_PER_TOKEN + 1))
        withTimeout(5_000) { first.await() }

        val retry = async(Dispatchers.Default) { inferenceEngine.generateWithoutThinking("hi").toList() }
        val retryCallback = withTimeout(3_000) { callbacks.receive() }
        retryCallback.onMessage(Message.model("Visible answer"))
        retryCallback.onDone()
        val emitted = withTimeout(3_000) { retry.await() }

        assertEquals("Visible answer", emitted.filterIsInstance<GenerationResult.Token>().joinToString("") { it.text })
        verifyOrder {
            conversation.cancelProcess()
            conversation.close()
            engineFake.createConversation(any())
        }
    }

    private fun thought(chars: Int): Message =
        Message.model(Contents.of(emptyList<Content>()), emptyList(), mapOf("thought" to "t".repeat(chars)))

    private fun setPrivateField(fieldName: String, value: Any?) {
        inferenceEngine.javaClass.getDeclaredField(fieldName).apply {
            isAccessible = true
            set(inferenceEngine, value)
        }
    }
}
