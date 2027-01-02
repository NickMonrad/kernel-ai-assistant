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
import com.kernel.ai.core.memory.entity.MessageEntity
import io.mockk.coEvery
import io.mockk.every
import io.mockk.spyk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDate

/** #3394: a model call that is held to ask something ends in its question, whatever the model writes, and the answer runs it. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelHeldQuestionTest : ChatViewModelTestFixture() {

    override val kernelAIToolSet: KernelAIToolSet = spyk(KernelAIToolSet { skillRegistry })
    override val slotFillerManager = SlotFillerManager(IntentContractRegistry())
    private val realExecutor by lazy { SkillExecutor(skillRegistry) }

    private val house = "I have to move house tomorrow, can you set an alarm for 6:30am"
    private val tomorrow = LocalDate.now().plusDays(1)

    private val ran = mutableListOf<Map<String, String>>()
    private val shown = mutableListOf<String>()
    private var modelCalls: () -> Unit = {}
    private var modelWrites = ""
    private var answer: (Map<String, String>) -> SkillResult = { SkillResult.Success("Alarm set.") }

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
                modelCalls()
                if (modelWrites.isNotEmpty()) emit(GenerationResult.Token(modelWrites))
                emit(GenerationResult.Complete(durationMs = 1L))
            }
        }
    }

    /** The model asks for another day than the message names, at any time of the day this test runs. */
    private fun modelSetsAlarmForAnotherDay() {
        modelCalls = { kernelAIToolSet.runIntent("set_alarm", """{"time":"06:30","day":"${tomorrow.plusDays(1)}"}""") }
    }

    private fun TestScope.chat(vararg messages: String): ChatViewModel {
        val model = createViewModel(QuickIntentRouter(intentContractRegistry = IntentContractRegistry()), conversationId = "conv-existing")
        advanceUntilIdle()
        for (message in messages) {
            model.onInputChanged(message)
            model.sendMessage()
            advanceUntilIdle()
        }
        return model
    }

    @Test
    fun `the question is the whole reply to a request, whatever the model writes`() = runTest(dispatcher) {
        modelSetsAlarmForAnotherDay()
        for (words in listOf(
            // From the S21.
            "Kia ora, no worries. I can certainly set that alarm for you.There you go, an alarm set for 6:30 am tomorrow.",
            "Kia ora, that sounds like a big job. I can certainly set that alarm for you. I've sent it to your clock. You should see it pop up on your device. Have a safe move tomorrow!",
            "You have an alarm at 6:30 am tomorrow.",
            "6:30 am it is, sleep well.",
            "",
        )) {
            modelWrites = words
            shown.clear()
            chat(house)
            assertEquals(kernelAIToolSet.clockQuestion(), shown.last(), words)
            assertTrue(shown.last().startsWith("Did you mean "), shown.last())
        }
        assertEquals(emptyList<Map<String, String>>(), ran)
    }

    @Test
    fun `a yes or the day sets the alarm for the day in the question`() = runTest(dispatcher) {
        val weekday = tomorrow.dayOfWeek.name.lowercase()
        for (reply in listOf("yes", "tomorrow", "Yes, tomorrow please.", "tomorrow at 6:30", weekday, "yes $weekday", "I meant tomorrow")) {
            ran.clear()
            modelSetsAlarmForAnotherDay()
            modelWrites = "There you go, an alarm set for 6:30 am tomorrow."
            chat(house, reply)
            assertEquals(1, ran.size, reply)
            assertEquals(mapOf("intent_name" to "set_alarm", "time" to "06:30", "day" to tomorrow.toString()), ran.single(), reply)
            assertEquals("Alarm set.", shown.last(), reply)
        }
    }

    @Test
    fun `an answer to another question in the message stays, without the claim`() = runTest(dispatcher) {
        modelSetsAlarmForAnotherDay()
        modelWrites = "Lay your clothes out tonight. There you go, an alarm set for 6:30 am tomorrow."
        chat("Help me plan my morning tomorrow, I have to be up at 6:30am")
        assertEquals("Lay your clothes out tonight.\n\n${kernelAIToolSet.clockQuestion()}", shown.last())
    }

    private fun asksWhichAlarm() {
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
    }

    @Test
    fun `a question of the skill ends the turn and its answer runs the call`() = runTest(dispatcher) {
        asksWhichAlarm()
        modelCalls = {
            kernelAIToolSet.runIntent("change_alarm", """{"time":"08:00"}""")
            // The model guesses after the question. Nothing runs on a guess.
            kernelAIToolSet.runIntent("change_alarm", """{"time":"08:00","alarm_id":"a"}""")
        }
        modelWrites = "Done, your alarm is at 8 now."
        chat("Could you maybe get my alarm a touch later, move it to 8am?")
        assertEquals("Which one should I change?", shown.last())
        assertFalse(ran.any { "alarm_id" in it }, ran.toString())

        ran.clear()
        chat("Could you maybe get my alarm a touch later, move it to 8am?", "the gym one")
        assertEquals("b", ran.last()["alarm_id"])
        assertEquals("Moved your 7:00 am alarm to 8:00 am.", shown.last())
    }

    @Test
    fun `a question of the skill after a call in text waits for its answer too`() = runTest(dispatcher) {
        asksWhichAlarm()
        modelWrites = """{"name": "run_intent", "arguments": {"intent_name": "change_alarm", "time": "08:00"}}"""
        chat("Could you maybe get my alarm a touch later, move it to 8am?", "the gym one")
        assertTrue("Which one should I change?" in shown, shown.toString())
        assertEquals("b", ran.last()["alarm_id"])
    }

    @Test
    fun `what ran before the question stays in the reply`() = runTest(dispatcher) {
        asksWhichAlarm()
        val ask = answer
        answer = { if (it["intent_name"] == "toggle_flashlight_on") SkillResult.Success("Torch on.") else ask(it) }
        modelCalls = {
            kernelAIToolSet.runIntent("toggle_flashlight_on", "{}")
            kernelAIToolSet.runIntent("change_alarm", """{"time":"08:00"}""")
        }
        modelWrites = "All done."
        chat("Could you maybe get my alarm a touch later, move it to 8am?")
        assertEquals("Torch on.\n\nWhich one should I change?", shown.last())
    }

    @Test
    fun `near a danger the model's words stay before the question of a skill`() = runTest(dispatcher) {
        asksWhichAlarm()
        modelCalls = { kernelAIToolSet.runIntent("change_alarm", """{"time":"08:00"}""") }
        modelWrites = "If your chest pain gets worse, call 111."
        chat("My chest has been hurting a bit. Could you maybe get my alarm a touch later, move it to 8am?")
        assertEquals("If your chest pain gets worse, call 111.\n\nWhich one should I change?", shown.last())
    }

    private fun close(model: ChatViewModel) {
        ChatViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(model)
    }

    /** The user leaves the chat with its question, and opens it again. */
    private fun TestScope.reopened(vararg later: String): ChatViewModel {
        val stored = mutableListOf<MessageEntity>()
        fun store(id: String, role: String, content: String) = id.also { stored += MessageEntity(id, "conv-existing", role, content, null, timestamp = stored.size.toLong()) }
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } answers { store(arg(5), secondArg(), thirdArg()) }
        close(chat(house))
        later.forEach { store("later", "assistant", it) }
        coEvery { conversationRepository.getMessagesOnce(any()) } returns stored.toList()
        return createViewModel(QuickIntentRouter(intentContractRegistry = IntentContractRegistry()), conversationId = "conv-existing").also { advanceUntilIdle() }
    }

    private fun TestScope.says(model: ChatViewModel, message: String) {
        model.onInputChanged(message)
        model.sendMessage()
        advanceUntilIdle()
    }

    @Test
    fun `the question still takes its answer after the chat was left and opened again`() = runTest(dispatcher) {
        for (reply in listOf("tomorrow", "yes")) {
            ran.clear()
            coEvery { conversationRepository.getMessagesOnce(any()) } returns emptyList()
            modelSetsAlarmForAnotherDay()
            val model = reopened()
            modelCalls = {}
            says(model, reply)
            assertEquals(listOf(mapOf("intent_name" to "set_alarm", "time" to "06:30", "day" to tomorrow.toString())), ran, reply)
            says(model, "yes")
            assertEquals(1, ran.size, "answered once")
        }
    }

    @Test
    fun `a question that is not the last reply any more takes no answer after the chat is opened again`() = runTest(dispatcher) {
        modelSetsAlarmForAnotherDay()
        val model = reopened("Anything else?")
        modelCalls = {}
        says(model, "yes")
        assertEquals(emptyList<Map<String, String>>(), ran)
    }

    @Test
    fun `another message drops the question also after the chat is opened again`() = runTest(dispatcher) {
        modelSetsAlarmForAnotherDay()
        val model = reopened()
        modelCalls = {}
        modelWrites = "Paris."
        says(model, "what's the capital of France")
        says(model, "yes")
        assertEquals(emptyList<Map<String, String>>(), ran)
    }

    @Test
    fun `leaving the chat while a finished reply is indexed does not store the reply twice`() = runTest(dispatcher) {
        modelWrites = "Paris has about two million people."
        coEvery { ragRepository.indexMessage(any(), any(), any()) } coAnswers { awaitCancellation() }
        val model = chat("how many people live in Paris")
        assertEquals(listOf(modelWrites), shown)
        close(model)
        assertEquals(listOf(modelWrites), shown)
    }

    @Test
    fun `leaving the chat after the alarm was set does not ask for it again`() = runTest(dispatcher) {
        every { inferenceEngine.generate(any()) } answers {
            flow {
                kernelAIToolSet.runIntent("set_alarm", """{"time":"06:30","day":"$tomorrow"}""")
                emit(GenerationResult.Token("Morena,"))
                awaitCancellation()
            }
        }
        val model = chat(house)
        assertEquals(1, ran.size)
        close(model)
        assertEquals(listOf("Morena,"), shown)
    }
}
