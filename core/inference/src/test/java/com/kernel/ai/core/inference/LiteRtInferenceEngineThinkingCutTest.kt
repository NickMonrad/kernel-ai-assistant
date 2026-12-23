package com.kernel.ai.core.inference

import android.content.ContentResolver
import android.content.Context
import android.provider.Settings
import android.util.Log
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.ToolManager
import com.google.gson.JsonPrimitive
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicLong

/**
 * #2419: a pass that thinks past [THINKING_BUDGET_TOKENS], or past the wall clock, with no visible text is cut by the timer
 * watchdog, not from a native callback. The cut cancels native work, ends the flow with [GenerationResult.Complete], and
 * waits for the native terminal callback before the next send can rebuild the conversation.
 */
@OptIn(com.google.ai.edge.litertlm.ExperimentalApi::class)
class LiteRtInferenceEngineThinkingCutTest {
    private val context = mockk<Context>(relaxed = true)
    private val hardwareProfileDetector = mockk<HardwareProfileDetector>(relaxed = true)
    private val callbacks = Channel<MessageCallback>(Channel.UNLIMITED)
    private val inferenceEngine = LiteRtInferenceEngine(context, hardwareProfileDetector)
    private val config = ModelConfig(modelPath = "/models/test.litertlm", backendType = BackendType.CPU, systemPrompt = "p")
    private val engineFake = mockk<Engine>(relaxed = true)
    private val warnings = mutableListOf<String>()
    private val toolManager = mockk<ToolManager>(relaxed = true) {
        every { execute(any(), any()) } returns JsonPrimitive("ok")
    }
    private val conversation = fakeConversation(cancelCallsBack = true)
    private val clock = ControlledClock()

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
        every { Log.w(any<String>(), any<String>()) } answers {
            synchronized(warnings) { warnings += secondArg<String>() }
            0
        }
        every { Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { engineFake.createConversation(any()) } returns fakeConversation(cancelCallsBack = true)
        setPrivateField("engine", engineFake)
        setPrivateField("chatConfig", config)
        setPrivateField("installedConfig", config)
        setPrivateField("conversation", conversation)
        // Ticks of TICK_MS, not the real 1 s, so the watchdog's cuts land well inside each test's timeout (#2490).
        inferenceEngine.thinkingWatchdogTickOverrideMs = TICK_MS
        // Virtual time (#2919): a cut depends on the clock steps a test takes, never on how fast the test thread runs.
        inferenceEngine.clockMs = clock::now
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
        withTimeout(AWAIT_MS) { callbacks.receive() }.onMessage(thought(BUDGET_CHARS + 1))

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertTrue(emitted.last() is GenerationResult.Complete, "cut ends with Complete: $emitted")
        assertTrue(emitted.none { it is GenerationResult.Token })
        verify(exactly = 1) { conversation.cancelProcess() }
        assertTrue(warned("thinking_budget_exceeded"), warnings.toString())
    }

    @Test
    fun `thinking past the wall clock with no visible text is cut`() = runBlocking {
        inferenceEngine.thinkingWallClockOverrideMs = TICK_MS * 10
        val results = async(Dispatchers.Default) { inferenceEngine.generate("hi").toList() }
        withTimeout(AWAIT_MS) { callbacks.receive() }.onMessage(thought(100))
        clock.advance(STALL_MS)

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertTrue(emitted.last() is GenerationResult.Complete)
        verify(exactly = 1) { conversation.cancelProcess() }
        assertTrue(warned("thinking_wallclock_exceeded"), warnings.toString())
    }

    @Test
    fun `a pass whose visible text has started is never cut, however long its thinking`() = runBlocking {
        val results = async(Dispatchers.Default) { inferenceEngine.generate("hi").toList() }
        val callback = withTimeout(AWAIT_MS) { callbacks.receive() }
        callback.onMessage(Message.model("Visible answer"))
        callback.onMessage(thought(BUDGET_CHARS * 2))
        clock.advance(TICK_MS * 5)
        callback.onDone()

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertTrue(emitted.any { it is GenerationResult.Token })
        assertTrue(emitted.last() is GenerationResult.Complete)
        verify(exactly = 0) { conversation.cancelProcess() }
    }

