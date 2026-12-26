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
import com.google.ai.edge.litertlm.ThinkingConfig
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #2884 rework: a capped pass sends its budget per send on the initial send only. It must not rebuild the conversation
 * (that dropped every turn since the last reset, H2), the turn after it must not replay (H3), and a tool continuation
 * carries no thinking config, as on dev (H4).
 */
@OptIn(com.google.ai.edge.litertlm.ExperimentalApi::class)
class LiteRtInferenceEngineThinkingBudgetTest {
    private val context = mockk<Context>(relaxed = true)
    private val hardwareProfileDetector = mockk<HardwareProfileDetector>(relaxed = true)
    private val callbacks = Channel<MessageCallback>(Channel.UNLIMITED)
    private val inferenceEngine = LiteRtInferenceEngine(context, hardwareProfileDetector)
    private val config = ModelConfig(modelPath = "/models/test.litertlm", backendType = BackendType.CPU, systemPrompt = "p")
    private val engineFake = mockk<Engine>(relaxed = true)
    private val toolManager = mockk<ToolManager>(relaxed = true) {
        every { execute(any(), any()) } returns JsonPrimitive("ok")
    }

    /** The thinking config each send carried, in order: the initial send, then any continuations. */
    private val sendConfigs = mutableListOf<ThinkingConfig?>()

    /** The extraContext each send carried, in the same order. */
    private val sendExtras = mutableListOf<Map<String, Any>>()
    private val conversation = fakeConversation()

