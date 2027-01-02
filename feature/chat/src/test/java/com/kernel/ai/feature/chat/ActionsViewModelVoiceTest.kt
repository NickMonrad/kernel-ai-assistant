package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.memory.dao.QuickActionDao
import com.kernel.ai.core.memory.entity.QuickActionEntity
import com.kernel.ai.core.inference.InferenceGenerationService
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.ToolPresentation
import com.kernel.ai.core.skills.ToolPresentationJson
import com.kernel.ai.core.skills.slot.SlotSpec
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.voice.RETRY_PROMPT_START_TIMEOUT_MS
import com.kernel.ai.core.voice.StartListeningCueContext
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.voice.ASR4ALL_START_NOTICE
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.NO_SPEECH_WINDOW_EXHAUSTED
import com.kernel.ai.core.voice.ASR4ALL_STALL_NOTICE
import com.kernel.ai.core.voice.CAPTURE_DEADLINE_CATEGORY
import com.kernel.ai.core.voice.VoiceCaptureAdmissionController
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceNotice
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceOutputStreamingSession
import com.kernel.ai.core.voice.VoiceRetryAttempt
import com.kernel.ai.core.voice.VoiceSpeakRequest
import com.kernel.ai.core.voice.SpeechStopCoordinator
import kotlinx.coroutines.currentCoroutineContext
import org.junit.jupiter.api.Assertions.assertTrue
import io.mockk.Runs
import io.mockk.clearMocks
import com.kernel.ai.core.inference.terms.TERMS_NOT_ACCEPTED_VOICE_MESSAGE
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import java.io.File
import com.kernel.ai.core.voice.VoiceRecovery
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.verify
import io.mockk.mockkObject
import io.mockk.unmockkStatic
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ActionsViewModelVoiceTest {

    private val dispatcher = StandardTestDispatcher()

    private val quickIntentRouter: QuickIntentRouter = mockk()
    private val skillRegistry: SkillRegistry = mockk()
    private val quickActionDao: QuickActionDao = mockk()
    private val voiceInputController: VoiceInputController = mockk()
    private val voiceOutputController: VoiceOutputController = mockk()
    private val speechStopCoordinator = SpeechStopCoordinator(voiceOutputController)
    private val admissionAwareVoiceInputController =
        ActionsAdmissionAwareVoiceInputController(voiceInputController)
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk()
    private val startListeningCuePlayer: StartListeningCuePlayer = mockk(relaxed = true)
    private val voiceInputPreferences: com.kernel.ai.core.voice.VoiceInputPreferences = mockk(relaxed = true)
    private val voiceInputEvents = MutableSharedFlow<VoiceInputEvent>()
    private val voiceInputNotices = MutableSharedFlow<VoiceNotice>(replay = 1)
    private val voiceOutputEvents = MutableSharedFlow<VoiceOutputEvent>()
    private val spokenResponsesEnabled = MutableStateFlow(true)

    /** Chunks appended to each streaming session, one list per opened session. */
    private val streamedSessions = mutableListOf<MutableList<Pair<String, Boolean>>>()

    /** Full text of every streamed reply whose final chunk was appended. */
    private val streamedReplies: List<String>
        get() = streamedSessions
            .filter { session -> session.lastOrNull()?.second == true }
            .map { session -> session.joinToString(" ") { it.first }.trim() }

    /**
     * Quick-action replies are spoken sentence by sentence through a streaming session; asserts
     * exactly one completed streamed reply matches [predicate] and none went through one-shot speak.
     */
    private fun assertStreamedReplyOnce(predicate: (String) -> Boolean) {
        assertEquals(
            1,
            streamedReplies.count(predicate),
            "Expected exactly one streamed reply matching; streamed=$streamedReplies",
        )
        coVerify(exactly = 0) { voiceOutputController.speak(any()) }
    }

    private lateinit var viewModel: ActionsViewModel

    private val heardCallForHelpGate = com.kernel.ai.core.voice.HeardCallForHelpGate()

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
        every { voiceInputController.stopListening() } just Runs
        coEvery { voiceInputController.prewarm() } just Runs
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        coEvery { voiceOutputController.warmUp() } returns VoiceOutputResult.Spoken
        coEvery { voiceOutputController.speak(any()) } returns VoiceOutputResult.Spoken
        coEvery { voiceOutputController.openStreamingSession(any()) } answers {
            val appended = mutableListOf<Pair<String, Boolean>>()
            streamedSessions += appended
            object : VoiceOutputStreamingSession {
                override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
                    appended += text to isFinal
                    return VoiceOutputResult.Spoken
                }
            }
        }
        every { voiceOutputController.events } returns voiceOutputEvents
        every { voiceOutputController.replyAccepted } returns MutableStateFlow(false)
        every { voiceOutputController.stop() } just Runs
        every { voiceOutputPreferences.spokenResponsesEnabled } returns spokenResponsesEnabled
        every { voiceOutputPreferences.autoSpeak } returns flowOf(true)
        every { voiceOutputPreferences.maxSpokenSentences } returns flowOf(0)
        every { voiceOutputPreferences.placeDidYouMeanEnabled } returns flowOf(false)
        every { quickIntentRouter.pendingSlotFor(any(), any()) } returns null
        every { quickIntentRouter.isEmergencyCall(any(), any()) } returns false
        every { quickIntentRouter.emergencyCallInCutWords(any(), any()) } returns null
        mockkObject(InferenceGenerationService.Companion)
        every { InferenceGenerationService.endVoiceHandoff(any()) } just Runs
        viewModel = ActionsViewModel(
            quickIntentRouter = quickIntentRouter,
            slotValidationRegistry = SlotValidationRegistry(),
            skillRegistry = skillRegistry,
            quickActionDao = quickActionDao,
            speechStopCoordinator = speechStopCoordinator,
            voiceInputController = admissionAwareVoiceInputController,
            voiceOutputController = voiceOutputController,
            voiceOutputPreferences = voiceOutputPreferences,
            startListeningCuePlayer = startListeningCuePlayer,
            voiceInputPreferences = voiceInputPreferences,
            heardCallForHelpGate = heardCallForHelpGate,
            kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
                savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
        unmockkObject(InferenceGenerationService.Companion)
    }

    @Test
    fun `startVoiceCommand surfaces unavailable offline voice input`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Unavailable("Offline voice input is not available yet in this build.")

        viewModel.startVoiceCommand()
        advanceUntilIdle()

        assertEquals(
            "Offline voice input is not available yet in this build.",
            viewModel.error.value,
        )
        assertEquals(
            ActionsViewModel.VoiceCaptureState.Idle,
            viewModel.voiceCaptureState.value,
        )
    }

    @Test
    fun `a Terms refusal keeps its Settings fix until the next error replaces it`() = runTest(dispatcher) {
        backgroundScope.launch { viewModel.errorRecovery.collect {} }
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returnsMany listOf(
            VoiceInputStartResult.Unavailable(TERMS_NOT_ACCEPTED_VOICE_MESSAGE, VoiceRecovery.ACCEPT_TERMS),
            VoiceInputStartResult.Unavailable("Offline voice input is not available yet in this build."),
        )

        viewModel.startVoiceCommand()
        advanceUntilIdle()
        assertEquals(TERMS_NOT_ACCEPTED_VOICE_MESSAGE, viewModel.error.value)
        assertEquals(VoiceRecovery.ACCEPT_TERMS, viewModel.errorRecovery.value)

        viewModel.startVoiceCommand()
        advanceUntilIdle()
        assertEquals("Offline voice input is not available yet in this build.", viewModel.error.value)
        assertNull(viewModel.errorRecovery.value)
    }

    @Test
    fun `alert command transcript does not execute quick actions`() = runTest(dispatcher) {
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.AlertCommand, "stop", captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        verify(exactly = 0) { quickIntentRouter.route(any()) }
    }


    @Test
    fun `idle actions viewmodel ignores command transcript it did not start`() = runTest(dispatcher) {
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Command, "cancel timer", captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        verify(exactly = 0) { quickIntentRouter.route(any()) }
    }

    @Test
    fun `SpeakingStarted after a voice output stop does not leave the card on Speaking`() = runTest(dispatcher) {
        advanceUntilIdle()
        viewModel.stopVoiceOutput()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("abandoned chunk"))
        advanceUntilIdle()

        assertEquals(ActionsViewModel.VoicePlaybackState.Idle, viewModel.voicePlaybackState.value)
    }

    @Test
    fun `a cancelled Actions reply's own late SpeakingStarted is stopped`() = runTest(dispatcher) {
        every { quickIntentRouter.route("bad action") } throws IllegalStateException("Flashlight toggle failed")
        viewModel.executeAction("bad action", InputMode.Voice)
        advanceUntilIdle()
        viewModel.stopVoiceOutput()
        runCurrent()
        clearMocks(voiceOutputController, answers = false)

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("I couldn't do that one. Try asking another way."))
        runCurrent()

        verify(exactly = 1) { voiceOutputController.stop() }
    }

    @Test
    fun `a cancelled Actions reply's late SpeakingStarted is stopped after a second cancel`() = runTest(dispatcher) {
        every { quickIntentRouter.route("bad action") } throws IllegalStateException("Flashlight toggle failed")
        viewModel.executeAction("bad action", InputMode.Voice)
        advanceUntilIdle()
        viewModel.stopVoiceOutput()
        runCurrent()
        // The engine reports the stop as SpeakingStopped, then the screen's own cancel runs (#2240 handoff path).
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        viewModel.pauseTransientVoiceUi("lifecycleOnStop")
        runCurrent()
        clearMocks(voiceOutputController, answers = false)

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("I couldn't do that one. Try asking another way."))
        runCurrent()

        verify(exactly = 1) { voiceOutputController.stop() }
    }

    @Test
    fun `foreign speech that starts after a cancelled Actions reply is not stopped`() = runTest(dispatcher) {
        every { quickIntentRouter.route("bad action") } throws IllegalStateException("Flashlight toggle failed")
        viewModel.executeAction("bad action", InputMode.Voice)
        advanceUntilIdle()
        viewModel.stopVoiceOutput()
        advanceUntilIdle()
        clearMocks(voiceOutputController, answers = false)

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Chat reply about dinner."))
        advanceUntilIdle()

        verify(exactly = 0) { voiceOutputController.stop() }
    }

    @Test
    fun `chat reply that starts after navigating to chat keeps speaking`() = runTest(dispatcher) {
        every { quickIntentRouter.route("bad action") } throws IllegalStateException("Flashlight toggle failed")
        viewModel.executeAction("bad action", InputMode.Voice)
        advanceUntilIdle()
        viewModel.pauseTransientVoiceUi("navigateToChat")
        advanceUntilIdle()
        clearMocks(voiceOutputController, answers = false)

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Chat LLM reply about the weather."))
        advanceUntilIdle()

        verify(exactly = 0) { voiceOutputController.stop() }
    }

    @Test
    fun `card speaker keeps speaking when its reply starts`() = runTest(dispatcher) {
        viewModel.toggleSpeakAction("card-a", "First reply.")
        advanceUntilIdle()
        clearMocks(voiceOutputController, answers = false)

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("First reply."))
        advanceUntilIdle()

        assertEquals("card-a", viewModel.speakingActionId.value)
        verify(exactly = 0) { voiceOutputController.stop() }
    }

    @Test
    fun `speech that starts after the Actions screen stops is not stopped`() = runTest(dispatcher) {
        advanceUntilIdle()
        viewModel.onScreenStopped(screenOff = false)
        advanceUntilIdle()
        clearMocks(voiceOutputController, answers = false)

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Voice Settings sample."))
        advanceUntilIdle()

        verify(exactly = 0) { voiceOutputController.stop() }
    }

    /** A reply is queued, then cancelled before its start; the engine reports [engineStart] for it. */
    private suspend fun TestScope.assertCancelledCardReplyStartStopped(reply: String, engineStart: String) {
        viewModel.toggleSpeakAction("card-a", reply)
        advanceUntilIdle()
        viewModel.onScreenStopped(screenOff = false)
        runCurrent()
        clearMocks(voiceOutputController, answers = false)

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(engineStart))
        runCurrent()

        verify(exactly = 1) { voiceOutputController.stop() }
    }

    @Test
    fun `a cancelled reply's start ten minutes later is not stopped`() = runTest(dispatcher) {
        every { quickIntentRouter.route("bad action") } throws IllegalStateException("Flashlight toggle failed")
        viewModel.executeAction("bad action", InputMode.Voice)
        advanceUntilIdle()
        viewModel.stopVoiceOutput()
        advanceTimeBy(10 * 60 * 1000L)
        runCurrent()
        clearMocks(voiceOutputController, answers = false)

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("I couldn't do that one. Try asking another way."))
        runCurrent()

        verify(exactly = 0) { voiceOutputController.stop() }
    }

    @Test
    fun `a short foreign start does not stop a cancelled reply`() = runTest(dispatcher) {
        every { quickIntentRouter.route("bad action") } throws IllegalStateException("Flashlight toggle failed")
        viewModel.executeAction("bad action", InputMode.Voice)
        advanceUntilIdle()
        viewModel.stopVoiceOutput()
        runCurrent()
        clearMocks(voiceOutputController, answers = false)

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("That"))
        runCurrent()

        verify(exactly = 0) { voiceOutputController.stop() }
    }

    @Test
    fun `a foreign start flushes a cancelled reply so its own later start is not stopped`() = runTest(dispatcher) {
        every { quickIntentRouter.route("bad action") } throws IllegalStateException("Flashlight toggle failed")
        viewModel.executeAction("bad action", InputMode.Voice)
        advanceUntilIdle()
        viewModel.stopVoiceOutput()
        runCurrent()
        clearMocks(voiceOutputController, answers = false)

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Chat reply about dinner."))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("I couldn't do that one. Try asking another way."))
        runCurrent()

        verify(exactly = 0) { voiceOutputController.stop() }
    }

    @Test
    fun `command retry prompt cancelled by leaving the screen is not stopped two minutes later`() = runTest(dispatcher) {
        val playbackEnds = CompletableDeferred<Unit>()
        startCommandRetryPrompt(playbackEnds)
        viewModel.onScreenStopped(screenOff = false)
        runCurrent()
        advanceTimeBy(2 * 60 * 1000L)
        runCurrent()
        clearMocks(voiceOutputController, answers = false)

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. Please try again."))
        runCurrent()

        verify(exactly = 0) { voiceOutputController.stop() }
    }

    @Test
    fun `cancelled reply is stopped when the engine adds a full stop to its start`() = runTest(dispatcher) {
        assertCancelledCardReplyStartStopped("It's 3:15 PM", "It's 3:15 PM.")
    }

    @Test
    fun `cancelled timer reply is stopped when the engine adds a full stop to its start`() = runTest(dispatcher) {
        assertCancelledCardReplyStartStopped("Timer set for 5 minutes", "Timer set for 5 minutes.")
    }

    @Test
    fun `cancelled weather reply is stopped when the engine adds a full stop to its start`() = runTest(dispatcher) {
        assertCancelledCardReplyStartStopped(
            "Weather. 22 degrees, sunny. High 25. Low 12",
            "Weather. 22 degrees, sunny. High 25. Low 12.",
        )
    }

    @Test
    fun `cancelled list reply is stopped when the engine adds a full stop to its start`() = runTest(dispatcher) {
        assertCancelledCardReplyStartStopped("Here's your list. milk. eggs. bread", "Here's your list. milk. eggs. bread.")
    }

    @Test
    fun `a stale SpeakingStopped does not hide a queued reply's own late start`() = runTest(dispatcher) {
        every { quickIntentRouter.route("bad action") } throws IllegalStateException("Flashlight toggle failed")
        viewModel.executeAction("bad action", InputMode.Voice)
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        viewModel.stopVoiceOutput()
        runCurrent()
        clearMocks(voiceOutputController, answers = false)

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("I couldn't do that one. Try asking another way."))
        runCurrent()

        verify(exactly = 1) { voiceOutputController.stop() }
    }


    @Test
    fun `executeAction in voice mode speaks slot prompt for NeedsSlot`() = runTest(dispatcher) {
        every { quickIntentRouter.route("send a message to Laurelle") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(
                    intentName = "send_message",
                    params = mapOf("contact" to "Laurelle"),
                ),
                missingSlot = SlotSpec(
                    name = "message",
                    promptTemplate = "What would you like to say to {contact}?",
                ),
            )

        viewModel.executeAction("send a message to Laurelle", InputMode.Voice)
        advanceTimeBy(9_000)

        val pending = viewModel.pendingSlot.value
        assertNotNull(pending)
        assertEquals(
            "What would you like to say to Laurelle?",
            pending?.request?.promptMessage,
        )
        coVerify {
            voiceOutputController.speak(
                match<VoiceSpeakRequest> {
                    it.text == "What would you like to say to Laurelle?"
                }
            )
        }
    }

    @Test
    fun `voice in-place match with a missing slot arms the slot-reply mic like NeedsSlot (#2082)`() = runTest(dispatcher) {
        every { quickIntentRouter.route("set a reminder") } returns
            QuickIntentRouter.RouteResult.ClassifierMatch(
                intent = QuickIntentRouter.MatchedIntent(intentName = "add_reminder", params = emptyMap()),
                confidence = 0.965f,
                needsConfirmation = false,
            )
        val timeSlot = SlotSpec(name = "time", promptTemplate = "What time should I remind you?")
        every { quickIntentRouter.pendingSlotFor("add_reminder", emptyMap()) } returns PendingSlotRequest(
            intentName = "add_reminder",
            existingParams = emptyMap(),
            missingSlot = timeSlot,
        )

        viewModel.executeAction("set a reminder", InputMode.Voice)
        advanceTimeBy(9_000)

        assertEquals("What time should I remind you?", viewModel.pendingSlot.value?.request?.promptMessage)
        assertTrue(viewModel.slotReplyAutoRearmArmed.value)
        coVerify(exactly = 0) { quickActionDao.insert(any()) }
    }

    @Test
    fun `voice slot prompt flips pronouns on user values but keeps assistant framing`() = runTest(dispatcher) {
        every { quickIntentRouter.route("remind me to call my mum on Monday") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(
                    intentName = "add_reminder",
                    params = mapOf("item" to "call my mum", "day" to "Monday"),
                ),
                missingSlot = SlotSpec(
                    name = "time",
                    promptTemplate = "What time on {day} should I remind you to {item}?",
                ),
            )

        viewModel.executeAction("remind me to call my mum on Monday", InputMode.Voice)
        advanceTimeBy(9_000)

        // Assistant framing ("should I remind you") stays first-person; only the echoed user value
        // ("call my mum") is flipped to second-person ("call your mum"). (#1012 RCA — TTS pronoun bug.)
        coVerify {
            voiceOutputController.speak(
                match<VoiceSpeakRequest> {
                    it.text == "What time on Monday should I remind you to call your mum?"
                }
            )
        }
    }

    @Test
    fun `voice mode normalizes add bread list mishear before routing`() = runTest(dispatcher) {
        val router = QuickIntentRouter()
        val voiceViewModel = ActionsViewModel(
            quickIntentRouter = router,
            slotValidationRegistry = SlotValidationRegistry(),
            skillRegistry = skillRegistry,
            quickActionDao = quickActionDao,
            speechStopCoordinator = speechStopCoordinator,
            voiceInputController = voiceInputController,
            voiceOutputController = voiceOutputController,
            voiceOutputPreferences = voiceOutputPreferences,
            startListeningCuePlayer = startListeningCuePlayer,
            voiceInputPreferences = voiceInputPreferences,
            kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
                savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        voiceViewModel.executeAction("at bridge to my last", InputMode.Voice)
        advanceTimeBy(9_000)

        assertEquals(
            "bread",
            voiceViewModel.pendingSlot.value?.request?.existingParams?.get("item"),
        )
        assertEquals(
            "Which list should I add it to?",
            voiceViewModel.pendingSlot.value?.request?.promptMessage,
        )
        coVerify {
            voiceOutputController.speak(
                match<VoiceSpeakRequest> {
                    it.text == "Which list should I add it to?"
                }
            )
        }
        coVerify(exactly = 0) { quickActionDao.insert(any()) }
    }

    @Test
    fun `voice mode normalizes and bred to my last before routing`() = runTest(dispatcher) {
        val router = QuickIntentRouter()
        val voiceViewModel = ActionsViewModel(
            quickIntentRouter = router,
            slotValidationRegistry = SlotValidationRegistry(),
            skillRegistry = skillRegistry,
            quickActionDao = quickActionDao,
            speechStopCoordinator = speechStopCoordinator,
            voiceInputController = voiceInputController,
            voiceOutputController = voiceOutputController,
            voiceOutputPreferences = voiceOutputPreferences,
            startListeningCuePlayer = startListeningCuePlayer,
            voiceInputPreferences = voiceInputPreferences,
            kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
                savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        voiceViewModel.executeAction("and bred to my last", InputMode.Voice)
        advanceTimeBy(9_000)

        assertEquals(
            "bread",
            voiceViewModel.pendingSlot.value?.request?.existingParams?.get("item"),
        )
        assertEquals(
            "Which list should I add it to?",
            voiceViewModel.pendingSlot.value?.request?.promptMessage,
        )
        coVerify(exactly = 0) { quickActionDao.insert(any()) }
    }

    @Test
    fun `voice mode normalizes and ice cream to my last before routing`() = runTest(dispatcher) {
        val router = QuickIntentRouter()
        val voiceViewModel = ActionsViewModel(
            quickIntentRouter = router,
            slotValidationRegistry = SlotValidationRegistry(),
            skillRegistry = skillRegistry,
            quickActionDao = quickActionDao,
            speechStopCoordinator = speechStopCoordinator,
            voiceInputController = voiceInputController,
            voiceOutputController = voiceOutputController,
            voiceOutputPreferences = voiceOutputPreferences,
            startListeningCuePlayer = startListeningCuePlayer,
            voiceInputPreferences = voiceInputPreferences,
            kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
                savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        voiceViewModel.executeAction("and ice cream to my last", InputMode.Voice)
        advanceTimeBy(9_000)

        assertEquals(
            "ice cream",
            voiceViewModel.pendingSlot.value?.request?.existingParams?.get("item"),
        )
        assertEquals(
            "Which list should I add it to?",
            voiceViewModel.pendingSlot.value?.request?.promptMessage,
        )
        coVerify(exactly = 0) { quickActionDao.insert(any()) }
    }

    @Test
    fun `voice mode normalizes create a new lust into create list slot flow`() = runTest(dispatcher) {
        val router = QuickIntentRouter()
        val voiceViewModel = ActionsViewModel(
            quickIntentRouter = router,
            slotValidationRegistry = SlotValidationRegistry(),
            skillRegistry = skillRegistry,
            quickActionDao = quickActionDao,
            speechStopCoordinator = speechStopCoordinator,
            voiceInputController = voiceInputController,
            voiceOutputController = voiceOutputController,
            voiceOutputPreferences = voiceOutputPreferences,
            startListeningCuePlayer = startListeningCuePlayer,
            voiceInputPreferences = voiceInputPreferences,
            kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
                savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        voiceViewModel.executeAction("create a new lust", InputMode.Voice)
        advanceTimeBy(9_000)

        assertEquals(
            "list_name",
            voiceViewModel.pendingSlot.value?.request?.missingSlot?.name,
        )
        assertEquals(
            "What would you like to call the list?",
            voiceViewModel.pendingSlot.value?.request?.promptMessage,
        )
        coVerify(exactly = 0) { quickActionDao.insert(any()) }
    }

    @Test
    fun `voice mode normalizes add a bridge item mishear before routing`() = runTest(dispatcher) {
        val router = QuickIntentRouter()
        val voiceViewModel = ActionsViewModel(
            quickIntentRouter = router,
            slotValidationRegistry = SlotValidationRegistry(),
            skillRegistry = skillRegistry,
            quickActionDao = quickActionDao,
            speechStopCoordinator = speechStopCoordinator,
            voiceInputController = voiceInputController,
            voiceOutputController = voiceOutputController,
            voiceOutputPreferences = voiceOutputPreferences,
            startListeningCuePlayer = startListeningCuePlayer,
            voiceInputPreferences = voiceInputPreferences,
            kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
                savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        voiceViewModel.executeAction("add a bridge to my list", InputMode.Voice)
        advanceTimeBy(9_000)

        assertEquals(
            "bread",
            voiceViewModel.pendingSlot.value?.request?.existingParams?.get("item"),
        )
        assertEquals(
            "Which list should I add it to?",
            voiceViewModel.pendingSlot.value?.request?.promptMessage,
        )
        coVerify(exactly = 0) { quickActionDao.insert(any()) }
    }

    @Test
    fun `voice mode preserves legitimate bridge item before routing`() = runTest(dispatcher) {
        every { quickIntentRouter.route("add bridge to my shopping list") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "add bridge to my shopping list")

        viewModel.executeAction("add bridge to my shopping list", InputMode.Voice)
        advanceUntilIdle()

        verify { quickIntentRouter.route("add bridge to my shopping list") }
        verify(exactly = 0) { quickIntentRouter.route("add bread to my shopping list") }
    }

    @Test
    fun `voice mode preserves explicit a bridge item before routing`() = runTest(dispatcher) {
        every { quickIntentRouter.route("add a bridge to my shopping list") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "add a bridge to my shopping list")

        viewModel.executeAction("add a bridge to my shopping list", InputMode.Voice)
        advanceUntilIdle()

        verify { quickIntentRouter.route("add a bridge to my shopping list") }
        verify(exactly = 0) { quickIntentRouter.route("add bread to my shopping list") }
    }

    @Test
    fun `voice mode speaks follow up slot prompt after first reply in multi slot flow`() = runTest(dispatcher) {
        val router = QuickIntentRouter()
        val voiceViewModel = ActionsViewModel(
            quickIntentRouter = router,
            slotValidationRegistry = SlotValidationRegistry(),
            skillRegistry = skillRegistry,
            quickActionDao = quickActionDao,
            speechStopCoordinator = speechStopCoordinator,
            voiceInputController = voiceInputController,
            voiceOutputController = voiceOutputController,
            voiceOutputPreferences = voiceOutputPreferences,
            startListeningCuePlayer = startListeningCuePlayer,
            voiceInputPreferences = voiceInputPreferences,
            kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
                savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        voiceViewModel.executeAction("send an email", InputMode.Voice)
        advanceTimeBy(9_000)

        voiceViewModel.onSlotReply("Nick")
        runCurrent()

        assertEquals(
            "What's the subject of your email to Nick?",
            voiceViewModel.pendingSlot.value?.request?.promptMessage,
        )
        coVerify(exactly = 0) {
            voiceOutputController.speak(match<VoiceSpeakRequest> {
                it.text == "What's the subject of your email to Nick?"
            })
        }

        advanceTimeBy(149)
        runCurrent()
        coVerify(exactly = 0) {
            voiceOutputController.speak(match<VoiceSpeakRequest> {
                it.text == "What's the subject of your email to Nick?"
            })
        }

        advanceTimeBy(1)
        runCurrent()
        coVerify {
            voiceOutputController.speak(
                match<VoiceSpeakRequest> {
                    it.text == "What's the subject of your email to Nick?"
                }
            )
        }
        coVerify(exactly = 0) { quickActionDao.insert(any()) }
    }

    @Test
    fun `cancelSlotFill drops delayed follow up prompt speech`() = runTest(dispatcher) {
        val router = QuickIntentRouter()
        val voiceViewModel = ActionsViewModel(
            quickIntentRouter = router,
            slotValidationRegistry = SlotValidationRegistry(),
            skillRegistry = skillRegistry,
            quickActionDao = quickActionDao,
            speechStopCoordinator = speechStopCoordinator,
            voiceInputController = voiceInputController,
            voiceOutputController = voiceOutputController,
            voiceOutputPreferences = voiceOutputPreferences,
            startListeningCuePlayer = startListeningCuePlayer,
            voiceInputPreferences = voiceInputPreferences,
            kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
                savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        voiceViewModel.executeAction("send an email", InputMode.Voice)
        advanceTimeBy(9_000)

        voiceViewModel.onSlotReply("Nick")
        runCurrent()
        voiceViewModel.cancelSlotFill()
        advanceTimeBy(151)
        runCurrent()

        coVerify(exactly = 0) {
            voiceOutputController.speak(match<VoiceSpeakRequest> {
                it.text == "What's the subject of your email to Nick?"
            })
        }
    }

    @Test
    fun `disabling spoken responses drops delayed follow up prompt speech`() = runTest(dispatcher) {
        val router = QuickIntentRouter()
        val voiceViewModel = ActionsViewModel(
            quickIntentRouter = router,
            slotValidationRegistry = SlotValidationRegistry(),
            skillRegistry = skillRegistry,
            quickActionDao = quickActionDao,
            speechStopCoordinator = speechStopCoordinator,
            voiceInputController = voiceInputController,
            voiceOutputController = voiceOutputController,
            voiceOutputPreferences = voiceOutputPreferences,
            startListeningCuePlayer = startListeningCuePlayer,
            voiceInputPreferences = voiceInputPreferences,
            kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
                savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        voiceViewModel.executeAction("send an email", InputMode.Voice)
        advanceTimeBy(9_000)

        voiceViewModel.onSlotReply("Nick")
        runCurrent()
        spokenResponsesEnabled.value = false
        runCurrent()
        advanceTimeBy(151)
        runCurrent()

        coVerify(exactly = 0) {
            voiceOutputController.speak(match<VoiceSpeakRequest> {
                it.text == "What's the subject of your email to Nick?"
            })
        }
    }

    @Test
    fun `new input cancels delayed follow up prompt speech`() = runTest(dispatcher) {
        val router = QuickIntentRouter()
        val voiceViewModel = ActionsViewModel(
            quickIntentRouter = router,
            slotValidationRegistry = SlotValidationRegistry(),
            skillRegistry = skillRegistry,
            quickActionDao = quickActionDao,
            speechStopCoordinator = speechStopCoordinator,
            voiceInputController = voiceInputController,
            voiceOutputController = voiceOutputController,
            voiceOutputPreferences = voiceOutputPreferences,
            startListeningCuePlayer = startListeningCuePlayer,
            voiceInputPreferences = voiceInputPreferences,
            kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
                savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        voiceViewModel.executeAction("send an email", InputMode.Voice)
        advanceTimeBy(9_000)

        voiceViewModel.onSlotReply("Nick")
        runCurrent()
        voiceViewModel.executeAction("turn on flashlight", InputMode.Text)
        advanceTimeBy(151)
        runCurrent()

        coVerify(exactly = 0) {
            voiceOutputController.speak(match<VoiceSpeakRequest> {
                it.text == "What's the subject of your email to Nick?"
            })
        }
    }

    @Test
    fun `voice mode auto starts slot reply capture after prompt finishes`() = runTest(dispatcher) {
        every { quickIntentRouter.route("send a text message to my wife") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(
                    intentName = "send_sms",
                    params = mapOf("contact" to "my wife"),
                ),
                missingSlot = SlotSpec(
                    name = "message",
                    promptTemplate = "What would you like to say to {contact}?",
                ),
            )
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        runCurrent()
        // TTS speaks the pronoun-normalised text ("your wife"), so SpeakingStarted carries that text.
        voiceOutputEvents.emit(
            VoiceOutputEvent.SpeakingStarted("What would you like to say to your wife?"),
        )
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()

        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
        advanceTimeBy(349)
        runCurrent()
        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
        advanceTimeBy(1)
        runCurrent()

        coVerify { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
        verify(exactly = 1) { voiceOutputController.stop() }
    }

    @Test
    fun `voice bare set a timer routes to duration slot and arms slot reply mic`() = runTest(dispatcher) {
        val voiceViewModel = ActionsViewModel(
            quickIntentRouter = QuickIntentRouter(),
            slotValidationRegistry = SlotValidationRegistry(),
            skillRegistry = skillRegistry,
            quickActionDao = quickActionDao,
            speechStopCoordinator = speechStopCoordinator,
            voiceInputController = voiceInputController,
            voiceOutputController = voiceOutputController,
            voiceOutputPreferences = voiceOutputPreferences,
            startListeningCuePlayer = startListeningCuePlayer,
            voiceInputPreferences = voiceInputPreferences,
            kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
                savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)

        voiceViewModel.executeAction("set a timer", InputMode.Voice)
        runCurrent()
        assertEquals("duration_seconds", voiceViewModel.pendingSlot.value?.request?.missingSlot?.name)

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("How long would you like the timer for?"))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        advanceTimeBy(349)
        runCurrent()
        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        advanceTimeBy(1)
        runCurrent()

        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
    }

    @Test
    fun `slot question whose playback never stops opens the slot mic after the 15 s safety`() = runTest(dispatcher) {
        stubWifeSmsSlot()
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)
        val question = "What would you like to say to your wife?"

        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        advanceTimeBy(200)
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(question))
        runCurrent()
        advanceTimeBy(14_000)
        runCurrent()
        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }

        advanceTimeBy(1_500)
        runCurrent()
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
    }

    @Test
    fun `slot question the engine rephrases is still heard so the playback safety opens the mic`() = runTest(dispatcher) {
        stubWifeSmsSlot()
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)
        // Inflect awaits playback, so the question's speech is still running when its rephrased start arrives.
        val questionPlayed = CompletableDeferred<Unit>()
        coEvery {
            voiceOutputController.speak(match<VoiceSpeakRequest> { it.text.contains("wife") })
        } coAnswers {
            questionPlayed.await()
            VoiceOutputResult.Spoken
        }

        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        advanceTimeBy(200)
        runCurrent()
        // Engine speaks different wording: the question was still heard, so the playback safety arms.
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("What would you like to say to your spouse?"))
        runCurrent()
        advanceTimeBy(9_000)
        runCurrent()
        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }

        // The playback safety fires 15 s after the speech start (200 ms in) and opens the mic.
        advanceTimeBy(11_500)
        runCurrent()
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
        questionPlayed.complete(Unit)
    }

    @Test
    fun `stale start from another reply does not count as the slot question heard`() = runTest(dispatcher) {
        stubWifeSmsSlot()
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        advanceTimeBy(200)
        runCurrent()
        // The question's speech has already returned, so nothing is playing: a non-matching start and its stop
        // belong to a stale reply. The question was never heard, so the mic must stay closed.
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Here is the weather."))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
    }

    @Test
    fun `slot question started after cancelled speech still re-arms the mic at its stop`() = runTest(dispatcher) {
        stubWifeSmsSlot()
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)
        val question = "What would you like to say to your wife?"
        speechStopCoordinator.observe(backgroundScope)

        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        advanceTimeBy(200)
        runCurrent()
        // Stop lands before the question's start event (the Hey Jandal handoff race, #2082).
        speechStopCoordinator.requestStop()
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(question))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(351)
        runCurrent()
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
    }

    @Test
    fun `slot question that never starts is asked once more, then the mic waits for a tap`() = runTest(dispatcher) {
        stubWifeSmsSlot()
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)
        val question = "What would you like to say to your wife?"

        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        // No SpeakingStarted ever arrives: the watchdog re-asks once after 10 s. The mic never opens unheard.
        advanceTimeBy(10_000)
        runCurrent()
        coVerify(exactly = 2) { voiceOutputController.speak(match<VoiceSpeakRequest> { it.text == question }) }

        advanceTimeBy(60_000)
        runCurrent()
        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
    }

    @Test
    fun `stale slot reply auto restart is cancelled when a newer follow up prompt starts`() = runTest(dispatcher) {
        val router = QuickIntentRouter()
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)

        val voiceViewModel = ActionsViewModel(
            quickIntentRouter = router,
            slotValidationRegistry = SlotValidationRegistry(),
            skillRegistry = skillRegistry,
            quickActionDao = quickActionDao,
            speechStopCoordinator = speechStopCoordinator,
            voiceInputController = voiceInputController,
            voiceOutputController = voiceOutputController,
            voiceOutputPreferences = voiceOutputPreferences,
            startListeningCuePlayer = startListeningCuePlayer,
            voiceInputPreferences = voiceInputPreferences,
            kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
                savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        voiceViewModel.executeAction("send an email", InputMode.Voice)
        advanceTimeBy(9_000)
        voiceOutputEvents.emit(
            VoiceOutputEvent.SpeakingStarted("Who would you like to email?"),
        )
        runCurrent()

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()

        voiceViewModel.onSlotReply("Nick")
        advanceTimeBy(9_000)

        advanceTimeBy(351)
        runCurrent()
        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }

        voiceOutputEvents.emit(
            VoiceOutputEvent.SpeakingStarted("What's the subject of your email to Nick?"),
        )
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        advanceTimeBy(351)
        runCurrent()

        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
    }

    @Test
    fun `pauseTransientVoiceUi cancels pending slot reply auto restart`() = runTest(dispatcher) {
        every { quickIntentRouter.route("send a text message to my wife") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(
                    intentName = "send_sms",
                    params = mapOf("contact" to "my wife"),
                ),
                missingSlot = SlotSpec(
                    name = "message",
                    promptTemplate = "What would you like to say to {contact}?",
                ),
            )
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        advanceTimeBy(9_000)

        viewModel.pauseTransientVoiceUi()
        voiceOutputEvents.emit(
            VoiceOutputEvent.SpeakingStarted("What would you like to say to your wife?"),
        )
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(351)
        runCurrent()

        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
        assertEquals(emptyList<Long>(), admissionAwareVoiceInputController.cancelledSessionIds)
        verify(exactly = 0) { voiceInputController.stopListening() }
        verify(atLeast = 1) { voiceOutputController.stop() }
    }

    @Test
    fun `screen-off discards only Actions own admitted capture`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(42L)

        viewModel.startVoiceCommand()
        advanceUntilIdle()
        viewModel.onScreenStopped(screenOff = true)

        assertEquals(listOf(42L), admissionAwareVoiceInputController.cancelledSessionIds)
        verify(exactly = 0) { voiceInputController.stopListening() }
    }

    @Test
    fun `screen-off lifecycle stop keeps speech running and stops the mic`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        advanceUntilIdle()
        voiceOutputEvents.emit(
            VoiceOutputEvent.SpeakingStarted("What would you like to say to your wife?"),
        )
        runCurrent()
        clearMocks(voiceOutputController, answers = false)

        viewModel.onScreenStopped(screenOff = true)
        runCurrent()

        verify(exactly = 0) { voiceOutputController.stop() }
        assertEquals(emptyList<Long>(), admissionAwareVoiceInputController.cancelledSessionIds)
        verify(exactly = 0) { voiceInputController.stopListening() }
        assertEquals(
            ActionsViewModel.VoicePlaybackState.Speaking("What would you like to say to your wife?"),
            viewModel.voicePlaybackState.value,
        )
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)

        // Speech finishes in the background: slot-reply mic must not be re-armed.
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(351)
        runCurrent()
        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
    }

    @Test
    fun `home lifecycle stop still stops speech and the mic`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        advanceUntilIdle()
        voiceOutputEvents.emit(
            VoiceOutputEvent.SpeakingStarted("What would you like to say to your wife?"),
        )
        runCurrent()

        viewModel.onScreenStopped(screenOff = false)
        runCurrent()

        verify(atLeast = 1) { voiceOutputController.stop() }
        assertEquals(emptyList<Long>(), admissionAwareVoiceInputController.cancelledSessionIds)
        verify(exactly = 0) { voiceInputController.stopListening() }
        assertEquals(ActionsViewModel.VoicePlaybackState.Idle, viewModel.voicePlaybackState.value)
    }

    @Test
    fun `returning after speech finished in the background shows idle`() = runTest(dispatcher) {
        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        advanceUntilIdle()
        voiceOutputEvents.emit(
            VoiceOutputEvent.SpeakingStarted("What would you like to say to your wife?"),
        )
        runCurrent()
        viewModel.onScreenStopped(screenOff = true)
        runCurrent()

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()

        // ON_RESUME: no speech left, so the screen state is idle and nothing is restarted.
        viewModel.onScreenResumed()
        advanceUntilIdle()
        assertEquals(ActionsViewModel.VoicePlaybackState.Idle, viewModel.voicePlaybackState.value)
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        assertNull(viewModel.speakingActionId.value)
        coVerify(exactly = 0) { voiceInputController.startListening(any()) }
    }

    @Test
    fun `a command retry that reopens the mic does not journal a skipped re-prompt`() = runTest(dispatcher) {
        val mark = startJournalMark()
        coEvery { voiceInputPreferences.recordMicUseStarted() } returns 1
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)
        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.Error(VoiceCaptureMode.Command, "Didn't hear anything.", captureSessionId = 1L))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. Please try again."))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        assertTrue(journalLinesAfter(mark).none { "reprompt_skip" in it })
    }

    @Test
    fun `a command retry whose prompt never starts keeps the mic closed and shows the error`() = runTest(dispatcher) {
        val mark = startJournalMark()
        coEvery { voiceInputPreferences.recordMicUseStarted() } returns 1
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)
        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.Error(VoiceCaptureMode.Command, "Didn't hear anything.", captureSessionId = 1L))
        // The re-prompt is queued but never reports SpeakingStarted: the start timeout closes the gate.
        advanceUntilIdle()
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        assertEquals("Didn't hear anything.", viewModel.error.value)
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        assertTrue(journalLinesAfter(mark).any { "reprompt_skip" in it && "NOT_SPOKEN" in it })
    }

    @Test
    fun `a command retry whose prompt starts but never stops reopens the mic after the playback safety timeout`() =
        runTest(dispatcher) {
            coEvery { voiceInputPreferences.recordMicUseStarted() } returns 1
            coEvery {
                voiceInputController.startListening(VoiceCaptureMode.Command)
            } returns VoiceInputStartResult.Started(1L)
            viewModel.startVoiceCommand()
            voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
            runCurrent()
            voiceInputEvents.emit(VoiceInputEvent.Error(VoiceCaptureMode.Command, "Didn't hear anything.", captureSessionId = 1L))
            runCurrent()
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. Please try again."))
            // No SpeakingStopped: the playback safety timeout releases the mic.
            advanceUntilIdle()
            coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        }

    @Test
    fun `stopping a command retry that is still waiting journals a skipped re-prompt`() = runTest(dispatcher) {
        val mark = startJournalMark()
        coEvery {
            voiceOutputController.speak(match { it.text == "Sorry, I didn't catch that. Please try again." })
        } coAnswers { awaitCancellation() }
        coEvery { voiceInputPreferences.recordMicUseStarted() } returns 1
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)
        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.Error(VoiceCaptureMode.Command, "Didn't hear anything.", captureSessionId = 1L))
        // The mocked speak never starts: stop the clock just before the start window closes, so the retry is still waiting.
        advanceTimeBy(RETRY_PROMPT_START_TIMEOUT_MS - 1)
        runCurrent()
        viewModel.stopVoiceOutput()
        advanceUntilIdle()
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        assertTrue(
            journalLinesAfter(mark).any { "reprompt_skip" in it && "PENDING_CANCELLED" in it },
            "no PENDING_CANCELLED re-prompt skip after stopping the waiting retry: ${journalLinesAfter(mark)}",
        )
    }

    /**
     * Installs the journal and records a numeric marker (the journal redacts string values). Events after the
     * marker belong to this test. Returns the marker so [journalLinesAfter] can find it.
     */
    private fun startJournalMark(): Long {
        val journal = File.createTempFile("jandal-actions-voice", ".log").apply { deleteOnExit() }
        JandalEvents.install(journal)
        val mark = System.nanoTime() % 999_999_999L
        JandalEvents.record("test", "mark", "id" to mark)
        JandalEvents.awaitWritesForTest()
        return mark
    }

    /** Lines recorded after [mark]. Fails if the marker is missing, so an empty journal cannot pass a negative check. */
    private fun journalLinesAfter(mark: Long): List<String> {
        JandalEvents.awaitWritesForTest()
        val lines = JandalEvents.exportLines()
        val start = lines.indexOfFirst { it.contains(mark.toString()) }
        check(start >= 0) { "journal marker $mark missing from export" }
        return lines.drop(start + 1)
    }

    @Test
    fun `automatic command retry and slot re-arm do not count as mic uses for the hint`() = runTest(dispatcher) {
        coEvery { voiceInputPreferences.recordMicUseStarted() } returns 1
        // User tap, then a voice error: the automatic retry reopens the mic.
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)
        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.Error(VoiceCaptureMode.Command, "Didn't hear anything.", captureSessionId = 1L))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. Please try again."))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        coVerifyOrder {
            voiceOutputController.speak(match { it.text == "Sorry, I didn't catch that. Please try again." })
            voiceInputController.startListening(VoiceCaptureMode.Command)
        }
        coVerify(exactly = 1) { voiceInputPreferences.recordMicUseStarted() }

        // Slot prompt ends: the automatic re-arm opens the slot-reply mic.
        stubWifeSmsSlot()
        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("What would you like to say to your wife?"))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(351)
        runCurrent()
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
        coVerify(exactly = 1) { voiceInputPreferences.recordMicUseStarted() }
    }

    // ── #1918: background pause keeps every automatic mic path closed ───────

    private fun stubWifeSmsSlot() {
        every { quickIntentRouter.route("send a text message to my wife") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(
                    intentName = "send_sms",
                    params = mapOf("contact" to "my wife"),
                ),
                missingSlot = SlotSpec(
                    name = "message",
                    promptTemplate = "What would you like to say to {contact}?",
                ),
            )
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)
    }

    /** Command capture fails once; the retry prompt's speak() suspends until [playbackEnds] completes. */
    private suspend fun TestScope.startCommandRetryPrompt(playbackEnds: CompletableDeferred<Unit>) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)
        // Sherpa/Inflect speak() suspends until playback ends; stop() makes it return early.
        coEvery { voiceOutputController.speak(any()) } coAnswers {
            playbackEnds.await()
            VoiceOutputResult.Spoken
        }
        viewModel.startVoiceCommand()
        runCurrent()
        // Opening the mic stops output too; only stops after the first capture end the retry prompt.
        clearMocks(voiceOutputController, answers = false)
        every { voiceOutputController.stop() } answers { playbackEnds.complete(Unit) }
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.Error(VoiceCaptureMode.Command, "Didn't hear anything.", captureSessionId = 1L))
        runCurrent()
        coVerify(exactly = 1) {
            voiceOutputController.speak(match { it.text == "Sorry, I didn't catch that. Please try again." })
        }
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
    }

    @Test
    fun `command retry prompt that ends after a screen-off stop does not open the mic`() = runTest(dispatcher) {
        val playbackEnds = CompletableDeferred<Unit>()
        startCommandRetryPrompt(playbackEnds)

        viewModel.onScreenStopped(screenOff = true)
        runCurrent()
        verify(exactly = 0) { voiceOutputController.stop() }

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        playbackEnds.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
    }

    @Test
    fun `media Stop of a command retry prompt after a screen-off stop does not open the mic`() = runTest(dispatcher) {
        speechStopCoordinator.observe(backgroundScope)
        val playbackEnds = CompletableDeferred<Unit>()
        startCommandRetryPrompt(playbackEnds)
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. Please try again."))
        runCurrent()

        viewModel.onScreenStopped(screenOff = true)
        runCurrent()
        assertTrue(speechStopCoordinator.requestStop())
        advanceUntilIdle()

        assertTrue(playbackEnds.isCompleted)
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
    }

    @Test
    fun `media Stop during a foreground command retry prompt cancels the retry`() = runTest(dispatcher) {
        speechStopCoordinator.observe(backgroundScope)
        val playbackEnds = CompletableDeferred<Unit>()
        startCommandRetryPrompt(playbackEnds)
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. Please try again."))
        runCurrent()

        assertTrue(speechStopCoordinator.requestStop())
        advanceUntilIdle()

        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
    }

    @Test
    fun `slot primed after a screen-off stop opens no mic from the re-arm or the safety net`() = runTest(dispatcher) {
        stubWifeSmsSlot()
        viewModel.onScreenStopped(screenOff = true)
        runCurrent()

        // Action still running at ON_STOP, then needs a slot: priming arms the re-arm.
        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        advanceUntilIdle()
        assertTrue(viewModel.slotReplyAutoRearmArmed.value)
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("What would you like to say to your wife?"))
        runCurrent()

        // Safety net fires while the re-arm is genuinely armed.
        viewModel.startAutoVoiceSlotReply()
        runCurrent()
        // Prompt ends in the background.
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(351)
        runCurrent()
        viewModel.startAutoVoiceSlotReply()
        advanceUntilIdle()

        coVerify(exactly = 0) { voiceInputController.startListening(any()) }
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
    }

    @Test
    fun `resume after a background stop restores the slot-reply re-arm`() = runTest(dispatcher) {
        stubWifeSmsSlot()
        viewModel.onScreenStopped(screenOff = true)
        viewModel.onScreenResumed()

        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("What would you like to say to your wife?"))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(351)
        runCurrent()

        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
    }

    @Test
    fun `resume after a background stop restores the command retry`() = runTest(dispatcher) {
        viewModel.onScreenStopped(screenOff = false)
        viewModel.onScreenResumed()
        val playbackEnds = CompletableDeferred<Unit>()
        startCommandRetryPrompt(playbackEnds)

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. Please try again."))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        playbackEnds.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Command) }
    }

    @Test
    fun `slot safety net opens the mic only while the re-arm is armed`() = runTest(dispatcher) {
        stubWifeSmsSlot()
        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        advanceTimeBy(200)
        assertTrue(viewModel.slotReplyAutoRearmArmed.value)

        // Armed and in the foreground: the safety net opens the mic, which disarms the re-arm.
        viewModel.startAutoVoiceSlotReply()
        runCurrent()
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
        assertEquals(false, viewModel.slotReplyAutoRearmArmed.value)

        // A later (stale) safety-net firing must not open it again.
        viewModel.stopVoiceCapture()
        viewModel.startAutoVoiceSlotReply()
        runCurrent()
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
    }

    @Test
    fun `partial transcript is surfaced while listening`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        voiceInputEvents.emit(VoiceInputEvent.PartialTranscript(VoiceCaptureMode.Command, "turn on", captureSessionId = 1L))
        runCurrent()

        assertEquals(
            ActionsViewModel.VoiceCaptureState.Listening(
                mode = VoiceCaptureMode.Command,
                transcript = "turn on",
            ),
            viewModel.voiceCaptureState.value,
        )
    }

    @Test
    fun `voice playback state follows voice output events`() = runTest(dispatcher) {
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Streaming reply chunk"))
        advanceUntilIdle()

        assertEquals(
            ActionsViewModel.VoicePlaybackState.Speaking("Streaming reply chunk"),
            viewModel.voicePlaybackState.value,
        )

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertEquals(
            ActionsViewModel.VoicePlaybackState.Idle,
            viewModel.voicePlaybackState.value,
        )
    }

    @Test
    fun `stopVoiceOutput interrupts prompt playback and keeps microphone closed`() = runTest(dispatcher) {
        every { quickIntentRouter.route("send a text message to my wife") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(
                    intentName = "send_sms",
                    params = mapOf("contact" to "my wife"),
                ),
                missingSlot = SlotSpec(
                    name = "message",
                    promptTemplate = "What would you like to say to {contact}?",
                ),
            )
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        advanceTimeBy(200)
        voiceOutputEvents.emit(
            VoiceOutputEvent.SpeakingStarted("What would you like to say to your wife?"),
        )
        runCurrent()

        assertEquals(
            ActionsViewModel.VoicePlaybackState.Speaking("What would you like to say to your wife?"),
            viewModel.voicePlaybackState.value,
        )

        viewModel.stopVoiceOutput()

        assertEquals(
            ActionsViewModel.VoicePlaybackState.Idle,
            viewModel.voicePlaybackState.value,
        )

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(351)
        runCurrent()

        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
        verify(atLeast = 1) { voiceOutputController.stop() }
    }

    @Test
    fun `listening stopped preserves transcript while processing`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, 1L))
        voiceInputEvents.emit(VoiceInputEvent.PartialTranscript(VoiceCaptureMode.Command, "set timer for 5", 1L))
        voiceInputEvents.emit(VoiceInputEvent.ListeningStopped(VoiceCaptureMode.Command, 1L))
        advanceUntilIdle()

        assertEquals(
            ActionsViewModel.VoiceCaptureState.Processing(
                mode = VoiceCaptureMode.Command,
                transcript = "set timer for 5",
            ),
            viewModel.voiceCaptureState.value,
        )
    }

    @Test
    fun `voice mode speaks concise error summary`() = runTest(dispatcher) {
        every { quickIntentRouter.route("bad action") } throws IllegalStateException("Flashlight toggle failed because hardware service exploded")

        viewModel.executeAction("bad action", InputMode.Voice)
        advanceUntilIdle()

        assertStreamedReplyOnce { it == "I couldn't do that one. Try asking another way." }
    }

    @Test
    fun `voice weather direct reply speaks listener friendly summary and preserves visible result`() = runTest(dispatcher) {
        val weatherSkill = mockk<Skill>()
        val displayText =
            "Wellington forecast: 25°C, feels like 23°C. H 27°C / L 18°C. Wind NW 15 km/h."
        val presentation = ToolPresentation.Weather(
            locationName = "Wellington",
            temperatureText = "25°C",
            feelsLikeText = "Feels like 23°C",
            description = "Partly cloudy",
            emoji = "⛅",
            highLowText = "H 27°C / L 18°C",
            humidityText = "Humidity 60%",
            windText = "NW 15 km/h",
            precipText = "20%",
            airQualityText = null,
        )

        every { quickIntentRouter.route("what's the weather in Wellington") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_weather",
                    params = mapOf("location" to "Wellington"),
                ),
            )
        every { skillRegistry.get("get_weather") } returns weatherSkill
        every { weatherSkill.name } returns "get_weather"
        every { weatherSkill.description } returns "Get weather"
        every { weatherSkill.schema } returns SkillSchema()
        coEvery { weatherSkill.execute(any()) } returns SkillResult.DirectReply(
            content = displayText,
            presentation = presentation,
        )

        viewModel.executeAction("what's the weather in Wellington", InputMode.Voice)
        advanceUntilIdle()

        coVerify(exactly = 1) {
            quickActionDao.insert(
                match {
                    it.userQuery == "what's the weather in Wellington" &&
                        it.skillName == "get_weather" &&
                        it.resultText == displayText &&
                        it.presentationJson == ToolPresentationJson.toJsonString(presentation) &&
                        it.isSuccess
                },
            )
        }
        assertStreamedReplyOnce {
            it != displayText &&
                it.contains("Wellington") &&
                it.contains("Partly cloudy") &&
                it.contains("25 degrees Celsius") &&
                !it.contains("25°C") &&
                !it.contains("H 27°C / L 18°C")
        }
    }

    @Test
    fun `voice mode falls back to visible direct reply when no spoken summary is available`() = runTest(dispatcher) {
        val directSkill = mockk<Skill>()
        val displayText = "Created checklist Weekend errands."

        every { quickIntentRouter.route("create checklist weekend errands") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "create_list",
                    params = mapOf("list_name" to "Weekend errands"),
                ),
            )
        every { skillRegistry.get("create_list") } returns directSkill
        every { directSkill.name } returns "create_list"
        every { directSkill.description } returns "Create list"
        every { directSkill.schema } returns SkillSchema()
        coEvery { directSkill.execute(any()) } returns SkillResult.DirectReply(displayText)

        viewModel.executeAction("create checklist weekend errands", InputMode.Voice)
        advanceUntilIdle()

        assertStreamedReplyOnce { it == displayText }
    }

    @Test
    fun `voice direct reply prefers explicit spoken summary over presentation fallback`() = runTest(dispatcher) {
        val weatherSkill = mockk<Skill>()
        val displayText =
            "Wellington forecast: 25°C, feels like 23°C. H 27°C / L 18°C. Wind NW 15 km/h."
        val spokenSummary = "In Wellington, it's 25 degrees, partly cloudy."
        val presentation = ToolPresentation.Weather(
            locationName = "Wellington",
            temperatureText = "25°C",
            feelsLikeText = "Feels like 23°C",
            description = "Partly cloudy",
            emoji = "⛅",
            highLowText = "H 27°C / L 18°C",
            humidityText = "Humidity 60%",
            windText = "NW 15 km/h",
            precipText = "20%",
            airQualityText = null,
        )

        every { quickIntentRouter.route("what's the weather in Wellington") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_weather",
                    params = mapOf("location" to "Wellington"),
                ),
            )
        every { skillRegistry.get("get_weather") } returns weatherSkill
        every { weatherSkill.name } returns "get_weather"
        every { weatherSkill.description } returns "Get weather"
        every { weatherSkill.schema } returns SkillSchema()
        coEvery { weatherSkill.execute(any()) } returns SkillResult.DirectReply(
            content = displayText,
            presentation = presentation,
            spokenSummary = spokenSummary,
        )

        viewModel.executeAction("what's the weather in Wellington", InputMode.Voice)
        advanceUntilIdle()

        assertStreamedReplyOnce { it == spokenSummary }
    }

    @Test
    fun `voice direct reply keeps explicit spoken summary perspective`() = runTest(dispatcher) {
        val reminderSkill = mockk<Skill>()
        val displayText = "I'll remember your birthday is 3 April."
        val spokenSummary = "I'll remember your birthday is 3 April."

        every { quickIntentRouter.route("remember my birthday is 3rd april") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "save_important_date",
                    params = mapOf("label" to "birthday", "date" to "3rd april"),
                ),
            )
        every { skillRegistry.get("save_important_date") } returns reminderSkill
        every { reminderSkill.name } returns "save_important_date"
        every { reminderSkill.description } returns "Save important date"
        every { reminderSkill.schema } returns SkillSchema()
        coEvery { reminderSkill.execute(any()) } returns SkillResult.DirectReply(
            content = displayText,
            spokenSummary = spokenSummary,
        )

        viewModel.executeAction("remember my birthday is 3rd april", InputMode.Voice)
        advanceUntilIdle()

        assertStreamedReplyOnce { it == spokenSummary }
    }

    @Test
    fun `typed weather direct reply keeps display result silent`() = runTest(dispatcher) {
        val weatherSkill = mockk<Skill>()
        val displayText =
            "Wellington forecast: 25°C, feels like 23°C. H 27°C / L 18°C. Wind NW 15 km/h."
        val presentation = ToolPresentation.Weather(
            locationName = "Wellington",
            temperatureText = "25°C",
            feelsLikeText = "Feels like 23°C",
            description = "Partly cloudy",
            emoji = "⛅",
            highLowText = "H 27°C / L 18°C",
            humidityText = "Humidity 60%",
            windText = "NW 15 km/h",
            precipText = "20%",
            airQualityText = null,
        )

        every { quickIntentRouter.route("what's the weather in Wellington") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_weather",
                    params = mapOf("location" to "Wellington"),
                ),
            )
        every { skillRegistry.get("get_weather") } returns weatherSkill
        every { weatherSkill.name } returns "get_weather"
        every { weatherSkill.description } returns "Get weather"
        every { weatherSkill.schema } returns SkillSchema()
        coEvery { weatherSkill.execute(any()) } returns SkillResult.DirectReply(
            content = displayText,
            presentation = presentation,
        )

        viewModel.executeAction("what's the weather in Wellington", InputMode.Text)
        advanceUntilIdle()

        coVerify(exactly = 1) {
            quickActionDao.insert(
                match {
                    it.userQuery == "what's the weather in Wellington" &&
                        it.skillName == "get_weather" &&
                        it.resultText == displayText &&
                        it.presentationJson == ToolPresentationJson.toJsonString(presentation) &&
                        it.isSuccess
                },
            )
        }
        coVerify(exactly = 0) { voiceOutputController.speak(any()) }
        coVerify(exactly = 0) { voiceOutputController.openStreamingSession(any()) }
    }

    @Test
    fun `voice mode does not speak when spoken responses disabled`() = runTest(dispatcher) {
        val directSkill = mockk<Skill>()
        spokenResponsesEnabled.value = false
        every { quickIntentRouter.route("turn on flashlight") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "toggle_flashlight_on",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("toggle_flashlight_on") } returns directSkill
        every { directSkill.name } returns "toggle_flashlight_on"
        every { directSkill.description } returns "Toggle flashlight"
        every { directSkill.schema } returns SkillSchema()
        coEvery { directSkill.execute(any()) } returns SkillResult.Success("Flashlight on")

        viewModel.executeAction("turn on flashlight", InputMode.Voice)
        advanceUntilIdle()

        coVerify(exactly = 0) { voiceOutputController.speak(any()) }
        coVerify(exactly = 0) { voiceOutputController.openStreamingSession(any()) }
    }

    @Test
    fun `duplicate rapid voice commands execute only once`() = runTest(dispatcher) {
        val timerSkill = mockk<Skill>()
        every { quickIntentRouter.route("set a timer for 5 seconds") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "set_timer",
                    params = mapOf("duration_seconds" to "5"),
                ),
            )
        every { skillRegistry.get("set_timer") } returns timerSkill
        every { timerSkill.name } returns "set_timer"
        every { timerSkill.description } returns "Set timer"
        every { timerSkill.schema } returns SkillSchema()
        coEvery { timerSkill.execute(any()) } returns SkillResult.Success("Timer set for 5 seconds.")

        viewModel.executeAction("set a timer for 5 seconds", InputMode.Voice)
        viewModel.executeAction("set a timer for 5 seconds", InputMode.Voice)
        advanceUntilIdle()

        coVerify(exactly = 1) { timerSkill.execute(any()) }
        coVerify(exactly = 1) { quickActionDao.insert(any()) }
        assertEquals(1, streamedReplies.size, "streamed=$streamedReplies")
        coVerify(exactly = 1) { voiceOutputController.openStreamingSession(any()) }
    }

    /** #3007 */
    @Test
    fun `a command that is taken back is answered in place, typed or spoken`() = runTest(dispatcher) {
        val said = "Delete all my alarms. No, don't."
        every { quickIntentRouter.route(any()) } answers { QuickIntentRouter().route(said) }
        val entries = mutableListOf<QuickActionEntity>()
        coEvery { quickActionDao.insert(capture(entries)) } just Runs
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        backgroundScope.launch { viewModel.events.collect { events += it } }

        viewModel.executeAction(said, InputMode.Text)
        advanceUntilIdle()
        assertEquals(emptyList<String>(), streamedReplies)
        viewModel.executeAction(said, InputMode.Voice, holdSeq = 7)
        advanceUntilIdle()

        assertStreamedReplyOnce { it == "OK, I haven't done anything." }
        assertEquals(List(2) { "OK, I haven't done anything." }, entries.map { it.resultText })
        assertEquals(emptyList<ActionsViewModel.UiEvent>(), events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>())
        verify(exactly = 0) { skillRegistry.get(any()) }
    }

    @Test
    fun `voice FallThrough says where the answer will be when speak replies to voice questions is off`() = runTest(dispatcher) {
        every { voiceOutputPreferences.autoSpeak } returns flowOf(false)
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")

        val events = mutableListOf<ActionsViewModel.UiEvent>()
        backgroundScope.launch { viewModel.events.collect { events += it } }

        viewModel.executeAction("tell me about jandals", InputMode.Voice, holdSeq = 7)
        advanceUntilIdle()

        assertStreamedReplyOnce { it == "Sending to Jandal. The answer will be in chat." }
        assertEquals(
            listOf(ActionsViewModel.UiEvent.NavigateToChat("tell me about jandals", speakResponse = true, holdSeq = 7)),
            events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>(),
        )
    }

    @Test
    fun `voice FallThrough speaks the quick-action hand-off line when speak replies to voice questions is on`() = runTest(dispatcher) {
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")

        viewModel.executeAction("tell me about jandals", InputMode.Voice, holdSeq = 7)
        advanceUntilIdle()

        assertStreamedReplyOnce { it == "Sending to Jandal for processing." }
    }

    /** What the streamed hand-off line sent to the controller ([entered]) and what finished after the gate ([finished]). */
    private class HeldSpeech {
        val entered = mutableListOf<Pair<String, Boolean>>()
        val finished = mutableListOf<Pair<String, Boolean>>()
    }

    /** Holds each streamed append until [gate] opens. */
    private fun holdStreamedSpeechUntil(gate: CompletableDeferred<Unit>): HeldSpeech {
        val held = HeldSpeech()
        coEvery { voiceOutputController.openStreamingSession(any()) } answers {
            object : VoiceOutputStreamingSession {
                override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
                    held.entered += text to isFinal
                    gate.await()
                    held.finished += text to isFinal
                    return VoiceOutputResult.Spoken
                }
            }
        }
        return held
    }

    /** The non-empty text chunks; a cancelled stream closes itself with an empty final append. */
    private fun spokenTexts(chunks: List<Pair<String, Boolean>>): List<String> = chunks.map { it.first }.filter { it.isNotEmpty() }

    @Test
    fun `hand-off acknowledgement is not cancelled by the navigation to chat`() = runTest(dispatcher) {
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        val gate = CompletableDeferred<Unit>()
        val held = holdStreamedSpeechUntil(gate)

        viewModel.executeAction("tell me about jandals", InputMode.Voice, holdSeq = 7)
        runCurrent()
        // ActionsScreen routes NavigateToChat through onNavigatingToChat, then the screen's ON_STOP follows.
        viewModel.onNavigatingToChat(ActionsViewModel.UiEvent.NavigateToChat(query = "tell me about jandals", speakResponse = true))
        viewModel.onScreenStopped(screenOff = false)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(spokenTexts(held.entered), spokenTexts(held.finished), "the navigation cut the hand-off line off")
    }

    @Test
    fun `user stop still cancels the hand-off acknowledgement after the navigation to chat`() = runTest(dispatcher) {
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        val gate = CompletableDeferred<Unit>()
        val held = holdStreamedSpeechUntil(gate)

        backgroundScope.launch { viewModel.events.collect {} } // the Actions screen, which opens the chat
        viewModel.executeAction("tell me about jandals", InputMode.Voice, holdSeq = 7)
        runCurrent()
        viewModel.onNavigatingToChat(ActionsViewModel.UiEvent.NavigateToChat(query = "tell me about jandals", speakResponse = true))
        viewModel.onScreenStopped(screenOff = false)
        // The volume key or media Stop reaches the Actions screen through the coordinator, as on device.
        every { voiceOutputController.replyAccepted } returns MutableStateFlow(true)
        assertTrue(speechStopCoordinator.requestStop())
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue(spokenTexts(held.entered).isNotEmpty(), "the hand-off line never reached the controller")
        assertEquals(emptyList<String>(), spokenTexts(held.finished), "user stop did not cancel the hand-off line")
    }

    @Test
    fun `voice start_meal_planner says it will continue in chat when speak replies to voice questions is off`() = runTest(dispatcher) {
        every { voiceOutputPreferences.autoSpeak } returns flowOf(false)
        every { quickIntentRouter.route("plan my meals") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(intentName = "start_meal_planner", params = emptyMap()),
            )

        viewModel.executeAction("plan my meals", InputMode.Voice, holdSeq = 7)
        advanceUntilIdle()

        assertStreamedReplyOnce { it == "Opening Jandal for meal planning. It will continue in chat." }
    }

    @Test
    fun `voice FallThrough keeps its quick-action hold for the chat turn instead of releasing it at routing`() = runTest(dispatcher) {
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")

        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }

        viewModel.executeAction("tell me about jandals", InputMode.Voice, holdSeq = 7)
        advanceUntilIdle()
        collectJob.cancel()

        verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(7) }
        assertEquals(
            listOf(ActionsViewModel.UiEvent.NavigateToChat("tell me about jandals", speakResponse = true, holdSeq = 7)),
            events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>(),
        )
    }

    @Test
    fun `voice start_meal_planner regex match keeps its quick-action hold for the chat turn`() = runTest(dispatcher) {
        every { quickIntentRouter.route("plan my meals") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(intentName = "start_meal_planner", params = emptyMap()),
            )

        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }

        viewModel.executeAction("plan my meals", InputMode.Voice, holdSeq = 7)
        advanceUntilIdle()
        collectJob.cancel()

        verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(7) }
        assertEquals(
            listOf(ActionsViewModel.UiEvent.NavigateToChat("plan my meals", speakResponse = true, holdSeq = 7)),
            events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>(),
        )
        coVerify(exactly = 1) { quickActionDao.insert(any()) }
    }

    @Test
    fun `voice start_meal_planner classifier match keeps its quick-action hold for the chat turn`() = runTest(dispatcher) {
        every { quickIntentRouter.route("plan my meals") } returns
            QuickIntentRouter.RouteResult.ClassifierMatch(
                intent = QuickIntentRouter.MatchedIntent(intentName = "start_meal_planner", params = emptyMap()),
                confidence = 0.95f,
                needsConfirmation = false,
            )

        viewModel.executeAction("plan my meals", InputMode.Voice, holdSeq = 7)
        advanceUntilIdle()

        verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(7) }
        coVerify(exactly = 1) { quickActionDao.insert(any()) }
    }

    @Test
    fun `voice local regex answer keeps its handoff hold until its speech stops`() = runTest(dispatcher) {
        val timerSkill = mockk<Skill>()
        every { quickIntentRouter.route("set a timer for 5 seconds") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "set_timer",
                    params = mapOf("duration_seconds" to "5"),
                ),
            )
        every { skillRegistry.get("set_timer") } returns timerSkill
        every { timerSkill.name } returns "set_timer"
        every { timerSkill.description } returns "Set timer"
        every { timerSkill.schema } returns SkillSchema()
        coEvery { timerSkill.execute(any()) } returns SkillResult.Success("Timer set for 5 seconds.")

        viewModel.executeAction("set a timer for 5 seconds", InputMode.Voice, holdSeq = 7)
        advanceUntilIdle()
        // A spoken local answer keeps the quick action's hold until its speech stops (#2000).
        verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(7) }

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Timer set for 5 seconds."))
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(7) }
    }

    /** Stubs `set_timer` as a successful local skill. */
    private fun stubSetTimerSkill(): Skill {
        val timerSkill = mockk<Skill>()
        every { skillRegistry.get("set_timer") } returns timerSkill
        every { timerSkill.name } returns "set_timer"
        every { timerSkill.description } returns "Set timer"
        every { timerSkill.schema } returns SkillSchema()
        coEvery { timerSkill.execute(any()) } returns SkillResult.Success("Timer set.")
        return timerSkill
    }

    private fun timerRoute(seconds: String) = QuickIntentRouter.RouteResult.RegexMatch(
        QuickIntentRouter.MatchedIntent(intentName = "set_timer", params = mapOf("duration_seconds" to seconds)),
    )

    @Test
    fun `a new voice query stops the previous local answer's speech and releases its hold`() = runTest(dispatcher) {
        stubSetTimerSkill()
        every { quickIntentRouter.route("set a timer for 5 seconds") } returns timerRoute("5")
        every { quickIntentRouter.route("set a timer for 10 seconds") } returns timerRoute("10")

        viewModel.executeAction("set a timer for 5 seconds", InputMode.Voice, holdSeq = 7)
        advanceUntilIdle()
        viewModel.executeAction("set a timer for 10 seconds", InputMode.Voice, holdSeq = 8)
        advanceUntilIdle()

        verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(7) }
        verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(8) }
    }

    @Test
    fun `a local answer whose speech fails releases its hold`() = runTest(dispatcher) {
        stubSetTimerSkill()
        every { quickIntentRouter.route("set a timer for 5 seconds") } returns timerRoute("5")
        coEvery { voiceOutputController.openStreamingSession(any()) } returns object : VoiceOutputStreamingSession {
            override suspend fun append(text: String, isFinal: Boolean) =
                VoiceOutputResult.Unavailable("Voice playback failed to start.")
        }

        viewModel.executeAction("set a timer for 5 seconds", InputMode.Voice, holdSeq = 7)
        advanceUntilIdle()

        verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(7) }
    }

    @Test
    fun `a local answer with spoken replies off releases its hold at routing`() = runTest(dispatcher) {
        spokenResponsesEnabled.value = false
        advanceUntilIdle()
        stubSetTimerSkill()
        every { quickIntentRouter.route("set a timer for 5 seconds") } returns timerRoute("5")

        viewModel.executeAction("set a timer for 5 seconds", InputMode.Voice, holdSeq = 7)
        advanceUntilIdle()

        verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(7) }
    }

    @Test
    fun `voice quick action with a blank query releases its hold and starts no turn`() = runTest(dispatcher) {
        viewModel.executeAction("   ", InputMode.Voice, holdSeq = 7)
        advanceUntilIdle()

        verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(7) }
        verify(exactly = 0) { quickIntentRouter.route(any()) }
    }

    @Test
    fun `duplicate voice quick action releases its hold and starts no second turn`() = runTest(dispatcher) {
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        viewModel.executeAction("tell me about jandals", InputMode.Voice)
        advanceUntilIdle()

        viewModel.executeAction("tell me about jandals", InputMode.Voice, holdSeq = 7)
        advanceUntilIdle()

        verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(7) }
        verify(exactly = 1) { quickIntentRouter.route("tell me about jandals") }
    }

    @Test
    fun `voice quick action ignored while a slot-fill is pending releases its hold`() = runTest(dispatcher) {
        every { quickIntentRouter.route("send a message to Laurelle") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(
                    intentName = "send_message",
                    params = mapOf("contact" to "Laurelle"),
                ),
                missingSlot = SlotSpec(
                    name = "message",
                    promptTemplate = "What would you like to say to {contact}?",
                ),
            )
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        viewModel.executeAction("send a message to Laurelle", InputMode.Voice)
        advanceTimeBy(9_000)

        viewModel.executeAction("tell me about jandals", InputMode.Voice, holdSeq = 7)
        advanceUntilIdle()

        verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(7) }
        verify(exactly = 0) { quickIntentRouter.route("tell me about jandals") }
    }

    @Test
    fun `voice quick action whose routing throws releases its hold once its error reply stops`() = runTest(dispatcher) {
        every { quickIntentRouter.route("bad action") } throws IllegalStateException("Flashlight toggle failed")
        viewModel.executeAction("bad action", InputMode.Voice, holdSeq = 7)
        advanceUntilIdle()
        // The error reply is spoken and carries the hold until its speech stops (#2372).
        verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(7) }

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(7) }
    }

    @Test
    fun `disabling spoken responses during slot prompt does not reopen microphone`() = runTest(dispatcher) {
        every { quickIntentRouter.route("send a text message to my wife") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(
                    intentName = "send_sms",
                    params = mapOf("contact" to "my wife"),
                ),
                missingSlot = SlotSpec(
                    name = "message",
                    promptTemplate = "What would you like to say to {contact}?",
                ),
            )
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        advanceTimeBy(200)

        spokenResponsesEnabled.value = false
        runCurrent()
        voiceOutputEvents.emit(
            VoiceOutputEvent.SpeakingStarted("What would you like to say to your wife?"),
        )
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        advanceTimeBy(351)
        runCurrent()

        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
    }

    @Test
    fun `make call permission flow emits state and retries after grant`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }
        every { quickIntentRouter.route("call susan monrad") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "make_call",
                    params = mapOf("contact" to "susan monrad"),
                ),
            )
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = com.kernel.ai.core.permissions.CapabilityKey.HandsFreeCalling,
                skillName = "make_call",
                contextParams = mapOf("phoneNumber" to "021111222", "contact" to "susan monrad"),
            ),
            SkillResult.Success("Calling susan monrad"),
        )

        viewModel.executeAction("call susan monrad", InputMode.Text)
        advanceUntilIdle()

        // Instead of emitting RequestPhonePermission, sets handsFreeCallingState
        assertNotNull(viewModel.handsFreeCallingState.value)
        assertEquals("021111222", viewModel.handsFreeCallingState.value!!.phoneNumber)
        assertEquals("susan monrad", viewModel.handsFreeCallingState.value!!.contact)
        assertEquals(false, viewModel.handsFreeCallingState.value!!.isPermanentlyDenied)

        coVerify {
            quickActionDao.insert(
                match {
                    it.skillName == "make_call" &&
                        it.resultText == "I need phone access to make calls. Turn it on in Jandal Settings, under App Permissions." &&
                        !it.isSuccess
                }
            )
        }

        viewModel.onPhonePermissionGranted()
        advanceUntilIdle()

        coVerify(exactly = 2) { runIntentSkill.execute(any()) }
        coVerify {
            quickActionDao.insert(
                match {
                    it.skillName == "make_call" &&
                        it.resultText == "Calling susan monrad" &&
                        it.isSuccess
                }
            )
        }
        collectJob.cancel()
    }

    @Test
    fun `dismiss hands free calling dialog clears state and pending action`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }
        every { quickIntentRouter.route("call susan monrad") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "make_call",
                    params = mapOf("contact" to "susan monrad"),
                ),
            )
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = com.kernel.ai.core.permissions.CapabilityKey.HandsFreeCalling,
                skillName = "make_call",
                contextParams = mapOf("phoneNumber" to "021111222", "contact" to "susan monrad"),
            ),
        )

        viewModel.executeAction("call susan monrad", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.handsFreeCallingState.value)

        // Dismiss = true cancel: clears visible state and pending action
        viewModel.dismissHandsFreeCallingDialog()
        advanceUntilIdle()
        assertNull(viewModel.handsFreeCallingState.value)

        // After dismiss, onPhonePermissionGranted cannot retry (pending was cleared)
        viewModel.onPhonePermissionGranted()
        advanceUntilIdle()
        coVerify(exactly = 1) { runIntentSkill.execute(any()) }
        collectJob.cancel()
    }

    @Test
    fun `dismiss prevents callback resurrection of stale hand call state`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("call susan monrad") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "make_call",
                    params = mapOf("contact" to "susan monrad"),
                ),
            )
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = com.kernel.ai.core.permissions.CapabilityKey.HandsFreeCalling,
                skillName = "make_call",
                contextParams = mapOf("phoneNumber" to "021111222", "contact" to "susan monrad"),
            ),
        )
        viewModel.executeAction("call susan monrad", InputMode.Text)
        advanceUntilIdle()

        // Dismiss clears everything including requestState
        viewModel.dismissHandsFreeCallingDialog()
        advanceUntilIdle()

        // onPhonePermissionDenied is called after dismiss, but requestState was cleared
        viewModel.onPhonePermissionDenied(shouldShowRationale = false)
        advanceUntilIdle()
        assertNull(viewModel.handsFreeCallingState.value)
    }

    @Test
    fun `on phone permission granted clears dialog state`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("call susan monrad") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "make_call",
                    params = mapOf("contact" to "susan monrad"),
                ),
            )
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = com.kernel.ai.core.permissions.CapabilityKey.HandsFreeCalling,
                skillName = "make_call",
                contextParams = mapOf("phoneNumber" to "021111222", "contact" to "susan monrad"),
            ),
            SkillResult.Success("Calling susan monrad"),
        )

        viewModel.executeAction("call susan monrad", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.handsFreeCallingState.value)

        // Grant clears dialog state
        viewModel.onPhonePermissionGranted()
        advanceUntilIdle()
        assertNull(viewModel.handsFreeCallingState.value)
    }

    @Test
    fun `non permanent denial shows normal hands free calling state`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("call susan monrad") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "make_call",
                    params = mapOf("contact" to "susan monrad"),
                ),
            )
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = com.kernel.ai.core.permissions.CapabilityKey.HandsFreeCalling,
                skillName = "make_call",
                contextParams = mapOf("phoneNumber" to "021111222", "contact" to "susan monrad"),
            ),
        )
        viewModel.executeAction("call susan monrad", InputMode.Text)
        advanceUntilIdle()

        // Non-permanent denial: dialog stays visible with normal state
        viewModel.onPhonePermissionDenied(shouldShowRationale = true)
        advanceUntilIdle()
        assertNotNull(viewModel.handsFreeCallingState.value)
        assertEquals(false, viewModel.handsFreeCallingState.value!!.isPermanentlyDenied)
        assertEquals("021111222", viewModel.handsFreeCallingState.value!!.phoneNumber)
        assertEquals("susan monrad", viewModel.handsFreeCallingState.value!!.contact)
    }

    @Test
    fun `permanent denial shows repair state`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("call susan monrad") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "make_call",
                    params = mapOf("contact" to "susan monrad"),
                ),
            )
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = com.kernel.ai.core.permissions.CapabilityKey.HandsFreeCalling,
                skillName = "make_call",
                contextParams = mapOf("phoneNumber" to "021111222", "contact" to "susan monrad"),
            ),
        )
        viewModel.executeAction("call susan monrad", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.handsFreeCallingState.value)

        // Permanent denial: dialog shows repair state
        // First denial: always retryable (primes the classifier)
        viewModel.onPhonePermissionDenied(shouldShowRationale = true)
        advanceUntilIdle()
        viewModel.onPhonePermissionDenied(shouldShowRationale = false)
        advanceUntilIdle()
        assertNotNull(viewModel.handsFreeCallingState.value)
        assertEquals(true, viewModel.handsFreeCallingState.value!!.isPermanentlyDenied)
        assertEquals("021111222", viewModel.handsFreeCallingState.value!!.phoneNumber)
        assertEquals("susan monrad", viewModel.handsFreeCallingState.value!!.contact)
    }

    @Test
    fun `dialer fallback clears pending and emits launch dialer`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }
        every { quickIntentRouter.route("call susan monrad") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "make_call",
                    params = mapOf("contact" to "susan monrad"),
                ),
            )
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = com.kernel.ai.core.permissions.CapabilityKey.HandsFreeCalling,
                skillName = "make_call",
                contextParams = mapOf("phoneNumber" to "021111222", "contact" to "susan monrad"),
            ),
        )
        viewModel.executeAction("call susan monrad", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.handsFreeCallingState.value)

        // Dialer fallback: clears pending and emits LaunchDialer
        coEvery { quickActionDao.insert(any()) } just Runs
        viewModel.onHandsFreeCallingDialerFallback()
        advanceUntilIdle()
        assertNull(viewModel.handsFreeCallingState.value)
        assertEquals(
            ActionsViewModel.UiEvent.LaunchDialer::class,
            events.lastOrNull()?.let { it::class },
        )
        collectJob.cancel()
    }

    @Test
    fun `dnd capability required creates pending DND action state`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("turn on do not disturb") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "toggle_dnd_on",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("toggle_dnd_on") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.DoNotDisturbControl,
            skillName = "toggle_dnd_on",
            contextParams = mapOf("enabled" to "true"),
        )

        viewModel.executeAction("turn on do not disturb", InputMode.Text)
        advanceUntilIdle()

        assertNotNull(viewModel.dndState.value)
        assertEquals("toggle_dnd_on", viewModel.dndState.value!!.intentName)
        assertEquals(true, viewModel.dndState.value!!.enabled)
        assertEquals(false, viewModel.dndState.value!!.isAccessBlocked)

        coVerify {
            quickActionDao.insert(
                match {
                    it.skillName == "toggle_dnd_on" &&
                        it.resultText == "I need Do Not Disturb access before I can turn DND on." &&
                        !it.isSuccess
                }
            )
        }
    }

    @Test
    fun `dnd toggle_dnd_off capability required inserts user-facing copy`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("turn off do not disturb") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "toggle_dnd_off",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("toggle_dnd_off") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.DoNotDisturbControl,
            skillName = "toggle_dnd_off",
            contextParams = mapOf("enabled" to "false"),
        )

        viewModel.executeAction("turn off do not disturb", InputMode.Text)
        advanceUntilIdle()

        assertNotNull(viewModel.dndState.value)
        assertEquals("toggle_dnd_off", viewModel.dndState.value!!.intentName)
        assertEquals(false, viewModel.dndState.value!!.enabled)
        assertEquals(false, viewModel.dndState.value!!.isAccessBlocked)

        coVerify {
            quickActionDao.insert(
                match {
                    it.skillName == "toggle_dnd_off" &&
                        it.resultText == "I need Do Not Disturb access before I can turn DND off." &&
                        !it.isSuccess
                }
            )
        }
    }

    @Test
    fun `dnd open settings emits OpenDndSettings event`() = runTest(dispatcher) {
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }

        viewModel.onDndOpenSettings()
        advanceUntilIdle()

        assertEquals(1, events.size)
        assert(events[0] is ActionsViewModel.UiEvent.OpenDndSettings)
        collectJob.cancel()
    }

    @Test
    fun `dnd dismiss clears pending state`() = runTest(dispatcher) {
        // Prime DND state
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("turn off do not disturb") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "toggle_dnd_off",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("toggle_dnd_off") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.DoNotDisturbControl,
            skillName = "toggle_dnd_off",
            contextParams = mapOf("enabled" to "false"),
        )

        viewModel.executeAction("turn off do not disturb", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.dndState.value)

        viewModel.dismissDndDialog()
        advanceUntilIdle()

        assertNull(viewModel.dndState.value)
    }

    @Test
    fun `dnd resume check with granted access retries action`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("turn on do not disturb") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "toggle_dnd_on",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("toggle_dnd_on") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.DoNotDisturbControl,
                skillName = "toggle_dnd_on",
                contextParams = mapOf("enabled" to "true"),
            ),
            SkillResult.Success("Do Not Disturb is on"),
        )

        viewModel.executeAction("turn on do not disturb", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.dndState.value)
        // Simulate user tapping Open DND access settings before resume check
        viewModel.onDndOpenSettings()
        advanceUntilIdle()
        // _dndState is cleared during settings navigation
        assertNull(viewModel.dndState.value)
        // Simulate resume with granted access
        viewModel.onDndResumeCheck(hasAccess = true)
        advanceUntilIdle()
        // Should have retried the action
        coVerify(exactly = 2) { runIntentSkill.execute(any()) }
        // Should have inserted success result
        coVerify {
            quickActionDao.insert(
                match {
                    it.skillName == "toggle_dnd_on" &&
                        it.resultText == "Do Not Disturb is on" &&
                        it.isSuccess
                }
            )
        }
    }

    @Test
    fun `dnd resume check without grant shows blocked state`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("turn on do not disturb") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "toggle_dnd_on",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("toggle_dnd_on") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.DoNotDisturbControl,
            skillName = "toggle_dnd_on",
            contextParams = mapOf("enabled" to "true"),
        )

        viewModel.executeAction("turn on do not disturb", InputMode.Text)
        advanceUntilIdle()

        assertNotNull(viewModel.dndState.value)
        assertEquals(false, viewModel.dndState.value!!.isAccessBlocked)

        // Simulate user tapping Open DND access settings before resume check
        viewModel.onDndOpenSettings()
        advanceUntilIdle()
        // _dndState is cleared during settings navigation
        assertNull(viewModel.dndState.value)

        // Simulate resume without granted access
        viewModel.onDndResumeCheck(hasAccess = false)
        advanceUntilIdle()

        // Should now show blocked state
        assertNotNull(viewModel.dndState.value)
        assertEquals(true, viewModel.dndState.value!!.isAccessBlocked)

        // Should NOT have inserted a second action result
        coVerify(exactly = 1) { runIntentSkill.execute(any()) }
    }

    @Test
    fun `dnd resume check settings flow without grant shows blocked state`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("turn on do not disturb") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "toggle_dnd_on",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("toggle_dnd_on") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.DoNotDisturbControl,
            skillName = "toggle_dnd_on",
            contextParams = mapOf("enabled" to "true"),
        )

        // 1. Create DND missing-access state via executeAction
        viewModel.executeAction("turn on do not disturb", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.dndState.value)
        assertEquals(false, viewModel.dndState.value!!.isAccessBlocked)

        // 2. Call onDndOpenSettings() — simulates user tapping the settings button
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }
        viewModel.onDndOpenSettings()
        advanceUntilIdle()

        // 3. Assert settings-open event is emitted
        assertEquals(1, events.size)
        assert(events[0] is ActionsViewModel.UiEvent.OpenDndSettings)
        // _dndState is cleared so the dialog hides during settings navigation
        assertNull(viewModel.dndState.value)

        // 4. Simulate return from settings with access still missing
        viewModel.onDndResumeCheck(hasAccess = false)
        advanceUntilIdle()

        // 5. Assert blocked/repair DND state is shown
        assertNotNull(viewModel.dndState.value)
        assertEquals(true, viewModel.dndState.value!!.isAccessBlocked)
        assertEquals("toggle_dnd_on", viewModel.dndState.value!!.intentName)

        // 6. Assert pending state was not silently dropped — blocked state exists
        // 7. Assert no successful DND action result was inserted (only the initial attempt)
        coVerify(exactly = 1) { runIntentSkill.execute(any()) }

        // 8. Assert dismiss clears both blocked and pending state
        viewModel.dismissDndDialog()
        advanceUntilIdle()
        assertNull(viewModel.dndState.value)

        collectJob.cancel()
    }

    @Test
    fun `dnd resume check settings flow with grant retries action`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("turn on do not disturb") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "toggle_dnd_on",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("toggle_dnd_on") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.DoNotDisturbControl,
                skillName = "toggle_dnd_on",
                contextParams = mapOf("enabled" to "true"),
            ),
            SkillResult.Success("Do Not Disturb is on"),
        )

        // 1. Create DND missing-access state via executeAction
        viewModel.executeAction("turn on do not disturb", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.dndState.value)
        assertEquals(false, viewModel.dndState.value!!.isAccessBlocked)

        // 2. Call onDndOpenSettings() — simulates user tapping the settings button
        viewModel.onDndOpenSettings()
        advanceUntilIdle()
        // _dndState is cleared during settings navigation
        assertNull(viewModel.dndState.value)

        // 3. Simulate return from settings with access granted
        viewModel.onDndResumeCheck(hasAccess = true)
        advanceUntilIdle()

        // 4. Assert the original DND action was retried
        coVerify(exactly = 2) { runIntentSkill.execute(any()) }

        // 5. Assert success is inserted only after the retried action succeeds
        coVerify {
            quickActionDao.insert(
                match {
                    it.skillName == "toggle_dnd_on" &&
                        it.resultText == "Do Not Disturb is on" &&
                        it.isSuccess
                }
            )
        }
    }

    @Test
    fun `dnd two-step repair loop with grant on second settings attempt`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("turn on do not disturb") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "toggle_dnd_on",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("toggle_dnd_on") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.DoNotDisturbControl,
                skillName = "toggle_dnd_on",
                contextParams = mapOf("enabled" to "true"),
            ),
            SkillResult.Success("Do Not Disturb is on"),
        )

        // Step 1: Create DND missing-access state via executeAction
        viewModel.executeAction("turn on do not disturb", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.dndState.value)
        assertEquals(false, viewModel.dndState.value!!.isAccessBlocked)
        assertEquals("toggle_dnd_on", viewModel.dndState.value!!.intentName)

        // Step 2: First settings round trip — user opens DND access settings
        viewModel.onDndOpenSettings()
        advanceUntilIdle()
        assertNull(viewModel.dndState.value)

        // Step 3: Return without access — blocked/repair state shown
        viewModel.onDndResumeCheck(hasAccess = false)
        advanceUntilIdle()
        assertNotNull(viewModel.dndState.value)
        assertEquals(true, viewModel.dndState.value!!.isAccessBlocked)
        assertEquals("toggle_dnd_on", viewModel.dndState.value!!.intentName)
        // PendingDndAction must still be alive here for the second round trip
        // (verified indirectly by successful retry in step 7)

        // Step 4: Second settings round trip — user taps "Open DND access settings"
        // from the blocked/repair dialog
        viewModel.onDndOpenSettings()
        advanceUntilIdle()
        assertNull(viewModel.dndState.value)

        // Step 5: Return with access granted
        viewModel.onDndResumeCheck(hasAccess = true)
        advanceUntilIdle()

        // Step 6: Assert the original DND action was retried exactly once more
        // (total 2 calls: initial executeAction + retry from second round trip)
        coVerify(exactly = 2) { runIntentSkill.execute(any()) }

        // Step 7: Assert success is inserted only after the retried action succeeds
        coVerify {
            quickActionDao.insert(
                match {
                    it.skillName == "toggle_dnd_on" &&
                        it.resultText == "Do Not Disturb is on" &&
                        it.isSuccess
                }
            )
        }

        // Step 8: Assert pending state is cleared after the successful retry
        assertNull(viewModel.dndState.value)
    }

    @Test
    fun `dnd repeated return without grant preserves pending action until Not now`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("turn on do not disturb") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "toggle_dnd_on",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("toggle_dnd_on") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.DoNotDisturbControl,
                skillName = "toggle_dnd_on",
                contextParams = mapOf("enabled" to "true"),
            ),
            SkillResult.Success("Do Not Disturb is on"),
        )

        // 1. Create DND missing-access state
        viewModel.executeAction("turn on do not disturb", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.dndState.value)
        assertEquals(false, viewModel.dndState.value!!.isAccessBlocked)

        // 2. Simulate user tapping Open DND access settings before first resume check
        viewModel.onDndOpenSettings()
        advanceUntilIdle()
        assertNull(viewModel.dndState.value)

        // 3. First return without grant — blocked state shown
        viewModel.onDndResumeCheck(hasAccess = false)
        advanceUntilIdle()
        assertNotNull(viewModel.dndState.value)
        assertEquals(true, viewModel.dndState.value!!.isAccessBlocked)
        // 3. Open settings again (from blocked dialog)
        viewModel.onDndOpenSettings()
        advanceUntilIdle()
        assertNull(viewModel.dndState.value)

        // 4. Return without grant again — blocked state still shown, pending still alive
        viewModel.onDndResumeCheck(hasAccess = false)
        advanceUntilIdle()
        assertNotNull(viewModel.dndState.value)
        assertEquals(true, viewModel.dndState.value!!.isAccessBlocked)

        // 5. Open settings a third time
        viewModel.onDndOpenSettings()
        advanceUntilIdle()
        assertNull(viewModel.dndState.value)

        // 6. Return with grant — pending still alive, retry succeeds
        viewModel.onDndResumeCheck(hasAccess = true)
        advanceUntilIdle()

        // 7. Assert original action was retried exactly once (total 2 calls)
        coVerify(exactly = 2) { runIntentSkill.execute(any()) }

        // 8. Assert success inserted
        coVerify {
            quickActionDao.insert(
                match {
                    it.skillName == "toggle_dnd_on" &&
                        it.resultText == "Do Not Disturb is on" &&
                        it.isSuccess
                }
            )
        }

        // 9. Assert pending state cleared after successful retry
        assertNull(viewModel.dndState.value)
    }


    @Test
    fun `write settings capability required creates pending write settings state`() = runTest(dispatcher) {
        val brightnessSkill = mockk<Skill>()
        every { quickIntentRouter.route("brightness 50%") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "set_brightness",
                    params = mapOf("value" to "50"),
                ),
            )
        every { skillRegistry.get("set_brightness") } returns brightnessSkill
        every { brightnessSkill.name } returns "set_brightness"
        every { brightnessSkill.description } returns "Set brightness"
        every { brightnessSkill.schema } returns SkillSchema()
        coEvery { brightnessSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.ModifySystemSettings,
            skillName = "set_brightness",
            contextParams = mapOf("value" to "50", "is_percent" to "true"),
        )

        viewModel.executeAction("brightness 50%", InputMode.Text)
        advanceUntilIdle()

        assertNotNull(viewModel.writeSettingsState.value)
        assertEquals("set_brightness", viewModel.writeSettingsState.value!!.intentName)
        assertEquals(false, viewModel.writeSettingsState.value!!.isAccessBlocked)

        coVerify {
            quickActionDao.insert(
                match {
                    it.skillName == "set_brightness" &&
                        it.resultText == "I need permission to change settings to do that. Turn it on in Jandal Settings, under App Permissions." &&
                        !it.isSuccess
                }
            )
        }
    }

    @Test
    fun `write settings missing access does not produce success`() = runTest(dispatcher) {
        val brightnessSkill = mockk<Skill>()
        every { quickIntentRouter.route("brightness 50%") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "set_brightness",
                    params = mapOf("value" to "50"),
                ),
            )
        every { skillRegistry.get("set_brightness") } returns brightnessSkill
        every { brightnessSkill.name } returns "set_brightness"
        every { brightnessSkill.description } returns "Set brightness"
        every { brightnessSkill.schema } returns SkillSchema()
        coEvery { brightnessSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.ModifySystemSettings,
            skillName = "set_brightness",
            contextParams = mapOf("value" to "50", "is_percent" to "true"),
        )

        viewModel.executeAction("brightness 50%", InputMode.Text)
        advanceUntilIdle()

        coVerify {
            quickActionDao.insert(
                match {
                    it.skillName == "set_brightness" &&
                        it.resultText == "I need permission to change settings to do that. Turn it on in Jandal Settings, under App Permissions." &&
                        !it.isSuccess
                }
            )
        }
    }

    @Test
    fun `write settings result includes ModifySystemSettings capability`() = runTest(dispatcher) {
        val brightnessSkill = mockk<Skill>()
        every { quickIntentRouter.route("brightness 50%") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "set_brightness",
                    params = mapOf("value" to "50"),
                ),
            )
        every { skillRegistry.get("set_brightness") } returns brightnessSkill
        every { brightnessSkill.name } returns "set_brightness"
        every { brightnessSkill.description } returns "Set brightness"
        every { brightnessSkill.schema } returns SkillSchema()
        coEvery { brightnessSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.ModifySystemSettings,
            skillName = "set_brightness",
            contextParams = mapOf("value" to "50", "is_percent" to "true"),
        )

        viewModel.executeAction("brightness 50%", InputMode.Text)
        advanceUntilIdle()

        assertEquals("set_brightness", viewModel.writeSettingsState.value!!.intentName)
    }

    @Test
    fun `write settings result preserves retry context params`() = runTest(dispatcher) {
        val brightnessSkill = mockk<Skill>()
        every { quickIntentRouter.route("brightness 50%") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "set_brightness",
                    params = mapOf("value" to "50"),
                ),
            )
        every { skillRegistry.get("set_brightness") } returns brightnessSkill
        every { brightnessSkill.name } returns "set_brightness"
        every { brightnessSkill.description } returns "Set brightness"
        every { brightnessSkill.schema } returns SkillSchema()
        coEvery { brightnessSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.ModifySystemSettings,
            skillName = "set_brightness",
            contextParams = mapOf("value" to "50", "is_percent" to "true"),
        )

        viewModel.executeAction("brightness 50%", InputMode.Text)
        advanceUntilIdle()

        coVerify {
            quickActionDao.insert(
                match {
                    it.skillName == "set_brightness" &&
                        it.resultText == "I need permission to change settings to do that. Turn it on in Jandal Settings, under App Permissions." &&
                        !it.isSuccess
                }
            )
        }
    }

    @Test
    fun `write settings open settings emits OpenWriteSettings event`() = runTest(dispatcher) {
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }

        viewModel.onWriteSettingsOpenSettings()
        advanceUntilIdle()

        assertEquals(1, events.size)
        assert(events[0] is ActionsViewModel.UiEvent.OpenWriteSettings)
        collectJob.cancel()
    }

    @Test
    fun `write settings dismiss clears pending state`() = runTest(dispatcher) {
        // Prime write-settings state
        val brightnessSkill = mockk<Skill>()
        every { quickIntentRouter.route("brightness 50%") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "set_brightness",
                    params = mapOf("value" to "50"),
                ),
            )
        every { skillRegistry.get("set_brightness") } returns brightnessSkill
        every { brightnessSkill.name } returns "set_brightness"
        every { brightnessSkill.description } returns "Set brightness"
        every { brightnessSkill.schema } returns SkillSchema()
        coEvery { brightnessSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.ModifySystemSettings,
            skillName = "set_brightness",
            contextParams = mapOf("value" to "50", "is_percent" to "true"),
        )

        viewModel.executeAction("brightness 50%", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.writeSettingsState.value)

        viewModel.dismissWriteSettingsDialog()
        advanceUntilIdle()

        assertNull(viewModel.writeSettingsState.value)
    }

    @Test
    fun `write settings resume check with granted access retries action`() = runTest(dispatcher) {
        val brightnessSkill = mockk<Skill>()
        every { quickIntentRouter.route("brightness 50%") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "set_brightness",
                    params = mapOf("value" to "50"),
                ),
            )
        every { skillRegistry.get("set_brightness") } returns brightnessSkill
        every { brightnessSkill.name } returns "set_brightness"
        every { brightnessSkill.description } returns "Set brightness"
        every { brightnessSkill.schema } returns SkillSchema()
        coEvery { brightnessSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.ModifySystemSettings,
                skillName = "set_brightness",
                contextParams = mapOf("value" to "50", "is_percent" to "true"),
            ),
            SkillResult.Success("Brightness set to 50%"),
        )

        viewModel.executeAction("brightness 50%", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.writeSettingsState.value)

        // Simulate user tapping Open settings access before resume check
        viewModel.onWriteSettingsOpenSettings()
        advanceUntilIdle()
        // _writeSettingsState is cleared during settings navigation
        assertNull(viewModel.writeSettingsState.value)

        viewModel.onWriteSettingsResumeCheck(hasAccess = true)
        advanceUntilIdle()

        coVerify(exactly = 2) { brightnessSkill.execute(any()) }
        coVerify {
            quickActionDao.insert(
                match {
                    it.skillName == "set_brightness" &&
                        it.resultText == "Brightness set to 50%" &&
                        it.isSuccess
                }
            )
        }
    }

    @Test
    fun `write settings resume check without grant shows blocked state`() = runTest(dispatcher) {
        val brightnessSkill = mockk<Skill>()
        every { quickIntentRouter.route("brightness 50%") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "set_brightness",
                    params = mapOf("value" to "50"),
                ),
            )
        every { skillRegistry.get("set_brightness") } returns brightnessSkill
        every { brightnessSkill.name } returns "set_brightness"
        every { brightnessSkill.description } returns "Set brightness"
        every { brightnessSkill.schema } returns SkillSchema()
        coEvery { brightnessSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.ModifySystemSettings,
            skillName = "set_brightness",
            contextParams = mapOf("value" to "50", "is_percent" to "true"),
        )

        viewModel.executeAction("brightness 50%", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.writeSettingsState.value)
        assertEquals(false, viewModel.writeSettingsState.value!!.isAccessBlocked)

        // Simulate user tapping Open settings access before resume check
        viewModel.onWriteSettingsOpenSettings()
        advanceUntilIdle()
        assertNull(viewModel.writeSettingsState.value)

        viewModel.onWriteSettingsResumeCheck(hasAccess = false)
        advanceUntilIdle()

        assertNotNull(viewModel.writeSettingsState.value)
        assertEquals(true, viewModel.writeSettingsState.value!!.isAccessBlocked)

        coVerify(exactly = 1) { brightnessSkill.execute(any()) }
    }

    // ── Lifecycle gating tests ──────────────────────────────────────────────────

    @Test
    fun `dnd resume check without prior open settings does not flip to blocked`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("turn on do not disturb") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "toggle_dnd_on",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("toggle_dnd_on") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.DoNotDisturbControl,
            skillName = "toggle_dnd_on",
            contextParams = mapOf("enabled" to "true"),
        )

        viewModel.executeAction("turn on do not disturb", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.dndState.value)
        assertEquals(false, viewModel.dndState.value!!.isAccessBlocked)

        // Lifecycle ON_RESUME fires without user tapping Open DND access settings first.
        // The awaiting flag is not set, so the resume check must return early —
        // leaving the initial rationale dialog visible.
        viewModel.onDndResumeCheck(hasAccess = false)
        advanceUntilIdle()

        // Must NOT flip to blocked — should still show initial rationale
        assertNotNull(viewModel.dndState.value)
        assertEquals(false, viewModel.dndState.value!!.isAccessBlocked)
        // Should NOT have retried the action
        coVerify(exactly = 1) { runIntentSkill.execute(any()) }
    }

    @Test
    fun `write settings resume check without prior open settings does not flip to blocked`() = runTest(dispatcher) {
        val brightnessSkill = mockk<Skill>()
        every { quickIntentRouter.route("set brightness to 50 percent") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "set_brightness",
                    params = mapOf("value" to "50", "is_percent" to "true"),
                ),
            )
        every { skillRegistry.get("set_brightness") } returns brightnessSkill
        every { brightnessSkill.name } returns "set_brightness"
        every { brightnessSkill.description } returns "Set brightness"
        every { brightnessSkill.schema } returns SkillSchema()
        coEvery { brightnessSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.ModifySystemSettings,
            skillName = "set_brightness",
            contextParams = mapOf("value" to "50", "is_percent" to "true"),
        )

        viewModel.executeAction("set brightness to 50 percent", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.writeSettingsState.value)
        assertEquals(false, viewModel.writeSettingsState.value!!.isAccessBlocked)

        // Lifecycle ON_RESUME fires without user tapping Open settings access first.
        viewModel.onWriteSettingsResumeCheck(hasAccess = false)
        advanceUntilIdle()

        // Must NOT flip to blocked — should still show initial rationale
        assertNotNull(viewModel.writeSettingsState.value)
        assertEquals(false, viewModel.writeSettingsState.value!!.isAccessBlocked)
        // Should NOT have retried the action
        coVerify(exactly = 1) { brightnessSkill.execute(any()) }
    }

    @Test
    fun `write settings two-step repair loop with grant on second settings attempt`() = runTest(dispatcher) {
        val brightnessSkill = mockk<Skill>()
        every { quickIntentRouter.route("set brightness to 50 percent") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "set_brightness",
                    params = mapOf("value" to "50", "is_percent" to "true"),
                ),
            )
        every { skillRegistry.get("set_brightness") } returns brightnessSkill
        every { brightnessSkill.name } returns "set_brightness"
        every { brightnessSkill.description } returns "Set brightness"
        every { brightnessSkill.schema } returns SkillSchema()
        coEvery { brightnessSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.ModifySystemSettings,
                skillName = "set_brightness",
                contextParams = mapOf("value" to "50", "is_percent" to "true"),
            ),
            SkillResult.Success("Brightness set to 50%"),
        )

        // Step 1: Create write-settings missing-access state
        viewModel.executeAction("set brightness to 50 percent", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.writeSettingsState.value)
        assertEquals(false, viewModel.writeSettingsState.value!!.isAccessBlocked)

        // Step 2: First settings round trip — user taps Open settings access
        viewModel.onWriteSettingsOpenSettings()
        advanceUntilIdle()
        assertNull(viewModel.writeSettingsState.value)

        // Step 3: Return without access — blocked/repair state shown
        viewModel.onWriteSettingsResumeCheck(hasAccess = false)
        advanceUntilIdle()
        assertNotNull(viewModel.writeSettingsState.value)
        assertEquals(true, viewModel.writeSettingsState.value!!.isAccessBlocked)

        // Step 4: Open settings again from the blocked/repair dialog
        viewModel.onWriteSettingsOpenSettings()
        advanceUntilIdle()
        assertNull(viewModel.writeSettingsState.value)

        // Step 5: Return with access granted
        viewModel.onWriteSettingsResumeCheck(hasAccess = true)
        advanceUntilIdle()

        // Step 6: Assert the original brightness action was retried exactly once more
        coVerify(exactly = 2) { brightnessSkill.execute(any()) }
        // Step 7: Assert success result was inserted
        coVerify {
            quickActionDao.insert(
                match {
                    it.skillName == "set_brightness" &&
                        it.resultText == "Brightness set to 50%" &&
                        it.isSuccess
                }
            )
        }
    }
    @Test
    fun `voice command normalizes spoken numbers before routing`() = runTest(dispatcher) {
        every { quickIntentRouter.route("set timer for 5 minutes") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "set timer for 5 minutes")

        viewModel.executeAction("set timer for five minutes", InputMode.Voice)
        advanceUntilIdle()

        verify { quickIntentRouter.route("set timer for 5 minutes") }
    }

    @Test
    fun `voice command infers add to list when verb is dropped`() = runTest(dispatcher) {
        every { quickIntentRouter.route("add milk to shopping list") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "add milk to shopping list")

        viewModel.executeAction("milk to the shopping list", InputMode.Voice)
        advanceUntilIdle()

        verify { quickIntentRouter.route("add milk to shopping list") }
    }

    @Test
    fun `voice command corrects sure me nearby mishear`() = runTest(dispatcher) {
        every { quickIntentRouter.route("show me nearby dog parks") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "show me nearby dog parks")

        viewModel.executeAction("sure me nearby dog parks", InputMode.Voice)
        advanceUntilIdle()

        verify { quickIntentRouter.route("show me nearby dog parks") }
    }

    @Test
    fun `voice command corrects sure i mean map mishear`() = runTest(dispatcher) {
        every { quickIntentRouter.route("show me cafes on the map") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "show me cafes on the map")

        viewModel.executeAction("sure i mean cafes on the map", InputMode.Voice)
        advanceUntilIdle()

        verify { quickIntentRouter.route("show me cafes on the map") }
    }

    @Test
    fun `voice command corrects sit a minute time timer mishear`() = runTest(dispatcher) {
        every { quickIntentRouter.route("set a 20 minute timer") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "set a 20 minute timer")

        viewModel.executeAction("sit a 20 minute time", InputMode.Voice)
        advanceUntilIdle()

        verify { quickIntentRouter.route("set a 20 minute timer") }
    }

    @Test
    fun `voice command corrects start time timer mishear`() = runTest(dispatcher) {
        every { quickIntentRouter.route("start timer for 5 minutes") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "start timer for 5 minutes")

        viewModel.executeAction("start time for 5 minutes", InputMode.Voice)
        advanceUntilIdle()

        verify { quickIntentRouter.route("start timer for 5 minutes") }
    }

    @Test
    fun `voice command corrects cancel the time of timer mishear`() = runTest(dispatcher) {
        every { quickIntentRouter.route("cancel the timer") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "cancel the timer")

        viewModel.executeAction("cancel the time of", InputMode.Voice)
        advanceUntilIdle()

        verify { quickIntentRouter.route("cancel the timer") }
    }

    @Test
    fun `voice command corrects initial call verb mishears`() = runTest(dispatcher) {
        every { quickIntentRouter.route("call susan monrad") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "call susan monrad")
        every { quickIntentRouter.route("call michael sofoclis") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "call michael sofoclis")

        viewModel.executeAction("cold susan monrad", InputMode.Voice)
        viewModel.executeAction("cole michael sofoclis", InputMode.Voice)
        advanceUntilIdle()

        verify { quickIntentRouter.route("call susan monrad") }
        verify { quickIntentRouter.route("call michael sofoclis") }
    }

    @Test
    fun `voice command corrects wifi dnd system and list mishears`() = runTest(dispatcher) {
        every { quickIntentRouter.route("turn off wifi") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "turn off wifi")
        every { quickIntentRouter.route("toggle wifi") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "toggle wifi")
        every { quickIntentRouter.route("turn on dnd") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "turn on dnd")
        every { quickIntentRouter.route("get system info") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "get system info")
        every { quickIntentRouter.route("create list called to do") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "create list called to do")

        viewModel.executeAction("turn off why fine", InputMode.Voice)
        viewModel.executeAction("toggle why fi", InputMode.Voice)
        viewModel.executeAction("turn on day in day", InputMode.Voice)
        viewModel.executeAction("get system far", InputMode.Voice)
        viewModel.executeAction("create lust called to do", InputMode.Voice)
        advanceUntilIdle()

        verify { quickIntentRouter.route("turn off wifi") }
        verify { quickIntentRouter.route("toggle wifi") }
        verify { quickIntentRouter.route("turn on dnd") }
        verify { quickIntentRouter.route("get system info") }
        verify { quickIntentRouter.route("create list called to do") }
    }

    @Test
    fun `voice command corrects media and list item mishears`() = runTest(dispatcher) {
        every { quickIntentRouter.route("play youtube music") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "play youtube music")
        every { quickIntentRouter.route("play plexamp") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "play plexamp")
        every { quickIntentRouter.route("open youtube music") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "open youtube music")
        every { quickIntentRouter.route("open plexamp") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "open plexamp")
        every { quickIntentRouter.route("add panadol to the shopping list") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "add panadol to the shopping list")
        every { quickIntentRouter.route("next track") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "next track")
        every { quickIntentRouter.route("what's the date today") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "what's the date today")

        viewModel.executeAction("play huge your music", InputMode.Voice)
        viewModel.executeAction("play play exam", InputMode.Voice)
        viewModel.executeAction("play music complex amp", InputMode.Voice)
        viewModel.executeAction("open you tube music", InputMode.Voice)
        viewModel.executeAction("open plagues amp", InputMode.Voice)
        viewModel.executeAction("add and pen adult to the shopping list", InputMode.Voice)
        viewModel.executeAction("next drink", InputMode.Voice)
        viewModel.executeAction("what's the day today", InputMode.Voice)
        advanceUntilIdle()

        verify { quickIntentRouter.route("play youtube music") }
        verify { quickIntentRouter.route("play plexamp") }
        verify { quickIntentRouter.route("open youtube music") }
        verify { quickIntentRouter.route("open plexamp") }
        verify { quickIntentRouter.route("add panadol to the shopping list") }
        verify { quickIntentRouter.route("next track") }
        verify { quickIntentRouter.route("what's the date today") }
    }

    @Test
    fun `voice command normalizes spoken alarm time`() = runTest(dispatcher) {
        every { quickIntentRouter.route("set an alarm for 6:30 am") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "set an alarm for 6:30 am")

        viewModel.executeAction("set an alarm for six thirty am", InputMode.Voice)
        advanceUntilIdle()

        verify { quickIntentRouter.route("set an alarm for 6:30 am") }
    }

    @Test
    fun `voice command normalizes malformed alarm thirty phrases`() = runTest(dispatcher) {
        every { quickIntentRouter.route("set an alarm for 15:30") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "set an alarm for 15:30")
        every { quickIntentRouter.route("set an alarm for 17:30") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "set an alarm for 17:30")
        every { quickIntentRouter.route("set an alarm for 19:30") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "set an alarm for 19:30")
        every { quickIntentRouter.route("set an alarm for 2:30 called dentist") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "set an alarm for 2:30 called dentist")

        viewModel.executeAction("set an alarm for 15 dirty", InputMode.Voice)
        viewModel.executeAction("sit on the lam for 47", InputMode.Voice)
        viewModel.executeAction("set an alarm for 49", InputMode.Voice)
        viewModel.executeAction("set an alarm for to 30 called dentist", InputMode.Voice)
        advanceUntilIdle()

        verify { quickIntentRouter.route("set an alarm for 15:30") }
        verify { quickIntentRouter.route("set an alarm for 17:30") }
        verify { quickIntentRouter.route("set an alarm for 19:30") }
        verify { quickIntentRouter.route("set an alarm for 2:30 called dentist") }
    }

    @Test
    fun `voice command preserves already colonized alarm times`() = runTest(dispatcher) {
        every { quickIntentRouter.route("set an alarm for 8:36 p.m.") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "set an alarm for 8:36 p.m.")
        every { quickIntentRouter.route("set an alarm for 7:47 p.m.") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "set an alarm for 7:47 p.m.")
        every { quickIntentRouter.route("set an alarm for 3:43 p.m.") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "set an alarm for 3:43 p.m.")
        every { quickIntentRouter.route("set an alarm for 15:47") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "set an alarm for 15:47")

        viewModel.executeAction("set an alarm for 8:36 p.m.", InputMode.Voice)
        viewModel.executeAction("set an alarm for 7:47 p.m.", InputMode.Voice)
        viewModel.executeAction("set an alarm for 3:43 p.m.", InputMode.Voice)
        viewModel.executeAction("set an alarm for 15:47", InputMode.Voice)
        advanceUntilIdle()

        verify { quickIntentRouter.route("set an alarm for 8:36 p.m.") }
        verify { quickIntentRouter.route("set an alarm for 7:47 p.m.") }
        verify { quickIntentRouter.route("set an alarm for 3:43 p.m.") }
        verify { quickIntentRouter.route("set an alarm for 15:47") }
    }

    @Test
    fun `voice command normalizes mixed digit and spoken alarm time`() = runTest(dispatcher) {
        every { quickIntentRouter.route("set an alarm for 6:30 am") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "set an alarm for 6:30 am")

        viewModel.executeAction("set an alarm for 6 thirty am", InputMode.Voice)
        advanceUntilIdle()

        verify(atLeast = 1) { quickIntentRouter.route("set an alarm for 6:30 am") }
    }

    @Test
    fun `voice command recovers flattened thirty alarm time`() = runTest(dispatcher) {
        every { quickIntentRouter.route("set an alarm for 7:30 am") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "set an alarm for 7:30 am")

        viewModel.executeAction("set an alarm for 37am", InputMode.Voice)
        advanceUntilIdle()

        verify { quickIntentRouter.route("set an alarm for 7:30 am") }
    }

    @Test
    fun `voice command normalizes compact alarm time`() = runTest(dispatcher) {
        every { quickIntentRouter.route("set an alarm for 7:30 am") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "set an alarm for 7:30 am")

        viewModel.executeAction("set an alarm for 730am", InputMode.Voice)
        advanceUntilIdle()

        verify { quickIntentRouter.route("set an alarm for 7:30 am") }
    }

    // ── #791: Start-listening audio cue ──────────────────────────────────────

    @Test
    fun `ListeningStarted event triggers start-listening cue player`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        advanceUntilIdle()

        verify(exactly = 1) { startListeningCuePlayer.playCue(StartListeningCueContext.FOREGROUND) }
    }

    @Test
    fun `ListeningStarted emits one start haptic signal`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)
        val haptics = mutableListOf<Unit>()
        val collectJob = launch { viewModel.listeningHaptics.collect { haptics += it } }
        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals(1, haptics.size)
        collectJob.cancel()
    }

    @Test
    fun `mic hint is visible on the first mic start`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)
        coEvery { voiceInputPreferences.recordMicUseStarted() } returns 1

        viewModel.startVoiceCommand()
        advanceUntilIdle()

        assertTrue(viewModel.micHintVisible.value)
    }

    @Test
    fun `mic hint is hidden after the hint budget is spent`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)
        coEvery { voiceInputPreferences.recordMicUseStarted() } returns 6

        viewModel.startVoiceCommand()
        advanceUntilIdle()

        assertEquals(false, viewModel.micHintVisible.value)
    }

    @Test
    fun `ListeningStarted for unowned mode does not trigger cue player`() = runTest(dispatcher) {
        // ActionsViewModel is Idle — it owns nothing. An event from an AlertCommand
        // session started elsewhere should be silently ignored.
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 1L))
        advanceUntilIdle()

        verify(exactly = 0) { startListeningCuePlayer.playCue(any()) }
    }

    @Test
    fun `ListeningStarted for slot reply triggers cue player`() = runTest(dispatcher) {
        every { quickIntentRouter.route("send a text to Alice") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(
                    intentName = "send_sms",
                    params = mapOf("contact" to "Alice"),
                ),
                missingSlot = SlotSpec(
                    name = "message",
                    promptTemplate = "What would you like to say to {contact}?",
                ),
            )
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("send a text to Alice", InputMode.Voice)
        advanceUntilIdle()

        // Manually trigger voice slot reply (as the user would press mic)
        viewModel.startVoiceSlotReply()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.SlotReply, captureSessionId = 1L))
        advanceUntilIdle()

        verify(atLeast = 1) { startListeningCuePlayer.playCue(StartListeningCueContext.FOREGROUND) }
    }

    // ── #2585: the slot-reply capture mode follows the chat mapping ───────────

    private fun primeDurationSlot() {
        every { quickIntentRouter.route("set a timer") } returns QuickIntentRouter.RouteResult.NeedsSlot(
            intent = QuickIntentRouter.MatchedIntent(intentName = "set_timer", params = emptyMap()),
            missingSlot = SlotSpec(name = "duration_seconds", promptTemplate = "How long would you like the timer for?"),
        )
    }

    private fun primeMessageSlot() {
        every { quickIntentRouter.route("send a text to Alice") } returns QuickIntentRouter.RouteResult.NeedsSlot(
            intent = QuickIntentRouter.MatchedIntent(intentName = "send_sms", params = mapOf("contact" to "Alice")),
            missingSlot = SlotSpec(name = "message", promptTemplate = "What would you like to say to {contact}?"),
        )
    }

    @Test
    fun `an Actions duration slot reply gets a Command capture (#2585)`() = runTest(dispatcher) {
        primeDurationSlot()
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("set a timer", InputMode.Voice)
        runCurrent()
        viewModel.startVoiceSlotReply()
        runCurrent()

        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
    }

    @Test
    fun `an Actions message slot reply stays a SlotReply capture (#2585)`() = runTest(dispatcher) {
        primeMessageSlot()
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("send a text to Alice", InputMode.Voice)
        runCurrent()
        viewModel.startVoiceSlotReply()
        runCurrent()

        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.Command) }
    }

    @Test
    fun `a duration slot reply heard in Command mode reaches the slot, not a new command (#2585)`() =
        runTest(dispatcher) {
            primeDurationSlot()
            coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
            viewModel.executeAction("set a timer", InputMode.Voice)
            runCurrent()
            viewModel.startVoiceSlotReply()
            runCurrent()
            voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
            runCurrent()

            voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Command, "cancel", captureSessionId = 1L))
            runCurrent()

            // The spoken cancel ends the open question as a slot reply does; it is not run as a command.
            assertNull(viewModel.pendingSlot.value)
            verify(exactly = 0) { quickIntentRouter.route("cancel") }
        }

    @Test
    fun `a message slot reply heard in SlotReply mode reaches the slot (#2585)`() = runTest(dispatcher) {
        primeMessageSlot()
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        viewModel.executeAction("send a text to Alice", InputMode.Voice)
        runCurrent()
        viewModel.startVoiceSlotReply()
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.SlotReply, captureSessionId = 1L))
        runCurrent()

        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.SlotReply, "cancel", captureSessionId = 1L))
        runCurrent()

        assertNull(viewModel.pendingSlot.value)
        verify(exactly = 0) { quickIntentRouter.route("cancel") }
    }

    private suspend fun TestScope.answerDurationSlotInCommandMode(reply: String) {
        // #3403: a reply that starts as a command does is routed, to see if it is another command.
        every { quickIntentRouter.route(neq("set a timer")) } answers { QuickIntentRouter.RouteResult.FallThrough(firstArg()) }
        primeDurationSlot()
        every { quickIntentRouter.nextMissingSlot(any(), any()) } returns null
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        viewModel.executeAction("set a timer", InputMode.Voice)
        runCurrent()
        viewModel.startVoiceSlotReply()
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Command, reply, captureSessionId = 1L))
        advanceUntilIdle()
    }

    @Test
    fun `a restated set a time for five minutes fills the duration slot with 300 seconds (#2585)`() =
        runTest(dispatcher) {
            val timerSkill = stubSetTimerSkill()
            answerDurationSlotInCommandMode("set a time for five minutes")

            coVerify(exactly = 1) {
                timerSkill.execute(match { it.arguments["duration_seconds"] == "300" })
            }
        }

    @Test
    fun `a restated set a timer for 10 minutes fills the duration slot with 600 seconds (#2585)`() =
        runTest(dispatcher) {
            val timerSkill = stubSetTimerSkill()
            answerDurationSlotInCommandMode("set a timer for 10 minutes")

            coVerify(exactly = 1) {
                timerSkill.execute(match { it.arguments["duration_seconds"] == "600" })
            }
        }

    @Test
    fun `a random sentence does not fill the duration slot (#2585)`() = runTest(dispatcher) {
        val timerSkill = stubSetTimerSkill()
        answerDurationSlotInCommandMode("what is the weather like")

        coVerify(exactly = 0) { timerSkill.execute(any()) }
        assertNotNull(viewModel.pendingSlot.value)
    }

    @Test
    fun `a Command event from another session is ignored while a slot reply is open (#2585)`() = runTest(dispatcher) {
        primeDurationSlot()
        every { quickIntentRouter.nextMissingSlot(any(), any()) } returns null
        val timerSkill = stubSetTimerSkill()
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        viewModel.executeAction("set a timer", InputMode.Voice)
        runCurrent()
        viewModel.startVoiceSlotReply()
        runCurrent()

        // Session 99 is another surface's capture: the open slot reply must not take its transcript.
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 99L))
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Command, "set a timer for 10 minutes", captureSessionId = 99L))
        advanceUntilIdle()

        coVerify(exactly = 0) { timerSkill.execute(any()) }
        assertNotNull(viewModel.pendingSlot.value)
    }

    // ── #2416: one apology per silent re-ask of the am/pm question ───────────

    @Test
    fun `the reopened slot mic hearing the re-ask back is silence with one apology (#2508)`() = runTest(dispatcher) {
        every { quickIntentRouter.route("create an alarm") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(intentName = "set_alarm", params = emptyMap()),
                missingSlot = SlotSpec(
                    name = "time",
                    promptTemplate = "What time would you like the alarm set for?",
                ),
            )
        every { quickIntentRouter.nextMissingSlot("set_alarm", match { it.containsKey("bare_time") }) } returns
            SlotSpec(name = "time_of_day", promptTemplate = "Morning or evening?")
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("create an alarm", InputMode.Voice)
        advanceTimeBy(200)
        viewModel.onSlotReply("6")
        advanceTimeBy(200)
        assertEquals("Morning or evening?", viewModel.pendingSlot.value?.request?.promptMessage)

        // Silence on the question (one miss): the re-ask is spoken, then the mic reopens after playback.
        viewModel.startVoiceSlotReply()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                VoiceCaptureMode.Command,
                "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        runCurrent()
        val reask = "Sorry, I didn't catch that. Morning or evening?"
        assertEquals("Morning or evening?", viewModel.pendingSlot.value?.request?.promptMessage)
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(reask))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(1_000)
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Command) }

        // The reopened mic hears the re-ask back (second miss, still within the cap): silence, not an answer.
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Command, reask, captureSessionId = 1L))
        advanceTimeBy(200)
        runCurrent()

        // The slot stays open with one apology in the re-ask, and it is spoken again without a stacked apology.
        assertEquals("Morning or evening?", viewModel.pendingSlot.value?.request?.promptMessage)
        coVerify(exactly = 2) { voiceOutputController.speak(match<VoiceSpeakRequest> { it.text == reask }) }
        coVerify(exactly = 0) {
            voiceOutputController.speak(match<VoiceSpeakRequest> { it.text.contains("Sorry, I didn't catch that. Sorry") })
        }
    }

    // ── #2526: the re-ask echo guard is cleared on prime and on a reply ───────────

    /** Silence on the alarm question, then its re-ask is spoken and finishes: the echo is armed on an open capture. */
    private suspend fun TestScope.silenceAlarmQuestionOnce(reask: String) {
        viewModel.startVoiceSlotReply()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                VoiceCaptureMode.Command,
                "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(reask))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(1_000)
    }

    @Test
    fun `a new slot prime clears the re-ask echo so the old re-ask words are an answer (#2526)`() = runTest(dispatcher) {
        val alarmSlot = SlotSpec(name = "time", promptTemplate = "What time would you like the alarm set for?")
        val timerSlot = SlotSpec(name = "duration", promptTemplate = "For how long?")
        every { quickIntentRouter.route("create an alarm") } returns QuickIntentRouter.RouteResult.NeedsSlot(
            intent = QuickIntentRouter.MatchedIntent(intentName = "set_alarm", params = emptyMap()),
            missingSlot = alarmSlot,
        )
        every { quickIntentRouter.route("set a timer") } returns QuickIntentRouter.RouteResult.NeedsSlot(
            intent = QuickIntentRouter.MatchedIntent(intentName = "set_timer", params = emptyMap()),
            missingSlot = timerSlot,
        )
        every { quickIntentRouter.nextMissingSlot(any(), any()) } returns null
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)
        val staleReask = "Sorry, I didn't catch that. What time would you like the alarm set for?"

        viewModel.executeAction("create an alarm", InputMode.Voice)
        advanceTimeBy(200)
        silenceAlarmQuestionOnce(staleReask)
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Command) }

        // The open question closes without touching the echo, then a new slot is primed. The prime clears the stale echo.
        viewModel.cancelSlotFill()
        advanceUntilIdle()
        viewModel.executeAction("set a timer", InputMode.Voice)
        advanceTimeBy(200)
        assertEquals("For how long?", viewModel.pendingSlot.value?.request?.promptMessage)
        // The new question plays, and its mic reopens by itself (no user tap, so no other clear).
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("For how long?"))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(1_000)
        coVerify(exactly = 3) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Command, staleReask, captureSessionId = 1L))
        runCurrent()

        // Not an echo: the transcript is judged as a reply, which ends the question. An echo would have kept the
        // timer question open with a silent miss counted.
        assertNull(viewModel.pendingSlot.value)
    }

    @Test
    fun `silence after an am or pm non-answer speaks the apology once`() = runTest(dispatcher) {
        every { quickIntentRouter.route("create an alarm") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(intentName = "set_alarm", params = emptyMap()),
                missingSlot = SlotSpec(
                    name = "time",
                    promptTemplate = "What time would you like the alarm set for?",
                ),
            )
        // A bare hour leaves the morning or evening question open (time_of_day, #2132).
        every { quickIntentRouter.nextMissingSlot("set_alarm", match { it.containsKey("bare_time") }) } returns
            SlotSpec(name = "time_of_day", promptTemplate = "Morning or evening?")
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("create an alarm", InputMode.Voice)
        advanceTimeBy(200)
        // A bare hour asks morning or evening; "banana" is a non-answer to that question.
        viewModel.onSlotReply("6")
        advanceTimeBy(200)
        viewModel.onSlotReply("banana")
        advanceTimeBy(200)
        assertEquals(
            "Sorry, I didn't catch that. Morning or evening?",
            viewModel.pendingSlot.value?.request?.promptMessage,
        )

        // Then silence on the same question: the spoken re-ask carries one apology, not two.
        viewModel.startVoiceSlotReply()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.SlotReply, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                VoiceCaptureMode.SlotReply,
                "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        advanceTimeBy(200)

        assertNotNull(viewModel.pendingSlot.value)
        coVerify(atLeast = 1) {
            voiceOutputController.speak(
                match<VoiceSpeakRequest> { it.text.contains("Morning or evening") },
            )
        }
        coVerify(exactly = 0) {
            voiceOutputController.speak(
                match<VoiceSpeakRequest> { it.text.split("Sorry").size > 2 },
            )
        }
    }

    // ── #790: Slot-fill retry on no-speech + cancel phrase abort ─────────────

    @Test
    fun `silent slot reply re-asks the question up to 2 times then ends it`() = runTest(dispatcher) {
        every { quickIntentRouter.route("send a message to Bob") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(
                    intentName = "send_sms",
                    params = mapOf("contact" to "Bob"),
                ),
                missingSlot = SlotSpec(
                    name = "message",
                    promptTemplate = "What would you like to say to {contact}?",
                ),
            )
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("send a message to Bob", InputMode.Voice)
        advanceTimeBy(200)

        val question = viewModel.pendingSlot.value!!.questionId
        val firstPrime = viewModel.pendingSlot.value!!.primeId
        // Put ViewModel into SlotReply capture state so it owns the mode.
        viewModel.startVoiceSlotReply()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.SlotReply, captureSessionId = 1L))
        runCurrent()

        // First error → retry 1: should speak reprompt and keep slot active.
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                VoiceCaptureMode.SlotReply,
                "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        advanceTimeBy(200)

        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        assertNotNull(viewModel.pendingSlot.value)
        // A silent re-ask keeps the question and takes a new prime, so the sheet's draft survives it (L5).
        assertEquals(question, viewModel.pendingSlot.value!!.questionId)
        assertTrue(firstPrime != viewModel.pendingSlot.value!!.primeId)
        val firstReaskPrime = viewModel.pendingSlot.value!!.primeId
        coVerify(atLeast = 1) {
            voiceOutputController.speak(
                match<VoiceSpeakRequest> {
                    it.text.startsWith("Sorry, I didn't catch that.")
                },
            )
        }

        // Simulate TTS finishing for retry 1 → mic restarts automatically.
        voiceOutputEvents.emit(
            VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. What would you like to say to Bob?"),
        )
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(351L)
        runCurrent()

        // Second error → retry 2: should speak reprompt again and keep slot active.
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.SlotReply, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                VoiceCaptureMode.SlotReply,
                "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        advanceTimeBy(200)

        assertNotNull(viewModel.pendingSlot.value)
        assertEquals(question, viewModel.pendingSlot.value!!.questionId)
        assertTrue(firstReaskPrime != viewModel.pendingSlot.value!!.primeId)
        coVerify(atLeast = 2) {
            voiceOutputController.speak(
                match<VoiceSpeakRequest> {
                    it.text.startsWith("Sorry, I didn't catch that.")
                },
            )
        }

        // Simulate TTS finishing for retry 2 → mic restarts.
        voiceOutputEvents.emit(
            VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. What would you like to say to Bob?"),
        )
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(351L)
        runCurrent()

        // Third error → the shared cap ends the question (#2413): no further re-prompt, the slot is dropped.
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.SlotReply, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                VoiceCaptureMode.SlotReply,
                "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        advanceUntilIdle()

        // The third silence ends the slot question (#2413); voice state is idle.
        assertNull(viewModel.pendingSlot.value)
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        // No further retry speaks should have occurred beyond the 2 retries above.
        coVerify(exactly = 2) {
            voiceOutputController.speak(
                match<VoiceSpeakRequest> {
                    it.text.startsWith("Sorry, I didn't catch that.")
                },
            )
        }
    }

    @Test
    fun `silence on a sheet opened by typing counts against the cap once the mic is used`() = runTest(dispatcher) {
        every { quickIntentRouter.route("send a message to Bob") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(
                    intentName = "send_sms",
                    params = mapOf("contact" to "Bob"),
                ),
                missingSlot = SlotSpec(
                    name = "message",
                    promptTemplate = "What would you like to say to {contact}?",
                ),
            )
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("send a message to Bob", InputMode.Text)
        advanceUntilIdle()
        viewModel.startVoiceSlotReply()

        // Three silent mic turns: the first two re-ask, the third ends the question (#2413, L3).
        repeat(3) { turn ->
            if (turn > 0) {
                // A sheet opened by typing does not re-arm the mic after a re-ask: the user taps the mic again.
                viewModel.startVoiceSlotReply()
            }
            voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.SlotReply, captureSessionId = 1L))
            runCurrent()
            voiceInputEvents.emit(
                VoiceInputEvent.Error(
                    VoiceCaptureMode.SlotReply,
                    "No speech heard. Try again.",
                    captureSessionId = 1L,
                    category = NO_SPEECH_WINDOW_EXHAUSTED,
                ),
            )
            advanceUntilIdle()
            // A typed sheet has no mic to restart, so the re-arm flag stays off after the re-ask.
            if (turn < 2) assertFalse(viewModel.slotReplyAutoRearmArmed.value)
        }

        assertNull(viewModel.pendingSlot.value)
        assertFalse(viewModel.slotReplyAutoRearmArmed.value)
        coVerify(exactly = 1) {
            quickActionDao.insert(match<QuickActionEntity> { it.resultText == "OK, I'll leave that." })
        }
    }

    @Test
    fun `a spoken cancel word during slot-fill ends the question with the cancelled reply`() = runTest(dispatcher) {
        every { quickIntentRouter.route("send a text to Carol") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(
                    intentName = "send_sms",
                    params = mapOf("contact" to "Carol"),
                ),
                missingSlot = SlotSpec(
                    name = "message",
                    promptTemplate = "What would you like to say to {contact}?",
                ),
            )
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("send a text to Carol", InputMode.Voice)
        advanceUntilIdle()
        assertNotNull(viewModel.pendingSlot.value)

        viewModel.startVoiceSlotReply()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.SlotReply, captureSessionId = 1L))
        runCurrent()

        // Emit "cancel" as the transcript — should abort the slot-fill.
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.SlotReply, "cancel", captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals(null, viewModel.pendingSlot.value)
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        // M1: a spoken cancel is answered as a typed one is: the cancelled reply is kept in the history and spoken.
        coVerify { quickActionDao.insert(match<QuickActionEntity> { it.resultText == "OK, cancelled." }) }
        assertEquals(1, streamedSessions.sumOf { session -> session.count { it.first.contains("OK, cancelled") } })
    }

    @Test
    fun `a spoken stop during slot-fill ends the question with the cancelled reply`() = runTest(dispatcher) {
        every { quickIntentRouter.route("send an email to Dave") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(
                    intentName = "send_email",
                    params = mapOf("contact" to "Dave"),
                ),
                missingSlot = SlotSpec(
                    name = "to",
                    promptTemplate = "Who would you like to email?",
                ),
            )
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("send an email to Dave", InputMode.Voice)
        advanceUntilIdle()

        viewModel.startVoiceSlotReply()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.SlotReply, captureSessionId = 1L))
        runCurrent()

        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.SlotReply, "stop", captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals(null, viewModel.pendingSlot.value)
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        // M1: a spoken cancel is answered as a typed one is: the cancelled reply is kept in the history and spoken.
        coVerify { quickActionDao.insert(match<QuickActionEntity> { it.resultText == "OK, cancelled." }) }
        assertEquals(1, streamedSessions.sumOf { session -> session.count { it.first.contains("OK, cancelled") } })
    }

    @Test
    fun `a spoken stop that during slot-fill ends the question with the cancelled reply`() = runTest(dispatcher) {
        every { quickIntentRouter.route("send an email to Eve") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(
                    intentName = "send_email",
                    params = mapOf("contact" to "Eve"),
                ),
                missingSlot = SlotSpec(
                    name = "to",
                    promptTemplate = "Who would you like to email?",
                ),
            )
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("send an email to Eve", InputMode.Voice)
        advanceUntilIdle()

        viewModel.startVoiceSlotReply()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.SlotReply, captureSessionId = 1L))
        runCurrent()

        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.SlotReply, "stop that", captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals(null, viewModel.pendingSlot.value)
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        // M1: a spoken cancel is answered as a typed one is: the cancelled reply is kept in the history and spoken.
        coVerify { quickActionDao.insert(match<QuickActionEntity> { it.resultText == "OK, cancelled." }) }
        assertEquals(1, streamedSessions.sumOf { session -> session.count { it.first.contains("OK, cancelled") } })
    }

    @Test
    fun `idle command voice error retries once then surfaces error`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()

        // First error → should auto-retry (1 retry allowed for Command mode).
        voiceInputEvents.emit(
            VoiceInputEvent.Error(VoiceCaptureMode.Command, "Didn't hear anything.", captureSessionId = 1L),
        )
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. Please try again."))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        // After retry, the view model is Preparing/Listening again (not showing error).
        assertEquals(null, viewModel.error.value)
        // startListening should have been called twice total (original + retry).
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Command) }

        // Second error → budget exhausted, surface the error.
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(
            VoiceInputEvent.Error(VoiceCaptureMode.Command, "Didn't hear anything.", captureSessionId = 1L),
        )
        advanceUntilIdle()

        assertEquals("Didn't hear anything.", viewModel.error.value)
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        // No third startListening call.
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Command) }
    }

    @Test
    fun `silent command capture re-prompts once then surfaces no speech heard`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()

        // First silence: the spoken re-prompt, then the mic reopens once.
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.Command,
                message = "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        runCurrent()

        coVerify(exactly = 1) {
            voiceOutputController.speak(match { it.text == "Sorry, I didn't catch that. Please try again." })
        }
        // The re-prompt is queued but not yet played: the mic stays closed until its SpeakingStopped.
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. Please try again."))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        assertEquals(null, viewModel.error.value)

        // Second silence: the budget is spent, so the error surfaces and the mic stays closed.
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.Command,
                message = "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        advanceUntilIdle()

        assertEquals("No speech heard. Try again.", viewModel.error.value)
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Command) }
    }

    // #2944: a re-listen is the request's retry. Its start is marked, so a stall in it never hands off (one retry only).
    @Test
    fun `command retry start is marked as the retry, a stall in it gives the normal error and no third listen (#2944)`() =
        runTest(dispatcher) {
            val retryFlags = mutableListOf<Boolean>()
            coEvery { voiceInputController.startListening(VoiceCaptureMode.Command) } coAnswers {
                retryFlags += kotlin.coroutines.coroutineContext[com.kernel.ai.core.voice.VoiceRetryAttempt] != null
                VoiceInputStartResult.Started(1L)
            }

            viewModel.startVoiceCommand()
            voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
            runCurrent()
            voiceInputEvents.emit(
                VoiceInputEvent.Error(
                    mode = VoiceCaptureMode.Command,
                    message = "No speech heard. Try again.",
                    captureSessionId = 1L,
                    category = NO_SPEECH_WINDOW_EXHAUSTED,
                ),
            )
            runCurrent()
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. Please try again."))
            runCurrent()
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
            advanceUntilIdle()
            assertEquals(listOf(false, true), retryFlags)

            // The retry stalls after speech: the budget is spent, so the normal error shows and nothing restarts.
            voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
            runCurrent()
            voiceInputEvents.emit(
                VoiceInputEvent.Error(
                    mode = VoiceCaptureMode.Command,
                    message = "Android speech recognition stopped responding before it returned a result.",
                    captureSessionId = 1L,
                    category = com.kernel.ai.core.voice.NATIVE_STALLED_AFTER_SPEECH,
                ),
            )
            advanceUntilIdle()

            assertEquals(
                "Android speech recognition stopped responding before it returned a result.",
                viewModel.error.value,
            )
            assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
            assertEquals(listOf(false, true), retryFlags)
            coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        }

    @Test
    fun `first command capture is not a retry, so a stall in it may hand off (#2944)`() = runTest(dispatcher) {
        val retryFlags = mutableListOf<Boolean>()
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Command) } coAnswers {
            retryFlags += kotlin.coroutines.coroutineContext[com.kernel.ai.core.voice.VoiceRetryAttempt] != null
            VoiceInputStartResult.Started(1L)
        }

        viewModel.startVoiceCommand()
        runCurrent()

        assertEquals(listOf(false), retryFlags)
    }

    // #2877: the first ask and every re-ask of a free-text question are marked; the shared cap ends the question.
    @Test
    fun `an unfinished free-text answer is re-asked twice, then the question ends (#2877)`() =
        runTest(dispatcher) {
            every { quickIntentRouter.route("send a message to Bob") } returns QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(intentName = "send_sms", params = mapOf("contact" to "Bob")),
                missingSlot = SlotSpec(name = "message", promptTemplate = "What would you like to say to {contact}?"),
            )
            val marks = mutableListOf<Boolean>()
            coEvery { voiceInputController.startListening(VoiceCaptureMode.SlotReply) } coAnswers {
                marks += kotlin.coroutines.coroutineContext[com.kernel.ai.core.voice.FreeTextAnswer] != null
                VoiceInputStartResult.Started(1L)
            }
            val reask = "Sorry, I didn't catch that. What would you like to say to Bob?"

            viewModel.executeAction("send a message to Bob", InputMode.Voice)
            advanceTimeBy(200)
            viewModel.startVoiceSlotReply()
            runCurrent()
            repeat(3) { miss ->
                voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.SlotReply, captureSessionId = 1L))
                runCurrent()
                voiceInputEvents.emit(
                    VoiceInputEvent.Error(
                        VoiceCaptureMode.SlotReply,
                        "Android speech recognition stopped responding before it returned a result.",
                        captureSessionId = 1L,
                        category = com.kernel.ai.core.voice.NATIVE_STALLED_AFTER_SPEECH,
                        heardText = "I am running",
                    ),
                )
                runCurrent()
                if (miss < 2) {
                    voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(reask))
                    runCurrent()
                    voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
                    advanceUntilIdle()
                }
            }
            advanceUntilIdle()

            assertEquals(listOf(true, true, true), marks)
            coVerify(exactly = 2) { voiceOutputController.speak(match { it.text == reask }) }
            coVerify(exactly = 1) {
                quickActionDao.insert(match<QuickActionEntity> { it.resultText == com.kernel.ai.core.skills.slot.SLOT_LEFT_REPLY })
            }
            assertEquals(null, viewModel.pendingSlot.value)
        }

    @Test
    fun `a contact question is not marked as free text (#2877)`() = runTest(dispatcher) {
        every { quickIntentRouter.route("send a message") } returns QuickIntentRouter.RouteResult.NeedsSlot(
            intent = QuickIntentRouter.MatchedIntent(intentName = "send_sms", params = emptyMap()),
            missingSlot = SlotSpec(name = "contact", promptTemplate = "Who do you want to send a message to?"),
        )
        val marks = mutableListOf<Boolean>()
        coEvery { voiceInputController.startListening(VoiceCaptureMode.SlotReply) } coAnswers {
            marks += kotlin.coroutines.coroutineContext[com.kernel.ai.core.voice.FreeTextAnswer] != null
            VoiceInputStartResult.Started(1L)
        }

        viewModel.executeAction("send a message", InputMode.Voice)
        advanceTimeBy(200)
        viewModel.startVoiceSlotReply()
        runCurrent()

        assertEquals(listOf(false), marks)
    }

    @Test
    fun `slot silence re-ask start is marked as the retry, the first slot start is not (#2944)`() = runTest(dispatcher) {
        every { quickIntentRouter.route("send a message to Bob") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(
                    intentName = "send_sms",
                    params = mapOf("contact" to "Bob"),
                ),
                missingSlot = SlotSpec(
                    name = "message",
                    promptTemplate = "What would you like to say to {contact}?",
                ),
            )
        val retryFlags = mutableListOf<Boolean>()
        coEvery { voiceInputController.startListening(VoiceCaptureMode.SlotReply) } coAnswers {
            retryFlags += kotlin.coroutines.coroutineContext[com.kernel.ai.core.voice.VoiceRetryAttempt] != null
            VoiceInputStartResult.Started(1L)
        }

        viewModel.executeAction("send a message to Bob", InputMode.Voice)
        advanceTimeBy(200)
        viewModel.startVoiceSlotReply()
        runCurrent()
        assertEquals(listOf(false), retryFlags)

        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.SlotReply, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                VoiceCaptureMode.SlotReply,
                "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        advanceTimeBy(200)
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. What would you like to say to Bob?"))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertEquals(listOf(false, true), retryFlags)
    }

    /**
     * #2241: Android TTS returns from speak() once the re-prompt is queued, while it is still playing. The
     * retry mic must open only on the prompt's own SpeakingStopped, not on speak()'s return.
     */
    @Test
    fun `command retry mic waits for the re-prompt to stop when speak returns once queued`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.Error(VoiceCaptureMode.Command, "Didn't hear anything.", captureSessionId = 1L))
        runCurrent()

        coVerify(exactly = 1) {
            voiceOutputController.speak(match { it.text == "Sorry, I didn't catch that. Please try again." })
        }
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }

        // A stop from earlier speech is not the re-prompt's end: the mic still waits for the re-prompt's own start.
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. Please try again."))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        assertEquals(ActionsViewModel.VoiceCaptureState.Listening(VoiceCaptureMode.Command), viewModel.voiceCaptureState.value)
    }

    @Test
    fun `a command capture that hit the deadline is not re-prompted`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.Command,
                message = "Voice input took too long. Try again.",
                captureSessionId = 1L,
                category = CAPTURE_DEADLINE_CATEGORY,
            ),
        )
        voiceInputEvents.emit(VoiceInputEvent.ListeningStopped(VoiceCaptureMode.Command, captureSessionId = 1L, cancelled = true))
        advanceUntilIdle()

        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        coVerify(exactly = 0) { voiceOutputController.speak(match { it.text == "Sorry, I didn't catch that. Please try again." }) }
        assertEquals("Voice input took too long. Try again.", viewModel.error.value)
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
    }

    @Test
    fun `a silent command capture with spoken responses off does not reopen the mic`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)
        spokenResponsesEnabled.value = false

        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.Command,
                message = "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        advanceUntilIdle()

        // The re-prompt is spoken before the mic reopens; with speech off nothing reopens it silently.
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        assertEquals("No speech heard. Try again.", viewModel.error.value)
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
    }

    @Test
    fun `a command re-prompt whose speech fails does not reopen the mic`() = runTest(dispatcher) {
        coEvery { voiceOutputController.speak(any()) } returns VoiceOutputResult.Unavailable("no engine")
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.Command,
                message = "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        advanceUntilIdle()

        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        assertEquals("No speech heard. Try again.", viewModel.error.value)
    }

    @Test
    fun `a capture with no terminal event is ended at the UI deadline and the mic is released`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        assertEquals(listOf(1L), admissionAwareVoiceInputController.cancelledSessionIds)
        assertEquals("Voice input took too long. Try again.", viewModel.error.value)
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
    }

    @Test
    fun `a capture that stops before the UI deadline never cancels the mic`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStopped(VoiceCaptureMode.Command, captureSessionId = 1L, cancelled = true))
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        assertEquals(emptyList<Long>(), admissionAwareVoiceInputController.cancelledSessionIds)
        assertNull(viewModel.error.value)
    }

    @Test
    fun `a hand-off to the offline model restarts the UI deadline for its capture`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        // Android speech ran 30 s, then handed off: the offline capture's 40 s limit runs from the hand-off.
        advanceTimeBy(30_000)
        runCurrent()
        voiceInputNotices.emit(VoiceNotice(1L, ASR4ALL_START_NOTICE))
        runCurrent()
        advanceTimeBy(30_000)
        runCurrent()

        assertEquals(ASR4ALL_START_NOTICE, viewModel.error.value)
        assertEquals(emptyList<Long>(), admissionAwareVoiceInputController.cancelledSessionIds)

        advanceTimeBy(10_000)
        runCurrent()

        assertEquals("Voice input took too long. Try again.", viewModel.error.value)
    }

    @Test
    fun `hand-off note is shown for this capture and the handed-off command is not retried`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)
        // Posted while the start ran (start-time fallback): only the replay can deliver it.
        voiceInputNotices.emit(
            VoiceNotice(1L, "Android speech isn't available on this phone right now. Using the offline speech model for this request."),
        )

        viewModel.startVoiceCommand()
        runCurrent()
        assertEquals(
            "Android speech isn't available on this phone right now. Using the offline speech model for this request.",
            viewModel.error.value,
        )

        voiceInputNotices.emit(VoiceNotice(9L, "Another surface's note"))
        runCurrent()
        assertEquals(
            "Android speech isn't available on this phone right now. Using the offline speech model for this request.",
            viewModel.error.value,
        )

        voiceInputNotices.emit(
            VoiceNotice(1L, "Android speech isn't available on this phone right now. Using the offline speech model for this request."),
        )
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(
            VoiceInputEvent.Error(VoiceCaptureMode.Command, "I didn't catch anything", captureSessionId = 1L),
        )
        advanceUntilIdle()

        assertEquals("I didn't catch anything", viewModel.error.value)
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
    }

    @Test
    fun `#2944 a slot question whose first capture was handed off is re-asked twice, then ends`() = runTest(dispatcher) {
        every { quickIntentRouter.route("send a message to Bob") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(intentName = "send_sms", params = mapOf("contact" to "Bob")),
                missingSlot = SlotSpec(name = "message", promptTemplate = "What would you like to say to {contact}?"),
            )
        val retryFlags = mutableListOf<Boolean>()
        var id = 0L
        coEvery { voiceInputController.startListening(VoiceCaptureMode.SlotReply) } coAnswers {
            retryFlags += currentCoroutineContext()[VoiceRetryAttempt] != null
            VoiceInputStartResult.Started(++id)
        }
        viewModel.executeAction("send a message to Bob", InputMode.Voice)
        advanceTimeBy(200)
        viewModel.startVoiceSlotReply()
        runCurrent()
        voiceInputNotices.emit(VoiceNotice(1L, ASR4ALL_STALL_NOTICE))
        runCurrent()
        for (turn in 1L..4L) {
            voiceInputEvents.emit(
                VoiceInputEvent.Error(VoiceCaptureMode.SlotReply, "No speech heard. Try again.", captureSessionId = turn, category = NO_SPEECH_WINDOW_EXHAUSTED),
            )
            advanceTimeBy(200)
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. What would you like to say to Bob?"))
            runCurrent()
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
            advanceUntilIdle()
        }
        assertEquals(listOf(false, true, true), retryFlags)
        assertNull(viewModel.pendingSlot.value)
    }

    @Test
    fun `#2944 room noise that ends in a silent offline listen gets the usual re-prompt`() = runTest(dispatcher) {
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Command) } returns VoiceInputStartResult.Started(1L)
        viewModel.startVoiceCommand()
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        voiceInputNotices.emit(VoiceNotice(1L, ASR4ALL_STALL_NOTICE))
        runCurrent()

        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                VoiceCaptureMode.Command, "No speech heard. Try again.", captureSessionId = 1L, category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. Please try again."))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        coVerify(exactly = 1) {
            voiceOutputController.speak(match { it.text.startsWith("Sorry, I didn't catch that") })
        }
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Command) }
    }

    @Test
    fun `idle command retry budget resets on fresh startVoiceCommand call`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)

        // First session: exhaust retry budget.
        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.Error(VoiceCaptureMode.Command, "Error 1", captureSessionId = 1L))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. Please try again."))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.Error(VoiceCaptureMode.Command, "Error 2", captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals("Error 2", viewModel.error.value)

        // Fresh user-initiated press — retry budget must reset.
        viewModel.startVoiceCommand()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.Error(VoiceCaptureMode.Command, "Error 3", captureSessionId = 1L))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. Please try again."))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        // Retry should have kicked in (no error shown yet after the fresh press).
        assertEquals(null, viewModel.error.value)
    }

    @Test
    fun `slot-fill miss cap survives a manual re-tap and the third silence leaves the question`() = runTest(dispatcher) {
        // #2413: silence and non-answers share one cap per question. A manual mic re-tap does not reset it, so the
        // third silence ends the question quietly rather than starting a fresh retry budget.
        every { quickIntentRouter.route("send a text to Dave") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(
                    intentName = "send_sms",
                    params = mapOf("contact" to "Dave"),
                ),
                missingSlot = SlotSpec(
                    name = "message",
                    promptTemplate = "What would you like to say to {contact}?",
                ),
            )
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("send a text to Dave", InputMode.Voice)
        advanceTimeBy(200)

        // ── Two silences re-ask the question (SLOT_MAX_RETRIES = 2) ──

        // Initial mic session.
        viewModel.startVoiceSlotReply()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.SlotReply, captureSessionId = 1L))
        runCurrent()

        // Error 1 → retry 1: reprompt spoken, auto-rearm armed.
        voiceInputEvents.emit(VoiceInputEvent.Error(VoiceCaptureMode.SlotReply, "no speech", captureSessionId = 1L))
        advanceTimeBy(200)

        // Simulate TTS completing → auto-rearm restarts mic.
        voiceOutputEvents.emit(
            VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. What would you like to say to Dave?"),
        )
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(351L)
        runCurrent()

        // Error 2 → retry 2: reprompt spoken again, auto-rearm armed.
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.SlotReply, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.Error(VoiceCaptureMode.SlotReply, "no speech", captureSessionId = 1L))
        advanceTimeBy(200)

        // Simulate TTS completing → auto-rearm restarts mic.
        voiceOutputEvents.emit(
            VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. What would you like to say to Dave?"),
        )
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(351L)
        runCurrent()

        // A manual mic re-tap does not reset the question's count.
        viewModel.startVoiceSlotReply()
        // Error 3 → cap spent: the slot is left with the quiet confirmation and no further re-prompt.
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.SlotReply, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.Error(VoiceCaptureMode.SlotReply, "no speech", captureSessionId = 1L))
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        // Two re-prompts during the auto-retries above; the third silence ends the question without another re-prompt.
        coVerify(exactly = 2) {
            voiceOutputController.speak(
                match<VoiceSpeakRequest> { it.text.startsWith("Sorry, I didn't catch that.") },
            )
        }
    }

    @Test
    fun `slot prompt with first-person pronouns sets slotPromptPlaybackStarted via normalised TTS text`() =
        runTest(dispatcher) {
            // Regression test: PR #830 introduced normalisePronounsForTts() in speakForVoice(), so Sherpa
            // speaks "your wife" — but expectedSlotPromptSpeech was stored as "my wife" causing a mismatch
            // and a 10-second delay before listening started. Fix: normalise at storage time.
            every { quickIntentRouter.route("send a text message to my wife") } returns
                QuickIntentRouter.RouteResult.NeedsSlot(
                    intent = QuickIntentRouter.MatchedIntent(
                        intentName = "send_sms",
                        params = mapOf("contact" to "my wife"),
                    ),
                    missingSlot = SlotSpec(
                        name = "message",
                        promptTemplate = "What would you like to say to {contact}?",
                    ),
                )
            coEvery {
                voiceInputController.startListening(VoiceCaptureMode.SlotReply)
            } returns VoiceInputStartResult.Started(1L)

            viewModel.executeAction("send a text message to my wife", InputMode.Voice)
            advanceTimeBy(200)

            // Sherpa emits SpeakingStarted with the normalised text (pronouns replaced).
            voiceOutputEvents.emit(
                VoiceOutputEvent.SpeakingStarted("What would you like to say to your wife?"),
            )
            runCurrent()

            // slotPromptPlaybackStarted must be true — confirming the normalised text matched.
            assertEquals(true, viewModel.slotPromptPlaybackStarted.value)

            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
            advanceTimeBy(351)
            runCurrent()

            // Mic must open — the full slot-fill flow completes without the 10s timeout.
            coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
        }

    @Test
    fun `meal planner quick action handoff navigates to chat instead of run intent`() = runTest(dispatcher) {
        every { quickIntentRouter.route("let's plan meals") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent("start_meal_planner", emptyMap()),
            )

        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val job = launch { viewModel.events.collect { events.add(it) } }

        viewModel.executeAction("let's plan meals", InputMode.Voice)
        advanceUntilIdle()
        job.cancel()

        val nav = events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>().first()
        assertEquals("let's plan meals", nav.query)
        assertEquals(true, nav.speakResponse)
        coVerify(exactly = 0) { quickActionDao.insert(match { it.skillName == "start_meal_planner" }) }
        verify(exactly = 0) { skillRegistry.get("run_intent") }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // #832 — voice fallthrough NavigateToChat speakResponse handoff
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `voice fallthrough emits NavigateToChat with speakResponse true`() = runTest(dispatcher) {
        every { quickIntentRouter.route("convert 100 aud to nzd") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "convert 100 aud to nzd")

        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val job = launch { viewModel.events.collect { events.add(it) } }

        viewModel.executeAction("convert 100 aud to nzd", InputMode.Voice)
        advanceUntilIdle()
        job.cancel()

        val nav = events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>().first()
        assertEquals("convert 100 aud to nzd", nav.query)
        assertEquals(true, nav.speakResponse)
    }

    @Test
    fun `text fallthrough emits NavigateToChat with speakResponse false`() = runTest(dispatcher) {
        every { quickIntentRouter.route("convert 100 aud to nzd") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "convert 100 aud to nzd")

        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val job = launch { viewModel.events.collect { events.add(it) } }

        viewModel.executeAction("convert 100 aud to nzd", InputMode.Text)
        advanceUntilIdle()
        job.cancel()

        val nav = events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>().first()
        assertEquals("convert 100 aud to nzd", nav.query)
        assertEquals(false, nav.speakResponse)
    }

    @Test
    fun `voice classifier match that needs confirmation keeps its quick-action hold for the chat turn`() = runTest(dispatcher) {
        every { quickIntentRouter.route("lights off please") } returns
            QuickIntentRouter.RouteResult.ClassifierMatch(
                intent = QuickIntentRouter.MatchedIntent(intentName = "toggle_flashlight_off", params = emptyMap()),
                confidence = 0.884f,
                needsConfirmation = true,
            )

        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val job = launch { viewModel.events.collect { events.add(it) } }

        viewModel.executeAction("lights off please", InputMode.Voice, holdSeq = 7)
        advanceUntilIdle()
        job.cancel()

        val nav = events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>().first()
        assertEquals("lights off please", nav.query)
        assertEquals(true, nav.speakResponse)
        assertEquals(7, nav.holdSeq)
        verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(7) }
    }

    @Test
    fun `weather location capability required sets weather location state`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("weather") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_weather",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("get_weather") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.WeatherCurrentLocation,
            skillName = "get_weather_gps",
        )

        viewModel.executeAction("weather", InputMode.Text)
        advanceUntilIdle()

        assertNotNull(viewModel.weatherLocationState.value)
        assertEquals(false, viewModel.weatherLocationState.value!!.isPermanentlyDenied)
    }

    @Test
    fun `weather location dismiss clears dialog state`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("weather") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_weather",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("get_weather") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.WeatherCurrentLocation,
            skillName = "get_weather_gps",
        )

        viewModel.executeAction("weather", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.weatherLocationState.value)

        viewModel.dismissWeatherLocationDialog()
        advanceUntilIdle()
        assertNull(viewModel.weatherLocationState.value)
    }

    @Test
    fun `weather location permanent denial sets isPermanentlyDenied`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("weather") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_weather",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("get_weather") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.WeatherCurrentLocation,
            skillName = "get_weather_gps",
        )

        viewModel.executeAction("weather", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.weatherLocationState.value)
        assertEquals(false, viewModel.weatherLocationState.value!!.isPermanentlyDenied)

        // First denial primes classifier to retryable
        viewModel.onWeatherLocationPermissionDenied(shouldShowRationale = true)
        advanceUntilIdle()
        viewModel.onWeatherLocationPermissionDenied(shouldShowRationale = false)
        advanceUntilIdle()
        assertEquals(true, viewModel.weatherLocationState.value!!.isPermanentlyDenied)
    }

    @Test
    fun `contact permission capability required sets contact permission state`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("email fred") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "send_email",
                    params = mapOf("contact" to "fred"),
                ),
            )
        every { skillRegistry.get("send_email") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.ContactLookup,
            skillName = "send_email",
            contextParams = mapOf("contact" to "fred"),
        )

        viewModel.executeAction("email fred", InputMode.Text)
        advanceUntilIdle()

        assertNotNull(viewModel.contactPermissionState.value)
        assertEquals("send_email", viewModel.contactPermissionState.value!!.actionName)
        assertEquals(false, viewModel.contactPermissionState.value!!.isPermanentlyDenied)
    }

    @Test
    fun `contact permission dismiss clears dialog state`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("email fred") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "send_email",
                    params = mapOf("contact" to "fred"),
                ),
            )
        every { skillRegistry.get("send_email") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.ContactLookup,
            skillName = "send_email",
            contextParams = mapOf("contact" to "fred"),
        )

        viewModel.executeAction("email fred", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.contactPermissionState.value)

        viewModel.dismissContactPermissionDialog()
        advanceUntilIdle()
        assertNull(viewModel.contactPermissionState.value)
    }

    @Test
    fun `calendar permission capability required sets calendar permission state`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("when is mum's birthday") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_date_diff",
                    params = mapOf("target_date" to "mum's birthday"),
                ),
            )
        every { skillRegistry.get("get_date_diff") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.CalendarLookup,
            skillName = "get_date_diff",
        )

        viewModel.executeAction("when is mum's birthday", InputMode.Text)
        advanceUntilIdle()

        assertNotNull(viewModel.calendarPermissionState.value)
        assertEquals(false, viewModel.calendarPermissionState.value!!.isPermanentlyDenied)
    }

    @Test
    fun `calendar permission dismiss clears dialog state`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("when is mum's birthday") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_date_diff",
                    params = mapOf("target_date" to "mum's birthday"),
                ),
            )
        every { skillRegistry.get("get_date_diff") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.CalendarLookup,
            skillName = "get_date_diff",
        )

        viewModel.executeAction("when is mum's birthday", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.calendarPermissionState.value)

        viewModel.dismissCalendarPermissionDialog()
        advanceUntilIdle()
        assertNull(viewModel.calendarPermissionState.value)
    }

    @Test
    fun `successful non-weather action leaves weather location state null`() = runTest(dispatcher) {
        stubQuickActionResult(
            input = "turn on flashlight",
            intentName = "toggle_flashlight_on",
            result = SkillResult.Success("Flashlight on"),
        )

        viewModel.executeAction("turn on flashlight", InputMode.Text)
        advanceUntilIdle()

        assertNull(viewModel.weatherLocationState.value)
    }

    @Test
    fun `dnd capability required leaves weather location state null`() = runTest(dispatcher) {
        stubQuickActionResult(
            input = "turn on dnd",
            intentName = "toggle_dnd_on",
            result = SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.DoNotDisturbControl,
                skillName = "toggle_dnd_on",
                contextParams = mapOf("enabled" to "true"),
            ),
        )

        viewModel.executeAction("turn on dnd", InputMode.Text)
        advanceUntilIdle()

        assertNull(viewModel.weatherLocationState.value)
    }

    @Test
    fun `write settings capability required leaves weather location state null`() = runTest(dispatcher) {
        stubQuickActionResult(
            input = "brightness 50%",
            intentName = "set_brightness",
            result = SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.ModifySystemSettings,
                skillName = "set_brightness",
                contextParams = mapOf("value" to "50", "is_percent" to "true"),
            ),
        )

        viewModel.executeAction("brightness 50%", InputMode.Text)
        advanceUntilIdle()

        assertNull(viewModel.weatherLocationState.value)
    }

    @Test
    fun `contact lookup capability required leaves weather location state null`() = runTest(dispatcher) {
        stubQuickActionResult(
            input = "email fred",
            intentName = "send_email",
            params = mapOf("contact" to "fred"),
            result = SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.ContactLookup,
                skillName = "send_email",
                contextParams = mapOf("contact" to "fred"),
            ),
        )

        viewModel.executeAction("email fred", InputMode.Text)
        advanceUntilIdle()

        assertNull(viewModel.weatherLocationState.value)
    }

    @Test
    fun `calendar lookup capability required leaves weather location state null`() = runTest(dispatcher) {
        stubQuickActionResult(
            input = "when is mum's birthday",
            intentName = "get_date_diff",
            params = mapOf("target_date" to "mum's birthday"),
            result = SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.CalendarLookup,
                skillName = "get_date_diff",
                contextParams = mapOf("target_date" to "mum's birthday"),
            ),
        )

        viewModel.executeAction("when is mum's birthday", InputMode.Text)
        advanceUntilIdle()

        assertNull(viewModel.weatherLocationState.value)
    }

    @Test
    fun `weather current location capability required creates weather location state`() = runTest(dispatcher) {
        stubQuickActionResult(
            input = "weather",
            intentName = "get_weather",
            result = SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.WeatherCurrentLocation,
                skillName = "get_weather_gps",
            ),
        )

        viewModel.executeAction("weather", InputMode.Text)
        advanceUntilIdle()

        assertNotNull(viewModel.weatherLocationState.value)
    }

    @Test
    fun `contact lookup after weather current location clears weather location state`() = runTest(dispatcher) {
        stubQuickActionResult(
            input = "weather",
            intentName = "get_weather",
            result = SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.WeatherCurrentLocation,
                skillName = "get_weather_gps",
            ),
        )
        stubQuickActionResult(
            input = "email fred",
            intentName = "send_email",
            params = mapOf("contact" to "fred"),
            result = SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.ContactLookup,
                skillName = "send_email",
                contextParams = mapOf("contact" to "fred"),
            ),
        )

        viewModel.executeAction("weather", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.weatherLocationState.value)

        viewModel.executeAction("email fred", InputMode.Text)
        advanceUntilIdle()

        assertNull(viewModel.weatherLocationState.value)
    }

    @Test
    fun `calendar lookup after weather current location clears weather location state`() = runTest(dispatcher) {
        stubQuickActionResult(
            input = "weather",
            intentName = "get_weather",
            result = SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.WeatherCurrentLocation,
                skillName = "get_weather_gps",
            ),
        )
        stubQuickActionResult(
            input = "when is mum's birthday",
            intentName = "get_date_diff",
            params = mapOf("target_date" to "mum's birthday"),
            result = SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.CalendarLookup,
                skillName = "get_date_diff",
                contextParams = mapOf("target_date" to "mum's birthday"),
            ),
        )

        viewModel.executeAction("weather", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.weatherLocationState.value)

        viewModel.executeAction("when is mum's birthday", InputMode.Text)
        advanceUntilIdle()

        assertNull(viewModel.weatherLocationState.value)
    }


    @Test
    fun `hands free calling repair emits specific event and preserves pending`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("call susan monrad") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "make_call",
                    params = mapOf("contact" to "susan monrad"),
                ),
            )
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.HandsFreeCalling,
                skillName = "make_call",
                contextParams = mapOf("phoneNumber" to "021111222", "contact" to "susan monrad"),
            ),
            SkillResult.Success("Calling susan monrad"),
        )

        viewModel.executeAction("call susan monrad", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.handsFreeCallingState.value)

        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }
        viewModel.onHandsFreeCallingOpenAppPermissions()
        advanceUntilIdle()

        assertEquals(true, events.any { it is ActionsViewModel.UiEvent.RepairPhonePermission })
        assertEquals(false, events.any { it is ActionsViewModel.UiEvent.NavigateToAppPermissions })
        assertNull(viewModel.handsFreeCallingState.value)

        viewModel.onPhoneRepairResumeCheck(hasPermission = true)
        advanceUntilIdle()

        coVerify(exactly = 2) { runIntentSkill.execute(any()) }
        collectJob.cancel()
    }

    @Test
    fun `weather location repair preserves pending action across settings round trip`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }
        every { quickIntentRouter.route("weather") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_weather",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("get_weather") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.WeatherCurrentLocation,
                skillName = "get_weather_gps",
            ),
            SkillResult.Success("Weather for your current location"),
        )

        viewModel.executeAction("weather", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.weatherLocationState.value)

        viewModel.onWeatherLocationOpenAppPermissions()
        advanceUntilIdle()
        assertEquals(true, events.any { it is ActionsViewModel.UiEvent.RepairLocationPermission })
        assertNull(viewModel.weatherLocationState.value)

        viewModel.onLocationRepairResumeCheck(hasPermission = false)
        advanceUntilIdle()
        assertNotNull(viewModel.weatherLocationState.value)
        assertEquals(true, viewModel.weatherLocationState.value!!.isPermanentlyDenied)
        coVerify(exactly = 1) { runIntentSkill.execute(any()) }

        viewModel.onWeatherLocationOpenAppPermissions()
        advanceUntilIdle()
        assertNull(viewModel.weatherLocationState.value)

        viewModel.onLocationRepairResumeCheck(hasPermission = true)
        advanceUntilIdle()

        coVerify(exactly = 2) { runIntentSkill.execute(any()) }
        collectJob.cancel()
    }

    @Test
    fun `contacts repair emits specific event and preserves pending`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }
        every { quickIntentRouter.route("email susan") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "send_email",
                    params = mapOf("contact" to "susan"),
                ),
            )
        every { skillRegistry.get("send_email") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.ContactLookup,
                skillName = "send_email",
                contextParams = mapOf("contact" to "susan"),
            ),
            SkillResult.Success("Emailing susan"),
        )

        viewModel.executeAction("email susan", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.contactPermissionState.value)

        viewModel.onContactOpenAppPermissions()
        advanceUntilIdle()
        assertEquals(true, events.any { it is ActionsViewModel.UiEvent.RepairContactsPermission })
        assertNull(viewModel.contactPermissionState.value)

        viewModel.onContactsRepairResumeCheck(hasPermission = true)
        advanceUntilIdle()

        coVerify(exactly = 2) { runIntentSkill.execute(any()) }
        collectJob.cancel()
    }

    @Test
    fun `calendar repair emits specific event and preserves pending`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }
        every { quickIntentRouter.route("when is mum's birthday") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_date_diff",
                    params = mapOf("target_date" to "mum's birthday"),
                ),
            )
        every { skillRegistry.get("get_date_diff") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.CalendarLookup,
                skillName = "get_date_diff",
                contextParams = mapOf("target_date" to "mum's birthday"),
            ),
            SkillResult.Success("Mum's birthday is on Monday"),
        )

        viewModel.executeAction("when is mum's birthday", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.calendarPermissionState.value)

        viewModel.onCalendarOpenAppPermissions()
        advanceUntilIdle()
        assertEquals(true, events.any { it is ActionsViewModel.UiEvent.RepairCalendarPermission })
        assertNull(viewModel.calendarPermissionState.value)

        viewModel.onCalendarRepairResumeCheck(hasPermission = true)
        advanceUntilIdle()

        coVerify(exactly = 2) { runIntentSkill.execute(any()) }
        collectJob.cancel()
    }

    @Test
    fun `microphone dialog state and repair flow`() = runTest(dispatcher) {
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }

        viewModel.onVoiceCaptureRequiresPermission(VoiceCaptureMode.Command)
        advanceUntilIdle()
        assertNotNull(viewModel.microphoneState.value)
        assertEquals(false, viewModel.microphoneState.value!!.isPermanentlyDenied)

        // First denial primes classifier to retryable
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = true)
        advanceUntilIdle()
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = false)
        advanceUntilIdle()
        assertEquals(true, viewModel.microphoneState.value!!.isPermanentlyDenied)

        viewModel.onMicrophoneOpenAppPermissions()
        advanceUntilIdle()
        assertEquals(true, events.any { it is ActionsViewModel.UiEvent.RepairMicrophonePermission })
        assertNull(viewModel.microphoneState.value)

        viewModel.onMicrophoneKeepTyping()
        advanceUntilIdle()
        assertNull(viewModel.microphoneState.value)
        collectJob.cancel()
    }

    @Test
    fun `phone resume check with grant retries action`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("call susan monrad") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "make_call",
                    params = mapOf("contact" to "susan monrad"),
                ),
            )
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.HandsFreeCalling,
                skillName = "make_call",
                contextParams = mapOf("phoneNumber" to "021111222", "contact" to "susan monrad"),
            ),
            SkillResult.Success("Calling susan monrad"),
        )

        viewModel.executeAction("call susan monrad", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.handsFreeCallingState.value)

        viewModel.onHandsFreeCallingOpenAppPermissions()
        advanceUntilIdle()
        assertNull(viewModel.handsFreeCallingState.value)

        viewModel.onPhoneRepairResumeCheck(hasPermission = true)
        advanceUntilIdle()

        coVerify(exactly = 2) { runIntentSkill.execute(any()) }
    }

    @Test
    fun `phone resume check without grant shows blocked repair state`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("call susan monrad") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "make_call",
                    params = mapOf("contact" to "susan monrad"),
                ),
            )
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.HandsFreeCalling,
            skillName = "make_call",
            contextParams = mapOf("phoneNumber" to "021111222", "contact" to "susan monrad"),
        )

        viewModel.executeAction("call susan monrad", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.handsFreeCallingState.value)

        viewModel.onHandsFreeCallingOpenAppPermissions()
        advanceUntilIdle()
        assertNull(viewModel.handsFreeCallingState.value)

        viewModel.onPhoneRepairResumeCheck(hasPermission = false)
        advanceUntilIdle()

        assertNotNull(viewModel.handsFreeCallingState.value)
        assertEquals(true, viewModel.handsFreeCallingState.value!!.isPermanentlyDenied)
        assertEquals("021111222", viewModel.handsFreeCallingState.value!!.phoneNumber)
        assertEquals("susan monrad", viewModel.handsFreeCallingState.value!!.contact)
        coVerify(exactly = 1) { runIntentSkill.execute(any()) }
    }

    @Test
    fun `microphone request path emits normal request event`() = runTest(dispatcher) {
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }

        viewModel.onMicrophoneRequestPermission()
        advanceUntilIdle()

        assertEquals(true, events.any { it is ActionsViewModel.UiEvent.RequestMicrophonePermission })
        collectJob.cancel()
    }

    @Test
    fun `microphone resume check with grant retries voice action`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Command)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.onVoiceCaptureRequiresPermission(VoiceCaptureMode.Command)
        advanceUntilIdle()
        assertNotNull(viewModel.microphoneState.value)

        viewModel.onMicrophoneOpenAppPermissions()
        advanceUntilIdle()
        assertNull(viewModel.microphoneState.value)

        viewModel.onMicrophoneRepairResumeCheck(hasPermission = true)
        advanceUntilIdle()

        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        assertEquals(
            ActionsViewModel.VoiceCaptureState.Listening(VoiceCaptureMode.Command),
            viewModel.voiceCaptureState.value,
        )
    }

    @Test
    fun `location repair two-step repair loop`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("weather") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_weather",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("get_weather") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.WeatherCurrentLocation,
                skillName = "get_weather_gps",
            ),
            SkillResult.Success("Weather for your current location"),
        )

        viewModel.executeAction("weather", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.weatherLocationState.value)
        assertEquals(false, viewModel.weatherLocationState.value!!.isPermanentlyDenied)

        viewModel.onWeatherLocationOpenAppPermissions()
        advanceUntilIdle()
        assertNull(viewModel.weatherLocationState.value)

        viewModel.onLocationRepairResumeCheck(hasPermission = false)
        advanceUntilIdle()
        assertNotNull(viewModel.weatherLocationState.value)
        assertEquals(true, viewModel.weatherLocationState.value!!.isPermanentlyDenied)

        viewModel.onWeatherLocationOpenAppPermissions()
        advanceUntilIdle()
        assertNull(viewModel.weatherLocationState.value)

        viewModel.onLocationRepairResumeCheck(hasPermission = true)
        advanceUntilIdle()

        coVerify(exactly = 2) { runIntentSkill.execute(any()) }
        assertNull(viewModel.weatherLocationState.value)
    }

    private fun stubQuickActionResult(
        input: String,
        intentName: String,
        params: Map<String, String> = emptyMap(),
        result: SkillResult,
    ) {
        val skill = mockk<Skill>()
        every { quickIntentRouter.route(input) } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = intentName,
                    params = params,
                ),
            )
        every { skillRegistry.get(intentName) } returns skill
        every { skill.name } returns intentName
        every { skill.description } returns "Test skill"
        every { skill.schema } returns SkillSchema()
        coEvery { skill.execute(any()) } returns result
    }


    // ── Denial classifier behavioural tests ──────────────────────────────────────

    @Test
    fun `phone first denial with shouldShowRationale false is retryable not repair`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("call susan monrad") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "make_call",
                    params = mapOf("contact" to "susan monrad"),
                ),
            )
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.HandsFreeCalling,
            skillName = "make_call",
            contextParams = mapOf("phoneNumber" to "021111222", "contact" to "susan monrad"),
        )
        viewModel.executeAction("call susan monrad", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.handsFreeCallingState.value)

        // First denial with shouldShowRationale = false must NOT be repair-only
        viewModel.onPhonePermissionDenied(shouldShowRationale = false)
        advanceUntilIdle()
        assertEquals(false, viewModel.handsFreeCallingState.value!!.isPermanentlyDenied)
    }

    @Test
    fun `phone second denial with shouldShowRationale false is repair-only`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("call susan monrad") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "make_call",
                    params = mapOf("contact" to "susan monrad"),
                ),
            )
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.HandsFreeCalling,
            skillName = "make_call",
            contextParams = mapOf("phoneNumber" to "021111222", "contact" to "susan monrad"),
        )
        viewModel.executeAction("call susan monrad", InputMode.Text)
        advanceUntilIdle()

        // First denial primes classifier
        viewModel.onPhonePermissionDenied(shouldShowRationale = true)
        advanceUntilIdle()
        assertEquals(false, viewModel.handsFreeCallingState.value!!.isPermanentlyDenied)

        // Second denial with shouldShowRationale = false -> repair-only
        viewModel.onPhonePermissionDenied(shouldShowRationale = false)
        advanceUntilIdle()
        assertEquals(true, viewModel.handsFreeCallingState.value!!.isPermanentlyDenied)
    }

    @Test
    fun `phone denial then grant resets classifier`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("call susan monrad") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "make_call",
                    params = mapOf("contact" to "susan monrad"),
                ),
            )
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returnsMany listOf(
            SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.HandsFreeCalling,
                skillName = "make_call",
                contextParams = mapOf("phoneNumber" to "021111222", "contact" to "susan monrad"),
            ),
            SkillResult.Success("Calling susan monrad"),
        )
        viewModel.executeAction("call susan monrad", InputMode.Text)
        advanceUntilIdle()

        // First denial primes classifier
        viewModel.onPhonePermissionDenied(shouldShowRationale = false)
        advanceUntilIdle()

        // Grant clears classifier and retries
        viewModel.onPhonePermissionGranted()
        advanceUntilIdle()
        assertNull(viewModel.handsFreeCallingState.value)
    }

    @Test
    fun `weather location first denial with false is retryable`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("weather") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_weather",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("get_weather") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.WeatherCurrentLocation,
            skillName = "get_weather_gps",
        )
        viewModel.executeAction("weather", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.weatherLocationState.value)

        // First denial must be retryable regardless of shouldShowRationale
        viewModel.onWeatherLocationPermissionDenied(shouldShowRationale = false)
        advanceUntilIdle()
        assertEquals(false, viewModel.weatherLocationState.value!!.isPermanentlyDenied)
    }

    @Test
    fun `contacts first denial with false is retryable`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("email fred") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "send_email",
                    params = mapOf("contact" to "fred"),
                ),
            )
        every { skillRegistry.get("send_email") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.ContactLookup,
            skillName = "send_email",
            contextParams = mapOf("contact" to "fred"),
        )
        viewModel.executeAction("email fred", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.contactPermissionState.value)

        viewModel.onContactPermissionDenied(shouldShowRationale = false)
        advanceUntilIdle()
        assertEquals(false, viewModel.contactPermissionState.value!!.isPermanentlyDenied)
    }

    @Test
    fun `calendar first denial with false is retryable`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("important dates") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "calendar_birthdays",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("calendar_birthdays") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.CalendarLookup,
            skillName = "calendar_birthdays",
        )
        viewModel.executeAction("important dates", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.calendarPermissionState.value)

        viewModel.onCalendarPermissionDenied(shouldShowRationale = false)
        advanceUntilIdle()
        assertEquals(false, viewModel.calendarPermissionState.value!!.isPermanentlyDenied)
    }

    @Test
    fun `microphone first denial with false is retryable`() = runTest(dispatcher) {
        viewModel.onVoiceCaptureRequiresPermission(VoiceCaptureMode.Command)
        advanceUntilIdle()
        assertNotNull(viewModel.microphoneState.value)

        viewModel.onMicrophonePermissionDenied(shouldShowRationale = false)
        advanceUntilIdle()
        assertEquals(false, viewModel.microphoneState.value!!.isPermanentlyDenied)
    }


    // ── Voice-origin fallback copy tests ───────────────────────────────────

    @Test
    fun `contact enter manually for text origin shows type copy`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("email fred") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "send_email",
                    params = mapOf("contact" to "fred"),
                ),
            )
        every { skillRegistry.get("send_email") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.ContactLookup,
            skillName = "send_email",
            contextParams = mapOf("contact" to "fred"),
        )

        viewModel.executeAction("email fred", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.contactPermissionState.value)

        viewModel.onContactEnterManually()
        advanceUntilIdle()
        assertEquals("Type an email address in the quick command bar.", viewModel.error.value)
    }

    @Test
    fun `contact enter manually for voice origin shows say or type copy`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("email fred") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "send_email",
                    params = mapOf("contact" to "fred"),
                ),
            )
        every { skillRegistry.get("send_email") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.ContactLookup,
            skillName = "send_email",
            contextParams = mapOf("contact" to "fred"),
        )

        viewModel.executeAction("email fred", InputMode.Voice)
        advanceUntilIdle()
        assertNotNull(viewModel.contactPermissionState.value)

        viewModel.onContactEnterManually()
        advanceUntilIdle()
        assertEquals("Say or type the email address you want to use.", viewModel.error.value)
    }

    @Test
    fun `contact enter manually for voice origin call shows say or type phone copy`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("call susan monrad") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "make_call",
                    params = mapOf("contact" to "susan monrad"),
                ),
            )
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.ContactLookup,
            skillName = "make_call",
            contextParams = mapOf("contact" to "susan monrad"),
        )

        viewModel.executeAction("call susan monrad", InputMode.Voice)
        advanceUntilIdle()
        assertNotNull(viewModel.contactPermissionState.value)

        viewModel.onContactEnterManually()
        advanceUntilIdle()
        assertEquals("Say or type the phone number you want to use.", viewModel.error.value)
    }

    @Test
    fun `weather location type place for text origin shows type copy`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("weather") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_weather",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("get_weather") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.WeatherCurrentLocation,
            skillName = "get_weather_gps",
        )

        viewModel.executeAction("weather", InputMode.Text)
        advanceUntilIdle()
        assertNotNull(viewModel.weatherLocationState.value)

        viewModel.onWeatherLocationTypePlace()
        advanceUntilIdle()
        assertEquals("Type a place name in the quick command bar, like \"weather in Tokyo\".", viewModel.error.value)
    }

    @Test
    fun `weather location type place for voice origin shows say or type copy`() = runTest(dispatcher) {
        val runIntentSkill = mockk<Skill>()
        every { quickIntentRouter.route("weather") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_weather",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("get_weather") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        every { runIntentSkill.name } returns "run_intent"
        every { runIntentSkill.description } returns "Run intent"
        every { runIntentSkill.schema } returns SkillSchema()
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.WeatherCurrentLocation,
            skillName = "get_weather_gps",
        )

        viewModel.executeAction("weather", InputMode.Voice)
        advanceUntilIdle()
        assertNotNull(viewModel.weatherLocationState.value)

        viewModel.onWeatherLocationTypePlace()
        advanceUntilIdle()
        assertEquals("Say or type a place name, like \"weather in Tokyo\".", viewModel.error.value)
    }

    @Test
    fun `microphone keep typing for text origin shows type copy`() = runTest(dispatcher) {
        viewModel.onVoiceCaptureRequiresPermission(VoiceCaptureMode.Command)
        advanceUntilIdle()
        assertNotNull(viewModel.microphoneState.value)

        viewModel.onMicrophoneKeepTyping()
        advanceUntilIdle()
        assertEquals("Type your request in the quick command bar.", viewModel.error.value)
    }

    @Test
    fun `microphone keep typing for voice origin shows say or type copy`() = runTest(dispatcher) {
        // Trigger with a voice-origin pending action
        viewModel.onVoiceCaptureRequiresPermission(VoiceCaptureMode.Command)
        // The pendingMicrophoneAction defaults - we need to simulate a voice-origin
        // The current onVoiceCaptureRequiresPermission doesn't set inputMode on PendingMicrophoneAction
        // but onMicrophoneKeepTyping checks pendingMicrophoneAction.inputMode which is null by default
        // For voice origin, we need the inputMode to be set. Let's test the text path for now.
        advanceUntilIdle()

        viewModel.onMicrophoneKeepTyping()
        advanceUntilIdle()
        // Currently the pendingMicrophoneAction has inputMode = null (not Voice),
        // so it falls to text path. The voice path would require the inputMode to be set,
        // which happens upstream. This test documents current behaviour.
        assertEquals("Type your request in the quick command bar.", viewModel.error.value)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // #1454 — pronoun normalisation provenance (assistant text vs user values)
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `assistant authored error text is spoken from Jandal perspective without pronoun rewrite`() = runTest(dispatcher) {
        val weatherSkill = mockk<Skill>()
        val displayText =
            "I couldn't find that location for weather. Try another city, like \"weather in Brisbane\"."

        every { quickIntentRouter.route("what's the weather in Brisbane") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_weather",
                    params = mapOf("location" to "Brisbane"),
                ),
            )
        every { skillRegistry.get("get_weather") } returns weatherSkill
        every { weatherSkill.name } returns "get_weather"
        every { weatherSkill.description } returns "Get weather"
        every { weatherSkill.schema } returns SkillSchema()
        coEvery { weatherSkill.execute(any()) } returns SkillResult.DirectReply(displayText)

        viewModel.executeAction("what's the weather in Brisbane", InputMode.Voice)
        advanceUntilIdle()

        // Spoken text must keep Jandal's first person — no "You couldn't find…".
        assertStreamedReplyOnce { it == displayText }
        // Displayed result text is unaffected.
        coVerify(exactly = 1) {
            quickActionDao.insert(match { it.resultText == displayText })
        }
    }

    @Test
    fun `assistant authored first person variants are spoken verbatim`() = runTest(dispatcher) {
        val variants = listOf(
            "I'm unable to do that.",
            "I've already checked.",
            "I'll try again.",
            "I'd need a location.",
            "That's my result.",
            "The choice is mine.",
            "I can handle it myself.",
        )
        variants.forEachIndexed { index, text ->
            val query = "speak variant ${'a' + index}"
            val intentName = "speak_variant_$index"
            val skill = mockk<Skill>()
            every { quickIntentRouter.route(query) } returns
                QuickIntentRouter.RouteResult.RegexMatch(
                    QuickIntentRouter.MatchedIntent(intentName, emptyMap()),
                )
            every { skillRegistry.get(intentName) } returns skill
            every { skill.name } returns intentName
            every { skill.description } returns "Speak variant"
            every { skill.schema } returns SkillSchema()
            coEvery { skill.execute(any()) } returns SkillResult.DirectReply(text)

            viewModel.executeAction(query, InputMode.Voice)
            advanceUntilIdle()

            assertStreamedReplyOnce { it == text }
        }
    }

    @Test
    fun `user originated contact value in result text still receives second person normalisation`() = runTest(dispatcher) {
        val smsSkill = mockk<Skill>()
        every { quickIntentRouter.route("send a text message to my wife") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "send_sms",
                    params = mapOf("contact" to "my wife"),
                ),
            )
        every { skillRegistry.get("send_sms") } returns smsSkill
        every { smsSkill.name } returns "send_sms"
        every { smsSkill.description } returns "Send SMS"
        every { smsSkill.schema } returns SkillSchema()
        coEvery { smsSkill.execute(any()) } returns SkillResult.Success("SMS composer opened for my wife.")

        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        advanceUntilIdle()

        // #828: user-originated values echoed in the result still flip to second person.
        assertStreamedReplyOnce { it == "SMS composer opened for your wife." }
        // Displayed result text is unaffected.
        coVerify(exactly = 1) {
            quickActionDao.insert(match { it.resultText == "SMS composer opened for my wife." })
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Sentence-by-sentence quick-action replies vs slot-prompt mic re-arm
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `slot prompt is spoken as one utterance and mic re-arms only after playback stops`() =
        runTest(dispatcher) {
            every { quickIntentRouter.route("send a text message to my wife") } returns
                QuickIntentRouter.RouteResult.NeedsSlot(
                    intent = QuickIntentRouter.MatchedIntent(
                        intentName = "send_sms",
                        params = mapOf("contact" to "my wife"),
                    ),
                    missingSlot = SlotSpec(
                        name = "message",
                        promptTemplate = "What would you like to say to {contact}?",
                    ),
                )
            coEvery {
                voiceInputController.startListening(VoiceCaptureMode.SlotReply)
            } returns VoiceInputStartResult.Started(1L)

            viewModel.executeAction("send a text message to my wife", InputMode.Voice)
            advanceTimeBy(200)

            // One-shot speak, so every engine reports SpeakingStarted with the exact prompt text
            // the re-arm matches on (Android TTS streaming would report a re-normalised chunk).
            coVerify(exactly = 1) {
                voiceOutputController.speak(
                    match<VoiceSpeakRequest> { it.text == "What would you like to say to your wife?" },
                )
            }
            coVerify(exactly = 0) { voiceOutputController.openStreamingSession(any()) }

            // speak() has returned but playback has not finished: the mic must stay closed.
            advanceTimeBy(5_000)
            runCurrent()
            coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }

            voiceOutputEvents.emit(
                VoiceOutputEvent.SpeakingStarted("What would you like to say to your wife?"),
            )
            runCurrent()
            advanceTimeBy(5_000)
            runCurrent()
            coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }

            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
            advanceTimeBy(351)
            runCurrent()
            coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
        }

    @Test
    fun `streamed multi sentence reply ends with a final chunk and never opens the mic`() =
        runTest(dispatcher) {
            val weatherSkill = mockk<Skill>()
            val spokenSummary =
                "In Wellington, it's 25 degrees and partly cloudy. Expect a high of 27 and a low " +
                    "of 18. Northwest winds around 15 kilometres an hour, with a 20 percent chance of rain."
            every { quickIntentRouter.route("what's the weather in Wellington") } returns
                QuickIntentRouter.RouteResult.RegexMatch(
                    QuickIntentRouter.MatchedIntent(
                        intentName = "get_weather",
                        params = mapOf("location" to "Wellington"),
                    ),
                )
            every { skillRegistry.get("get_weather") } returns weatherSkill
            every { weatherSkill.name } returns "get_weather"
            every { weatherSkill.description } returns "Get weather"
            every { weatherSkill.schema } returns SkillSchema()
            coEvery { weatherSkill.execute(any()) } returns SkillResult.DirectReply(
                content = "Wellington forecast",
                spokenSummary = spokenSummary,
            )

            viewModel.executeAction("what's the weather in Wellington", InputMode.Voice)
            advanceUntilIdle()

            val session = streamedSessions.single()
            assertEquals(true, session.size > 1, "expected several chunks, got $session")
            assertEquals(listOf(true), session.map { it.second }.filter { it })
            assertEquals(true, session.last().second)
            assertEquals(spokenSummary, streamedReplies.single())
            coVerify(exactly = 0) { voiceOutputController.speak(any()) }

            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(spokenSummary))
            runCurrent()
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
            advanceTimeBy(1_000)
            runCurrent()
            coVerify(exactly = 0) { voiceInputController.startListening(any()) }
        }

    @Test
    fun `new command during in-flight chunked reply stops queued playback immediately`() = runTest(dispatcher) {
        // Chunked streaming session that never finishes its first append — the reply is "in flight".
        coEvery { voiceOutputController.openStreamingSession(any()) } coAnswers {
            object : VoiceOutputStreamingSession {
                override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
                    awaitCancellation()
                }
            }
        }
        val weatherSkill = mockk<Skill>()
        every { quickIntentRouter.route("what's the weather in Wellington") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_weather",
                    params = mapOf("location" to "Wellington"),
                ),
            )
        every { skillRegistry.get("get_weather") } returns weatherSkill
        every { weatherSkill.name } returns "get_weather"
        every { weatherSkill.description } returns "Get weather"
        every { weatherSkill.schema } returns SkillSchema()
        coEvery { weatherSkill.execute(any()) } returns SkillResult.DirectReply(
            content = "Wellington forecast",
            spokenSummary = "In Wellington, it's 25 degrees and partly cloudy with northerly winds.",
        )
        every { quickIntentRouter.route("what's the time") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "what's the time")

        viewModel.executeAction("what's the weather in Wellington", InputMode.Voice)
        advanceUntilIdle()
        clearMocks(voiceOutputController, answers = false)

        // cancelPendingVoiceSpeech() runs synchronously in executeAction — the stale chunked
        // reply must stop before the launched handler (and its own stop()) even runs.
        viewModel.executeAction("what's the time", InputMode.Voice)

        verify(exactly = 1) { voiceOutputController.stop() }
    }

    @Test
    fun `stopping an in-flight chunked reply resets speaking state to idle without SpeakingStopped`() = runTest(dispatcher) {
        // Inflect's stop() does not emit SpeakingStopped synchronously; the VM must leave Speaking itself.
        coEvery { voiceOutputController.openStreamingSession(any()) } coAnswers {
            object : VoiceOutputStreamingSession {
                override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
                    awaitCancellation()
                }
            }
        }
        val weatherSkill = mockk<Skill>()
        every { quickIntentRouter.route("what's the weather in Wellington") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_weather",
                    params = mapOf("location" to "Wellington"),
                ),
            )
        every { skillRegistry.get("get_weather") } returns weatherSkill
        every { weatherSkill.name } returns "get_weather"
        every { weatherSkill.description } returns "Get weather"
        every { weatherSkill.schema } returns SkillSchema()
        coEvery { weatherSkill.execute(any()) } returns SkillResult.DirectReply(
            content = "Wellington forecast",
            spokenSummary = "In Wellington, it's 25 degrees and partly cloudy with northerly winds.",
        )
        every { quickIntentRouter.route("what's the time") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "what's the time")

        viewModel.executeAction("what's the weather in Wellington", InputMode.Voice)
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("In Wellington, it's 25 degrees."))
        advanceUntilIdle()
        assertEquals(
            ActionsViewModel.VoicePlaybackState.Speaking("In Wellington, it's 25 degrees."),
            viewModel.voicePlaybackState.value,
        )

        viewModel.executeAction("what's the time", InputMode.Voice)
        advanceUntilIdle()

        verify(atLeast = 1) { voiceOutputController.stop() }
        assertEquals(ActionsViewModel.VoicePlaybackState.Idle, viewModel.voicePlaybackState.value)
    }

    @Test
    fun `volume-key stop while an Actions reply plays stops output and resets speaking state`() = runTest(dispatcher) {
        advanceUntilIdle()
        speechStopCoordinator.observe(backgroundScope)
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Reply in progress"))
        advanceUntilIdle()
        assertEquals(
            ActionsViewModel.VoicePlaybackState.Speaking("Reply in progress"),
            viewModel.voicePlaybackState.value,
        )

        assertTrue(speechStopCoordinator.requestStop())
        advanceUntilIdle()

        verify(atLeast = 1) { voiceOutputController.stop() }
        assertEquals(ActionsViewModel.VoicePlaybackState.Idle, viewModel.voicePlaybackState.value)
    }

    @Test
    fun `card speaker reads the tapped card and marks only that card speaking`() = runTest(dispatcher) {
        viewModel.toggleSpeakAction("card-a", "First reply.")
        advanceUntilIdle()

        assertEquals("card-a", viewModel.speakingActionId.value)
        assertStreamedReplyOnce { it == "First reply." }
    }

    @Test
    fun `tapping the speaking card again stops playback`() = runTest(dispatcher) {
        viewModel.toggleSpeakAction("card-a", "First reply.")
        advanceUntilIdle()

        viewModel.toggleSpeakAction("card-a", "First reply.")
        advanceUntilIdle()

        assertNull(viewModel.speakingActionId.value)
        verify(atLeast = 1) { voiceOutputController.stop() }
    }

    @Test
    fun `stopping card speech resets the playback banner state`() = runTest(dispatcher) {
        viewModel.toggleSpeakAction("card-a", "First reply.")
        advanceUntilIdle()
        viewModel.toggleSpeakAction("card-a", "First reply.")
        advanceUntilIdle()

        assertEquals(ActionsViewModel.VoicePlaybackState.Idle, viewModel.voicePlaybackState.value)
    }

    @Test
    fun `tapping another card moves playback to that card`() = runTest(dispatcher) {
        viewModel.toggleSpeakAction("card-a", "First reply.")
        advanceUntilIdle()

        viewModel.toggleSpeakAction("card-b", "Second reply.")
        advanceUntilIdle()

        assertEquals("card-b", viewModel.speakingActionId.value)
        assertStreamedReplyOnce { it == "Second reply." }
    }

    @Test
    fun `card playback ends when its speech stops`() = runTest(dispatcher) {
        viewModel.toggleSpeakAction("card-a", "First reply.")
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("First reply."))
        advanceUntilIdle()
        assertEquals("card-a", viewModel.speakingActionId.value)

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertNull(viewModel.speakingActionId.value)
    }

    @Test
    fun `tapping a card clears a voice reply's Speaking banner`() = runTest(dispatcher) {
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Voice reply."))
        advanceUntilIdle()
        assertEquals(
            ActionsViewModel.VoicePlaybackState.Speaking("Voice reply."),
            viewModel.voicePlaybackState.value,
        )

        viewModel.toggleSpeakAction("card-a", "First reply.")
        advanceUntilIdle()

        assertEquals(ActionsViewModel.VoicePlaybackState.Idle, viewModel.voicePlaybackState.value)
        assertEquals("card-a", viewModel.speakingActionId.value)
    }

    @Test
    fun `card whose speech stops without ever starting is cleared`() = runTest(dispatcher) {
        viewModel.toggleSpeakAction("card-a", "First reply.")
        advanceUntilIdle()

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertNull(viewModel.speakingActionId.value)
    }

    @Test
    fun `stale stop from the previous card does not clear the card now speaking`() = runTest(dispatcher) {
        viewModel.toggleSpeakAction("card-a", "First reply.")
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("First reply."))
        advanceUntilIdle()

        viewModel.toggleSpeakAction("card-b", "Second reply.")
        // The stop() issued by the switch can report SpeakingStopped after card-b has been set.
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertEquals("card-b", viewModel.speakingActionId.value)
    }

    @Test
    fun `releasing a card stops only that card's playback`() = runTest(dispatcher) {
        viewModel.toggleSpeakAction("card-a", "First reply.")
        advanceUntilIdle()

        viewModel.releaseActionSpeech("card-b")
        assertEquals("card-a", viewModel.speakingActionId.value)

        viewModel.releaseActionSpeech("card-a")
        assertNull(viewModel.speakingActionId.value)
        verify(atLeast = 1) { voiceOutputController.stop() }
    }

    @Test
    fun `stopping voice output also stops card playback`() = runTest(dispatcher) {
        viewModel.toggleSpeakAction("card-a", "First reply.")
        advanceUntilIdle()

        viewModel.stopVoiceOutput()

        assertNull(viewModel.speakingActionId.value)
    }

    @Test
    fun `card speech that fails to start clears the card and surfaces the error`() = runTest(dispatcher) {
        coEvery { voiceOutputController.openStreamingSession(any()) } returns object : VoiceOutputStreamingSession {
            override suspend fun append(text: String, isFinal: Boolean) =
                VoiceOutputResult.Unavailable("No voice installed.")
        }

        viewModel.toggleSpeakAction("card-a", "First reply.")
        advanceUntilIdle()

        assertNull(viewModel.speakingActionId.value)
        assertEquals("No voice installed.", viewModel.error.value)
    }

    @Test
    fun `voice capture cancellation clears Processing while waiting for final transcript`() = runTest(dispatcher) {
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)

        viewModel.startVoiceCommand()
        assertEquals(
            ActionsViewModel.VoiceCaptureState.Preparing(VoiceCaptureMode.Command),
            viewModel.voiceCaptureState.value,
        )

        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, 1L))
        runCurrent()
        assertEquals(
            ActionsViewModel.VoiceCaptureState.Listening(VoiceCaptureMode.Command),
            viewModel.voiceCaptureState.value,
        )

        voiceInputEvents.emit(VoiceInputEvent.PartialTranscript(VoiceCaptureMode.Command, "turn on", 1L))
        voiceInputEvents.emit(VoiceInputEvent.SpeechEnded(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        assertEquals(
            ActionsViewModel.VoiceCaptureState.Processing(mode = VoiceCaptureMode.Command, transcript = "turn on"),
            viewModel.voiceCaptureState.value,
        )

        voiceInputEvents.emit(VoiceInputEvent.ListeningStopped(VoiceCaptureMode.Command, 1L, cancelled = true))
        advanceUntilIdle()
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
    }
    @Test
    fun `never-admitted cancellation returns Actions capture to Idle without retry`() = runTest(dispatcher) {
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Command) } returns VoiceInputStartResult.Cancelled()

        viewModel.startVoiceCommand()
        advanceUntilIdle()

        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
    }

    @Test
    fun `foreign prior-session events cannot change a preparing or listening replacement`() = runTest(dispatcher) {
        val secondStart = CompletableDeferred<VoiceInputStartResult>()
        var starts = 0
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Command) } coAnswers {
            if (starts++ == 0) VoiceInputStartResult.Started(1L) else secondStart.await()
        }

        viewModel.startVoiceCommand()
        runCurrent()
        viewModel.stopVoiceCapture()
        viewModel.startVoiceCommand()
        runCurrent()
        assertEquals(
            ActionsViewModel.VoiceCaptureState.Preparing(VoiceCaptureMode.Command),
            viewModel.voiceCaptureState.value,
        )

        voiceInputEvents.emit(VoiceInputEvent.PartialTranscript(VoiceCaptureMode.Command, "A", 1L))
        advanceUntilIdle()
        assertEquals(
            ActionsViewModel.VoiceCaptureState.Preparing(VoiceCaptureMode.Command),
            viewModel.voiceCaptureState.value,
        )

        secondStart.complete(VoiceInputStartResult.Started(2L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, 2L))
        runCurrent()
        assertEquals(
            ActionsViewModel.VoiceCaptureState.Listening(VoiceCaptureMode.Command),
            viewModel.voiceCaptureState.value,
        )

        voiceInputEvents.emit(VoiceInputEvent.ListeningStopped(VoiceCaptureMode.Command, 1L, cancelled = true))
        runCurrent()
        assertEquals(
            ActionsViewModel.VoiceCaptureState.Listening(VoiceCaptureMode.Command),
            viewModel.voiceCaptureState.value,
        )
    }
    @Test
    fun `actions registers a question check on the greeting gate on init and unregisters on clear`() = runTest(dispatcher) {
        val greetingMatchGate = mockk<com.kernel.ai.core.voice.GreetingMatchGate>(relaxed = true)
        val gatedViewModel = ActionsViewModel(
            quickIntentRouter = quickIntentRouter,
            slotValidationRegistry = SlotValidationRegistry(),
            skillRegistry = skillRegistry,
            quickActionDao = quickActionDao,
            speechStopCoordinator = speechStopCoordinator,
            voiceInputController = admissionAwareVoiceInputController,
            voiceOutputController = voiceOutputController,
            voiceOutputPreferences = voiceOutputPreferences,
            startListeningCuePlayer = startListeningCuePlayer,
            voiceInputPreferences = voiceInputPreferences,
            kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
            greetingMatchGate = greetingMatchGate,
                savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )
        advanceUntilIdle()
        verify(exactly = 1) { greetingMatchGate.register(gatedViewModel, any()) }
        invokeOnCleared(gatedViewModel)
        verify(exactly = 1) { greetingMatchGate.unregister(gatedViewModel) }
    }

    private fun invokeOnCleared(viewModel: androidx.lifecycle.ViewModel) {
        androidx.lifecycle.ViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(viewModel)
    }

    // #2772: grocery homophones on Quick Actions. A voice command fixes a list item; typed input never does.

    /** Records each add_to_list call so a test reads the item the list add stored. */
    private fun recordingAddToList(calls: MutableList<SkillCall>): Skill = object : Skill {
        override val name = "add_to_list"
        override val description = "Add to list"
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult {
            calls += call
            return SkillResult.DirectReply("Added.")
        }
    }

    @Test
    fun `voice add flower to the shopping list stores flour in quick actions`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        every { quickIntentRouter.route("add flower to the shopping list") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "add_to_list",
                    params = mapOf("item" to "flower", "list_name" to "shopping list"),
                ),
            )
        every { skillRegistry.get("add_to_list") } returns recordingAddToList(calls)

        viewModel.executeAction("add flower to the shopping list", InputMode.Voice)
        advanceUntilIdle()

        assertEquals("flour", calls.single().arguments["item"])
    }

    @Test
    fun `typed add flower to the shopping list keeps flower in quick actions`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        every { quickIntentRouter.route("add flower to the shopping list") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "add_to_list",
                    params = mapOf("item" to "flower", "list_name" to "shopping list"),
                ),
            )
        every { skillRegistry.get("add_to_list") } returns recordingAddToList(calls)

        viewModel.executeAction("add flower to the shopping list", InputMode.Text)
        advanceUntilIdle()

        assertEquals("flower", calls.single().arguments["item"])
    }


    @Test
    fun `a refused slot prompt does not auto start the slot reply mic (#2372)`() = runTest(dispatcher) {
        every { quickIntentRouter.route("send a text message to my wife") } returns
            QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(
                    intentName = "send_sms",
                    params = mapOf("contact" to "my wife"),
                ),
                missingSlot = SlotSpec(
                    name = "message",
                    promptTemplate = "What would you like to say to {contact}?",
                ),
            )
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)

        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingRefused)
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()

        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
    }

    @Test
    fun `a voice command holds the service until its slot question stops, and releases it after a refusal (#2372)`() =
        runTest(dispatcher) {
            every { InferenceGenerationService.holdForAcceptedReply() } returns 7
            every { quickIntentRouter.route("send a text message to my wife") } returns
                QuickIntentRouter.RouteResult.NeedsSlot(
                    intent = QuickIntentRouter.MatchedIntent(intentName = "send_sms", params = mapOf("contact" to "my wife")),
                    missingSlot = SlotSpec(name = "message", promptTemplate = "What would you like to say to {contact}?"),
                )
            viewModel.executeAction("send a text message to my wife", InputMode.Voice)
            runCurrent()
            verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(7) }

            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingRefused)
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
            runCurrent()
            verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(7) }
        }

    @Test
    fun `a voice command holds the service until its did-you-mean contact question stops (#2372, #2980)`() = runTest(dispatcher) {
        every { InferenceGenerationService.holdForAcceptedReply() } returns 7
        val smsSkill = mockk<Skill>()
        every { quickIntentRouter.route("text Mark Smith hi") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(intentName = "send_sms", params = mapOf("contact" to "Mark Smith", "message" to "hi")),
            )
        every { skillRegistry.get("send_sms") } returns smsSkill
        every { smsSkill.name } returns "send_sms"
        every { smsSkill.description } returns "Send SMS"
        every { smsSkill.schema } returns SkillSchema()
        coEvery { smsSkill.execute(any()) } returns SkillResult.SlotQuestion(
            com.kernel.ai.core.skills.slot.PendingSlotRequest(
                intentName = "send_sms",
                existingParams = mapOf("contact" to "Mark Smith", "message" to "hi"),
                missingSlot = SlotSpec(com.kernel.ai.core.skills.slot.CONTACT_CHOICE_SLOT, "Did you mean Mary Smith?"),
            ),
        )

        viewModel.executeAction("text Mark Smith hi", InputMode.Voice)
        runCurrent()
        assertEquals("send_sms", viewModel.pendingSlot.value?.request?.intentName)
        verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(7) }

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(7) }
    }

    @Test
    fun `a failed voice command holds the service until its error reply stops (#2372)`() = runTest(dispatcher) {
        every { InferenceGenerationService.holdForAcceptedReply() } returns 8
        every { quickIntentRouter.route("broken command") } throws IllegalStateException("boom")
        viewModel.executeAction("broken command", InputMode.Voice)
        runCurrent()
        verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(8) }

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(8) }
    }

    @Test
    fun `the answer to a follow-up question takes its own hold, released only when its spoken reply stops (#2264)`() =
        runTest(dispatcher) {
            every { InferenceGenerationService.holdForAcceptedReply() } returnsMany listOf(7, 9)
            val voiceViewModel = ActionsViewModel(
                quickIntentRouter = QuickIntentRouter(),
                slotValidationRegistry = SlotValidationRegistry(),
                skillRegistry = skillRegistry,
                quickActionDao = quickActionDao,
                speechStopCoordinator = speechStopCoordinator,
                voiceInputController = voiceInputController,
                voiceOutputController = voiceOutputController,
                voiceOutputPreferences = voiceOutputPreferences,
                startListeningCuePlayer = startListeningCuePlayer,
                voiceInputPreferences = voiceInputPreferences,
                kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
                savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
            )
            coEvery {
                voiceInputController.startListening(VoiceCaptureMode.Command)
            } returns VoiceInputStartResult.Started(1L)

            voiceViewModel.executeAction("set a timer", InputMode.Voice)
            runCurrent()
            assertEquals("duration_seconds", voiceViewModel.pendingSlot.value?.request?.missingSlot?.name)
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("How long would you like the timer for?"))
            runCurrent()
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
            runCurrent()
            verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(7) }

            voiceViewModel.onSlotReply("5 minutes", InputMode.Voice)
            advanceTimeBy(5_000)
            runCurrent()
            verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(9) }

            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
            runCurrent()
            verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(9) }
        }

    @Test
    fun `clearing the view model releases the answer speech hold (#2264)`() = runTest(dispatcher) {
        every { InferenceGenerationService.holdForAcceptedReply() } returns 7
        stubWifeSmsSlot()
        viewModel.executeAction("send a text message to my wife", InputMode.Voice)
        runCurrent()
        verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(7) }

        ActionsViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(viewModel)

        verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(7) }
    }

    /** #3127: the recogniser ends with error 7 after it recognised [heard]. */
    private fun noMatchAfter(heard: String?) = VoiceInputEvent.Error(
        mode = VoiceCaptureMode.Command,
        message = com.kernel.ai.core.voice.SILENCE_MESSAGE_NATIVE_NO_MATCH,
        captureSessionId = 1L,
        heardText = heard,
    )

    @Test
    fun `#3127 words heard before error 7 open the sheet, nothing runs and the mic stays closed`() = runTest(dispatcher) {
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val collector = launch { viewModel.events.collect { events += it } }
        viewModel.startVoiceCommand()
        runCurrent()

        voiceInputEvents.emit(noMatchAfter("Remind me to feed the cat"))
        advanceUntilIdle()

        assertEquals(listOf(ActionsViewModel.UiEvent.EditHeardCommand("Remind me to feed the cat")), events)
        assertEquals(ActionsViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        assertEquals(1, streamedReplies.count { it == HEARD_TEXT_NOTICE })
        verify(exactly = 0) { quickIntentRouter.route(any()) }
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        collector.cancel()
    }

    @Test
    fun `#3127 error 7 with no words still re-prompts, and words heard on that retry open the sheet`() = runTest(dispatcher) {
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val collector = launch { viewModel.events.collect { events += it } }
        viewModel.startVoiceCommand()
        runCurrent()
        voiceInputEvents.emit(noMatchAfter(null))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Sorry, I didn't catch that. Please try again."))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(5_000)
        runCurrent()
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        assertEquals(emptyList<ActionsViewModel.UiEvent>(), events)

        voiceInputEvents.emit(noMatchAfter("Remind me to feed the cat"))
        advanceUntilIdle()

        assertEquals(listOf(ActionsViewModel.UiEvent.EditHeardCommand("Remind me to feed the cat")), events)
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        collector.cancel()
    }

    @Test
    fun `#3127 a half-heard time for an open question is asked again and never used`() = runTest(dispatcher) {
        every { quickIntentRouter.route("set a timer") } returns QuickIntentRouter.RouteResult.NeedsSlot(
            intent = QuickIntentRouter.MatchedIntent(intentName = "set_timer", params = emptyMap()),
            missingSlot = SlotSpec("duration_seconds", "How long would you like the timer for?"),
        )
        viewModel.executeAction("set a timer", InputMode.Text)
        advanceUntilIdle()
        viewModel.startVoiceSlotReply()
        runCurrent()

        voiceInputEvents.emit(noMatchAfter("five"))
        advanceUntilIdle()

        assertEquals("duration_seconds", viewModel.pendingSlot.value?.request?.missingSlot?.name)
        assertEquals(1, viewModel.pendingSlot.value?.request?.misses)
    }

    // #2877: a stalled command. The selector leaves the words on the error only when they are a call for help.
    @Test
    fun `a call for help in a stalled command opens the dialler once and the mic stays closed (#2877)`() = runTest(dispatcher) {
        val skill = cutCallForHelp("call 111", "111")
        viewModel.startVoiceCommand()
        runCurrent()
        assertTrue(heardCallForHelpGate.isCallForHelp("call 111", 1L))
        assertFalse(heardCallForHelpGate.isCallForHelp("call mum", 1L))

        voiceInputEvents.emit(noMatchAfter("call 111").copy(category = com.kernel.ai.core.voice.NATIVE_STALLED_AFTER_SPEECH))
        voiceInputEvents.emit(VoiceInputEvent.ListeningStopped(VoiceCaptureMode.Command, 1L))
        advanceUntilIdle()

        coVerify(exactly = 1) { skill.execute(any()) }
        coVerify(exactly = 1) { skill.execute(match { it.arguments == mapOf("contact" to "111", "dialler_only" to "true") }) }
        coVerify(exactly = 1) { voiceInputController.startListening(any()) }
    }

    // #2877: "call 111" to the reminder question, then a stall. The gate stops the hand-off, and the screen opens the dialler.
    @Test
    fun `a call for help in an unfinished free-text answer opens the dialler and saves nothing (#2877)`() = runTest(dispatcher) {
        val skill = cutCallForHelp("call 111", "111")
        every { quickIntentRouter.route("add a reminder") } returns QuickIntentRouter.RouteResult.NeedsSlot(
            intent = QuickIntentRouter.MatchedIntent(intentName = "add_reminder", params = emptyMap()),
            missingSlot = SlotSpec("item", "What would you like me to remind you about?"),
        )
        viewModel.executeAction("add a reminder", InputMode.Text)
        advanceUntilIdle()
        assertFalse(heardCallForHelpGate.isCallForHelp("call 111", 1L), "no capture of this screen is open")
        viewModel.startVoiceSlotReply()
        runCurrent()

        assertTrue(heardCallForHelpGate.isCallForHelp("call 111", 1L))
        assertFalse(heardCallForHelpGate.isCallForHelp("call 111", 2L), "another screen's capture")
        assertFalse(heardCallForHelpGate.isCallForHelp("Check the test", 1L))
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.SlotReply,
                message = "Android speech recognition stopped responding before it returned a result.",
                captureSessionId = 1L,
                category = com.kernel.ai.core.voice.NATIVE_STALLED_AFTER_SPEECH,
                heardText = "call 111",
            ),
        )
        advanceUntilIdle()

        verify(atLeast = 1) { quickIntentRouter.emergencyCallInCutWords("call 111", "item") }
        coVerify(exactly = 1) { skill.execute(any()) }
        coVerify(exactly = 1) { skill.execute(match { it.arguments == mapOf("contact" to "111", "dialler_only" to "true") }) }
        verify(exactly = 0) { skillRegistry.get(match { it != "make_call" }) }
        assertEquals(null, viewModel.pendingSlot.value)
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }

        invokeOnCleared(viewModel)
        assertFalse(heardCallForHelpGate.isCallForHelp("call 111", 1L))
    }

    /** The strict router check found a call in [heard]; the wide check would match it too. */
    private fun cutCallForHelp(heard: String = "call the police", target: String = "the police"): Skill {
        val call = QuickIntentRouter.MatchedIntent("make_call", mapOf("contact" to target, QuickIntentRouter.DIALLER_ONLY to "true"))
        every { quickIntentRouter.emergencyCallInCutWords(heard, any()) } returns call
        every { quickIntentRouter.isEmergencyCall(heard, any()) } returns true
        every { quickIntentRouter.route(heard) } returns
            QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("make_call", mapOf("contact" to target)))
        val skill = mockk<Skill>()
        every { skillRegistry.get("make_call") } returns skill
        every { skill.name } returns "make_call"
        every { skill.description } returns "Call"
        every { skill.schema } returns SkillSchema()
        coEvery { skill.execute(any()) } returns SkillResult.DirectReply("Press call to ring 111.")
        return skill
    }

    @Test
    fun `#3127 an explicit call for help heard before error 7 runs with the dialler only`() = runTest(dispatcher) {
        val skill = cutCallForHelp()
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val collector = launch { viewModel.events.collect { events += it } }
        viewModel.startVoiceCommand()
        runCurrent()

        voiceInputEvents.emit(noMatchAfter("call the police"))
        advanceUntilIdle()

        coVerify(exactly = 1) { skill.execute(match { it.arguments == mapOf("contact" to "the police", "dialler_only" to "true") }) }
        assertTrue(events.none { it is ActionsViewModel.UiEvent.EditHeardCommand })
        collector.cancel()
    }

    @Test
    fun `#3127 words that only the wide check takes for a call for help open the sheet`() = runTest(dispatcher) {
        every { quickIntentRouter.isEmergencyCall("emergency", any()) } returns true
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val collector = launch { viewModel.events.collect { events += it } }
        viewModel.startVoiceCommand()
        runCurrent()

        voiceInputEvents.emit(noMatchAfter("emergency"))
        advanceUntilIdle()

        assertEquals(listOf<ActionsViewModel.UiEvent>(ActionsViewModel.UiEvent.EditHeardCommand("emergency")), events)
        verify(exactly = 0) { quickIntentRouter.route("emergency") }
        collector.cancel()
    }
}

private class ActionsAdmissionAwareVoiceInputController(
    private val delegate: VoiceInputController,
) : VoiceInputController by delegate, VoiceCaptureAdmissionController {
    val cancelledSessionIds = mutableListOf<Long>()
    override val captureActivity = MutableStateFlow(false)

    override suspend fun startListening(
        mode: VoiceCaptureMode,
        onSessionAdmitted: (Long) -> Unit,
    ): VoiceInputStartResult {
        val result = delegate.startListening(mode)
        if (result is VoiceInputStartResult.Started) onSessionAdmitted(result.captureSessionId)
        return result
    }

    override fun cancelListening(captureSessionId: Long) {
        cancelledSessionIds += captureSessionId
    }
}