    @Test
    fun `thinking under the budget is not cut`() = runBlocking {
        val results = async(Dispatchers.Default) { inferenceEngine.generate("hi").toList() }
        val callback = withTimeout(AWAIT_MS) { callbacks.receive() }
        callback.onMessage(thought(BUDGET_CHARS))
        clock.advance(TICK_MS * 5)
        callback.onMessage(Message.model("Visible answer"))
        callback.onDone()

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertTrue(emitted.any { it is GenerationResult.Token })
        verify(exactly = 0) { conversation.cancelProcess() }
    }

    @Test
    fun `a low-room thinking-off pass that still thinks past the budget is cut`() = runBlocking {
        // Withholding enable_thinking alone does not stop chain-of-thought: the model still opens the thought channel.
        val results = async(Dispatchers.Default) {
            inferenceEngine.generateWithoutThinking("hi", finalRetry = false).toList()
        }
        withTimeout(AWAIT_MS) { callbacks.receive() }
            .onMessage(Message.model("<|channel>thought\n" + "t".repeat(BUDGET_CHARS + 1)))

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertTrue(emitted.none { it is GenerationResult.Token })
        verify(exactly = 1) { conversation.cancelProcess() }
        verify(exactly = 0) { engineFake.createConversation(any()) }
    }

    @Test
    fun `the final retry runs on a thinking-off conversation and is never cut by the thought budget`() = runBlocking {
        val installed = slot<ConversationConfig>()
        val retryConversation = fakeConversation(cancelCallsBack = true)
        every { engineFake.createConversation(capture(installed)) } returns retryConversation

        val results = async(Dispatchers.Default) {
            inferenceEngine.generateWithoutThinking("hi", finalRetry = true).toList()
        }
        val callback = withTimeout(AWAIT_MS) { callbacks.receive() }
        // Hidden thought past the budget: not cut, because this is the last pass before the fallback.
        callback.onMessage(Message.model("<|channel>thought\n" + "t".repeat(BUDGET_CHARS * 2)))
        clock.advance(TICK_MS * 5)
        callback.onDone()
        withTimeout(AWAIT_MS) { results.await() }

        val instruction = installed.captured.systemInstruction?.contents?.filterIsInstance<Content.Text>()
            ?.joinToString("") { it.text }.orEmpty()
        assertFalse(instruction.contains("IMPORTANT: When responding, place your reasoning"), instruction)
        verify(exactly = 0) { retryConversation.cancelProcess() }
        // The chat config keeps thinking on, so the next normal send rebuilds back.
        every { engineFake.createConversation(any()) } returns fakeConversation(cancelCallsBack = true)
        val next = async(Dispatchers.Default) { inferenceEngine.generate("next").toList() }
        withTimeout(AWAIT_MS) { callbacks.receive() }.onDone()
        withTimeout(AWAIT_MS) { next.await() }
        verify(exactly = 2) { engineFake.createConversation(any()) }
    }

    @Test
    fun `a pass is never cut by the thought budget once a side-effecting tool has run`() = runBlocking {
        val results = async(Dispatchers.Default) { inferenceEngine.generate("set an alarm").toList() }
        val first = withTimeout(AWAIT_MS) { callbacks.receive() }
        first.onMessage(toolCall("run_intent"))
        first.onDone()
        val continuation = withTimeout(AWAIT_MS) { callbacks.receive() }
        continuation.onMessage(thought(BUDGET_CHARS * 2))
        clock.advance(TICK_MS * 5)
        continuation.onMessage(Message.model("Alarm set."))
        continuation.onDone()

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertEquals("Alarm set.", emitted.filterIsInstance<GenerationResult.Token>().joinToString("") { it.text })
        verify(exactly = 0) { conversation.cancelProcess() }
    }

    @Test
    fun `the thinking budget restarts for each send of a load_skill turn`() = runBlocking {
        val results = async(Dispatchers.Default) { inferenceEngine.generate("hi").toList() }
        val first = withTimeout(AWAIT_MS) { callbacks.receive() }
        first.onMessage(thought(BUDGET_CHARS * 2 / 3))
        first.onMessage(toolCall("load_skill"))
        first.onDone()
        val continuation = withTimeout(AWAIT_MS) { callbacks.receive() }
        // Under the budget for this send, over it for the pass: not cut.
        continuation.onMessage(thought(BUDGET_CHARS * 2 / 3))
        clock.advance(TICK_MS * 5)
        verify(exactly = 0) { conversation.cancelProcess() }
        // Past the budget within this send: cut. load_skill has no side effect.
        continuation.onMessage(thought(BUDGET_CHARS / 2))

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertTrue(emitted.none { it is GenerationResult.Token })
        verify(exactly = 1) { conversation.cancelProcess() }
    }

