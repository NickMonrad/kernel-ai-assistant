package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.QuickIntentRouter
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
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3329: an email to a typed address opens its draft in chat without the model, and no reply says that it was sent. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelAddressedEmailTest : ChatViewModelTestFixture() {

    override val kernelAIToolSet: KernelAIToolSet = spyk(KernelAIToolSet { skillRegistry })
    override val slotFillerManager = SlotFillerManager(IntentContractRegistry())
    private val realExecutor by lazy { SkillExecutor(skillRegistry) }

    private val ran = mutableListOf<Map<String, String>>()
    private val shown = mutableListOf<String>()
    private var modelAnswer = "Sure."
    private val ready = "Your email to demo@example.com is ready. Check it, then press send."
    private var answer: (Map<String, String>) -> SkillResult = { if (it["intent_name"] == "send_email") SkillResult.Success(ready) else SkillResult.Success("Saved.") }

    private val recorder = object : Skill {
        override val name = "run_intent"
        override val description = name
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult {
            ran += call.arguments
            return answer(call.arguments)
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

    private fun TestScope.chat(vararg messages: String) {
        val model = createViewModel(QuickIntentRouter(intentContractRegistry = IntentContractRegistry()), conversationId = "conv-existing")
        advanceUntilIdle()
        for (message in messages) {
            model.onInputChanged(message)
            model.sendMessage()
            advanceUntilIdle()
        }
    }

    private fun names() = ran.map { it["intent_name"] }

    private fun emails() = ran.filter { it["intent_name"] == "send_email" }.map { listOf(it["contact"], it["subject"], it["body"]) }

    @Test
    fun `an email to an address opens its draft without the model`() = runTest(dispatcher) {
        chat(
            "Send an email to demo@example.com saying fish & chips? 50% off #1",
            "Send an email to demo@example.com with the subject Friday and tell them I'll be late",
        )

        assertEquals(
            listOf(listOf("demo@example.com", null, "fish & chips? 50% off #1"), listOf("demo@example.com", "Friday", "I'll be late")),
            emails(),
        )
        assertEquals(listOf(ready, ready), shown)
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a subject alone asks for the text, and the answer fills the same email`() = runTest(dispatcher) {
        chat("Email demo@example.com with the subject Friday", "I'll be late")

        assertEquals(listOf(listOf("demo@example.com", "Friday", "I'll be late")), emails())
        assertEquals(ready, shown.last())
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `an address in a memory, a note or a reminder starts no email`() = runTest(dispatcher) {
        chat("Remember that Hana's email is demo@example.com", "Make a note: email demo@example.com saying hello", "Remind me at 5pm to email demo@example.com saying hello")

        assertEquals(emptyList<Any>(), emails())
    }

    @Test
    fun `an email that is not in the contacts says so and asks for no subject`() = runTest(dispatcher) {
        answer = { SkillResult.Failure("run_intent", "I couldn't find Zephyrine in your contacts. Add them in Tools, People and Contacts.") }
        chat("Email Zephyrine saying hello")

        assertEquals(listOf(listOf("Zephyrine", null, "hello")), emails())
        assertEquals("I couldn't find Zephyrine in your contacts. Add them in Tools, People and Contacts.", shown.single())
    }
}
