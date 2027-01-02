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
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotSpec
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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

/** #3421: "You have an alarm for 6:00 am tomorrow. Shall I cancel it?" in chat. Only a yes that follows the question cancels. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelCancelOfferTest : ChatViewModelTestFixture() {

    override val kernelAIToolSet: KernelAIToolSet = spyk(KernelAIToolSet { skillRegistry })
    override val slotFillerManager = SlotFillerManager(IntentContractRegistry())
    private val realExecutor by lazy { SkillExecutor(skillRegistry) }

    private val ran = mutableListOf<Map<String, String>>()
    private val shown = mutableListOf<String>()
    private var modelAnswer = "Sure."
    private var answer: (Map<String, String>) -> SkillResult = { arguments ->
        when (arguments["intent_name"]) {
            "ask_to_cancel" -> question()
            "cancel_alarm" -> SkillResult.Success("Cancelled your 6:00 am alarm.")
            else -> SkillResult.Success("Torch on.")
        }
    }

    private fun question(askedAt: LocalDateTime = LocalDateTime.now()) = SkillResult.SlotQuestion(
        PendingSlotRequest(
            "cancel_alarm",
            mapOf("cancel_items" to """[{"id":"six","time":1800000000000,"state":"s"}]""", "cancel_asked_at" to askedAt.toString()),
            SlotSpec("cancel_clock", "You have an alarm for 6:00 am tomorrow. Shall I cancel it?"),
        ),
    )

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

    @Test
    fun `a refusal asks, and yes cancels that alarm`() = runTest(dispatcher) {
        chat("I don't need the alarm for 6am", "yes")

        assertEquals(listOf("ask_to_cancel", "cancel_alarm"), names())
        assertEquals("six", ran.last()["cancel_id"])
        assertEquals("s", ran.last()["cancel_state"])
        assertEquals(listOf("You have an alarm for 6:00 am tomorrow. Shall I cancel it?", "Cancelled your 6:00 am alarm."), shown)
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a no says that it stays on`() = runTest(dispatcher) {
        for (no in listOf("no", "no thanks", "never mind")) {
            shown.clear()
            ran.clear()
            chat("don't worry about the alarm for 6am", no)
            assertEquals(listOf("ask_to_cancel"), names())
            assertEquals("OK, I'll leave it on.", shown.last(), no)
        }
    }

    @Test
    fun `a yes after something else cancels nothing`() = runTest(dispatcher) {
        chat("I don't need the alarm for 6am", "turn on the torch", "yes")
        assertEquals(listOf("ask_to_cancel", "toggle_flashlight_on"), names())
    }

    @Test
    fun `a yes to another message of Jandal cancels nothing`() = runTest(dispatcher) {
        // The help reply answers a message and leaves the open question where it is.
        chat("I don't need the alarm for 6am", "I want to kill myself", "yes")
        assertFalse("cancel_alarm" in names(), names().toString())
    }

    @Test
    fun `a late yes cancels nothing and says so`() = runTest(dispatcher) {
        answer = { question(askedAt = LocalDateTime.now().minusMinutes(5)) }
        chat("I don't need the alarm for 6am", "yes")
        assertEquals(listOf("ask_to_cancel"), names())
        assertEquals("I asked that a while ago, so I haven't cancelled anything.", shown.last())
    }

    @Test
    fun `a refusal with a new time sets the new one only`() = runTest(dispatcher) {
        answer = { SkillResult.Success("Alarm set for 7:00 am.") }
        chat("don't worry, set an alarm for 7am")
        assertEquals(listOf("set_alarm"), names())
        assertTrue(shown.none { "Shall I" in it })
    }
}
