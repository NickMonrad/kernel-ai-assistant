package com.kernel.ai.feature.chat

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.google.ai.edge.litertlm.ToolProvider
import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.inference.PersonaMode
import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.inference.download.ModelDownloadManager
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.entity.ModelSettingsEntity
import com.kernel.ai.core.memory.rag.RagRepository
import com.kernel.ai.core.memory.repository.ConversationRepository
import com.kernel.ai.feature.chat.model.ChatMessage
import com.kernel.ai.feature.chat.model.ChatUiState
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.ModelSettingsRepository
import com.kernel.ai.core.memory.repository.MealPlanSessionRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.memory.usecase.EpisodicDistillationUseCase
import com.kernel.ai.core.memory.usecase.VerboseLoggingPreferenceUseCase
import com.kernel.ai.core.model.availability.GatedModelStatusRepository
import com.kernel.ai.core.permissions.APP_PERMISSIONS_DESTINATION
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.skills.FramedTurnGate
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.js.JsSkillRunner
import com.kernel.ai.core.skills.HomeCountryProvider
import com.kernel.ai.core.skills.QueryWikipediaSkill
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.ContactLookupRecovery
import com.kernel.ai.core.skills.SettingsAction
import com.kernel.ai.core.skills.SettingsDeepLink
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.skills.slot.SlotValidationResult
import com.kernel.ai.core.skills.mealplan.MealPlannerCoordinator
import com.kernel.ai.core.skills.intent.IntentRecoveryOrchestrator
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.memory.prefs.ChatPreferences
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceOutputStreamingSession
import com.kernel.ai.core.voice.VoiceSpeakRequest
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.clearMocks
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.slot
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * The shared chat test setup (ADR 0023, #2638): every engine, repository and skill double a [ChatViewModel] needs, with the
 * default stubs. Test classes extend it and build their own [ChatViewModel] with [createViewModel].
 */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class ChatViewModelTestFixture {

    protected val dispatcher = StandardTestDispatcher()

    // Mocked dependencies (everything except QIR)
    protected val inferenceEngine: InferenceEngine = mockk(relaxed = true)
    protected val downloadManager: ModelDownloadManager = mockk(relaxed = true)
    protected val conversationRepository: ConversationRepository = mockk<ConversationRepository>(relaxed = true)
        .routeUserMessagesThroughAddMessage()
    protected val ragRepository: RagRepository = mockk(relaxed = true)
    protected val userProfileRepository: UserProfileRepository = mockk(relaxed = true)
    protected val memoryRepository: MemoryRepository = mockk(relaxed = true)
    protected val mealPlanSessionRepository: MealPlanSessionRepository = mockk(relaxed = true)
    protected val episodicDistillationUseCase: EpisodicDistillationUseCase = mockk(relaxed = true)
    protected val modelSettingsRepository: ModelSettingsRepository = mockk(relaxed = true)
    protected val mealPlannerCoordinator: MealPlannerCoordinator = mockk(relaxed = true)
    protected val skillRegistry: SkillRegistry = mockk(relaxed = true)
    protected val skillExecutor: SkillExecutor = mockk(relaxed = true)
    protected open val slotFillerManager: SlotFillerManager = mockk(relaxed = true)
    protected val slotValidationRegistry: SlotValidationRegistry = mockk(relaxed = true)
    protected open val clockRepository: com.kernel.ai.core.memory.clock.ClockRepository? = null
    protected open val carryOnChat: CarryOnChat? = null
    protected open val kernelAIToolSet: KernelAIToolSet = mockFramedGateToolSet()
    protected val toolProvider: ToolProvider = mockk(relaxed = true)
    protected val embeddingEngine: EmbeddingEngine = mockk(relaxed = true)
    protected val voiceInputController: VoiceInputController = mockk(relaxed = true)
    protected val voiceOutputController: VoiceOutputController = mockk(relaxed = true)
    protected val voiceStreamingSession: VoiceOutputStreamingSession = mockk(relaxed = true)
    protected val voiceOutputPreferences: VoiceOutputPreferences = mockk(relaxed = true)
    protected val jandalPersona: JandalPersona = mockk(relaxed = true)
    protected val nzTruthSeedingService: NzTruthSeedingService = mockk(relaxed = true)
    protected val verboseLoggingPreferenceUseCase: VerboseLoggingPreferenceUseCase = mockk(relaxed = true)
    protected val gatedModelStatusRepository: GatedModelStatusRepository = mockk(relaxed = true)
    protected val startListeningCuePlayer: StartListeningCuePlayer = mockk(relaxed = true)
    protected val chatPreferences: ChatPreferences = mockk(relaxed = true)
    protected val voiceInputPreferences: com.kernel.ai.core.voice.VoiceInputPreferences = mockk(relaxed = true)
    protected val intentRecoveryOrchestrator: IntentRecoveryOrchestrator = mockk(relaxed = true)

    // Real QIR (no classifier — regex-only)
    protected val realRouter = QuickIntentRouter()

    protected var weatherSkillResult: SkillResult = SkillResult.Success("Currently 18°C and partly cloudy in your area.")

    protected val weatherSkill = object : Skill {
        override val name = "get_weather"
        override val description = "Get weather"
        override val schema = SkillSchema()

        override suspend fun execute(call: SkillCall): SkillResult = weatherSkillResult
    }

    protected val spokenResponsesEnabled = MutableStateFlow(false)

    @BeforeEach
    open fun setUp() {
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
        Dispatchers.setMain(dispatcher)
        weatherSkillResult = SkillResult.Success("Currently 18°C and partly cloudy in your area.")
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0

        // Inference engine — ready, generating not called
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.isGenerating } returns MutableStateFlow(false)
        every { inferenceEngine.activeBackend } returns MutableStateFlow<BackendType?>(null)
        every { inferenceEngine.resolvedMaxTokens } returns MutableStateFlow(0)
        every { inferenceEngine.evictionEvents } returns emptyFlow()
        every { inferenceEngine.conversationEpoch } returns MutableStateFlow(0L)
        every { inferenceEngine.generateWithDebugTrace(any(), any()) } answers {
            inferenceEngine.generate(firstArg())
        }
        coEvery { inferenceEngine.updateSystemPrompt(any()) } just runs
        coEvery { inferenceEngine.resetConversation() } just runs

        // Download state
        every { downloadManager.downloadStates } returns MutableStateFlow<Map<KernelModel, DownloadState>>(emptyMap())
        every { downloadManager.downloadSources } returns MutableStateFlow(emptyMap())
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { downloadManager.deviceTier } returns HardwareTier.FLAGSHIP

        // The real toolset runs each generation's block with its gate (#2668). The mock must run it too.
        coEvery { kernelAIToolSet.withFramedTurnGate<Any?>(any(), any()) } coAnswers {
            secondArg<suspend () -> Any?>().invoke()
        }

        // Conversation repo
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

        // Chat preferences
        every { chatPreferences.fontSize } returns flowOf(1)
        every { chatPreferences.bubbleTheme } returns flowOf("system")
        every { chatPreferences.userFontColor } returns flowOf(null)
        every { chatPreferences.assistantFontColor } returns flowOf(null)
        every { chatPreferences.wallpaperType } returns flowOf("none")
        every { chatPreferences.wallpaperColor } returns flowOf(null)
        every { chatPreferences.wallpaperImageUri } returns flowOf(null)
        every { chatPreferences.copyToolCalls } returns flowOf(false)
        every { chatPreferences.copyThinking } returns flowOf(false)

        // Persona
        every { jandalPersona.personaMode } returns MutableStateFlow(PersonaMode.FULL)
        every { jandalPersona.currentPersonaMode } returns PersonaMode.FULL

        // Validation
        every { slotValidationRegistry.validateParams(any(), any()) } returns null
        every { slotValidationRegistry.validate(any(), any(), any()) } returns SlotValidationResult.valid()

        // Skill registry — return real weather skill for get_weather
        every { skillRegistry.get("get_weather") } returns weatherSkill

        // NZ truth seeding
        every { nzTruthSeedingService.isSeeding } returns MutableStateFlow(false)
        every { nzTruthSeedingService.seedIfNeeded() } just runs

        // Verbose logging
        coEvery { verboseLoggingPreferenceUseCase.loadAndApplyVerboseLoggingPreference() } just runs

        // Voice — disable spoken responses for text-only test
        every { voiceOutputPreferences.spokenResponsesEnabled } returns spokenResponsesEnabled
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(false)
        every { voiceOutputPreferences.maxSpokenSentences } returns flowOf(0)
        every { voiceInputController.events } returns emptyFlow()
        every { voiceOutputController.events } returns emptyFlow()
        coEvery { voiceOutputController.warmUp() } returns VoiceOutputResult.Spoken
    }

    @AfterEach
    open fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
    }

    protected fun createViewModel(
        router: QuickIntentRouter = realRouter,
        savedNames: com.kernel.ai.core.skills.natives.SavedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        conversationId: String = "conv-existing",
        savedState: SavedStateHandle = SavedStateHandle(mapOf("conversationId" to conversationId)),
    ): ChatViewModel = ChatViewModel(
        savedStateHandle = savedState,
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
        quickIntentRouter = router,
        intentRecoveryOrchestrator = intentRecoveryOrchestrator,
        intentContractRegistry = IntentContractRegistry(),
        savedNameCheck = savedNames,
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
        clockRepository = clockRepository,
        carryOnChat = carryOnChat,
    )
}
