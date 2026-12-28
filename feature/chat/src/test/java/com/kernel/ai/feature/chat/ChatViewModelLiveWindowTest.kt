package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.entity.ModelSettingsEntity
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.just
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2875 (B2, B3): the same-chat history search must leave out exactly the messages the native conversation still
 * holds. Each test reads the `excludeMessageIds` that the ViewModel passes to RAG.
 */
class ChatViewModelLiveWindowTest : ChatViewModelTestFixture() {

    private fun answerWith(text: String) {
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.activeBackend } returns MutableStateFlow(BackendType.GPU)
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token(text), GenerationResult.Complete(durationMs = 1L))
    }

    /** A restored chat: [count] alternating messages of [chars] characters each, oldest first. */
    private fun restoredHistory(count: Int, chars: Int): List<MessageEntity> = List(count) { i ->
        MessageEntity(
            id = "m-$i",
            conversationId = "conv-existing",
            role = if (i % 2 == 0) "user" else "assistant",
            content = "history $i ".repeat(chars / 10).take(chars),
            thinkingText = null,
            timestamp = i.toLong(),
        )
    }

    @Test
    fun `a reply saved under its own id is left out of the next turn's history search (B2)`() = runTest(dispatcher) {
        answerWith("First reply.")
        var saved = 0
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } answers {
            "saved-${saved++}"
        }
        val indexed = mutableListOf<String>()
        coEvery { ragRepository.indexMessage(capture(indexed), any(), any()) } just Runs
        val excluded = mutableListOf<Set<String>>()
        coEvery {
            ragRepository.getRelevantContext(any(), any(), any(), capture(excluded), any())
        } returns ""

        val vm = createViewModel()
        advanceUntilIdle()
        vm.onInputChanged("First question")
        vm.sendMessage()
        advanceUntilIdle()
        val indexedAfterTurnOne = indexed.toSet()
        assertTrue(indexedAfterTurnOne.isNotEmpty(), "turn one should index its messages")

        vm.onInputChanged("Second question")
        vm.sendMessage()
        advanceUntilIdle()

        assertTrue(excluded.isNotEmpty(), "turn two should search history")
        assertTrue(
            excluded.last().containsAll(indexedAfterTurnOne),
            "ids indexed in turn one must be live on turn two: indexed=$indexedAfterTurnOne excluded=${excluded.last()}",
        )
    }

    @Test
    fun `a reply is checked against the forgets that ran while it was written, before it is indexed (#3050)`() = runTest(dispatcher) {
        answerWith("Biscuit will love that.")
        coEvery { conversationRepository.addMessage(any(), "assistant", any(), any(), any(), any()) } returns "reply-1"
        var forgets = 4L
        coEvery { conversationRepository.forgetCount() } answers { forgets }
        every { inferenceEngine.generate(any()) } answers {
            // Another screen forgets while the model writes.
            forgets = 5L
            flowOf(GenerationResult.Token("Biscuit will love that."), GenerationResult.Complete(durationMs = 1L))
        }

        val vm = createViewModel()
        advanceUntilIdle()
        vm.onInputChanged("What can I bake for the dog?")
        vm.sendMessage()
        advanceUntilIdle()

        coVerifyOrder {
            conversationRepository.addMessage(any(), "assistant", any(), any(), any(), any())
            conversationRepository.markIfForgotSince("reply-1", 4L)
            ragRepository.indexMessage("reply-1", any(), any())
        }
    }

    @Test
    fun `the first turn of a restored long chat searches only the turns it did not replay (B3)`() = runTest(dispatcher) {
        answerWith("Noted.")
        coEvery { conversationRepository.getMessagesOnce("conv-existing") } returns restoredHistory(40, chars = 1500)
        val excluded = mutableListOf<Set<String>>()
        coEvery {
            ragRepository.getRelevantContext(any(), any(), any(), capture(excluded), any())
        } returns ""

        val vm = createViewModel()
        advanceUntilIdle()
        vm.onInputChanged("What is next?")
        vm.sendMessage()
        advanceUntilIdle()

        assertTrue(excluded.isNotEmpty(), "the first turn should search history")
        assertTrue(
            "m-39" in excluded.first(),
            "the newest history turn is replayed, so it is live: ${excluded.first().sorted()}",
        )
        assertFalse(
            "m-0" in excluded.first(),
            "the oldest turn was dropped by the replay, so the search may return it: ${excluded.first().sorted()}",
        )
    }

    @Test
    fun `a proactive reset turn searches the turns the reset dropped (B3)`() = runTest(dispatcher) {
        answerWith("Noted.")
        coEvery { conversationRepository.getMessagesOnce("conv-existing") } returns restoredHistory(40, chars = 1500)
        val excluded = mutableListOf<Set<String>>()
        coEvery {
            ragRepository.getRelevantContext(any(), any(), any(), capture(excluded), any())
        } returns ""

        val vm = createViewModel()
        advanceUntilIdle()
        // Turn one replays the newest turns that fit. The oldest of those is live until the next reset.
        vm.onInputChanged("Short question")
        vm.sendMessage()
        advanceUntilIdle()
        val oldestLive = excluded.first().filter { it.startsWith("m-") }
            .minByOrNull { it.removePrefix("m-").toInt() }
        assertTrue(oldestLive != null, "turn one should replay history: ${excluded.first().sorted()}")

        // A message this large projects past the reset trigger, so this turn rebuilds and drops the old turns.
        vm.onInputChanged("Long question ".repeat(40_000))
        vm.sendMessage()
        advanceUntilIdle()

        assertTrue(excluded.size >= 2, "turn two should search history")
        assertFalse(
            oldestLive in excluded.last(),
            "the reset dropped $oldestLive, so this turn may return it: calls=${excluded.map { it.size }} ${excluded.last().sorted()}",
        )
    }

    @Test
    fun `a failed settings change keeps the live window of the chat it did not replace (F4)`() = runTest(dispatcher) {
        answerWith("Noted.")
        coEvery { conversationRepository.getMessagesOnce("conv-existing") } returns restoredHistory(40, chars = 1500)
        val excluded = mutableListOf<Set<String>>()
        coEvery {
            ragRepository.getRelevantContext(any(), any(), any(), capture(excluded), any())
        } returns ""
        every { downloadManager.getModelPath(any()) } returns null

        val vm = createViewModel()
        advanceUntilIdle()
        vm.onInputChanged("Short question")
        vm.sendMessage()
        advanceUntilIdle()
        assertFalse("m-0" in excluded.first(), "turn one should drop the oldest turn: ${excluded.first().sorted()}")

        // The model file is missing, so the settings change fails before it recreates the chat.
        vm.applyModelSettingsAndStartNewChat(
            ModelSettingsEntity(
                modelId = "gemma_4_e4b",
                contextWindowSize = 4096,
                temperature = 0.7f,
                topP = 0.9f,
                topK = 64,
                showThinkingProcess = false,
                speculativeDecodingEnabled = false,
                updatedAt = 1L,
            ),
        )
        advanceUntilIdle()

        vm.onInputChanged("Another question")
        vm.sendMessage()
        advanceUntilIdle()
        assertFalse(
            "m-0" in excluded.last(),
            "a failed settings change must not make dropped turns live: ${excluded.last().sorted()}",
        )
    }
}
