package com.kernel.ai.feature.chat

import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.google.ai.edge.litertlm.ToolProvider
import com.kernel.ai.core.inference.BORING_AI_SYSTEM_PROMPT
import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.core.inference.BackgroundStartRefusedException
import com.kernel.ai.core.inference.ContextOverflowException
import com.kernel.ai.core.inference.DEFAULT_SYSTEM_PROMPT
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.inference.Gemma4InitLock
import com.kernel.ai.core.inference.InferenceException
import com.kernel.ai.core.inference.InferenceGenerationService
import com.kernel.ai.core.inference.ContextWindowManager
import com.kernel.ai.core.inference.HistoryTurn
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.inference.MINIMAL_SYSTEM_PROMPT
import com.kernel.ai.core.inference.PersonaMode
import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.inference.download.ModelDownloadManager
import com.kernel.ai.core.model.availability.GatedModelStatusRepository
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.ModelSettingsEntity
import com.kernel.ai.core.memory.turn.INTERRUPTED_TURN_NOTICE
import com.kernel.ai.core.memory.repository.RecoveredTurn
import com.kernel.ai.core.memory.turn.LiveTurnRegistry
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
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.intent.IntentRecoveryOrchestrator
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.skills.slot.SlotValidationResult
import com.kernel.ai.core.skills.mealplan.MealPlannerActivity
import com.kernel.ai.core.skills.mealplan.MealPlannerActivityState
import com.kernel.ai.core.skills.mealplan.MealPlannerCoordinator
import com.kernel.ai.core.skills.mealplan.MealPlannerReply
import com.kernel.ai.feature.chat.model.ChatUiState
import com.kernel.ai.feature.chat.model.ChatMessage
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.inference.ModelConfig
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import com.kernel.ai.core.memory.prefs.ChatPreferences
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import io.mockk.clearMocks
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelInitTest {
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
    private val gatedModelStatusRepository: GatedModelStatusRepository = mockk(relaxed = true)
    private val startListeningCuePlayer: StartListeningCuePlayer = mockk(relaxed = true)
    private val chatPreferences: ChatPreferences = mockk(relaxed = true)
    private val voiceInputPreferences: com.kernel.ai.core.voice.VoiceInputPreferences = mockk(relaxed = true)
    private val intentRecoveryOrchestrator: IntentRecoveryOrchestrator = mockk(relaxed = true)

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        // The real toolset runs each generation's block under its framed-gate lock (#2668). The mock must run it too.
        coEvery { kernelAIToolSet.withFramedTurnGate<Any?>(any(), any()) } coAnswers {
            secondArg<suspend () -> Any?>().invoke()
        }
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0
        every { inferenceEngine.generateWithDebugTrace(any(), any()) } answers {
            inferenceEngine.generate(firstArg())
        }
        // Thinking-off sends (#2419) share the scripted generate() queue.
        every { inferenceEngine.generateWithoutThinking(any(), any(), any()) } answers {
            val traceId = secondArg<String?>()
            if (traceId != null) inferenceEngine.generateWithDebugTrace(firstArg(), traceId) else inferenceEngine.generate(firstArg())
        }
        // Capped passes (#2884) share the scripted queue with generate(), as the thinking-off sends do.
        every { inferenceEngine.generateWithThinkingBudget(any(), any(), any()) } answers {
            val traceId = thirdArg<String?>()
            if (traceId != null) inferenceEngine.generateWithDebugTrace(firstArg(), traceId) else inferenceEngine.generate(firstArg())
        }

        // Chat is open, so the process reports a foregrounded lifecycle (#1524 gate). The real
        // ProcessLifecycleOwner stays INITIALIZED in JVM tests, and LifecycleRegistry also throws
        // from addObserver there because Looper.getMainLooper() is unmocked — either would abort
        // the eager cold path instead of letting it load.
        val foregroundLifecycle = mockk<Lifecycle>()
        every { foregroundLifecycle.currentState } returns Lifecycle.State.STARTED
        mockkObject(ProcessLifecycleOwner.Companion)
        every { ProcessLifecycleOwner.Companion.get() } returns object : LifecycleOwner {
            override val lifecycle: Lifecycle get() = foregroundLifecycle
        }

        every { inferenceEngine.isReady } returns MutableStateFlow(false)
        every { inferenceEngine.isGenerating } returns MutableStateFlow(false)
        every { inferenceEngine.activeBackend } returns MutableStateFlow<BackendType?>(null)
        every { inferenceEngine.resolvedMaxTokens } returns MutableStateFlow(0)
        every { inferenceEngine.evictionEvents } returns emptyFlow()
        every { inferenceEngine.conversationEpoch } returns MutableStateFlow(0L)
        every { slotValidationRegistry.validateParams(any(), any()) } returns null
        every { slotValidationRegistry.validate(any(), any(), any()) } returns SlotValidationResult.valid()
        coEvery { inferenceEngine.resetConversation() } just runs

        every { downloadManager.downloadStates } returns MutableStateFlow<Map<KernelModel, DownloadState>>(emptyMap())
        every { downloadManager.downloadSources } returns MutableStateFlow(emptyMap())
        every { downloadManager.areRequiredModelsDownloaded() } returns false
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
        every { voiceOutputPreferences.spokenResponsesEnabled } returns MutableStateFlow(false)
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(false)
        every { voiceOutputPreferences.maxSpokenSentences } returns flowOf(0)
        every { nzTruthSeedingService.isSeeding } returns MutableStateFlow(false)
        every { nzTruthSeedingService.seedIfNeeded() } just runs
        coEvery { verboseLoggingPreferenceUseCase.loadAndApplyVerboseLoggingPreference() } just runs
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
        unmockkObject(ProcessLifecycleOwner.Companion)
        unmockkObject(InferenceGenerationService.Companion)
    }

    @Test
    fun `eviction reinit does not wait when app is already foregrounded`() {
        assertFalse(shouldWaitForAppForegroundAfterEviction(androidx.lifecycle.Lifecycle.State.STARTED))
        assertFalse(shouldWaitForAppForegroundAfterEviction(androidx.lifecycle.Lifecycle.State.RESUMED))
    }


    @Test
    fun `eager initialization waits until app lifecycle reaches started`() = runTest(dispatcher) {
        val owner = mockk<LifecycleOwner>()
        val lifecycle = mockk<Lifecycle>()
        var state = Lifecycle.State.INITIALIZED
        val observers = mutableListOf<LifecycleEventObserver>()
        every { owner.lifecycle } returns lifecycle
        every { lifecycle.currentState } answers { state }
        every { lifecycle.addObserver(any()) } answers {
            observers += firstArg<LifecycleEventObserver>()
        }
        every { lifecycle.removeObserver(any()) } just runs

        val awaiting = launch { awaitAppForeground(lifecycle) }
        runCurrent()
        assertFalse(awaiting.isCompleted)

        state = Lifecycle.State.STARTED
        observers.toList().forEach { it.onStateChanged(owner, Lifecycle.Event.ON_START) }
        runCurrent()

        assertTrue(awaiting.isCompleted)
    }

    @Test
    fun `foreground gate can be retried after background transition`() = runTest(dispatcher) {
        val owner = mockk<LifecycleOwner>()
        val lifecycle = mockk<Lifecycle>()
        var state = Lifecycle.State.STARTED
        val observers = mutableListOf<LifecycleEventObserver>()
        every { owner.lifecycle } returns lifecycle
        every { lifecycle.currentState } answers { state }
        every { lifecycle.addObserver(any()) } answers {
            observers += firstArg<LifecycleEventObserver>()
        }
        every { lifecycle.removeObserver(any()) } just runs

        val firstAttempt = launch { awaitAppForeground(lifecycle) }
        runCurrent()
        assertTrue(firstAttempt.isCompleted)

        state = Lifecycle.State.CREATED
        val retryAttempt = launch { awaitAppForeground(lifecycle) }
        runCurrent()
        assertFalse(retryAttempt.isCompleted)

        state = Lifecycle.State.STARTED
        observers.toList().forEach { it.onStateChanged(owner, Lifecycle.Event.ON_START) }
        runCurrent()

        assertTrue(retryAttempt.isCompleted)
    }
    @Test
    fun `eviction reinit waits for foreground when app is backgrounded`() {
        assertTrue(shouldWaitForAppForegroundAfterEviction(androidx.lifecycle.Lifecycle.State.CREATED))
        assertTrue(shouldWaitForAppForegroundAfterEviction(androidx.lifecycle.Lifecycle.State.INITIALIZED))
    }

    @Test
    fun `fresh chat initialization resets inherited inference session`() = runTest(dispatcher) {
        ChatViewModel(
          savedStateHandle = SavedStateHandle(),
          speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
          chatPreferences = chatPreferences,
          voiceInputPreferences = voiceInputPreferences,
          kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
          mealPlanSessionRepository = mealPlanSessionRepository,
          mealPlannerCoordinator = mealPlannerCoordinator,
              savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        advanceUntilIdle()

        coVerify(exactly = 1) { conversationRepository.createConversation() }
        coVerify(exactly = 1) { inferenceEngine.resetConversation() }
    }

    @Test
    fun `header plus on an open chat creates exactly one conversation (#2548)`() = runTest(dispatcher) {
        val openChat = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-open")))
        advanceUntilIdle()
        coVerify(exactly = 0) { conversationRepository.createConversation() }

        // The header "+" tap: the open chat resets itself without creating anything.
        openChat.startNewConversation()
        advanceUntilIdle()
        coVerify(exactly = 0) { conversationRepository.createConversation() }

        // Then the chat route it navigates to starts with no conversation id and creates the one row.
        chatViewModel(SavedStateHandle())
        advanceUntilIdle()
        coVerify(exactly = 1) { conversationRepository.createConversation() }
    }

    @Test
    fun `chat registers a greeting question check on init and unregisters on clear`() = runTest(dispatcher) {
        val greetingMatchGate = mockk<com.kernel.ai.core.voice.GreetingMatchGate>(relaxed = true)
        val viewModel = ChatViewModel(
          savedStateHandle = SavedStateHandle(),
          speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
          chatPreferences = chatPreferences,
          voiceInputPreferences = voiceInputPreferences,
          kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
          mealPlanSessionRepository = mealPlanSessionRepository,
          mealPlannerCoordinator = mealPlannerCoordinator,
          greetingMatchGate = greetingMatchGate,
              savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        advanceUntilIdle()
        verify(exactly = 1) { greetingMatchGate.register(viewModel, any()) }
        androidx.lifecycle.ViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(viewModel)
        verify(exactly = 1) { greetingMatchGate.unregister(viewModel) }
    }

    @Test
    fun `restored chat initialization does not reset current inference session`() = runTest(dispatcher) {
        ChatViewModel(
          savedStateHandle = SavedStateHandle(mapOf("conversationId" to "conv-existing")),
          speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
          chatPreferences = chatPreferences,
          voiceInputPreferences = voiceInputPreferences,
          kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
          mealPlanSessionRepository = mealPlanSessionRepository,
          mealPlannerCoordinator = mealPlannerCoordinator,
              savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        advanceUntilIdle()

        coVerify(exactly = 0) { conversationRepository.createConversation() }
        coVerify(exactly = 0) { inferenceEngine.resetConversation() }
    }

    @Test
    fun `closing chat never shuts down process scoped inference engine`() = runTest(dispatcher) {
        val viewModel = ChatViewModel(
          savedStateHandle = SavedStateHandle(mapOf("conversationId" to "conv-existing")),
          speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
          chatPreferences = chatPreferences,
          voiceInputPreferences = voiceInputPreferences,
          kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
          mealPlanSessionRepository = mealPlanSessionRepository,
          mealPlannerCoordinator = mealPlannerCoordinator,
              savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        advanceUntilIdle()
        clearViewModel(viewModel)

        coVerify(exactly = 0) { inferenceEngine.shutdown() }
    }


    @Test
    fun `restored chat initialization shows actionable meal planner resume prompt without persisting it`() = runTest(dispatcher) {
        val prompt = "I still need to finish Day 2 of 3. Say 'generate recipes' to continue or 'cancel' to stop."
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { downloadManager.areRequiredModelsDownloaded() } returns true

        coEvery { mealPlannerCoordinator.activeSessionReply("conv-existing") } returns MealPlannerReply(prompt)

        val viewModel = ChatViewModel(
          savedStateHandle = SavedStateHandle(mapOf("conversationId" to "conv-existing")),
          speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
          chatPreferences = chatPreferences,
          voiceInputPreferences = voiceInputPreferences,
          kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
          mealPlanSessionRepository = mealPlanSessionRepository,
          mealPlannerCoordinator = mealPlannerCoordinator,
              savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        advanceUntilIdle()

        coVerify(exactly = 1) { mealPlannerCoordinator.activeSessionReply("conv-existing") }
        coVerify(exactly = 0) { conversationRepository.addMessage("conv-existing", "assistant", prompt, any(), any(), any()) }
        coVerify(exactly = 0) { ragRepository.indexMessage(any(), any(), any()) }
        try {
            val state = viewModel.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready
            assertEquals(prompt, state.messages.last().content)
        } finally {
            clearViewModel(viewModel)
        }
    }

    @Test
    fun `restored chat initialization restores planner activity from canonical session state`() = runTest(dispatcher) {
        val activity = MealPlannerActivity(
            title = "Meal plan ready",
            subtitle = "Say 'show current plan' or 'done meal planning'.",
            state = MealPlannerActivityState.WAITING,
        )
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        coEvery { mealPlannerCoordinator.activeSessionActivity("conv-existing") } returns activity

        val viewModel = ChatViewModel(
          savedStateHandle = SavedStateHandle(mapOf("conversationId" to "conv-existing")),
          speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
          chatPreferences = chatPreferences,
          voiceInputPreferences = voiceInputPreferences,
          kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
          mealPlanSessionRepository = mealPlanSessionRepository,
          mealPlannerCoordinator = mealPlannerCoordinator,
              savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        advanceUntilIdle()

        assertEquals(activity, viewModel.mealPlannerActivity.value)
    }

    @Test
    fun `restored chat initialization syncs placeholder title to canonical meal plan name`() = runTest(dispatcher) {
        val snapshot = MealPlanSnapshot(
            sessionId = "session-1",
            conversationId = "conv-existing",
            displayName = "Meal Plan 2026-05-17 (MP-001)",
            status = MealPlanSessionStatus.PLAN_REVIEW,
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
                    status = MealPlanDayStatus.DRAFTED,
                    currentRecipeVersion = null,
                    attemptCount = 0,
                    lastErrorCode = null,
                    lastErrorMessage = null,
                    currentRecipe = null,
                    recipeKey = null,
                    isFavouriteRecipe = false,
                ),
            ),
        )
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        coEvery { conversationRepository.getConversation("conv-existing") } returns
            ConversationEntity(id = "conv-existing", title = "plan meals…", createdAt = 1L, updatedAt = 1L)
        coEvery { mealPlanSessionRepository.getActiveSession("conv-existing") } returns snapshot

        val viewModel = ChatViewModel(
          savedStateHandle = SavedStateHandle(mapOf("conversationId" to "conv-existing")),
          speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
          chatPreferences = chatPreferences,
          voiceInputPreferences = voiceInputPreferences,
          kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
          mealPlanSessionRepository = mealPlanSessionRepository,
          mealPlannerCoordinator = mealPlannerCoordinator,
              savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        advanceUntilIdle()

        coVerify(exactly = 1) { conversationRepository.renameConversation("conv-existing", snapshot.displayName) }
        try {
            val state = viewModel.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready
            assertEquals(snapshot.displayName, state.conversationTitle)
        } finally {
            clearViewModel(viewModel)
        }
    }

    @Test
    fun `restored chat initialization does not duplicate latest meal planner resume prompt`() = runTest(dispatcher) {
        val prompt = "I still need to finish Day 2 of 3. Say 'generate recipes' to continue or 'cancel' to stop."
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { downloadManager.areRequiredModelsDownloaded() } returns true

        coEvery { mealPlannerCoordinator.activeSessionReply("conv-existing") } returns MealPlannerReply(prompt)
        coEvery { conversationRepository.getMessagesOnce("conv-existing") } returns listOf(
            com.kernel.ai.core.memory.entity.MessageEntity(
                id = "msg-1",
                conversationId = "conv-existing",
                role = "assistant",
                content = prompt,
                thinkingText = null,
                timestamp = 1L,
            ),
        )

        val viewModel = ChatViewModel(
          savedStateHandle = SavedStateHandle(mapOf("conversationId" to "conv-existing")),
          speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
          chatPreferences = chatPreferences,
          voiceInputPreferences = voiceInputPreferences,
          kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
          mealPlanSessionRepository = mealPlanSessionRepository,
          mealPlannerCoordinator = mealPlannerCoordinator,
              savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        advanceUntilIdle()

        coVerify(exactly = 1) { mealPlannerCoordinator.activeSessionReply("conv-existing") }
        coVerify(exactly = 0) { conversationRepository.addMessage("conv-existing", "assistant", prompt, any(), any(), any()) }
        try {
            val state = viewModel.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready
            assertEquals(1, state.messages.size)
            assertEquals(prompt, state.messages.last().content)
        } finally {
            clearViewModel(viewModel)
        }
    }

    @Test
    fun `restored chat initialization re-shows planner guidance after later conversation turns without writing duplicates`() = runTest(dispatcher) {
        val prompt = "I still need to finish Day 2 of 3. Say 'generate recipes' to continue or 'cancel' to stop."
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        coEvery { mealPlannerCoordinator.activeSessionReply("conv-existing") } returns MealPlannerReply(prompt)
        coEvery { conversationRepository.getMessagesOnce("conv-existing") } returns listOf(
            com.kernel.ai.core.memory.entity.MessageEntity(
                id = "msg-1",
                conversationId = "conv-existing",
                role = "assistant",
                content = prompt,
                thinkingText = null,
                timestamp = 1L,
            ),
            com.kernel.ai.core.memory.entity.MessageEntity(
                id = "msg-2",
                conversationId = "conv-existing",
                role = "user",
                content = "continue please",
                thinkingText = null,
                timestamp = 2L,
            ),
            com.kernel.ai.core.memory.entity.MessageEntity(
                id = "msg-3",
                conversationId = "conv-existing",
                role = "assistant",
                content = "Still working on Day 2 — give me a moment.",
                thinkingText = null,
                timestamp = 3L,
            ),
        )

        val viewModel = ChatViewModel(
          savedStateHandle = SavedStateHandle(mapOf("conversationId" to "conv-existing")),
          speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
          chatPreferences = chatPreferences,
          voiceInputPreferences = voiceInputPreferences,
          kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
          mealPlanSessionRepository = mealPlanSessionRepository,
          mealPlannerCoordinator = mealPlannerCoordinator,
              savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        advanceUntilIdle()

        coVerify(exactly = 1) { mealPlannerCoordinator.activeSessionReply("conv-existing") }
        coVerify(exactly = 0) { conversationRepository.addMessage("conv-existing", "assistant", prompt, any(), any(), any()) }
        try {
            val state = viewModel.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready
            assertEquals(4, state.messages.size)
            assertEquals(prompt, state.messages.last().content)
        } finally {
            clearViewModel(viewModel)
        }
    }

    @Test
    fun `actions fallthrough initial query uses minimal prompt and skips rag`() = runTest(dispatcher) {
        val systemPrompts = mutableListOf<String>()
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Hi"), GenerationResult.Complete(durationMs = 1L))
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers {
            systemPrompts += installedText()
        }
        coEvery { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) } returns "memory context"
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } returnsMany
            listOf("user-msg", "assistant-msg")
        every { quickIntentRouter.route("and bred to my last") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "and bred to my last")

        val savedStateHandle = SavedStateHandle(
            mapOf(
                "minimalContext" to true,
            ),
        )

        val viewModel = ChatViewModel(
          savedStateHandle = savedStateHandle,
          speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
          chatPreferences = chatPreferences,
          voiceInputPreferences = voiceInputPreferences,
          kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
          mealPlanSessionRepository = mealPlanSessionRepository,
          mealPlannerCoordinator = mealPlannerCoordinator,
              savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        advanceUntilIdle()
        viewModel.onInputChanged("and bred to my last")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(
            systemPrompts.any { prompt ->
                prompt.contains(MINIMAL_SYSTEM_PROMPT) &&
                    !prompt.contains("[User Profile]") &&
                    !prompt.contains("\nUser: ")
            },
            systemPrompts.joinToString(separator = "\n---\n"),
        )
        assertTrue(savedStateHandle.get<Boolean>("minimalContext") == false)
        coVerify(exactly = 0) { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) }
    }


    @Test
    fun `starting new conversation restores full prompt after minimal handoff`() = runTest(dispatcher) {
        val systemPrompts = mutableListOf<String>()
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Hi"), GenerationResult.Complete(durationMs = 1L))
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers {
            systemPrompts += installedText()
        }
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } returnsMany
            listOf("user-msg", "assistant-msg")
        every { quickIntentRouter.route("and bred to my last") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "and bred to my last")

        val viewModel = ChatViewModel(
          savedStateHandle = SavedStateHandle(mapOf("minimalContext" to true)),
          speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
          chatPreferences = chatPreferences,
          voiceInputPreferences = voiceInputPreferences,
          kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
          mealPlanSessionRepository = mealPlanSessionRepository,
          mealPlannerCoordinator = mealPlannerCoordinator,
              savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        advanceUntilIdle()
        viewModel.onInputChanged("and bred to my last")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.startNewConversation()
        advanceUntilIdle()
        assertTrue(systemPrompts.last().contains(DEFAULT_SYSTEM_PROMPT), systemPrompts.joinToString(separator = "\n---\n"))
    }

    @Test
    fun `initial query is not resent after restored conversation reload`() = runTest(dispatcher) {
        coEvery { conversationRepository.getMessagesOnce("conv-existing") } returns listOf(
            com.kernel.ai.core.memory.entity.MessageEntity(
                id = "msg-1",
                conversationId = "conv-existing",
                role = "user",
                content = "and ice cream to my last",
                thinkingText = null,
                timestamp = 1L,
            ),
        )

        val viewModel = ChatViewModel(
          savedStateHandle = SavedStateHandle(mapOf("conversationId" to "conv-existing")),
          speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
          chatPreferences = chatPreferences,
          voiceInputPreferences = voiceInputPreferences,
          kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
          mealPlanSessionRepository = mealPlanSessionRepository,
          mealPlannerCoordinator = mealPlannerCoordinator,
              savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        advanceUntilIdle()
        viewModel.submitInitialQueryIfNeeded("and ice cream to my last")
        advanceUntilIdle()

        coVerify(exactly = 0) { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `submitInitialQueryIfNeeded resets state between independent commands`() = runTest(dispatcher) {
        val systemPrompts = mutableListOf<String>()
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("ok"), GenerationResult.Complete(durationMs = 1L))
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers {
            systemPrompts += installedText()
        }
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } returnsMany
            listOf("user-msg-1", "assistant-msg-1", "user-msg-2", "assistant-msg-2",
                    "user-msg-3", "assistant-msg-3")
        every { quickIntentRouter.route("remember that I prefer dark mode") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "save_memory",
                    params = mapOf("content" to "I prefer dark mode"),
                    source = "regex",
                ),
            )
        every { quickIntentRouter.route("what time is it") } returns
            QuickIntentRouter.RouteResult.RegexMatch(
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_time",
                    params = emptyMap(),
                    source = "regex",
                ),
            )
        every { skillRegistry.get("run_intent") } returns mockk(relaxed = true) {
            coEvery { execute(any()) } returns SkillResult.Success("Done")
        }
        val viewModel = ChatViewModel(
          savedStateHandle = SavedStateHandle(),
          speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
          chatPreferences = chatPreferences,
          voiceInputPreferences = voiceInputPreferences,
          kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
          mealPlanSessionRepository = mealPlanSessionRepository,
          mealPlannerCoordinator = mealPlannerCoordinator,
              savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        advanceUntilIdle()

        // Command 1: "remember that I prefer dark mode" — triggers needsConversationReset
        viewModel.submitInitialQueryIfNeeded("remember that I prefer dark mode")
        advanceUntilIdle()
        clearMocks(slotFillerManager, inferenceEngine)
        // Re-stub after clear
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.isGenerating } returns MutableStateFlow(false)
        every { slotValidationRegistry.validateParams(any(), any()) } returns null
        every { slotValidationRegistry.validate(any(), any(), any()) } returns SlotValidationResult.valid()
        coEvery { inferenceEngine.resetConversation() } just runs
        // Independent commands reset the conversation explicitly.
        every { inferenceEngine.activeBackend } returns MutableStateFlow(BackendType.CPU)
        coEvery { slotFillerManager.cancel() } just runs

        // Command 2: "what time is it" — must also trigger conversation reset for independent command
        viewModel.submitInitialQueryIfNeeded("what time is it")
        advanceUntilIdle()
        coVerify(atLeast = 1) { slotFillerManager.cancel() }
        coVerify(atLeast = 1) { inferenceEngine.resetConversation() }
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "Look up the weather in Apia",
        "Tell me a short story about a dog",
    )
    fun `GPU voice command installs one prompt from chat open to generation`(query: String) = runTest(dispatcher) {
        // #1920: each engine prompt install or reset is a native conversation rebuild. Counted from
        // ViewModel creation, an Actions-to-chat voice command must install exactly one prompt: the
        // deferred FULL prompt.
        val systemPrompts = mutableListOf<String>()
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.isGenerating } returns MutableStateFlow(false)
        every { inferenceEngine.activeBackend } returns MutableStateFlow(BackendType.GPU)
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Done."), GenerationResult.Complete(durationMs = 1L))
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers { systemPrompts += installedText() }
        coEvery { inferenceEngine.resetConversation() } just runs
        every { quickIntentRouter.route(query) } returns QuickIntentRouter.RouteResult.FallThrough(input = query)
        every { slotValidationRegistry.validateParams(any(), any()) } returns null
        every { slotValidationRegistry.validate(any(), any(), any()) } returns SlotValidationResult.valid()
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } returnsMany
            listOf("user-msg", "assistant-msg")

        val viewModel = createViewModel(
            SavedStateHandle(mapOf("initialQuery" to query, "minimalContext" to true)),
        )
        advanceUntilIdle()
        viewModel.submitInitialQueryIfNeeded(query, speakResponse = true)
        advanceUntilIdle()

        coVerify(exactly = 0) { inferenceEngine.resetConversation() }
        assertEquals(1, systemPrompts.size, systemPrompts.joinToString(separator = "\n---\n"))
        assertTrue(systemPrompts.single().contains(DEFAULT_SYSTEM_PROMPT), systemPrompts.single())
        verify(exactly = 1) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `GPU plain chat turns keep the conversation instead of rebuilding per turn`() = runTest(dispatcher) {
        // #1703: GPU turns no longer rebuild the native conversation or replay history on every turn.
        val systemPrompts = mutableListOf<String>()
        var resets = 0
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.isGenerating } returns MutableStateFlow(false)
        every { inferenceEngine.activeBackend } returns MutableStateFlow(BackendType.GPU)
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Done."), GenerationResult.Complete(durationMs = 1L))
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers { systemPrompts += installedText() }
        coEvery { inferenceEngine.resetConversation() } answers { resets++ }
        every { quickIntentRouter.route(any()) } answers {
            QuickIntentRouter.RouteResult.FallThrough(input = firstArg())
        }
        every { slotValidationRegistry.validateParams(any(), any()) } returns null
        every { slotValidationRegistry.validate(any(), any(), any()) } returns SlotValidationResult.valid()
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } returnsMany
            listOf("user-1", "assistant-1", "user-2", "assistant-2")

        // The engine's allocated MID_RANGE window (7000), synced by the ready path; 4096 is only the pre-init default.
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { inferenceEngine.resolvedMaxTokens } returns MutableStateFlow(7000)
        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged("What is the capital of France?")
        viewModel.sendMessage()
        advanceUntilIdle()
        val installsAfterFirstTurn = systemPrompts.size
        val resetsAfterFirstTurn = resets
        viewModel.onInputChanged("Tell me a short fact about Lyon.")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertEquals(installsAfterFirstTurn, systemPrompts.size, systemPrompts.joinToString(separator = "\n---\n"))
        assertEquals(resetsAfterFirstTurn, resets)
        verify(exactly = 2) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `engine re-init after eviction replays the chat history on the next turn`() = runTest(dispatcher) {
        // H1 (#1703): re-init builds a fresh native conversation with no history, so the next turn must replay it.
        val systemPrompts = mutableListOf<String>()
        val ready = MutableStateFlow(true)
        val epoch = MutableStateFlow(0L)
        val evictions = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        stubEpochChat(systemPrompts, ready, epoch, evictions)
        coEvery { inferenceEngine.initialize(any()) } answers {
            ready.value = true
            epoch.value += 1
        }

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        // Three turns first: the first exchanges set and spend the title-generation replay, so the
        // probe turn only replays if the eviction itself lost the native history.
        listOf("My name is Sam.", "Tell me a short fact about Lyon.", "Tell me a short fact about Paris.").forEach { text ->
            viewModel.onInputChanged(text)
            viewModel.sendMessage()
            advanceUntilIdle()
        }
        ready.value = false
        evictions.emit(Unit)
        advanceUntilIdle()
        val installsBeforeProbe = systemPrompts.size
        viewModel.onInputChanged("Tell me a short fact about Rome.")
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify(exactly = 1) { inferenceEngine.initialize(any()) }
        assertTrue(systemPrompts.drop(installsBeforeProbe).any { it.contains("My name is Sam.") }, systemPrompts.joinToString(separator = "\n---\n"))
    }

    @Test
    fun `a released model loads again only when the chat itself stays on screen`() = runTest(dispatcher) {
        // #3264: the "Hey Jandal" pop-up opens the app over a chat left behind. A timer needs no model.
        val ready = MutableStateFlow(true)
        val epoch = MutableStateFlow(0L)
        val evictions = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        stubEpochChat(mutableListOf(), ready, epoch, evictions)
        coEvery { inferenceEngine.initialize(any()) } coAnswers { ready.value = true }
        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()

        viewModel.onScreenStopped(screenOff = false)
        ready.value = false
        evictions.emit(Unit)
        advanceUntilIdle()
        // The command passes over the chat on its way to Quick Actions.
        viewModel.onScreenResumed()
        advanceTimeBy(100)
        viewModel.onScreenStopped(screenOff = false)
        advanceUntilIdle()
        coVerify(exactly = 0) { inferenceEngine.initialize(any()) }

        viewModel.onScreenResumed()
        advanceUntilIdle()
        coVerify(exactly = 1) { inferenceEngine.initialize(any()) }
    }

    /** #3299: an 8 GB phone. Records whether each load was for a spoken request. */
    private class SpokenLoads {
        val ready = MutableStateFlow(false)
        val epoch = MutableStateFlow(0L)
        val evictions = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val loads = mutableListOf<Boolean>()
        val prompts = mutableListOf<String>()
    }

    private fun stubSpokenLoads() = SpokenLoads().also { engine ->
        stubEpochChat(engine.prompts, engine.ready, engine.epoch, engine.evictions)
        coEvery { inferenceEngine.initialize(any()) } coAnswers {
            engine.ready.value = false
            delay(15_000)
            engine.loads += firstArg<ModelConfig>().spokenRequest
            engine.epoch.value += 1
            engine.ready.value = true
        }
        mockkObject(InferenceGenerationService.Companion)
        every { InferenceGenerationService.isVoiceHandoffPending() } returns false
    }

    private fun TestScope.type(viewModel: ChatViewModel, text: String) {
        viewModel.onInputChanged(text)
        viewModel.sendMessage()
        advanceUntilIdle()
    }

    @Test
    fun `a chat opened for a spoken request loads for it, and a typed message starts no new load`() = runTest(dispatcher) {
        val engine = stubSpokenLoads()
        val query = "My name is Sam."
        val viewModel = createViewModel(SavedStateHandle(mapOf("initialQuery" to query, "speakResponse" to true)))
        runCurrent() // the eager load starts before the query is sent
        viewModel.submitInitialQueryIfNeeded(query, speakResponse = true)
        advanceUntilIdle()
        assertEquals(listOf(true), engine.loads)

        val states = mutableListOf<ChatUiState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect { states += it } }
        type(viewModel, "Tell me a short fact about Lyon.")

        coVerify(exactly = 1) { inferenceEngine.initialize(any()) }
        verify(exactly = 2) { inferenceEngine.generate(any()) }
        assertTrue(states.none { it is ChatUiState.Ready && it.isReloadingModel }, "no loading notice")
    }

    @Test
    fun `a voice follow-up keeps the model, and Home during the load does not make the request typed`() = runTest(dispatcher) {
        val engine = stubSpokenLoads()
        val viewModel = createViewModel(SavedStateHandle(mapOf("initialQuery" to "My name is Sam.", "speakResponse" to true)))
        runCurrent()
        viewModel.onScreenStopped(screenOff = false)
        viewModel.submitInitialQueryIfNeeded("My name is Sam.", speakResponse = true)
        advanceUntilIdle()
        assertEquals(listOf(true), engine.loads)

        viewModel.submitInitialQueryIfNeeded("Tell me a short fact about Lyon.", speakResponse = true)
        advanceUntilIdle()
        assertEquals(listOf(true), engine.loads)
        verify(exactly = 2) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `an eager load is for the user, unless a spoken request that is not this chat's own turn is waiting`() = runTest(dispatcher) {
        val engine = stubSpokenLoads()
        val viewModel = createViewModel(SavedStateHandle())
        viewModel.onScreenResumed()
        advanceUntilIdle()
        type(viewModel, "Tell me a short fact about Lyon.")
        assertEquals(listOf(false), engine.loads)
        // A spoken turn that has ended does not colour the next load.
        viewModel.submitInitialQueryIfNeeded("Tell me a short fact about Rome.", speakResponse = true)
        advanceUntilIdle()

        for ((waiting, own, spoken) in listOf(Triple(false, false, false), Triple(true, true, false), Triple(true, false, true))) {
            every { InferenceGenerationService.isVoiceHandoffPending() } returns waiting
            every { InferenceGenerationService.isVoiceHandoffLive(any()) } returns own
            engine.ready.value = false
            engine.loads.clear()
            engine.evictions.emit(Unit)
            advanceUntilIdle()
            assertEquals(listOf(spoken), engine.loads, "waiting=$waiting own=$own")
        }
    }

    @Test
    fun `a chat that was shown keeps its messages and draft while the model loads again`() = runTest(dispatcher) {
        // #3264: the background release makes a reload common, and it takes 20 to 25 s for E-4B.
        val ready = MutableStateFlow(true)
        val epoch = MutableStateFlow(0L)
        val evictions = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        stubEpochChat(mutableListOf(), ready, epoch, evictions)
        val loaded = CompletableDeferred<Unit>()
        coEvery { inferenceEngine.initialize(any()) } coAnswers {
            loaded.await()
            ready.value = true
            epoch.value += 1
        }
        val viewModel = createViewModel(SavedStateHandle())
        val states = mutableListOf<ChatUiState>()
        val collector = launch { viewModel.uiState.collect { states += it } }
        advanceUntilIdle()
        viewModel.onInputChanged("My name is Sam.")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("and my dog is")
        advanceUntilIdle()
        val shown = states.last() as ChatUiState.Ready
        assertFalse(shown.isReloadingModel)
        assertEquals(2, shown.messages.size)
        val before = states.size

        ready.value = false
        evictions.emit(Unit)
        advanceTimeBy(CHAT_RELOAD_SETTLE_MS + 1)
        runCurrent()

        val reloading = states.last() as ChatUiState.Ready
        assertTrue(reloading.isReloadingModel)
        assertEquals(shown.messages, reloading.messages)
        assertEquals("and my dog is", reloading.inputText)

        loaded.complete(Unit)
        advanceUntilIdle()
        assertFalse((states.last() as ChatUiState.Ready).isReloadingModel)
        assertTrue(states.drop(before).all { it is ChatUiState.Ready }, "the full-screen loader must not come back: $states")
        verify(exactly = 1) { inferenceEngine.generate(any()) }
        collector.cancel()
    }

    @Test
    fun `rare eviction replay keeps the list turn behind three long replies`() = runTest(dispatcher) {
        // #1703 review N4: a list turn plus three ~1200-character replies (about 2.2k conservative tokens) must survive
        // an eviction. The eviction replay is RARE (full-window budget), so the list must not drop.
        val systemPrompts = mutableListOf<String>()
        val ready = MutableStateFlow(true)
        val epoch = MutableStateFlow(0L)
        val evictions = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        stubEpochChat(systemPrompts, ready, epoch, evictions, contextWindowSize = 7000)
        var reply = "Noted."
        every { inferenceEngine.generate(any()) } answers {
            flowOf(GenerationResult.Token(reply), GenerationResult.Complete(durationMs = 1L))
        }
        coEvery { inferenceEngine.initialize(any()) } answers {
            ready.value = true
            epoch.value += 1
        }

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged("My shopping items are milk, eggs, bread and butter.")
        viewModel.sendMessage()
        advanceUntilIdle()
        reply = "word ".repeat(240)
        for (city in listOf("Lyon", "Paris", "Nice")) {
            viewModel.onInputChanged("Tell me a short fact about $city.")
            viewModel.sendMessage()
            advanceUntilIdle()
        }
        reply = "Noted."
        ready.value = false
        evictions.emit(Unit)
        advanceUntilIdle()
        val installsBeforeProbe = systemPrompts.size
        viewModel.onInputChanged("Which item came third?")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(
            systemPrompts.drop(installsBeforeProbe).any { it.contains("milk") },
            systemPrompts.joinToString(separator = "\n---\n"),
        )
    }

    @Test
    fun `rare replay causes one proactive reset and then no rebuild streak`() = runTest(dispatcher) {
        // Streak bound (#1703): the RARE replay turn reports native 6000, so the next turn projects over the trigger and
        // replays once with TRIGGER (the list is dropped). That turn reports 4300, and the turn after does not rebuild.
        val systemPrompts = mutableListOf<String>()
        val ready = MutableStateFlow(true)
        val epoch = MutableStateFlow(0L)
        val evictions = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        stubEpochChat(systemPrompts, ready, epoch, evictions, contextWindowSize = 7000)
        var reply = "Noted."
        var nativeTokens: Int? = null
        every { inferenceEngine.generate(any()) } answers {
            flowOf(GenerationResult.Token(reply), GenerationResult.Complete(durationMs = 1L, contextTokenCount = nativeTokens))
        }
        coEvery { inferenceEngine.initialize(any()) } answers {
            ready.value = true
            epoch.value += 1
        }

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged("My shopping items are milk, eggs, bread and butter.")
        viewModel.sendMessage()
        advanceUntilIdle()
        // #2879: the measured tool cost now sits in the fixed prompt, so the replayed history needs less filler to fit;
        // the native count (6000) still drives the reset.
        reply = "word ".repeat(390)
        for (city in listOf("Lyon", "Paris", "Nice")) {
            viewModel.onInputChanged("Tell me a short fact about $city.")
            viewModel.sendMessage()
            advanceUntilIdle()
        }
        reply = "Noted."
        ready.value = false
        evictions.emit(Unit)
        advanceUntilIdle()
        val installsBeforeProbe = systemPrompts.size
        nativeTokens = 6000
        viewModel.onInputChanged("Which item came third?")
        viewModel.sendMessage()
        advanceUntilIdle()
        val installsAfterProbe = systemPrompts.size
        assertTrue(systemPrompts.drop(installsBeforeProbe).any { it.contains("milk") }, systemPrompts.joinToString(separator = "\n---\n"))

        nativeTokens = 4300
        viewModel.onInputChanged("Tell me a short fact about Rome.")
        viewModel.sendMessage()
        advanceUntilIdle()
        val installsAfterStreakTurn = systemPrompts.size
        assertEquals(installsAfterProbe + 1, installsAfterStreakTurn, systemPrompts.joinToString(separator = "\n---\n"))
        assertFalse(systemPrompts.last().contains("milk"))

        viewModel.onInputChanged("Tell me a short fact about Oslo.")
        viewModel.sendMessage()
        advanceUntilIdle()
        assertEquals(installsAfterStreakTurn, systemPrompts.size, systemPrompts.joinToString(separator = "\n---\n"))
    }

    @Test
    fun `proactive replay of the same history uses the trigger budget and drops the list`() = runTest(dispatcher) {
        // Depth tradeoff (#1703): the same four turns replayed by a proactive reset get the TRIGGER budget, so the list
        // drops. This documents the capacity cost of TRIGGER; RARE is the mode that keeps the list.
        val systemPrompts = mutableListOf<String>()
        val ready = MutableStateFlow(true)
        val epoch = MutableStateFlow(0L)
        val evictions = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        stubEpochChat(systemPrompts, ready, epoch, evictions, contextWindowSize = 7000)
        var reply = "Noted."
        var nativeTokens: Int? = null
        every { inferenceEngine.generate(any()) } answers {
            flowOf(GenerationResult.Token(reply), GenerationResult.Complete(durationMs = 1L, contextTokenCount = nativeTokens))
        }

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged("My shopping items are milk, eggs, bread and butter.")
        viewModel.sendMessage()
        advanceUntilIdle()
        // #2879: the measured tool cost now sits in the fixed prompt, so the replayed history needs less filler to fit;
        // the native count (6000) still drives the reset.
        reply = "word ".repeat(400)
        for (city in listOf("Lyon", "Paris")) {
            viewModel.onInputChanged("Tell me a short fact about $city.")
            viewModel.sendMessage()
            advanceUntilIdle()
        }
        nativeTokens = 6000
        viewModel.onInputChanged("Tell me a short fact about Nice.")
        viewModel.sendMessage()
        advanceUntilIdle()
        val installsBeforeProbe = systemPrompts.size
        nativeTokens = 4300
        viewModel.onInputChanged("Which item came third?")
        viewModel.sendMessage()
        advanceUntilIdle()

        val replayed = systemPrompts.drop(installsBeforeProbe)
        assertTrue(replayed.any { it.contains("word word") }, systemPrompts.joinToString(separator = "\n---\n"))
        assertFalse(replayed.any { it.contains("milk") }, systemPrompts.joinToString(separator = "\n---\n"))
    }

    @Test
    fun `a rebuild by another job during the RAG call is seen on the next turn and replays (F3)`() = runTest(dispatcher) {
        // #2875, F3: the epoch is recorded before RAG, so a bump inside the RAG call is not taken as already seen.
        val systemPrompts = mutableListOf<String>()
        val epoch = MutableStateFlow(0L)
        stubEpochChat(systemPrompts, MutableStateFlow(true), epoch, MutableSharedFlow(extraBufferCapacity = 1))
        var ragCalls = 0
        coEvery { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) } answers {
            if (++ragCalls == 2) epoch.value += 1
            ""
        }

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged("My name is Sam.")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("Tell me a short fact about Lyon.")
        viewModel.sendMessage()
        advanceUntilIdle()
        val installsBeforeNext = systemPrompts.size
        viewModel.onInputChanged("Tell me a short fact about Paris.")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(
            systemPrompts.drop(installsBeforeNext).any { it.contains("My name is Sam.") },
            systemPrompts.joinToString(separator = "\n---\n"),
        )
    }

    @Test
    fun `a replay gives the engine the earlier exchanges as turns, outside the system prompt (#3419)`() = runTest(dispatcher) {
        val epoch = MutableStateFlow(0L)
        stubEpochChat(mutableListOf(), MutableStateFlow(true), epoch, MutableSharedFlow(extraBufferCapacity = 1))
        val installs = mutableListOf<Pair<String, List<HistoryTurn>>>()
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers { installs += firstArg<String>() to secondArg() }

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        listOf("What's the capital of France?", "How many people live there?").forEach { text ->
            viewModel.onInputChanged(text)
            viewModel.sendMessage()
            advanceUntilIdle()
        }
        epoch.value += 1
        viewModel.onInputChanged("Is it expensive to visit?")
        viewModel.sendMessage()
        advanceUntilIdle()

        val (prompt, history) = installs.last()
        assertEquals(listOf("What's the capital of France?", "How many people live there?"), history.map { it.user })
        assertFalse(prompt.contains("capital of France"), prompt)
    }

    @Test
    fun `after a stop, a retry and an engine reload each earlier exchange is replayed exactly once (#3419)`() = runTest(dispatcher) {
        val ready = MutableStateFlow(true)
        val epoch = MutableStateFlow(0L)
        val evictions = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        stubEpochChat(mutableListOf(), ready, epoch, evictions)
        coEvery { inferenceEngine.initialize(any()) } answers {
            ready.value = true
            epoch.value += 1
        }
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } answers { arg<String>(5) }
        every { inferenceEngine.cancelGeneration() } just runs
        val installs = mutableListOf<List<HistoryTurn>>()
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers { installs += secondArg<List<HistoryTurn>>() }
        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        fun ask(text: String) {
            viewModel.onInputChanged(text)
            viewModel.sendMessage()
            advanceUntilIdle()
        }

        ask("What's the capital of France?")
        // Stopped before the first word.
        every { inferenceEngine.generate(any()) } returns flow { awaitCancellation() }
        ask("Tell me a short fact about Lyon.")
        viewModel.cancelGeneration()
        advanceUntilIdle()
        // A blank answer, which the app asks for again on a rebuilt conversation.
        var calls = 0
        every { inferenceEngine.generate(any()) } answers {
            val text = if (calls++ == 0) "" else "Noted."
            flowOf(GenerationResult.Token(text), GenerationResult.Complete(durationMs = 1L))
        }
        ask("Tell me a short fact about Nice.")
        ready.value = false
        evictions.emit(Unit)
        advanceUntilIdle()
        ask("Tell me a short fact about Rome.")

        val asked = listOf("What's the capital of France?", "Tell me a short fact about Lyon.", "Tell me a short fact about Nice.")
        assertEquals(asked, installs.last().map { it.user })
        assertTrue(installs.all { history -> history.map { it.user } == asked.take(history.size) }, installs.toString())
        assertTrue(installs.flatten().all { it.reply.isNotBlank() }, installs.toString())
        assertEquals(ChatViewModel.UNANSWERED_TURN_PLACEHOLDER, installs.last()[1].reply)
    }

    @Test
    fun `a long chat at 75 percent of the window replays its newest turns, markers included, within the trigger (#3419)`() = runTest(dispatcher) {
        val window = 7000
        stubEpochChat(mutableListOf(), MutableStateFlow(true), MutableStateFlow(0L), MutableSharedFlow(extraBufferCapacity = 1), window)
        var nativeTokens = 3000
        every { inferenceEngine.generate(any()) } answers {
            flowOf(GenerationResult.Token("word ".repeat(40)), GenerationResult.Complete(durationMs = 1L, contextTokenCount = nativeTokens))
        }
        val installs = mutableListOf<Pair<String, List<HistoryTurn>>>()
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers { installs += firstArg<String>() to secondArg() }
        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        val asked = List(40) { "Tell me fact number $it about Paris." }
        for ((turn, text) in asked.withIndex()) {
            if (turn == asked.lastIndex) nativeTokens = ContextWindowManager.resetTriggerTokens(window)
            viewModel.onInputChanged(text)
            viewModel.sendMessage()
            advanceUntilIdle()
        }
        val before = installs.size
        nativeTokens = 3000
        viewModel.onInputChanged("And one more?")
        viewModel.sendMessage()
        advanceUntilIdle()

        val (prompt, history) = installs.drop(before).single()
        assertTrue(history.size in 2 until asked.size, "kept ${history.size}")
        assertEquals(asked.takeLast(history.size), history.map { it.user })
        val tokens = ContextWindowManager().estimateTokens(prompt + historyPromptText(history))
        assertTrue(tokens + ContextWindowManager.RESPONSE_RESERVE <= ContextWindowManager.resetTriggerTokens(window), "starts at $tokens")
    }

    @Test
    fun `one-shot generation by another feature replays the chat history on the next turn`() = runTest(dispatcher) {
        // H1 (#1703): a foreign generateOnce writes into the shared native conversation, so the next turn must replay.
        val systemPrompts = mutableListOf<String>()
        val epoch = MutableStateFlow(0L)
        stubEpochChat(systemPrompts, MutableStateFlow(true), epoch, MutableSharedFlow(extraBufferCapacity = 1))

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        listOf("My name is Sam.", "Tell me a short fact about Lyon.", "Tell me a short fact about Paris.").forEach { text ->
            viewModel.onInputChanged(text)
            viewModel.sendMessage()
            advanceUntilIdle()
        }
        epoch.value += 1
        val installsBeforeProbe = systemPrompts.size
        viewModel.onInputChanged("Tell me a short fact about Rome.")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(systemPrompts.drop(installsBeforeProbe).any { it.contains("My name is Sam.") }, systemPrompts.joinToString(separator = "\n---\n"))
    }

    @Test
    fun `history replay on a tool turn keeps the full persona for the next plain turn`() = runTest(dispatcher) {
        // H2 (#1703): a replay on a MINIMAL tool turn must not leave the MINIMAL persona installed for later plain turns.
        val systemPrompts = mutableListOf<String>()
        val epoch = MutableStateFlow(0L)
        stubEpochChat(systemPrompts, MutableStateFlow(true), epoch, MutableSharedFlow(extraBufferCapacity = 1))
        // Keep smart-title generation out of this probe: it also sets the replay flag.
        val titled = { id: String -> ConversationEntity(id = id, title = "Notes about Sam", createdAt = 1L, updatedAt = 1L) }
        coEvery { conversationRepository.getConversation(any()) } answers { titled(firstArg()) }
        every { conversationRepository.observeConversationById(any()) } answers { flowOf(titled(firstArg())) }

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged("My name is Sam.")
        viewModel.sendMessage()
        advanceUntilIdle()
        epoch.value += 1
        viewModel.onInputChanged("Save a note to buy milk.")
        viewModel.sendMessage()
        advanceUntilIdle()
        val installsBeforePlainTurn = systemPrompts.size
        viewModel.onInputChanged("Tell me a short fact about Rome.")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(
            systemPrompts.drop(installsBeforePlainTurn).any {
                it.contains(com.kernel.ai.core.inference.DEFAULT_SYSTEM_PROMPT) && it.contains("My name is Sam.")
            },
            systemPrompts.joinToString(separator = "\n---\n"),
        )
    }

    @Test
    fun `tool turn at native 3000 on a 7000 window keeps the live conversation`() = runTest(dispatcher) {
        // N1 (#1703): tool turns are checked against the window, not the 0.75 trigger. Native 3000 plus the tool
        // prompt and load_skill envelope fits 7000, so the chat does not reset.
        val systemPrompts = mutableListOf<String>()
        stubEpochChat(
            systemPrompts,
            MutableStateFlow(true),
            MutableStateFlow(0L),
            MutableSharedFlow(extraBufferCapacity = 1),
            contextWindowSize = 7000,
        )
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Noted."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 3000))

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged("My name is Sam.")
        viewModel.sendMessage()
        advanceUntilIdle()
        val installsBeforeToolTurn = systemPrompts.size
        viewModel.onInputChanged("Save a note to buy milk.")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertEquals(installsBeforeToolTurn, systemPrompts.size, systemPrompts.joinToString(separator = "\n---\n"))
    }

    @Test
    fun `tool turn at native 6000 on a 7000 window resets the native conversation`() = runTest(dispatcher) {
        // N1 (#1703), #2410: the projection is native + the load_skill envelope + the measured rules + the reply reserve.
        // 6000 + the envelope + the reserve passes 7000 whatever the rules measure, so the chat resets.
        val systemPrompts = mutableListOf<String>()
        stubEpochChat(
            systemPrompts,
            MutableStateFlow(true),
            MutableStateFlow(0L),
            MutableSharedFlow(extraBufferCapacity = 1),
            contextWindowSize = 7000,
        )
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Noted."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 6000))

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged("My name is Sam.")
        viewModel.sendMessage()
        advanceUntilIdle()
        val installsBeforeToolTurn = systemPrompts.size
        viewModel.onInputChanged("Save a note to buy milk.")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(systemPrompts.size > installsBeforeToolTurn, systemPrompts.joinToString(separator = "\n---\n"))
    }

    @Test
    fun `first turn after the lazy engine load does not rebuild for its own prompt install`() = runTest(dispatcher) {
        // F5 (#1703): the chat-open load fails, so the first send runs initGemma4, which loads the engine and installs the
        // prompt into an empty chat. The engine bumps its epoch for both; the install is recorded, so the turn does not rebuild.
        val systemPrompts = mutableListOf<String>()
        val ready = MutableStateFlow(false)
        val epoch = MutableStateFlow(0L)
        stubEpochChat(systemPrompts, ready, epoch, MutableSharedFlow(extraBufferCapacity = 1))
        var initAttempts = 0
        coEvery { inferenceEngine.initialize(any()) } answers {
            if (++initAttempts == 1) throw InferenceException("model not ready at chat open")
            ready.value = true
            epoch.value += 1
        }
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers {
            systemPrompts += installedText()
            epoch.value += 1
        }
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Hi."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000))

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged("Say hi.")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertEquals(1, systemPrompts.size, systemPrompts.joinToString(separator = "\n---\n"))
    }

    @Test
    fun `proactive reset with a pending external rebuild replays at the trigger budget`() = runTest(dispatcher) {
        // F6 (#1703): a same-turn proactive reset sizes its replay to the trigger even when a RARE reason is pending.
        // The Kestrel pair fits the RARE budget but not the trigger budget, so only the trigger replay drops it.
        val systemPrompts = mutableListOf<String>()
        val epoch = MutableStateFlow(0L)
        stubEpochChat(systemPrompts, MutableStateFlow(true), epoch, MutableSharedFlow(extraBufferCapacity = 1), contextWindowSize = 7000)
        every { inferenceEngine.generate(any()) } returnsMany listOf(
            flowOf(GenerationResult.Token("Noted."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000)),
            flowOf(GenerationResult.Token("alpha ".repeat(760)), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 3300)),
            flowOf(GenerationResult.Token("Bergen."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 3300)),
        )

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged("The code word is Kestrel.")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("Tell me about the Oslo harbour.")
        viewModel.sendMessage()
        advanceUntilIdle()
        epoch.value += 1
        val installsBeforeTurn = systemPrompts.size
        viewModel.onInputChanged("Tell me about Bergen.")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(systemPrompts.size > installsBeforeTurn, systemPrompts.joinToString(separator = "\n---\n"))
        assertTrue(!systemPrompts.last().contains("Kestrel"), systemPrompts.last())
    }

    @Test
    fun `replay on turn two is not repeated over three more turns at native 4500 on a 7000 window`() = runTest(dispatcher) {
        // N2 (#1703): plain turns project native plus their text against the 0.75 trigger, and the response reserve
        // against the window only. Before, the reserve pushed every turn at native 4500 over the trigger.
        val systemPrompts = mutableListOf<String>()
        stubEpochChat(
            systemPrompts,
            MutableStateFlow(true),
            MutableStateFlow(0L),
            MutableSharedFlow(extraBufferCapacity = 1),
            contextWindowSize = 7000,
        )
        var nativeTokens = 5600
        every { inferenceEngine.generate(any()) } answers {
            flowOf(GenerationResult.Token("Noted."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = nativeTokens))
        }

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged("My name is Sam.")
        viewModel.sendMessage()
        advanceUntilIdle()
        // Turn two projects 5600 plus its text over the trigger, so it replays; the replayed chat then reports 4500.
        val installsBeforeReplay = systemPrompts.size
        nativeTokens = 4500
        viewModel.onInputChanged("Tell me a short fact about Rome.")
        viewModel.sendMessage()
        advanceUntilIdle()
        val installsAfterReplay = systemPrompts.size
        assertTrue(installsAfterReplay > installsBeforeReplay, systemPrompts.joinToString(separator = "\n---\n"))
        // Title generation is a one-shot write into the native conversation, so its replay lands on a later turn. Spend
        // those turns first, as the H1 tests do, so the measured turns show only the native-4500 projection.
        for (text in listOf("Tell me a short fact about Lyon.", "Tell me a short fact about Nice.")) {
            viewModel.onInputChanged(text)
            viewModel.sendMessage()
            advanceUntilIdle()
        }
        val installsBeforeCities = systemPrompts.size
        for (city in listOf("Paris", "Berlin", "Madrid")) {
            viewModel.onInputChanged("Tell me a short fact about $city.")
            viewModel.sendMessage()
            advanceUntilIdle()
        }

        assertEquals(installsBeforeCities, systemPrompts.size, systemPrompts.joinToString(separator = "\n---\n"))
    }

    @Test
    fun `auto title still lands after the chat view model is cleared`() = runTest(dispatcher) {
        // #2499: leaving the chat right after the second reply must not cancel its title. The title runs in an
        // outliving scope, so clearing the ViewModel while the one-shot is in flight still saves the title.
        val systemPrompts = mutableListOf<String>()
        val epoch = MutableStateFlow(0L)
        stubEpochChat(systemPrompts, MutableStateFlow(true), epoch, MutableSharedFlow(extraBufferCapacity = 1))
        val titleRequested = CompletableDeferred<Unit>()
        val releaseTitle = CompletableDeferred<Unit>()
        val renamed = CompletableDeferred<String>()
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } coAnswers {
            val prompt = firstArg<String>()
            if (prompt.startsWith("Reply with ONLY a short conversation title")) {
                titleRequested.complete(Unit)
                releaseTitle.await()
                "Trip to Rome"
            } else {
                ""
            }
        }
        coEvery { conversationRepository.renameConversation(any(), any()) } answers {
            // The first-message placeholder is also a rename; only the smart title completes the test.
            if (secondArg<String>() == "Trip to Rome") renamed.complete("Trip to Rome")
        }

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged("Tell me a short fact about Rome.")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("Tell me a short fact about Paris.")
        viewModel.sendMessage()
        advanceUntilIdle()

        // The title request is now in flight and suspended on releaseTitle. Leave the chat while it is pending.
        assertTrue(titleRequested.isCompleted)
        ViewModelStore().apply { put("chat-view-model", viewModel) }.clear()
        advanceUntilIdle()

        releaseTitle.complete(Unit)
        advanceUntilIdle()

        assertEquals("Trip to Rome", renamed.getCompleted())
    }

    @Test
    fun `overflow recovery rebuild is recorded so the next turn does not replay`() = runTest(dispatcher) {
        // N6 (#1703): the rebuild inside the overflow retry advances the conversation epoch. The turn must record it,
        // or the next turn sees an external rebuild and replays the history again.
        val systemPrompts = mutableListOf<String>()
        val epoch = MutableStateFlow(0L)
        stubEpochChat(systemPrompts, MutableStateFlow(true), epoch, MutableSharedFlow(extraBufferCapacity = 1))
        // As in the engine, every native rebuild advances the epoch.
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers {
            systemPrompts += installedText()
            epoch.value += 1
        }
        every { inferenceEngine.generate(any()) } returnsMany listOf(
            flowOf(GenerationResult.Complete(durationMs = 1L, contextTokenCount = 4096)),
            flowOf(GenerationResult.Token("Here."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000)),
            flowOf(GenerationResult.Token("Next."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000)),
        )

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged("Tell me a short fact about Rome.")
        viewModel.sendMessage()
        advanceUntilIdle()
        val installsAfterRetry = systemPrompts.size
        viewModel.onInputChanged("Tell me a short fact about Paris.")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertEquals(installsAfterRetry, systemPrompts.size, systemPrompts.joinToString(separator = "\n---\n"))
    }

    @Test
    fun `background start refusal is not retried`() = runTest(dispatcher) {
        // N7 (#1703): the OS refused the background start, so the model never ran. A retry would only rebuild the
        // native conversation in the background.
        val systemPrompts = mutableListOf<String>()
        stubEpochChat(systemPrompts, MutableStateFlow(true), MutableStateFlow(0L), MutableSharedFlow(extraBufferCapacity = 1))
        every { inferenceEngine.generate(any()) } returns flow<GenerationResult> { throw BackgroundStartRefusedException() }

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged("Tell me a short fact about Rome.")
        viewModel.sendMessage()
        advanceUntilIdle()

        verify(exactly = 1) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `retry after a GPU failure keeps more history than a retry after a context overflow`() = runTest(dispatcher) {
        // N7 (#1703): a GPU failure is not a size problem, so its retry must keep the history an overflow retry would
        // halve. Compared as prompt lengths, since the replay budget depends on the fixed prompt size.
        val gpuRetry = runHistoryThenFailingTurn(InferenceException("GPU status 13")).last()
        val overflowRetry = runHistoryThenFailingTurn(ContextOverflowException("context full")).last()
        assertTrue(gpuRetry.length > overflowRetry.length)
    }

    // Three completed turns of about 1000 chars each, then a fourth that fails with [failure] and retries. Returns the
    // system prompts installed during the run.
    private fun kotlinx.coroutines.test.TestScope.runHistoryThenFailingTurn(failure: Throwable): List<String> {
        val systemPrompts = mutableListOf<String>()
        stubEpochChat(systemPrompts, MutableStateFlow(true), MutableStateFlow(0L), MutableSharedFlow(extraBufferCapacity = 1))
        every { inferenceEngine.generate(any()) } returnsMany listOf(
            flowOf(GenerationResult.Token("EARLY-MARKER " + "alpha ".repeat(170)), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000)),
            flowOf(GenerationResult.Token("beta ".repeat(200)), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000)),
            flowOf(GenerationResult.Token("beta ".repeat(200)), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000)),
            flow<GenerationResult> { throw failure },
            flowOf(GenerationResult.Token("Here."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000)),
        )
        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        listOf("Question one.", "Question two.", "Question three.", "Question four.").forEach { question ->
            viewModel.onInputChanged(question)
            viewModel.sendMessage()
            advanceUntilIdle()
        }
        return systemPrompts
    }

    @Test
    fun `retry after a GPU failure does not repeat the thinking of the failed attempt`() = runTest(dispatcher) {
        // N8 (#1703): thinking streamed before the failure belongs to the failed attempt; the retry keeps only its own.
        val systemPrompts = mutableListOf<String>()
        stubEpochChat(systemPrompts, MutableStateFlow(true), MutableStateFlow(0L), MutableSharedFlow(extraBufferCapacity = 1))
        every { inferenceEngine.generate(any()) } returnsMany listOf(
            flow<GenerationResult> {
                emit(GenerationResult.Thinking("THINK-A"))
                throw InferenceException("GPU status 13")
            },
            flowOf(GenerationResult.Token("Here."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000)),
        )

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged("Tell me a short fact about Rome.")
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify(exactly = 0) {
            conversationRepository.addMessage(any(), "assistant", "Here.", match { it != null && it.contains("THINK-A") }, any(), any())
        }
    }

    @Test
    fun `tool follow-up turn keeps the live conversation at native 3000 on a 7000 window`() = runTest(dispatcher) {
        // Acceptance criterion 2 (#1703): a tool follow-up takes the normal path with its history. At native 3000 on a
        // 7000 window it must not rebuild, so the native conversation keeps the list.
        val systemPrompts = mutableListOf<String>()
        stubEpochChat(
            systemPrompts,
            MutableStateFlow(true),
            MutableStateFlow(0L),
            MutableSharedFlow(extraBufferCapacity = 1),
            contextWindowSize = 7000,
        )
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Added."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 3000))

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged("Add milk, eggs and bread to my shopping list.")
        viewModel.sendMessage()
        advanceUntilIdle()
        val installsBeforeFollowUp = systemPrompts.size
        viewModel.onInputChanged("ok do it")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertEquals(installsBeforeFollowUp, systemPrompts.size, systemPrompts.joinToString(separator = "\n---\n"))
        verify(exactly = 2) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `first send after a cold engine start on an empty chat does not replay`() = runTest(dispatcher) {
        // N5 (#1703): the prompt install after a cold start rebuilds the native conversation. The chat is empty, so the
        // first send has nothing to replay and must not treat that install as an external rebuild.
        val systemPrompts = mutableListOf<String>()
        val ready = MutableStateFlow(false)
        val epoch = MutableStateFlow(0L)
        stubEpochChat(systemPrompts, ready, epoch, MutableSharedFlow(extraBufferCapacity = 1))
        coEvery { inferenceEngine.initialize(any()) } answers {
            ready.value = true
            epoch.value += 1
        }
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers {
            systemPrompts += installedText()
            epoch.value += 1
        }
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Rome is old."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000))

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        val installsBeforeFirstSend = systemPrompts.size
        viewModel.onInputChanged("Tell me a short fact about Rome.")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertEquals(installsBeforeFirstSend, systemPrompts.size, systemPrompts.joinToString(separator = "\n---\n"))
    }

    @Test
    fun `a reply that fails for a reason the user did not cause ends voice mode`() = runTest(dispatcher) {
        // N10 (#1703): the failure branch ends voice mode, as the generic failure path did, so capture does not keep running.
        val systemPrompts = mutableListOf<String>()
        stubEpochChat(systemPrompts, MutableStateFlow(true), MutableStateFlow(0L), MutableSharedFlow(extraBufferCapacity = 1))
        every { inferenceEngine.generate(any()) } returns flow<GenerationResult> { throw IllegalStateException("generation broke") }

        coEvery { voiceInputController.startListening(any()) } coAnswers { awaitCancellation() }
        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.startVoiceInput()
        assertTrue(viewModel.voiceMode.value != null, "voice mode must be active before the failing turn")
        viewModel.onInputChanged("Tell me a short fact about Rome.")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertEquals(null, viewModel.voiceMode.value)
    }

    @Test
    fun `plain turn at the same native count does not trigger a proactive reset`() = runTest(dispatcher) {
        // Control for the tool-turn projection: same native count, no tool prompt.
        val systemPrompts = mutableListOf<String>()
        stubEpochChat(systemPrompts, MutableStateFlow(true), MutableStateFlow(0L), MutableSharedFlow(extraBufferCapacity = 1))
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Noted."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 2000))

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged("My name is Sam.")
        viewModel.sendMessage()
        advanceUntilIdle()
        val installsBeforePlainTurn = systemPrompts.size
        viewModel.onInputChanged("Tell me a short fact about Rome.")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertEquals(installsBeforePlainTurn, systemPrompts.size, systemPrompts.joinToString(separator = "\n---\n"))
    }

    @Test
    fun `completion at the context window retries once when nothing has streamed`() = runTest(dispatcher) {
        // M3 (#1703): Complete at or past the window means the prefill overflowed; retry before any token shows.
        val systemPrompts = mutableListOf<String>()
        stubEpochChat(systemPrompts, MutableStateFlow(true), MutableStateFlow(0L), MutableSharedFlow(extraBufferCapacity = 1))
        every { inferenceEngine.generate(any()) } returnsMany listOf(
            flowOf(GenerationResult.Complete(durationMs = 1L, contextTokenCount = 4096)),
            flowOf(GenerationResult.Token("Here."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000)),
        )

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged("Tell me a short fact about Rome.")
        viewModel.sendMessage()
        advanceUntilIdle()

        verify(exactly = 2) { inferenceEngine.generate(any()) }
        coVerify { conversationRepository.addMessage(any(), "assistant", "Here.", any(), any(), any()) }
    }

    @Test
    fun `completion at the context window after a streamed token keeps the reply with a notice and rebuilds next turn`() =
        runTest(dispatcher) {
            // N9 (#1703): tokens already reached the user, so the reply is kept. It is flagged for the UI only, and the
            // next turn rebuilds the history without the notice.
            val systemPrompts = mutableListOf<String>()
            stubEpochChat(systemPrompts, MutableStateFlow(true), MutableStateFlow(0L), MutableSharedFlow(extraBufferCapacity = 1))
            every { inferenceEngine.generate(any()) } returnsMany listOf(
                flowOf(GenerationResult.Token("Partial reply."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 4096)),
                flowOf(GenerationResult.Token("Next."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000)),
            )

            val viewModel = createViewModel(SavedStateHandle())
            advanceUntilIdle()
            viewModel.onInputChanged("Tell me a short fact about Rome.")
            viewModel.sendMessage()
            advanceUntilIdle()
            val installsAfterFirstTurn = systemPrompts.size
            assertTrue(visibleMessages(viewModel).any { it.role == ChatMessage.Role.ASSISTANT && it.contextLimitNotice })
            viewModel.onInputChanged("Tell me a short fact about Paris.")
            viewModel.sendMessage()
            advanceUntilIdle()

            verify(exactly = 2) { inferenceEngine.generate(any()) }
            coVerify { conversationRepository.addMessage(any(), "assistant", "Partial reply.", any(), any(), any()) }
            assertTrue(
                visibleMessages(viewModel).any {
                    it.role == ChatMessage.Role.ASSISTANT && it.content == "Partial reply." && it.contextLimitNotice
                },
            )
            assertTrue(systemPrompts.size > installsAfterFirstTurn, systemPrompts.joinToString(separator = "\n---\n"))
            assertTrue(
                systemPrompts.drop(installsAfterFirstTurn).none { it.contains("reached the context limit") },
                systemPrompts.joinToString(separator = "\n---\n"),
            )
        }

    @Test
    fun `GPU failure before the first token retries once and recovers`() =
        runTest(dispatcher) {
            // M4 (#1703): a GPU failure with no output yet gets one retry on a rebuilt conversation.
            val systemPrompts = mutableListOf<String>()
            stubEpochChat(systemPrompts, MutableStateFlow(true), MutableStateFlow(0L), MutableSharedFlow())
            every { inferenceEngine.generate(any()) } returnsMany listOf(
                flow<GenerationResult> { throw InferenceException("Generation failed: Status Code: 13") },
                flowOf(GenerationResult.Token("Recovered."), GenerationResult.Complete(durationMs = 1L)),
            )

            val viewModel = createViewModel(SavedStateHandle())
            advanceUntilIdle()
            viewModel.onInputChanged("Tell me a short fact about Rome.")
            viewModel.sendMessage()
            advanceUntilIdle()

            verify(exactly = 2) { inferenceEngine.generate(any()) }
            coVerify { conversationRepository.addMessage(any(), "assistant", "Recovered.", any(), any(), any()) }
        }

    @Test
    fun `GPU failure that repeats before the first token shows the failure reply, not a cancel`() =
        runTest(dispatcher) {
            // M4 (#1703): after the one retry also fails, the user gets an honest failure reply, not "cancelled".
            val systemPrompts = mutableListOf<String>()
            stubEpochChat(systemPrompts, MutableStateFlow(true), MutableStateFlow(0L), MutableSharedFlow())
            every { inferenceEngine.generate(any()) } answers {
                flow<GenerationResult> { throw InferenceException("Generation failed: Status Code: 13") }
            }

            val viewModel = createViewModel(SavedStateHandle())
            advanceUntilIdle()
            viewModel.onInputChanged("Tell me a short fact about Rome.")
            viewModel.sendMessage()
            advanceUntilIdle()

            verify(exactly = 2) { inferenceEngine.generate(any()) }
            coVerify {
                conversationRepository.addMessage(
                    any(),
                    "assistant",
                    "I couldn't finish that reply. Please try again.",
                    any(),
                    any(), any()
                )
            }
        }

    private fun stubEpochChat(
        systemPrompts: MutableList<String>,
        ready: MutableStateFlow<Boolean>,
        epoch: MutableStateFlow<Long>,
        evictions: MutableSharedFlow<Unit>,
        contextWindowSize: Int = 4096,
    ) {
        every { inferenceEngine.isReady } returns ready
        every { inferenceEngine.resolvedMaxTokens } returns MutableStateFlow(contextWindowSize)
        every { inferenceEngine.isGenerating } returns MutableStateFlow(false)
        every { inferenceEngine.activeBackend } returns MutableStateFlow(BackendType.GPU)
        every { inferenceEngine.conversationEpoch } returns epoch
        every { inferenceEngine.evictionEvents } returns evictions
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        coEvery { modelSettingsRepository.getSettings(any()) } returns ModelSettingsEntity(
            modelId = "gemma_4_e4b",
            contextWindowSize = contextWindowSize,
            temperature = 0.7f,
            topP = 0.9f,
            topK = 64,
            showThinkingProcess = false,
            speculativeDecodingEnabled = false,
            updatedAt = 1L,
        )
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Noted."), GenerationResult.Complete(durationMs = 1L))
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers { systemPrompts += installedText() }
        every { quickIntentRouter.route(any()) } answers {
            QuickIntentRouter.RouteResult.FallThrough(input = firstArg())
        }
        every { slotValidationRegistry.validateParams(any(), any()) } returns null
        every { slotValidationRegistry.validate(any(), any(), any()) } returns SlotValidationResult.valid()
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } returnsMany
            listOf("user-1", "assistant-1", "user-2", "assistant-2")
    }

    @Test
    fun `persona change before a deferred voice command still reaches its prompt`() = runTest(dispatcher) {
        // Deferring the chat-open install must not drop a prompt change: the turn's single install
        // is built after the change (#1920).
        val query = "Tell me a short story about a dog"
        val personaMode = MutableStateFlow(PersonaMode.FULL)
        val systemPrompts = mutableListOf<String>()
        every { jandalPersona.personaMode } returns personaMode
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.isGenerating } returns MutableStateFlow(false)
        every { inferenceEngine.activeBackend } returns MutableStateFlow(BackendType.GPU)
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Done."), GenerationResult.Complete(durationMs = 1L))
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers { systemPrompts += installedText() }
        every { quickIntentRouter.route(query) } returns QuickIntentRouter.RouteResult.FallThrough(input = query)
        every { slotValidationRegistry.validateParams(any(), any()) } returns null
        every { slotValidationRegistry.validate(any(), any(), any()) } returns SlotValidationResult.valid()
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } returnsMany
            listOf("user-msg", "assistant-msg")

        val viewModel = createViewModel(SavedStateHandle(mapOf("initialQuery" to query)))
        advanceUntilIdle()
        every { jandalPersona.currentPersonaMode } returns PersonaMode.BORING
        personaMode.value = PersonaMode.BORING
        advanceUntilIdle()
        viewModel.submitInitialQueryIfNeeded(query)
        advanceUntilIdle()

        assertEquals(1, systemPrompts.size, systemPrompts.joinToString(separator = "\n---\n"))
        assertTrue(systemPrompts.single().contains(BORING_AI_SYSTEM_PROMPT), systemPrompts.single())
    }

    @Test
    fun `skipping duplicate restored initial query clears minimal handoff for next send`() = runTest(dispatcher) {
        val systemPrompts = mutableListOf<String>()
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Hi"), GenerationResult.Complete(durationMs = 1L))
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers {
            systemPrompts += installedText()
        }
        coEvery { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) } returns "memory context"
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } returnsMany
            listOf("user-msg-1", "assistant-msg-1", "user-msg-2", "assistant-msg-2")
        coEvery { conversationRepository.getMessagesOnce("conv-existing") } returns listOf(
            com.kernel.ai.core.memory.entity.MessageEntity(
                id = "msg-1",
                conversationId = "conv-existing",
                role = "user",
                content = "and ice cream to my last",
                thinkingText = null,
                timestamp = 1L,
            ),
        )
        every { quickIntentRouter.route("follow up question") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "follow up question")

        val savedStateHandle = SavedStateHandle(
            mapOf(
                "conversationId" to "conv-existing",
                "minimalContext" to true,
            ),
        )
        val viewModel = ChatViewModel(
          savedStateHandle = savedStateHandle,
          speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
          chatPreferences = chatPreferences,
          voiceInputPreferences = voiceInputPreferences,
          kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
          mealPlanSessionRepository = mealPlanSessionRepository,
          mealPlannerCoordinator = mealPlannerCoordinator,
              savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )

        advanceUntilIdle()
        viewModel.submitInitialQueryIfNeeded("and ice cream to my last")
        assertTrue(savedStateHandle.get<Boolean>("minimalContext") == false)

        viewModel.onInputChanged("follow up question")
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify(atLeast = 1) { ragRepository.getRelevantContext("follow up question", any(), any(), any(), any()) }
        assertTrue(
            systemPrompts.any { it.contains(DEFAULT_SYSTEM_PROMPT) },
            systemPrompts.joinToString(separator = "\n---\n"),
        )
    }

    @Test
    fun `a question with a tool keyword inside another word gets the memory search (#3059)`() = runTest(dispatcher) {
        val query = "Where is my trailer stored?"
        val sent = mutableListOf<String>()
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.generate(capture(sent)) } returns
            flowOf(GenerationResult.Token("In the barn."), GenerationResult.Complete(durationMs = 1L))
        coEvery { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) } returns "My trailer is stored in the barn."
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } returnsMany
            listOf("user-msg", "assistant-msg")
        every { quickIntentRouter.route(query) } returns QuickIntentRouter.RouteResult.FallThrough(input = query)

        val viewModel = createViewModel(SavedStateHandle())
        advanceUntilIdle()
        viewModel.onInputChanged(query)
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify(exactly = 1) { ragRepository.getRelevantContext(query, any(), any(), any(), any()) }
        assertTrue(sent.single().contains("My trailer is stored in the barn."), sent.joinToString("\n---\n"))
        assertFalse(sent.single().contains("[Tool Use"), sent.joinToString("\n---\n"))
    }

    @Test
    fun `negated tool mention preserves RAG and selected history for recall`() = runTest(dispatcher) {
        val query = "Do not call any tools. What did I say earlier?"
        val historyMarker = "Prior-history-marker: KORU-42"
        val prompts = mutableListOf<String>()
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.activeBackend } returns MutableStateFlow(BackendType.GPU)
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("You mentioned KORU-42."), GenerationResult.Complete(durationMs = 1L))
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers {
            prompts += installedText()
        }
        coEvery { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) } returns "retrieved memory"
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } returnsMany
            listOf("user-msg", "assistant-msg")
        coEvery { conversationRepository.getMessagesOnce("conv-existing") } returns listOf(
            com.kernel.ai.core.memory.entity.MessageEntity(
                id = "prior-user",
                conversationId = "conv-existing",
                role = "user",
                content = historyMarker,
                thinkingText = null,
                timestamp = 1L,
            ),
            com.kernel.ai.core.memory.entity.MessageEntity(
                id = "prior-assistant",
                conversationId = "conv-existing",
                role = "assistant",
                content = "I will remember that.",
                thinkingText = null,
                timestamp = 2L,
            ),
        )
        every { quickIntentRouter.route(query) } returns
            QuickIntentRouter.RouteResult.FallThrough(input = query)

        val viewModel = createViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        viewModel.onInputChanged(query)
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(
            prompts.any { it.contains(historyMarker) },
            "Recall turn should keep selected conversation history in the prompt",
        )
        // #2875: the replayed history is in the live window, so the same-chat RAG search must leave it out.
        val excluded = slot<Set<String>>()
        coVerify(atLeast = 1) { ragRepository.getRelevantContext(query, any(), any(), capture(excluded), any()) }
        assertTrue(
            excluded.captured.containsAll(setOf("prior-user", "prior-assistant")),
            "replayed history must be excluded from the RAG history search, got ${excluded.captured}",
        )
    }

    @Test
    fun `blank response retries without RAG context on first zero-token generation`() = runTest(dispatcher) {
        val prompts = mutableListOf<String>()
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        // First call: 0 tokens (blank). Second call (retry): normal response.
        every { inferenceEngine.generate(capture(prompts)) } returnsMany listOf(
            flowOf(GenerationResult.Complete(durationMs = 1L)),
            flowOf(GenerationResult.Token("Got it."), GenerationResult.Complete(durationMs = 1L)),
        )
        coEvery { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) } returns "RAG memory context"
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } returnsMany
            listOf("user-msg-id", "assistant-msg-id")
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(input = "hello")

        val viewModel = ChatViewModel(
          savedStateHandle = SavedStateHandle(),
          speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
          chatPreferences = chatPreferences,
          voiceInputPreferences = voiceInputPreferences,
          kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
          mealPlanSessionRepository = mealPlanSessionRepository,
          mealPlannerCoordinator = mealPlannerCoordinator,
              savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )
        advanceUntilIdle()

        viewModel.onInputChanged("hello")
        viewModel.sendMessage()
        advanceUntilIdle()

        // First prompt included RAG context; retry prompt must not.
        assertTrue(prompts.size == 2, "Expected 2 generate() calls, got ${prompts.size}")
        assertTrue(prompts[0].contains("RAG memory context"), "First prompt should contain RAG context")
        assertTrue(!prompts[1].contains("RAG memory context"), "Retry prompt must not contain RAG context")

        // Final assistant message saved to DB must be the retry response (not a blank or fallback).
        coVerify(atLeast = 1) { conversationRepository.addMessage(any(), eq("assistant"), eq("Got it."), any(), any(), any()) }
    }

    @Test
    fun `blank response shows fallback when retry also produces zero tokens`() = runTest(dispatcher) {
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        // Both calls produce 0 tokens.
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Complete(durationMs = 1L))
        coEvery { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) } returns "RAG memory context"
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } returnsMany
            listOf("user-msg-id", "assistant-fallback-id")
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(input = "hello")

        val viewModel = ChatViewModel(
          savedStateHandle = SavedStateHandle(),
          speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
          chatPreferences = chatPreferences,
          voiceInputPreferences = voiceInputPreferences,
          kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
          mealPlanSessionRepository = mealPlanSessionRepository,
          mealPlannerCoordinator = mealPlannerCoordinator,
              savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )
        advanceUntilIdle()

        viewModel.onInputChanged("hello")
        viewModel.sendMessage()
        advanceUntilIdle()

        // Fallback message must be persisted to DB.
        coVerify(atLeast = 1) {
            conversationRepository.addMessage(
                any(), eq("assistant"), match { it.contains("lost my train of thought") }, any(), any(), any()
            )
        }
        // User message must be indexed into RAG even when fallback fires.
        val userMsgId = slot<String>()
        coVerify { conversationRepository.addUserMessageMarkingPending(any(), capture(userMsgId), any(), any()) }
        coVerify(atLeast = 1) { ragRepository.indexMessage(userMsgId.captured, any(), "hello") }
        // Fallback text must not be indexed.
        coVerify(exactly = 0) { ragRepository.indexMessage("assistant-fallback-id", any(), any()) }
    }

    private fun chatViewModel(savedStateHandle: SavedStateHandle) = ChatViewModel(
        savedStateHandle = savedStateHandle,
        speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
        chatPreferences = chatPreferences,
        voiceInputPreferences = voiceInputPreferences,
        kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
        mealPlanSessionRepository = mealPlanSessionRepository,
        mealPlannerCoordinator = mealPlannerCoordinator,
            savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
    )

    /**
     * One conversation as Room holds it between process lifetimes: its messages and its in-flight marker.
     * [simulateProcessDeath] ends the turns this process was running, as process death does.
     */
    private class PersistedConversation {
        val messages = mutableListOf<com.kernel.ai.core.memory.entity.MessageEntity>()
        var pendingUserMsgId: String? = null
        var pendingProcessToken: String? = null

        fun append(
            conversationId: String,
            role: String,
            content: String,
            thinkingText: String?,
            id: String = "msg-${System.nanoTime()}",
        ): String {
            messages += com.kernel.ai.core.memory.entity.MessageEntity(
                id = id,
                conversationId = conversationId,
                role = role,
                content = content,
                thinkingText = thinkingText,
                timestamp = messages.size + 1L,
            )
            return id
        }

        fun simulateProcessDeath() {
            pendingUserMsgId?.let { LiveTurnRegistry.turnEnded(it) }
        }
    }

    /**
     * Backs the conversation repository with [PersistedConversation]. [ConversationRepository.recoverInterruptedTurn]
     * is modelled by the same rule as the Room transaction (its own test covers the SQL): another process's marker
     * whose user message is still the last message gets the notice, and the marker is cleared.
     */
    private fun backConversationStore(conversationId: String): PersistedConversation {
        val store = PersistedConversation()
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } answers {
            store.append(firstArg<String>(), secondArg<String>(), thirdArg<String>(), arg<String?>(3))
        }
        coEvery { conversationRepository.addUserMessageMarkingPending(any(), any(), any(), any()) } answers {
            val userMsgId = secondArg<String>()
            store.append(firstArg<String>(), "user", thirdArg<String>(), null, id = userMsgId)
            // The repository registers the turn as live inside its transaction (#2389).
            LiveTurnRegistry.turnStarted(userMsgId)
            store.pendingUserMsgId = userMsgId
            store.pendingProcessToken = arg<String>(3)
            userMsgId
        }
        coEvery { conversationRepository.clearPendingReply(any(), any()) } answers {
            if (secondArg<String>() == store.pendingUserMsgId) {
                store.pendingUserMsgId = null
            }
        }
        coEvery { conversationRepository.recoverInterruptedTurn(any(), any()) } answers {
            val pending = store.pendingUserMsgId
            val isInterrupted = pending != null && !LiveTurnRegistry.isTurnLive(pending) &&
                store.messages.last().let { it.id == pending && it.role == "user" }
            if (isInterrupted) {
                store.append(firstArg<String>(), "assistant", INTERRUPTED_TURN_NOTICE, null)
                val sameProcess = store.pendingProcessToken == secondArg<String>()
                store.pendingUserMsgId = null
                store.pendingProcessToken = null
                RecoveredTurn(sameProcess = sameProcess)
            } else {
                null
            }
        }
        coEvery { conversationRepository.getMessagesOnce(conversationId) } answers { store.messages.toList() }
        return store
    }

    private fun routeEverythingToLlm() {
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { quickIntentRouter.route(any()) } answers {
            QuickIntentRouter.RouteResult.FallThrough(input = firstArg())
        }
    }

    /** Subscribes to [viewModel]'s uiState so the WhileSubscribed flow computes, then returns the latest Ready messages. */
    private fun TestScope.visibleMessages(viewModel: ChatViewModel): List<ChatMessage> {
        val seen = mutableListOf<ChatUiState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect { seen += it } }
        advanceUntilIdle()
        val state = seen.last()
        check(state is ChatUiState.Ready) { "uiState=$state" }
        return state.messages
    }

    @Test
    fun `process death mid-turn restores interrupted notice without re-running the turn`() = runTest(dispatcher) {
        val store = backConversationStore("conv-existing")
        routeEverythingToLlm()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("The capital is"))
            awaitCancellation()
        }
        val chat = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        chat.submitInitialQueryIfNeeded("What is the capital of New Zealand?")
        advanceUntilIdle()
        assertNotNull(store.pendingUserMsgId)

        store.simulateProcessDeath()
        val restored = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        restored.submitInitialQueryIfNeeded("What is the capital of New Zealand?")
        advanceUntilIdle()

        val messages = visibleMessages(restored)
        assertEquals(ChatMessage.Role.USER, messages[messages.size - 2].role)
        assertEquals(ChatMessage.Role.ASSISTANT, messages.last().role)
        assertEquals(INTERRUPTED_TURN_NOTICE, messages.last().content)
        assertNull(store.pendingUserMsgId)
        verify(exactly = 1) { inferenceEngine.generate(any()) }
        coVerify(exactly = 0) { ragRepository.indexMessage(any(), any(), INTERRUPTED_TURN_NOTICE) }
        coVerify(exactly = 0) { voiceOutputController.speak(any()) }
    }

    @Test
    fun `follow-up after process death replays the interrupted question but not the notice`() = runTest(dispatcher) {
        val store = backConversationStore("conv-existing")
        routeEverythingToLlm()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("Tom Holland is"))
            awaitCancellation()
        }
        val chat = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        chat.submitInitialQueryIfNeeded("Where is Tom Holland from")
        advanceUntilIdle()

        store.simulateProcessDeath()
        val systemPrompts = mutableListOf<String>()
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers { systemPrompts += installedText() }
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Ok."), GenerationResult.Complete(durationMs = 1L))
        val restored = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        restored.onInputChanged("Retry")
        restored.sendMessage()
        advanceUntilIdle()

        val replayed = systemPrompts.filter { it.contains("Where is Tom Holland from") }
        assertTrue(replayed.isNotEmpty(), systemPrompts.joinToString(separator = "\n---\n"))
        assertTrue(systemPrompts.none { it.contains(INTERRUPTED_TURN_NOTICE) })
        // The question must be replayed as its own turn with the neutral placeholder, not smuggled in elsewhere.
        assertTrue(
            replayed.any { it.contains("User: Where is Tom Holland from\nAssistant: (no answer was given)") },
            systemPrompts.joinToString(separator = "\n---\n"),
        )
        // The interrupted turn is not re-run: one generate for the initial question, one for "Retry".
        verify(exactly = 2) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `interrupted question survives a completed retry turn and a later replay`() = runTest(dispatcher) {
        val store = backConversationStore("conv-existing")
        routeEverythingToLlm()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("Tom Holland is"))
            awaitCancellation()
        }
        val chat = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        chat.submitInitialQueryIfNeeded("Where is Tom Holland from")
        advanceUntilIdle()

        store.simulateProcessDeath()
        val systemPrompts = mutableListOf<String>()
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers { systemPrompts += installedText() }
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Ok."), GenerationResult.Complete(durationMs = 1L))
        val restored = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        // First follow-up resolves "Retry" against the replayed question.
        restored.onInputChanged("Retry")
        restored.sendMessage()
        advanceUntilIdle()
        // Second follow-up completes a full turn after the retry.
        restored.onInputChanged("And where does he live now")
        restored.sendMessage()
        advanceUntilIdle()

        // Force a fresh replay the way the next process death or restart would: the interrupted
        // question must still be carried, not dropped because a later user message now follows it.
        val promptsBeforeLater = systemPrompts.size
        val later = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        later.onInputChanged("Thanks")
        later.sendMessage()
        advanceUntilIdle()

        val laterPrompts = systemPrompts.drop(promptsBeforeLater)
        assertTrue(
            laterPrompts.any { it.contains("User: Where is Tom Holland from\nAssistant: (no answer was given)") },
            laterPrompts.joinToString(separator = "\n---\n"),
        )
        assertTrue(systemPrompts.none { it.contains(INTERRUPTED_TURN_NOTICE) })
    }

    @Test
    fun `completed turn clears the marker and leaves no notice after restart`() = runTest(dispatcher) {
        val store = backConversationStore("conv-existing")
        routeEverythingToLlm()
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Wellington."), GenerationResult.Complete(durationMs = 1L))
        val chat = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        chat.submitInitialQueryIfNeeded("What is the capital of New Zealand?")
        advanceUntilIdle()
        assertNull(store.pendingUserMsgId)

        store.simulateProcessDeath()
        val restored = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        val messages = visibleMessages(restored)
        assertEquals("Wellington.", messages.last().content)
        assertTrue(store.messages.none { it.content == INTERRUPTED_TURN_NOTICE })
    }

    @Test
    fun `failed turn clears the marker so a restart shows no notice`() = runTest(dispatcher) {
        val store = backConversationStore("conv-existing")
        routeEverythingToLlm()
        every { inferenceEngine.generate(any()) } returns flow {
            throw IllegalStateException("engine failed")
        }
        val chat = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        chat.submitInitialQueryIfNeeded("What is the capital of New Zealand?")
        advanceUntilIdle()
        assertNull(store.pendingUserMsgId)

        store.simulateProcessDeath()
        chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        assertTrue(store.messages.none { it.content == INTERRUPTED_TURN_NOTICE })
    }

    @Test
    fun `turn cut off by closing the chat is reported when the chat reopens in this process`() = runTest(dispatcher) {
        val store = backConversationStore("conv-existing")
        routeEverythingToLlm()
        every { inferenceEngine.generate(any()) } returns flow {
            awaitCancellation()
        }
        val chat = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        chat.submitInitialQueryIfNeeded("What is the capital of New Zealand?")
        advanceUntilIdle()
        assertNotNull(store.pendingUserMsgId)

        clearViewModel(chat)
        advanceUntilIdle()
        assertNotNull(store.pendingUserMsgId)

        chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()

        assertEquals(INTERRUPTED_TURN_NOTICE, store.messages.last().content)
        assertNull(store.pendingUserMsgId)
    }

    /** Closes the chat after [written] of the reply and opens it again. */
    private fun TestScope.reopenedAfter(written: String): List<ChatMessage> {
        val store = backConversationStore("conv-existing")
        routeEverythingToLlm()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Thinking("The user wants a long story."))
            emit(GenerationResult.Token(written))
            awaitCancellation()
        }
        val chat = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        chat.submitInitialQueryIfNeeded("Tell me a long story about a lighthouse")
        advanceUntilIdle()
        clearViewModel(chat)
        advanceUntilIdle()
        val restored = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        assertEquals(2, store.messages.size, written)
        return visibleMessages(restored)
    }

    @Test
    fun `a chat closed after only a greeting or a word says so when it reopens`() = runTest(dispatcher) {
        for (written in listOf("Morena,", "Morena, Sam.", "Kia ora Sam! ", "Kia ora! Once", "Hello there.", "The")) {
            val last = reopenedAfter(written).last()
            assertEquals(INTERRUPTED_TURN_NOTICE, last.content, written)
            assertFalse(last.isStreaming, written)
        }
    }

    @Test
    fun `a chat closed during its reply keeps what was written when it reopens`() = runTest(dispatcher) {
        for (written in listOf("Morena, Sam. Once upon a time", "Once upon", "Kia ora. Wellington.", "Yes.")) {
            val last = reopenedAfter(written).last()
            assertEquals(written, last.content)
            assertFalse(last.isStreaming, written)
        }
    }

    @Test
    fun `chat reopened while its turn is still generating in this process gets no notice`() = runTest(dispatcher) {
        val store = backConversationStore("conv-existing")
        routeEverythingToLlm()
        every { inferenceEngine.generate(any()) } returns flow {
            awaitCancellation()
        }
        val running = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        running.submitInitialQueryIfNeeded("What is the capital of New Zealand?")
        advanceUntilIdle()
        val userMsgId = store.pendingUserMsgId!!

        chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()

        assertTrue(store.messages.none { it.content == INTERRUPTED_TURN_NOTICE })
        assertEquals(userMsgId, store.pendingUserMsgId)
        clearViewModel(running)
        advanceUntilIdle()
    }

    @Test
    fun `turn cut off while its generation was still stopping is reported when the chat reopens`() = runTest(dispatcher) {
        val store = backConversationStore("conv-existing")
        routeEverythingToLlm()
        val generationStopped = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            // Native generation that ignores cancellation until it returns: the turn's coroutine outlives its ViewModel.
            withContext(NonCancellable) { generationStopped.await() }
        }
        val chat = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        chat.submitInitialQueryIfNeeded("What is the capital of New Zealand?")
        advanceUntilIdle()

        clearViewModel(chat)
        advanceUntilIdle()
        assertNotNull(store.pendingUserMsgId)

        chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()

        assertEquals(INTERRUPTED_TURN_NOTICE, store.messages.last().content)
        assertNull(store.pendingUserMsgId)
        generationStopped.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, store.messages.count { it.role == "assistant" })
    }

    @Test
    fun `what was that after an interrupted turn does not put the notice in its prompt`() = runTest(dispatcher) {
        val store = backConversationStore("conv-existing")
        routeEverythingToLlm()
        store.append("conv-existing", "user", "Tell me about kiwis", null)
        store.append("conv-existing", "assistant", "Kiwis are flightless birds.", null)
        store.pendingUserMsgId = store.append("conv-existing", "user", "Write a very long story", null)
        val prompts = mutableListOf<String>()
        every { inferenceEngine.generate(capture(prompts)) } returns
            flowOf(GenerationResult.Token("Sure."), GenerationResult.Complete(durationMs = 1L))
        val chat = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        assertEquals(INTERRUPTED_TURN_NOTICE, store.messages.last().content)

        chat.submitInitialQueryIfNeeded("what was that?")
        advanceUntilIdle()

        val prompt = prompts.last()
        assertTrue(prompt.contains("Kiwis are flightless birds."), "The prior exchange must still reach the prompt")
        assertFalse(prompt.contains(INTERRUPTED_TURN_NOTICE), "The notice is not conversation content")
    }

    @Test
    fun `turn stopped by the user and closed before it stopped gets no notice on reopen`() = runTest(dispatcher) {
        val store = backConversationStore("conv-existing")
        routeEverythingToLlm()
        val generationStopped = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            // Native generation that has not yet stopped after the user pressed Stop.
            withContext(NonCancellable) { generationStopped.await() }
        }
        every { inferenceEngine.cancelGeneration() } answers { }
        val chat = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        chat.submitInitialQueryIfNeeded("What is the capital of New Zealand?")
        advanceUntilIdle()
        chat.cancelGeneration()
        advanceUntilIdle()

        clearViewModel(chat)
        advanceUntilIdle()
        assertNull(store.pendingUserMsgId)

        chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        assertTrue(store.messages.none { it.content == INTERRUPTED_TURN_NOTICE })

        generationStopped.complete(Unit)
        advanceUntilIdle()
        assertTrue(store.messages.none { it.content == INTERRUPTED_TURN_NOTICE })
    }

    @Test
    fun `generation end is journaled as COMPLETE when the reply finishes`() = runTest(dispatcher) {
        backConversationStore("conv-existing")
        routeEverythingToLlm()
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Wellington."), GenerationResult.Complete(durationMs = 1L))
        val mark = markJournal()
        val chat = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        chat.submitInitialQueryIfNeeded("What is the capital of New Zealand?")
        advanceUntilIdle()

        assertEquals(listOf("COMPLETE"), generationEndOutcomesAfter(mark))
    }

    @Test
    fun `generation end is journaled as ERROR when the engine fails`() = runTest(dispatcher) {
        backConversationStore("conv-existing")
        routeEverythingToLlm()
        every { inferenceEngine.generate(any()) } returns flow {
            throw IllegalStateException("engine failed")
        }
        val mark = markJournal()
        val chat = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        chat.submitInitialQueryIfNeeded("What is the capital of New Zealand?")
        advanceUntilIdle()

        assertEquals(listOf("ERROR"), generationEndOutcomesAfter(mark))
    }

    @Test
    fun `generation end is journaled as CANCELLED when the user stops the reply`() = runTest(dispatcher) {
        backConversationStore("conv-existing")
        routeEverythingToLlm()
        val replyStopped = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("Partial"))
            replyStopped.await()
        }
        // The engine ends the stream once it is told to stop, as native generation does.
        every { inferenceEngine.cancelGeneration() } answers { replyStopped.complete(Unit) }
        val mark = markJournal()
        val chat = chatViewModel(SavedStateHandle(mapOf("conversationId" to "conv-existing")))
        advanceUntilIdle()
        chat.submitInitialQueryIfNeeded("What is the capital of New Zealand?")
        advanceUntilIdle()
        chat.cancelGeneration()
        advanceUntilIdle()

        assertEquals(listOf("CANCELLED"), generationEndOutcomesAfter(mark))
    }

    /**
     * Installs the journal and records a numeric marker (the journal redacts string values). Events after the marker
     * belong to the test that took it.
     */
    private fun markJournal(): Long {
        val journal = java.io.File.createTempFile("jandal-chat-end", ".log").apply { deleteOnExit() }
        JandalEvents.install(journal)
        val mark = System.nanoTime() % 999_999_999L
        JandalEvents.record("test", "mark", "id" to mark)
        JandalEvents.awaitWritesForTest()
        return mark
    }

    private fun generationEndOutcomesAfter(mark: Long): List<String> {
        JandalEvents.awaitWritesForTest()
        val lines = JandalEvents.exportLines()
        val start = lines.indexOfFirst { it.contains(mark.toString()) }
        check(start >= 0) { "journal marker $mark missing from export" }
        return lines.drop(start + 1)
            .filter { it.contains(" generation stage ") && it.contains("stage=END") }
            .map { it.substringAfter("outcome=") }
    }

    private fun clearViewModel(viewModel: ChatViewModel) {
        androidx.lifecycle.ViewModelStore()
            .apply { put("chat-view-model", viewModel) }
            .clear()
    }

    // Replaced by ChatViewModelRetryStateMachineTest Scenario B — with a real
    // KernelAIToolSet, the terminal-tool-flow path exercises the correct state machine.

    @Test
    fun `independent commands do not leak previous message history into system prompt`() = runTest(dispatcher) {
        val systemPrompts = mutableListOf<String>()
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.isGenerating } returns MutableStateFlow(false)
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("ok"), GenerationResult.Complete(durationMs = 1L))
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers {
            systemPrompts += installedText()
        }
        every { slotValidationRegistry.validateParams(any(), any()) } returns null
        every { slotValidationRegistry.validate(any(), any(), any()) } returns SlotValidationResult.valid()
        coEvery { inferenceEngine.resetConversation() } just runs
        // GPU reset behavior is controlled by the debug switch in unit tests.
        every { inferenceEngine.activeBackend } returns MutableStateFlow(BackendType.GPU)
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } returnsMany
            listOf("user-msg-1", "assistant-msg-1", "user-msg-2", "assistant-msg-2")
        // Both inputs fall through to LLM (no QIR match) to trigger the history replay path
        every { quickIntentRouter.route(any()) } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "ignored")

        val viewModel = createViewModel()
        advanceUntilIdle()

        // Command 1: independent command that goes through LLM
        viewModel.submitInitialQueryIfNeeded("set a timer for 2 hours")
        advanceUntilIdle()

        // Command 2: independent command — must NOT leak Command 1's text into system prompt history
        viewModel.submitInitialQueryIfNeeded("what time is it")
        advanceUntilIdle()

        // The last system prompt should be for Command 2
        // It must NOT contain the first command's user text in the history turns
        val lastSystemPrompt = systemPrompts.lastOrNull()
        assertNotNull(lastSystemPrompt, "Expected at least one updateSystemPrompt call")
        assertFalse(
            lastSystemPrompt!!.contains("set a timer for 2 hours"),
            "Independent command history replay must not leak previous commands into system prompt",
        )
    }

    @Test
    fun `failed model initialization exposes retry and reuses installed model`() = runTest(dispatcher) {
        val modelPath = "/models/gemma-4-E4B-it.litertlm"
        val isReady = MutableStateFlow(false)
        val initializedPaths = mutableListOf<String>()
        val settings = ModelSettingsEntity(
            modelId = "gemma_4_e4b",
            contextWindowSize = 8192,
            temperature = 0.7f,
            topP = 0.9f,
            topK = 64,
            showThinkingProcess = true,
            speculativeDecodingEnabled = false,
            updatedAt = 1L,
        )
        every { inferenceEngine.isReady } returns isReady
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { downloadManager.getModelPath(KernelModel.GEMMA_4_E4B) } returns modelPath
        coEvery { downloadManager.preferredConversationModel() } returns KernelModel.GEMMA_4_E4B
        coEvery { modelSettingsRepository.getSettings("gemma_4_e4b") } returns settings
        coEvery { inferenceEngine.initialize(any()) } coAnswers {
            initializedPaths += firstArg<ModelConfig>().modelPath
            if (initializedPaths.size == 1) {
                throw IllegalStateException("GPU context lost")
            }
            isReady.value = true
        }

        val viewModel = createViewModel()
        val observedStates = mutableListOf<ChatUiState>()
        val collector = launch { viewModel.uiState.collect { observedStates += it } }
        advanceUntilIdle()

        val failure = observedStates.last { it is ChatUiState.ModelInitializationFailed }
            as ChatUiState.ModelInitializationFailed
        assertEquals("Failed to load AI model: GPU context lost", failure.message)

        viewModel.retryModelInitialization()
        advanceUntilIdle()

        assertTrue(observedStates.last() is ChatUiState.Ready)
        assertEquals(listOf(modelPath, modelPath), initializedPaths)
        verify(exactly = 0) { downloadManager.startDownload(any(), any(), any()) }
        collector.cancel()
    }

    @Test
    fun `stalled initialization shows retryable error and retry reaches ready`() = runTest(dispatcher) {
        val modelPath = "/models/gemma-4-E4B-it.litertlm"
        val isReady = MutableStateFlow(false)
        val firstInitStarted = CompletableDeferred<Unit>()
        val releaseFirstInit = CompletableDeferred<Unit>()
        var initializeCalls = 0
        val settings = ModelSettingsEntity(
            modelId = "gemma_4_e4b",
            contextWindowSize = 8192,
            temperature = 0.7f,
            topP = 0.9f,
            topK = 64,
            showThinkingProcess = true,
            speculativeDecodingEnabled = false,
            updatedAt = 1L,
        )
        every { inferenceEngine.isReady } returns isReady
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { downloadManager.getModelPath(KernelModel.GEMMA_4_E4B) } returns modelPath
        coEvery { downloadManager.preferredConversationModel() } returns KernelModel.GEMMA_4_E4B
        coEvery { modelSettingsRepository.getSettings("gemma_4_e4b") } returns settings
        coEvery { inferenceEngine.initialize(any()) } coAnswers {
            initializeCalls++
            if (initializeCalls == 1) {
                firstInitStarted.complete(Unit)
                releaseFirstInit.await()
                throw IllegalStateException("first native initialization returned after watchdog")
            }
            isReady.value = true
        }

        val viewModel = createViewModel()
        val observedStates = mutableListOf<ChatUiState>()
        val collector = launch { viewModel.uiState.collect { observedStates += it } }
        runCurrent()
        assertTrue(firstInitStarted.isCompleted)
        mockkObject(InferenceGenerationService.Companion)
        every { InferenceGenerationService.endVoiceHandoff(any()) } just runs

        advanceTimeBy(MODEL_INITIALIZATION_WATCHDOG_MS + 1)
        runCurrent()
        val failure = observedStates.last { it is ChatUiState.ModelInitializationFailed }
            as ChatUiState.ModelInitializationFailed
        assertTrue(failure.message.contains("taking too long"))
        // The watchdog reports a slow init that is still running; it must not release a voice handoff that its reply needs.
        verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(any()) }

        viewModel.retryModelInitialization()
        runCurrent()
        assertEquals(1, initializeCalls, "Retry must wait for the in-flight native initialization")
        assertFalse(isReady.value, "Retry must not overlap the still-running native initialization")

        releaseFirstInit.complete(Unit)
        advanceUntilIdle()

        assertTrue(observedStates.last() is ChatUiState.Ready)
        assertEquals(2, initializeCalls)
        collector.cancel()
    }

    @Test
    fun `late successful initialization clears watchdog error before later loading`() = runTest(dispatcher) {
        val modelPath = "/models/gemma-4-E4B-it.litertlm"
        val isReady = MutableStateFlow(false)
        val initStarted = CompletableDeferred<Unit>()
        val releaseInit = CompletableDeferred<Unit>()
        val settings = ModelSettingsEntity(
            modelId = "gemma_4_e4b",
            contextWindowSize = 8192,
            temperature = 0.7f,
            topP = 0.9f,
            topK = 64,
            showThinkingProcess = true,
            speculativeDecodingEnabled = false,
            updatedAt = 1L,
        )
        every { inferenceEngine.isReady } returns isReady
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { downloadManager.getModelPath(KernelModel.GEMMA_4_E4B) } returns modelPath
        coEvery { downloadManager.preferredConversationModel() } returns KernelModel.GEMMA_4_E4B
        coEvery { modelSettingsRepository.getSettings("gemma_4_e4b") } returns settings
        coEvery { inferenceEngine.initialize(any()) } coAnswers {
            initStarted.complete(Unit)
            releaseInit.await()
            isReady.value = true
        }

        val viewModel = createViewModel()
        val observedStates = mutableListOf<ChatUiState>()
        val collector = launch { viewModel.uiState.collect { observedStates += it } }
        runCurrent()
        assertTrue(initStarted.isCompleted)

        advanceTimeBy(MODEL_INITIALIZATION_WATCHDOG_MS + 1)
        runCurrent()
        assertTrue(observedStates.last() is ChatUiState.ModelInitializationFailed)

        releaseInit.complete(Unit)
        advanceUntilIdle()
        assertTrue(observedStates.last() is ChatUiState.Ready)

        isReady.value = false
        runCurrent()
        assertEquals(
            true,
            (observedStates.last() as? ChatUiState.Ready)?.isReloadingModel,
            "A later not-ready transition must keep the chat with the loading line, not show the stale watchdog error",
        )
        collector.cancel()
    }

    @Test
    fun `watchdog does not run while eager initialization waits for the shared lock`() = runTest(dispatcher) {
        val modelPath = "/models/gemma-4-E4B-it.litertlm"
        val isReady = MutableStateFlow(false)
        val lockAcquired = CompletableDeferred<Unit>()
        val releaseLock = CompletableDeferred<Unit>()
        val settings = ModelSettingsEntity(
            modelId = "gemma_4_e4b",
            contextWindowSize = 8192,
            temperature = 0.7f,
            topP = 0.9f,
            topK = 64,
            showThinkingProcess = true,
            speculativeDecodingEnabled = false,
            updatedAt = 1L,
        )
        val lockHolder = launch {
            Gemma4InitLock.mutex.lock()
            try {
                lockAcquired.complete(Unit)
                releaseLock.await()
            } finally {
                Gemma4InitLock.mutex.unlock()
            }
        }
        runCurrent()
        assertTrue(lockAcquired.isCompleted)

        every { inferenceEngine.isReady } returns isReady
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { downloadManager.getModelPath(KernelModel.GEMMA_4_E4B) } returns modelPath
        coEvery { downloadManager.preferredConversationModel() } returns KernelModel.GEMMA_4_E4B
        coEvery { modelSettingsRepository.getSettings("gemma_4_e4b") } returns settings
        coEvery { inferenceEngine.initialize(any()) } coAnswers { isReady.value = true }

        val viewModel = createViewModel()
        val observedStates = mutableListOf<ChatUiState>()
        val collector = launch { viewModel.uiState.collect { observedStates += it } }
        runCurrent()
        advanceTimeBy(MODEL_INITIALIZATION_WATCHDOG_MS + 1)
        runCurrent()
        assertFalse(
            observedStates.any { it is ChatUiState.ModelInitializationFailed },
            "Waiting for the shared initialization lock is not an initialization failure",
        )

        releaseLock.complete(Unit)
        advanceUntilIdle()
        assertTrue(observedStates.last() is ChatUiState.Ready)
        collector.cancel()
        lockHolder.join()
    }

    @Test
    fun `watchdog starts only after eager initialization reaches foreground`() = runTest(dispatcher) {
        val modelPath = "/models/gemma-4-E4B-it.litertlm"
        val isReady = MutableStateFlow(false)
        val owner = mockk<LifecycleOwner>()
        val lifecycle = mockk<Lifecycle>()
        var lifecycleState = Lifecycle.State.CREATED
        val observers = mutableListOf<LifecycleEventObserver>()
        val settings = ModelSettingsEntity(
            modelId = "gemma_4_e4b",
            contextWindowSize = 8192,
            temperature = 0.7f,
            topP = 0.9f,
            topK = 64,
            showThinkingProcess = true,
            speculativeDecodingEnabled = false,
            updatedAt = 1L,
        )
        every { owner.lifecycle } returns lifecycle
        every { lifecycle.currentState } answers { lifecycleState }
        every { lifecycle.addObserver(any()) } answers {
            observers += firstArg<LifecycleEventObserver>()
        }
        every { lifecycle.removeObserver(any()) } just runs
        every { ProcessLifecycleOwner.Companion.get() } returns owner
        every { inferenceEngine.isReady } returns isReady
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { downloadManager.getModelPath(KernelModel.GEMMA_4_E4B) } returns modelPath
        coEvery { downloadManager.preferredConversationModel() } returns KernelModel.GEMMA_4_E4B
        coEvery { modelSettingsRepository.getSettings("gemma_4_e4b") } returns settings
        coEvery { inferenceEngine.initialize(any()) } coAnswers { isReady.value = true }

        val viewModel = createViewModel()
        val observedStates = mutableListOf<ChatUiState>()
        val collector = launch { viewModel.uiState.collect { observedStates += it } }
        runCurrent()
        assertTrue(observers.isNotEmpty())

        advanceTimeBy(MODEL_INITIALIZATION_WATCHDOG_MS + 1)
        runCurrent()
        assertFalse(
            observedStates.any { it is ChatUiState.ModelInitializationFailed },
            "Waiting for the app to reach foreground is not model initialization time",
        )

        lifecycleState = Lifecycle.State.STARTED
        observers.toList().forEach { it.onStateChanged(owner, Lifecycle.Event.ON_START) }
        advanceUntilIdle()
        assertTrue(observedStates.last() is ChatUiState.Ready)
        collector.cancel()
    }

    @Test
    fun `reply initialization is not blocked by an eager init waiting for foreground (#2264)`() = runTest(dispatcher) {
        val modelPath = "/models/gemma-4-E4B-it.litertlm"
        val isReady = MutableStateFlow(false)
        val owner = mockk<LifecycleOwner>()
        val lifecycle = mockk<Lifecycle>()
        var lifecycleState = Lifecycle.State.CREATED
        val observers = mutableListOf<LifecycleEventObserver>()
        stubCreatedLifecycleColdEngine(owner, lifecycle, { lifecycleState }, observers, isReady, modelPath)
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Done."), GenerationResult.Complete(durationMs = 1L))
        every { quickIntentRouter.route("tell me about jandals") } returns
            QuickIntentRouter.RouteResult.FallThrough(input = "tell me about jandals")
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } returnsMany
            listOf("user-msg", "assistant-msg")

        val viewModel = createViewModel()
        runCurrent()
        assertTrue(observers.isNotEmpty(), "Eager init should be parked waiting for foreground")

        // A voice reply has to load the engine while the app is still CREATED: the parked eager init must
        // not hold the lock the reply's initGemma4 needs.
        viewModel.submitInitialQueryIfNeeded("tell me about jandals", speakResponse = true)
        advanceUntilIdle()

        coVerify(exactly = 1) { inferenceEngine.initialize(any()) }
        coVerify { inferenceEngine.initialize(match { it.spokenRequest }) } // #3299: loaded by the spoken turn itself
        assertEquals(Lifecycle.State.CREATED, lifecycleState)
    }

    @Test
    fun `eager initialization skips the foreground wait while a voice handoff is pending (#2264)`() = runTest(dispatcher) {
        val modelPath = "/models/gemma-4-E4B-it.litertlm"
        val isReady = MutableStateFlow(false)
        val owner = mockk<LifecycleOwner>()
        val lifecycle = mockk<Lifecycle>()
        var lifecycleState = Lifecycle.State.CREATED
        val observers = mutableListOf<LifecycleEventObserver>()
        stubCreatedLifecycleColdEngine(owner, lifecycle, { lifecycleState }, observers, isReady, modelPath)
        mockkObject(InferenceGenerationService.Companion)
        every { InferenceGenerationService.isVoiceHandoffPending() } returns true

        createViewModel()
        advanceUntilIdle()

        coVerify(exactly = 1) { inferenceEngine.initialize(any()) }
        assertEquals(Lifecycle.State.CREATED, lifecycleState)
    }

    private fun stubCreatedLifecycleColdEngine(
        owner: LifecycleOwner,
        lifecycle: Lifecycle,
        currentState: () -> Lifecycle.State,
        observers: MutableList<LifecycleEventObserver>,
        isReady: MutableStateFlow<Boolean>,
        modelPath: String,
    ) {
        val settings = ModelSettingsEntity(
            modelId = "gemma_4_e4b",
            contextWindowSize = 8192,
            temperature = 0.7f,
            topP = 0.9f,
            topK = 64,
            showThinkingProcess = true,
            speculativeDecodingEnabled = false,
            updatedAt = 1L,
        )
        every { owner.lifecycle } returns lifecycle
        every { lifecycle.currentState } answers { currentState() }
        every { lifecycle.addObserver(any()) } answers {
            observers += firstArg<LifecycleEventObserver>()
        }
        every { lifecycle.removeObserver(any()) } just runs
        every { ProcessLifecycleOwner.Companion.get() } returns owner
        every { inferenceEngine.isReady } returns isReady
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { downloadManager.getModelPath(KernelModel.GEMMA_4_E4B) } returns modelPath
        coEvery { downloadManager.preferredConversationModel() } returns KernelModel.GEMMA_4_E4B
        coEvery { modelSettingsRepository.getSettings("gemma_4_e4b") } returns settings
        coEvery { inferenceEngine.initialize(any()) } coAnswers { isReady.value = true }
    }

    @Test
    fun `fresh viewmodel on warm engine hydrates model and settings without reinitialising`() = runTest(dispatcher) {
        val persisted = ModelSettingsEntity(
            modelId = "gemma_4_e4b",
            contextWindowSize = 8192,
            temperature = 0.42f,
            topP = 0.7f,
            topK = 96,
            showThinkingProcess = false,
            speculativeDecodingEnabled = true,
            updatedAt = 2L,
        )
        // Engine reports ready BEFORE the ViewModel's init path runs (#1459) and is
        // running E4B. Note: no preferredConversationModel/getModelPath stubs here —
        // the warm path must hydrate from the loaded model, not the preference, so a
        // wrong implementation reaching the cold path fails the initialize() verify.
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.loadedModelPath } returns "/models/gemma-4-E4B-it.litertlm"
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { downloadManager.downloadStates } returns MutableStateFlow(
            mapOf(KernelModel.GEMMA_4_E4B to DownloadState.Downloaded("/models/gemma-4-E4B-it.litertlm")),
        )
        coEvery { modelSettingsRepository.getSettings("gemma_4_e4b") } returns persisted

        val viewModel = createViewModel()
        // currentModel is stateIn(WhileSubscribed) — collect to observe hydration.
        val currentModels = mutableListOf<KernelModel?>()
        val collector = launch { viewModel.currentModel.collect { currentModels += it } }
        advanceUntilIdle()

        assertEquals(KernelModel.GEMMA_4_E4B, currentModels.last())
        assertEquals(persisted, viewModel.activeModelSettings.value)

        val state = viewModel.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready
        assertNotNull(state.modelCapabilities)
        assertEquals(persisted.temperature, state.temperature)
        assertEquals(persisted.topP, state.topP)
        assertEquals(persisted.topK, state.topK)
        assertFalse(state.showThinkingProcess)

        // The already-ready path must never re-initialise the warm engine.
        coVerify(exactly = 0) { inferenceEngine.initialize(any()) }
        collector.cancel()
    }

    @Test
    fun `warm engine hydrates the loaded model not the changed preference`() = runTest(dispatcher) {
        val e4bSettings = ModelSettingsEntity(
            modelId = "gemma_4_e4b",
            contextWindowSize = 8192,
            temperature = 0.42f,
            topP = 0.7f,
            topK = 96,
            showThinkingProcess = false,
            speculativeDecodingEnabled = true,
            updatedAt = 2L,
        )
        val e2bSettings = ModelSettingsEntity(
            modelId = "gemma_4_e2b",
            contextWindowSize = 4096,
            temperature = 0.99f,
            topP = 0.6f,
            topK = 12,
            showThinkingProcess = true,
            speculativeDecodingEnabled = false,
            updatedAt = 3L,
        )
        // Singleton engine is ready and running E4B (review #1460 Finding 1).
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.loadedModelPath } returns "/models/gemma-4-E4B-it.litertlm"
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { downloadManager.downloadStates } returns MutableStateFlow(
            mapOf(KernelModel.GEMMA_4_E4B to DownloadState.Downloaded("/models/gemma-4-E4B-it.litertlm")),
        )
        // The user's preference has since changed to E2B — it takes effect on next
        // launch and must NOT override what the warm engine is actually running.
        coEvery { downloadManager.preferredConversationModel() } returns KernelModel.GEMMA_4_E2B
        coEvery { modelSettingsRepository.getSettings("gemma_4_e4b") } returns e4bSettings
        coEvery { modelSettingsRepository.getSettings("gemma_4_e2b") } returns e2bSettings

        val viewModel = createViewModel()
        val currentModels = mutableListOf<KernelModel?>()
        val collector = launch { viewModel.currentModel.collect { currentModels += it } }
        advanceUntilIdle()

        assertEquals(KernelModel.GEMMA_4_E4B, currentModels.last())
        assertEquals(e4bSettings, viewModel.activeModelSettings.value)

        val state = viewModel.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready
        assertNotNull(state.modelCapabilities)
        assertEquals(e4bSettings.temperature, state.temperature)
        assertEquals(e4bSettings.topK, state.topK)
        assertFalse(state.showThinkingProcess)

        // The preference (E2B) was never consulted for hydration.
        coVerify(exactly = 0) { modelSettingsRepository.getSettings("gemma_4_e2b") }
        coVerify(exactly = 0) { inferenceEngine.initialize(any()) }
        collector.cancel()
    }

    @Test
    fun `sendMessage waiting on warmup mutex hydrates state without double initialising`() = runTest(dispatcher) {
        val persisted = ModelSettingsEntity(
            modelId = "gemma_4_e4b",
            contextWindowSize = 8192,
            temperature = 0.42f,
            topP = 0.7f,
            topK = 96,
            showThinkingProcess = false,
            speculativeDecodingEnabled = true,
            updatedAt = 2L,
        )
        val isReadyFlow = MutableStateFlow(false)
        // Engine warms up DURING this test. getSettings blocks until the test flips
        // isReady, so initEngineWhenReady holds the init mutex while sendMessage's
        // initGemma4 waits on it — the exact race that hits initGemma4's
        // already-ready branch (#1459).
        val settingsGate = CompletableDeferred<Unit>()
        every { inferenceEngine.isReady } returns isReadyFlow
        every { inferenceEngine.loadedModelPath } returns "/models/gemma-4-E4B-it.litertlm"
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { downloadManager.downloadStates } returns MutableStateFlow(
            mapOf(KernelModel.GEMMA_4_E4B to DownloadState.Downloaded("/models/gemma-4-E4B-it.litertlm")),
        )
        coEvery { downloadManager.preferredConversationModel() } returns KernelModel.GEMMA_4_E4B
        coEvery { downloadManager.getModelPath(any()) } returns "/models/gemma-4-E4B-it.litertlm"
        coEvery { modelSettingsRepository.getSettings(any()) } coAnswers { settingsGate.await(); persisted }
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(input = "hello")
        every { inferenceEngine.generate(any()) } returns flowOf(GenerationResult.Complete(durationMs = 1L))

        val viewModel = createViewModel()
        // currentModel is stateIn(WhileSubscribed) — collect to observe hydration.
        val currentModels = mutableListOf<KernelModel?>()
        val collector = launch { viewModel.currentModel.collect { currentModels += it } }
        runCurrent()
        // initEngineWhenReady is now parked inside getSettings, holding the init mutex. Assert
        // that explicitly: if the foreground gate aborted the eager cold path, initGemma4's own
        // cold path would hydrate later and this test would silently stop covering the race.
        coVerify(exactly = 1) { modelSettingsRepository.getSettings(any()) }

        viewModel.onInputChanged("hello")
        viewModel.sendMessage()
        runCurrent()
        // sendMessage's initGemma4 is now waiting on the mutex.

        // Engine completes warm-up while initGemma4 waits.
        isReadyFlow.value = true
        settingsGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(KernelModel.GEMMA_4_E4B, currentModels.last())
        assertEquals(persisted, viewModel.activeModelSettings.value)

        val state = viewModel.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready
        assertNotNull(state.modelCapabilities)
        assertEquals(persisted.temperature, state.temperature)
        assertFalse(state.showThinkingProcess)

        // Only initEngineWhenReady's cold path may initialise — initGemma4's
        // already-ready branch must never re-initialise the warm engine.
        coVerify(exactly = 1) { inferenceEngine.initialize(any()) }
        collector.cancel()
    }

    @Test
    fun `warm engine settings read failure surfaces error and blocks apply`() = runTest(dispatcher) {
        val persisted = ModelSettingsEntity(
            modelId = "gemma_4_e4b",
            contextWindowSize = 8192,
            temperature = 0.42f,
            topP = 0.7f,
            topK = 96,
            showThinkingProcess = false,
            speculativeDecodingEnabled = true,
            updatedAt = 2L,
        )
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.loadedModelPath } returns "/models/gemma-4-E4B-it.litertlm"
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { downloadManager.downloadStates } returns MutableStateFlow(
            mapOf(KernelModel.GEMMA_4_E4B to DownloadState.Downloaded("/models/gemma-4-E4B-it.litertlm")),
        )
        // Settings read failure must be caught and surfaced like the cold path, not
        // escape the init coroutine (review #1460). Only the FIRST read (the init
        // hydration) fails — later reads from the persona-collector prompt builder
        // are unrelated pre-existing behaviour.
        var settingsReads = 0
        coEvery { modelSettingsRepository.getSettings(any()) } coAnswers {
            if (settingsReads++ == 0) throw RuntimeException("db down") else persisted
        }

        val viewModel = createViewModel()
        // currentModel is stateIn(WhileSubscribed) — collect to observe hydration.
        val currentModels = mutableListOf<KernelModel?>()
        val collector = launch { viewModel.currentModel.collect { currentModels += it } }
        advanceUntilIdle()

        val state = viewModel.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready
        assertTrue(
            state.error!!.contains("Failed to load AI model"),
            "settings read failure on warm engine must surface an error, got: ${state.error}",
        )
        // Hydration is atomic: the failed settings read must leave the ViewModel
        // without an active model so the sheet cannot present fabricated defaults
        // as the real configuration (review #1460 Finding 2).
        assertNull(currentModels.last())
        assertNull(viewModel.activeModelSettings.value)
        coVerify(exactly = 0) { inferenceEngine.initialize(any()) }

        // Apply cannot persist/reconfigure fabricated fallback values without an
        // active settings snapshot.
        val fabricatedDraft = ModelSettingsEntity(
            modelId = "gemma_4_e4b",
            contextWindowSize = 4096,
            temperature = 0.9f,
            topP = 0.8f,
            topK = 32,
            showThinkingProcess = true,
            speculativeDecodingEnabled = false,
            updatedAt = 1L,
        )
        viewModel.applyModelSettingsAndStartNewChat(fabricatedDraft)
        advanceUntilIdle()

        coVerify(exactly = 0) { inferenceEngine.reconfigureConversation(any()) }
        coVerify(exactly = 0) { modelSettingsRepository.saveSettings(any()) }
        val afterApply = viewModel.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready
        assertTrue(
            afterApply.error!!.contains("no active model", ignoreCase = true),
            "apply after failed settings hydration must fail with no active model, got: ${afterApply.error}",
        )
        collector.cancel()
    }

    @Test
    fun `fresh conversation reset failure exposes retryable model error`() = runTest(dispatcher) {
        val isReady = MutableStateFlow(true)
        val settings = ModelSettingsEntity(
            modelId = "gemma_4_e4b",
            contextWindowSize = 8192,
            temperature = 0.7f,
            topP = 0.9f,
            topK = 64,
            showThinkingProcess = true,
            speculativeDecodingEnabled = false,
            updatedAt = 1L,
        )
        every { inferenceEngine.isReady } returns isReady
        every { inferenceEngine.loadedModelPath } returns "/models/gemma-4-E4B-it.litertlm"
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { downloadManager.downloadStates } returns MutableStateFlow(
            mapOf(KernelModel.GEMMA_4_E4B to DownloadState.Downloaded("/models/gemma-4-E4B-it.litertlm")),
        )
        coEvery { modelSettingsRepository.getSettings("gemma_4_e4b") } returns settings

        val viewModel = createViewModel()
        val observedStates = mutableListOf<ChatUiState>()
        val collector = launch { viewModel.uiState.collect { observedStates += it } }
        advanceUntilIdle()
        assertTrue(observedStates.last() is ChatUiState.Ready)

        isReady.value = false
        coEvery { inferenceEngine.resetConversation() } throws IllegalStateException("GPU context lost")
        viewModel.startNewConversation()
        advanceUntilIdle()

        val failure = observedStates.last { it is ChatUiState.ModelInitializationFailed }
            as ChatUiState.ModelInitializationFailed
        assertEquals("Failed to load AI model: GPU context lost", failure.message)
        collector.cancel()
    }

    private fun createViewModel(
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
    ): ChatViewModel = ChatViewModel(
      savedStateHandle = savedStateHandle,
      speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
      chatPreferences = chatPreferences,
      voiceInputPreferences = voiceInputPreferences,
      kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
      mealPlanSessionRepository = mealPlanSessionRepository,
      mealPlannerCoordinator = mealPlannerCoordinator,
          savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
    )

    private fun invokeOnCleared(viewModel: ChatViewModel) {
        val method = ChatViewModel::class.java.getDeclaredMethod("onCleared")
        method.isAccessible = true
        method.invoke(viewModel)
    }
}