    @BeforeEach
    fun setUp() {
        mockkObject(InferenceGenerationService.Companion)
        every { InferenceGenerationService.start(any()) } returns true
        every { InferenceGenerationService.stop(any()) } just runs
        every { InferenceGenerationService.stopAfterReply(any()) } just runs
        mockkStatic(Settings.Global::class)
        every { Settings.Global.getInt(any<ContentResolver>(), "pr1756_gpu_restart", 0) } returns 0
        // The debug cap switch is on for these tests: a budget is sent only when the cap is on (#2884). Later stubs win.
        every { Settings.Global.getLong(any<ContentResolver>(), any<String>(), any<Long>()) } returns 0L
        every { Settings.Global.getLong(any<ContentResolver>(), "pr2884_thinking_cap", 0L) } returns 1L
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { Log.e(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { engineFake.createConversation(any()) } returns fakeConversation()
        setPrivateField("engine", engineFake)
        setPrivateField("chatConfig", config)
        setPrivateField("installedConfig", config)
        setPrivateField("conversation", conversation)
        inferenceEngine.thinkingWatchdogTickOverrideMs = TICK_MS
    }

    @AfterEach
    fun tearDown() {
        callbacks.close()
        unmockkStatic(Log::class)
        unmockkStatic(Settings.Global::class)
        unmockkObject(InferenceGenerationService.Companion)
    }

    @Test
    fun `a capped pass sends its budget per send and creates no new conversation (H2)`() = runBlocking {
        val results = async(Dispatchers.Default) {
            inferenceEngine.generateWithThinkingBudget("hi", thinkingTokenBudget = 512).toList()
        }
        val callback = withTimeout(3_000) { callbacks.receive() }
        callback.onMessage(Message.model("Visible answer"))
        callback.onDone()
        withTimeout(3_000) { results.await() }

        verify(exactly = 0) { engineFake.createConversation(any()) }
        assertEquals(listOf<ThinkingConfig?>(ThinkingConfig(true, 500)), sendConfigs)
    }

    @Test
    fun `the turn after a capped pass reuses the conversation and does not replay (H3)`() = runBlocking {
        val capped = async(Dispatchers.Default) {
            inferenceEngine.generateWithThinkingBudget("first", thinkingTokenBudget = 512).toList()
        }
        withTimeout(3_000) { callbacks.receive() }.apply {
            onMessage(Message.model("First answer"))
            onDone()
        }
        withTimeout(3_000) { capped.await() }

        val next = async(Dispatchers.Default) { inferenceEngine.generate("second").toList() }
        withTimeout(3_000) { callbacks.receive() }.apply {
            onMessage(Message.model("Second answer"))
            onDone()
        }
        withTimeout(3_000) { next.await() }

        verify(exactly = 0) { engineFake.createConversation(any()) }
        // The normal turn sends with no thinking config: the default applies, as on dev.
        assertEquals(listOf<ThinkingConfig?>(ThinkingConfig(true, 500), null), sendConfigs)
    }

    @Test
    fun `a tool continuation of a capped pass carries no thinking config (H4)`() = runBlocking {
        val results = async(Dispatchers.Default) {
            inferenceEngine.generateWithThinkingBudget("set it", thinkingTokenBudget = 512).toList()
        }
        val first = withTimeout(3_000) { callbacks.receive() }
        first.onMessage(toolCall("load_skill"))
        first.onDone()
        val continuation = withTimeout(3_000) { callbacks.receive() }
        continuation.onMessage(Message.model("Done."))
        continuation.onDone()
        withTimeout(3_000) { results.await() }

        assertEquals(listOf<ThinkingConfig?>(ThinkingConfig(true, 500), null), sendConfigs)
        // The continuation carries no extraContext either: no enable_thinking flag, as on dev.
        assertEquals(emptyMap<String, Any>(), sendExtras[1])
        verify(exactly = 0) { engineFake.createConversation(any()) }
    }

    @Test
    fun `a budget is not sent while the cap is off, so the two decisions agree`() = runBlocking {
        every { Settings.Global.getLong(any<ContentResolver>(), "pr2884_thinking_cap", 0L) } returns 2L
        val results = async(Dispatchers.Default) {
            inferenceEngine.generateWithThinkingBudget("hi", thinkingTokenBudget = 512).toList()
        }
        val callback = withTimeout(3_000) { callbacks.receive() }
        callback.onMessage(Message.model("Visible answer"))
        callback.onDone()
        withTimeout(3_000) { results.await() }

        assertNull(sendConfigs.single())
    }

    @Test
    fun `a pass with no budget sends no thinking config, as on dev`() = runBlocking {
        val results = async(Dispatchers.Default) { inferenceEngine.generate("hi").toList() }
        val callback = withTimeout(3_000) { callbacks.receive() }
        callback.onMessage(Message.model("Visible answer"))
        callback.onDone()
        withTimeout(3_000) { results.await() }

        assertNull(sendConfigs.single())
    }

    @Test
    fun `the prompt names the think tags only while they are the channel's tags`() = runBlocking {
        for ((setting, tagsNamed) in listOf(1L to false, 2L to true)) {
            every { Settings.Global.getLong(any<ContentResolver>(), "pr2884_thinking_cap", 0L) } returns setting
            val installed = slot<ConversationConfig>()
            every { engineFake.createConversation(capture(installed)) } returns fakeConversation()

            inferenceEngine.updateSystemPrompt("You are Jandal. Run $setting.")

            val prompt = installed.captured.systemInstruction?.contents?.filterIsInstance<Content.Text>()?.joinToString("") { it.text }.orEmpty()
            val channel = installed.captured.channels.orEmpty().single()
            assertEquals(tagsNamed, prompt.contains("<|think|>"), prompt)
            assertEquals(tagsNamed, channel.start == "<|think|>", channel.start)
            assertTrue(prompt.contains("Your final answer must come AFTER"), prompt)
        }
    }

    private fun toolCall(name: String): Message =
        Message.model(Contents.of(emptyList<Content>()), listOf(ToolCall(name, emptyMap<String, Any>())), emptyMap())

    /** A native conversation fake that records the thinking config of every send, and hands each callback to the test. */
    private fun fakeConversation(): Conversation {
        return mockk(relaxed = true) {
            every { toolManager } returns this@LiteRtInferenceEngineThinkingBudgetTest.toolManager
            every {
                sendMessageAsync(any<Contents>(), any<MessageCallback>(), any<Map<String, Any>>(), any(), any(), any(), any(), any(), any())
            } answers {
                sendConfigs += arg<ThinkingConfig?>(7)
                sendExtras += arg<Map<String, Any>>(2)
                callbacks.trySend(secondArg<MessageCallback>()).getOrThrow()
            }
            every { sendMessageAsync(any<Message>(), any<MessageCallback>(), any<Map<String, Any>>()) } answers {
                sendConfigs += null
                sendExtras += thirdArg<Map<String, Any>>()
                callbacks.trySend(secondArg<MessageCallback>()).getOrThrow()
            }
            every { cancelProcess() } returns Unit
        }
    }

    private fun setPrivateField(fieldName: String, value: Any?) {
        inferenceEngine.javaClass.getDeclaredField(fieldName).apply {
            isAccessible = true
            set(inferenceEngine, value)
        }
    }

    private companion object {
        const val TICK_MS = 10L
    }
}
