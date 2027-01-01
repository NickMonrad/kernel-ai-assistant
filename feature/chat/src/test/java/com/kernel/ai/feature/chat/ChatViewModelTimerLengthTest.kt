package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.slot.SlotFillerManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.spyk
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3347: a text set_timer call runs for the length of the user's message, and the reply is the app's own confirmation. */
class ChatViewModelTimerLengthTest : ChatViewModelTestFixture() {

    override val kernelAIToolSet: KernelAIToolSet = spyk(KernelAIToolSet { skillRegistry })
    override val slotFillerManager = SlotFillerManager(IntentContractRegistry())
    private val realExecutor by lazy { SkillExecutor(skillRegistry) }

    private val ran = mutableListOf<Map<String, String>>()
    private val shown = mutableListOf<String>()
    private var modelAnswer = "Sure."

    private val recorder = object : Skill {
        override val name = "run_intent"
        override val description = name
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult {
            ran += call.arguments
            return SkillResult.Success("Timer set for 17 minutes.")
        }
    }

    @BeforeEach
    override fun setUp() {
        super.setUp()
        LockedActionGate.install(locked = { false }, optIn = { false })
        coEvery { kernelAIToolSet.withFramedTurnGate<Any?>(any(), any()) } coAnswers { callOriginal() }
        coEvery { skillExecutor.execute(any(), any(), any(), any()) } coAnswers { realExecutor.execute(firstArg(), secondArg(), thirdArg(), arg(3)) }
        every { skillRegistry.get(any()) } answers { recorder.takeIf { firstArg<String>() == "run_intent" } }
        coEvery { conversationRepository.addMessage(any(), "assistant", capture(shown), any(), any(), any()) } returns "assistant-msg"
        every { inferenceEngine.generate(any()) } answers {
            flow {
                emit(GenerationResult.Token(modelAnswer))
                emit(GenerationResult.Complete(durationMs = 1L))
            }
        }
    }

    private fun TestScope.send(text: String) {
        val model = createViewModel(conversationId = "conv-existing")
        advanceUntilIdle()
        model.onInputChanged(text)
        model.sendMessage()
        advanceUntilIdle()
    }

    @Test
    fun `a text call for 7 minutes from a message that says 17 runs as 17 and shows the app's confirmation`() = runTest(dispatcher) {
        modelAnswer = """{"name": "run_intent", "arguments": {"intent_name": "set_timer", "duration_minutes": "7"}}"""
        send("set a timer for 17")

        assertEquals("1020", ran.single()["duration_seconds"])
        assertTrue(shown.contains("Timer set for 17 minutes."), shown.toString())
        assertFalse(shown.any { Regex("\\b7 minutes").containsMatchIn(it) }, shown.toString())
    }
}
