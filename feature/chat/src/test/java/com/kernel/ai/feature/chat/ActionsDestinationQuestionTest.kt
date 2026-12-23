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
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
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

/**
 * #2979: in Quick Actions a refused destination opens its question, and the next reply is its answer. The router here has
 * the production intent contracts (ActionsViewModelTest uses a router without them). All places are made up.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ActionsDestinationQuestionTest {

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

    private lateinit var viewModel: ActionsViewModel

    private val tooLong = "one two three four five six seven eight nine ten eleven twelve thirteen"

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
        )
    }

    @AfterEach
    fun tearDown() {
        insertedActions.clear()
        runIntent.calls.clear()
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
    }

    @Test
    fun `a refused destination in Quick Actions opens the question and the reply is the destination`() = runTest(dispatcher) {
        viewModel.executeAction("navigate to $tooLong")
        advanceUntilIdle()

        assertEquals("destination", viewModel.pendingSlot.value?.request?.missingSlot?.name)
        assertEquals(0, runIntent.calls.size)

        viewModel.onSlotReply("Taupo")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals("navigate_to", runIntent.calls.last().arguments["intent_name"])
        assertEquals("Taupo", runIntent.calls.last().arguments["destination"])
    }

    @Test
    fun `never mind in Quick Actions ends the destination question and navigates nowhere`() = runTest(dispatcher) {
        viewModel.executeAction("navigate to $tooLong")
        advanceUntilIdle()
        assertEquals("destination", viewModel.pendingSlot.value?.request?.missingSlot?.name, "question must be open first")

        viewModel.onSlotReply("never mind")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals(0, runIntent.calls.size)
    }

    @Test
    fun `a navigate reply with its own destination fills the question as Taupo in Quick Actions`() = runTest(dispatcher) {
        viewModel.executeAction("navigate to $tooLong")
        advanceUntilIdle()

        viewModel.onSlotReply("navigate to Taupo")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals("Taupo", runIntent.calls.last().arguments["destination"])
    }

    @Test
    fun `a timer reply drops the destination question in Quick Actions and runs as the timer`() = runTest(dispatcher) {
        viewModel.executeAction("navigate to $tooLong")
        advanceUntilIdle()

        viewModel.onSlotReply("set a timer for 5 minutes")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals("set_timer", runIntent.calls.last().arguments["intent_name"])
    }

    @Test
    fun `cancel navigation in Quick Actions ends the destination question and navigates nowhere`() = runTest(dispatcher) {
        viewModel.executeAction("navigate to $tooLong")
        advanceUntilIdle()

        viewModel.onSlotReply("cancel navigation")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals(0, runIntent.calls.size)
    }

    private class CapturingRunIntent : Skill {
        val calls = mutableListOf<SkillCall>()

        override val name: String = "run_intent"
        override val description: String = "Run intent"
        override val schema: SkillSchema = SkillSchema()

        override suspend fun execute(call: SkillCall): SkillResult {
            calls += call
            return SkillResult.Success("Executed ${call.arguments["intent_name"]}")
        }
    }
}
