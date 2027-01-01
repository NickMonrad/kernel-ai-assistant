package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.memory.dao.QuickActionDao
import com.kernel.ai.core.memory.entity.QuickActionEntity
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotSpec
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.skills.slot.WHICH_ALARM_SLOT
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputPreferences
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3326: in Quick Actions the questions about an alarm that moves open, and the next reply is the answer. */
@OptIn(ExperimentalCoroutinesApi::class)
class ActionsAlarmChangeTest {

    private val dispatcher = StandardTestDispatcher()

    private val quickIntentRouter = spyk(QuickIntentRouter(intentContractRegistry = IntentContractRegistry()))
    private val skillRegistry: SkillRegistry = mockk()
    private val quickActionDao: QuickActionDao = mockk()
    private val voiceInputController: VoiceInputController = mockk()
    private val voiceOutputController: VoiceOutputController = mockk()
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk()
    private val startListeningCuePlayer: StartListeningCuePlayer = mockk(relaxed = true)
    private val voiceInputPreferences: com.kernel.ai.core.voice.VoiceInputPreferences = mockk(relaxed = true)
    private val insertedActions = mutableListOf<QuickActionEntity>()
    private val spokenResponsesEnabled = MutableStateFlow(false)
    private val runIntent = CapturingRunIntent()
    private val savedContacts = mutableSetOf<String>()

    private lateinit var viewModel: ActionsViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0
        every { quickActionDao.observeAll() } returns flowOf(emptyList())
        coEvery { quickActionDao.insert(capture(insertedActions)) } just Runs
        every { voiceInputController.events } returns emptyFlow()
        every { voiceInputController.stopListening() } just Runs
        coEvery { voiceInputController.prewarm() } just Runs
        every { voiceOutputController.events } returns emptyFlow()
        every { voiceOutputController.stop() } just Runs
        every { voiceOutputPreferences.spokenResponsesEnabled } returns spokenResponsesEnabled
        every { voiceOutputPreferences.placeDidYouMeanEnabled } returns flowOf(false)
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntent
                else -> null
            }
        }
        viewModel = ActionsViewModel(
            quickIntentRouter = quickIntentRouter,
            slotValidationRegistry = SlotValidationRegistry(),
            skillRegistry = skillRegistry,
            quickActionDao = quickActionDao,
            speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
            voiceInputController = voiceInputController,
            voiceOutputController = voiceOutputController,
            voiceOutputPreferences = voiceOutputPreferences,
            startListeningCuePlayer = startListeningCuePlayer,
            voiceInputPreferences = voiceInputPreferences,
            kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
            savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { it in savedContacts },
        )
    }

    @AfterEach
    fun tearDown() {
        insertedActions.clear()
        runIntent.calls.clear()
        savedContacts.clear()
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
    }

    private val candidates = """[{"id":"a","time":1800000000000},{"id":"b","time":1800003600000,"label":"Gym"}]"""

    private fun ask(slot: SlotSpec, params: Map<String, String>) {
        runIntent.answer = { arguments ->
            if (runIntent.calls.size > 1) {
                SkillResult.Success("Moved your 7:00 am alarm to 8:00 am.")
            } else {
                SkillResult.SlotQuestion(PendingSlotRequest("change_alarm", params, slot))
            }
        }
    }

    private fun kotlinx.coroutines.test.TestScope.say(text: String) {
        if (viewModel.pendingSlot.value == null) viewModel.executeAction(text) else viewModel.onSlotReply(text)
        advanceUntilIdle()
    }

    @Test
    fun `the reply says which alarm moves`() = runTest(dispatcher) {
        ask(SlotSpec(WHICH_ALARM_SLOT, "Which one should I change?"), mapOf("time" to "8:00", "which_alarm_candidates" to candidates))
        say("move my alarm to 8am")
        assertEquals(WHICH_ALARM_SLOT, viewModel.pendingSlot.value?.request?.missingSlot?.name)

        say("the gym one")
        assertNull(viewModel.pendingSlot.value)
        assertEquals("b", runIntent.calls.last().arguments["alarm_id"])
        assertEquals("change_alarm", runIntent.calls.last().arguments["intent_name"])
        assertEquals("Moved your 7:00 am alarm to 8:00 am.", insertedActions.last().resultText)
    }

    @Test
    fun `unclear replies end the question and change nothing`() = runTest(dispatcher) {
        ask(SlotSpec(WHICH_ALARM_SLOT, "Which one should I change?"), mapOf("time" to "8:00", "which_alarm_candidates" to candidates))
        say("move my alarm to 8am")
        say("both")
        assertEquals(WHICH_ALARM_SLOT, viewModel.pendingSlot.value?.request?.missingSlot?.name)
        say("both")
        assertNull(viewModel.pendingSlot.value)
        assertEquals("OK, I haven't changed any alarm.", insertedActions.last().resultText)
        assertEquals(1, runIntent.calls.size)
    }

    @Test
    fun `the new time is asked and read`() = runTest(dispatcher) {
        ask(SlotSpec("time", "What time should I move your 6:00 am alarm to?"), mapOf("alarm_id" to "a"))
        say("change my alarm")
        assertEquals("time", viewModel.pendingSlot.value?.request?.missingSlot?.name)
        say("half past seven")
        assertNull(viewModel.pendingSlot.value)
        assertEquals("change_alarm", runIntent.calls.last().arguments["intent_name"])
        assertEquals("a", runIntent.calls.last().arguments["alarm_id"])
        assertEquals("07:30", runIntent.calls.last().arguments["new_bare_time"])
    }

    private class CapturingRunIntent : Skill {
        val calls = mutableListOf<SkillCall>()
        var answer: (Map<String, String>) -> SkillResult = { SkillResult.Success("Done.") }

        override val name: String = "run_intent"
        override val description: String = "Run intent"
        override val schema: SkillSchema = SkillSchema()

        override suspend fun execute(call: SkillCall): SkillResult {
            calls += call
            return answer(call.arguments)
        }
    }
}
