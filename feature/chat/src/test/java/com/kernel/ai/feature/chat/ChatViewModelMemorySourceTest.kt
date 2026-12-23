package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #1828: every save path in chat names the stored user message that states the fact. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelMemorySourceTest : ChatViewModelTestFixture() {

    private val userIds = mutableListOf<String>()
    private val saves = mutableListOf<SkillCall>()

    @BeforeEach
    fun recordSaves() {
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Nice."), GenerationResult.Complete(durationMs = 1L))
        every { kernelAIToolSet.terminalToolName() } returns null
        coEvery { conversationRepository.addUserMessageMarkingPending(any(), any(), any(), any()) } answers {
            userIds += secondArg<String>()
            secondArg<String>()
        }
        coEvery { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) } returns ""
        val save = mockk<Skill>(relaxed = true) {
            every { name } returns "save_memory"
            coEvery { execute(capture(saves)) } returns SkillResult.Success("Saved.")
        }
        every { skillRegistry.get("save_memory") } returns save
    }

    private fun TestScope.say(vm: ChatViewModel, text: String) {
        vm.onInputChanged(text)
        vm.sendMessage()
        advanceUntilIdle()
    }

    @Test
    fun `a save the router runs names its own message`() = runTest(dispatcher) {
        val vm = createViewModel(realRouter)
        advanceUntilIdle()

        say(vm, "Remember that my locker number is 14B")

        assertEquals(listOf(listOf(userIds.single())), saves.map { it.sourceMessageIds })
    }

    @Test
    fun `remember that names the message before it`() = runTest(dispatcher) {
        val fallThrough = mockk<QuickIntentRouter>(relaxed = true) {
            every { route(any()) } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }
        }
        val vm = createViewModel(fallThrough)
        advanceUntilIdle()

        say(vm, "I love beekeeping")
        say(vm, "Remember that")

        assertEquals(2, userIds.size)
        assertEquals(listOf(listOf(userIds.first())), saves.map { it.sourceMessageIds })
    }

    @Test
    fun `a model turn names its message and the one before it to the tools`() = runTest(dispatcher) {
        val fallThrough = mockk<QuickIntentRouter>(relaxed = true) {
            every { route(any()) } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }
        }
        val vm = createViewModel(fallThrough)
        advanceUntilIdle()

        say(vm, "Tell me about the sea")
        say(vm, "And the lakes")

        verify { kernelAIToolSet.setTurnSourceMessages(listOf(userIds[0])) }
        verify { kernelAIToolSet.setTurnSourceMessages(userIds.toList()) }
    }
}
