package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.skills.QuickIntentRouter
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2864 at the ViewModel: a no-tool reply that claims a data change the user asked for is stored as the honest offer,
 * and an ordinary reply with the same wording is stored unchanged.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelUnexecutedClaimTest : ChatViewModelTestFixture() {

    private fun routerThatFallsThrough(): QuickIntentRouter = mockk(relaxed = true) {
        every { route(any()) } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }
    }

    private fun modelReplies(reply: String) {
        coEvery { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token(reply),
            GenerationResult.Complete(durationMs = 0),
        )
    }

    @Test
    fun `a model-only claim of a forget is stored as the honest offer`() = runTest(dispatcher) {
        val userTurn = "Please forget my test pet's name."
        modelReplies("I've forgotten your test pet's name.")
        val viewModel = createViewModel(routerThatFallsThrough())
        advanceUntilIdle()

        viewModel.onInputChanged(userTurn)
        viewModel.sendMessage()
        advanceUntilIdle()

        val honest = UnexecutedDataChange.FORGET.honestReply
        coVerify {
            conversationRepository.addMessage(any(), eq("assistant"), eq(honest), any(), any(), any())
        }
        coVerify(exactly = 0) {
            conversationRepository.addMessage(any(), eq("assistant"), eq("I've forgotten your test pet's name."), any(), any(), any())
        }
    }

    @Test
    fun `an ordinary reply with the same wording is stored unchanged when the user asked for no change`() = runTest(dispatcher) {
        val userTurn = "Can you help me tidy this up?"
        val reply = "I've removed the extra spaces and cleaned it up."
        modelReplies(reply)
        val viewModel = createViewModel(routerThatFallsThrough())
        advanceUntilIdle()

        viewModel.onInputChanged(userTurn)
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify {
            conversationRepository.addMessage(any(), eq("assistant"), eq(reply), any(), any(), any())
        }
    }

    @Test
    fun `a yes to an honest offer that is answered with a claim is stored as the honest offer`() = runTest(dispatcher) {
        coEvery { inferenceEngine.generate(any()) } returnsMany listOf(
            flowOf(GenerationResult.Token("I've forgotten your test pet's name."), GenerationResult.Complete(durationMs = 0)),
            flowOf(GenerationResult.Token("Done, I've forgotten it."), GenerationResult.Complete(durationMs = 0)),
        )
        val viewModel = createViewModel(routerThatFallsThrough())
        advanceUntilIdle()

        viewModel.onInputChanged("Please forget my test pet's name.")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("yes please")
        viewModel.sendMessage()
        advanceUntilIdle()

        val honest = UnexecutedDataChange.FORGET.honestReply
        coVerify(exactly = 2) {
            conversationRepository.addMessage(any(), eq("assistant"), eq(honest), any(), any(), any())
        }
        coVerify(exactly = 0) {
            conversationRepository.addMessage(any(), eq("assistant"), eq("Done, I've forgotten it."), any(), any(), any())
        }
    }

    @Test
    fun `a refused model save is shown as the refusal, and the tools know which chat it is`() = runTest(dispatcher) {
        val refusal = "I haven't saved that, because it doesn't match what you've said in this chat."
        val claim = "Lovely, I've saved that your sister sleeps on the sofa."
        coEvery { inferenceEngine.generate(any()) } returns flow {
            // #2452: the chat is set before the model can call a tool.
            verify { kernelAIToolSet.setTurnConversation("conv-existing") }
            every { kernelAIToolSet.wasToolCalled() } returns true
            every { kernelAIToolSet.terminalToolName() } returns "save_memory"
            every { kernelAIToolSet.terminalToolRequest() } returns "{}"
            every { kernelAIToolSet.terminalToolPresentation() } returns null
            every { kernelAIToolSet.terminalToolFailed() } returns true
            every { kernelAIToolSet.terminalToolResult() } returns refusal
            emit(GenerationResult.Token(claim))
            emit(GenerationResult.Complete(durationMs = 0))
        }
        val viewModel = createViewModel(routerThatFallsThrough())
        advanceUntilIdle()

        viewModel.onInputChanged("My cat is odd, she sleeps on the sofa")
        viewModel.sendMessage()
        advanceUntilIdle()

        val shown = viewModel.getConversationAsText()
        assertTrue(shown.contains(refusal), shown)
        assertFalse(shown.contains("I've saved"), shown)
    }
}
