package com.kernel.ai.core.inference

import android.content.ContentResolver
import android.content.Context
import android.provider.Settings
import android.util.Log
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.Role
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #1920: every native `createConversation` is a GPU conversation rebuild. The counter is the
 * fake [Engine]'s `createConversation` call count, so these tests observe real rebuilds.
 */
@OptIn(com.google.ai.edge.litertlm.ExperimentalApi::class)
class LiteRtInferenceEngineRebuildTest {
    private val context = mockk<Context>(relaxed = true)
    private val hardwareProfileDetector = mockk<HardwareProfileDetector>(relaxed = true)
    private val callbacks = Channel<MessageCallback>(Channel.UNLIMITED)
    private val inferenceEngine = LiteRtInferenceEngine(context, hardwareProfileDetector)
    private val config = ModelConfig(
        modelPath = "/models/test.litertlm",
        backendType = BackendType.CPU,
        systemPrompt = SYSTEM_PROMPT_A,
    )
    private val engineFake = mockk<Engine>(relaxed = true)
    private val createdPrompts = mutableListOf<String?>()
    private val createdHistories = mutableListOf<List<String>>()
    private val warmConversation = mockk<Conversation>(relaxed = true)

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
            warmConversation.sendMessageAsync(
                any<com.google.ai.edge.litertlm.Contents>(),
                any<MessageCallback>(),
                any<Map<String, Any>>(),
            )
        } answers {
            callbacks.trySend(secondArg<MessageCallback>()).getOrThrow()
        }
        every { engineFake.createConversation(any()) } returns mockk(relaxed = true)
        setPrivateField(inferenceEngine, "engine", engineFake)
        setPrivateField(inferenceEngine, "chatConfig", config)
        setPrivateField(inferenceEngine, "installedConfig", config)
        setPrivateField(inferenceEngine, "conversation", warmConversation)
    }

    @AfterEach
    fun tearDown() {
        callbacks.close()
        unmockkStatic(Log::class)
        unmockkStatic(Settings.Global::class)
        unmockkObject(InferenceGenerationService.Companion)
    }

    @Test
    fun `warm clean conversation - reset and unchanged prompt install cause no rebuild`() = runBlocking {
        withTimeout(3_000) { inferenceEngine.resetConversation() }
        withTimeout(3_000) { inferenceEngine.updateSystemPrompt(SYSTEM_PROMPT_A) }

        verify(exactly = 0) { engineFake.createConversation(any()) }
    }

    @Test
    fun `warm conversation after a turn - reset rebuilds exactly once`() = runBlocking {
        val results = async { inferenceEngine.generate("tell me a short story about a dog").toList() }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        withTimeout(3_000) { results.await() }

        withTimeout(3_000) { inferenceEngine.resetConversation() }

        verify(exactly = 1) { engineFake.createConversation(any()) }
    }

    @Test
    fun `cold engine without conversation - reset rebuilds exactly once`() = runBlocking {
        setPrivateField(inferenceEngine, "conversation", null)

        withTimeout(3_000) { inferenceEngine.resetConversation() }

        verify(exactly = 1) { engineFake.createConversation(any()) }
    }

    @Test
    fun `changed system prompt on clean conversation rebuilds exactly once`() = runBlocking {
        withTimeout(3_000) { inferenceEngine.updateSystemPrompt("system prompt B") }

        verify(exactly = 1) { engineFake.createConversation(any()) }
    }

    @Test
    fun `history starts the conversation as real turns, not as system prompt text (#3419)`() = runBlocking {
        val created = slot<ConversationConfig>()
        every { engineFake.createConversation(capture(created)) } returns mockk(relaxed = true)

        val history = listOf(HistoryTurn("What's the capital of France?", "Paris."), HistoryTurn("Is it big?", "Yes."))
        withTimeout(3_000) { inferenceEngine.updateSystemPrompt(SYSTEM_PROMPT_A, history) }

        assertEquals(listOf(Role.USER, Role.MODEL, Role.USER, Role.MODEL), created.captured.initialMessages.map { it.role })
        assertEquals(listOf("What's the capital of France?", "Paris.", "Is it big?", "Yes."), created.captured.initialMessages.map { it.toString() })
        assertFalse(created.captured.systemInstruction.toString().contains("France"))
    }

    @Test
    fun `the same prompt without the history rebuilds, so a new chat does not keep old turns (#3419)`() = runBlocking {
        withTimeout(3_000) { inferenceEngine.updateSystemPrompt(SYSTEM_PROMPT_A, listOf(HistoryTurn("Hi", "Hello."))) }
        withTimeout(3_000) { inferenceEngine.updateSystemPrompt(SYSTEM_PROMPT_A) }

        verify(exactly = 2) { engineFake.createConversation(any()) }
    }

    @Test
    fun `a one-shot never carries the chat's history (#3419)`() {
        val chat = config.copy(history = listOf(HistoryTurn("Hi", "Hello.")))

        assertEquals(emptyList<HistoryTurn>(), oneShotConfigFor(chat, systemPrompt = null, thinkingEnabled = false).history)
    }

    @Test
    fun `a title and a JSON call run without the chat's history, and the chat gets it back once (#3419)`() = runBlocking {
        stubCreateConversation()
        withTimeout(3_000) { inferenceEngine.updateSystemPrompt(SYSTEM_PROMPT_A, listOf(HistoryTurn("Hi", "Hello."))) }

        val title = async { inferenceEngine.generateOnce("generate a title") }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        withTimeout(3_000) { title.await() }
        val spec = StructuredOutputSpec("note_title", "Generate a note title", "{}")
        val json = async { inferenceEngine.generateStructuredOnce("generate a note title", spec) }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        withTimeout(3_000) { json.await() }

        val chat = listOf("Hi", "Hello.")
        assertEquals(listOf(chat, emptyList(), chat, emptyList(), chat), createdHistories)
    }

    @Test
    fun `a reset starts without the history, so an independent command or a new chat never sees it (#3419)`() = runBlocking {
        stubCreateConversation()
        withTimeout(3_000) { inferenceEngine.updateSystemPrompt(SYSTEM_PROMPT_A, listOf(HistoryTurn("Hi", "Hello."))) }

        withTimeout(3_000) { inferenceEngine.resetConversation() }
        val next = async { inferenceEngine.generate("what time is it").toList() }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        withTimeout(3_000) { next.await() }

        assertEquals(listOf(listOf("Hi", "Hello."), emptyList()), createdHistories)
        assertEquals(listOf<String?>(SYSTEM_PROMPT_A, SYSTEM_PROMPT_A), createdPrompts)
    }

    @Test
    fun `one-shot generation on the shared conversation makes the next reset rebuild once`() = runBlocking {
        val title = async { inferenceEngine.generateOnce("generate a title") }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        withTimeout(3_000) { title.await() }

        withTimeout(3_000) { inferenceEngine.resetConversation() }
        withTimeout(3_000) { inferenceEngine.resetConversation() }

        verify(exactly = 1) { engineFake.createConversation(any()) }
    }

    @Test
    fun `failed rebuild is retried by the next reset instead of skipped as clean`() = runBlocking {
        every { engineFake.createConversation(any()) } throws IllegalStateException("GPU OOM") andThen
            mockk<Conversation>(relaxed = true)

        val firstFailure = runCatching {
            withTimeout(3_000) { inferenceEngine.updateSystemPrompt("system prompt B") }
        }.exceptionOrNull()
        withTimeout(3_000) { inferenceEngine.resetConversation() }

        assertInstanceOf(IllegalStateException::class.java, firstFailure)
        verify(exactly = 2) { engineFake.createConversation(any()) }
    }

    @Test
    fun `one-shot generation on the shared conversation advances the conversation epoch`() = runBlocking {
        val before = inferenceEngine.conversationEpoch.value
        val title = async { inferenceEngine.generateOnce("generate a title") }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        withTimeout(3_000) { title.await() }

        assertTrue(inferenceEngine.conversationEpoch.value > before)
    }

    @Test
    fun `distillation one-shot then a chat send installs the chat prompt and does not rebuild again`() = runBlocking {
        stubCreateConversation()

        val distillation = async { inferenceEngine.generateOnce("distil the chat", systemPrompt = PROMPT_DISTILL) }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        withTimeout(3_000) { distillation.await() }
        // Swap to the distillation prompt, then restore the chat prompt.
        assertEquals(listOf(PROMPT_DISTILL, SYSTEM_PROMPT_A), createdPrompts)

        // The new chat's install and its first send run on the already-installed chat prompt: no extra rebuild.
        withTimeout(3_000) { inferenceEngine.updateSystemPrompt(SYSTEM_PROMPT_A) }
        val first = async { inferenceEngine.generate("first message in the new chat").toList() }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        withTimeout(3_000) { first.await() }

        assertEquals(listOf(PROMPT_DISTILL, SYSTEM_PROMPT_A), createdPrompts)
    }

    @Test
    fun `distillation one-shot whose restore fails leaves no distillation prompt for the next chat send`() = runBlocking {
        stubCreateConversation(failOnCall = 2)

        val distillation = async { runCatching { inferenceEngine.generateOnce("distil", systemPrompt = PROMPT_DISTILL) } }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        assertTrue(withTimeout(3_000) { distillation.await() }.isFailure)

        withTimeout(3_000) { inferenceEngine.updateSystemPrompt(SYSTEM_PROMPT_A) }
        val first = async { inferenceEngine.generate("first message in the new chat").toList() }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        withTimeout(3_000) { first.await() }

        assertEquals(SYSTEM_PROMPT_A, createdPrompts.last())
        assertFalse(createdPrompts.last() == PROMPT_DISTILL)
    }

    @Test
    fun `one-shot cancelled after its send restores the chat prompt before the next send`() = runBlocking {
        stubCreateConversation()

        val distillation = async(Dispatchers.Default) {
            runCatching { inferenceEngine.generateOnce("distil", systemPrompt = PROMPT_DISTILL) }
        }
        withTimeout(3_000) { callbacks.receive() }
        withTimeout(3_000) { distillation.cancelAndJoin() }

        val next = async { inferenceEngine.generate("next send").toList() }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        withTimeout(3_000) { next.await() }

        assertEquals(SYSTEM_PROMPT_A, createdPrompts.last())
        assertFalse(createdPrompts.drop(1).contains(PROMPT_DISTILL))
    }

    @Test
    fun `send after a one-shot left its prompt installed rebuilds with the chat prompt`() = runBlocking {
        stubCreateConversation()
        // State a cancelled restore leaves behind: the distillation prompt is installed, the chat prompt is requested.
        setPrivateField(inferenceEngine, "installedConfig", config.copy(systemPrompt = PROMPT_DISTILL))

        withTimeout(3_000) { inferenceEngine.updateSystemPrompt(SYSTEM_PROMPT_A) }

        assertEquals(listOf(SYSTEM_PROMPT_A), createdPrompts)
    }

    @Test
    fun `generate after a one-shot left its prompt installed rebuilds with the chat prompt`() = runBlocking {
        stubCreateConversation()
        setPrivateField(inferenceEngine, "installedConfig", config.copy(systemPrompt = PROMPT_DISTILL))

        val reply = async { inferenceEngine.generate("send after a cancelled restore").toList() }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        withTimeout(3_000) { reply.await() }

        assertEquals(listOf(SYSTEM_PROMPT_A), createdPrompts)
    }

    @Test
    fun `back-to-back chat sends and a title one-shot in between cause no rebuild`() = runBlocking {
        stubCreateConversation()

        val first = async { inferenceEngine.generate("first").toList() }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        withTimeout(3_000) { first.await() }

        val title = async { inferenceEngine.generateOnce("generate a title") }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        withTimeout(3_000) { title.await() }

        val second = async { inferenceEngine.generate("second").toList() }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        withTimeout(3_000) { second.await() }

        assertEquals(emptyList<String?>(), createdPrompts)
        verify(exactly = 0) { engineFake.createConversation(any()) }
    }

    @Test
    fun `one-shot generation that ends after a chat turn read the epoch advances the epoch`() = runBlocking {
        // N3 (#1703): a one-shot generation writes into the shared conversation. A chat turn that reads the epoch while
        // the one-shot waits for the mutex must see a later epoch once that generation has ended.
        val first = async { inferenceEngine.generateOnce("first prompt") }
        val firstCallback = withTimeout(3_000) { callbacks.receive() }
        // The engine's own "mutex busy" log line signals that the second one-shot is queued (#2490).
        val busy = CompletableDeferred<Unit>()
        every { Log.d(any<String>(), "generateOnce: mutex busy, retry 1/20") } answers { busy.complete(Unit); 0 }
        val second = async(Dispatchers.Default) { inferenceEngine.generateOnce("second prompt") }
        withTimeout(3_000) { busy.await() }
        val recordedByChat = inferenceEngine.conversationEpoch.value

        firstCallback.onDone()
        withTimeout(3_000) { callbacks.receive() }.onDone()
        withTimeout(3_000) { first.await() }
        withTimeout(3_000) { second.await() }

        assertTrue(inferenceEngine.conversationEpoch.value > recordedByChat)
    }

    @Test
    fun `a memory-pressure release refused during a multi-call job runs once when the job ends`() = runBlocking {
        setReady()
        val released = CompletableDeferred<Unit>()
        every { Log.i(any<String>(), "Engine released due to memory pressure") } answers { released.complete(Unit); 0 }

        inferenceEngine.beginEngineHold()
        inferenceEngine.releaseForMemoryPressure()
        assertTrue(inferenceEngine.isReady.value) // refused while held: still loaded

        inferenceEngine.endEngineHold()
        withTimeout(3_000) { released.await() }
        assertFalse(inferenceEngine.isReady.value) // the deferred release ran when the last hold ended
    }

    @Test
    fun `a hold that refused no release does not release the engine at its end`() = runBlocking {
        setReady()

        inferenceEngine.beginEngineHold()
        inferenceEngine.endEngineHold()

        assertTrue(inferenceEngine.isReady.value)
        assertFalse(inferenceEngine.isHeld.value)
    }

    @Test
    fun `memory-pressure release advances the conversation epoch`() = runBlocking {
        setReady()
        val before = inferenceEngine.conversationEpoch.value

        val released = CompletableDeferred<Unit>()
        every { Log.i(any<String>(), "Engine released due to memory pressure") } answers { released.complete(Unit); 0 }
        inferenceEngine.releaseForMemoryPressure()
        // The release runs on a detached coroutine whose last statement is this log call. Wait for it so
        // it cannot run after tearDown unmocks android.util.Log and leak into the next test class.
        withTimeout(3_000) { released.await() }

        assertTrue(inferenceEngine.conversationEpoch.value > before)
    }

    @Test
    fun `a load that gets in before the teardown keeps its engine`() = runBlocking {
        // #3264: the user comes back at the moment of the background release. The load that starts then owns the engine.
        setReady()
        val ready = inferenceEngine.javaClass.getDeclaredField("_isReady").apply { isAccessible = true }
            .get(inferenceEngine) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>
        val initMutex = inferenceEngine.javaClass.getDeclaredField("initializationMutex").apply { isAccessible = true }
            .get(inferenceEngine) as kotlinx.coroutines.sync.Mutex

        initMutex.lock() // the load is running
        inferenceEngine.releaseForMemoryPressure()
        withContext(LlmDispatcher) { } // the teardown has started and waits for the load
        verify(exactly = 0) { engineFake.close() }
        ready.value = true // the load finished with a new engine
        initMutex.unlock()
        withContext(LlmDispatcher) { }
        withContext(LlmDispatcher) { }

        verify(exactly = 0) { engineFake.close() }
        assertTrue(inferenceEngine.isReady.value)
    }

    @Test
    fun `a release that read ready before another caller flipped it does not tear down again (#2674 LOW-4)`() = runBlocking {
        setReady()
        @Suppress("UNCHECKED_CAST")
        val field = inferenceEngine.javaClass.getDeclaredField("_isReady").apply { isAccessible = true }
        val real = field.get(inferenceEngine) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>
        // The first ready-read pauses until another caller has claimed the release, so the two calls interleave
        // exactly as the LOW_POWER timer and onTrimMemory can. The other caller only flips the flag: it does not
        // tear down, so no teardown is left running after the test.
        val firstReadPaused = java.util.concurrent.CountDownLatch(1)
        val otherClaimed = java.util.concurrent.CountDownLatch(1)
        val pausing = object : kotlinx.coroutines.flow.MutableStateFlow<Boolean> by real {
            private val reads = java.util.concurrent.atomic.AtomicInteger(0)
            override var value: Boolean
                get() {
                    val seen = real.value
                    if (reads.incrementAndGet() == 1) {
                        firstReadPaused.countDown()
                        otherClaimed.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    }
                    return seen
                }
                set(v) { real.value = v }
        }
        field.set(inferenceEngine, pausing)
        val before = inferenceEngine.conversationEpoch.value

        val paused = async(Dispatchers.Default) { inferenceEngine.releaseForMemoryPressure() }
        withContext(Dispatchers.Default) { firstReadPaused.await(5, java.util.concurrent.TimeUnit.SECONDS) }
        real.value = false // the other caller has claimed the flag
        otherClaimed.countDown()
        paused.await()

        assertEquals(before, inferenceEngine.conversationEpoch.value, "the paused caller must not tear down again")
    }

    @Test
    fun `send queued behind a one-shot runs on the chat prompt, never the one-shot prompt (M1 and M2)`() = runBlocking {
        stubCreateConversation()

        val distillation = async { inferenceEngine.generateOnce("distil", systemPrompt = PROMPT_DISTILL) }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        // Queued while the one-shot holds the mutex: it must wait for the restore, not run on the swapped conversation.
        val queued = async { inferenceEngine.generate("queued chat send").toList() }
        withTimeout(3_000) { distillation.await() }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        withTimeout(3_000) { queued.await() }

        assertEquals(SYSTEM_PROMPT_A, createdPrompts.last())
        assertFalse(createdPrompts.indexOf(PROMPT_DISTILL) > createdPrompts.lastIndexOf(SYSTEM_PROMPT_A))
    }

    @Test
    fun `chat prompt changed during a one-shot is what the restore installs, not the stale snapshot (M3)`() = runBlocking {
        stubCreateConversation()

        val distillation = async { inferenceEngine.generateOnce("distil", systemPrompt = PROMPT_DISTILL) }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        // The chat resets its prompt while the one-shot is in flight.
        val update = async { inferenceEngine.updateSystemPrompt(SYSTEM_PROMPT_B) }
        withTimeout(3_000) { distillation.await() }
        withTimeout(3_000) { update.await() }

        assertEquals(SYSTEM_PROMPT_B, createdPrompts.last())
        assertFalse(createdPrompts.last() == SYSTEM_PROMPT_A)
    }

    @Test
    fun `silent native cancel still closes the conversation and frees the mutex`() = runBlocking {
        // cancelProcess is a no-op here: no terminal callback ever arrives, so the bounded settle must expire (#2418).
        // A short bound, so the test does not wait the real 5 s (#2490).
        inferenceEngine.nativeSettleTimeoutOverrideMs = 50L
        val silent = mockk<Conversation>(relaxed = true)
        every {
            silent.sendMessageAsync(any<com.google.ai.edge.litertlm.Contents>(), any<MessageCallback>(), any<Map<String, Any>>())
        } answers {
            callbacks.trySend(secondArg<MessageCallback>()).getOrThrow()
        }
        every { engineFake.createConversation(any()) } returns silent

        val distillation = async(Dispatchers.Default) {
            runCatching { inferenceEngine.generateOnce("distil", systemPrompt = PROMPT_DISTILL) }
        }
        withTimeout(3_000) { callbacks.receive() }
        withTimeout(3_000) { distillation.cancelAndJoin() }

        verify { silent.close() }
        // The mutex was released after the bound: a later send on a fresh conversation still runs.
        every { engineFake.createConversation(any()) } answers { fakeConversation() }
        val next = async { inferenceEngine.generate("next send").toList() }
        withTimeout(3_000) { callbacks.receive() }.onDone()
        withTimeout(3_000) { next.await() }
        // Last statement must be Unit: a List result makes JUnit skip the method silently.
        verify(atLeast = 2) { engineFake.createConversation(any()) }
    }

    @Test
    fun `cancelled one-shot stops native decode before its conversation is closed`() = runBlocking {
        val conversation = fakeConversation()
        every { engineFake.createConversation(any()) } returns conversation

        val distillation = async(Dispatchers.Default) {
            runCatching { inferenceEngine.generateOnce("distil", systemPrompt = PROMPT_DISTILL) }
        }
        withTimeout(3_000) { callbacks.receive() }
        withTimeout(3_000) { distillation.cancelAndJoin() }

        verifyOrder {
            conversation.cancelProcess()
            conversation.close()
        }
    }

    /** Every native conversation created in the test records its system prompt, so tests assert what was installed. */
    private fun stubCreateConversation(failOnCall: Int? = null) {
        var calls = 0
        every { engineFake.createConversation(any()) } answers {
            calls++
            createdPrompts += systemPromptOf(firstArg())
            createdHistories += firstArg<ConversationConfig>().initialMessages.map { it.toString() }
            if (calls == failOnCall) throw IllegalStateException("GPU OOM on restore")
            fakeConversation()
        }
    }

    /**
     * Native conversation fake. [cancelProcess] reports the terminal callback, as LiteRT-LM does for a cancelled
     * task, so a cancelled one-shot can settle (#2418).
     */
    private fun fakeConversation(): Conversation {
        var lastCallback: MessageCallback? = null
        return mockk(relaxed = true) {
            every {
                sendMessageAsync(any<com.google.ai.edge.litertlm.Contents>(), any<MessageCallback>(), any<Map<String, Any>>())
            } answers {
                lastCallback = secondArg<MessageCallback>()
                callbacks.trySend(lastCallback!!).getOrThrow()
            }
            every { cancelProcess() } answers {
                lastCallback?.onError(kotlinx.coroutines.CancellationException("cancelled"))
            }
        }
    }

    /** The chat prompt text, without the thinking-channel instruction that thinking mode appends. */
    private fun systemPromptOf(config: ConversationConfig): String? =
        config.systemInstruction?.contents?.filterIsInstance<Content.Text>()
            ?.joinToString("") { it.text }
            ?.substringBefore("\n\nIMPORTANT:")

    private fun setReady() {
        @Suppress("UNCHECKED_CAST")
        val ready = inferenceEngine.javaClass.getDeclaredField("_isReady").apply { isAccessible = true }
            .get(inferenceEngine) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>
        ready.value = true
    }

    private fun setPrivateField(target: Any, fieldName: String, value: Any?) {
        target.javaClass.getDeclaredField(fieldName).apply {
            isAccessible = true
            set(target, value)
        }
    }

    private companion object {
        const val SYSTEM_PROMPT_A = "system prompt A"
        const val PROMPT_DISTILL = "episodic distillation prompt"
        const val SYSTEM_PROMPT_B = "system prompt B"
    }
}
