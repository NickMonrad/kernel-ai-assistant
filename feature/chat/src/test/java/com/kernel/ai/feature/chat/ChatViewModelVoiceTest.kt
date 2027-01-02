package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.intent.LockedActionGate
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import com.google.ai.edge.litertlm.ToolProvider
import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.core.inference.BackgroundStartRefusedException
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.InferenceGenerationService
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.inference.PersonaMode
import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.model.availability.GatedModelStatusRepository
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.inference.download.ModelDownloadManager
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.rag.RagRepository
import com.kernel.ai.core.memory.repository.ConversationRepository
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.ModelSettingsRepository
import com.kernel.ai.core.memory.repository.MealPlanSessionRepository
import com.kernel.ai.core.memory.mealplan.FavouriteRecipeMode
import com.kernel.ai.core.memory.mealplan.MealPlanDayStatus
import com.kernel.ai.core.memory.mealplan.MealPlanSessionStatus
import com.kernel.ai.core.memory.mealplan.MealPlanSnapshot
import com.kernel.ai.core.memory.mealplan.MealPlanSnapshotDay
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.memory.usecase.EpisodicDistillationUseCase
import com.kernel.ai.core.memory.usecase.VerboseLoggingPreferenceUseCase
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.natives.SaveMemorySkill
import com.kernel.ai.core.skills.natives.SavedMemoryCheck
import com.kernel.ai.core.skills.natives.SavedMemoryVerdict
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.natives.SAVE_NOT_SUPPORTED
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.ToolPresentation
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.StartedContacts
import com.kernel.ai.core.skills.slot.SLOT_LEFT_REPLY
import com.kernel.ai.core.skills.slot.SlotFillResult
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotSpec
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.skills.slot.SlotValidationResult
import com.kernel.ai.core.skills.mealplan.MealPlannerActivity
import com.kernel.ai.core.skills.mealplan.MealPlannerActivityState
import com.kernel.ai.core.skills.mealplan.MealPlannerCoordinator
import com.kernel.ai.core.skills.mealplan.MealPlannerReply
import com.kernel.ai.core.skills.mealplan.MealPlannerSuggestion
import com.kernel.ai.core.skills.mealplan.MealPlannerSuggestionComposeMode
import com.kernel.ai.core.voice.REASK_CAPTURE_DELAY_MS
import com.kernel.ai.core.voice.SpeechStopCoordinator
import com.kernel.ai.core.voice.StartListeningCueContext
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.NO_SPEECH_WINDOW_EXHAUSTED
import com.kernel.ai.core.voice.RETRY_PROMPT_PLAYBACK_SAFETY_MS
import com.kernel.ai.core.voice.VoiceCaptureAdmissionController
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceNotice
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceSpeakRequest
import com.kernel.ai.core.voice.VoiceOutputStreamingSession
import com.kernel.ai.core.memory.prefs.ChatPreferences
import com.kernel.ai.core.skills.intent.IntentRecoveryOrchestrator
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.RecoveryResult
import com.kernel.ai.feature.chat.model.ChatUiState
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelVoiceTest {
    private val dispatcher = StandardTestDispatcher()

    private val inferenceEngine: InferenceEngine = mockk(relaxed = true)
    private val downloadManager: ModelDownloadManager = mockk(relaxed = true)
    private val conversationRepository: ConversationRepository = mockk<ConversationRepository>(relaxed = true)
        .routeUserMessagesThroughAddMessage()
    private val ragRepository: RagRepository = mockk(relaxed = true)
    private val userProfileRepository: UserProfileRepository = mockk(relaxed = true)
    private val memoryRepository: MemoryRepository = mockk(relaxed = true)
    private val mealPlanSessionRepository: MealPlanSessionRepository = mockk(relaxed = true)
    private val episodicDistillationUseCase: EpisodicDistillationUseCase = mockk(relaxed = true)
    private val modelSettingsRepository: ModelSettingsRepository = mockk(relaxed = true)
    private val mealPlannerCoordinator: MealPlannerCoordinator = mockk(relaxed = true)
    private val skillRegistry: SkillRegistry = mockk(relaxed = true)
    private val skillExecutor: SkillExecutor = mockk(relaxed = true)
    private val quickIntentRouter: QuickIntentRouter = mockk(relaxed = true)
    private val slotFillerManager: SlotFillerManager = mockk(relaxed = true)
    private val slotValidationRegistry: SlotValidationRegistry = mockk(relaxed = true)
    private val kernelAIToolSet: KernelAIToolSet = mockFramedGateToolSet()
    private val toolProvider: ToolProvider = mockk(relaxed = true)
    private val embeddingEngine: EmbeddingEngine = mockk(relaxed = true)
    private val voiceInputController: VoiceInputController = mockk(relaxed = true)
    private val voiceOutputController: VoiceOutputController = mockk(relaxed = true)
    private val voiceStreamingSession: VoiceOutputStreamingSession = mockk(relaxed = true)
    private val voiceHeldSession: VoiceOutputStreamingSession = mockk(relaxed = true)
    private val heldChunks = mutableListOf<Pair<String, Boolean>>()
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk(relaxed = true)
    private val jandalPersona: JandalPersona = mockk(relaxed = true)
    private val nzTruthSeedingService: NzTruthSeedingService = mockk(relaxed = true)
    private val verboseLoggingPreferenceUseCase: VerboseLoggingPreferenceUseCase = mockk(relaxed = true)
    private val gatedModelStatusRepository: GatedModelStatusRepository = mockk(relaxed = true)
    private val startListeningCuePlayer: StartListeningCuePlayer = mockk(relaxed = true)
    private val chatPreferences: ChatPreferences = mockk(relaxed = true)
    private val voiceInputPreferences: com.kernel.ai.core.voice.VoiceInputPreferences = mockk(relaxed = true)
    private val intentRecoveryOrchestrator: IntentRecoveryOrchestrator = mockk(relaxed = true)

    private val voiceInputEvents = MutableSharedFlow<VoiceInputEvent>()
    private val voiceInputNotices = MutableSharedFlow<VoiceNotice>(replay = 1)
    private val voiceOutputEvents = MutableSharedFlow<VoiceOutputEvent>()
    private val spokenResponsesEnabled = MutableStateFlow(true)
    private val chatVoiceRepliesEnabled = MutableStateFlow(true)
    private val selectedVoiceEngine = MutableStateFlow(com.kernel.ai.core.voice.VoiceOutputEngine.AndroidTts)
    private val streamedChunks = mutableListOf<Pair<String, Boolean>>()
    private val turnHandoffSeq = 42

    @BeforeEach
    fun setUp() {
        // Thinking-off sends (#2419) share the scripted generate() queue.
        every { inferenceEngine.generateWithoutThinking(any(), any(), any()) } answers {
            val traceId = secondArg<String?>()
            if (traceId != null) inferenceEngine.generateWithDebugTrace(firstArg(), traceId) else inferenceEngine.generate(firstArg())
        }
        every { quickIntentRouter.emergencyCallInCutWords(any(), any()) } returns null
        // Capped passes (#2884) share the scripted queue with generate(), as the thinking-off sends do.
        every { inferenceEngine.generateWithThinkingBudget(any(), any(), any()) } answers {
            val traceId = thirdArg<String?>()
            if (traceId != null) inferenceEngine.generateWithDebugTrace(firstArg(), traceId) else inferenceEngine.generate(firstArg())
        }
        Dispatchers.setMain(dispatcher)
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0

        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.isGenerating } returns MutableStateFlow(false)
        every { inferenceEngine.activeBackend } returns MutableStateFlow<BackendType?>(null)
        every { inferenceEngine.resolvedMaxTokens } returns MutableStateFlow(0)
        every { inferenceEngine.evictionEvents } returns emptyFlow()
        every { inferenceEngine.conversationEpoch } returns MutableStateFlow(0L)
        every { inferenceEngine.generateWithDebugTrace(any(), any()) } answers {
            inferenceEngine.generate(firstArg())
        }
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Hi back"), GenerationResult.Complete(durationMs = 1L))
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } just runs
        every { slotValidationRegistry.validateParams(any(), any()) } returns null
        every { slotValidationRegistry.validate(any(), any(), any()) } returns SlotValidationResult.valid()
        // No slot is pending by default: the chat mic captures a dictation. Slot tests stub a pending request.
        every { slotFillerManager.pendingRequestFor(any()) } returns null
        coEvery { inferenceEngine.resetConversation() } just runs

        every { downloadManager.downloadStates } returns MutableStateFlow<Map<KernelModel, DownloadState>>(emptyMap())
        every { downloadManager.downloadSources } returns MutableStateFlow(emptyMap())
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { downloadManager.deviceTier } returns HardwareTier.FLAGSHIP

        coEvery { conversationRepository.getConversation(any()) } answers {
            val id = firstArg<String>()
            ConversationEntity(id = id, title = null, createdAt = 1L, updatedAt = 1L)
        }
        coEvery { conversationRepository.getMessagesOnce(any()) } returns emptyList()
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } returnsMany
            listOf("user-msg", "assistant-msg")
        every { conversationRepository.observeConversationById(any()) } answers {
            val id = firstArg<String>()
            flowOf(ConversationEntity(id = id, title = null, createdAt = 1L, updatedAt = 1L))
        }

        every { chatPreferences.fontSize } returns flowOf(1)
        every { chatPreferences.bubbleTheme } returns flowOf("system")
        every { chatPreferences.userFontColor } returns flowOf(null)
        every { chatPreferences.assistantFontColor } returns flowOf(null)
        every { chatPreferences.wallpaperType } returns flowOf("none")
        every { chatPreferences.wallpaperColor } returns flowOf(null)
        every { chatPreferences.wallpaperImageUri } returns flowOf(null)
        every { chatPreferences.copyToolCalls } returns flowOf(false)
        every { chatPreferences.copyThinking } returns flowOf(false)
        every { jandalPersona.personaMode } returns MutableStateFlow(PersonaMode.FULL)
        every { jandalPersona.currentPersonaMode } returns PersonaMode.FULL
        every { voiceInputController.events } returns voiceInputEvents
        every { voiceInputController.notices } returns voiceInputNotices
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Dictation) } returns
            VoiceInputStartResult.Started(1L)
        every { voiceInputController.stopListening() } just runs
        every { voiceOutputController.events } returns voiceOutputEvents
        // #2241: a re-prompt reports its own start and stop, so the mic reopens only after it has played.
        coEvery { voiceOutputController.speak(any()) } coAnswers {
            val text = firstArg<VoiceSpeakRequest>().text
            if (text.startsWith("Sorry, I didn't catch that.")) {
                voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(text))
                voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
            }
            VoiceOutputResult.Spoken
        }
        coEvery { voiceOutputController.warmUp() } returns VoiceOutputResult.Spoken
        streamedChunks.clear()
        every { kernelAIToolSet.terminalToolName() } returns null
        every { kernelAIToolSet.terminalToolSpokenSummary() } returns null
        every { kernelAIToolSet.terminalToolPresentation() } returns null
        every { kernelAIToolSet.terminalToolResult() } returns null
        coEvery { voiceStreamingSession.cancel() } just runs
        coEvery { voiceOutputController.openStreamingSession(any()) } returns voiceStreamingSession
        heldChunks.clear()
        coEvery { voiceOutputController.openPreSynthesisedSession(any()) } returns null
        coEvery { voiceHeldSession.release(any()) } returns true
        coEvery { voiceHeldSession.cancel() } just runs
        coEvery { voiceHeldSession.append(any(), any()) } coAnswers {
            heldChunks += firstArg<String>() to secondArg<Boolean>()
            VoiceOutputResult.Spoken
        }
        coEvery { voiceStreamingSession.append(any(), any()) } coAnswers {
            streamedChunks += firstArg<String>() to secondArg<Boolean>()
            VoiceOutputResult.Spoken
        }
        every { voiceOutputController.stop() } just runs
        every { voiceOutputPreferences.spokenResponsesEnabled } returns spokenResponsesEnabled
        every { voiceOutputPreferences.autoSpeak } returns chatVoiceRepliesEnabled
        every { voiceOutputPreferences.selectedEngine } returns selectedVoiceEngine
        every { voiceOutputPreferences.maxSpokenSentences } returns flowOf(0)
        every { nzTruthSeedingService.isSeeding } returns MutableStateFlow(false)
        every { nzTruthSeedingService.seedIfNeeded() } just runs
        coEvery { verboseLoggingPreferenceUseCase.loadAndApplyVerboseLoggingPreference() } just runs
        every { kernelAIToolSet.lastToolCapabilityRequired() } returns null
        mockkObject(InferenceGenerationService.Companion)
        every { InferenceGenerationService.holdForAcceptedReply() } returns turnHandoffSeq
        every { InferenceGenerationService.endVoiceHandoff(any()) } just runs
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
        unmockkObject(InferenceGenerationService.Companion)
    }

    @Test
    fun `a cancelled stop clears Processing while waiting for a final transcript`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Dictation)
        } returns VoiceInputStartResult.Started(1L)
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Dictation, 1L))
        voiceInputEvents.emit(VoiceInputEvent.PartialTranscript(VoiceCaptureMode.Dictation, "set a timer", 1L))
        voiceInputEvents.emit(VoiceInputEvent.SpeechEnded(VoiceCaptureMode.Dictation, 1L))
        advanceUntilIdle()

        assertEquals(
            ChatViewModel.VoiceCaptureState.Processing("set a timer"),
            viewModel.voiceCaptureState.value,
        )

        voiceInputEvents.emit(VoiceInputEvent.ListeningStopped(VoiceCaptureMode.Dictation, 1L, cancelled = true))
        advanceUntilIdle()

        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
    }

    @Test
    fun `cancel after final transcript submission preserves the submitted Processing turn`() = runTest(dispatcher) {
        every { quickIntentRouter.route("submitted turn") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "submitted turn")
        val finishGeneration = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            finishGeneration.await()
            emit(GenerationResult.Token("done"))
            emit(GenerationResult.Complete(durationMs = 1L))
        }
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Dictation)
        } returns VoiceInputStartResult.Started(1L)
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        runCurrent()
        voiceInputEvents.emit(
            VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "submitted turn", captureSessionId = 1L),
        )
        runCurrent()
        assertEquals(
            ChatViewModel.VoiceCaptureState.Processing("submitted turn"),
            viewModel.voiceCaptureState.value,
        )

        voiceInputEvents.emit(VoiceInputEvent.ListeningStopped(VoiceCaptureMode.Dictation, 1L, cancelled = true))
        runCurrent()
        assertEquals(
            ChatViewModel.VoiceCaptureState.Processing("submitted turn"),
            viewModel.voiceCaptureState.value,
        )

        finishGeneration.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `a cancelled stop clears an owned listening capture without submitting its partial`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Dictation)
        } returns VoiceInputStartResult.Started(1L)
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Dictation, 1L))
        voiceInputEvents.emit(VoiceInputEvent.PartialTranscript(VoiceCaptureMode.Dictation, "set a timer", 1L))
        voiceInputEvents.emit(VoiceInputEvent.ListeningStopped(VoiceCaptureMode.Dictation, 1L, cancelled = true))
        advanceUntilIdle()

        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
    }

    @Test
    fun `ListeningStarted emits one chat start haptic signal`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Dictation)
        } returns VoiceInputStartResult.Started(1L)
        val viewModel = createViewModel()
        advanceUntilIdle()
        val haptics = mutableListOf<Unit>()
        val collectJob = launch { viewModel.listeningHaptics.collect { haptics += it } }

        viewModel.startVoiceInput()
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Dictation, 1L))
        advanceUntilIdle()

        assertEquals(1, haptics.size)
        collectJob.cancel()
    }
    @Test
    fun `never-admitted cancellation returns chat capture to Idle without retry`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Dictation)
        } returns VoiceInputStartResult.Cancelled()
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        advanceUntilIdle()

        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
    }


    @Test
    fun `foreign prior-session events cannot change a preparing or listening replacement`() = runTest(dispatcher) {
        val secondStart = CompletableDeferred<VoiceInputStartResult>()
        var starts = 0
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Dictation) } coAnswers {
            if (starts++ == 0) VoiceInputStartResult.Started(1L) else secondStart.await()
        }
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        runCurrent()
        viewModel.stopVoiceInput()
        viewModel.startVoiceInput()
        runCurrent()
        assertEquals(ChatViewModel.VoiceCaptureState.Preparing, viewModel.voiceCaptureState.value)

        voiceInputEvents.emit(VoiceInputEvent.PartialTranscript(VoiceCaptureMode.Dictation, "A", 1L))
        advanceUntilIdle()
        assertEquals(ChatViewModel.VoiceCaptureState.Preparing, viewModel.voiceCaptureState.value)

        secondStart.complete(VoiceInputStartResult.Started(2L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Dictation, 2L))
        advanceUntilIdle()
        assertEquals(ChatViewModel.VoiceCaptureState.Listening(), viewModel.voiceCaptureState.value)

        voiceInputEvents.emit(VoiceInputEvent.ListeningStopped(VoiceCaptureMode.Dictation, 1L, cancelled = true))
        advanceUntilIdle()
        assertEquals(ChatViewModel.VoiceCaptureState.Listening(), viewModel.voiceCaptureState.value)
        // A superseded session's final result cannot submit or change the replacement's state.
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "stale", 1L))
        advanceUntilIdle()
        assertEquals(ChatViewModel.VoiceCaptureState.Listening(), viewModel.voiceCaptureState.value)
    }

    @Test
    fun `alert command transcript does not reach chat llm flow`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()

        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.AlertCommand, "stop", captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals("", viewModel.getConversationAsText())
        verify(exactly = 0) { quickIntentRouter.route(any()) }
    }


    @Test
    fun `idle chat viewmodel ignores command transcript it did not start`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()

        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "cancel timer", captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals("", viewModel.getConversationAsText())
        verify(exactly = 0) { quickIntentRouter.route(any()) }
    }


    @Test
    fun `voice transcript submits chat message and speaks assistant reply`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Hello there") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Hello there")

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Hello there", captureSessionId = 1L))
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Hi back"))
        advanceUntilIdle()

        assertEquals("You: Hello there\nJandal: Hi back", viewModel.getConversationAsText())
        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        coVerify {
            voiceOutputController.openStreamingSession(any())
        }
        assertEquals(listOf("Hi back." to true), streamedChunks)
    }

    @Test
    fun `typed chat message stays silent`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Hello there") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Hello there")

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("Hello there")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertEquals("You: Hello there\nJandal: Hi back", viewModel.getConversationAsText())
        val state = viewModel.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready
        assertEquals("", state.inputText)
        assertEquals(1L, state.inputTextReplacementRevision)
        coVerify(exactly = 0) { voiceOutputController.openStreamingSession(any()) }
    }

    @Test
    fun `startVoiceInput surfaces unavailable recognizer state`() = runTest(dispatcher) {
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Dictation)
        } returns VoiceInputStartResult.Unavailable("Voice input is unavailable.")

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        advanceUntilIdle()

        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        coVerify(exactly = 0) { voiceOutputController.openStreamingSession(any()) }
    }

    @Test
    fun `speaking started event does not clobber active voice input`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Previous reply"))
        advanceUntilIdle()

        assertEquals(ChatViewModel.VoiceCaptureState.Listening(), viewModel.voiceCaptureState.value)
    }

    @Test
    fun `voice direct reply speaks spoken summary instead of display text`() = runTest(dispatcher) {
        val runIntentSkill = object : Skill {
            override val name = "run_intent"
            override val description = "Run intent"
            override val schema = SkillSchema(required = listOf("intent_name", "value", "from_unit", "to_unit"))

            override suspend fun execute(call: com.kernel.ai.core.skills.SkillCall): SkillResult =
                SkillResult.DirectReply(
                    content = "1 gallon is 3.785411784 liters.",
                    spokenSummary = "1 gallon is 3.79 liters.",
                )
        }
        every {
            quickIntentRouter.route("Convert 1 gallon to litres")
        } returns QuickIntentRouter.RouteResult.RegexMatch(
            QuickIntentRouter.MatchedIntent(
                intentName = "convert_units",
                params = mapOf(
                    "value" to "1",
                    "from_unit" to "gallon",
                    "to_unit" to "litres",
                ),
            ),
        )
        every { skillRegistry.get("convert_units") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Convert 1 gallon to litres", captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals(
            "You: Convert 1 gallon to litres\nJandal: 1 gallon is 3.785411784 liters.",
            viewModel.getConversationAsText(),
        )
        assertEquals(listOf("1 gallon is 3.79 liters." to true), streamedChunks)
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `streamed reply shorter than 20 chars is spoken once as the final chunk`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Say hi") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Say hi")
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("Hi there, all good. "),
            GenerationResult.Complete(durationMs = 1L),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Say hi", captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals(listOf("Hi there, all good." to true), streamedChunks)
    }

    @Test
    fun `stop during a chunked direct reply cancels the job so no later chunk is queued`() = runTest(dispatcher) {
        val runIntentSkill = object : Skill {
            override val name = "run_intent"
            override val description = "Run intent"
            override val schema = SkillSchema(required = listOf("intent_name", "value", "from_unit", "to_unit"))

            override suspend fun execute(call: com.kernel.ai.core.skills.SkillCall): SkillResult =
                SkillResult.DirectReply(
                    content = "Long reply.",
                    spokenSummary = "The first sentence here is long enough to stand alone. " +
                        "The second sentence follows after it and is spoken last.",
                )
        }
        every {
            quickIntentRouter.route("Convert 2 cups to millilitres")
        } returns QuickIntentRouter.RouteResult.RegexMatch(
            QuickIntentRouter.MatchedIntent(
                intentName = "convert_units",
                params = mapOf("value" to "2", "from_unit" to "cups", "to_unit" to "millilitres"),
            ),
        )
        every { skillRegistry.get("convert_units") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill
        val gate = CompletableDeferred<Unit>()
        coEvery { voiceStreamingSession.append(any(), any()) } coAnswers {
            streamedChunks += firstArg<String>() to secondArg<Boolean>()
            gate.await()
            VoiceOutputResult.Spoken
        }

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Convert 2 cups to millilitres", captureSessionId = 1L))
        runCurrent()

        viewModel.stopVoiceOutput()
        advanceUntilIdle()

        assertEquals(1, streamedChunks.size, "no chunk after the stop may be queued")
        coVerify(atLeast = 1) { voiceStreamingSession.cancel() }
    }

    @Test
    fun `home stop during a voice-submitted reply cancels speech and queues no later chunk`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("The first sentence here is long enough to stand alone. "),
            GenerationResult.Token("The second sentence follows after it and is spoken last."),
            GenerationResult.Complete(durationMs = 1L),
        )
        val gate = CompletableDeferred<Unit>()
        coEvery { voiceStreamingSession.append(any(), any()) } coAnswers {
            streamedChunks += firstArg<String>() to secondArg<Boolean>()
            gate.await()
            VoiceOutputResult.Spoken
        }

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        runCurrent()

        clearMocks(voiceOutputController, answers = false)
        viewModel.onScreenStopped(screenOff = false)
        gate.complete(Unit)
        advanceUntilIdle()

        verify(atLeast = 1) { voiceOutputController.stop() }
        coVerify(atLeast = 1) { voiceStreamingSession.cancel() }
        assertEquals(1, streamedChunks.size, "no chunk after Home may be queued")
        assertNull(viewModel.speakingMessageId.value)
        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
    }

    @Test
    fun `chat turn start does not silence a hand-off acknowledgement Actions is speaking (#2290)`() = runTest(dispatcher) {
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        val generationGate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            generationGate.await()
            emit(GenerationResult.Token("Jandals are sandals."))
            emit(GenerationResult.Complete(durationMs = 1L))
        }
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.submitInitialQueryIfNeeded("tell me about jandals", speakResponse = true)
        advanceUntilIdle()
        verify(exactly = 0) { voiceOutputController.stop() }

        generationGate.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `a silent chat turn end does not silence a hand-off acknowledgement when speak replies is off (#2290)`() = runTest(dispatcher) {
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(false)
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Jandals are sandals."), GenerationResult.Complete(durationMs = 1L))
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.submitInitialQueryIfNeeded("tell me about jandals", speakResponse = true)
        advanceUntilIdle()

        verify(exactly = 0) { voiceOutputController.stop() }
    }

    @Test
    fun `home still stops a hand-off acknowledgement during chat's turn start (#2290)`() = runTest(dispatcher) {
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        val generationGate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            generationGate.await()
            emit(GenerationResult.Complete(durationMs = 1L))
        }
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.submitInitialQueryIfNeeded("tell me about jandals", speakResponse = true)
        advanceUntilIdle()
        clearMocks(voiceOutputController, answers = false)
        viewModel.onScreenStopped(screenOff = false)
        advanceUntilIdle()

        verify(atLeast = 1) { voiceOutputController.stop() }
        generationGate.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `chat reply waits for the hand-off line to stop before its first chunk (#2290)`() = runTest(dispatcher) {
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Jandals are sandals."), GenerationResult.Complete(durationMs = 1L))
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.submitInitialQueryIfNeeded("tell me about jandals", speakResponse = true)
        advanceTimeBy(1_000)
        assertTrue(streamedChunks.isEmpty(), "the reply spoke over the hand-off line")

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        assertTrue(streamedChunks.isNotEmpty(), "the reply did not start after the hand-off line stopped")
    }

    @Test
    fun `chat reply starts after the 6 s cap when the hand-off line never reports its stop (#2290)`() = runTest(dispatcher) {
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Jandals are sandals."), GenerationResult.Complete(durationMs = 1L))
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.submitInitialQueryIfNeeded("tell me about jandals", speakResponse = true)
        advanceTimeBy(1_000)
        assertTrue(streamedChunks.isEmpty(), "the reply spoke before the cap")

        advanceTimeBy(4_800)
        runCurrent()
        assertTrue(streamedChunks.isEmpty(), "the reply spoke at 5.8 s, before the 6 s cap")

        advanceTimeBy(300)
        runCurrent()
        assertTrue(streamedChunks.isNotEmpty(), "the reply never started after the cap")
    }

    @Test
    fun `home during the hand-off wait cancels the reply so it never speaks (#2290)`() = runTest(dispatcher) {
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Jandals are sandals."), GenerationResult.Complete(durationMs = 1L))
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.submitInitialQueryIfNeeded("tell me about jandals", speakResponse = true)
        advanceTimeBy(1_000)
        clearMocks(voiceOutputController, answers = false)
        viewModel.onScreenStopped(screenOff = false)
        runCurrent()

        verify(atLeast = 1) { voiceOutputController.stop() }
        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(streamedChunks.isEmpty(), "the reply spoke after Home stopped it during the wait")
    }

    @Test
    fun `the ack's stop does not release the reply's voice hold (#2290)`() = runTest(dispatcher) {
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Jandals are sandals."), GenerationResult.Complete(durationMs = 1L))
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.submitInitialQueryIfNeeded("tell me about jandals", speakResponse = true)
        advanceTimeBy(1_000)
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(turnHandoffSeq) }

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Jandals are sandals."))
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(turnHandoffSeq) }
    }

    @Test
    fun `the spoken-reply stop button during the hand-off wait releases the reply hold (#2290)`() = runTest(dispatcher) {
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Jandals are sandals."), GenerationResult.Complete(durationMs = 1L))
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.submitInitialQueryIfNeeded("tell me about jandals", speakResponse = true)
        advanceTimeBy(1_000)
        viewModel.stopVoiceOutput()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        verify(atLeast = 1) { InferenceGenerationService.endVoiceHandoff(turnHandoffSeq) }
        assertTrue(streamedChunks.isEmpty(), "the reply spoke after the stop button")
    }

    @Test
    fun `a screen-off during the hand-off keeps the reply hold until the reply's own stop (#2290)`() = runTest(dispatcher) {
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Jandals are sandals."), GenerationResult.Complete(durationMs = 1L))
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.submitInitialQueryIfNeeded("tell me about jandals", speakResponse = true)
        advanceTimeBy(1_000)
        viewModel.onScreenStopped(screenOff = true)
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(turnHandoffSeq) }

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Jandals are sandals."))
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(turnHandoffSeq) }
    }

    @Test
    fun `a screen-off while generating still makes the reply wait for the hand-off line (#2290)`() = runTest(dispatcher) {
        val generationDone = CompletableDeferred<Unit>()
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        every { inferenceEngine.generate(any()) } returns flow {
            generationDone.await()
            emit(GenerationResult.Token("Jandals are sandals."))
            emit(GenerationResult.Complete(durationMs = 1L))
        }
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.submitInitialQueryIfNeeded("tell me about jandals", speakResponse = true)
        advanceTimeBy(100)
        viewModel.onScreenStopped(screenOff = true)
        generationDone.complete(Unit)
        advanceTimeBy(100)
        assertTrue(streamedChunks.isEmpty(), "the reply spoke over the hand-off line after a screen-off")

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        assertTrue(streamedChunks.isNotEmpty(), "the reply never started after the hand-off line stopped")
    }

    @Test
    fun `a hand-off with Quick Actions spoken off does not wait for an ack that never plays (#2290)`() = runTest(dispatcher) {
        spokenResponsesEnabled.value = false
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        every { inferenceEngine.generate(any()) } returns
            flowOf(
                GenerationResult.Token("The first sentence here is long enough to stand alone. "),
                GenerationResult.Token("A second sentence follows it."),
                GenerationResult.Complete(durationMs = 1L),
            )
        val previousSwitch = StreamedSpeechDebugSwitch.enabled
        StreamedSpeechDebugSwitch.enabled = true
        try {
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.submitInitialQueryIfNeeded("tell me about jandals", speakResponse = true)
            advanceTimeBy(100)
            assertTrue(streamedChunks.isNotEmpty(), "the reply waited for a hand-off line that was never queued")
            coVerify(atLeast = 1) { voiceOutputController.openPreSynthesisedSession(any()) }
        } finally {
            StreamedSpeechDebugSwitch.enabled = previousSwitch
        }
    }

    @Test
    fun `a streamed reply does not presynthesise over the hand-off line (#2290)`() = runTest(dispatcher) {
        val secondSentence = CompletableDeferred<Unit>()
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("The first sentence here is long enough to stand alone. A second sentence is here. "))
            secondSentence.await()
            emit(GenerationResult.Token("A third sentence closes it."))
            emit(GenerationResult.Complete(durationMs = 1L))
        }
        val previousSwitch = StreamedSpeechDebugSwitch.enabled
        StreamedSpeechDebugSwitch.enabled = true
        try {
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.submitInitialQueryIfNeeded("tell me about jandals", speakResponse = true)
            advanceTimeBy(100)
            coVerify(exactly = 0) { voiceOutputController.openPreSynthesisedSession(any()) }

            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
            runCurrent()
            secondSentence.complete(Unit)
            advanceUntilIdle()
            coVerify(atLeast = 1) { voiceOutputController.openPreSynthesisedSession(any()) }
        } finally {
            StreamedSpeechDebugSwitch.enabled = previousSwitch
        }
    }

    @Test
    fun `the stop button clears the hand-off wait so the next voice reply is not held (#2290)`() = runTest(dispatcher) {
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("A short story for the walk home."), GenerationResult.Complete(durationMs = 1L))
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.submitInitialQueryIfNeeded("tell me about jandals", speakResponse = true)
        advanceTimeBy(100)
        // The stop button reports no SpeakingStopped for the line: the flag must still clear (#2290).
        viewModel.stopVoicePlayback(com.kernel.ai.core.voice.SpeechStopReason.USER)
        streamedChunks.clear()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceTimeBy(100)
        assertTrue(streamedChunks.isNotEmpty(), "the next voice reply waited on a cleared hand-off line")
    }

    @Test
    fun `home before the reply finishes opens no speech for the rest of that turn`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        val generationGate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("The first sentence here is long enough to stand alone. "))
            generationGate.await()
            emit(GenerationResult.Token("The second sentence follows after it and is spoken last."))
            emit(GenerationResult.Complete(durationMs = 1L))
        }

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startBackAndForthVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        runCurrent()
        assertEquals(ChatViewModel.VoiceMode.BackAndForth, viewModel.voiceMode.value)

        viewModel.onScreenStopped(screenOff = false)
        clearMocks(voiceOutputController, answers = false)
        generationGate.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 0) { voiceOutputController.openStreamingSession(any()) }
        coVerify(exactly = 0) { voiceOutputController.speak(any()) }
        assertEquals(emptyList<Pair<String, Boolean>>(), streamedChunks, "generation finishing after Home must not speak")
        assertNull(viewModel.voiceMode.value, "Home exits Chat Loop mode")
    }

    @Test
    fun `presynthesised first sentence is released and the rest of the reply continues on that session`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        coEvery { voiceOutputController.openPreSynthesisedSession(any()) } returns voiceHeldSession
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("The first sentence here is long enough to stand alone. "),
            GenerationResult.Token("The second sentence follows after it and is spoken last."),
            GenerationResult.Complete(durationMs = 1L),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()

        coVerify(exactly = 1) { voiceHeldSession.release(any()) }
        coVerify(exactly = 0) { voiceOutputController.openStreamingSession(any()) }
        assertEquals(
            listOf(
                "The first sentence here is long enough to stand alone." to false,
                "The second sentence follows after it and is spoken last." to true,
            ),
            heldChunks,
        )
    }

    /** #3178: the calendar line comes before the model's words, so nothing is said before the reply is finished. */
    @Test
    fun `after the calendar offer no sentence is heard twice`() = runTest(dispatcher) {
        every { quickIntentRouter.route("How early should I arrive") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "How early should I arrive")
        coEvery { voiceOutputController.openPreSynthesisedSession(any()) } returns voiceHeldSession
        every { kernelAIToolSet.calendarOfferedNotMade() } returns true
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("Arrive ten minutes before your appointment. "),
            GenerationResult.Token("Your appointment may run late."),
            GenerationResult.Complete(durationMs = 1L),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "How early should I arrive", captureSessionId = 1L))
        advanceUntilIdle()

        val heard = (heldChunks + streamedChunks).joinToString(" ") { it.first }
        assertTrue("haven't added anything" in heard, heard)
        assertEquals(1, Regex("Arrive ten minutes").findAll(heard).count(), heard)
    }

    @Test
    fun `the speaking state shows the whole reply once the presynthesised sentence is released`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        coEvery { voiceOutputController.openPreSynthesisedSession(any()) } returns voiceHeldSession
        // Sherpa reports the text that release() supplies, not the blank text the held session opened with.
        coEvery { voiceHeldSession.release(any()) } coAnswers {
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(firstArg<VoiceSpeakRequest>().text))
            true
        }
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("The first sentence here is long enough to stand alone. "),
            GenerationResult.Token("The second sentence follows after it and is spoken last."),
            GenerationResult.Complete(durationMs = 1L),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals(
            ChatViewModel.VoicePlaybackState.Speaking(
                "The first sentence here is long enough to stand alone. The second sentence follows after it and is spoken last.",
            ),
            viewModel.voicePlaybackState.value,
        )
    }

    @Test
    fun `a retry pass discards the presynthesised first sentence and speaks the retried reply`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        coEvery { voiceOutputController.openPreSynthesisedSession(any()) } returns voiceHeldSession
        // The first sentence is released before the claim arrives; the claim is held back until then.
        val claimGate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returnsMany listOf(
            flow {
                emit(GenerationResult.Token("The first sentence here is long enough to stand alone. The "))
                claimGate.await()
                emit(GenerationResult.Token("I've set the timer."))
                emit(GenerationResult.Complete(durationMs = 1L))
            },
            // The retried pass speaks from the start on a new session: the discarded hold is not reused.
            flowOf(
                GenerationResult.Token("The first sentence here is long enough to stand alone. Here is a short reply about kiwi birds."),
                GenerationResult.Complete(durationMs = 1L),
            ),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        claimGate.complete(Unit)
        advanceUntilIdle()

        coVerify(atLeast = 1) { voiceHeldSession.cancel() }
        coVerify(exactly = 1) { voiceHeldSession.release(any()) }
        assertEquals(
            listOf("The first sentence here is long enough to stand alone." to false, "Here is a short reply about kiwi birds." to true),
            streamedChunks,
        )

        // The retried reply plays and stops. The dropped hold never started playing, so it sends no stop that could be
        // taken for this one (#2265, N1): this stop must end the reply.
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Here is a short reply about kiwi birds."))
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertEquals(ChatViewModel.VoicePlaybackState.Idle, viewModel.voicePlaybackState.value)
        assertNull(viewModel.voiceMode.value)
    }

    @Test
    fun `a stale stop from a cancelled held sentence leaves the replacement reply speaking with the mic closed`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        // The model claims the timer without a tool call, so the hallucination guard fires. The retry claims it again, and
        // the guard replaces the final text with the C1 failure line. That line does not start with the streamed first
        // sentence, so the ViewModel cancels the held session through dropHeld (voicePresynthesis::cancelTaken), which
        // flags its late stop (#2265, M-a). The default window keeps the retry within budget.
        coEvery { voiceOutputController.openPreSynthesisedSession(any()) } returns voiceHeldSession
        every { voiceHeldSession.playbackStarted } returns true
        every { voiceHeldSession.playbackEnded } returns false
        val gate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returnsMany listOf(
            flow {
                emit(GenerationResult.Token("The first sentence here is long enough to stand alone. The "))
                gate.await()
                // No sentence end follows the claim, so the streamed prefix is not re-checked and the hold is not discarded.
                emit(GenerationResult.Token("I've set the timer"))
                emit(GenerationResult.Complete(durationMs = 1L))
            },
            flowOf(GenerationResult.Token("I've set the timer"), GenerationResult.Complete(durationMs = 1L)),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startBackAndForthVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        // The held first sentence is playing while the claim is still being generated.
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("The first sentence here is long enough to stand alone."))
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        coVerify(atLeast = 1) { voiceHeldSession.cancel() }
        coVerify(exactly = 1) { voiceOutputController.openStreamingSession(any()) }
        clearMocks(voiceInputController, answers = false)

        // The held session's late stop is not the replacement reply's completion: the reply keeps speaking and the mic stays closed.
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertTrue(viewModel.voicePlaybackState.value is ChatViewModel.VoicePlaybackState.Speaking)
        assertEquals(ChatViewModel.VoiceMode.BackAndForth, viewModel.voiceMode.value)
        coVerify(exactly = 0) { voiceInputController.startListening(any()) }

        // The replacement reply's own start and stop end the turn and re-arm the mic once.
        voiceOutputEvents.emit(
            VoiceOutputEvent.SpeakingStarted("I wasn't able to complete that action — please try again, or try phrasing it differently."),
        )
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertEquals(ChatViewModel.VoicePlaybackState.Idle, viewModel.voicePlaybackState.value)
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
    }

    @Test
    fun `a voice error mid-reply discards the presynthesised first sentence before the reply ends`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        coEvery { voiceOutputController.openPreSynthesisedSession(any()) } returns voiceHeldSession
        val gate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("The first sentence here is long enough to stand alone. The "))
            gate.await()
            emit(GenerationResult.Token("The second sentence follows after it and is spoken last."))
            emit(GenerationResult.Complete(durationMs = 1L))
        }

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.Error(VoiceCaptureMode.Dictation, "recognizer failed", captureSessionId = 1L))
        runCurrent()

        coVerify(atLeast = 1) { voiceHeldSession.cancel() }
        gate.complete(Unit)
        advanceUntilIdle()
        coVerify(exactly = 1) { voiceHeldSession.release(any()) }
    }

    @Test
    fun `a tool-query turn never holds a sentence, so no speech starts before the tool runs`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Check the weather") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Check the weather")
        coEvery { voiceOutputController.openPreSynthesisedSession(any()) } returns voiceHeldSession
        var toolCalled = false
        every { kernelAIToolSet.wasToolCalled() } answers { toolCalled }
        val toolGate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("The first sentence here is long enough to stand alone. "))
            toolGate.await()
            toolCalled = true
            emit(GenerationResult.Token("Let me check that for you."))
            emit(GenerationResult.Complete(durationMs = 1L))
        }

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Check the weather", captureSessionId = 1L))
        advanceUntilIdle()
        toolGate.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 0) { voiceOutputController.openPreSynthesisedSession(any()) }
        coVerify(exactly = 0) { voiceHeldSession.release(any()) }
        assertEquals("The first sentence here is long enough to stand alone.", streamedChunks.first().first)
    }

    @Test
    fun `home during a presynthesised reply cancels the held sentence and starts no speech`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        coEvery { voiceOutputController.openPreSynthesisedSession(any()) } returns voiceHeldSession
        val generationGate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("The first sentence here is long enough to stand alone. The "))
            generationGate.await()
            emit(GenerationResult.Token("The second sentence follows after it and is spoken last."))
            emit(GenerationResult.Complete(durationMs = 1L))
        }

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()

        viewModel.onScreenStopped(screenOff = false)
        generationGate.complete(Unit)
        advanceUntilIdle()

        coVerify(atLeast = 1) { voiceHeldSession.cancel() }
        coVerify(exactly = 1) { voiceHeldSession.release(any()) }
        coVerify(exactly = 0) { voiceOutputController.openStreamingSession(any()) }
        assertEquals(listOf("The first sentence here is long enough to stand alone." to false), heldChunks)
        assertEquals(emptyList<Pair<String, Boolean>>(), streamedChunks)
        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
    }

    @Test
    fun `a presynthesised sentence that cannot release is replaced by speaking the reply as usual`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        coEvery { voiceOutputController.openPreSynthesisedSession(any()) } returns voiceHeldSession
        coEvery { voiceHeldSession.release(any()) } returns false
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("The first sentence here is long enough to stand alone. "),
            GenerationResult.Token("The second sentence follows after it and is spoken last."),
            GenerationResult.Complete(durationMs = 1L),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()

        coVerify(exactly = 1) { voiceHeldSession.release(any()) }
        coVerify(atLeast = 1) { voiceHeldSession.cancel() }
        assertEquals(
            listOf(
                "The first sentence here is long enough to stand alone." to false,
                "The second sentence follows after it and is spoken last." to true,
            ),
            streamedChunks,
        )
    }

    @Test
    fun `screen-off during generation still speaks the reply when generation completes`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Say hi later") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Say hi later")
        val generationGate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            generationGate.await()
            emit(GenerationResult.Token("Hi there, all good. "))
            emit(GenerationResult.Complete(durationMs = 1L))
        }

        val admissionAwareController = ChatAdmissionAwareVoiceInputController(voiceInputController)
        val viewModel = createViewModel(voiceInputController = admissionAwareController)
        advanceUntilIdle()

        viewModel.startBackAndForthVoiceInput()
        advanceUntilIdle()
        clearMocks(voiceInputController, answers = false)
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Say hi later", captureSessionId = 1L))
        advanceUntilIdle()

        viewModel.onScreenStopped(screenOff = true)
        advanceUntilIdle()
        assertEquals(listOf(1L), admissionAwareController.cancelledSessionIds)
        verify(exactly = 0) { voiceInputController.stopListening() }
        assertEquals(emptyList<Pair<String, Boolean>>(), streamedChunks, "nothing spoken while generating")


        generationGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("Hi there, all good." to true), streamedChunks)

        // Speech finishes with the screen off: the back-and-forth loop must not reopen the mic.
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
    }

    @Test
    fun `tool-call syntax in the streamed reply is never spoken`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Weather in Apia") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Weather in Apia")
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("<|tool_call>"),
            GenerationResult.Token("call:get_weather{location:<|\"|>Apia<|\"|>}"),
            GenerationResult.Token("<tool_call|>"),
            GenerationResult.Complete(durationMs = 1L),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Weather in Apia", captureSessionId = 1L))
        advanceUntilIdle()

        assertTrue(
            streamedChunks.none { (chunk, _) -> chunk.contains("call:") || chunk.contains("get_weather") },
            "tool-call text was spoken: $streamedChunks",
        )
    }

    @Test
    fun `reply retried after an empty first pass is spoken in full`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me about kiwi birds") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me about kiwi birds")
        every { inferenceEngine.generate(any()) } returnsMany listOf(
            flowOf(GenerationResult.Complete(durationMs = 1L)),
            flowOf(
                GenerationResult.Token("Kiwi birds are flightless and nocturnal."),
                GenerationResult.Complete(durationMs = 1L),
            ),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me about kiwi birds", captureSessionId = 1L))
        advanceUntilIdle()

        assertTrue(
            streamedChunks.any { (chunk, _) -> chunk.contains("flightless and nocturnal") },
            "retried reply was not spoken: $streamedChunks",
        )
    }

    @Test
    fun `retried turn speaks only the final message`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me about kiwi birds") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me about kiwi birds")
        every { inferenceEngine.generate(any()) } returnsMany listOf(
            flowOf(GenerationResult.Token("I've saved that to memory."), GenerationResult.Complete(durationMs = 1L)),
            flowOf(
                GenerationResult.Token("Your keys are in the blue bowl by the door."),
                GenerationResult.Complete(durationMs = 1L),
            ),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me about kiwi birds", captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals(
            listOf("Your keys are in the blue bowl by the door." to true),
            streamedChunks,
            "the discarded pass must not be spoken, and the final reply must be spoken once",
        )
    }

    @Test
    fun `native tool reply speaks the answer after the call, never the text before it or the tool detail`() = runTest(dispatcher) {
        var nativeToolRan = false
        every { quickIntentRouter.route("Weather in Apia") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Weather in Apia")
        every { kernelAIToolSet.terminalToolCalledInCurrentAttempt() } answers { nativeToolRan }
        every { kernelAIToolSet.terminalToolName() } answers { if (nativeToolRan) "get_weather" else null }
        every { kernelAIToolSet.terminalToolRequest() } returns "{}"
        every { kernelAIToolSet.terminalToolDetail() } returns "Apia: 28 C"
        every { kernelAIToolSet.terminalToolSucceeded() } returns true
        every { inferenceEngine.generate(any()) } returns kotlinx.coroutines.flow.flow {
            emit(GenerationResult.Token("It is sunny and warm in Apia today."))
            nativeToolRan = true
            emit(GenerationResult.Token("Take an umbrella, it may rain later."))
            emit(GenerationResult.Complete(durationMs = 1L))
        }

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Weather in Apia", captureSessionId = 1L))
        advanceUntilIdle()

        assertTrue(
            streamedChunks.none { (chunk, _) -> chunk.contains("sunny") },
            "pre-tool text was spoken: $streamedChunks",
        )
        assertTrue(
            streamedChunks.any { (chunk, _) -> chunk.contains("umbrella") },
            "the answer after the tool call was not spoken: $streamedChunks",
        )
        assertTrue(
            streamedChunks.none { (chunk, _) -> chunk.contains("Apia: 28 C") },
            "tool detail was spoken: $streamedChunks",
        )
        assertTrue(streamedChunks.last().second, "tool reply is not final: $streamedChunks")
    }

    /** #2452: a refused save the user asked for, then a tool that has only a spoken summary. */
    private suspend fun kotlinx.coroutines.test.TestScope.spokenAfterRefusedSave(reply: String?): String {
        val asked = "Remember that she likes jazz, and what is the weather in Apia"
        var ran = false
        every { quickIntentRouter.route(asked) } returns QuickIntentRouter.RouteResult.FallThrough(input = asked)
        every { kernelAIToolSet.saveFailedInTurn() } answers { ran }
        every { kernelAIToolSet.saveReportInTurn() } returns SAVE_NOT_SUPPORTED
        every { kernelAIToolSet.saveConfirmationsInTurn() } returns ""
        every { kernelAIToolSet.wasToolCalled() } answers { ran }
        every { kernelAIToolSet.terminalToolCalledInCurrentAttempt() } answers { ran }
        every { kernelAIToolSet.terminalToolName() } answers { if (ran) "get_weather" else null }
        every { kernelAIToolSet.terminalToolRequest() } returns "{}"
        every { kernelAIToolSet.terminalToolDetail() } returns "Apia: 28 C"
        every { kernelAIToolSet.terminalToolSucceeded() } returns true
        every { kernelAIToolSet.terminalToolWasDirectReply() } returns (reply != null)
        every { kernelAIToolSet.terminalToolSpokenSummary() } returns "It is warm in Apia"
        every { kernelAIToolSet.actionSuccessTextInCurrentAttempt() } returns if (reply == null) "Apia: 28 C" else null
        every { kernelAIToolSet.actionSuccessSpokenTextInCurrentAttempt() } returns "It is warm in Apia"
        every { inferenceEngine.generate(any()) } returns kotlinx.coroutines.flow.flow {
            ran = true
            reply?.let { emit(GenerationResult.Token(it)) }
            emit(GenerationResult.Complete(durationMs = 1L))
        }
        createViewModel().startVoiceInput()
        advanceUntilIdle()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, asked, captureSessionId = 1L))
        advanceUntilIdle()
        return streamedChunks.joinToString(" ") { it.first }
    }

    @Test
    fun `voice says the refusal when a tool's own text replaces the reply`() = runTest(dispatcher) {
        val spoken = spokenAfterRefusedSave("Here you go.")
        assertTrue(spoken.contains("isn't saved") && spoken.contains("It is warm in Apia"), spoken)
    }

    @Test
    fun `voice says the refusal when the model wrote nothing after a tool`() = runTest(dispatcher) {
        val spoken = spokenAfterRefusedSave(null)
        assertTrue(spoken.contains("isn't saved") && spoken.contains("It is warm in Apia"), spoken)
    }

    @Test
    fun `raw tool-call reply on a weather query speaks the guard line and ends voice mode after playback`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Weather in Apia") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Weather in Apia")
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("<|tool_call>call:get_weather{location:<|\"|>Apia<|\"|>}<tool_call|>"),
            GenerationResult.Complete(durationMs = 1L),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Weather in Apia", captureSessionId = 1L))
        advanceUntilIdle()

        // Weather wording is tool-shaped (#2058), so the raw-call retry fails and the guard line is spoken.
        assertTrue(
            streamedChunks.none { (chunk, _) -> chunk.contains("<|tool_call>") || chunk.contains("<tool_call|>") },
            "raw tool-call text was spoken: $streamedChunks",
        )
        assertTrue(
            streamedChunks.any { (chunk, _) -> chunk.contains("wasn't able to complete") },
            "guard line was not spoken: $streamedChunks",
        )
        // Voice mode stays armed until that playback finishes.
        assertNotNull(viewModel.voiceMode.value, "voice mode ended before the guard line finished playing")

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(streamedChunks.joinToString(" ") { it.first }))
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertNull(viewModel.voiceMode.value, "voice mode stayed armed after the guard line finished")
        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
    }

    @Test
    fun `raw tool-call reply on a non-tool query never speaks the call and ends voice mode instead of stalling`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me about Apia") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me about Apia")
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("<|tool_call>call:get_weather{location:<|\"|>Apia<|\"|>}<tool_call|>"),
            GenerationResult.Complete(durationMs = 1L),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me about Apia", captureSessionId = 1L))
        advanceUntilIdle()

        // #2609: the retry is replaced by the honest fallback, which is spoken; the raw call must not be.
        assertFalse(spokenText().contains("get_weather"), "raw tool-call text was spoken: $streamedChunks")
        assertFalse(spokenText().contains("tool_call"), "raw tool-call text was spoken: $streamedChunks")
        assertNotNull(viewModel.voiceMode.value, "voice mode ended before the fallback line finished playing")
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(spokenText()))
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        assertNull(viewModel.voiceMode.value, "voice mode stayed armed after a raw tool-call reply")
        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
    }

    private fun stubNativeToolTurn(query: String, postToolText: String?) {
        var nativeToolRan = false
        every { quickIntentRouter.route(query) } returns QuickIntentRouter.RouteResult.FallThrough(input = query)
        every { kernelAIToolSet.terminalToolCalledInCurrentAttempt() } answers { nativeToolRan }
        every { kernelAIToolSet.terminalToolName() } answers { if (nativeToolRan) "get_weather" else null }
        every { kernelAIToolSet.terminalToolRequest() } returns "{}"
        every { inferenceEngine.generate(any()) } returns kotlinx.coroutines.flow.flow {
            nativeToolRan = true
            postToolText?.let { emit(GenerationResult.Token(it)) }
            emit(GenerationResult.Complete(durationMs = 1L))
        }
    }

    private fun stubDirectReply(detail: String, summary: String?) {
        every { kernelAIToolSet.terminalToolDetail() } returns detail
        every { kernelAIToolSet.terminalToolResult() } returns detail
        every { kernelAIToolSet.terminalToolSucceeded() } returns true
        every { kernelAIToolSet.terminalToolSucceededInCurrentAttempt() } returns true
        every { kernelAIToolSet.terminalToolWasDirectReply() } returns true
        every { kernelAIToolSet.terminalToolSpokenSummary() } returns summary
    }

    private suspend fun TestScope.speakVoiceQuery(viewModel: ChatViewModel, query: String) {
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, query, captureSessionId = 1L))
        advanceUntilIdle()
    }

    private fun spokenText(): String = streamedChunks.joinToString(" ") { (chunk, _) -> chunk.trim() }

    @Test
    fun `direct reply with post-tool text speaks the tool summary, not the model text after the call`() = runTest(dispatcher) {
        val detail = "Reminder set for 9 am tomorrow."
        val summary = "Reminder set for nine tomorrow morning."
        stubNativeToolTurn("Remind me at nine", postToolText = "Done, your reminder is set.")
        stubDirectReply(detail, summary)
        val viewModel = createViewModel()
        advanceUntilIdle()

        speakVoiceQuery(viewModel, "Remind me at nine")

        assertEquals(summary, spokenText(), "direct reply must speak the tool summary, as the bubble's card does")
        coVerify { conversationRepository.addMessage(any(), "assistant", detail, any(), any(), any()) }
    }

    @Test
    fun `direct reply without post-tool text speaks the tool summary`() = runTest(dispatcher) {
        val detail = "Reminder set for 9 am tomorrow."
        val summary = "Reminder set for nine tomorrow morning."
        stubNativeToolTurn("Remind me at nine", postToolText = null)
        stubDirectReply(detail, summary)
        val viewModel = createViewModel()
        advanceUntilIdle()

        speakVoiceQuery(viewModel, "Remind me at nine")

        assertEquals(summary, spokenText())
        coVerify { conversationRepository.addMessage(any(), "assistant", detail, any(), any(), any()) }
    }

    @Test
    fun `failed tool with post-tool text speaks the failure the bubble shows, not the model text`() = runTest(dispatcher) {
        val failure = "Weather service unreachable."
        stubNativeToolTurn("Weather in Apia", postToolText = "Sorry, I could not check that.")
        every { kernelAIToolSet.terminalToolDetail() } returns ""
        every { kernelAIToolSet.terminalToolResult() } returns failure
        every { kernelAIToolSet.terminalToolSucceeded() } returns false
        every { kernelAIToolSet.terminalToolFailed() } returns true
        val viewModel = createViewModel()
        advanceUntilIdle()

        speakVoiceQuery(viewModel, "Weather in Apia")

        assertEquals(failure, spokenText(), "failure must speak what the bubble shows")
        coVerify { conversationRepository.addMessage(any(), "assistant", failure, any(), any(), any()) }
    }

    @Test
    fun `card reply with post-tool text speaks the card summary, not the model text after the call`() = runTest(dispatcher) {
        val card = "Apia: 22 C, drizzle"
        val summary = "Apia is 22 degrees and drizzling."
        stubNativeToolTurn("Weather in Apia", postToolText = "It's 22 degrees in Apia.")
        every { kernelAIToolSet.terminalToolDetail() } returns card
        every { kernelAIToolSet.terminalToolSucceeded() } returns true
        every { kernelAIToolSet.terminalToolPresentation() } returns mockk<ToolPresentation>(relaxed = true)
        every { kernelAIToolSet.terminalToolSpokenSummary() } returns summary
        val viewModel = createViewModel()
        advanceUntilIdle()

        speakVoiceQuery(viewModel, "Weather in Apia")

        assertEquals(summary, spokenText(), "card reply must speak the card summary")
        coVerify { conversationRepository.addMessage(any(), "assistant", card, any(), any(), any()) }
    }

    @Test
    fun `mic tap during first-chunk synthesis cancels the reply speech`() = runTest(dispatcher) {
        val firstChunkSynthesis = CompletableDeferred<VoiceOutputResult>()
        coEvery { voiceStreamingSession.append(any(), any()) } coAnswers { firstChunkSynthesis.await() }
        every { quickIntentRouter.route("Tell me about kiwi birds") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me about kiwi birds")
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("Kiwi birds are flightless. They nest on the ground."),
            GenerationResult.Complete(durationMs = 1L),
        )
        val viewModel = createViewModel()
        advanceUntilIdle()
        speakVoiceQuery(viewModel, "Tell me about kiwi birds")
        assertEquals(
            ChatViewModel.VoicePlaybackState.Idle,
            viewModel.voicePlaybackState.value,
            "precondition: speech has not started, so only the speech job is in flight",
        )

        clearMocks(voiceOutputController, answers = false)
        viewModel.startVoiceInput()
        advanceUntilIdle()

        verify(exactly = 1) { voiceOutputController.stop() }
        firstChunkSynthesis.complete(VoiceOutputResult.Spoken)
    }

    @Test
    fun `final reply is spoken once, chunked by sentence`() = runTest(dispatcher) {
        val reply = "In Brisbane, it's 22 degrees, drizzle, feeling like 25 degrees. " +
            "Today's high is 28 degrees, low is 21 degrees. " +
            "Rain chance is 87 percent, so take an umbrella if you're heading out this afternoon."
        every { quickIntentRouter.route("Tell me about Brisbane") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me about Brisbane")
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token(reply),
            GenerationResult.Complete(durationMs = 1L),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me about Brisbane", captureSessionId = 1L))
        advanceUntilIdle()

        assertTrue(streamedChunks.size > 1, "reply was not split by sentence: $streamedChunks")
        assertEquals(1, streamedChunks.count { (_, isFinal) -> isFinal }, "final chunks: $streamedChunks")
        assertTrue(streamedChunks.last().second, "last chunk is not final: $streamedChunks")
        assertEquals(1, streamedChunks.count { (chunk, _) -> chunk.contains("umbrella") }, "reply spoken more than once")
    }

    @Test
    fun `stop during the final reply cancels the remaining chunks`() = runTest(dispatcher) {
        val reply = "In Brisbane, it's 22 degrees, drizzle, feeling like 25 degrees. " +
            "Today's high is 28 degrees, low is 21 degrees. " +
            "Rain chance is 87 percent, so take an umbrella if you're heading out this afternoon."
        val gate = CompletableDeferred<Unit>()
        coEvery { voiceStreamingSession.append(any(), any()) } coAnswers {
            streamedChunks += firstArg<String>() to secondArg<Boolean>()
            gate.await()
            VoiceOutputResult.Spoken
        }
        every { quickIntentRouter.route("Tell me about Brisbane") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me about Brisbane")
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token(reply),
            GenerationResult.Complete(durationMs = 1L),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me about Brisbane", captureSessionId = 1L))
        advanceUntilIdle()
        viewModel.stopVoiceOutput()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, streamedChunks.size, "a chunk was queued after stop: $streamedChunks")
        coVerify(atLeast = 1) { voiceStreamingSession.cancel() }
    }

    @Test
    fun `save memory router match bypasses llm wrapper`() = runTest(dispatcher) {
        val saveMemorySkill = object : Skill {
            override val name = "save_memory"
            override val description = "Save memory"
            override val schema = SkillSchema(required = listOf("content"))

            override suspend fun execute(call: com.kernel.ai.core.skills.SkillCall): SkillResult =
                SkillResult.Success("✓ Saved: \"I have a dog named Xena\".")
        }
        every {
            quickIntentRouter.route("Can you remember that I have a dog named Xena")
        } returns QuickIntentRouter.RouteResult.RegexMatch(
            QuickIntentRouter.MatchedIntent(
                intentName = "save_memory",
                params = mapOf("content" to "I have a dog named Xena"),
            )
        )
        every { skillRegistry.get("save_memory") } returns saveMemorySkill

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("Can you remember that I have a dog named Xena")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertEquals(
            "You: Can you remember that I have a dog named Xena\nJandal: ✓ Saved: \"I have a dog named Xena\".",
            viewModel.getConversationAsText(),
        )
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `anaphoric important date bypass uses direct reply path and speaks confirmation`() = runTest(dispatcher) {
        val saveImportantDateSkill = object : Skill {
            override val name = "save_important_date"
            override val description = "Save important date"
            override val schema = SkillSchema(required = listOf("label", "date"))

            override suspend fun execute(call: com.kernel.ai.core.skills.SkillCall): SkillResult =
                SkillResult.DirectReply(
                    "I'll remember your birthday is 15 March.",
                    spokenSummary = "I'll remember your birthday is 15 March.",
                )
        }
        coEvery { conversationRepository.getMessagesOnce("conv-existing") } returns listOf(
            com.kernel.ai.core.memory.entity.MessageEntity(
                id = "msg-1",
                conversationId = "conv-existing",
                role = "user",
                content = "My birthday is March 15th",
                thinkingText = null,
                timestamp = 1L,
            ),
            com.kernel.ai.core.memory.entity.MessageEntity(
                id = "msg-2",
                conversationId = "conv-existing",
                role = "assistant",
                content = "Noted.",
                thinkingText = null,
                timestamp = 2L,
            ),
        )
        every { quickIntentRouter.route("remember that") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "remember that")
        every { quickIntentRouter.routePayload("My birthday is March 15th", QuickIntentRouter.PayloadKind.PreviousTurn) } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "save_important_date",
                    params = mapOf("label" to "birthday", "date" to "March 15th"),
                ),
            )
        every { skillRegistry.get("save_important_date") } returns saveImportantDateSkill

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "remember that", captureSessionId = 1L))
        advanceUntilIdle()

        assertTrue(viewModel.getConversationAsText().contains("Jandal: I'll remember your birthday is 15 March."))
        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        assertEquals(listOf("I'll remember your birthday is 15 March." to true), streamedChunks)
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `polite anaphoric important date bypass uses direct reply path`() = runTest(dispatcher) {
        val saveImportantDateSkill = object : Skill {
            override val name = "save_important_date"
            override val description = "Save important date"
            override val schema = SkillSchema(required = listOf("label", "date"))

            override suspend fun execute(call: com.kernel.ai.core.skills.SkillCall): SkillResult =
                SkillResult.DirectReply(
                    "I'll remember your birthday is 15 March.",
                    spokenSummary = "I'll remember your birthday is 15 March.",
                )
        }
        coEvery { conversationRepository.getMessagesOnce("conv-existing") } returns listOf(
            com.kernel.ai.core.memory.entity.MessageEntity(
                id = "msg-1",
                conversationId = "conv-existing",
                role = "user",
                content = "My birthday is March 15th",
                thinkingText = null,
                timestamp = 1L,
            ),
            com.kernel.ai.core.memory.entity.MessageEntity(
                id = "msg-2",
                conversationId = "conv-existing",
                role = "assistant",
                content = "Noted.",
                thinkingText = null,
                timestamp = 2L,
            ),
        )
        every { quickIntentRouter.route("can you remember that") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "can you remember that")
        every { quickIntentRouter.routePayload("My birthday is March 15th", QuickIntentRouter.PayloadKind.PreviousTurn) } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "save_important_date",
                    params = mapOf("label" to "birthday", "date" to "March 15th"),
                ),
            )
        every { skillRegistry.get("save_important_date") } returns saveImportantDateSkill

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "can you remember that", captureSessionId = 1L))
        advanceUntilIdle()

        assertTrue(viewModel.getConversationAsText().contains("Jandal: I'll remember your birthday is 15 March."))
        assertEquals(listOf("I'll remember your birthday is 15 March." to true), streamedChunks)
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `anaphoric important date bypass works even when model is unavailable`() = runTest(dispatcher) {
        val runIntentSkill = object : Skill {
            override val name = "run_intent"
            override val description = "Run intent"
            override val schema = SkillSchema(required = listOf("intent_name"))

            override suspend fun execute(call: com.kernel.ai.core.skills.SkillCall): SkillResult {
                assertEquals("save_important_date", call.arguments["intent_name"])
                assertEquals("birthday", call.arguments["label"])
                assertEquals("March 15th", call.arguments["date"])
                return SkillResult.DirectReply(
                    "I'll remember your birthday is 15 March.",
                    spokenSummary = "I'll remember your birthday is 15 March.",
                )
            }
        }
        every { inferenceEngine.isReady } returns MutableStateFlow(false)
        every { downloadManager.areRequiredModelsDownloaded() } returns false
        coEvery { conversationRepository.getMessagesOnce("conv-existing") } returns listOf(
            com.kernel.ai.core.memory.entity.MessageEntity(
                id = "msg-1",
                conversationId = "conv-existing",
                role = "user",
                content = "My birthday is March 15th",
                thinkingText = null,
                timestamp = 1L,
            ),
            com.kernel.ai.core.memory.entity.MessageEntity(
                id = "msg-2",
                conversationId = "conv-existing",
                role = "assistant",
                content = "Noted.",
                thinkingText = null,
                timestamp = 2L,
            ),
        )
        every { quickIntentRouter.route("remember that") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "remember that")
        every { quickIntentRouter.routePayload("My birthday is March 15th", QuickIntentRouter.PayloadKind.PreviousTurn) } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "save_important_date",
                    params = mapOf("label" to "birthday", "date" to "March 15th"),
                ),
            )
        every { skillRegistry.get("save_important_date") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "remember that", captureSessionId = 1L))
        advanceUntilIdle()

        assertTrue(viewModel.getConversationAsText().contains("Jandal: I'll remember your birthday is 15 March."))
        assertEquals(listOf("I'll remember your birthday is 15 March." to true), streamedChunks)
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `anaphoric save memory surfaces tool failure when model is unavailable`() = runTest(dispatcher) {
        val saveMemorySkill = object : Skill {
            override val name = "save_memory"
            override val description = "Save memory"
            override val schema = SkillSchema(required = listOf("content"))

            override suspend fun execute(call: com.kernel.ai.core.skills.SkillCall): SkillResult =
                SkillResult.Failure("save_memory", "Could not save memory right now.")
        }
        every { inferenceEngine.isReady } returns MutableStateFlow(false)
        every { downloadManager.areRequiredModelsDownloaded() } returns false
        coEvery { conversationRepository.getMessagesOnce("conv-existing") } returns listOf(
            com.kernel.ai.core.memory.entity.MessageEntity(
                id = "msg-1",
                conversationId = "conv-existing",
                role = "user",
                content = "I have a dog named Xena",
                thinkingText = null,
                timestamp = 1L,
            ),
            com.kernel.ai.core.memory.entity.MessageEntity(
                id = "msg-2",
                conversationId = "conv-existing",
                role = "assistant",
                content = "Noted.",
                thinkingText = null,
                timestamp = 2L,
            ),
        )
        every { quickIntentRouter.route("remember that") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "remember that")
        every { quickIntentRouter.route("I have a dog named Xena") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "I have a dog named Xena")
        every { skillRegistry.get("save_memory") } returns saveMemorySkill

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "remember that", captureSessionId = 1L))
        advanceUntilIdle()

        assertTrue(viewModel.getConversationAsText().contains("Jandal: Could not save memory right now."))
        assertEquals(listOf("Could not save memory right now." to true), streamedChunks)
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `pending confirmation failure surfaces tool error when model is unavailable`() = runTest(dispatcher) {
        every { inferenceEngine.isReady } returns MutableStateFlow(false)
        every { downloadManager.areRequiredModelsDownloaded() } returns false
        val runIntentSkill = object : Skill {
            override val name = "run_intent"
            override val description = "Run intent"
            override val schema = SkillSchema(required = listOf("intent_name"))

            override suspend fun execute(call: com.kernel.ai.core.skills.SkillCall): SkillResult =
                SkillResult.Failure("run_intent", "Could not complete the confirmed action.")
        }
        every { skillRegistry.get("run_intent") } returns runIntentSkill

        val viewModel = createViewModel()
        advanceUntilIdle()

        val field = ChatViewModel::class.java.getDeclaredField("pendingConfirmationIntent")
        field.isAccessible = true
        field.set(
            viewModel,
            QuickIntentRouter.MatchedIntent(
                intentName = "toggle_flashlight_on",
                params = emptyMap(),
            ),
        )

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "yes", captureSessionId = 1L))
        advanceUntilIdle()

        assertTrue(viewModel.getConversationAsText().contains("Jandal: Could not complete the confirmed action."))
        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        assertEquals(listOf("Could not complete the confirmed action." to true), streamedChunks)
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `voice reply unavailable resets capture state`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Hello there") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Hello there")
        coEvery { voiceStreamingSession.append(any(), any()) } returns VoiceOutputResult.Unavailable("Voice streaming unavailable.")

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Hello there", captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        assertEquals(null, viewModel.voiceMode.value)
        assertEquals(ChatViewModel.VoicePlaybackState.Idle, viewModel.voicePlaybackState.value)
    }

    @Test
    fun `one-shot voice stays idle after spoken reply playback stops`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Hello one shot") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Hello one shot")

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Hello one shot", captureSessionId = 1L))
        advanceUntilIdle()

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Hi back"))
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertEquals("You: Hello one shot\nJandal: Hi back", viewModel.getConversationAsText())
        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
    }

    @Test
    fun `one-shot llm clarifying question does not reopen the mic`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Set it up") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Set it up")
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("Which room do you mean?"),
            GenerationResult.Complete(durationMs = 1L),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Set it up", captureSessionId = 1L))
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Which room do you mean?"))
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertEquals("You: Set it up\nJandal: Which room do you mean?", viewModel.getConversationAsText())
        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
    }

    /** A one-shot voice turn in which an alarm is held, up to the end of the spoken question (#3141). */
    private suspend fun TestScope.spokenAlarmQuestion(spoken: String = "Want me to set an alarm for 3 pm today?") {
        every { quickIntentRouter.route("I'm tired") } returns QuickIntentRouter.RouteResult.FallThrough(input = "I'm tired")
        every { kernelAIToolSet.clockStoppedInTurn() } returns true
        every { kernelAIToolSet.clockQuestion() } returns "Want me to set an alarm for 3 pm today?"
        every { kernelAIToolSet.heldClockCall() } returns
            QuickIntentRouter.MatchedIntent("set_alarm", mapOf("time" to "15:00"), source = KernelAIToolSet.HELD_CLOCK_SOURCE)
        every { kernelAIToolSet.actionSuccessTextInCurrentAttempt() } returns null
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "I'm tired", captureSessionId = 1L))
        advanceUntilIdle()
        assertTrue(viewModel.getConversationAsText().endsWith(spoken), viewModel.getConversationAsText())
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(spoken))
        advanceUntilIdle()
        coVerify(exactly = 1) { voiceInputController.startListening(any()) }
        repeat(2) {
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
            advanceUntilIdle()
        }
    }

    @Test
    fun `issue3141 a one-shot mic reopens once after the question about an alarm`() = runTest(dispatcher) {
        spokenAlarmQuestion()
        coVerify(exactly = 2) { voiceInputController.startListening(any()) }
    }

    @Test
    fun `issue3141 on a locked phone the question about an alarm says to unlock and opens no mic`() = runTest(dispatcher) {
        var micOpens = 0
        LockedActionGate.install(locked = { true }, optIn = { true }, openAnswerMic = { micOpens++; true })
        try {
            spokenAlarmQuestion("Want me to set an alarm for 3 pm today? Unlock your phone to answer.")
            assertEquals(0, micOpens)
            coVerify(exactly = 1) { voiceInputController.startListening(any()) }
        } finally {
            LockedActionGate.install(locked = { false }, optIn = { true })
        }
    }

    @Test
    fun `one-shot slot question reopens the mic once after it is spoken`() = runTest(dispatcher) {
        val timerSlot = SlotSpec(name = "duration", promptTemplate = "How long would you like the timer for?")
        var slotOpen = false
        every { slotFillerManager.startSlotFill(any(), any()) } answers { slotOpen = true }
        every { slotFillerManager.pendingRequestFor(any()) } answers {
            if (slotOpen) {
                PendingSlotRequest(intentName = "set_timer", existingParams = emptyMap(), missingSlot = timerSlot)
            } else {
                null
            }
        }
        every { quickIntentRouter.route("Set a timer") } returns QuickIntentRouter.RouteResult.NeedsSlot(
            intent = QuickIntentRouter.MatchedIntent(intentName = "set_timer", params = emptyMap()),
            missingSlot = timerSlot,
        )
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Command) } returns
            VoiceInputStartResult.Started(1L)

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Set a timer", captureSessionId = 1L))
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("How long would you like the timer for?"))
        advanceUntilIdle()
        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.Command) }

        // The question finished: the one-shot mic reopens for the slot answer, exactly once.
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
    }

    @Test
    fun `back-and-forth voice re-arms listening after spoken reply playback stops`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Hello loop") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Hello loop")

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startBackAndForthVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Hello loop", captureSessionId = 1L))
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Hi back"))
        advanceUntilIdle()

        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertEquals("You: Hello loop\nJandal: Hi back", viewModel.getConversationAsText())
        assertEquals(ChatViewModel.VoiceCaptureState.Listening(), viewModel.voiceCaptureState.value)
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
        coVerify(exactly = 1) {
            voiceOutputController.openStreamingSession(any())
        }
        assertEquals(listOf("Hi back." to true), streamedChunks)
    }

    @Test
    fun `back-and-forth voice re-arms when playback completes without speaking started`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Hello silent loop") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Hello silent loop")

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startBackAndForthVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Hello silent loop", captureSessionId = 1L))
        advanceUntilIdle()

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertEquals("You: Hello silent loop\nJandal: Hi back", viewModel.getConversationAsText())
        assertEquals(ChatViewModel.VoiceCaptureState.Listening(), viewModel.voiceCaptureState.value)
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
    }

    @Test
    fun `back-and-forth stop during playback resumes listening`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Hello stop") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Hello stop")
        coEvery { voiceOutputController.speak(any()) } returns VoiceOutputResult.Spoken
        val coordinator = SpeechStopCoordinator(voiceOutputController)
        coordinator.observe(backgroundScope)

        val viewModel = createViewModel(speechStopCoordinator = coordinator)
        advanceUntilIdle()

        viewModel.startBackAndForthVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Hello stop", captureSessionId = 1L))
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Hi back"))
        advanceUntilIdle()
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }

        assertTrue(coordinator.requestStop())
        advanceUntilIdle()

        verify(atLeast = 1) { voiceOutputController.stop() }
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
        assertEquals(ChatViewModel.VoiceCaptureState.Listening(), viewModel.voiceCaptureState.value)
    }

    @Test
    fun `back-and-forth volume-key stop before the reply starts re-arms listening exactly once`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Hello early stop") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Hello early stop")
        every { voiceOutputController.replyAccepted } returns MutableStateFlow(true)
        val coordinator = SpeechStopCoordinator(voiceOutputController)
        coordinator.observe(backgroundScope)

        val viewModel = createViewModel(speechStopCoordinator = coordinator)
        advanceUntilIdle()

        viewModel.startBackAndForthVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Hello early stop", captureSessionId = 1L))
        advanceUntilIdle()
        coVerify(exactly = 1) { voiceOutputController.openStreamingSession(any()) }
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }

        assertTrue(coordinator.requestStop())
        advanceUntilIdle()

        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
        assertEquals(ChatViewModel.VoiceCaptureState.Listening(), viewModel.voiceCaptureState.value)
    }

    @Test
    fun `stop during generation re-arms only after generation completes`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Hello generating") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Hello generating")
        coEvery { voiceOutputController.speak(any()) } returns VoiceOutputResult.Spoken
        val generating = MutableStateFlow(false)
        every { inferenceEngine.isGenerating } returns generating
        val coordinator = SpeechStopCoordinator(voiceOutputController)
        coordinator.observe(backgroundScope)

        val viewModel = createViewModel(speechStopCoordinator = coordinator)
        advanceUntilIdle()

        viewModel.startBackAndForthVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Hello generating", captureSessionId = 1L))
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Hi back"))
        advanceUntilIdle()

        generating.value = true
        assertTrue(coordinator.requestStop())
        advanceUntilIdle()
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }

        generating.value = false
        advanceUntilIdle()
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
    }

    @Test
    fun `volume stop in the streamed release window re-arms once after generation and does not re-speak`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        every { voiceOutputController.replyAccepted } returns MutableStateFlow(true)
        coEvery { voiceOutputController.openPreSynthesisedSession(any()) } returns voiceHeldSession
        every { voiceHeldSession.playbackStarted } returns false
        every { voiceHeldSession.playbackEnded } returns false
        val generating = MutableStateFlow(false)
        every { inferenceEngine.isGenerating } returns generating
        val gate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            generating.value = true
            emit(GenerationResult.Token("The first sentence here is long enough to stand alone. The "))
            gate.await()
            emit(GenerationResult.Token("second sentence follows after it and is spoken last."))
            emit(GenerationResult.Complete(durationMs = 1L))
            generating.value = false
        }
        val coordinator = SpeechStopCoordinator(voiceOutputController)
        coordinator.observe(backgroundScope)
        val viewModel = createViewModel(speechStopCoordinator = coordinator)
        advanceUntilIdle()

        viewModel.startBackAndForthVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        coVerify(exactly = 1) { voiceHeldSession.release(any()) }

        assertTrue(coordinator.requestStop())
        advanceUntilIdle()
        coVerify(atLeast = 1) { voiceHeldSession.cancel() }
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }

        gate.complete(Unit)
        advanceUntilIdle()
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
        coVerify(exactly = 0) { voiceOutputController.openStreamingSession(any()) }
        coVerify(exactly = 0) { voiceOutputController.speak(any()) }

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
    }

    @Test
    fun `stop for another screen's playback does not re-arm listening here`() = runTest(dispatcher) {
        val coordinator = SpeechStopCoordinator(voiceOutputController)
        coordinator.observe(backgroundScope)

        val viewModel = createViewModel(speechStopCoordinator = coordinator)
        advanceUntilIdle()

        viewModel.startBackAndForthVoiceInput()
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Other screen reply"))
        advanceUntilIdle()

        assertTrue(coordinator.requestStop())
        advanceUntilIdle()

        verify(atLeast = 1) { voiceOutputController.stop() }
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
    }

    @Test
    fun `stopVoiceOutput prevents speaking stopped from restarting back-and-forth capture`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Stop speaking") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Stop speaking")
        val speakGate = CompletableDeferred<Unit>()
        coEvery { voiceStreamingSession.append(any(), any()) } coAnswers {
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Hi back"))
            speakGate.await()
            VoiceOutputResult.Spoken
        }

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startBackAndForthVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Stop speaking", captureSessionId = 1L))
        runCurrent()

        viewModel.stopVoiceOutput()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        speakGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
        verify(atLeast = 1) { voiceOutputController.stop() }
    }

    @Test
    fun `speaker button state stays active until playback stops`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.speakMessage("assistant-1", "Hello there")
        advanceUntilIdle()

        assertEquals("assistant-1", viewModel.speakingMessageId.value)

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertNull(viewModel.speakingMessageId.value)
    }

    @Test
    fun `home stop cancels read-aloud speech and clears the speaker state`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.speakMessage("assistant-1", "Hello there")
        advanceUntilIdle()
        assertEquals("assistant-1", viewModel.speakingMessageId.value)

        clearMocks(voiceOutputController, answers = false)
        viewModel.onScreenStopped(screenOff = false)
        advanceUntilIdle()

        verify(atLeast = 1) { voiceOutputController.stop() }
        assertNull(viewModel.speakingMessageId.value)
        assertEquals(ChatViewModel.VoicePlaybackState.Idle, viewModel.voicePlaybackState.value)
    }

    @Test
    fun `initial voice query submitted after Home is sent as text and not spoken`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("Once upon a time there was a dog. "),
            GenerationResult.Complete(durationMs = 1L),
        )
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onScreenStopped(screenOff = false)
        clearMocks(voiceOutputController, answers = false)
        viewModel.submitInitialQueryIfNeeded("Tell me a story", speakResponse = true)
        advanceUntilIdle()

        verify(atLeast = 1) { inferenceEngine.generate(any()) }
        coVerify(exactly = 0) { voiceOutputController.openStreamingSession(any()) }
        coVerify(exactly = 0) { voiceOutputController.speak(any()) }
    }

    @Test
    fun `quick-action hold is released only after the chat turn takes its own hold`() = runTest(dispatcher) {
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("Once upon a time there was a dog. "),
            GenerationResult.Complete(durationMs = 1L),
        )
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.submitInitialQueryIfNeeded("Tell me a story", speakResponse = true, quickActionHoldSeq = 7)
        advanceUntilIdle()

        verifyOrder {
            InferenceGenerationService.holdForAcceptedReply()
            InferenceGenerationService.endVoiceHandoff(7)
        }
    }

    @Test
    fun `quick-action hold is released when its query is blank and no turn starts`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.submitInitialQueryIfNeeded("   ", quickActionHoldSeq = 7)
        advanceUntilIdle()

        verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(7) }
    }

    @Test
    fun `screen-off stop keeps read-aloud speech playing`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.speakMessage("assistant-1", "Hello there")
        advanceUntilIdle()
        clearMocks(voiceOutputController, answers = false)

        viewModel.onScreenStopped(screenOff = true)
        advanceUntilIdle()

        verify(exactly = 0) { voiceOutputController.stop() }
        assertEquals("assistant-1", viewModel.speakingMessageId.value)
    }

    @Test
    fun `stopVoiceInput clears the back-and-forth loop before a pending re-arm`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Stop listening") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Stop listening")
        val speakGate = CompletableDeferred<Unit>()
        coEvery { voiceStreamingSession.append(any(), any()) } coAnswers {
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Hi back"))
            speakGate.await()
            VoiceOutputResult.Spoken
        }

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startBackAndForthVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Stop listening", captureSessionId = 1L))
        runCurrent()

        viewModel.stopVoiceInput()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        speakGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
        verify(exactly = 0) { voiceInputController.stopListening() }
    }

    @Test
    fun `voice weather not now terminates back-and-forth turn without assistant response`() = runTest(dispatcher) {
        val input = "What's the weather"
        val weatherSkill = object : Skill {
            override val name = "get_weather"
            override val description = "Get weather"
            override val schema = SkillSchema()

            override suspend fun execute(call: com.kernel.ai.core.skills.SkillCall): SkillResult =
                SkillResult.CapabilityRequired(
                    capabilityKey = CapabilityKey.WeatherCurrentLocation,
                    skillName = name,
                )
        }
        every { quickIntentRouter.route(input) } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_weather",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("get_weather") } returns weatherSkill

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startBackAndForthVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, input, captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals(
            ChatViewModel.VoiceCaptureState.Processing(input),
            viewModel.voiceCaptureState.value,
        )
        assertEquals(ChatViewModel.VoiceMode.BackAndForth, viewModel.voiceMode.value)
        assertEquals(ChatViewModel.WeatherLocationState(), viewModel.weatherLocationState.value)

        voiceInputEvents.emit(VoiceInputEvent.ListeningStopped(VoiceCaptureMode.Dictation, 1L, cancelled = true))
        advanceUntilIdle()
        assertEquals(
            ChatViewModel.VoiceCaptureState.Processing(input),
            viewModel.voiceCaptureState.value,
        )

        viewModel.dismissWeatherLocationDialog()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        assertNull(viewModel.voiceMode.value)
        assertNull(viewModel.weatherLocationState.value)
        assertEquals("You: $input", viewModel.getConversationAsText())
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
        verify(exactly = 0) { voiceInputController.stopListening() }
    }

    @Test
    fun `voice weather named-place fallback terminates turn and keeps typing guidance`() = runTest(dispatcher) {
        val input = "What's the weather"
        val weatherSkill = object : Skill {
            override val name = "get_weather"
            override val description = "Get weather"
            override val schema = SkillSchema()

            override suspend fun execute(call: com.kernel.ai.core.skills.SkillCall): SkillResult =
                SkillResult.CapabilityRequired(
                    capabilityKey = CapabilityKey.WeatherCurrentLocation,
                    skillName = name,
                )
        }
        every { quickIntentRouter.route(input) } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_weather",
                    params = emptyMap(),
                ),
            )
        every { skillRegistry.get("get_weather") } returns weatherSkill

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, input, captureSessionId = 1L))
        advanceUntilIdle()

        val errorState = async {
            viewModel.uiState.first { state ->
                state is ChatUiState.Ready && state.error != null
            } as ChatUiState.Ready
        }
        viewModel.onWeatherLocationTypePlace()
        advanceUntilIdle()

        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        assertNull(viewModel.voiceMode.value)
        assertNull(viewModel.weatherLocationState.value)
        assertEquals(
            "Type a place name in the chat input, like \"weather in Tokyo\".",
            errorState.await().error,
        )
        assertEquals("You: $input", viewModel.getConversationAsText())
        verify(exactly = 0) { voiceInputController.stopListening() }
    }

    @Test
    fun `hand-off note is shown and a handed-off chat capture is not silently retried`() = runTest(dispatcher) {
        // Posted while the start ran (start-time fallback): only the replay can deliver it.
        voiceInputNotices.emit(
            VoiceNotice(1L, "Android speech isn't available on this phone right now. Using the offline speech model for this request."),
        )
        val viewModel = createViewModel()
        advanceUntilIdle()

        val noteState = async {
            viewModel.uiState.first { state ->
                state is ChatUiState.Ready &&
                    state.error ==
                    "Android speech isn't available on this phone right now. Using the offline speech model for this request."
            }
        }
        viewModel.startVoiceInput()
        advanceUntilIdle()
        noteState.await()

        val errorState = async {
            viewModel.uiState.first { state ->
                state is ChatUiState.Ready && state.error?.startsWith("I didn't catch anything") == true
            }
        }
        voiceInputEvents.emit(
            VoiceInputEvent.Error(VoiceCaptureMode.Dictation, "I didn't catch anything", captureSessionId = 1L),
        )
        advanceUntilIdle()
        errorState.await()

        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
    }

    @Test
    fun `#2944 room noise that ends in a silent offline listen gets the usual re-prompt`() = runTest(dispatcher) {
        every { slotFillerManager.pendingRequestFor(any()) } returns null
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()
        voiceInputNotices.emit(VoiceNotice(1L, "Android speech stopped responding."))
        advanceUntilIdle()

        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.Dictation,
                message = "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        advanceUntilIdle()

        coVerify(exactly = 1) {
            voiceOutputController.speak(match { it.text.startsWith("Sorry, I didn't catch that") })
        }
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
    }

    @Test
    fun `silent chat capture is retried once then shows no speech heard`() = runTest(dispatcher) {
        // No slot is pending: the real SlotFillerManager returns null, so the generic re-prompt is spoken.
        every { slotFillerManager.pendingRequestFor(any()) } returns null
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()

        // First silence re-opens the mic once (#790), like any command capture.
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.Dictation,
                message = "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        advanceUntilIdle()
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
        coVerify(exactly = 1) {
            voiceOutputController.speak(match { it.text == "Sorry, I didn't catch that. Please try again." })
        }
        coVerifyOrder {
            voiceOutputController.speak(match { it.text == "Sorry, I didn't catch that. Please try again." })
            voiceInputController.startListening(VoiceCaptureMode.Dictation)
        }

        val errorState = async {
            viewModel.uiState.first { state ->
                state is ChatUiState.Ready && state.error?.startsWith("No speech heard. Try again.") == true
            }
        }
        // Second silence: the budget is spent, so the error surfaces and the mic stays closed.
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.Dictation,
                message = "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        advanceUntilIdle()
        errorState.await()

        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
    }

    @Test
    fun `silence while a slot is pending re-asks the slot question twice then ends the question`() = runTest(dispatcher) {
        every { slotFillerManager.pendingRequestFor("conv-existing") } returns PendingSlotRequest(
            intentName = "set_timer",
            existingParams = emptyMap(),
            missingSlot = SlotSpec(name = "duration", promptTemplate = "For how long?"),
        )
        val question = PendingSlotRequest(
            intentName = "set_timer",
            existingParams = emptyMap(),
            missingSlot = SlotSpec(name = "duration", promptTemplate = "For how long?"),
        )
        every { slotFillerManager.hasPendingFor("conv-existing") } returns true
        every { slotFillerManager.consumesReplyOrDropsQuestion("conv-existing", any()) } returns true
        every { slotFillerManager.onMissedReply("conv-existing") } returnsMany listOf(
            SlotFillResult.NeedsMore(question),
            SlotFillResult.NeedsMore(question),
            SlotFillResult.Cancelled(SLOT_LEFT_REPLY),
        )
        // A pending slot makes the chat mic start a Command capture (slot replies stay Command).
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Command) } returns
            VoiceInputStartResult.Started(1L)
        val reask = "Sorry, I didn't catch that. For how long?"
        val silence = VoiceInputEvent.Error(
            mode = VoiceCaptureMode.Command,
            message = "No speech heard. Try again.",
            captureSessionId = 1L,
            category = NO_SPEECH_WINDOW_EXHAUSTED,
        )
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()

        // First silence: the pending slot question is re-asked, then the mic reopens.
        voiceInputEvents.emit(silence)
        advanceUntilIdle()
        coVerifyOrder {
            voiceOutputController.speak(match { it.text == reask })
            voiceInputController.startListening(VoiceCaptureMode.Command)
        }
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Command) }

        // Second silence: the second re-ask (#2413: one cap per question, typed and voice alike).
        voiceInputEvents.emit(silence)
        advanceUntilIdle()
        coVerify(exactly = 3) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        coVerify(exactly = 2) { voiceOutputController.speak(match { it.text == reask }) }

        // Third silence: the shared cap ends the question quietly (#2413). The mic stays closed and no error surfaces.
        voiceInputEvents.emit(silence)
        advanceUntilIdle()

        coVerify(exactly = 3) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        coVerify(exactly = 2) { voiceOutputController.speak(match { it.text == reask }) }
        coVerify(exactly = 1) { voiceOutputController.speak(match { it.text == SLOT_LEFT_REPLY }) }
        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
    }

    @Test
    fun `silence after an apologised slot question speaks one apology (#2416)`() = runTest(dispatcher) {
        // A non-answer already stored the apology in the question, so the silent re-ask must not add another.
        val apologised = PendingSlotRequest(
            intentName = "set_alarm",
            existingParams = emptyMap(),
            missingSlot = SlotSpec(name = "time_of_day", promptTemplate = "Sorry, I didn't catch that. Morning or evening?"),
        )
        every { slotFillerManager.hasPendingFor("conv-existing") } returns true
        every { slotFillerManager.consumesReplyOrDropsQuestion("conv-existing", any()) } returns true
        every { slotFillerManager.pendingRequestFor("conv-existing") } returns apologised
        every { slotFillerManager.onMissedReply("conv-existing") } returns SlotFillResult.NeedsMore(apologised.withMiss()!!)
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Command) } returns
            VoiceInputStartResult.Started(1L)
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()

        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.Command,
                message = "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        advanceUntilIdle()

        coVerify(exactly = 1) {
            voiceOutputController.speak(match { it.text == "Sorry, I didn't catch that. Morning or evening?" })
        }
        coVerify(exactly = 0) {
            voiceOutputController.speak(match { it.text.split("Sorry").size > 2 })
        }
    }

    @Test
    fun `a silence re-ask that never starts keeps the mic closed and shows the silence error`() = runTest(dispatcher) {
        every { slotFillerManager.pendingRequestFor("conv-existing") } returns PendingSlotRequest(
            intentName = "set_timer",
            existingParams = emptyMap(),
            missingSlot = SlotSpec(name = "duration", promptTemplate = "For how long?"),
        )
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Command) } returns
            VoiceInputStartResult.Started(1L)
        // The re-ask is accepted but never reports SpeakingStarted, so the mic must not reopen (#2241).
        coEvery { voiceOutputController.speak(any()) } returns VoiceOutputResult.Spoken
        val silence = VoiceInputEvent.Error(
            mode = VoiceCaptureMode.Command,
            message = "No speech heard. Try again.",
            captureSessionId = 1L,
            category = NO_SPEECH_WINDOW_EXHAUSTED,
        )
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()

        // Subscribe before the silence so the state flow emits the error that follows it.
        val errorState = async {
            viewModel.uiState.first { state ->
                state is ChatUiState.Ready && state.error?.startsWith("No speech heard. Try again.") == true
            }
        }
        voiceInputEvents.emit(silence)
        advanceUntilIdle()

        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        errorState.await()
    }

    @Test
    fun `a silence re-ask keeps the mic closed until its delayed stop arrives`() = runTest(dispatcher) {
        every { slotFillerManager.pendingRequestFor("conv-existing") } returns PendingSlotRequest(
            intentName = "set_timer",
            existingParams = emptyMap(),
            missingSlot = SlotSpec(name = "duration", promptTemplate = "For how long?"),
        )
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Command) } returns
            VoiceInputStartResult.Started(1L)
        coEvery { voiceOutputController.speak(any()) } coAnswers {
            val text = firstArg<VoiceSpeakRequest>().text
            if (text.startsWith("Sorry, I didn't catch that.")) {
                voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(text))
            }
            VoiceOutputResult.Spoken
        }
        val silence = VoiceInputEvent.Error(
            mode = VoiceCaptureMode.Command,
            message = "No speech heard. Try again.",
            captureSessionId = 1L,
            category = NO_SPEECH_WINDOW_EXHAUSTED,
        )
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()

        voiceInputEvents.emit(silence)
        runCurrent()
        advanceTimeBy(5_000)
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Command) }
    }

    @Test
    fun `the re-ask capture opens REASK_CAPTURE_DELAY_MS after its playback stops (#2508)`() = runTest(dispatcher) {
        every { slotFillerManager.hasPendingFor("conv-existing") } returns true
        every { slotFillerManager.consumesReplyOrDropsQuestion("conv-existing", any()) } returns true
        every { slotFillerManager.pendingRequestFor("conv-existing") } returns PendingSlotRequest(
            intentName = "set_timer",
            existingParams = emptyMap(),
            missingSlot = SlotSpec(name = "duration", promptTemplate = "For how long?"),
        )
        every { slotFillerManager.onMissedReply("conv-existing") } returns SlotFillResult.NeedsMore(
            PendingSlotRequest(
                intentName = "set_timer",
                existingParams = emptyMap(),
                missingSlot = SlotSpec(name = "duration", promptTemplate = "For how long?"),
            ),
        )
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Command) } returns
            VoiceInputStartResult.Started(1L)
        coEvery { voiceOutputController.speak(any()) } coAnswers {
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(firstArg<VoiceSpeakRequest>().text))
            VoiceOutputResult.Spoken
        }
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()

        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.Command,
                message = "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        runCurrent()
        // Playback is still running: the mic stays closed.
        advanceTimeBy(5_000)
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        advanceTimeBy(REASK_CAPTURE_DELAY_MS - 1)
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }

        advanceTimeBy(1)
        runCurrent()
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Command) }
    }

    @Test
    fun `a transcript that echoes the re-ask is silence and never reaches the model (#2508)`() = runTest(dispatcher) {
        every { slotFillerManager.hasPendingFor("conv-existing") } returns true
        every { slotFillerManager.consumesReplyOrDropsQuestion("conv-existing", any()) } returns true
        every { slotFillerManager.pendingRequestFor("conv-existing") } returns PendingSlotRequest(
            intentName = "set_timer",
            existingParams = emptyMap(),
            missingSlot = SlotSpec(name = "duration", promptTemplate = "For how long?"),
        )
        every { slotFillerManager.onMissedReply("conv-existing") } returns SlotFillResult.NeedsMore(
            PendingSlotRequest(
                intentName = "set_timer",
                existingParams = emptyMap(),
                missingSlot = SlotSpec(name = "duration", promptTemplate = "For how long?"),
            ),
        )
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Command) } returns
            VoiceInputStartResult.Started(1L)
        coEvery { voiceOutputController.speak(any()) } coAnswers {
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(firstArg<VoiceSpeakRequest>().text))
            VoiceOutputResult.Spoken
        }
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()

        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.Command,
                message = "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(REASK_CAPTURE_DELAY_MS)
        runCurrent()

        // The reopened mic hears the re-ask back. It counts as silence: the question is re-asked, nothing is sent.
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Command, "Sorry", captureSessionId = 1L))
        advanceUntilIdle()

        verify(exactly = 2) { slotFillerManager.onMissedReply("conv-existing") }
        coVerify(exactly = 2) {
            voiceOutputController.speak(match { it.text == "Sorry, I didn't catch that. For how long?" })
        }
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `an echo that only arrives as a partial before the mic stops is silence too (#2508)`() = runTest(dispatcher) {
        every { slotFillerManager.hasPendingFor("conv-existing") } returns true
        every { slotFillerManager.consumesReplyOrDropsQuestion("conv-existing", any()) } returns true
        every { slotFillerManager.pendingRequestFor("conv-existing") } returns PendingSlotRequest(
            intentName = "set_timer",
            existingParams = emptyMap(),
            missingSlot = SlotSpec(name = "duration", promptTemplate = "For how long?"),
        )
        every { slotFillerManager.onMissedReply("conv-existing") } returns SlotFillResult.NeedsMore(
            PendingSlotRequest(
                intentName = "set_timer",
                existingParams = emptyMap(),
                missingSlot = SlotSpec(name = "duration", promptTemplate = "For how long?"),
            ),
        )
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Command) } returns
            VoiceInputStartResult.Started(1L)
        coEvery { voiceOutputController.speak(any()) } coAnswers {
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(firstArg<VoiceSpeakRequest>().text))
            VoiceOutputResult.Spoken
        }
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()

        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.Command,
                message = "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(REASK_CAPTURE_DELAY_MS)
        runCurrent()

        // The reopened mic only ever produced a partial echo, then stopped without a final transcript.
        voiceInputEvents.emit(VoiceInputEvent.PartialTranscript(VoiceCaptureMode.Command, "Sorry", captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStopped(VoiceCaptureMode.Command, captureSessionId = 1L))
        advanceUntilIdle()

        verify(exactly = 2) { slotFillerManager.onMissedReply("conv-existing") }
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a re-ask echo does not outlive its owned capture (#2508)`() = runTest(dispatcher) {
        every { slotFillerManager.hasPendingFor("conv-existing") } returns true
        every { slotFillerManager.consumesReplyOrDropsQuestion("conv-existing", any()) } returns true
        every { slotFillerManager.pendingRequestFor("conv-existing") } returns PendingSlotRequest(
            intentName = "set_timer",
            existingParams = emptyMap(),
            missingSlot = SlotSpec(name = "duration", promptTemplate = "For how long?"),
        )
        every { slotFillerManager.onMissedReply("conv-existing") } returns SlotFillResult.NeedsMore(
            PendingSlotRequest(
                intentName = "set_timer",
                existingParams = emptyMap(),
                missingSlot = SlotSpec(name = "duration", promptTemplate = "For how long?"),
            ),
        )
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Command) } returns
            VoiceInputStartResult.Started(1L)
        coEvery { voiceOutputController.speak(any()) } coAnswers {
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(firstArg<VoiceSpeakRequest>().text))
            VoiceOutputResult.Spoken
        }
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()

        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.Command,
                message = "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(REASK_CAPTURE_DELAY_MS)
        runCurrent()

        // The re-ask capture stops with nothing heard: its echo prompt is cleared at the owned stop.
        voiceInputEvents.emit(VoiceInputEvent.ListeningStopped(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()

        // A later transcript is no longer judged as an echo of the old re-ask. It is submitted as a reply.
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Command, "Sorry", captureSessionId = 1L))
        advanceUntilIdle()

        verify(exactly = 1) { slotFillerManager.onMissedReply("conv-existing") }
    }

    // ── #2526: the re-ask echo guard is cleared on prime and reply, and message bodies are exempt ─────────

    /** A pending slot question on the chat mic. Its silent re-asks come back as [question]. */
    private fun stubPendingSlotForEcho(
        question: PendingSlotRequest,
        startMode: VoiceCaptureMode = VoiceCaptureMode.Command,
    ) {
        every { slotFillerManager.hasPendingFor("conv-existing") } returns true
        every { slotFillerManager.consumesReplyOrDropsQuestion("conv-existing", any()) } returns true
        every { slotFillerManager.pendingRequestFor("conv-existing") } returns question
        every { slotFillerManager.onMissedReply("conv-existing") } returns SlotFillResult.NeedsMore(question)
        every { slotFillerManager.onUserReply(any(), any(), any(), any()) } returns SlotFillResult.NeedsMore(question)
        coEvery { voiceInputController.startListening(startMode) } returns
            VoiceInputStartResult.Started(1L)
        coEvery { voiceOutputController.speak(any()) } coAnswers {
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(firstArg<VoiceSpeakRequest>().text))
            VoiceOutputResult.Spoken
        }
    }

    /** One silent capture on the pending slot, then its re-ask finishes playing: the echo is armed, the mic reopens. */
    private suspend fun TestScope.silenceOncePendingSlot() {
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.Command,
                message = "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        advanceTimeBy(REASK_CAPTURE_DELAY_MS)
        runCurrent()
    }

    @Test
    fun `a send_sms message reply is never an echo, so the words reach the slot (#2526)`() = runTest(dispatcher) {
        val messageQuestion = PendingSlotRequest(
            intentName = "send_sms",
            existingParams = mapOf("recipient" to "Sarah"),
            missingSlot = SlotSpec(name = "message", promptTemplate = "What would you like to say to Sarah?"),
        )
        stubPendingSlotForEcho(messageQuestion, VoiceCaptureMode.SlotReply)

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()
        silenceOncePendingSlot()
        // This transcript echoes the re-ask (four words in a row of its prompt), but a message body is dictated text.
        voiceInputEvents.emit(
            VoiceInputEvent.Transcript(VoiceCaptureMode.SlotReply, "would you like to come over", captureSessionId = 1L),
        )
        advanceUntilIdle()

        verify(exactly = 1) {
            slotFillerManager.onUserReply("conv-existing", "would you like to come over", any(), any())
        }
        verify(exactly = 1) { slotFillerManager.onMissedReply("conv-existing") }
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    // #2877: the words of an unfinished free-text answer are neither saved nor put in the text box; the question is asked again.
    @Test
    fun `an unfinished free-text answer re-asks the question and saves nothing (#2877)`() = runTest(dispatcher) {
        val question = PendingSlotRequest(
            intentName = "add_reminder",
            existingParams = emptyMap(),
            missingSlot = SlotSpec(name = "item", promptTemplate = "What would you like me to remind you about?"),
        )
        stubPendingSlotForEcho(question, VoiceCaptureMode.SlotReply)
        val marks = mutableListOf<Boolean>()
        coEvery { voiceInputController.startListening(VoiceCaptureMode.SlotReply) } coAnswers {
            marks += kotlin.coroutines.coroutineContext[com.kernel.ai.core.voice.FreeTextAnswer] != null
            VoiceInputStartResult.Started(1L)
        }

        val viewModel = createViewModel()
        val ui = launch { viewModel.uiState.collect {} }
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.SlotReply,
                message = "Android speech recognition stopped responding before it returned a result.",
                captureSessionId = 1L,
                category = com.kernel.ai.core.voice.NATIVE_STALLED_AFTER_SPEECH,
                heardText = "Check the test",
            ),
        )
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        coVerify(exactly = 1) {
            voiceOutputController.speak(
                match { it.text == "Sorry, I didn't catch that. What would you like me to remind you about?" },
            )
        }
        assertEquals(listOf(true, true), marks)
        assertEquals("", inputTextOf(viewModel))
        verify(exactly = 0) { slotFillerManager.onUserReply(any(), any(), any(), any()) }
        ui.cancel()
    }

    // #2877: a stalled command. The selector leaves the words on the error only when they are a call for help.
    @Test
    fun `a call for help in a stalled command opens the dialler once and the mic stays closed (#2877)`() = runTest(dispatcher) {
        every { quickIntentRouter.emergencyCallInCutWords("call 111", any()) } returns
            QuickIntentRouter.MatchedIntent("make_call", mapOf("contact" to "111", QuickIntentRouter.DIALLER_ONLY to "true"))
        every { quickIntentRouter.route("call 111") } returns
            QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("make_call", mapOf("contact" to "111")))
        val calls = mutableListOf<Map<String, String>>()
        val skill = mockk<Skill>()
        every { skill.name } returns "make_call"
        coEvery { skill.execute(any()) } coAnswers {
            calls += firstArg<SkillCall>().arguments
            SkillResult.DirectReply("Press call to ring 111.")
        }
        every { skillRegistry.get("make_call") } returns skill
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()
        assertTrue(heardCallForHelpGate.isCallForHelp("call 111", 1L))
        assertFalse(heardCallForHelpGate.isCallForHelp("call mum", 1L))

        voiceInputEvents.emit(noMatchAfter("call 111").copy(category = com.kernel.ai.core.voice.NATIVE_STALLED_AFTER_SPEECH))
        voiceInputEvents.emit(VoiceInputEvent.ListeningStopped(VoiceCaptureMode.Dictation, 1L))
        advanceUntilIdle()

        assertEquals(listOf(mapOf("contact" to "111", "dialler_only" to "true")), calls)
        coVerify(exactly = 1) { voiceInputController.startListening(any()) }
    }

    // #2877: "call 111" to the reminder question, then a stall. The gate stops the hand-off, and the screen opens the dialler.
    @Test
    fun `a call for help in an unfinished free-text answer opens the dialler and saves nothing (#2877)`() = runTest(dispatcher) {
        stubPendingSlotForEcho(
            PendingSlotRequest(
                intentName = "add_reminder",
                existingParams = emptyMap(),
                missingSlot = SlotSpec(name = "item", promptTemplate = "What would you like me to remind you about?"),
            ),
            VoiceCaptureMode.SlotReply,
        )
        every { quickIntentRouter.emergencyCallInCutWords("call 111", "item") } returns
            QuickIntentRouter.MatchedIntent("make_call", mapOf("contact" to "111", QuickIntentRouter.DIALLER_ONLY to "true"))
        every { quickIntentRouter.route("call 111") } returns
            QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("make_call", mapOf("contact" to "111")))
        val calls = mutableListOf<Map<String, String>>()
        val skill = mockk<Skill>()
        every { skill.name } returns "make_call"
        coEvery { skill.execute(any()) } coAnswers {
            calls += firstArg<SkillCall>().arguments
            SkillResult.DirectReply("Press call to ring 111.")
        }
        every { skillRegistry.get("make_call") } returns skill
        val viewModel = createViewModel()
        advanceUntilIdle()
        assertFalse(heardCallForHelpGate.isCallForHelp("call 111", 1L), "no capture of this screen is open")
        viewModel.startVoiceInput()
        advanceUntilIdle()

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

        assertEquals(listOf(mapOf("contact" to "111", "dialler_only" to "true")), calls)
        verify(exactly = 0) { slotFillerManager.onUserReply(any(), any(), any(), any()) }
        verify(exactly = 0) { slotFillerManager.onMissedReply(any()) }
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }

        androidx.lifecycle.ViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(viewModel)
        assertFalse(heardCallForHelpGate.isCallForHelp("call 111", 1L))
    }

    // #2877: an unfinished answer hands over to the offline recogniser; when that hears nothing, the question is asked aloud again.
    @Test
    fun `a free-text question is re-asked when the offline recogniser then hears nothing (#2877)`() = runTest(dispatcher) {
        stubPendingSlotForEcho(
            PendingSlotRequest(
                intentName = "add_reminder",
                existingParams = emptyMap(),
                missingSlot = SlotSpec(name = "item", promptTemplate = "What would you like me to remind you about?"),
            ),
            VoiceCaptureMode.SlotReply,
        )
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()
        voiceInputNotices.emit(VoiceNotice(1L, "Android speech stopped responding."))
        advanceUntilIdle()

        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.SlotReply,
                message = "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        coVerify(exactly = 1) {
            voiceOutputController.speak(
                match { it.text == "Sorry, I didn't catch that. What would you like me to remind you about?" },
            )
        }
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
    }

    @Test
    fun `a send_email body reply is never an echo, so the words reach the slot (#2526)`() = runTest(dispatcher) {
        val bodyQuestion = PendingSlotRequest(
            intentName = "send_email",
            existingParams = mapOf("recipient" to "Sarah"),
            missingSlot = SlotSpec(name = "body", promptTemplate = "What would you like to say about the email?"),
        )
        stubPendingSlotForEcho(bodyQuestion, VoiceCaptureMode.SlotReply)

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()
        silenceOncePendingSlot()
        voiceInputEvents.emit(
            VoiceInputEvent.Transcript(VoiceCaptureMode.SlotReply, "would you like to come over", captureSessionId = 1L),
        )
        advanceUntilIdle()

        verify(exactly = 1) {
            slotFillerManager.onUserReply("conv-existing", "would you like to come over", any(), any())
        }
        verify(exactly = 1) { slotFillerManager.onMissedReply("conv-existing") }
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a speaker-button reply cancels a pending silence retry so the mic stays closed`() = runTest(dispatcher) {
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Dictation) } returns
            VoiceInputStartResult.Started(1L)
        coEvery { voiceOutputController.speak(any()) } coAnswers {
            val text = firstArg<VoiceSpeakRequest>().text
            if (text.startsWith("Sorry, I didn't catch that.")) {
                voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(text))
            }
            VoiceOutputResult.Spoken
        }
        val silence = VoiceInputEvent.Error(
            mode = VoiceCaptureMode.Dictation,
            message = "No speech heard. Try again.",
            captureSessionId = 1L,
            category = NO_SPEECH_WINDOW_EXHAUSTED,
        )
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()

        voiceInputEvents.emit(silence)
        runCurrent()
        viewModel.speakMessage("assistant-1", "Hello there")
        advanceTimeBy(RETRY_PROMPT_PLAYBACK_SAFETY_MS + 1_000)
        advanceUntilIdle()

        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
    }

    @Test
    fun `typed text cancels a pending silence retry so the mic stays closed`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Hello there") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Hello there")
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Dictation) } returns
            VoiceInputStartResult.Started(1L)
        coEvery { voiceOutputController.speak(any()) } coAnswers {
            val text = firstArg<VoiceSpeakRequest>().text
            if (text.startsWith("Sorry, I didn't catch that.")) {
                voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(text))
            }
            VoiceOutputResult.Spoken
        }
        val silence = VoiceInputEvent.Error(
            mode = VoiceCaptureMode.Dictation,
            message = "No speech heard. Try again.",
            captureSessionId = 1L,
            category = NO_SPEECH_WINDOW_EXHAUSTED,
        )
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()

        voiceInputEvents.emit(silence)
        runCurrent()
        viewModel.onInputChanged("Hello there")
        viewModel.sendMessage()
        advanceTimeBy(RETRY_PROMPT_PLAYBACK_SAFETY_MS + 1_000)
        advanceUntilIdle()

        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
    }

    @Test
    fun `speaker-button reply ends a pending Chat loop retry and clears voice mode`() = runTest(dispatcher) {
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Dictation) } returns
            VoiceInputStartResult.Started(1L)
        coEvery { voiceOutputController.speak(any()) } coAnswers {
            val text = firstArg<VoiceSpeakRequest>().text
            if (text.startsWith("Sorry, I didn't catch that.")) {
                voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(text))
            }
            VoiceOutputResult.Spoken
        }
        val silence = VoiceInputEvent.Error(
            mode = VoiceCaptureMode.Dictation,
            message = "No speech heard. Try again.",
            captureSessionId = 1L,
            category = NO_SPEECH_WINDOW_EXHAUSTED,
        )
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startBackAndForthVoiceInput()
        advanceUntilIdle()

        voiceInputEvents.emit(silence)
        runCurrent()
        assertEquals(ChatViewModel.VoiceMode.BackAndForth, viewModel.voiceMode.value)
        viewModel.speakMessage("assistant-1", "Hello there")
        advanceUntilIdle()

        assertNull(viewModel.voiceMode.value, "a cancelled retry must not leave Chat Loop armed")
    }

    @Test
    fun `a completed back-and-forth turn resets the silence retry budget`() = runTest(dispatcher) {
        every { slotFillerManager.pendingRequestFor(any()) } returns null
        every { quickIntentRouter.route("Hello loop") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Hello loop")
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startBackAndForthVoiceInput()
        advanceUntilIdle()
        // Turn 1: silence spends the one retry.
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.Dictation,
                message = "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        advanceUntilIdle()
        // Turn 1 completes: the user speaks, the reply plays, playback stops and the mic re-arms.
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Hello loop", captureSessionId = 1L))
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Hi back"))
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        coVerify(exactly = 3) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }

        // Turn 2: silence gets its own retry instead of ending with the error.
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.Dictation,
                message = "No speech heard. Try again.",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        advanceUntilIdle()
        coVerify(exactly = 4) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
        coVerify(exactly = 2) {
            voiceOutputController.speak(match { it.text == "Sorry, I didn't catch that. Please try again." })
        }
    }

    @Test
    fun `stop phrase in back-and-forth loop ends the session without submitting a message`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startBackAndForthVoiceInput()
        advanceUntilIdle()

        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "stop", captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals("", viewModel.getConversationAsText())
        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        assertEquals(null, viewModel.voiceMode.value)
        verify(exactly = 0) { voiceInputController.stopListening() }
    }

    @Test
    fun `cancel phrase in back-and-forth loop ends the session`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startBackAndForthVoiceInput()
        advanceUntilIdle()

        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "cancel", captureSessionId = 1L))
        advanceUntilIdle()
        assertEquals("", viewModel.getConversationAsText())
    }
    @Test
    fun `ListeningStarted for owned Command session triggers cue player`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Dictation)
        } returns VoiceInputStartResult.Started(1L)
        viewModel.startVoiceInput()
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Dictation, captureSessionId = 1L))
        advanceUntilIdle()
        verify(exactly = 1) { startListeningCuePlayer.playCue(StartListeningCueContext.FOREGROUND) }
    }
    @Test
    fun `ListeningStarted for unowned mode does not trigger cue player`() = runTest(dispatcher) {
        // ChatViewModel is Idle — it owns nothing. An event from an AlertCommand
        // session started elsewhere should be silently ignored.
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 1L))
        advanceUntilIdle()
        verify(exactly = 0) { startListeningCuePlayer.playCue(any()) }
    }

    @Test
    fun `transcript event does not trigger cue`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Dictation)
        } returns VoiceInputStartResult.Started(1L)
        viewModel.startVoiceInput()
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "hello", captureSessionId = 1L))
        advanceUntilIdle()
        verify(exactly = 0) { startListeningCuePlayer.playCue(any()) }
    }

    @Test
    fun `error event does not trigger cue`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Dictation)
        } returns VoiceInputStartResult.Started(1L)
        viewModel.startVoiceInput()
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.Error(VoiceCaptureMode.Dictation, "error", captureSessionId = 1L))
        advanceUntilIdle()
        verify(exactly = 0) { startListeningCuePlayer.playCue(any()) }
    }

    @Test
    fun `stopped event does not trigger cue`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.Dictation)
        } returns VoiceInputStartResult.Started(1L)
        viewModel.startVoiceInput()
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStopped(VoiceCaptureMode.Dictation, captureSessionId = 1L))
        advanceUntilIdle()
        verify(exactly = 0) { startListeningCuePlayer.playCue(any()) }
    }
    @Test
    fun `stop phrase in one-shot mode falls through normally`() = runTest(dispatcher) {
        every { quickIntentRouter.route("stop") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "stop")

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "stop", captureSessionId = 1L))
        advanceUntilIdle()

        // In one-shot mode "stop" is treated as a regular message
        assertTrue(viewModel.getConversationAsText().contains("You: stop"))
    }

    @Test
    fun `non-stop phrase in back-and-forth mode submits normally`() = runTest(dispatcher) {
        every { quickIntentRouter.route("what time is it") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "what time is it")

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startBackAndForthVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "what time is it", captureSessionId = 1L))
        advanceUntilIdle()

        assertTrue(viewModel.getConversationAsText().contains("You: what time is it"))
    }

    @Test
    fun `meal planner activity clears processing transcript and switches to planner status`() = runTest(dispatcher) {
        val workingActivity = MealPlannerActivity(
            title = "Generating meal plan",
            subtitle = "Drafting 5 dinners for 2 people.",
            state = MealPlannerActivityState.WORKING,
        )
        val waitingActivity = MealPlannerActivity(
            title = "Meal plan ready",
            subtitle = "Say 'show current plan' or 'done meal planning'.",
            state = MealPlannerActivityState.WAITING,
        )
        val releaseReply = CompletableDeferred<Unit>()
        every { quickIntentRouter.route("no protein preferences") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "no protein preferences")
        coEvery { mealPlanSessionRepository.hasActiveSessionForConversation("conv-existing") } returns true
        coEvery { mealPlannerCoordinator.activeSessionActivity("conv-existing") } returnsMany listOf(null, waitingActivity)
        coEvery {
            mealPlannerCoordinator.ingestUserMessage(
                conversationId = "conv-existing",
                text = "no protein preferences",
                onPlannerMessage = any(),
                onPlannerActivityChanged = any(),
            )
        } coAnswers {
            @Suppress("UNCHECKED_CAST")
            val onPlannerMessage = invocation.args[2] as (suspend (String) -> Unit)
            @Suppress("UNCHECKED_CAST")
            val onPlannerActivityChanged = invocation.args[3] as (suspend (MealPlannerActivity) -> Unit)
            onPlannerActivityChanged(workingActivity)
            onPlannerMessage("Generating meal plan…")
            releaseReply.await()
            MealPlannerReply("Your meal plan is ready.")
        }

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "no protein preferences", captureSessionId = 1L))
        runCurrent()

        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        assertEquals(workingActivity, viewModel.mealPlannerActivity.value)

        releaseReply.complete(Unit)
        advanceUntilIdle()

        assertEquals(waitingActivity, viewModel.mealPlannerActivity.value)
    }

    @Test
    fun `typed meal planner turn releases its voice hold at turn end`() = runTest(dispatcher) {
        every { quickIntentRouter.route("no protein preferences") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "no protein preferences")
        coEvery { mealPlanSessionRepository.hasActiveSessionForConversation("conv-existing") } returns true
        coEvery {
            mealPlannerCoordinator.ingestUserMessage(
                conversationId = "conv-existing",
                text = "no protein preferences",
                onPlannerMessage = any(),
                onPlannerActivityChanged = any(),
            )
        } returns MealPlannerReply("Your meal plan is ready.")

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("no protein preferences")
        viewModel.sendMessage()
        advanceUntilIdle()

        verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(turnHandoffSeq) }
    }

    @Test
    fun `a Stop during a replacement day ends the planner turn with a reply and no working state`() = runTest(dispatcher) {
        // #2504: the planner's cancel must end the turn with a reply. Before, the planner stayed WORKING and the
        // typing indicator stayed on until the next turn.
        val workingActivity = MealPlannerActivity(
            title = "Generating meal plan",
            subtitle = "Replacing day 2.",
            state = MealPlannerActivityState.WORKING,
        )
        val waitingActivity = MealPlannerActivity(
            title = "Meal plan ready",
            subtitle = "Say 'show current plan' or 'done meal planning'.",
            state = MealPlannerActivityState.WAITING,
        )
        every { quickIntentRouter.route("replace day 2") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "replace day 2")
        coEvery { mealPlanSessionRepository.hasActiveSessionForConversation("conv-existing") } returns true
        coEvery { mealPlannerCoordinator.activeSessionActivity("conv-existing") } returnsMany listOf(null, waitingActivity)
        coEvery {
            mealPlannerCoordinator.ingestUserMessage(
                conversationId = "conv-existing",
                text = "replace day 2",
                onPlannerMessage = any(),
                onPlannerActivityChanged = any(),
            )
        } coAnswers {
            @Suppress("UNCHECKED_CAST")
            val onPlannerActivityChanged = invocation.args[3] as (suspend (MealPlannerActivity) -> Unit)
            onPlannerActivityChanged(workingActivity)
            throw kotlinx.coroutines.CancellationException("one-shot stopped")
        }

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("replace day 2")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertEquals(waitingActivity, viewModel.mealPlannerActivity.value)
        val ready = viewModel.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready
        assertFalse(ready.isPreparingResponse)
        assertEquals("Stopped.", ready.messages.last().content)
    }

    @Test
    fun `voice meal planner reply keeps its voice hold until its speech stops`() = runTest(dispatcher) {
        every { quickIntentRouter.route("no protein preferences") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "no protein preferences")
        coEvery { mealPlanSessionRepository.hasActiveSessionForConversation("conv-existing") } returns true
        coEvery {
            mealPlannerCoordinator.ingestUserMessage(
                conversationId = "conv-existing",
                text = "no protein preferences",
                onPlannerMessage = any(),
                onPlannerActivityChanged = any(),
            )
        } returns MealPlannerReply("Your meal plan is ready.")

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "no protein preferences", captureSessionId = 1L))
        advanceUntilIdle()
        verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(turnHandoffSeq) }

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Your meal plan is ready."))
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(turnHandoffSeq) }
    }

    @Test
    fun `voice chat reply keeps its voice hold until its speech stops`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("A short story for the walk home."),
            GenerationResult.Complete(durationMs = 1L),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(turnHandoffSeq) }

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("A short story for the walk home."))
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(turnHandoffSeq) }
    }

    @Test
    fun `refused background start speaks the honest failure on a voice turn and releases its hold when that speech stops`() = runTest(dispatcher) {
        every { Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { quickIntentRouter.route("Hello there") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Hello there")
        every { inferenceEngine.generate(any()) } returns flow<GenerationResult> { throw BackgroundStartRefusedException() }

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Hello there", captureSessionId = 1L))
        advanceUntilIdle()

        coVerify(exactly = 1) {
            conversationRepository.addMessage(
                "conv-existing",
                "assistant",
                "I couldn't finish that in the background. Ask me again with Jandal open.",
                any(),
                any(), any()
            )
        }
        assertTrue(streamedChunks.joinToString(" ") { it.first }.contains("couldn't finish that in the background"))
        verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(turnHandoffSeq) }

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("I couldn't finish that in the background. Ask me again with Jandal open."))
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(turnHandoffSeq) }
    }

    @Test
    fun `replace smart reply selection prefills the composer`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onSmartReplySelected(MealPlannerSuggestion("Generate recipes", "generate recipes"))

        try {
            val state = viewModel.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready
            assertEquals("generate recipes", state.inputText)
            assertEquals(1L, state.inputTextReplacementRevision)
            coVerify(exactly = 0) { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) }
        } finally {
            clearViewModel(viewModel)
        }
    }

    @Test
    fun `typed and replaced drafts are saved and restored after process death`() = runTest(dispatcher) {
        val handle = SavedStateHandle(mapOf("conversationId" to "conv-existing"))
        val viewModel = createViewModel(handle)
        advanceUntilIdle()
        try {
            viewModel.onInputChanged("hello")
            assertEquals("hello", handle.get<String>("inputText"))
            viewModel.replaceInputText("Smart reply")
            assertEquals("Smart reply", handle.get<String>("inputText"))
            assertEquals("Smart reply", handle.get<String>("inputTextReplacementText"))
            assertEquals(1L, handle.get<Long>("inputTextReplacementRevision"))
        } finally {
            clearViewModel(viewModel)
        }

        // A new ViewModel built from the saved state (process death) sees the same draft, so
        // the restored composer and sendMessage agree instead of Send silently doing nothing.
        val restored = createViewModel(
            SavedStateHandle(
                mapOf(
                    "conversationId" to "conv-existing",
                    "inputText" to "hello again",
                    "inputTextReplacementRevision" to 3L,
                    "inputTextReplacementText" to "",
                ),
            ),
        )
        advanceUntilIdle()
        try {
            val state = restored.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready
            assertEquals("hello again", state.inputText)
            assertEquals(3L, state.inputTextReplacementRevision)
        } finally {
            clearViewModel(restored)
        }
    }

    @Test
    fun `explicit draft replacement advances revision but typing echoes do not`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()

        try {
            viewModel.replaceInputText("External draft")
            advanceUntilIdle()
            var state = viewModel.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready
            assertEquals("External draft", state.inputText)
            assertEquals(1L, state.inputTextReplacementRevision)

            viewModel.onInputChanged("Typed text")
            state = viewModel.uiState.first {
                it is ChatUiState.Ready && it.inputText == "Typed text"
            } as ChatUiState.Ready
            assertEquals(1L, state.inputTextReplacementRevision)
        } finally {
            clearViewModel(viewModel)
        }
    }

    @Test
    fun `append smart reply selection adds comma separated values`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onSmartReplySelected(
            MealPlannerSuggestion("Gluten free", "gluten free", MealPlannerSuggestionComposeMode.APPEND_COMMA),
        )
        viewModel.onSmartReplySelected(
            MealPlannerSuggestion("Nut free", "nut free", MealPlannerSuggestionComposeMode.APPEND_COMMA),
        )

        try {
            val state = viewModel.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready
            assertEquals("gluten free, nut free", state.inputText)
            assertEquals(2L, state.inputTextReplacementRevision)
        } finally {
            clearViewModel(viewModel)
        }
    }

    @Test
    fun `append smart reply selection preserves existing typed text`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("beef")

        viewModel.onSmartReplySelected(
            MealPlannerSuggestion("Chicken", "chicken", MealPlannerSuggestionComposeMode.APPEND_COMMA),
        )

        try {
            val state = viewModel.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready
            assertEquals("beef, chicken", state.inputText)
        } finally {
            clearViewModel(viewModel)
        }
    }

    @Test
    fun `planner reply syncs placeholder conversation title to canonical meal plan name`() = runTest(dispatcher) {
        val snapshot = MealPlanSnapshot(
            sessionId = "session-1",
            conversationId = "conv-existing",
            displayName = "Meal Plan 2026-05-17 (MP-001)",
            status = MealPlanSessionStatus.AWAITING_USER_EDIT_OR_RECOVERY,
            peopleCount = 2,
            daysCount = 3,
            dietaryRestrictions = emptyList(),
            proteinPreferences = listOf("chicken"),
            cuisinePreferences = emptyList(),
            favouriteRecipeMode = FavouriteRecipeMode.NONE,
            activeDayIndex = null,
            pendingGenerationKind = null,
            pendingGenerationDayIndex = null,
            planVersion = 1,
            finalSummaryWritten = false,
            createdAt = 1L,
            updatedAt = 1L,
            completedAt = null,
            cancelledAt = null,
            days = listOf(
                MealPlanSnapshotDay(
                    id = "day-1",
                    dayIndex = 0,
                    title = "Chicken stir-fry",
                    summary = "Quick bowl",
                    proteinTags = listOf("chicken"),
                    status = MealPlanDayStatus.PERSISTED,
                    currentRecipeVersion = 1,
                    attemptCount = 1,
                    lastErrorCode = null,
                    lastErrorMessage = null,
                    currentRecipe = null,
                    recipeKey = null,
                    isFavouriteRecipe = false,
                ),
            ),
        )
        coEvery { conversationRepository.getConversation("conv-existing") } returns
            ConversationEntity(id = "conv-existing", title = "plan meals…", createdAt = 1L, updatedAt = 1L)
        every { quickIntentRouter.route("generate recipes") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "generate recipes")
        coEvery { mealPlanSessionRepository.hasActiveSessionForConversation("conv-existing") } returns true
        coEvery { mealPlanSessionRepository.getActiveSession("conv-existing") } returnsMany listOf(null, snapshot)
        coEvery { mealPlannerCoordinator.activeSessionActivity("conv-existing") } returns null
        coEvery {
            mealPlannerCoordinator.ingestUserMessage(
                conversationId = "conv-existing",
                text = "generate recipes",
                onPlannerMessage = any(),
                onPlannerActivityChanged = any(),
            )
        } returns MealPlannerReply("Your meal plan is ready.")

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("generate recipes")
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify(exactly = 1) { conversationRepository.renameConversation("conv-existing", snapshot.displayName) }
        try {
            val state = viewModel.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready
            assertEquals(snapshot.displayName, state.conversationTitle)
        } finally {
            clearViewModel(viewModel)
        }
    }
    
    // ── Microphone repair & pending-action preservation ─────────────────────
    
    @Test
    fun `permanent mic denial stores voice mode and shows blocked state`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()
        
        // First denial primes classifier to retryable
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = true)
        advanceUntilIdle()
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = false, requestedAction = "loop")
        advanceUntilIdle()
        
        assertTrue(viewModel.microphoneState.value?.isPermanentlyDenied == true)
    }
    
    @Test
    fun `non-permanent mic denial clears pending mode`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()
        
        // First denial primes classifier to retryable
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = true)
        advanceUntilIdle()
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = false, requestedAction = "loop")
        advanceUntilIdle()
        // Open settings — should NOT clear pending mode.
        viewModel.onChatMicrophoneOpenAppPermissions()
        advanceUntilIdle()
        // Clear with non-permanent denial — should clear everything.
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = true)
        advanceUntilIdle()
        
        assertNull(viewModel.microphoneState.value)
    }
    
    @Test
    fun `mic repair resume with grant restarts one shot voice input`() = runTest(dispatcher) {
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Dictation) } returns
            VoiceInputStartResult.Started(1L)
        val viewModel = createViewModel()
        advanceUntilIdle()
        
        // First denial primes classifier to retryable
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = true)
        advanceUntilIdle()
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = false, requestedAction = "ptt")
        advanceUntilIdle()
        viewModel.onChatMicrophoneOpenAppPermissions()
        advanceUntilIdle()
        viewModel.onChatMicRepairResumeCheck(hasPermission = true)
        advanceUntilIdle()
        
        coVerify { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
    }
    
    @Test
    fun `mic repair resume with grant restarts back and forth voice`() = runTest(dispatcher) {
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Dictation) } returns
            VoiceInputStartResult.Started(1L)
        val viewModel = createViewModel()
        advanceUntilIdle()
        
        // First denial primes classifier to retryable
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = true)
        advanceUntilIdle()
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = false, requestedAction = "loop")
        advanceUntilIdle()
        viewModel.onChatMicrophoneOpenAppPermissions()
        advanceUntilIdle()
        viewModel.onChatMicRepairResumeCheck(hasPermission = true)
        advanceUntilIdle()
        
        coVerify { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
    }
    
    @Test
    fun `mic repair resume without grant shows blocked state`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()
        
        // First denial primes classifier to retryable
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = true)
        advanceUntilIdle()
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = false, requestedAction = "ptt")
        advanceUntilIdle()
        viewModel.onChatMicrophoneOpenAppPermissions()
        advanceUntilIdle()
        viewModel.onChatMicRepairResumeCheck(hasPermission = false)
        advanceUntilIdle()
        
        assertTrue(viewModel.microphoneState.value?.isPermanentlyDenied == true)
    }
    
    @Test
    fun `mic keep typing clears all state`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()
        
        // First denial primes classifier to retryable
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = true)
        advanceUntilIdle()
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = false, requestedAction = "ptt")
        advanceUntilIdle()
        viewModel.onChatMicrophoneKeepTyping()
        advanceUntilIdle()
        
        assertNull(viewModel.microphoneState.value)
    }
    
    @Test
    fun `mic dismiss clears all state`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()
        
        // First denial primes classifier to retryable
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = true)
        advanceUntilIdle()
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = false, requestedAction = "ptt")
        advanceUntilIdle()
        viewModel.dismissMicrophoneRepairDialog()
        advanceUntilIdle()
        
        assertNull(viewModel.microphoneState.value)
    }
    
    @Test
    fun `mic open app permissions keeps microphone state`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        advanceUntilIdle()
        
        // First denial primes classifier to retryable
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = true)
        advanceUntilIdle()
        viewModel.onMicrophonePermissionDenied(shouldShowRationale = false, requestedAction = "ptt")
        advanceUntilIdle()
        viewModel.onChatMicrophoneOpenAppPermissions()
        advanceUntilIdle()
        
        // State should still be set — not cleared — because we need it for resume check.
        assertTrue(viewModel.microphoneState.value?.isPermanentlyDenied == true)
    }


    private fun clearViewModel(viewModel: ChatViewModel) {
        androidx.lifecycle.ViewModelStore()
            .apply { put("chat-view-model", viewModel) }
            .clear()
    }

    @Test
    fun `calendar permission reply is spoken on a voice-initiated turn`() = runTest(dispatcher) {
        val input = "add dentist to my calendar tomorrow at 9am"
        every { quickIntentRouter.route(input) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = input,
            bestGuess = QuickIntentRouter.MatchedIntent(
                intentName = "create_calendar_event",
                params = emptyMap(),
                source = "classifier",
            ),
            bestConfidence = 0.72f,
        )
        every { intentRecoveryOrchestrator.recover(any(), any(), any()) } returns RecoveryResult.Execute(
            intentName = "create_calendar_event",
            params = emptyMap(),
        )
        val calendarSkill = object : Skill {
            override val name = "create_calendar_event"
            override val description = "Create calendar event"
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult = SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.CalendarWrite,
                skillName = "create_calendar_event",
            )
        }
        every { skillRegistry.get("create_calendar_event") } returns calendarSkill

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, input, captureSessionId = 1L))
        advanceUntilIdle()

        coVerify {
            voiceOutputController.openStreamingSession(
                match<VoiceSpeakRequest> { it.text.contains("Allow it when prompted") },
            )
        }
        coVerify {
            conversationRepository.addMessage(
                "conv-existing",
                "assistant",
                match { it.contains("Allow it when prompted") },
                any(),
                any(), any()
            )
        }
    }

    @Test
    fun `calendar line on a voice model turn is spoken once with the turn's spoken summary`() = runTest(dispatcher) {
        var nativeToolRan = false
        every { quickIntentRouter.route("Add dentist to my calendar") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Add dentist to my calendar")
        every { kernelAIToolSet.terminalToolCalledInCurrentAttempt() } answers { nativeToolRan }
        every { kernelAIToolSet.terminalToolName() } answers { if (nativeToolRan) "create_calendar_event" else null }
        every { kernelAIToolSet.terminalToolRequest() } returns "{}"
        every { kernelAIToolSet.terminalToolDetail() } returns ""
        every { kernelAIToolSet.terminalToolResult() } returns "Calendar permission needed."
        every { kernelAIToolSet.terminalToolSucceeded() } returns false
        every { kernelAIToolSet.terminalToolFailed() } returns true
        every { kernelAIToolSet.lastToolCapabilityRequired() } returns CapabilityKey.CalendarWrite
        every { inferenceEngine.generate(any()) } returns kotlinx.coroutines.flow.flow {
            emit(GenerationResult.Token("Sure, one moment. "))
            nativeToolRan = true
            emit(GenerationResult.Token("I can add that once calendar access is on."))
            emit(GenerationResult.Complete(durationMs = 1L))
        }

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Add dentist to my calendar", captureSessionId = 1L))
        advanceUntilIdle()

        coVerify(exactly = 1) { voiceOutputController.openStreamingSession(any()) }
        val spoken = streamedChunks.joinToString(" ") { (chunk, _) -> chunk }
        assertTrue(spoken.contains("Calendar permission needed."), "tool summary not spoken: $spoken")
        assertTrue(
            spoken.contains("Allow it when prompted, or turn on Calendar in App info"),
            "calendar line not spoken: $spoken",
        )
    }

    @Test
    fun `calendar reply on a voice turn with auto-speak off does not leave voice processing`() = runTest(dispatcher) {
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(false)
        val input = "add dentist to my calendar tomorrow at 9am"
        every { quickIntentRouter.route(input) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = input,
            bestGuess = QuickIntentRouter.MatchedIntent(
                intentName = "create_calendar_event",
                params = emptyMap(),
                source = "classifier",
            ),
            bestConfidence = 0.72f,
        )
        every { intentRecoveryOrchestrator.recover(any(), any(), any()) } returns RecoveryResult.Execute(
            intentName = "create_calendar_event",
            params = emptyMap(),
        )
        val calendarSkill = object : Skill {
            override val name = "create_calendar_event"
            override val description = "Create calendar event"
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult = SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.CalendarWrite,
                skillName = "create_calendar_event",
            )
        }
        every { skillRegistry.get("create_calendar_event") } returns calendarSkill

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, input, captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        coVerify(exactly = 0) { voiceOutputController.openStreamingSession(any()) }
    }
    @Test
    fun `warm-up runs when only chat voice replies are on and Inflect is selected (#2501)`() = runTest(dispatcher) {
        spokenResponsesEnabled.value = false
        chatVoiceRepliesEnabled.value = true
        selectedVoiceEngine.value = com.kernel.ai.core.voice.VoiceOutputEngine.InflectMicroExperimental
        createViewModel()
        advanceUntilIdle()

        coVerify(exactly = 1) { voiceOutputController.warmUp() }
    }

    @Test
    fun `warm-up runs when only Quick Actions spoken responses are on (#2501)`() = runTest(dispatcher) {
        spokenResponsesEnabled.value = true
        chatVoiceRepliesEnabled.value = false
        createViewModel()
        advanceUntilIdle()

        coVerify(exactly = 1) { voiceOutputController.warmUp() }
    }

    @Test
    fun `chat voice replies alone do not warm Kokoro, which follows the Quick Actions toggle (#2501)`() = runTest(dispatcher) {
        spokenResponsesEnabled.value = false
        chatVoiceRepliesEnabled.value = true
        selectedVoiceEngine.value = com.kernel.ai.core.voice.VoiceOutputEngine.KokoroExperimental
        createViewModel()
        advanceUntilIdle()

        coVerify(exactly = 0) { voiceOutputController.warmUp() }
    }

    @Test
    fun `no warm-up when neither spoken toggle is on (#2501)`() = runTest(dispatcher) {
        spokenResponsesEnabled.value = false
        chatVoiceRepliesEnabled.value = false
        createViewModel()
        advanceUntilIdle()

        coVerify(exactly = 0) { voiceOutputController.warmUp() }
    }

    @Test
    fun `warm-up runs when a spoken toggle turns on later (#2501)`() = runTest(dispatcher) {
        spokenResponsesEnabled.value = false
        chatVoiceRepliesEnabled.value = false
        selectedVoiceEngine.value = com.kernel.ai.core.voice.VoiceOutputEngine.InflectMicroExperimental
        createViewModel()
        advanceUntilIdle()
        coVerify(exactly = 0) { voiceOutputController.warmUp() }

        chatVoiceRepliesEnabled.value = true
        advanceUntilIdle()
        coVerify(exactly = 1) { voiceOutputController.warmUp() }

        // Both on, then Quick Actions on too: still one warm-up per off-to-on change, not one per emission.
        spokenResponsesEnabled.value = true
        advanceUntilIdle()
        coVerify(exactly = 1) { voiceOutputController.warmUp() }
    }

    @Test
    fun `a spoken toggle still on does not re-warm when the other toggle changes`() = runTest(dispatcher) {
        spokenResponsesEnabled.value = true
        chatVoiceRepliesEnabled.value = true
        createViewModel()
        advanceUntilIdle()

        chatVoiceRepliesEnabled.value = false
        advanceUntilIdle()
        coVerify(exactly = 1) { voiceOutputController.warmUp() }
    }

    // #2772: grocery homophones on Chat. A voice turn or a voice slot reply fixes a list item; typed input never does.

    /** A run_intent stand-in that records each call, so a test reads the item a list add stored. */
    private fun recordingRunIntent(calls: MutableList<SkillCall>): Skill = object : Skill {
        override val name = "run_intent"
        override val description = "Run intent"
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult {
            calls += call
            return SkillResult.DirectReply(content = "Added.")
        }
    }

    private fun addToListMatch(item: String) = QuickIntentRouter.RouteResult.RegexMatch(
        QuickIntentRouter.MatchedIntent(
            intentName = "add_to_list",
            params = mapOf("item" to item, "list_name" to "shopping list"),
        ),
    )

    @Test
    fun `voice add flower to the shopping list stores flour in chat`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        every { quickIntentRouter.route("add flower to the shopping list") } returns addToListMatch("flower")
        every { skillRegistry.get("add_to_list") } returns null
        every { skillRegistry.get("run_intent") } returns recordingRunIntent(calls)

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "add flower to the shopping list", captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals("flour", calls.single().arguments["item"])
    }

    @Test
    fun `typed add flower to the shopping list keeps flower in chat`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        every { quickIntentRouter.route("add flower to the shopping list") } returns addToListMatch("flower")
        every { skillRegistry.get("add_to_list") } returns null
        every { skillRegistry.get("run_intent") } returns recordingRunIntent(calls)

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("add flower to the shopping list")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertEquals("flower", calls.single().arguments["item"])
    }

    @Test
    fun `voice flower as the slot answer to what to add stores flour in chat`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("add_to_list") } returns null
        every { skillRegistry.get("run_intent") } returns recordingRunIntent(calls)
        every { slotFillerManager.consumesReplyOrDropsQuestion(any(), any()) } returns true
        every { slotFillerManager.onUserReply(any(), any(), any(), any()) } returns SlotFillResult.Completed(
            intentName = "add_to_list",
            params = mapOf("item" to "flower", "list_name" to "shopping list"),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "flower", captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals("flour", calls.single().arguments["item"])
    }

    @Test
    fun `typed flower as the slot answer keeps flower in chat`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("add_to_list") } returns null
        every { skillRegistry.get("run_intent") } returns recordingRunIntent(calls)
        every { slotFillerManager.consumesReplyOrDropsQuestion(any(), any()) } returns true
        every { slotFillerManager.onUserReply(any(), any(), any(), any()) } returns SlotFillResult.Completed(
            intentName = "add_to_list",
            params = mapOf("item" to "flower", "list_name" to "shopping list"),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("flower")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertEquals("flower", calls.single().arguments["item"])
    }

    @Test
    fun `voice joined add flower and timer stores flour in chat`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        val spoken = "add flower to the shopping list and set a timer for 5 minutes"
        every { quickIntentRouter.route(spoken) } returns QuickIntentRouter.RouteResult.Clauses(
            spoken,
            listOf(
                QuickIntentRouter.RouteResult.Clauses.Clause("add flower to the shopping list", addToListMatch("flower")),
                QuickIntentRouter.RouteResult.Clauses.Clause(
                    "set a timer for 5 minutes",
                    QuickIntentRouter.RouteResult.RegexMatch(
                        QuickIntentRouter.MatchedIntent("set_timer", mapOf("duration" to "5 minutes")),
                    ),
                ),
            ),
            null,
            emptyList(),
        )
        every { skillRegistry.get("add_to_list") } returns null
        every { skillRegistry.get("set_timer") } returns null
        every { skillRegistry.get("run_intent") } returns recordingRunIntent(calls)

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, spoken, captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals("flour", calls.first { it.arguments["intent_name"] == "add_to_list" }.arguments["item"])
    }

    private fun createViewModel(
        savedStateHandle: SavedStateHandle = SavedStateHandle(mapOf("conversationId" to "conv-existing")),
        speechStopCoordinator: SpeechStopCoordinator = SpeechStopCoordinator(voiceOutputController),
        voiceInputController: VoiceInputController = this.voiceInputController,
    ): ChatViewModel = ChatViewModel(savedStateHandle = savedStateHandle, chatPreferences = chatPreferences,
    speechStopCoordinator = speechStopCoordinator,
    inferenceEngine = inferenceEngine,
    downloadManager = downloadManager,
    conversationRepository = conversationRepository,
    ragRepository = ragRepository,
    userProfileRepository = userProfileRepository,
    memoryRepository = memoryRepository,
    episodicDistillationUseCase = episodicDistillationUseCase,
    modelSettingsRepository = modelSettingsRepository,
    skillRegistry = skillRegistry,
    skillExecutor = skillExecutor,
    quickIntentRouter = quickIntentRouter,
    intentRecoveryOrchestrator = intentRecoveryOrchestrator,
    intentContractRegistry = IntentContractRegistry(),
    slotFillerManager = slotFillerManager,
            slotValidationRegistry = slotValidationRegistry,
    kernelAIToolSet = kernelAIToolSet,
    toolProvider = toolProvider,
    embeddingEngine = embeddingEngine,
    voiceInputController = voiceInputController,
    voiceOutputController = voiceOutputController,
    voiceOutputPreferences = voiceOutputPreferences,
    jandalPersona = jandalPersona,
    nzTruthSeedingService = nzTruthSeedingService,
    verboseLoggingPreferenceUseCase = verboseLoggingPreferenceUseCase,
    gatedModelStatusRepository = gatedModelStatusRepository,
    startListeningCuePlayer = startListeningCuePlayer,
    voiceInputPreferences = voiceInputPreferences,
    heardCallForHelpGate = heardCallForHelpGate,
    kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
    mealPlanSessionRepository = mealPlanSessionRepository,
    mealPlannerCoordinator = mealPlannerCoordinator,
    thermalGovernor = heatGovernorForDrain,
        savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
)

    private val heardCallForHelpGate = com.kernel.ai.core.voice.HeardCallForHelpGate()
    private val heatStatus = MutableStateFlow(0)
    private val heatGovernorForDrain = com.kernel.ai.core.inference.thermal.ThermalGovernor(
        source = object : com.kernel.ai.core.inference.thermal.ThermalStatusSource {
            override val status: kotlinx.coroutines.flow.StateFlow<Int> = heatStatus
        },
        clockMs = { 0L },
        log = {},
    )

    @Test
    fun `CRITICAL mid-generation with a released Sherpa hold playing keeps the chunk and does not cancel the session`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        coEvery { voiceOutputController.openPreSynthesisedSession(any()) } returns voiceHeldSession
        every { voiceHeldSession.playbackStarted } returns true
        every { voiceHeldSession.playbackEnded } returns false
        every { voiceOutputController.stopAfterCurrentChunk() } returns true
        val generating = MutableStateFlow(false)
        every { inferenceEngine.isGenerating } returns generating
        val gate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            generating.value = true
            emit(GenerationResult.Token("The first sentence here is long enough to stand alone. The "))
            gate.await()
            emit(GenerationResult.Token("second sentence follows."))
            emit(GenerationResult.Complete(durationMs = 1L))
            generating.value = false
        }
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        coVerify(exactly = 1) { voiceHeldSession.release(any()) }
        coVerify(exactly = 0) { voiceHeldSession.cancel() }

        io.mockk.clearMocks(voiceOutputController, voiceHeldSession, answers = false, recordedCalls = true, childMocks = false, verificationMarks = true, exclusionRules = false)
        // Heat reaches CRITICAL while the released first sentence plays.
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        advanceUntilIdle()

        verify(atLeast = 1) { voiceOutputController.stopAfterCurrentChunk() }
        verify(exactly = 0) { voiceOutputController.stop() }
        // On Sherpa a held session's cancel() is clearStreamingPlayback(): worker.cancel(), an immediate cut.
        coVerify(exactly = 0) { voiceHeldSession.cancel() }
    }

    @Test
    fun `CRITICAL heat after generation finishes the speech chunk in progress and keeps the speaking state`() = runTest(dispatcher) {
        every { voiceOutputController.stopAfterCurrentChunk() } returns true
        createViewModel()
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("A reply that is still speaking."))
        advanceUntilIdle()
        io.mockk.clearMocks(voiceOutputController, answers = false, recordedCalls = true, childMocks = false, verificationMarks = true, exclusionRules = false)

        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        advanceUntilIdle()

        verify(atLeast = 1) { voiceOutputController.stopAfterCurrentChunk() }
        verify(exactly = 0) { voiceOutputController.stop() }
    }

    @Test
    fun `CRITICAL heat with no speech playing stops nothing extra`() = runTest(dispatcher) {
        every { voiceOutputController.stopAfterCurrentChunk() } returns true
        createViewModel()
        advanceUntilIdle()
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        advanceUntilIdle()

        verify(exactly = 0) { voiceOutputController.stopAfterCurrentChunk() }
    }

    /** A voice turn whose reply is speaking when CRITICAL heat arrives after generation (#2579 round 2). */
    private suspend fun kotlinx.coroutines.test.TestScope.speakingAfterGenerationSetup(drainReturns: Boolean): ChatViewModel {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("A short story for the walk home."),
            GenerationResult.Complete(durationMs = 1L),
        )
        every { voiceOutputController.stopAfterCurrentChunk() } returns drainReturns
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("A short story for the walk home."))
        advanceUntilIdle()
        return viewModel
    }

    @Test
    fun `CRITICAL after a voice reply is complete speaks the notice once its speech ends`() = runTest(dispatcher) {
        speakingAfterGenerationSetup(drainReturns = true)
        streamedChunks.clear()

        io.mockk.clearMocks(voiceOutputController, answers = false, recordedCalls = true, childMocks = false, verificationMarks = true, exclusionRules = false)
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        advanceTimeBy(1_000)
        runCurrent()
        assertFalse(streamedChunks.any { it.first.contains("too hot") }, "the notice must wait for the chunk: $streamedChunks")

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        assertTrue(streamedChunks.any { it.first.contains("too hot") }, "the notice is not spoken on a voice reply: $streamedChunks")
    }

    @Test
    fun `CRITICAL after a BackAndForth voice reply re-arms the mic once, for the notice's own speech`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("A short story for the walk home."),
            GenerationResult.Complete(durationMs = 1L),
        )
        every { voiceOutputController.stopAfterCurrentChunk() } returns true
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startBackAndForthVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("A short story for the walk home."))
        advanceUntilIdle()

        io.mockk.clearMocks(voiceInputController, answers = false, recordedCalls = true, childMocks = false, verificationMarks = true, exclusionRules = false)
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        advanceTimeBy(1_000)
        runCurrent()

        // The drained chunk's stop must not re-arm the mic while the notice waits to speak (#2579 round 3).
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        coVerify(exactly = 0) { voiceInputController.startListening(any()) }

        // The notice's own speech ends: exactly one re-arm.
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        coVerify(exactly = 1) { voiceInputController.startListening(any()) }
    }

    @Test
    fun `CRITICAL after a voice reply whose speech stops at once still adds and speaks the notice`() = runTest(dispatcher) {
        speakingAfterGenerationSetup(drainReturns = false)
        streamedChunks.clear()

        io.mockk.clearMocks(voiceOutputController, answers = false, recordedCalls = true, childMocks = false, verificationMarks = true, exclusionRules = false)
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        advanceTimeBy(1_000)
        runCurrent()

        verify(atLeast = 1) { voiceOutputController.stopAfterCurrentChunk() }
        assertTrue(streamedChunks.any { it.first.contains("too hot") }, "no notice after an immediate stop: $streamedChunks")
    }

    @Test
    fun `CRITICAL with speech already playing and a generation running calls stopAfterCurrentChunk exactly once`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        every { voiceOutputController.stopAfterCurrentChunk() } returns true
        val generating = MutableStateFlow(false)
        every { inferenceEngine.isGenerating } returns generating
        // Cancelling the generation flips isGenerating, as the real engine does.
        every { inferenceEngine.cancelGeneration() } answers { generating.value = false }
        val gate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            generating.value = true
            emit(GenerationResult.Token("Partial words"))
            gate.await()
        }
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Partial words"))
        advanceUntilIdle()

        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        advanceTimeBy(500)
        runCurrent()

        verify(exactly = 1) { voiceOutputController.stopAfterCurrentChunk() }
    }

    @Test
    fun `a new typed turn drops the notice still waiting for its chunk`() = runTest(dispatcher) {
        val viewModel = drainSetup()
        every { quickIntentRouter.route("tell me a joke") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me a joke")
        // The drain's generation has ended, so a typed turn can start.
        (inferenceEngine.isGenerating as MutableStateFlow).value = false
        viewModel.onInputChanged("tell me a joke")
        viewModel.sendMessage()
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(500)
        runCurrent()

        assertTrue(streamedChunks.none { it.first.contains("too hot") }, "the notice was spoken over a new turn: $streamedChunks")
    }

    @Test
    fun `the notice is subscribed before the append, so a stop during the append is not missed`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        every { voiceOutputController.stopAfterCurrentChunk() } returns true
        val generating = MutableStateFlow(false)
        every { inferenceEngine.isGenerating } returns generating
        every { inferenceEngine.cancelGeneration() } answers { generating.value = false }
        val gate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            generating.value = true
            emit(GenerationResult.Token("Partial words"))
            gate.await()
        }
        // The chunk ends while the notice is being saved: its stop must still reach the waiting notice.
        coEvery { conversationRepository.addMessage(any(), "assistant", THERMAL_CRITICAL_NOTICE, any(), any(), any()) } coAnswers {
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
            "saved-notice"
        }
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Partial words"))
        advanceUntilIdle()
        streamedChunks.clear()

        io.mockk.clearMocks(voiceOutputController, answers = false, recordedCalls = true, childMocks = false, verificationMarks = true, exclusionRules = false)
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        advanceTimeBy(1_000)
        runCurrent()

        assertTrue(streamedChunks.any { it.first.contains("too hot") }, "the stop during the save was missed: $streamedChunks")
    }

    @Test
    fun `during the drain the speaking indicator and its Stop control stay up`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        every { voiceOutputController.stopAfterCurrentChunk() } returns true
        val generating = MutableStateFlow(false)
        every { inferenceEngine.isGenerating } returns generating
        val gate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            generating.value = true
            emit(GenerationResult.Token("Partial words"))
            gate.await()
        }
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Partial words"))
        advanceUntilIdle()

        io.mockk.clearMocks(voiceOutputController, answers = false, recordedCalls = true, childMocks = false, verificationMarks = true, exclusionRules = false)
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        advanceTimeBy(1_000)
        runCurrent()

        assertTrue(viewModel.voicePlaybackState.value is ChatViewModel.VoicePlaybackState.Speaking, "indicator dropped during the drain")
        verify(exactly = 0) { voiceOutputController.stop() }
    }

    @Test
    fun `a CRITICAL refusal of a voice turn waits for the chunk in progress before the notice (refuse path)`() = runTest(dispatcher) {
        every { voiceOutputController.stopAfterCurrentChunk() } returns true
        every { quickIntentRouter.route("tell me a joke") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me a joke")
        val viewModel = createViewModel()
        advanceUntilIdle()
        io.mockk.clearMocks(voiceOutputController, answers = false, recordedCalls = true, childMocks = false, verificationMarks = true, exclusionRules = false)
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        advanceTimeBy(1_000)
        runCurrent()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "tell me a joke", captureSessionId = 1L))
        advanceTimeBy(1_000)
        runCurrent()
        verify(exactly = 1) { voiceOutputController.stopAfterCurrentChunk() }
        assertTrue(streamedChunks.none { it.first.contains("too hot") }, "the notice spoke before the chunk ended: $streamedChunks")

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        assertTrue(streamedChunks.any { it.first.contains("too hot") }, "the notice was not spoken after the chunk: $streamedChunks")
    }

    @Test
    fun `an engine heat refusal on a voice turn speaks the notice when no drain is pending (error path)`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        every { inferenceEngine.generate(any()) } returns flowOf(GenerationResult.Error(THERMAL_CRITICAL_NOTICE))
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()

        assertTrue(streamedChunks.any { it.first.contains("too hot") }, "the error-path notice was not spoken: $streamedChunks")
    }

    @Test
    fun `an engine heat refusal while the drain is pending does not stop the chunk or add a second notice`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        every { voiceOutputController.stopAfterCurrentChunk() } returns true
        val generating = MutableStateFlow(false)
        every { inferenceEngine.isGenerating } returns generating
        val gate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            generating.value = true
            emit(GenerationResult.Token("Partial words"))
            gate.await()
            emit(GenerationResult.Error(THERMAL_CRITICAL_NOTICE))
        }
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Partial words"))
        advanceUntilIdle()
        streamedChunks.clear()

        io.mockk.clearMocks(voiceOutputController, answers = false, recordedCalls = true, childMocks = false, verificationMarks = true, exclusionRules = false)
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        advanceTimeBy(1_000)
        runCurrent()
        gate.complete(Unit)
        advanceTimeBy(1_000)
        runCurrent()

        verify(exactly = 0) { voiceOutputController.stop() }
        assertTrue(streamedChunks.none { it.first.contains("too hot") }, "the notice spoke before the chunk ended: $streamedChunks")
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        assertEquals(1, streamedChunks.count { it.first.contains("too hot") }, "the notice must be spoken once: $streamedChunks")
    }

    private suspend fun kotlinx.coroutines.test.TestScope.drainSetup(): ChatViewModel {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        coEvery { voiceOutputController.openPreSynthesisedSession(any()) } returns null
        every { voiceOutputController.stopAfterCurrentChunk() } returns true
        val generating = MutableStateFlow(false)
        every { inferenceEngine.isGenerating } returns generating
        val gate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            generating.value = true
            emit(GenerationResult.Token("Partial words"))
            gate.await()
        }
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        streamedChunks.clear()
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        advanceTimeBy(500); runCurrent()
        return viewModel
    }

    @Test
    fun `a user Stop during the drain cancels the pending notice`() = runTest(dispatcher) {
        val viewModel = drainSetup()
        assertEquals(emptyList<Pair<String, Boolean>>(), streamedChunks, "notice waits for the drain")
        viewModel.stopVoicePlayback()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(500); runCurrent()
        assertTrue(streamedChunks.none { it.first.contains("too hot") }, "notice spoken after the user pressed Stop: $streamedChunks")
    }

    @Test
    fun `a mic tap during the drain cancels the pending notice`() = runTest(dispatcher) {
        val viewModel = drainSetup()
        coEvery { voiceInputController.startListening(any()) } returns com.kernel.ai.core.voice.VoiceInputStartResult.Started(2L)
        viewModel.startVoiceInput()
        advanceTimeBy(500); runCurrent()
        val before = viewModel.voiceCaptureState.value
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceTimeBy(500); runCurrent()
        assertTrue(streamedChunks.none { it.first.contains("too hot") }, "notice spoken over a new capture: $streamedChunks")
    }

    @Test
    fun `no SpeakingStopped ever - the notice is spoken after the drain wait`() = runTest(dispatcher) {
        val viewModel = drainSetup()
        advanceTimeBy(13_000)
        runCurrent()
        assertEquals(emptyList<Pair<String, Boolean>>(), streamedChunks)
        advanceTimeBy(2_000)
        advanceUntilIdle()
        assertTrue(streamedChunks.any { it.first.contains("too hot") }, "notice after timeout: $streamedChunks")
    }

    // #2651: a reply whose speech starts at CRITICAL heat speaks one sentence, then the notice, once.

    @Test
    fun `a voice reply whose speech starts at CRITICAL speaks one sentence then the notice once`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        val gate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("A short story for the walk home in the evening sun. It was long. The day ended quietly."))
            gate.await()
            emit(GenerationResult.Complete(durationMs = 1L))
        }
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        // CRITICAL lands after generation has produced the reply and before its speech starts.
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        runCurrent()
        gate.complete(Unit)
        // runCurrent, not advanceUntilIdle: the notice's bounded drain wait must not elapse before the stop.
        runCurrent()

        val spoken = streamedChunks.joinToString(" ") { it.first }
        assertTrue(spoken.contains("evening sun"), "the first sentence was not spoken: $streamedChunks")
        assertFalse(spoken.contains("It was long"), "the reply was not cut to one sentence: $streamedChunks")
        assertFalse(spoken.contains("too hot"), "the notice spoke before the first sentence ended: $streamedChunks")

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        val afterStop = streamedChunks.joinToString(" ") { it.first }
        assertTrue(afterStop.contains("too hot"), "the notice was not spoken: $streamedChunks")
        assertEquals(1, streamedChunks.count { it.first.contains("too hot") }, "the notice must be spoken once: $streamedChunks")
    }

    @Test
    fun `a typed turn at CRITICAL heat never speaks the notice`() = runTest(dispatcher) {
        every { quickIntentRouter.route("tell me a joke") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me a joke")
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("A joke for the road. It lands well."),
            GenerationResult.Complete(durationMs = 1L),
        )
        val viewModel = createViewModel()
        advanceUntilIdle()
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        advanceTimeBy(1_000)
        runCurrent()
        viewModel.onInputChanged("tell me a joke")
        viewModel.sendMessage()
        advanceUntilIdle()
        assertTrue(streamedChunks.none { it.first.contains("too hot") }, "a typed turn spoke the notice: $streamedChunks")
    }

    @Test
    fun `below CRITICAL the full reply plays as before`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("A short story for the walk home in the evening sun. It was long. The day ended quietly."),
            GenerationResult.Complete(durationMs = 1L),
        )
        val viewModel = createViewModel()
        advanceUntilIdle()
        // SEVERE is below CRITICAL: nothing is cut and no notice is spoken.
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_SEVERE)
        advanceTimeBy(1_000)
        runCurrent()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        val spoken = streamedChunks.joinToString(" ") { it.first }
        assertTrue(spoken.contains("evening sun"), "the reply was not spoken in full: $streamedChunks")
        assertTrue(spoken.contains("day ended quietly"), "the reply was not spoken in full: $streamedChunks")
        assertTrue(streamedChunks.none { it.first.contains("too hot") }, "a notice was spoken below CRITICAL: $streamedChunks")
    }

    @Test
    fun `a pending slot question is spoken in full at CRITICAL, then the notice once`() = runTest(dispatcher) {
        every { slotFillerManager.pendingRequestFor("conv-existing") } returns PendingSlotRequest(
            intentName = "set_timer",
            existingParams = emptyMap(),
            missingSlot = SlotSpec(name = "duration", promptTemplate = "For how long?"),
        )
        // A pending timer slot makes the chat mic a Command capture.
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Command) } returns
            VoiceInputStartResult.Started(1L)
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        val gate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("Sure. I can set that up for you right now. What time should I set the alarm for?"))
            gate.await()
            emit(GenerationResult.Complete(durationMs = 1L))
        }
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Command, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        val spoken = streamedChunks.joinToString(" ") { it.first }
        assertTrue(spoken.contains("What time should I set the alarm for"), "the slot question was cut: $streamedChunks")
        assertFalse(spoken.contains("too hot"), "the notice spoke before the question ended: $streamedChunks")

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        assertTrue(streamedChunks.any { it.first.contains("too hot") }, "the notice was not spoken: $streamedChunks")
        assertEquals(1, streamedChunks.count { it.first.contains("too hot") }, "the notice must be spoken once: $streamedChunks")
    }

    @Test
    fun `the start rule skips during a hand-off ack and the reply plays in full`() = runTest(dispatcher) {
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        val gate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("Jandals are sandals for the whole walk home in the sun. They dry quickly."))
            gate.await()
            emit(GenerationResult.Complete(durationMs = 1L))
        }
        val viewModel = createViewModel()
        advanceUntilIdle()
        // speakResponse=true sets handoffAckMayBePlaying: the reply waits for the ack line to stop.
        viewModel.submitInitialQueryIfNeeded("tell me about jandals", speakResponse = true)
        advanceUntilIdle()
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        // The reply has not spoken: it is waiting for the hand-off ack, and the start rule is skipped.
        assertTrue(streamedChunks.isEmpty(), "the reply spoke over the hand-off line: $streamedChunks")

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        val spoken = streamedChunks.joinToString(" ") { it.first }
        assertTrue(spoken.contains("They dry quickly"), "the reply was cut at CRITICAL start: $streamedChunks")
        assertTrue(streamedChunks.none { it.first.contains("too hot") }, "the start rule fired during the hand-off ack: $streamedChunks")
    }

    @Test
    fun `the start rule re-arms the mic once for the notice's own speech in BackAndForth`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        val gate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("A short story for the walk home in the evening sun. It was long. The day ended quietly."))
            gate.await()
            emit(GenerationResult.Complete(durationMs = 1L))
        }
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startBackAndForthVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        // CRITICAL lands after generation and before the reply's speech starts.
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        runCurrent()
        gate.complete(Unit)
        // runCurrent, not advanceUntilIdle: the notice's bounded drain wait must not elapse before the stop.
        runCurrent()
        io.mockk.clearMocks(voiceInputController, answers = false, recordedCalls = true, childMocks = false, verificationMarks = true, exclusionRules = false)

        // The first chunk's stop must not re-arm the mic while the notice waits to speak.
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        coVerify(exactly = 0) { voiceInputController.startListening(any()) }

        // The notice's own speech ends: exactly one re-arm.
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        coVerify(exactly = 1) { voiceInputController.startListening(any()) }
    }

    @Test
    fun `a one-shot slot question at CRITICAL re-listens once in Command mode after the notice`() = runTest(dispatcher) {
        every { slotFillerManager.pendingRequestFor("conv-existing") } returns PendingSlotRequest(
            intentName = "set_timer",
            existingParams = emptyMap(),
            missingSlot = SlotSpec(name = "duration", promptTemplate = "For how long?"),
        )
        // A pending timer slot makes the chat mic a Command capture.
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Command) } returns
            VoiceInputStartResult.Started(1L)
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        val gate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("Sure. I can set that up for you right now. What time should I set the alarm for?"))
            gate.await()
            emit(GenerationResult.Complete(durationMs = 1L))
        }
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Command, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        // The question is spoken in full.
        val spoken = streamedChunks.joinToString(" ") { it.first }
        assertTrue(spoken.contains("What time should I set the alarm for"), "the slot question was cut: $streamedChunks")
        io.mockk.clearMocks(voiceInputController, answers = false, recordedCalls = true, childMocks = false, verificationMarks = true, exclusionRules = false)

        // The question's stop must not re-listen while the notice waits to speak.
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        coVerify(exactly = 0) { voiceInputController.startListening(any()) }

        // The notice's own speech ends: exactly one Command re-listen.
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Command) }
    }

    @Test
    fun `a second voice turn started at CRITICAL is refused and the start rule does not fire again`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        every { quickIntentRouter.route("Tell me a joke") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a joke")
        val gate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("A short story for the walk home in the evening sun. It was long. The day ended quietly."))
            gate.await()
            emit(GenerationResult.Complete(durationMs = 1L))
        }
        val viewModel = createViewModel()
        advanceUntilIdle()
        // First voice turn: generation starts at NORMAL, then CRITICAL lands before the reply's speech starts.
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        val firstSpoken = streamedChunks.joinToString(" ") { it.first }
        assertTrue(firstSpoken.contains("evening sun"), "the first reply was not spoken: $streamedChunks")
        assertFalse(firstSpoken.contains("It was long"), "the first reply was not cut: $streamedChunks")
        assertEquals(1, streamedChunks.count { it.first.contains("too hot") }, "the first notice was not spoken once: $streamedChunks")
        // The notice's own speech ends so the turn state is clean for the second turn.
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        // A second voice turn started at CRITICAL is refused by the model gate (#2324): no reply is generated,
        // the refusal speaks the notice in full, and the start rule does not fire again.
        streamedChunks.clear()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a joke", captureSessionId = 1L))
        advanceUntilIdle()
        val secondSpoken = streamedChunks.joinToString(" ") { it.first }
        assertFalse(secondSpoken.contains("joke"), "the refused turn generated a reply: $streamedChunks")
        assertTrue(secondSpoken.contains("too hot"), "the refusal did not speak the notice: $streamedChunks")
        assertEquals(1, streamedChunks.count { it.first.contains("too hot") }, "the refusal notice was doubled: $streamedChunks")
    }

    @Test
    fun `a model refusal equal to the notice is spoken once, not doubled`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        val gate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token(THERMAL_CRITICAL_NOTICE))
            gate.await()
            emit(GenerationResult.Complete(durationMs = 1L))
        }
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        // CRITICAL lands after generation has produced the refusal reply and before its speech starts.
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        val spoken = streamedChunks.joinToString(" ") { it.first }
        assertTrue(spoken.contains("too hot"), "the notice was not spoken: $streamedChunks")
        assertEquals(1, streamedChunks.count { it.first.contains("too hot") }, "the notice was doubled: $streamedChunks")
    }

    @Test
    fun `the heat cut speaks two streamed chunks as the cut instead of restarting chunk 1`() = runTest(dispatcher) {
        coEvery { voiceOutputController.openPreSynthesisedSession(any()) } returns voiceHeldSession
        every { quickIntentRouter.route("Tell me a story") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Tell me a story")
        val gate = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("The first sentence here is long enough to stand alone. "))
            emit(GenerationResult.Token("The second sentence is long enough to stand on its own as a proper chunk here."))
            // A third sentence keeps the second sentence end inside the prefix, so the stream queues both chunks.
            emit(GenerationResult.Token(" The crowd laughed and asked for more."))
            gate.await()
            emit(GenerationResult.Complete(durationMs = 1L))
        }
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Tell me a story", captureSessionId = 1L))
        advanceUntilIdle()
        // CRITICAL lands after the stream queued two chunks and before the reply's speech starts.
        heatGovernorForDrain.onStatus(android.os.PowerManager.THERMAL_STATUS_CRITICAL)
        runCurrent()
        gate.complete(Unit)
        // runCurrent, not advanceUntilIdle: the notice's bounded drain wait must not elapse and speak over the hold.
        runCurrent()

        // The held session is used: no new session is opened and chunk 1 is not restarted.
        coVerify(exactly = 0) { voiceOutputController.openStreamingSession(any()) }
        assertTrue(heldChunks.any { it.first.contains("first sentence") }, "the streamed chunks were not spoken: $heldChunks")
        assertTrue(heldChunks.any { it.first.contains("proper chunk") }, "the second streamed chunk was not spoken: $heldChunks")
    }

    /**
     * #2473 — a real KernelAIToolSet records the action, so the blank reply's confirmations come from the
     * real tool outcome. The toolset's three reply predicates delegate to it; nothing mocks the spoken text.
     */
    private fun realActionToolSet(): KernelAIToolSet {
        val realToolSet = KernelAIToolSet(
            object : dagger.Lazy<SkillRegistry> {
                override fun get(): SkillRegistry = skillRegistry
            },
        )
        every { kernelAIToolSet.wasToolCalled() } answers { realToolSet.wasToolCalled() }
        every { kernelAIToolSet.actionSuccessTextInCurrentAttempt() } answers { realToolSet.actionSuccessTextInCurrentAttempt() }
        every { kernelAIToolSet.actionSuccessSpokenTextInCurrentAttempt() } answers {
            realToolSet.actionSuccessSpokenTextInCurrentAttempt()
        }
        return realToolSet
    }

    /** #2452 — the check on model-written memories passes; its own tests cover when it does not. */
    private fun supportedMemoryCheck(): SavedMemoryCheck = mockk<SavedMemoryCheck>().also {
        coEvery { it.verdict(any(), any(), any()) } returns SavedMemoryVerdict.SUPPORTED
        coEvery { it.chat(any()) } returns emptyList()
    }

    @Test
    fun `voice turn after a blank reply to save_memory speaks the saved fact, never the check mark or quotes`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Remember apples") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Remember apples")
        // The real SaveMemorySkill, with its repositories mocked, produces the success text.
        val embeddings = mockk<EmbeddingEngine>(relaxed = true)
        coEvery { embeddings.embedDocument(any()) } returns floatArrayOf(0.1f)
        every { skillRegistry.get("save_memory") } returns
            SaveMemorySkill(mockk(relaxed = true), embeddings, mockk(relaxed = true), mockk(relaxed = true), supportedMemoryCheck())
        val realToolSet = realActionToolSet()
        every { inferenceEngine.generate(any()) } returns flow {
            realToolSet.saveMemory("apples")
            emit(GenerationResult.Complete(durationMs = 0))
        }

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Remember apples", captureSessionId = 1L))
        advanceUntilIdle()

        assertEquals("You: Remember apples\nJandal: \u2713 Saved: \"apples\".", viewModel.getConversationAsText())
        assertEquals(listOf("Saved. apples." to true), streamedChunks)
    }

    @Test
    fun `voice turn after a blank reply to run_intent speaks its confirmation when the skill gives no spoken summary`() =
        runTest(dispatcher) {
            every { quickIntentRouter.route("Set an alarm for 7") } returns
                QuickIntentRouter.RouteResult.FallThrough(input = "Set an alarm for 7")
            every { skillRegistry.get("run_intent") } returns object : Skill {
                override val name = "run_intent"
                override val description = "Run intent"
                override val schema = SkillSchema(required = listOf("intent_name"))

                override suspend fun execute(call: SkillCall): SkillResult = SkillResult.Success("Alarm set for 7 AM.")
            }
            val realToolSet = realActionToolSet()
            every { inferenceEngine.generate(any()) } returns flow {
                realToolSet.runIntent("set_alarm", """{"hour":"7"}""")
                emit(GenerationResult.Complete(durationMs = 0))
            }

            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.startVoiceInput()
            voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Set an alarm for 7", captureSessionId = 1L))
            advanceUntilIdle()

            assertEquals("You: Set an alarm for 7\nJandal: Alarm set for 7 AM.", viewModel.getConversationAsText())
            assertEquals(listOf("Alarm set for 7 AM." to true), streamedChunks)
        }


    /** #2865: a cut-off partial or a promoted yes or no answers a confirm this test has just opened. */
    private suspend fun TestScope.sendPromotedPartial(vm: ChatViewModel, text: String) {
        vm.startVoiceInput()
        advanceUntilIdle()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Command, text, captureSessionId = 1L, fromPartial = true))
        advanceUntilIdle()
    }

    /** #2865: a medium-risk slot fill that recovered ends on "Shall I go ahead?" and holds its intent for a yes. */
    private fun TestScope.openRecoveryGoAhead(vm: ChatViewModel) {
        vm.onInputChanged("dentist")
        vm.sendMessage()
        advanceUntilIdle()
        assertTrue(vm.getConversationAsText().contains("Shall I go ahead?"))
        // The slot is filled: later replies are for the confirm, not the slot filler.
        every { slotFillerManager.consumesReplyOrDropsQuestion(any(), any()) } returns false
    }

    @Test
    fun `#2865 a promoted yes to the recovery go-ahead runs the held intent`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        recoveryConfirmSetup(calls)
        val viewModel = createViewModel()
        advanceUntilIdle()
        openRecoveryGoAhead(viewModel)
        assertEquals(emptyList<SkillCall>(), calls)

        sendPromotedPartial(viewModel, "yes")

        assertEquals(1, calls.size)
    }

    @Test
    fun `#2865 a promoted no to the recovery go-ahead runs nothing`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        recoveryConfirmSetup(calls)
        val viewModel = createViewModel()
        advanceUntilIdle()
        openRecoveryGoAhead(viewModel)

        sendPromotedPartial(viewModel, "no")

        assertEquals(emptyList<SkillCall>(), calls)
    }

    @Test
    fun `#2865 a promoted cut-off command at the recovery go-ahead re-prompts and runs nothing`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        recoveryConfirmSetup(calls)
        val viewModel = createViewModel()
        advanceUntilIdle()
        openRecoveryGoAhead(viewModel)

        sendPromotedPartial(viewModel, "Add flower")

        assertEquals(emptyList<SkillCall>(), calls)
        coVerify(atLeast = 2) { voiceInputController.startListening(any()) }
    }

    @Test
    fun `#2865 a promoted yes to the classifier offer runs the offered intent`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        classifierConfirmSetup(calls)
        val viewModel = createViewModel()
        advanceUntilIdle()
        openClassifierOffer(viewModel)
        assertEquals(emptyList<SkillCall>(), calls)

        sendPromotedPartial(viewModel, "yes")

        assertEquals(1, calls.size)
    }

    @Test
    fun `#2865 a promoted no to the classifier offer runs nothing`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        classifierConfirmSetup(calls)
        val viewModel = createViewModel()
        advanceUntilIdle()
        openClassifierOffer(viewModel)

        sendPromotedPartial(viewModel, "no")

        assertEquals(emptyList<SkillCall>(), calls)
    }

    @Test
    fun `#2865 a promoted cut-off command at the classifier offer re-prompts and runs nothing`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        classifierConfirmSetup(calls)
        val viewModel = createViewModel()
        advanceUntilIdle()
        openClassifierOffer(viewModel)

        sendPromotedPartial(viewModel, "Add flower")

        assertEquals(emptyList<SkillCall>(), calls)
        coVerify(atLeast = 2) { voiceInputController.startListening(any()) }
    }

    private fun recoveryConfirmSetup(calls: MutableList<SkillCall>) {
        every { skillRegistry.get("run_intent") } returns recordingRunIntent(calls)
        every { slotFillerManager.consumesReplyOrDropsQuestion(any(), any()) } returns true
        every { slotFillerManager.isRecovery(any()) } returns true
        every { slotFillerManager.onUserReply(any(), any(), any(), any()) } returns SlotFillResult.Completed(
            intentName = "create_calendar_event",
            params = mapOf("title" to "dentist", "date" to "2026-12-22"),
        )
    }

    private fun classifierConfirmSetup(calls: MutableList<SkillCall>) {
        every { skillRegistry.get("run_intent") } returns recordingRunIntent(calls)
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(input = "")
        every { quickIntentRouter.route("turn on the flashlight") } returns QuickIntentRouter.RouteResult.ClassifierMatch(
            intent = QuickIntentRouter.MatchedIntent(intentName = "toggle_flashlight_on", params = emptyMap(), source = "classifier"),
            confidence = 0.7f,
            needsConfirmation = true,
        )
    }

    private fun TestScope.openClassifierOffer(vm: ChatViewModel) {
        vm.onInputChanged("turn on the flashlight")
        vm.sendMessage()
        advanceUntilIdle()
    }


    @Test
    fun `#2865 a promoted please at the recovery go-ahead re-prompts and runs nothing`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        recoveryConfirmSetup(calls)
        val viewModel = createViewModel()
        advanceUntilIdle()
        openRecoveryGoAhead(viewModel)

        sendPromotedPartial(viewModel, "Please")

        assertEquals(emptyList<SkillCall>(), calls)
        coVerify(atLeast = 2) { voiceInputController.startListening(any()) }
    }

    @Test
    fun `#2865 a promoted okay at the recovery go-ahead re-prompts and runs nothing`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        recoveryConfirmSetup(calls)
        val viewModel = createViewModel()
        advanceUntilIdle()
        openRecoveryGoAhead(viewModel)

        sendPromotedPartial(viewModel, "Okay")

        assertEquals(emptyList<SkillCall>(), calls)
        coVerify(atLeast = 2) { voiceInputController.startListening(any()) }
    }

    @Test
    fun `#2865 a promoted please at the classifier offer re-prompts and runs nothing`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        classifierConfirmSetup(calls)
        val viewModel = createViewModel()
        advanceUntilIdle()
        openClassifierOffer(viewModel)

        sendPromotedPartial(viewModel, "Please")

        assertEquals(emptyList<SkillCall>(), calls)
        coVerify(atLeast = 2) { voiceInputController.startListening(any()) }
    }

    @Test
    fun `#2865 a promoted okay at the classifier offer re-prompts and runs nothing`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        classifierConfirmSetup(calls)
        val viewModel = createViewModel()
        advanceUntilIdle()
        openClassifierOffer(viewModel)

        sendPromotedPartial(viewModel, "Okay")

        assertEquals(emptyList<SkillCall>(), calls)
        coVerify(atLeast = 2) { voiceInputController.startListening(any()) }
    }

    @Test
    fun `a refused back-and-forth reply keeps the mic closed instead of re-arming (#2372)`() = runTest(dispatcher) {
        every { quickIntentRouter.route("Hello refused") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "Hello refused")

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startBackAndForthVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Hello refused", captureSessionId = 1L))
        advanceUntilIdle()

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingRefused)
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertTrue(viewModel.voiceCaptureState.value !is ChatViewModel.VoiceCaptureState.Listening)
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
    }

    @Test
    fun `a refused one-shot slot question does not reopen the mic (#2372)`() = runTest(dispatcher) {
        val timerSlot = SlotSpec(name = "duration", promptTemplate = "How long would you like the timer for?")
        var slotOpen = false
        every { slotFillerManager.startSlotFill(any(), any()) } answers { slotOpen = true }
        every { slotFillerManager.pendingRequestFor(any()) } answers {
            if (slotOpen) {
                PendingSlotRequest(intentName = "set_timer", existingParams = emptyMap(), missingSlot = timerSlot)
            } else {
                null
            }
        }
        every { quickIntentRouter.route("Set a timer") } returns QuickIntentRouter.RouteResult.NeedsSlot(
            intent = QuickIntentRouter.MatchedIntent(intentName = "set_timer", params = emptyMap()),
            missingSlot = timerSlot,
        )
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Command) } returns
            VoiceInputStartResult.Started(1L)

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Set a timer", captureSessionId = 1L))
        advanceUntilIdle()

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingRefused)
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        coVerify(exactly = 0) { voiceInputController.startListening(VoiceCaptureMode.Command) }
        assertTrue(viewModel.voiceMode.value == null, "voice mode must end after a refused question")
    }

    /** #3127: the recogniser ends with error 7 after it recognised [heard]. */
    private fun noMatchAfter(heard: String?, mode: VoiceCaptureMode = VoiceCaptureMode.Dictation) = VoiceInputEvent.Error(
        mode = mode,
        message = com.kernel.ai.core.voice.SILENCE_MESSAGE_NATIVE_NO_MATCH,
        captureSessionId = 1L,
        heardText = heard,
    )

    private fun inputTextOf(vm: ChatViewModel): String = (vm.uiState.value as ChatUiState.Ready).inputText

    @Test
    fun `#3127 words heard before error 7 go into the text box, nothing runs and the mic stays closed`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        val ui = launch { viewModel.uiState.collect {} }
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()

        voiceInputEvents.emit(VoiceInputEvent.PartialTranscript(VoiceCaptureMode.Dictation, "Remind me to feed the cat", 1L))
        voiceInputEvents.emit(noMatchAfter("Remind me to feed the cat"))
        voiceInputEvents.emit(VoiceInputEvent.ListeningStopped(VoiceCaptureMode.Dictation, 1L))
        advanceUntilIdle()

        assertEquals("Remind me to feed the cat", inputTextOf(viewModel))
        assertEquals(HEARD_TEXT_NOTICE, (viewModel.uiState.value as ChatUiState.Ready).error)
        assertEquals(ChatViewModel.VoiceCaptureState.Idle, viewModel.voiceCaptureState.value)
        assertEquals("", viewModel.getConversationAsText())
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
        coVerify(exactly = 1) { voiceOutputController.speak(match { it.text == HEARD_TEXT_NOTICE }) }
        ui.cancel()
    }

    @Test
    fun `#3127 words heard on the retry go into the text box too`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        val ui = launch { viewModel.uiState.collect {} }
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()

        voiceInputEvents.emit(noMatchAfter(null))
        advanceUntilIdle()
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
        assertEquals("", inputTextOf(viewModel))

        voiceInputEvents.emit(noMatchAfter("Remind me to feed the cat"))
        advanceUntilIdle()
        assertEquals("Remind me to feed the cat", inputTextOf(viewModel))
        coVerify(exactly = 2) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
        ui.cancel()
    }

    @Test
    fun `#3127 the echo of the re-prompt before error 7 is silence, not words for the text box`() = runTest(dispatcher) {
        val viewModel = createViewModel()
        val ui = launch { viewModel.uiState.collect {} }
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()
        voiceInputEvents.emit(noMatchAfter(null))
        advanceUntilIdle()

        voiceInputEvents.emit(noMatchAfter("Sorry, I didn't catch that. Please try again."))
        advanceUntilIdle()
        assertEquals("", inputTextOf(viewModel))
        ui.cancel()
    }

    @Test
    fun `#3127 a half-heard time for an open question is asked again and never used`() = runTest(dispatcher) {
        val question = PendingSlotRequest(
            intentName = "set_alarm",
            existingParams = emptyMap(),
            missingSlot = SlotSpec(name = "time", promptTemplate = "What time?"),
        )
        every { slotFillerManager.pendingRequestFor("conv-existing") } returns question
        every { slotFillerManager.hasPendingFor("conv-existing") } returns true
        every { slotFillerManager.consumesReplyOrDropsQuestion("conv-existing", any()) } returns true
        every { slotFillerManager.onMissedReply("conv-existing") } returns SlotFillResult.NeedsMore(question.withMiss()!!)
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Command) } returns VoiceInputStartResult.Started(1L)
        val viewModel = createViewModel()
        val ui = launch { viewModel.uiState.collect {} }
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()

        voiceInputEvents.emit(noMatchAfter("seven", VoiceCaptureMode.Command))
        advanceUntilIdle()

        assertEquals("", inputTextOf(viewModel))
        verify(exactly = 1) { slotFillerManager.onMissedReply(any()) }
        ui.cancel()
    }

    @Test
    fun `#3127 an explicit call for help heard before error 7 runs with the dialler only`() = runTest(dispatcher) {
        every { quickIntentRouter.emergencyCallInCutWords("call the police", any()) } returns
            QuickIntentRouter.MatchedIntent("make_call", mapOf("contact" to "the police", QuickIntentRouter.DIALLER_ONLY to "true"))
        every { quickIntentRouter.isEmergencyCall("call the police", any()) } returns true
        every { quickIntentRouter.route("call the police") } returns
            QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("make_call", mapOf("contact" to "the police")))
        val calls = mutableListOf<Map<String, String>>()
        val skill = mockk<Skill>()
        every { skill.name } returns "make_call"
        coEvery { skill.execute(any()) } coAnswers {
            calls += firstArg<SkillCall>().arguments
            SkillResult.DirectReply("Press call to ring 111.")
        }
        every { skillRegistry.get("make_call") } returns skill
        val viewModel = createViewModel()
        val ui = launch { viewModel.uiState.collect {} }
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()

        voiceInputEvents.emit(noMatchAfter("call the police"))
        advanceUntilIdle()

        assertEquals(listOf(mapOf("contact" to "the police", "dialler_only" to "true")), calls)
        assertTrue(viewModel.getConversationAsText().startsWith("You: call the police"))
        assertEquals("", inputTextOf(viewModel))
        // The last look over a reply (#3187) leaves the app's own text, and the opened dialler ends the danger.
        coVerify(exactly = 1) {
            conversationRepository.addMessage(
                any(), "assistant", "Press call to ring 111.", any(),
                match { json -> StartedContacts.of(json).single().isEmergency }, any(),
            )
        }
        assertEquals("Press call to ring 111.", streamedChunks.joinToString(" ") { it.first }.trim())
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.Dictation) }
        ui.cancel()
    }

    @Test
    fun `#3127 words that only the wide check takes for a call for help go into the text box`() = runTest(dispatcher) {
        every { quickIntentRouter.isEmergencyCall("emergency", any()) } returns true
        val viewModel = createViewModel()
        val ui = launch { viewModel.uiState.collect {} }
        advanceUntilIdle()
        viewModel.startVoiceInput()
        advanceUntilIdle()

        voiceInputEvents.emit(noMatchAfter("emergency"))
        advanceUntilIdle()

        assertEquals("emergency", inputTextOf(viewModel))
        assertEquals("", viewModel.getConversationAsText())
        ui.cancel()
    }
}

private class ChatAdmissionAwareVoiceInputController(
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
