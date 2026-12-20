package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.skills.QuickIntentRouter
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * #2864 at the ViewModel: a no-tool reply that claims a data change the user asked for is stored as the honest offer,
 * and an ordinary reply with the same wording is stored unchanged.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelUnexecutedClaimTest : ChatViewModelTestFixture() {

    private fun routerThatFallsThrough(userTurn: String): QuickIntentRouter = mockk(relaxed = true) {
        every { route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(input = userTurn)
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
        val viewModel = createViewModel(routerThatFallsThrough(userTurn))
        advanceUntilIdle()

        viewModel.onInputChanged(userTurn)
        viewModel.sendMessage()
        advanceUntilIdle()

        val honest = UnexecutedDataChange.FORGET.honestReply
        coVerify {
            conversationRepository.addMessage(any(), eq("assistant"), eq(honest), any(), any())
        }
        coVerify(exactly = 0) {
            conversationRepository.addMessage(any(), eq("assistant"), eq("I've forgotten your test pet's name."), any(), any())
        }
    }

    @Test
    fun `an ordinary reply with the same wording is stored unchanged when the user asked for no change`() = runTest(dispatcher) {
        val userTurn = "Can you help me tidy this up?"
        val reply = "I've removed the extra spaces and cleaned it up."
        modelReplies(reply)
        val viewModel = createViewModel(routerThatFallsThrough(userTurn))
        advanceUntilIdle()

        viewModel.onInputChanged(userTurn)
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify {
            conversationRepository.addMessage(any(), eq("assistant"), eq(reply), any(), any())
        }
    }
}
