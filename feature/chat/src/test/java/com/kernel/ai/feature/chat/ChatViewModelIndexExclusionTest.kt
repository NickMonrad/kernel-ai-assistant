package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.skills.QuickIntentRouter
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #2988: chat stores which messages it leaves out of the semantic index, and leaves the rest undecided. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelIndexExclusionTest : ChatViewModelTestFixture() {

    private val userIds = mutableListOf<String>()
    private val replyIds = mutableListOf<String>()
    private val leftOut = mutableListOf<String>()
    private val indexed = mutableListOf<String>()

    private val fallThrough: QuickIntentRouter = mockk(relaxed = true) {
        every { route(any()) } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }
    }

    @BeforeEach
    fun recordWrites() {
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { kernelAIToolSet.terminalToolName() } returns null
        coEvery { conversationRepository.addUserMessageMarkingPending(any(), any(), any(), any()) } answers {
            userIds += secondArg<String>()
            secondArg<String>()
        }
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } answers {
            replyIds += arg<String>(5)
            arg<String>(5)
        }
        coEvery { conversationRepository.excludeFromIndex(any()) } answers { leftOut += firstArg<List<String>>() }
        coEvery { ragRepository.indexMessage(any(), any(), any()) } answers { indexed += firstArg<String>() }
        coEvery { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) } returns ""
    }

    private fun TestScope.ask(text: String, router: QuickIntentRouter = realRouter): ChatViewModel {
        val vm = createViewModel(router)
        advanceUntilIdle()
        vm.onInputChanged(text)
        vm.sendMessage()
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `a weather question and its answer are left out`() = runTest(dispatcher) {
        ask("what's the weather")

        assertEquals((userIds + replyIds).toSet(), leftOut.toSet())
        assertEquals(1, replyIds.size)
        assertTrue(indexed.isEmpty())
    }

    @Test
    fun `an ordinary exchange is indexed and nothing is left out`() = runTest(dispatcher) {
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("The sea is calm today."), GenerationResult.Complete(durationMs = 1L))

        ask("Tell me about the sea", fallThrough)

        assertEquals((userIds + replyIds).toSet(), indexed.toSet())
        assertEquals(emptyList<String>(), leftOut)
    }

    @Test
    fun `an exchange whose reply was replaced is left out whole`() = runTest(dispatcher) {
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("I've forgotten your test pet's name."), GenerationResult.Complete(durationMs = 1L))

        ask("Please forget my test pet's name.", fallThrough)

        assertTrue(indexed.isEmpty())
        assertEquals((userIds + replyIds).toSet(), leftOut.toSet())
    }

    @Test
    fun `a failed turn leaves out its error text but not the user's words`() = runTest(dispatcher) {
        every { inferenceEngine.generate(any()) } returns flow { throw IllegalStateException("engine failed") }

        ask("My sister lives by the sea", fallThrough)

        assertEquals(1, replyIds.size)
        assertEquals(replyIds, leftOut)
    }

    @Test
    fun `a stopped turn leaves nothing out`() = runTest(dispatcher) {
        val stopped = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("The sea is"))
            stopped.await()
        }
        every { inferenceEngine.cancelGeneration() } answers { stopped.complete(Unit) }

        val vm = ask("Tell me about the sea", fallThrough)
        vm.cancelGeneration()
        advanceUntilIdle()

        assertEquals(1, userIds.size)
        assertEquals(emptyList<String>(), leftOut)
    }

    @Test
    fun `an exclusion that cannot be stored does not fail the turn`() = runTest(dispatcher) {
        coEvery { conversationRepository.excludeFromIndex(any()) } throws IllegalStateException("disk full")

        val vm = ask("what's the weather")

        assertTrue(vm.getConversationAsText().contains("partly cloudy"), vm.getConversationAsText())
    }
}
