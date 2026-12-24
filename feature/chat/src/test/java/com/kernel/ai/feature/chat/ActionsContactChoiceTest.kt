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
import com.kernel.ai.core.skills.intent.PlaceDidYouMeanSuggester
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_ASKED_AT
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_CONFIRM
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_ID
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_NAME
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_SLOT
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotSpec
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import java.time.LocalDateTime
import com.kernel.ai.core.voice.SpeechStopCoordinator
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceNotice
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceOutputStreamingSession
import com.kernel.ai.core.voice.VoiceSpeakRequest
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #2980: the "Did you mean Mary Smith?" question in Quick Actions. Made-up names; text mode, so no speech. */
@OptIn(ExperimentalCoroutinesApi::class)
class ActionsContactChoiceTest {

    private val dispatcher = StandardTestDispatcher()

    private val quickIntentRouter: QuickIntentRouter = mockk(relaxed = true)
    private val skillRegistry: SkillRegistry = mockk()
    private val quickActionDao: QuickActionDao = mockk()
    private val voiceInputController: VoiceInputController = mockk(relaxed = true)
    private val voiceOutputController: VoiceOutputController = mockk(relaxed = true)
    private val speechStopCoordinator = SpeechStopCoordinator(voiceOutputController)
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk(relaxed = true)
    private val startListeningCuePlayer: StartListeningCuePlayer = mockk(relaxed = true)
    private val voiceInputPreferences: com.kernel.ai.core.voice.VoiceInputPreferences = mockk(relaxed = true)
    private val smsSkill: Skill = mockk()
    private val voiceOutputEvents = MutableSharedFlow<VoiceOutputEvent>()
    private val voiceInputEvents = MutableSharedFlow<VoiceInputEvent>()
    private val voiceInputNotices = MutableSharedFlow<VoiceNotice>(replay = 1)

    private val question = "Did you mean Mary Smith?"
    private lateinit var viewModel: ActionsViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0
        every { quickActionDao.observeAll() } returns flowOf(emptyList<QuickActionEntity>())
        coEvery { quickActionDao.insert(any()) } just Runs
        every { voiceInputController.events } returns voiceInputEvents
        every { voiceInputController.notices } returns voiceInputNotices
        every { voiceOutputController.events } returns voiceOutputEvents
        every { voiceOutputPreferences.spokenResponsesEnabled } returns MutableStateFlow(false)
        every { voiceOutputPreferences.autoSpeak } returns flowOf(false)
        every { voiceOutputPreferences.maxSpokenSentences } returns flowOf(0)
        every { voiceOutputPreferences.placeDidYouMeanEnabled } returns MutableStateFlow(false)
        every { quickIntentRouter.pendingSlotFor(any(), any()) } returns null
        every { quickIntentRouter.route("text Mark Smith hi") } returns routed(
            "send_sms",
            mapOf("contact" to "Mark Smith", "message" to "hi"),
        )
        every { skillRegistry.get("send_sms") } returns smsSkill
        every { smsSkill.name } returns "send_sms"
        every { smsSkill.description } returns "Send SMS"
        every { smsSkill.schema } returns SkillSchema()
        // "Mark Smith" is a close match for Mary Smith: the first call asks; a call with the bound id sends.
        coEvery { smsSkill.execute(any()) } answers {
            val call = firstArg<SkillCall>()
            if (call.arguments[CONTACT_CHOICE_CONFIRM] != null && call.arguments[CONTACT_CHOICE_ID] == null) {
                // A name the user gave: asked as "Did you mean Tom Hale?", never run at once (review r3 H2).
                return@answers SkillResult.SlotQuestion(
                    PendingSlotRequest(
                        intentName = "send_sms",
                        existingParams = call.arguments - CONTACT_CHOICE_CONFIRM + mapOf(
                            CONTACT_CHOICE_ID to "9",
                            CONTACT_CHOICE_NAME to call.arguments["contact"].orEmpty(),
                            CONTACT_CHOICE_ASKED_AT to LocalDateTime.now().toString(),
                        ),
                        missingSlot = SlotSpec(CONTACT_CHOICE_SLOT, "Did you mean {contact_choice_name}?"),
                    ),
                )
            }
            if (call.arguments[CONTACT_CHOICE_ID] == null && call.arguments["contact"] == "Mark Smith") {
                SkillResult.SlotQuestion(
                    PendingSlotRequest(
                        intentName = "send_sms",
                        existingParams = call.arguments + mapOf(
                            CONTACT_CHOICE_ID to "7",
                            CONTACT_CHOICE_NAME to "Mary Smith",
                            CONTACT_CHOICE_ASKED_AT to LocalDateTime.now().toString(),
                        ),
                        missingSlot = SlotSpec(CONTACT_CHOICE_SLOT, "Did you mean {contact_choice_name}?"),
                    ),
                )
            } else {
                SkillResult.DirectReply(content = "SMS composer opened.")
            }
        }
        viewModel = ActionsViewModel(
            quickIntentRouter = quickIntentRouter,
            slotValidationRegistry = SlotValidationRegistry(),
            skillRegistry = skillRegistry,
            quickActionDao = quickActionDao,
            speechStopCoordinator = speechStopCoordinator,
            voiceInputController = voiceInputController,
            voiceOutputController = voiceOutputController,
            voiceOutputPreferences = voiceOutputPreferences,
            startListeningCuePlayer = startListeningCuePlayer,
            voiceInputPreferences = voiceInputPreferences,
            kokoroBackgroundWarmUp = mockk(relaxed = true),
            placeDidYouMeanSuggester = null,
            savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
    }

