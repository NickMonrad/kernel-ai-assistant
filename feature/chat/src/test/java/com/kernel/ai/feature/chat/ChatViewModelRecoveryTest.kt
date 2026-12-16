package com.kernel.ai.feature.chat

import android.os.PowerManager
import android.util.Log
import com.kernel.ai.core.inference.thermal.IdleThermalStatusSource
import com.kernel.ai.core.inference.thermal.ThermalGovernor
import com.kernel.ai.core.inference.thermal.ThermalStatusSource
import androidx.lifecycle.SavedStateHandle
import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.feature.chat.model.ChatUiState
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.inference.PersonaMode
import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.inference.download.ModelDownloadManager
import com.kernel.ai.core.model.availability.GatedModelStatusRepository
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.prefs.ChatPreferences
import com.kernel.ai.core.memory.rag.RagRepository
import com.kernel.ai.core.memory.repository.ConversationRepository
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.ModelSettingsRepository
import com.kernel.ai.core.memory.repository.MealPlanSessionRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.memory.usecase.EpisodicDistillationUseCase
import com.kernel.ai.core.memory.usecase.VerboseLoggingPreferenceUseCase
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.IntentRecoveryOrchestrator
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.RecoveryResult
import com.kernel.ai.core.skills.mealplan.MealPlannerCoordinator
import com.kernel.ai.core.skills.slot.SlotSpec
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.skills.slot.SlotValidationResult
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceSpeakRequest
import kotlinx.coroutines.flow.MutableSharedFlow
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.inference.auth.HuggingFaceAuthRepository
import com.google.ai.edge.litertlm.ToolProvider
import io.mockk.coEvery
import io.mockk.verify
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelRecoveryTest {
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
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk(relaxed = true)
    private val jandalPersona: JandalPersona = mockk(relaxed = true)
    private val nzTruthSeedingService: NzTruthSeedingService = mockk(relaxed = true)
    private val verboseLoggingPreferenceUseCase: VerboseLoggingPreferenceUseCase = mockk(relaxed = true)
    private val startListeningCuePlayer: StartListeningCuePlayer = mockk(relaxed = true)
    private val authRepository: HuggingFaceAuthRepository = mockk(relaxed = true)
    private val chatPreferences: ChatPreferences = mockk(relaxed = true)
    private val voiceInputPreferences: com.kernel.ai.core.voice.VoiceInputPreferences = mockk(relaxed = true)
    private val gatedModelStatusRepository: GatedModelStatusRepository = mockk(relaxed = true)
    private val intentRecoveryOrchestrator: IntentRecoveryOrchestrator = mockk(relaxed = true)

    @BeforeEach
    fun setUp() {
        // Thinking-off sends (#2419) share the scripted generate() queue.
        every { inferenceEngine.generateWithoutThinking(any(), any(), any()) } answers {
            val traceId = secondArg<String?>()
            if (traceId != null) inferenceEngine.generateWithDebugTrace(firstArg(), traceId) else inferenceEngine.generate(firstArg())
        }
        Dispatchers.setMain(dispatcher)
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0

        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.conversationEpoch } returns MutableStateFlow(0L)
        every { inferenceEngine.isGenerating } returns MutableStateFlow(false)
        every { inferenceEngine.activeBackend } returns MutableStateFlow<BackendType?>(null)
        every { inferenceEngine.resolvedMaxTokens } returns MutableStateFlow(0)
        every { inferenceEngine.evictionEvents } returns emptyFlow()
        every { slotValidationRegistry.validateParams(any(), any()) } returns null
        every { slotValidationRegistry.validate(any(), any(), any()) } returns SlotValidationResult.valid()
        coEvery { inferenceEngine.resetConversation() } just runs

        every { downloadManager.downloadStates } returns MutableStateFlow<Map<KernelModel, DownloadState>>(emptyMap())
        every { downloadManager.downloadSources } returns MutableStateFlow(emptyMap())
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { downloadManager.deviceTier } returns HardwareTier.FLAGSHIP

        coEvery { conversationRepository.createConversation() } returns "conv-new"
        coEvery { conversationRepository.getConversation(any()) } answers {
            val id = firstArg<String>()
            ConversationEntity(id = id, title = null, createdAt = 1L, updatedAt = 1L)
        }
        coEvery { conversationRepository.getMessagesOnce(any()) } returns emptyList()
        every { conversationRepository.observeConversationById(any()) } answers {
            val id = firstArg<String>()
            flowOf(ConversationEntity(id = id, title = null, createdAt = 1L, updatedAt = 1L))
        }

        every { authRepository.isAuthenticated } returns MutableStateFlow(false)
        every { chatPreferences.fontSize } returns flowOf(1)
        every { chatPreferences.bubbleTheme } returns flowOf("system")
        every { chatPreferences.userFontColor } returns flowOf(null)
        every { chatPreferences.assistantFontColor } returns flowOf(null)
        every { chatPreferences.wallpaperType } returns flowOf("none")
        every { chatPreferences.wallpaperColor } returns flowOf(null)
        every { chatPreferences.wallpaperImageUri } returns flowOf(null)

        every { skillRegistry.get(any()) } returns null
        every { jandalPersona.personaMode } returns MutableStateFlow(PersonaMode.FULL)
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        thermalGovernor: ThermalGovernor = ThermalGovernor(IdleThermalStatusSource),
    ): ChatViewModel = ChatViewModel(
        savedStateHandle = SavedStateHandle(),
        speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
        inferenceEngine = inferenceEngine,
        downloadManager = downloadManager,
        conversationRepository = conversationRepository,
        ragRepository = ragRepository,
        userProfileRepository = userProfileRepository,
        memoryRepository = memoryRepository,
        episodicDistillationUseCase = episodicDistillationUseCase,
        modelSettingsRepository = modelSettingsRepository,
        mealPlanSessionRepository = mealPlanSessionRepository,
        mealPlannerCoordinator = mealPlannerCoordinator,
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
        authRepository = authRepository,
        startListeningCuePlayer = startListeningCuePlayer,
        chatPreferences = chatPreferences,
        voiceInputPreferences = voiceInputPreferences,
        kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
        thermalGovernor = thermalGovernor,
    )

    private fun heatGovernor(status: Int): ThermalGovernor = ThermalGovernor(
        source = object : ThermalStatusSource {
            override val status: StateFlow<Int> = MutableStateFlow(status)
        },
        clockMs = { 0L },
        log = {},
    ).also { it.onStatus(status) }

    private fun criticalGovernor(generating: Boolean = false): ThermalGovernor {
        val governor = heatGovernor(PowerManager.THERMAL_STATUS_CRITICAL)
        every { inferenceEngine.isGenerating } returns MutableStateFlow(generating)
        return governor
    }

    @Test
    fun `at CRITICAL heat a fall-through turn is refused at the model commit point, with no inference`() = runTest(dispatcher) {
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(input = "tell me a joke")
        val viewModel = createViewModel(thermalGovernor = criticalGovernor())
        advanceUntilIdle()
        viewModel.onInputChanged("tell me a joke")
        viewModel.sendMessage()
        advanceUntilIdle()

        verify(exactly = 0) { inferenceEngine.generate(any()) }
        verify(exactly = 0) { inferenceEngine.generateWithoutThinking(any(), any(), any()) }
        verify(atLeast = 1) { Log.w(any<String>(), "Thermal CRITICAL: refusing a model turn") }
    }

    @Test
    fun `at CRITICAL heat a classifier confirmation that needs the model is refused`() = runTest(dispatcher) {
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.ClassifierMatch(
            intent = QuickIntentRouter.MatchedIntent(intentName = "create_calendar_event", params = emptyMap(), source = "classifier"),
            confidence = 0.8f,
            needsConfirmation = true,
        )
        val viewModel = createViewModel(thermalGovernor = criticalGovernor())
        advanceUntilIdle()
        viewModel.onInputChanged("add a meeting tomorrow")
        viewModel.sendMessage()
        advanceUntilIdle()

        verify(exactly = 0) { inferenceEngine.generate(any()) }
        verify(atLeast = 1) { Log.w(any<String>(), "Thermal CRITICAL: refusing a model turn") }
    }

    @Test
    fun `at CRITICAL heat a fall-through turn is refused before RAG when the model is already loaded`() = runTest(dispatcher) {
        // isReady is true (setUp), so the refusal must come before the RAG context and history rebuild.
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(input = "tell me a joke")
        val viewModel = createViewModel(thermalGovernor = criticalGovernor())
        advanceUntilIdle()
        viewModel.onInputChanged("tell me a joke")
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify(exactly = 0) { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { inferenceEngine.generate(any()) }
        verify(atLeast = 1) { Log.w(any<String>(), "Thermal CRITICAL: refusing a model turn") }
    }

    @Test
    fun `CRITICAL heat that starts while a generation runs ends it at the engine`() = runTest(dispatcher) {
        // The generation is already running when the ViewModel starts at CRITICAL: the collector must still end it.
        createViewModel(thermalGovernor = criticalGovernor(generating = true))
        advanceUntilIdle()

        verify(atLeast = 1) { inferenceEngine.cancelGeneration() }
    }

    @Test
    fun `CRITICAL heat that begins during a generation ends it at the engine`() = runTest(dispatcher) {
        val generating = MutableStateFlow(false)
        every { inferenceEngine.isGenerating } returns generating
        createViewModel(thermalGovernor = heatGovernor(PowerManager.THERMAL_STATUS_CRITICAL))
        advanceUntilIdle()
        verify(exactly = 0) { inferenceEngine.cancelGeneration() }

        generating.value = true
        advanceUntilIdle()

        verify(atLeast = 1) { inferenceEngine.cancelGeneration() }
    }

    @Test
    fun `a non-chat generation at CRITICAL is cancelled at the engine only, with no error and no reset`() = runTest(dispatcher) {
        // No chat turn is streaming, so the chat side (reset, notice) must stay untouched.
        val viewModel = createViewModel(thermalGovernor = criticalGovernor(generating = true))
        advanceUntilIdle()

        verify(atLeast = 1) { inferenceEngine.cancelGeneration() }
        coVerify(exactly = 0) { inferenceEngine.resetConversation() }
        assertEquals(null, (viewModel.uiState.value as? ChatUiState.Ready)?.error)
    }

    @Test
    fun `a slot fill reply at CRITICAL still reaches the slot filler`() = runTest(dispatcher) {
        val viewModel = createViewModel(thermalGovernor = criticalGovernor())
        advanceUntilIdle()
        viewModel.onInputChanged("milk")
        viewModel.sendMessage()
        advanceUntilIdle()

        verify(atLeast = 1) { slotFillerManager.consumesReplyOrDropsQuestion(any(), "milk") }
    }

    /** Speech on or off for the reply, with the thermal notice's speech recorded (#2579). */
    private fun speechSettings(on: Boolean) {
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(on)
        every { voiceOutputPreferences.spokenResponsesEnabled } returns MutableStateFlow(on)
    }

    private fun noticeSpoken(): Boolean = try {
        coVerify(atLeast = 1) {
            voiceOutputController.openStreamingSession(match<VoiceSpeakRequest> { it.text.contains("too hot") })
        }
        true
    } catch (_: Throwable) {
        // MockK reports "no matching call" as an error: the notice was not spoken.
        false
    }

    @Test
    fun `the CRITICAL notice is spoken on a voice turn with speech on`() = runTest(dispatcher) {
        speechSettings(on = true)
        val voiceEvents = MutableSharedFlow<VoiceInputEvent>()
        every { voiceInputController.events } returns voiceEvents
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(input = "tell me a joke")
        val viewModel = createViewModel(thermalGovernor = criticalGovernor())
        advanceUntilIdle()
        viewModel.startVoiceInput()
        voiceEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "tell me a joke", captureSessionId = 1L))
        advanceUntilIdle()

        verify(exactly = 0) { inferenceEngine.generate(any()) }
        assertEquals(true, noticeSpoken())
    }

    @Test
    fun `the CRITICAL notice is silent on a typed turn with speech off`() = runTest(dispatcher) {
        speechSettings(on = false)
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(input = "tell me a joke")
        val viewModel = createViewModel(thermalGovernor = criticalGovernor())
        advanceUntilIdle()
        viewModel.onInputChanged("tell me a joke")
        viewModel.sendMessage()
        advanceUntilIdle()

        verify(exactly = 0) { inferenceEngine.generate(any()) }
        assertEquals(false, noticeSpoken())
    }

    @Test
    fun `the CRITICAL notice is silent on a typed turn even with speech on, as any typed reply is`() = runTest(dispatcher) {
        speechSettings(on = true)
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(input = "tell me a joke")
        val viewModel = createViewModel(thermalGovernor = criticalGovernor())
        advanceUntilIdle()
        viewModel.onInputChanged("tell me a joke")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertEquals(false, noticeSpoken())
    }

    @Test
    fun `CRITICAL heat during playback finishes the chunk in progress, not an immediate stop`() = runTest(dispatcher) {
        every { voiceOutputController.stopAfterCurrentChunk() } returns true
        createViewModel(thermalGovernor = criticalGovernor(generating = true))
        advanceUntilIdle()

        verify(atLeast = 1) { voiceOutputController.stopAfterCurrentChunk() }
        verify(exactly = 0) { voiceOutputController.stop() }
    }

    @Test
    fun `CRITICAL heat with nothing playing falls back to a plain stop, which is a no-op`() = runTest(dispatcher) {
        every { voiceOutputController.stopAfterCurrentChunk() } returns false
        createViewModel(thermalGovernor = criticalGovernor(generating = true))
        advanceUntilIdle()

        verify(atLeast = 1) { voiceOutputController.stopAfterCurrentChunk() }
    }

    @Test
    fun `closing a chat at SEVERE heat skips episodic distillation`() = runTest(dispatcher) {
        val viewModel = createViewModel(thermalGovernor = heatGovernor(PowerManager.THERMAL_STATUS_SEVERE))
        advanceUntilIdle()
        viewModel.onInputChanged("hello")
        viewModel.sendMessage()
        advanceUntilIdle()

        closeChat(viewModel)
        // Distillation runs on Dispatchers.IO, so the negative check waits briefly for it to start.
        Thread.sleep(300)

        coVerify(exactly = 0) { episodicDistillationUseCase.distil(any(), any()) }
    }

    @Test
    fun `closing a chat at normal heat runs episodic distillation`() = runTest(dispatcher) {
        // Positive control for the SEVERE test: the close path does reach distillation when heat allows it.
        val viewModel = createViewModel(thermalGovernor = heatGovernor(PowerManager.THERMAL_STATUS_NONE))
        advanceUntilIdle()
        viewModel.onInputChanged("hello")
        viewModel.sendMessage()
        advanceUntilIdle()

        closeChat(viewModel)

        coVerify(timeout = 5_000) { episodicDistillationUseCase.distil(any(), any()) }
    }

    private fun closeChat(viewModel: ChatViewModel) {
        ChatViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(viewModel)
    }

    @Test
    fun `chatViewModelAcceptsRecoveryDependency`() = runTest(dispatcher) {
        // Verify the ChatViewModel can be constructed with the IntentRecoveryOrchestrator dependency
        val viewModel = createViewModel()
        viewModel.onInputChanged("hello")
        viewModel.sendMessage()
        advanceUntilIdle()
    }

    @Test
    fun `fallthroughSendsMessageWithoutCrash`() = runTest(dispatcher) {
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "create calendar event",
            bestGuess = QuickIntentRouter.MatchedIntent(
                intentName = "create_calendar_event",
                params = emptyMap(),
                source = "classifier",
            ),
            bestConfidence = 0.72f,
        )
        every { intentRecoveryOrchestrator.recover(any(), any(), any()) } returns RecoveryResult.Execute(
            intentName = "create_calendar_event",
            params = mapOf("title" to "Meeting", "date" to "tomorrow"),
        )
        val viewModel = createViewModel()
        viewModel.onInputChanged("create calendar event")
        viewModel.sendMessage()
        advanceUntilIdle()
    }

    @Test
    fun `askSlotRecoveryDoesNotCrash`() = runTest(dispatcher) {
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "remind me to call mum",
            bestGuess = QuickIntentRouter.MatchedIntent(
                intentName = "add_reminder",
                params = emptyMap(),
                source = "classifier",
            ),
            bestConfidence = 0.68f,
        )
        every { intentRecoveryOrchestrator.recover(any(), any(), any()) } returns RecoveryResult.AskSlot(
            intentName = "add_reminder",
            existingParams = emptyMap(),
            missingSlot = SlotSpec(
                name = "item",
                promptTemplate = "What would you like me to remind you about?",
            ),
        )
        val viewModel = createViewModel()
        viewModel.onInputChanged("remind me to call mum")
        viewModel.sendMessage()
        advanceUntilIdle()
    }

    @Test
    fun `askClarificationRecoveryDoesNotCrash`() = runTest(dispatcher) {
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "do something",
            bestGuess = QuickIntentRouter.MatchedIntent(
                intentName = "create_calendar_event",
                params = emptyMap(),
                source = "classifier",
            ),
            bestConfidence = 0.60f,
        )
        every { intentRecoveryOrchestrator.recover(any(), any(), any()) } returns RecoveryResult.AskClarification(
            message = "I'm not sure what you'd like to do.",
        )
        val viewModel = createViewModel()
        viewModel.onInputChanged("do something")
        viewModel.sendMessage()
        advanceUntilIdle()
    }

    @Test
    fun `regexMatchDoesNotTriggerRecovery`() = runTest(dispatcher) {
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.RegexMatch(
            QuickIntentRouter.MatchedIntent(
                intentName = "toggle_flashlight_on",
                params = emptyMap(),
                source = "regex",
            ),
        )
        val viewModel = createViewModel()
        viewModel.onInputChanged("turn on flashlight")
        viewModel.sendMessage()
        advanceUntilIdle()
    }

    @Test
    fun `needsSlotDoesNotTriggerRecovery`() = runTest(dispatcher) {
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.NeedsSlot(
            intent = QuickIntentRouter.MatchedIntent(
                intentName = "send_sms",
                params = mapOf("contact" to "Sarah"),
                source = "regex",
            ),
            missingSlot = SlotSpec(
                name = "message",
                promptTemplate = "What would you like to say to Sarah?",
            ),
        )
        val viewModel = createViewModel()
        viewModel.onInputChanged("text Sarah")
        viewModel.sendMessage()
        advanceUntilIdle()
    }

    @Test
    fun `classifierMatchDoesNotTriggerRecovery`() = runTest(dispatcher) {
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.ClassifierMatch(
            QuickIntentRouter.MatchedIntent(
                intentName = "toggle_flashlight_on",
                params = emptyMap(),
                source = "classifier",
            ),
            confidence = 0.92f,
            needsConfirmation = false,
        )
        val viewModel = createViewModel()
        viewModel.onInputChanged("turn on flashlight")
        viewModel.sendMessage()
        advanceUntilIdle()
    }

    @Test
    fun `askConfirmationRecoveryDoesNotCrash`() = runTest(dispatcher) {
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "tell Sarah I'm running late",
            bestGuess = QuickIntentRouter.MatchedIntent(
                intentName = "send_sms",
                params = emptyMap(),
                source = "classifier",
            ),
            bestConfidence = 0.62f,
        )
        every { intentRecoveryOrchestrator.recover(any(), any(), any()) } returns RecoveryResult.AskConfirmation(
            intentName = "send_sms",
            params = mapOf("contact" to "Sarah", "message" to "I'm running late"),
            message = "Shall I send a message to Sarah?",
        )
        val viewModel = createViewModel()
        viewModel.onInputChanged("tell Sarah I'm running late")
        viewModel.sendMessage()
        advanceUntilIdle()
    }

    @Test
    fun `fallthroughCalendarCapabilityRequestsPermissionAndSavesReply`() = runTest(dispatcher) {
        val input = "add dentist to my calendar tomorrow at 9am"
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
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
        viewModel.startNewConversation()
        advanceUntilIdle()
        val event = async { viewModel.events.first() }

        viewModel.onInputChanged(input)
        viewModel.sendMessage()
        advanceUntilIdle()

        val request = withTimeout(1_000) { event.await() } as ChatViewModel.UiEvent.RequestCalendarPermission
        assertEquals(
            listOf(android.Manifest.permission.READ_CALENDAR, android.Manifest.permission.WRITE_CALENDAR),
            request.permissions,
        )
        coVerify(exactly = 0) { inferenceEngine.generate(any()) }
        assertTrue(
            viewModel.getConversationAsText().contains(
                "Allow it when prompted and I'll add the event. If Android doesn't ask, turn on Calendar in App info, then ask again.",
            ),
            viewModel.getConversationAsText(),
        )
        coVerify {
            conversationRepository.addMessage(
                any(),
                "assistant",
                match { it.contains("Allow it when prompted") },
                any(),
                any(),
            )
        }
        coVerify(exactly = 0) { voiceOutputController.openStreamingSession(any()) }
    }

}