    @Test
    fun `the send after a cut rebuilds the conversation only after the cut native task settled`() = runBlocking {
        val first = async(Dispatchers.Default) { inferenceEngine.generate("hi").toList() }
        withTimeout(AWAIT_MS) { callbacks.receive() }.onMessage(thought(BUDGET_CHARS + 1))
        withTimeout(AWAIT_MS) { first.await() }

        val retry = async(Dispatchers.Default) { inferenceEngine.generateWithoutThinking("hi").toList() }
        val retryCallback = withTimeout(AWAIT_MS) { callbacks.receive() }
        retryCallback.onMessage(Message.model("Visible answer"))
        retryCallback.onDone()
        val emitted = withTimeout(AWAIT_MS) { retry.await() }

        assertEquals("Visible answer", emitted.filterIsInstance<GenerationResult.Token>().joinToString("") { it.text })
        verifyOrder {
            conversation.cancelProcess()
            conversation.close()
            engineFake.createConversation(any())
        }
    }

    @Test
    fun `a cut whose native task never settles leaves that conversation open instead of closing it`() = runBlocking {
        inferenceEngine.thinkingCutSettleOverrideMs = 300L
        val silent = fakeConversation(cancelCallsBack = false)
        setPrivateField("conversation", silent)

        val first = async(Dispatchers.Default) { inferenceEngine.generate("hi").toList() }
        withTimeout(AWAIT_MS) { callbacks.receive() }.onMessage(thought(BUDGET_CHARS + 1))
        withTimeout(AWAIT_MS) { first.await() }
        assertTrue(warned("did not settle"), warnings.toString())

        val retry = async(Dispatchers.Default) { inferenceEngine.generate("hi").toList() }
        withTimeout(AWAIT_MS) { callbacks.receive() }.onDone()
        withTimeout(AWAIT_MS) { retry.await() }

        verify(exactly = 1) { silent.cancelProcess() }
        verify(exactly = 0) { silent.close() }
        verify(exactly = 1) { engineFake.createConversation(any()) }
        assertTrue(warned("skipped"), warnings.toString())
    }

    @Test
    fun `a thinking pass that never reports a thought is cut from the send start (#2591)`() = runBlocking {
        inferenceEngine.thinkingWallClockOverrideMs = TICK_MS * 10
        val results = async(Dispatchers.Default) { inferenceEngine.generate("hi").toList() }
        // The native task receives the send and never calls back: no thought, no token, no done.
        withTimeout(AWAIT_MS) { callbacks.receive() }
        clock.advance(STALL_MS)

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertTrue(emitted.none { it is GenerationResult.Token })
        assertTrue(emitted.last() is GenerationResult.Complete, "silent pass ends with Complete: $emitted")
        verify(exactly = 1) { conversation.cancelProcess() }
        assertTrue(warned("watchdog_cut reason=pass_timeout_no_thought"), warnings.toString())
    }

    @Test
    fun `the final retry that never answers is cut by the send timeout (#2591)`() = runBlocking {
        inferenceEngine.thinkingWallClockOverrideMs = TICK_MS * 10
        val retryConversation = fakeConversation(cancelCallsBack = true)
        every { engineFake.createConversation(any()) } returns retryConversation
        val results = async(Dispatchers.Default) {
            inferenceEngine.generateWithoutThinking("hi", finalRetry = true).toList()
        }
        withTimeout(AWAIT_MS) { callbacks.receive() }
        clock.advance(STALL_MS)

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertTrue(emitted.none { it is GenerationResult.Token })
        assertTrue(emitted.last() is GenerationResult.Complete, "silent final retry ends with Complete: $emitted")
        verify(exactly = 1) { retryConversation.cancelProcess() }
        assertTrue(warned("watchdog_cut reason=pass_timeout_final_retry"), warnings.toString())
    }