    private fun TestScope.settle() {
        repeat(20) { runCurrent() }
    }

    @Test
    fun `a close match opens the question in the sheet and writes no history row`() = runTest(dispatcher) {
        viewModel.executeAction("text Mark Smith hi", InputMode.Text)
        settle()
        val pending = viewModel.pendingSlot.value!!
        assertEquals(CONTACT_CHOICE_SLOT, pending.request.missingSlot.name)
        assertEquals(question, pending.request.promptMessage)
        coVerify(exactly = 0) { quickActionDao.insert(any()) }
    }

    @Test
    fun `yes sends once, to the bound contact id`() = runTest(dispatcher) {
        viewModel.executeAction("text Mark Smith hi", InputMode.Text)
        settle()
        viewModel.onSlotReply("yes")
        advanceUntilIdle()
        coVerify(exactly = 1) { smsSkill.execute(match<SkillCall> { it.arguments[CONTACT_CHOICE_ID] == "7" }) }
        coVerify(exactly = 1) { quickActionDao.insert(match<QuickActionEntity> { it.resultText == "SMS composer opened." }) }
        assertNull(viewModel.pendingSlot.value)
    }

    @Test
    fun `no sends nothing and ends the question`() = runTest(dispatcher) {
        viewModel.executeAction("text Mark Smith hi", InputMode.Text)
        settle()
        viewModel.onSlotReply("no")
        advanceUntilIdle()
        coVerify(exactly = 1) { smsSkill.execute(any()) }
        assertNull(viewModel.pendingSlot.value)
    }

    @Test
    fun `a new name that the validator rejects asks for the contact again and sends nothing`() = runTest(dispatcher) {
        viewModel.executeAction("text Mark Smith hi", InputMode.Text)
        settle()
        viewModel.onSlotReply("the")
        advanceUntilIdle()
        coVerify(exactly = 1) { smsSkill.execute(any()) }
        assertEquals("contact", viewModel.pendingSlot.value?.request?.missingSlot?.name)
    }

