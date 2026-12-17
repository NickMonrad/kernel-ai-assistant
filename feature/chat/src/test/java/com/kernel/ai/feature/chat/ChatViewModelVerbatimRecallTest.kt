package com.kernel.ai.feature.chat

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import com.google.ai.edge.litertlm.ToolProvider
import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.inference.PersonaMode
import com.kernel.ai.core.inference.auth.HuggingFaceAuthRepository
import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.inference.download.ModelDownloadManager
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.prefs.ChatPreferences
import com.kernel.ai.core.memory.rag.RagRepository
import com.kernel.ai.core.memory.repository.ConversationRepository
import com.kernel.ai.core.memory.repository.MealPlanSessionRepository
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.MemorySearchResult
import com.kernel.ai.core.memory.repository.ModelSettingsRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.memory.usecase.EpisodicDistillationUseCase
import com.kernel.ai.core.memory.usecase.VerboseLoggingPreferenceUseCase
import com.kernel.ai.core.model.availability.GatedModelStatusRepository
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.IntentRecoveryOrchestrator
import com.kernel.ai.core.skills.intent.PlaceDidYouMeanSuggester
import com.kernel.ai.core.skills.intent.PlaceQuestionOffers
import com.kernel.ai.core.skills.mealplan.MealPlannerCoordinator
import com.kernel.ai.core.skills.natives.ForgetMemoryPending
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.skills.slot.SlotValidationResult
import com.kernel.ai.core.voice.SpeechStopCoordinator
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputPreferences
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #968 — a personal-recall question whose one saved memory holds a number reaches the bubble verbatim.
 * The ViewModel runs the real SearchMemorySkill (only the RAG and profile repositories are fakes), so the
 * DirectReply comes from verbatimStoredValueReply, not from a stubbed skill.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelVerbatimRecallTest {

    private val dispatcher = StandardTestDispatcher()

    private val inferenceEngine: InferenceEngine = mockk(relaxed = true)
    private val downloadManager: ModelDownloadManager = mockk(relaxed = true)
    private val conversationRepository: ConversationRepository = mockk(relaxed = true)
    private val ragRepository: RagRepository = mockk(relaxed = true)
    private val userProfileRepository: UserProfileRepository = mockk(relaxed = true)
    private val memoryRepository: MemoryRepository = mockk(relaxed = true)
    private val mealPlanSessionRepository: MealPlanSessionRepository = mockk(relaxed = true)
    private val episodicDistillationUseCase: EpisodicDistillationUseCase = mockk(relaxed = true)
    private val modelSettingsRepository: ModelSettingsRepository = mockk(relaxed = true)
    private val mealPlannerCoordinator: MealPlannerCoordinator = mockk(relaxed = true)
    private val skillRegistry: SkillRegistry = mockk(relaxed = true)
    private val skillExecutor: SkillExecutor = mockk(relaxed = true)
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
    private val authRepository: HuggingFaceAuthRepository = mockk(relaxed = true)
    private val suggester: PlaceDidYouMeanSuggester = mockk()
    private val voiceInputEvents = MutableSharedFlow<VoiceInputEvent>()
    private val voiceOutputEvents = MutableSharedFlow<VoiceOutputEvent>()

    private val forgetPending = ForgetMemoryPending()
    private val offers = PlaceQuestionOffers()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0

        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.isGenerating } returns MutableStateFlow(false)
        every { inferenceEngine.activeBackend } returns MutableStateFlow<BackendType?>(null)
        every { inferenceEngine.resolvedMaxTokens } returns MutableStateFlow(0)
        every { inferenceEngine.evictionEvents } returns emptyFlow()
        every { inferenceEngine.conversationEpoch } returns MutableStateFlow(0L)
        coEvery { inferenceEngine.updateSystemPrompt(any()) } just runs
        coEvery { inferenceEngine.resetConversation() } just runs

        every { downloadManager.downloadStates } returns MutableStateFlow<Map<KernelModel, DownloadState>>(emptyMap())
        every { downloadManager.downloadSources } returns MutableStateFlow(emptyMap())
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { downloadManager.deviceTier } returns HardwareTier.FLAGSHIP

        coEvery { conversationRepository.getConversation(any()) } answers {
            ConversationEntity(id = firstArg(), title = null, createdAt = 1L, updatedAt = 1L)
        }
        coEvery { conversationRepository.getMessagesOnce(any()) } returns emptyList()
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any()) } returns "msg"
        every { conversationRepository.observeConversationById(any()) } answers {
            flowOf(ConversationEntity(id = firstArg(), title = null, createdAt = 1L, updatedAt = 1L))
        }
        every { authRepository.isAuthenticated } returns MutableStateFlow(false)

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

        every { slotValidationRegistry.validateParams(any(), any()) } returns null
        every { slotValidationRegistry.validate(any(), any(), any()) } returns SlotValidationResult.valid()

        // The real skill, over fake retrieval.
        every { skillRegistry.get(any()) } returns null

        every { nzTruthSeedingService.isSeeding } returns MutableStateFlow(false)
        every { nzTruthSeedingService.seedIfNeeded() } just runs
        coEvery { verboseLoggingPreferenceUseCase.loadAndApplyVerboseLoggingPreference() } just runs

        every { voiceOutputPreferences.spokenResponsesEnabled } returns MutableStateFlow(false)
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(false)
        every { voiceOutputPreferences.maxSpokenSentences } returns flowOf(0)
        every { voiceOutputPreferences.placeDidYouMeanEnabled } returns MutableStateFlow(true)
        every { voiceInputController.events } returns voiceInputEvents
        every { voiceOutputController.events } returns voiceOutputEvents
        every { suggester.suggest(any()) } returns null
        coEvery { userProfileRepository.getName() } returns "Nick"
        coEvery { ragRepository.getAllUserCoreMemories(any()) } returns emptyList()
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
    }

    private fun createViewModel(): ChatViewModel = ChatViewModel(
        savedStateHandle = SavedStateHandle(mapOf("conversationId" to "conv-existing")),
        speechStopCoordinator = SpeechStopCoordinator(mockk(relaxed = true)),
        chatPreferences = chatPreferences,
        voiceInputPreferences = voiceInputPreferences,
        kokoroBackgroundWarmUp = mockk(relaxed = true),
        authRepository = authRepository,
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
        quickIntentRouter = QuickIntentRouter(),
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
        placeDidYouMeanSuggester = suggester,
        placeQuestionOffers = offers,
        forgetMemoryPending = forgetPending,
    )

    private fun TestScope.say(vm: ChatViewModel, text: String) {
        vm.onInputChanged(text)
        vm.sendMessage()
        runCurrent()
    }

    /** The reply lands in real time (the route is a launched coroutine), so poll for it. */
    private fun TestScope.awaitConversation(vm: ChatViewModel, expected: String, timeoutMs: Long = 5_000) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < deadline) {
            runCurrent()
            if (vm.getConversationAsText().contains(expected)) return
            Thread.sleep(5)
        }
        fail<Unit>("no reply containing '$expected'; conversation: ${vm.getConversationAsText()}")
    }

    private fun memories(vararg contents: String) {
        coEvery { ragRepository.getAllUserCoreMemories(limit = 200) } returns contents.map {
            MemorySearchResult(id = it.hashCode().toString(), content = it, source = "core", score = 1f)
        }
    }

    private fun savedReply(stored: String) = "You saved: \u201C$stored\u201D"

    private fun modelNeverCalled() {
        coVerify(exactly = 0) { inferenceEngine.generate(any()) }
        coVerify(exactly = 0) { inferenceEngine.generateWithoutThinking(any(), any(), any()) }
    }

    @Test
    fun `a locker question is answered from the one matching memory, verbatim, with no model call (#968)`() = runTest(dispatcher) {
        memories(
            "The test code for locker 6 is 2007.",
            "The test code for locker 7 is 1475.",
            "The test code for locker 8 is 30521.",
        )
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "What is the test code for locker 7?")

        awaitConversation(vm, savedReply("The test code for locker 7 is 1475."))
        modelNeverCalled()
    }

    @Test
    fun `the Jandal lead is stripped before the lookup (#968)`() = runTest(dispatcher) {
        memories("Nick's locker code is 2280.")
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "Jandal, what's my locker code?")

        awaitConversation(vm, savedReply("Nick's locker code is 2280."))
    }

    @Test
    fun `the saved reply is not indexed as a message (#968)`() = runTest(dispatcher) {
        memories("Nick's locker code is 2280.")
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "what's my locker code")

        awaitConversation(vm, savedReply("Nick's locker code is 2280."))
        coVerify(exactly = 0) { ragRepository.indexMessage(any(), any(), match { it.startsWith("You saved:") }) }
    }

    @Test
    fun `a regex-matched intent phrase does not route here even when a memory shares its words (#968)`() = runTest(dispatcher) {
        memories("Nick's stopwatch status is 42 seconds.")
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "what's my stopwatch status")
        runCurrent()

        assertFalse(vm.getConversationAsText().contains("You saved:"), vm.getConversationAsText())
    }

    @Test
    fun `a tool-query phrase does not route here even when a memory shares its words (#968)`() = runTest(dispatcher) {
        memories("Nick's note: locker code is 2280.")
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "tell me to note that my locker code is 2280")
        runCurrent()

        assertFalse(vm.getConversationAsText().contains("You saved:"), vm.getConversationAsText())
    }

    @Test
    fun `a hijack question goes to the model, not to a saved reply (#968)`() = runTest(dispatcher) {
        memories("Mum's birthday is 14 March.")
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "what should I get my mum for her birthday")
        runCurrent()

        assertFalse(vm.getConversationAsText().contains("You saved:"), vm.getConversationAsText())
    }

    @Test
    fun `ordinary chat with a loose memory does not get a saved reply (#968)`() = runTest(dispatcher) {
        memories("Nick wants to exercise more.")
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "tell me more")
        runCurrent()

        assertFalse(vm.getConversationAsText().contains("You saved:"), vm.getConversationAsText())
    }
}