    @Test
    fun `a pass after a side-effecting tool that never answers ends without re-running the tool (#2591)`() = runBlocking {
        inferenceEngine.thinkingWallClockOverrideMs = TICK_MS * 10
        val results = async(Dispatchers.Default) { inferenceEngine.generate("set an alarm").toList() }
        val first = withTimeout(AWAIT_MS) { callbacks.receive() }
        first.onMessage(toolCall("run_intent"))
        first.onDone()
        // The continuation after the tool result never answers.
        withTimeout(AWAIT_MS) { callbacks.receive() }
        clock.advance(STALL_MS)

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertTrue(emitted.none { it is GenerationResult.Token })
        assertTrue(emitted.last() is GenerationResult.Complete, "side-effect pass ends with Complete: $emitted")
        // Exactly one continuation was sent: the timeout did not send the tool call again.
        verify(exactly = 1) { conversation.sendMessageAsync(any<Message>(), any<MessageCallback>(), any<Map<String, Any>>()) }
        verify(exactly = 1) { conversation.cancelProcess() }
        assertTrue(warned("watchdog_cut reason=pass_timeout_side_effect"), warnings.toString())
    }

    @Test
    fun `the next turn runs after a send timeout (#2591)`() = runBlocking {
        inferenceEngine.thinkingWallClockOverrideMs = TICK_MS * 10
        val first = async(Dispatchers.Default) { inferenceEngine.generate("hi").toList() }
        withTimeout(AWAIT_MS) { callbacks.receive() }
        clock.advance(STALL_MS)
        withTimeout(AWAIT_MS) { first.await() }

        val next = async(Dispatchers.Default) { inferenceEngine.generate("next").toList() }
        val nextCallback = withTimeout(AWAIT_MS) { callbacks.receive() }
        nextCallback.onMessage(Message.model("Recovered"))
        nextCallback.onDone()
        val emitted = withTimeout(AWAIT_MS) { next.await() }

        assertEquals("Recovered", emitted.filterIsInstance<GenerationResult.Token>().joinToString("") { it.text })
        verifyOrder {
            conversation.cancelProcess()
            engineFake.createConversation(any())
        }
    }

    @Test
    fun `a tool that runs across the send limit is not cut, and the send clock restarts when it returns (#2591)`() = runBlocking {
        inferenceEngine.thinkingWallClockOverrideMs = TICK_MS * 10
        // The tool outlives the 100 ms limit: a cut here would end the turn while the action still runs.
        every { toolManager.execute(any(), any()) } answers {
            clock.advance(400)
            JsonPrimitive("ok")
        }
        val results = async(Dispatchers.Default) { inferenceEngine.generate("set an alarm").toList() }
        val first = withTimeout(AWAIT_MS) { callbacks.receive() }
        // onMessage runs the tool synchronously on this thread, so the watchdog ticks while it executes.
        first.onMessage(toolCall("run_intent"))
        first.onDone()
        val continuation = withTimeout(AWAIT_MS) { callbacks.receive() }
        continuation.onMessage(Message.model("Alarm set."))
        continuation.onDone()

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertEquals("Alarm set.", emitted.filterIsInstance<GenerationResult.Token>().joinToString("") { it.text })
        verify(exactly = 1) { toolManager.execute(any(), any()) }
        verify(exactly = 0) { conversation.cancelProcess() }
        assertFalse(warned("watchdog_cut"), warnings.toString())
    }

    @Test
    fun `a thinking-off pass that never answers is cut by the send timeout (#2591)`() = runBlocking {
        inferenceEngine.thinkingWallClockOverrideMs = TICK_MS * 10
        val results = async(Dispatchers.Default) {
            inferenceEngine.generateWithoutThinking("hi", finalRetry = false).toList()
        }
        withTimeout(AWAIT_MS) { callbacks.receive() }
        clock.advance(STALL_MS)

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertTrue(emitted.none { it is GenerationResult.Token })
        assertTrue(emitted.last() is GenerationResult.Complete, "silent pass ends with Complete: $emitted")
        verify(exactly = 1) { conversation.cancelProcess() }
        assertTrue(warned("watchdog_cut reason=pass_timeout_no_visible_text"), warnings.toString())
    }

    @Test
    fun `the prefill allowance scales with the prompt at a conservative CPU rate (#2591)`() {
        assertEquals(0L, prefillAllowanceMs(0))
        // 6000 characters is 2000 tokens at 3 characters per token. At 20 tokens per second that is 100 s.
        assertEquals(100_000L, prefillAllowanceMs(6_000))
    }