    private fun routed(intent: String, params: Map<String, String>) =
        QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent(intentName = intent, params = params))

    @Test
    fun `a new name asks Did you mean Tom Hale, and its echo calls nobody`() = runTest(dispatcher) {
        viewModel.executeAction("text Mark Smith hi", InputMode.Text)
        settle()
        viewModel.onSlotReply("Tom Hale")
        advanceUntilIdle()
        assertEquals("Did you mean Tom Hale?", viewModel.pendingSlot.value?.request?.promptMessage)
        viewModel.onSlotReply("Did you mean Tom Hale")
        advanceUntilIdle()
        coVerify(exactly = 0) { smsSkill.execute(match<SkillCall> { it.arguments[CONTACT_CHOICE_ID] == "9" }) }
        coVerify(exactly = 0) { quickActionDao.insert(match<QuickActionEntity> { it.resultText == "SMS composer opened." }) }
    }

    /** Review r2 M2 / item 11: a command typed at the question drops it and runs; no yes can dial Mary later. */
    @Test
    fun `turn on the torch at the did-you-mean question drops it and dials nobody`() = runTest(dispatcher) {
        viewModel.executeAction("text Mark Smith hi", InputMode.Text)
        settle()
        every { quickIntentRouter.route("turn on the torch") } returns routed("torch_on", emptyMap())
        every { skillRegistry.get(any()) } returns null
        viewModel.onSlotReply("turn on the torch")
        advanceUntilIdle()
        assertNull(viewModel.pendingSlot.value)
        coVerify(exactly = 0) { smsSkill.execute(match<SkillCall> { it.arguments[CONTACT_CHOICE_ID] == "7" }) }
    }

    @Test
    fun `set a timer at the did-you-mean question drops it and dials nobody`() = runTest(dispatcher) {
        viewModel.executeAction("text Mark Smith hi", InputMode.Text)
        settle()
        every { quickIntentRouter.route("set a timer for five minutes") } returns routed(
            "set_timer",
            mapOf("duration" to "5 minutes"),
        )
        every { skillRegistry.get(any()) } returns null
        viewModel.onSlotReply("set a timer for five minutes")
        advanceUntilIdle()
        assertNull(viewModel.pendingSlot.value)
        coVerify(exactly = 0) { smsSkill.execute(match<SkillCall> { it.arguments[CONTACT_CHOICE_ID] == "7" }) }
    }


    /** Review r4 item 1: a sheet opened by voice, then a cut-off partial. */
    private suspend fun TestScope.partialSlotReply(text: String) {
        coEvery { voiceInputController.startListening(VoiceCaptureMode.SlotReply) } returns VoiceInputStartResult.Started(1L)
        viewModel.executeAction("text Mark Smith hi", InputMode.Text)
        settle()
        viewModel.startVoiceSlotReply()
        settle()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.SlotReply, 1L))
        settle()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.SlotReply, text, captureSessionId = 1L, fromPartial = true))
        settle()
    }

    @Test
    fun `a partial yes in Quick Actions answers the question (review r4 item 1)`() = runTest(dispatcher) {
        partialSlotReply("yes")
        advanceUntilIdle()
        coVerify(exactly = 1) { smsSkill.execute(match<SkillCall> { it.arguments[CONTACT_CHOICE_ID] == "7" }) }
    }

    @Test
    fun `a partial yes no in Quick Actions is a missed reply, not an answer (review r4 item 1)`() = runTest(dispatcher) {
        partialSlotReply("yes no")
        advanceUntilIdle()
        coVerify(exactly = 0) { smsSkill.execute(match<SkillCall> { it.arguments[CONTACT_CHOICE_ID] == "7" }) }
        assertEquals(1, viewModel.pendingSlot.value?.request?.misses)
    }

    @Test
    fun `a partial Tom in Quick Actions is a missed reply, not a name (review r4 item 1)`() = runTest(dispatcher) {
        partialSlotReply("Tom")
        advanceUntilIdle()
        coVerify(exactly = 0) { smsSkill.execute(match<SkillCall> { it.arguments[CONTACT_CHOICE_CONFIRM] != null }) }
        assertEquals(1, viewModel.pendingSlot.value?.request?.misses)
    }

    @Test
    fun `a partial turn on in Quick Actions is a missed reply, not a command (review r4 item 1)`() = runTest(dispatcher) {
        partialSlotReply("turn on")
        advanceUntilIdle()
        coVerify(exactly = 0) { smsSkill.execute(match<SkillCall> { it.arguments[CONTACT_CHOICE_ID] == "7" }) }
        assertEquals(1, viewModel.pendingSlot.value?.request?.misses)
    }
}
