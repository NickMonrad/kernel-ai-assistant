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
import java.time.LocalDateTime

/** #3421: "Shall I cancel it?" in Quick Actions, also when the widget opened it. */
@OptIn(ExperimentalCoroutinesApi::class)
class ActionsCancelOfferTest {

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

    private fun ask(askedAt: LocalDateTime = LocalDateTime.now()) {
        runIntent.answer = { arguments ->
            if (arguments["intent_name"] == "ask_to_cancel") {
                SkillResult.SlotQuestion(
                    PendingSlotRequest(
                        "cancel_alarm",
                        mapOf("cancel_items" to """[{"id":"six","time":1800000000000,"state":"s"}]""", "cancel_asked_at" to askedAt.toString()),
                        SlotSpec("cancel_clock", "You have an alarm for 6:00 am tomorrow. Shall I cancel it?"),
                    ),
                )
            } else {
                SkillResult.Success("Cancelled your 6:00 am alarm.")
            }
        }
    }

    private fun kotlinx.coroutines.test.TestScope.say(text: String) {
        if (viewModel.pendingSlot.value == null) viewModel.executeAction(text) else viewModel.onSlotReply(text)
        advanceUntilIdle()
    }

    private fun names() = runIntent.calls.map { it.arguments["intent_name"] }

    @Test
    fun `yes cancels the alarm that was named`() = runTest(dispatcher) {
        ask()
        say("I don't need the alarm for 6am")
        assertEquals("You have an alarm for 6:00 am tomorrow. Shall I cancel it?", viewModel.pendingSlot.value?.request?.promptMessage)
        say("yes")
        assertNull(viewModel.pendingSlot.value)
        assertEquals(listOf("ask_to_cancel", "cancel_alarm"), names())
        assertEquals("six", runIntent.calls.last().arguments["cancel_id"])
        assertEquals("Cancelled your 6:00 am alarm.", insertedActions.last().resultText)
    }

    @Test
    fun `a no never reads as cancelled`() = runTest(dispatcher) {
        for (no in listOf("no", "no thanks", "never mind")) {
            runIntent.calls.clear()
            ask()
            say("don't worry about the alarm for 6am")
            say(no)
            assertNull(viewModel.pendingSlot.value)
            assertEquals(listOf("ask_to_cancel"), names())
            assertEquals("OK, I'll leave it on.", insertedActions.last().resultText, no)
        }
    }

    @Test
    fun `unclear words ask again and then cancel nothing`() = runTest(dispatcher) {
        ask()
        say("I don't need the alarm for 6am")
        say("cancel")
        assertEquals("Sorry, I didn't catch that. You have an alarm for 6:00 am tomorrow. Shall I cancel it?", viewModel.pendingSlot.value?.request?.promptMessage)
        say("cancel")
        say("cancel")
        assertNull(viewModel.pendingSlot.value)
        assertEquals(listOf("ask_to_cancel"), names())
        assertEquals("OK, I haven't cancelled it. Your alarm is still on.", insertedActions.last().resultText)
    }

    @Test
    fun `a late yes and another request cancel nothing`() = runTest(dispatcher) {
        ask(askedAt = LocalDateTime.now().minusMinutes(5))
        say("I don't need the alarm for 6am")
        say("yes")
        assertEquals("I asked that a while ago, so I haven't cancelled anything.", insertedActions.last().resultText)
        ask()
        say("I don't need the alarm for 6am")
        say("turn on the torch")
        assertNull(viewModel.pendingSlot.value)
        assertEquals(listOf("ask_to_cancel", "ask_to_cancel", "toggle_flashlight_on"), names())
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