    @Test
    fun `a pass that went silent after visible text is cut from the last token and keeps its text (#2595)`() = runBlocking {
        inferenceEngine.idleAfterTextOverrideMs = TICK_MS * 10
        val results = async(Dispatchers.Default) { inferenceEngine.generate("hi").toList() }
        val callback = withTimeout(AWAIT_MS) { callbacks.receive() }
        callback.onMessage(Message.model("Partial answer"))
        // The native stream now sends nothing: no token, no done.
        clock.advance(STALL_MS)

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertEquals("Partial answer", emitted.filterIsInstance<GenerationResult.Token>().joinToString("") { it.text })
        val complete = emitted.last()
        assertTrue(complete is GenerationResult.Complete && complete.interruptedAfterText, "cut ends with an interrupted Complete: $emitted")
        verify(exactly = 1) { conversation.cancelProcess() }
        assertTrue(warned("watchdog_cut reason=pass_idle_after_text"), warnings.toString())
    }

    @Test
    fun `the next turn runs after a pass is cut for going silent after text (#2595)`() = runBlocking {
        inferenceEngine.idleAfterTextOverrideMs = TICK_MS * 10
        val first = async(Dispatchers.Default) { inferenceEngine.generate("hi").toList() }
        withTimeout(AWAIT_MS) { callbacks.receive() }.onMessage(Message.model("Partial"))
        clock.advance(STALL_MS)
        withTimeout(AWAIT_MS) { first.await() }

        val next = async(Dispatchers.Default) { inferenceEngine.generate("next").toList() }
        val nextCallback = withTimeout(AWAIT_MS) { callbacks.receive() }
        nextCallback.onMessage(Message.model("Recovered"))
        nextCallback.onDone()
        val emitted = withTimeout(AWAIT_MS) { next.await() }

        assertEquals("Recovered", emitted.filterIsInstance<GenerationResult.Token>().joinToString("") { it.text })
        assertTrue(emitted.last() is GenerationResult.Complete && !(emitted.last() as GenerationResult.Complete).interruptedAfterText)
    }

    @Test
    fun `a visible pass whose tool outlives the idle bound is not cut while the tool runs (#2595)`() = runBlocking {
        inferenceEngine.idleAfterTextOverrideMs = TICK_MS * 10
        every { toolManager.execute(any(), any()) } answers {
            clock.advance(400)
            JsonPrimitive("ok")
        }
        val results = async(Dispatchers.Default) { inferenceEngine.generate("set an alarm").toList() }
        val first = withTimeout(AWAIT_MS) { callbacks.receive() }
        first.onMessage(Message.model("Setting it now."))
        // onMessage runs the tool on this thread, so the watchdog ticks while it executes, past the idle bound.
        first.onMessage(toolCall("run_intent"))
        first.onDone()
        val continuation = withTimeout(AWAIT_MS) { callbacks.receive() }
        continuation.onMessage(Message.model(" Alarm set."))
        continuation.onDone()

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertEquals("Setting it now. Alarm set.", emitted.filterIsInstance<GenerationResult.Token>().joinToString("") { it.text })
        verify(exactly = 0) { conversation.cancelProcess() }
        assertFalse(warned("watchdog_cut"), warnings.toString())
    }

    @Test
    fun `a send timeout refused during a tool keeps the watchdog alive, so a stalled continuation is still cut (#2603)`() = runBlocking {
        inferenceEngine.thinkingWallClockOverrideMs = TICK_MS * 10
        every { toolManager.execute(any(), any()) } answers {
            clock.advance(400)
            JsonPrimitive("ok")
        }
        val results = async(Dispatchers.Default) { inferenceEngine.generate("set an alarm").toList() }
        val first = withTimeout(AWAIT_MS) { callbacks.receive() }
        // The tool runs past the send limit: the timeout is refused while toolInFlight is set (#2603, H2 probe).
        first.onMessage(toolCall("run_intent"))
        first.onDone()
        // The continuation after the tool result never answers.
        withTimeout(AWAIT_MS) { callbacks.receive() }
        clock.advance(STALL_MS)

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertTrue(emitted.none { it is GenerationResult.Token })
        assertTrue(emitted.last() is GenerationResult.Complete, "stalled continuation ends with Complete: $emitted")
        verify(exactly = 1) { conversation.cancelProcess() }
        assertTrue(warned("watchdog_cut reason=pass_timeout_side_effect"), warnings.toString())
    }

