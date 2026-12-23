package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import io.mockk.coEvery
import io.mockk.every
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2880: which turns store a native token count, and that a replay is costed from it. */
class ChatViewModelReplayTokensTest : ChatViewModelTestFixture() {

    private val epoch = MutableStateFlow(0L)
    private val saved = mutableListOf<Pair<String, Int>>()
    private val replyIds = mutableListOf<String>()
    private val replays = mutableListOf<String>()

    /** 240 characters: 137 tokens at the conservative cost, about 52 real ones. */
    private val reply = "It was a quiet day by the sea. ".repeat(8).take(240)

    /** Answers each turn with [reply]. The native count after turn n is the nth of [nativeCounts]. */
    private fun start(vararg nativeCounts: Int?): ChatViewModel {
        val counts = nativeCounts.iterator()
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.activeBackend } returns MutableStateFlow(BackendType.GPU)
        every { inferenceEngine.conversationEpoch } returns epoch
        every { kernelAIToolSet.terminalToolName() } returns null
        // A titled chat, so no title generation rebuilds the native conversation between turns.
        coEvery { conversationRepository.getConversation(any()) } returns
            ConversationEntity(id = "conv-existing", title = "Seaside", createdAt = 1L, updatedAt = 1L)
        every { inferenceEngine.generate(any()) } answers {
            flowOf(GenerationResult.Token(reply), GenerationResult.Complete(durationMs = 1L, contextTokenCount = counts.next()))
        }
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } answers {
            if (secondArg<String>() == "assistant") replyIds += arg<String>(5)
            arg<String>(5)
        }
        coEvery { conversationRepository.saveExchangeTokens(any(), any()) } answers { saved += firstArg<String>() to secondArg<Int>() }
        coEvery { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) } returns ""
        every { Log.i(any<String>(), any<String>()) } answers {
            secondArg<String>().takeIf { it.startsWith("history_replay_selection") }?.let { replays += it }
            0
        }
        return createViewModel()
    }

    private fun TestScope.ask(vm: ChatViewModel, text: String) {
        vm.onInputChanged(text)
        vm.sendMessage()
        advanceUntilIdle()
    }

    @Test
    fun `a plain turn stores its growth on its reply, and the first turn stores nothing`() = runTest(dispatcher) {
        val vm = start(2600, 2760)
        advanceUntilIdle()
        ask(vm, "Tell me about the sea")
        assertEquals(emptyList<Pair<String, Int>>(), saved)
        ask(vm, "Tell me about the hills")

        val (id, tokens) = saved.single()
        assertEquals(replyIds.last(), id)
        assertTrue(tokens in 50..150, "stored $tokens for about 57 tokens of text in a growth of 160")
    }

    @Test
    fun `missing, zero and negative growth store nothing`() = runTest(dispatcher) {
        val vm = start(2600, 2600, 1900, null, 2700, 2860)
        advanceUntilIdle()
        for (topic in listOf("sea", "hills", "river", "forest", "beach")) ask(vm, "Tell me about the $topic")
        assertEquals(5, replyIds.size)
        assertEquals(emptyList<Pair<String, Int>>(), saved)
        ask(vm, "Tell me about the lake")
        assertEquals(listOf(replyIds.last()), saved.map { it.first })
    }

    @Test
    fun `growth across a rebuilt native conversation stores nothing`() = runTest(dispatcher) {
        val vm = start(2600, 2760)
        advanceUntilIdle()
        ask(vm, "Tell me about the sea")
        epoch.value++
        ask(vm, "Tell me about the hills")
        assertEquals(emptyList<Pair<String, Int>>(), saved)
    }

    @Test
    fun `a turn that called a tool stores nothing`() = runTest(dispatcher) {
        val vm = start(2600, 2760, 2920)
        advanceUntilIdle()
        ask(vm, "Tell me about the sea")
        every { kernelAIToolSet.wasToolCalled() } returns true
        ask(vm, "Tell me about the hills")
        assertEquals(emptyList<Pair<String, Int>>(), saved)
        every { kernelAIToolSet.wasToolCalled() } returns false
        ask(vm, "Tell me about the river")
        assertEquals(listOf(replyIds.last()), saved.map { it.first })
    }

    @Test
    fun `a turn with a refused save stores nothing`() = runTest(dispatcher) {
        val vm = start(2600, 2760)
        advanceUntilIdle()
        ask(vm, "Tell me about the sea")
        every { kernelAIToolSet.saveFailedInTurn() } returns true
        ask(vm, "Tell me about the hills")
        assertEquals(emptyList<Pair<String, Int>>(), saved)
    }

    @Test
    fun `a turn with a refused save does not measure the tool declarations`() = runTest(dispatcher) {
        fun measured(vm: ChatViewModel) =
            ChatViewModel::class.java.getDeclaredField("measuredToolDeclarationTokenEstimate").apply { isAccessible = true }.get(vm)
        for (refused in listOf(false, true)) {
            val vm = start()
            every { inferenceEngine.generate(any()) } returns
                flowOf(GenerationResult.Token(reply), GenerationResult.Complete(durationMs = 1L, prefillTokenCount = 50_000))
            every { kernelAIToolSet.saveFailedInTurn() } returns refused
            advanceUntilIdle()
            ask(vm, "Tell me about the sea")
            assertEquals(refused, measured(vm) == null, "refused=$refused measured=${measured(vm)}")
        }
    }

    @Test
    fun `a restored chat is replayed at its stored counts`() = runTest(dispatcher) {
        fun history(tokens: Int?) = List(20) { i ->
            MessageEntity(
                id = "m-$i",
                conversationId = "conv-existing",
                role = if (i % 2 == 0) "user" else "assistant",
                content = "short message $i",
                thinkingText = null,
                timestamp = i.toLong(),
                exchangeTokens = tokens.takeIf { i % 2 == 1 },
            )
        }
        coEvery { conversationRepository.getMessagesOnce("conv-existing") } returns history(tokens = 100_000)
        val counted = start(2600)
        advanceUntilIdle()
        ask(counted, "Tell me about the sea")
        assertTrue(replays.single().contains("kept=1 dropped=9"), replays.toString())

        replays.clear()
        coEvery { conversationRepository.getMessagesOnce("conv-existing") } returns history(tokens = null)
        val uncounted = start(2600)
        advanceUntilIdle()
        ask(uncounted, "Tell me about the sea")
        assertTrue(replays.single().contains("kept=10 dropped=0"), replays.toString())
    }
}
