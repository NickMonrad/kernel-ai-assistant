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
import com.kernel.ai.core.skills.slot.WHICH_ALARM_SLOT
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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3326, #3199: an alarm moves in chat: by the router, right after it was set, with a question, and when the model makes the call. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelAlarmChangeTest : ChatViewModelTestFixture() {

    override val kernelAIToolSet: KernelAIToolSet = spyk(KernelAIToolSet { skillRegistry })
    override val slotFillerManager = SlotFillerManager(IntentContractRegistry())
    private val realExecutor by lazy { SkillExecutor(skillRegistry) }

    private val ran = mutableListOf<Map<String, String>>()
    private val shown = mutableListOf<String>()
    private var modelAnswer = "Sure."
    private var answer: (Map<String, String>) -> SkillResult = { arguments ->
        when (arguments["intent_name"]) {
            "set_alarm" -> SkillResult.Success("Alarm set for Sat 2 Jan at 7:00 am.")
            "change_alarm" -> SkillResult.Success("Moved your 7:00 am alarm to 8:00 am.")
            else -> SkillResult.Success("Torch on.")
        }
    }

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
    fun `make that 8 instead moves the alarm that was just set`() = runTest(dispatcher) {
        chat("set an alarm for 7am", "make that 8 instead", "no, make it 8:30")

        assertEquals(listOf("set_alarm", "change_alarm", "change_alarm"), names())
        assertEquals("true", ran[1]["last"])
        assertEquals("08:00", ran[1]["new_bare_time"])
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `make that 8 after something else is not about an alarm`() = runTest(dispatcher) {
        chat("set an alarm for 7am", "turn on the torch", "make that 8 instead")

        assertEquals(listOf("set_alarm", "toggle_flashlight_on"), names())
    }

    @Test
    fun `the question which alarm is answered in the chat`() = runTest(dispatcher) {
        answer = { arguments ->
            if ("alarm_id" in arguments) {
                SkillResult.Success("Moved your 7:00 am alarm to 8:00 am.")
            } else {
                val candidates = """[{"id":"a","time":1800000000000},{"id":"b","time":1800003600000,"label":"Gym"}]"""
                SkillResult.SlotQuestion(
                    PendingSlotRequest("change_alarm", arguments - "intent_name" + ("which_alarm_candidates" to candidates), SlotSpec(WHICH_ALARM_SLOT, "Which one should I change?")),
                )
            }
        }
        chat("move my alarm to 8am", "the gym one")

        assertTrue(shown.any { "Which one should I change?" in it }, shown.toString())
        assertEquals("b", ran.last()["alarm_id"])
        assertEquals("8:00", ran.last()["time"])
        assertEquals("Moved your 7:00 am alarm to 8:00 am.", shown.last())
    }

    @Test
    fun `a text call that sets an alarm for a change request moves the alarm`() = runTest(dispatcher) {
        modelAnswer = """{"name": "run_intent", "arguments": {"intent_name": "set_alarm", "time": "08:00"}}"""
        chat("Could you maybe shift my 6am alarm a touch, say 8am?")

        assertEquals(listOf("change_alarm"), names())
        assertEquals("6:00", ran.single()["old_time"])
        assertEquals("08:00", ran.single()["time"])
    }

    @Test
    fun `a change beside another request runs both`() = runTest(dispatcher) {
        chat("move my alarm to 8am and turn on the torch")

        assertEquals(listOf("change_alarm", "toggle_flashlight_on"), names())
    }
}