    @Test
    fun `a continuation that answers within the idle bound after a tool is not cut (#2603)`() = runBlocking {
        inferenceEngine.idleAfterTextOverrideMs = TICK_MS * 20
        // The tool outlives the idle bound. Its end restarts the idle clock, so the continuation is not measured from before the tool.
        every { toolManager.execute(any(), any()) } answers {
            clock.advance(300)
            JsonPrimitive("ok")
        }
        val results = async(Dispatchers.Default) { inferenceEngine.generate("set an alarm").toList() }
        val first = withTimeout(AWAIT_MS) { callbacks.receive() }
        first.onMessage(Message.model("Setting it now."))
        first.onMessage(toolCall("run_intent"))
        first.onDone()
        val continuation = withTimeout(AWAIT_MS) { callbacks.receive() }
        // About half the idle bound after the tool ended.
        clock.advance(TICK_MS * 10)
        continuation.onMessage(Message.model(" Alarm set."))
        continuation.onDone()

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertEquals("Setting it now. Alarm set.", emitted.filterIsInstance<GenerationResult.Token>().joinToString("") { it.text })
        verify(exactly = 0) { conversation.cancelProcess() }
        assertFalse(warned("watchdog_cut"), warnings.toString())
    }

    @Test
    fun `a steady stream whose total runs past the idle bound is not cut while every gap stays under it (#2603)`() = runBlocking {
        inferenceEngine.idleAfterTextOverrideMs = TICK_MS * 20
        val results = async(Dispatchers.Default) { inferenceEngine.generate("hi").toList() }
        val callback = withTimeout(AWAIT_MS) { callbacks.receive() }
        // Fifteen chunks, each 30 ms apart: about 450 ms in total, past the 200 ms bound, with every gap under it.
        repeat(15) { i ->
            callback.onMessage(Message.model("w$i "))
            clock.advance(TICK_MS * 3)
        }
        callback.onDone()

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertTrue(emitted.last() is GenerationResult.Complete && !(emitted.last() as GenerationResult.Complete).interruptedAfterText)
        assertTrue(emitted.filterIsInstance<GenerationResult.Token>().joinToString("") { it.text }.contains("w14"))
        verify(exactly = 0) { conversation.cancelProcess() }
        assertFalse(warned("watchdog_cut"), warnings.toString())
    }

    @Test
    fun `thought after visible text keeps the pass alive while every gap stays under the idle bound (#2603, L1)`() = runBlocking {
        inferenceEngine.idleAfterTextOverrideMs = TICK_MS * 10
        val results = async(Dispatchers.Default) { inferenceEngine.generate("hi").toList() }
        val callback = withTimeout(AWAIT_MS) { callbacks.receive() }
        callback.onMessage(Message.model("Partial answer"))
        // Thought arrives every 30 ms for about 450 ms: past the 100 ms bound from the last visible token, with every callback gap under it.
        repeat(15) {
            callback.onMessage(thought(10))
            clock.advance(TICK_MS * 3)
        }
        callback.onDone()

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertTrue(emitted.last() is GenerationResult.Complete && !(emitted.last() as GenerationResult.Complete).interruptedAfterText, "not cut: $emitted")
        verify(exactly = 0) { conversation.cancelProcess() }
        assertFalse(warned("watchdog_cut"), warnings.toString())
    }

    @Test
    fun `the first token after a tool with a large response gets the prefill allowance, so a slow prefill is not cut (#2603, M2)`() = runBlocking {
        inferenceEngine.idleAfterTextOverrideMs = TICK_MS * 10
        // 120 chars of tool response is about 2 s of prefill allowance at 20 tokens/s: far past the 100 ms bound.
        every { toolManager.execute(any(), any()) } returns JsonPrimitive("x".repeat(120))
        val results = async(Dispatchers.Default) { inferenceEngine.generate("set an alarm").toList() }
        val first = withTimeout(AWAIT_MS) { callbacks.receive() }
        first.onMessage(Message.model("Setting it now."))
        first.onMessage(toolCall("run_intent"))
        first.onDone()
        val continuation = withTimeout(AWAIT_MS) { callbacks.receive() }
        // The first token comes 500 ms after the tool ended: past the bound, inside bound plus allowance.
        clock.advance(TICK_MS * 50)
        continuation.onMessage(Message.model(" Alarm set."))
        continuation.onDone()

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertEquals("Setting it now. Alarm set.", emitted.filterIsInstance<GenerationResult.Token>().joinToString("") { it.text })
        verify(exactly = 0) { conversation.cancelProcess() }
        assertFalse(warned("watchdog_cut"), warnings.toString())
    }

    @Test
    fun `an idle cut refused during a tool is retried after the tool, so a stalled continuation is still cut (#2603)`() = runBlocking {
        inferenceEngine.idleAfterTextOverrideMs = TICK_MS * 10
        every { toolManager.execute(any(), any()) } answers {
            clock.advance(400)
            JsonPrimitive("ok")
        }
        val results = async(Dispatchers.Default) { inferenceEngine.generate("set an alarm").toList() }
        val first = withTimeout(AWAIT_MS) { callbacks.receive() }
        first.onMessage(Message.model("Setting it now."))
        // The tool runs past the idle bound: the cut is refused while toolInFlight is set (#2603, H2).
        first.onMessage(toolCall("run_intent"))
        first.onDone()
        // The continuation after the tool never answers.
        withTimeout(AWAIT_MS) { callbacks.receive() }
        clock.advance(STALL_MS)

        val emitted = withTimeout(AWAIT_MS) { results.await() }

        assertEquals("Setting it now.", emitted.filterIsInstance<GenerationResult.Token>().joinToString("") { it.text })
        val complete = emitted.last()
        assertTrue(complete is GenerationResult.Complete && complete.interruptedAfterText, "stalled continuation is cut after text: $emitted")
        verify(exactly = 1) { conversation.cancelProcess() }
        assertTrue(warned("watchdog_cut reason=pass_idle_after_text"), warnings.toString())
    }

    private fun warned(text: String): Boolean = synchronized(warnings) { warnings.any { it.contains(text) } }

    private fun thought(chars: Int): Message =
        Message.model(Contents.of(emptyList<Content>()), emptyList(), mapOf("thought" to "t".repeat(chars)))

    private fun toolCall(name: String): Message =
        Message.model(Contents.of(emptyList<Content>()), listOf(ToolCall(name, emptyMap<String, Any>())), emptyMap())

    /** A native conversation fake. With [cancelCallsBack], cancelProcess reports onError, as LiteRT-LM does. */
    private fun fakeConversation(cancelCallsBack: Boolean): Conversation {
        var lastCallback: MessageCallback? = null
        return mockk(relaxed = true) {
            every { toolManager } returns this@LiteRtInferenceEngineThinkingCutTest.toolManager
            every { sendMessageAsync(any<Contents>(), any<MessageCallback>(), any<Map<String, Any>>()) } answers {
                lastCallback = secondArg<MessageCallback>()
                callbacks.trySend(lastCallback!!).getOrThrow()
            }
            every { sendMessageAsync(any<Message>(), any<MessageCallback>(), any<Map<String, Any>>()) } answers {
                lastCallback = secondArg<MessageCallback>()
                callbacks.trySend(lastCallback!!).getOrThrow()
            }
            every { cancelProcess() } answers {
                if (cancelCallsBack) lastCallback?.onError(kotlinx.coroutines.CancellationException("cancelled"))
            }
        }
    }

    private fun setPrivateField(fieldName: String, value: Any?) {
        inferenceEngine.javaClass.getDeclaredField(fieldName).apply {
            isAccessible = true
            set(inferenceEngine, value)
        }
    }

    /** A virtual clock: the watchdog reads it, and only a test's advance() moves it (#2919). */
    private class ControlledClock {
        private val nowMs = AtomicLong(0L)

        fun now(): Long = nowMs.get()

        /**
         * Moves the clock, then waits [WATCHDOG_SETTLE_MS] of real time, about 20 watchdog ticks. A tool that calls this
         * therefore runs while the watchdog observes the new time, so a missing toolInFlight guard fails the test (#2919).
         */
        fun advance(ms: Long) {
            nowMs.addAndGet(ms)
            Thread.sleep(WATCHDOG_SETTLE_MS)
        }
    }

    private companion object {
        const val BUDGET_CHARS = THINKING_BUDGET_TOKENS * THINKING_CHARS_PER_TOKEN
        const val TICK_MS = 10L
        /** Past every limit in these tests: a stalled pass is cut on the watchdog's next tick. */
        const val STALL_MS = 600_000L
        /**
         * Failure bound only (#2919). Every cut and every send is driven by [ControlledClock], so a correct run never waits for it.
         * It is long enough for a cold JVM, where the first pass of a class can take several seconds to load its classes.
         */
        const val AWAIT_MS = 10_000L
        /** Real time the watchdog gets after each clock step: about 20 ticks at [TICK_MS]. */
        const val WATCHDOG_SETTLE_MS = 200L
    }
}
