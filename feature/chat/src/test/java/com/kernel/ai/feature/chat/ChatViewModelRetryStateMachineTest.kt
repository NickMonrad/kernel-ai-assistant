package com.kernel.ai.feature.chat

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import com.google.ai.edge.litertlm.ToolProvider
import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.core.inference.ContextWindowManager
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.inference.PersonaMode
import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.inference.download.ModelDownloadManager
import com.kernel.ai.core.model.availability.GatedModelStatusRepository
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.rag.RagRepository
import com.kernel.ai.core.memory.repository.ConversationRepository
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.ModelSettingsRepository
import com.kernel.ai.core.memory.repository.MealPlanSessionRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.memory.usecase.EpisodicDistillationUseCase
import com.kernel.ai.core.memory.usecase.VerboseLoggingPreferenceUseCase
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.LocalToolDiagnosticCapture
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.intent.IntentRecoveryOrchestrator
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.skills.slot.SlotValidationResult
import com.kernel.ai.core.skills.mealplan.MealPlannerCoordinator
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.inference.auth.HuggingFaceAuthRepository
import com.kernel.ai.core.memory.prefs.ChatPreferences
import com.kernel.ai.feature.chat.model.ChatMessage
import com.kernel.ai.feature.chat.model.ChatUiState
import dagger.Lazy
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkConstructor
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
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

/**
 * State-machine tests for ChatViewModel's generation retry behaviour with a real
 * [KernelAIToolSet]. Each scenario simulates LiteRT-LM calling tools during generation
 * by invoking the real tool set's methods inside the mocked generation flow.
 *
 * Scenarios A–J from the PR #1427 remediation specification.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelRetryStateMachineTest {

    private val dispatcher = StandardTestDispatcher()

    // Mocks for ChatViewModel dependencies (KernelAIToolSet is real)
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
    private val authRepository: HuggingFaceAuthRepository = mockk(relaxed = true)
    private val chatPreferences: ChatPreferences = mockk(relaxed = true)
    private val voiceInputPreferences: com.kernel.ai.core.voice.VoiceInputPreferences = mockk(relaxed = true)
    private val intentRecoveryOrchestrator: IntentRecoveryOrchestrator = mockk(relaxed = true)

    // Real tool set backed by the mock SkillRegistry
    private val realToolSet = KernelAIToolSet(object : Lazy<SkillRegistry> {
        override fun get(): SkillRegistry = skillRegistry
    })

    // Convenience — the string captured for addMessage verification
    private val savedContents = mutableListOf<String>()
    private val debugTraceIds = mutableListOf<String>()
    private val debugLogMessages = mutableListOf<String>()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        debugTraceIds.clear()
        debugLogMessages.clear()
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } answers {
            debugLogMessages += secondArg<String>()
            0
        }
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0

        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.isGenerating } returns MutableStateFlow(false)
        every { inferenceEngine.activeBackend } returns MutableStateFlow<BackendType?>(null)
        every { inferenceEngine.resolvedMaxTokens } returns MutableStateFlow(0)
        every { inferenceEngine.evictionEvents } returns emptyFlow()
        every { inferenceEngine.generateWithDebugTrace(any(), any()) } answers {
            debugTraceIds += secondArg<String>()
            inferenceEngine.generate(firstArg())
        }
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

        // wire up addMessage to capture saved contents
        coEvery { conversationRepository.addMessage(any(), eq("assistant"), capture(savedContents), any(), any()) } returnsMany
            listOf("assistant-msg-1", "assistant-msg-2", "assistant-msg-3")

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
        every { voiceOutputPreferences.spokenResponsesEnabled } returns MutableStateFlow(false)
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(false)
        every { voiceOutputPreferences.maxSpokenSentences } returns flowOf(0)
        every { nzTruthSeedingService.isSeeding } returns MutableStateFlow(false)
        every { nzTruthSeedingService.seedIfNeeded() } just runs
        coEvery { verboseLoggingPreferenceUseCase.loadAndApplyVerboseLoggingPreference() } just runs

        savedContents.clear()
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
        unmockkConstructor(ContextWindowManager::class)
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    /** Register [load_skill] in the mock [SkillRegistry]. */
    private fun setupLoadSkill(result: SkillResult = SkillResult.Success("instructions")) {
        val skill = mockk<Skill>()
        every { skill.name } returns "load_skill"
        every { skill.description } returns "instructions"
        coEvery { skill.execute(any()) } returns result
        every { skillRegistry.get("load_skill") } returns skill
    }

    /** Register [run_intent] in the mock [SkillRegistry]. */
    private fun setupRunIntent(result: SkillResult = SkillResult.DirectReply("Alarm set")) {
        val skill = mockk<Skill>()
        every { skill.name } returns "run_intent"
        coEvery { skill.execute(any()) } returns result
        every { skillRegistry.get("run_intent") } returns skill
    }

    private fun setupSearchMemory(result: SkillResult): Skill {
        val skill = mockk<Skill>()
        every { skill.name } returns "search_memory"
        coEvery { skill.execute(any()) } returns result
        every { skillRegistry.get("search_memory") } returns skill
        return skill
    }

    /**
     * Build a generation flow that first runs [chain] (invoking real tool methods)
     * then emits the given tokens and a Complete event.
     */
    private fun toolChainFlow(
        tokens: List<String> = emptyList(),
        thinkingTokens: List<String> = emptyList(),
        chain: suspend () -> Unit = {},
    ): Flow<GenerationResult> = flow {
        chain()
        thinkingTokens.forEach { emit(GenerationResult.Thinking(it)) }
        tokens.forEach { emit(GenerationResult.Token(it)) }
        emit(GenerationResult.Complete(durationMs = 0))
    }

    private fun createViewModel(): ChatViewModel = ChatViewModel(
        savedStateHandle = SavedStateHandle(),
        speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
        chatPreferences = chatPreferences,
        voiceInputPreferences = voiceInputPreferences,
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
        quickIntentRouter = quickIntentRouter,
        intentRecoveryOrchestrator = intentRecoveryOrchestrator,
        intentContractRegistry = IntentContractRegistry(),
        slotFillerManager = slotFillerManager,
        slotValidationRegistry = slotValidationRegistry,
        kernelAIToolSet = realToolSet,
        localToolDiagnosticCapture = LocalToolDiagnosticCapture(realToolSet),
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
    )

    // -----------------------------------------------------------------------
    // Scenario A — Same-attempt successful chain
    // -----------------------------------------------------------------------

    @Test
    fun `A same-attempt chain load_skill then run_intent with final text`() = runTest(dispatcher) {
        setupLoadSkill()
        setupRunIntent()

        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "set an alarm for 7 AM",
        )
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"

        coEvery { inferenceEngine.generate(any()) } returns toolChainFlow(
            tokens = listOf("Alarm set for 7 AM"),
            chain = {
                realToolSet.loadSkill("run_intent")
                realToolSet.runIntent("set_alarm", """{"hour":"7"}""")
            },
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("set an alarm for 7 AM")
        viewModel.sendMessage()
        advanceUntilIdle()

        // Exactly one generation attempt
        coVerify(exactly = 1) { inferenceEngine.generate(any()) }

        // Visible tool is run_intent, not load_skill
        assertEquals("run_intent", realToolSet.terminalToolName())
        // load_skill is in the turn sequence but not as terminal
        assertEquals("load_skill>run_intent", realToolSet.turnToolSequence())
        assertEquals("run_intent", realToolSet.terminalToolNameOrDefault())
        assertTrue(realToolSet.terminalToolSucceeded())

        // For a DirectReply the tool's result text is used, not model-generated tokens
        assertEquals("Alarm set", savedContents.last())
    }

    @Test
    fun `blank generation after successful DirectReply does not retry`() = runTest(dispatcher) {
        val systemInfoSkill = mockk<Skill>()
        every { systemInfoSkill.name } returns "get_system_info"
        coEvery { systemInfoSkill.execute(any()) } returns SkillResult.DirectReply("Device status")
        every { skillRegistry.get("get_system_info") } returns systemInfoSkill

        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "Tell me a fun fact about kiwi birds.",
        )
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"
        coEvery { inferenceEngine.generate(any()) } returns toolChainFlow(
            chain = { realToolSet.getSystemInfo() },
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("Tell me a fun fact about kiwi birds.")
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify(exactly = 1) { inferenceEngine.generate(any()) }
        assertEquals("get_system_info", realToolSet.terminalToolName())
        assertTrue(realToolSet.terminalToolWasDirectReply())
        assertEquals("Device status", savedContents.last())
    }

    // -----------------------------------------------------------------------
    // Scenario B — False confirmation followed by successful continuation
    // -----------------------------------------------------------------------

    @Test
    fun `B false confirmation after load_skill triggers continuation then run_intent succeeds`() = runTest(dispatcher) {
        setupLoadSkill()
        setupRunIntent()

        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "set an alarm for 7 AM",
        )
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"

        coEvery { inferenceEngine.generate(any()) } returnsMany listOf(
            toolChainFlow(
                tokens = listOf("The alarm has been set."),
                chain = { realToolSet.loadSkill("run_intent") },
            ),
            toolChainFlow(
                tokens = listOf("Alarm set for 7 AM"),
                chain = { realToolSet.runIntent("set_alarm", """{"hour":"7"}""") },
            ),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("set an alarm for 7 AM")
        viewModel.sendMessage()
        advanceUntilIdle()

        // Two generation attempts
        coVerify(exactly = 2) { inferenceEngine.generate(any()) }

        // First confirmation is NOT persisted — only the final response
        assertEquals("Alarm set", savedContents.last())

        // Final visible tool is run_intent
        assertEquals("run_intent", realToolSet.terminalToolName())
        assertTrue(realToolSet.terminalToolSucceeded())
        // Turn sequence includes both attempts
        assertEquals("load_skill>run_intent", realToolSet.turnToolSequence())
    }

    // -----------------------------------------------------------------------
    // Scenario C — Blank completion followed by successful continuation
    // -----------------------------------------------------------------------

    @Test
    fun `C blank after load_skill triggers targeted continuation then run_intent succeeds`() = runTest(dispatcher) {
        setupLoadSkill()
        setupRunIntent()

        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "set an alarm for 7 AM",
        )
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"

        coEvery { inferenceEngine.generate(any()) } returnsMany listOf(
            toolChainFlow(
                tokens = emptyList(), // blank
                chain = { realToolSet.loadSkill("run_intent") },
            ),
            toolChainFlow(
                tokens = listOf("Alarm set for 7 AM"),
                chain = { realToolSet.runIntent("set_alarm", """{"hour":"7"}""") },
            ),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("set an alarm for 7 AM")
        viewModel.sendMessage()
        advanceUntilIdle()

        // Two attempts — no generic blank retry third attempt
        coVerify(exactly = 2) { inferenceEngine.generate(any()) }

        // Incomplete-chain continuation was used — the generic blank guard is NOT what fired
        assertEquals("Alarm set", savedContents.last())
        assertEquals("run_intent", realToolSet.terminalToolName())
    }

    // -----------------------------------------------------------------------
    // Scenario D — Failed continuation with normal text
    // -----------------------------------------------------------------------

    @Test
    fun `D failed continuation after load_skill with normal text shows honest failure`() = runTest(dispatcher) {
        setupLoadSkill()

        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "set an alarm for 7 AM",
        )
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"

        val firstAttemptThinking = "FIRST_ATTEMPT_PRIVATE_THINKING"
        coEvery { inferenceEngine.generate(any()) } returnsMany listOf(
            toolChainFlow(
                tokens = listOf("I have the instructions ready."),
                chain = { realToolSet.loadSkill("run_intent") },
                thinkingTokens = listOf(firstAttemptThinking),
            ),
            toolChainFlow(
                tokens = listOf("Done."),
                chain = {}, // no executable tool
            ),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("set an alarm for 7 AM")
        realToolSet.beginLocalDiagnosticCapture()
        viewModel.sendMessage()
        advanceUntilIdle()
        val snapshot = realToolSet.finishLocalDiagnosticCapture()
        // Exactly two attempts
        coVerify(exactly = 2) { inferenceEngine.generate(any()) }
        assertEquals(
            listOf(
                "I have the instructions ready." to firstAttemptThinking,
                "Done." to "",
            ),
            snapshot.generationAttempts.map { it.fullContent to it.rawThinking },
        )

        // Honest failure — "Done." is NOT persisted
        val lastContent = savedContents.last()
        assertTrue(lastContent.contains("could not complete that action") ||
            lastContent.contains("wasn't able to complete that action"))

        // No load_skill chip — terminalToolName is null
        assertNull(realToolSet.terminalToolName())
        coVerify(exactly = 1) {
            conversationRepository.addMessage(any(), eq("assistant"), any(), eq(firstAttemptThinking), any())
        }
    }

    // -----------------------------------------------------------------------
    // Scenario E — Failed continuation with blank result
    // -----------------------------------------------------------------------

    @Test
    fun `E failed continuation after load_skill with blank shows honest failure`() = runTest(dispatcher) {
        setupLoadSkill()

        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "set an alarm for 7 AM",
        )
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"

        coEvery { inferenceEngine.generate(any()) } returnsMany listOf(
            toolChainFlow(
                tokens = listOf("I have the instructions ready."),
                chain = { realToolSet.loadSkill("run_intent") },
            ),
            toolChainFlow(
                tokens = emptyList(), // blank
                chain = {}, // no tool
            ),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("set an alarm for 7 AM")
        viewModel.sendMessage()
        advanceUntilIdle()

        // Exactly two attempts — no generic blank third attempt
        coVerify(exactly = 2) { inferenceEngine.generate(any()) }

        val lastContent = savedContents.last()
        assertTrue(lastContent.contains("wasn't able to complete that action"))
        assertNull(realToolSet.terminalToolName())
    }

    // -----------------------------------------------------------------------
    // Scenario F — Repeated load_skill
    // -----------------------------------------------------------------------

    @Test
    fun `F repeated load_skill without executable tool shows honest failure`() = runTest(dispatcher) {
        setupLoadSkill()

        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "set an alarm for 7 AM",
        )
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"

        coEvery { inferenceEngine.generate(any()) } returnsMany listOf(
            toolChainFlow(
                tokens = listOf("Let me look that up."),
                chain = { realToolSet.loadSkill("run_intent") },
            ),
            toolChainFlow(
                tokens = listOf("I have the instructions."),
                chain = { realToolSet.loadSkill("run_intent") },
            ),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("set an alarm for 7 AM")
        viewModel.sendMessage()
        advanceUntilIdle()

        // Exactly two attempts
        coVerify(exactly = 2) { inferenceEngine.generate(any()) }

        // Turn sequence is load_skill>load_skill
        assertEquals("load_skill>load_skill", realToolSet.turnToolSequence())

        // No terminal tool
        assertNull(realToolSet.terminalToolName())

        // Honest failure
        val lastContent = savedContents.last()
        assertTrue(lastContent.contains("wasn't able to complete that action"))
    }

    // -----------------------------------------------------------------------
    // Scenario G — Stale attempt state
    // -----------------------------------------------------------------------

    @Test
    fun `G stale attempt state does not make retry appear tool-backed`() = runTest(dispatcher) {
        setupLoadSkill()

        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "set an alarm for 7 AM",
        )
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"

        coEvery { inferenceEngine.generate(any()) } returnsMany listOf(
            toolChainFlow(
                tokens = listOf("Let me check the instructions."),
                chain = { realToolSet.loadSkill("run_intent") },
            ),
            toolChainFlow(
                tokens = listOf("I did the thing."),
                chain = {}, // no tool
            ),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("set an alarm for 7 AM")
        viewModel.sendMessage()
        advanceUntilIdle()

        // First attempt's load_skill must NOT make attempt 2 appear tool-backed.
        // terminalToolName is null because no executable tool was ever called.
        assertNull(realToolSet.terminalToolName())

        val lastContent = savedContents.last()
        assertTrue(lastContent.contains("wasn't able to complete that action"))
    }

    // -----------------------------------------------------------------------
    // Scenario H — Failed executable tool preserves failure
    // -----------------------------------------------------------------------

    @Test
    fun `H failed executable tool surface failure instead of model confirmation`() = runTest(dispatcher) {
        setupLoadSkill()
        setupRunIntent(result = SkillResult.Failure("run_intent", "Permission denied"))

        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "set an alarm for 7 AM",
        )
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"

        coEvery { inferenceEngine.generate(any()) } returns toolChainFlow(
            tokens = listOf("The alarm has been set."),
            chain = {
                realToolSet.loadSkill("run_intent")
                realToolSet.runIntent("set_alarm", """{"hour":"7"}""")
            },
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("set an alarm for 7 AM")
        viewModel.sendMessage()
        advanceUntilIdle()

        // No incomplete-chain retry — failed executable tool is still terminal
        coVerify(exactly = 1) { inferenceEngine.generate(any()) }

        // Terminal tool is run_intent
        assertEquals("run_intent", realToolSet.terminalToolName())
        assertFalse(realToolSet.terminalToolSucceeded())
        assertTrue(realToolSet.terminalToolFailed())

        // Persisted content must contain the failure, NOT "alarm has been set"
        val lastContent = savedContents.last()
        assertTrue(lastContent.contains("Permission denied"))
        assertFalse(lastContent.contains("alarm has been set"))
    }

    // -----------------------------------------------------------------------
    // Scenario I — Failed load_skill
    // -----------------------------------------------------------------------

    @Test
    fun `I failed load_skill shows honest failure without continuation prompt`() = runTest(dispatcher) {
        setupLoadSkill(result = SkillResult.Failure("load_skill", "Unknown skill"))

        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "set an alarm for 7 AM",
        )
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"

        coEvery { inferenceEngine.generate(any()) } returns toolChainFlow(
            tokens = listOf("Loading instructions..."),
            chain = { realToolSet.loadSkill("run_intent") },
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("set an alarm for 7 AM")
        viewModel.sendMessage()
        advanceUntilIdle()

        // No targeted continuation because load_skill failed
        coVerify(exactly = 1) { inferenceEngine.generate(any()) }

        // Honest failure
        val lastContent = savedContents.last()
        assertTrue(lastContent.contains("could not complete that action") ||
            lastContent.contains("wasn't able to complete that action"))

        // No load_skill shown as tool chip
        assertNull(realToolSet.terminalToolName())
    }

    // -----------------------------------------------------------------------
    // Scenario J — Existing behaviour preserved
    // -----------------------------------------------------------------------

    @Test
    fun `J1 direct run_intent success`() = runTest(dispatcher) {
        setupRunIntent()

        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "set an alarm for 7 AM",
        )
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"

        coEvery { inferenceEngine.generate(any()) } returns toolChainFlow(
            tokens = listOf("Alarm set"),
            chain = { realToolSet.runIntent("set_alarm", """{"hour":"7"}""") },
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("set an alarm for 7 AM")
        viewModel.sendMessage()
        advanceUntilIdle()

        // One attempt
        coVerify(exactly = 1) { inferenceEngine.generate(any()) }
        assertEquals("run_intent", realToolSet.terminalToolName())
        assertTrue(realToolSet.terminalToolSucceeded())
    }

    @Test
    fun `J2 direct run_intent failure`() = runTest(dispatcher) {
        setupRunIntent(result = SkillResult.Failure("run_intent", "Not available"))

        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "set an alarm for 7 AM",
        )
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"

        coEvery { inferenceEngine.generate(any()) } returns toolChainFlow(
            tokens = listOf("Setting alarm..."),
            chain = { realToolSet.runIntent("set_alarm", """{"hour":"7"}""") },
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("set an alarm for 7 AM")
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify(exactly = 1) { inferenceEngine.generate(any()) }
        assertEquals("run_intent", realToolSet.terminalToolName())
        assertFalse(realToolSet.terminalToolSucceeded())
        // Failure result surfaced
        assertTrue(savedContents.last().contains("Not available"))
    }

    @Test
    fun `J3 ordinary non-tool response`() = runTest(dispatcher) {
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "what is the weather",
        )

        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"
        coEvery { conversationRepository.addMessage(any(), eq("assistant"), capture(savedContents), any(), any()) } returns
            "assistant-msg-id"

        coEvery { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("I can help with that."),
            GenerationResult.Complete(durationMs = 0),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("what is the weather")
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify(exactly = 1) { inferenceEngine.generate(any()) }
        assertEquals("I can help with that.", savedContents.last())
        assertNull(realToolSet.terminalToolName())
    }

    @Test
    fun `J4 ordinary blank response retry`() = runTest(dispatcher) {
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "hello",
        )
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"

        // Override addMessage capture for this test: two assistant messages
        coEvery { conversationRepository.addMessage(any(), eq("assistant"), capture(savedContents), any(), any()) } returnsMany
            listOf("assistant-1", "assistant-2")

        coEvery { inferenceEngine.generate(any()) } returnsMany listOf(
            flowOf(GenerationResult.Complete(durationMs = 0)),      // blank
            flowOf(
                GenerationResult.Token("Hello! How can I help?"),
                GenerationResult.Complete(durationMs = 0),
            ),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("hello")
        viewModel.sendMessage()
        advanceUntilIdle()

        // Two attempts — generic blank guard
        coVerify(exactly = 2) { inferenceEngine.generate(any()) }
        assertTrue(savedContents.any { it.contains("Hello! How can I help?") })
    }

    @Test
    fun `blank retry on turn 2 replays turn 1 into the rebuilt conversation before generating`() = runTest(dispatcher) {
        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "list",
        )
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"
        coEvery { conversationRepository.addMessage(any(), eq("assistant"), capture(savedContents), any(), any()) } returnsMany
            listOf("assistant-1", "assistant-2", "assistant-3")
        coEvery { inferenceEngine.generateOnce(any(), any(), any()) } returns "Fruit list"

        // Ordered log of engine calls: generate attempts, system-prompt rebuilds, and resets.
        val events = mutableListOf<String>()
        var generations = 0
        coEvery { inferenceEngine.generate(any()) } answers {
            generations++
            events += "generate"
            when (generations) {
                1 -> flowOf(GenerationResult.Token("OK"), GenerationResult.Complete(durationMs = 0))
                2 -> flowOf(GenerationResult.Complete(durationMs = 0)) // turn 2 attempt 1: blank
                else -> flowOf(GenerationResult.Token("Plums."), GenerationResult.Complete(durationMs = 0))
            }
        }
        coEvery { inferenceEngine.updateSystemPrompt(any()) } answers {
            events += "system:${firstArg<String>()}"
            Unit
        }
        coEvery { inferenceEngine.resetConversation() } answers {
            events += "reset"
            Unit
        }

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged("Here is a list: apples, pears, plums. Reply with OK.")
        viewModel.sendMessage()
        advanceUntilIdle()

        viewModel.onInputChanged("Which item came third?")
        viewModel.sendMessage()
        advanceUntilIdle()

        val generateIndices = events.indices.filter { events[it] == "generate" }
        assertEquals(3, generateIndices.size)
        val retrySegment = events.subList(generateIndices[1] + 1, generateIndices[2])
        // The blank retry must not hand attempt 2 an empty conversation: turn 1 has to be
        // in the rebuilt system prompt before the retry generates.
        assertTrue(
            retrySegment.any { it.startsWith("system:") && it.contains("apples, pears, plums") },
            "retry segment should replay turn 1, was $retrySegment",
        )
        assertEquals("Plums.", savedContents.last())
    }

    @Test
    fun `K successful load_skill continues when generation flow ends without Complete`() = runTest(dispatcher) {
        setupLoadSkill()
        setupRunIntent()

        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "set an alarm for 7 AM",
        )
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"
        every { inferenceEngine.generate(any()) } returnsMany listOf(
            flow { realToolSet.loadSkill("run_intent") },
            toolChainFlow(
                tokens = listOf("Alarm set"),
                chain = { realToolSet.runIntent("set_alarm", """{"hour":"7"}""") },
            ),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()
        realToolSet.beginLocalDiagnosticCapture()

        viewModel.onInputChanged("set an alarm for 7 AM")
        viewModel.sendMessage()
        advanceUntilIdle()

        val snapshot = realToolSet.finishLocalDiagnosticCapture()
        coVerify(exactly = 2) { inferenceEngine.generate(any()) }
        assertEquals(listOf("load_skill", "run_intent"), snapshot.calls.map { it.name })
        assertEquals(listOf(true, true), snapshot.calls.map { it.deliveredToModel })
        assertEquals("run_intent", realToolSet.terminalToolName())
        assertEquals("Alarm set", savedContents.last())
    }

    @Test
    fun `L Status 9 after load_skill persists failure and captures terminal state`() = runTest(dispatcher) {
        setupLoadSkill()

        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "set an alarm for 7 AM",
        )
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"
        every { inferenceEngine.generate(any()) } returnsMany listOf(
            toolChainFlow(chain = { realToolSet.loadSkill("run_intent") }),
            flow { throw IllegalStateException("Status 9: Prefill input length exceeds available state entries") },
        )

        val viewModel = createViewModel()
        advanceUntilIdle()
        realToolSet.beginLocalDiagnosticCapture()

        viewModel.onInputChanged("set an alarm for 7 AM")
        viewModel.sendMessage()
        advanceUntilIdle()

        val budgetLogs = debugLogMessages.filter { it.startsWith("generation_context_budget ") }
        assertEquals(2, budgetLogs.size)
        assertEquals(2, debugTraceIds.size)
        assertEquals(
            debugTraceIds.toSet(),
            budgetLogs.map { it.substringAfter("generation_id=").substringBefore(' ') }.toSet(),
        )
        assertTrue(
            budgetLogs.all {
                it.contains("source=app_estimate") &&
                    it.contains("resolved_token_cap=") &&
                    it.contains("estimated_prior_fixed_tokens=") &&
                    it.contains("current_prompt_excluding_rag_tokens=") &&
                    it.contains("response_reserve_tokens=") &&
                    it.contains("max_tool_result_tokens=")
            },
        )
        assertFalse(budgetLogs.joinToString("\n").contains("set an alarm for 7 AM"))
        val snapshot = realToolSet.finishLocalDiagnosticCapture()
        coVerify(exactly = 2) { inferenceEngine.generate(any()) }
        assertTrue(savedContents.last().contains("wasn't able to complete that action"))
        assertTrue(viewModel.getConversationAsText().contains("wasn't able to complete that action"))
        assertEquals(listOf("load_skill"), snapshot.calls.map { it.name })
        assertEquals(true, snapshot.calls.single().deliveredToModel)
        assertNull(snapshot.terminalCall)
        assertEquals(2, snapshot.generationAttempts.size)
        assertNull(realToolSet.terminalToolName())
        verify {
            Log.d("KernelAI", "llm_tools_tool_sequence: attempt=none turn=load_skill terminal=none")
        }
    }

    @Test
    fun `L2 Status 9 during load_skill continuation persists one honest failure`() = runTest(dispatcher) {
        setupLoadSkill()

        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "set an alarm for 7 AM",
        )
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { inferenceEngine.generate(any()) } returnsMany listOf(
            flowOf(GenerationResult.Complete(durationMs = 0)), // blank-response retry
            flow {
                realToolSet.loadSkill("run_intent")
                throw IllegalStateException(
                    "Status 9: Prefill input length exceeds available state entries, remaining capacity: 802",
                )
            },
        )

        val viewModel = createViewModel()
        viewModel.uiState.launchIn(backgroundScope)
        advanceUntilIdle()
        realToolSet.beginLocalDiagnosticCapture()

        viewModel.onInputChanged("set an alarm for 7 AM")
        viewModel.sendMessage()
        advanceUntilIdle()

        val snapshot = realToolSet.finishLocalDiagnosticCapture()
        val honestFailure =
            "I wasn't able to complete that action — please try again, or try phrasing it differently."
        coVerify(exactly = 2) { inferenceEngine.generate(any()) }
        assertEquals(1, savedContents.count { it == honestFailure })
        assertTrue(viewModel.getConversationAsText().contains(honestFailure))
        assertFalse(viewModel.getConversationAsText().contains("Sorry, generation was cancelled."))
        assertEquals(listOf("load_skill"), snapshot.calls.map { it.name })
        assertEquals(true, snapshot.calls.single().deliveredToModel)
        assertNull(snapshot.terminalCall)
        val readyState = viewModel.uiState.value as ChatUiState.Ready
        assertFalse(readyState.isGenerating)
        assertFalse(readyState.isLoadingModel)
        val visibleAssistant = readyState.messages.last { it.role == ChatMessage.Role.ASSISTANT }
        assertEquals(honestFailure, visibleAssistant.content)
        assertFalse(visibleAssistant.isStreaming)
        assertNull(realToolSet.terminalToolName())
        verify {
            Log.d("KernelAI", "llm_tools_tool_sequence: attempt=load_skill turn=load_skill terminal=none")
        }
    }

    @Test
    fun `oversized load_skill failure resets and replays before the next user turn`() = runTest(dispatcher) {
        setupLoadSkill(SkillResult.Failure("load_skill", "x".repeat(20_000)))
        every { downloadManager.areRequiredModelsDownloaded() } returns true

        val lifecycleEvents = mutableListOf<String>()
        val replayedSystemPrompts = mutableListOf<String>()
        every { inferenceEngine.abortGenerationBeforeToolContinuation() } answers {
            lifecycleEvents += "reset"
        }
        coEvery { inferenceEngine.updateSystemPrompt(any()) } answers {
            lifecycleEvents += "replay"
            replayedSystemPrompts += firstArg<String>()
        }
        every { quickIntentRouter.route(any()) } answers {
            QuickIntentRouter.RouteResult.FallThrough(input = firstArg<String>())
        }
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"
        var returnedToolResult: Map<String, String>? = null
        every { inferenceEngine.generate(any()) } returnsMany listOf(
            flow {
                lifecycleEvents += "generate-1"
                returnedToolResult = realToolSet.loadSkill("run_intent")
            },
            flow {
                lifecycleEvents += "generate-2"
                emit(GenerationResult.Token("This is a fresh turn."))
                emit(GenerationResult.Complete(durationMs = 0))
            },
        )

        val viewModel = createViewModel()
        viewModel.uiState.launchIn(backgroundScope)
        advanceUntilIdle()
        realToolSet.beginLocalDiagnosticCapture()

        viewModel.onInputChanged("set an alarm for 7 AM")
        viewModel.sendMessage()
        advanceUntilIdle()

        val snapshot = realToolSet.finishLocalDiagnosticCapture()
        val honestFailure =
            "I wasn't able to complete that action — please try again, or try phrasing it differently."
        verify(exactly = 1) { inferenceEngine.abortGenerationBeforeToolContinuation() }
        verify(exactly = 0) { inferenceEngine.cancelGeneration() }
        assertTrue(requireNotNull(returnedToolResult).isEmpty())
        assertEquals(1, savedContents.count { it == honestFailure })
        assertEquals(emptyMap<String, String>(), snapshot.calls.single().toolResult)
        assertEquals(false, snapshot.calls.single().deliveredToModel)

        viewModel.onInputChanged("what is 2 + 2")
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify(exactly = 2) { inferenceEngine.generate(any()) }
        val afterAbortedGeneration = lifecycleEvents.drop(lifecycleEvents.indexOf("generate-1") + 1)
        assertEquals(listOf("reset", "replay", "generate-2"), afterAbortedGeneration)
        assertTrue(replayedSystemPrompts.last().contains("set an alarm for 7 AM"))
        assertTrue(replayedSystemPrompts.last().contains(honestFailure))
        assertEquals("This is a fresh turn.", savedContents.last())
        val readyState = viewModel.uiState.value as ChatUiState.Ready
        assertFalse(readyState.isGenerating)
        assertFalse(readyState.messages.last { it.role == ChatMessage.Role.ASSISTANT }.isStreaming)
    }

    @Test
    fun `DEBUG 4K native continuation excludes the unsent prompt from result budget`() = runTest(dispatcher) {
        setupLoadSkill(SkillResult.Success("run_intent instructions"))
        every { inferenceEngine.resolvedMaxTokens } returns MutableStateFlow(4_000)
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        mockkConstructor(ContextWindowManager::class)
        every { anyConstructed<ContextWindowManager>().estimateTokens(any()) } answers {
            val text = firstArg<String>()
            when {
                text.contains("Run the load_skill native continuation probe.") -> 1_495
                text.startsWith("You are Jandal") -> 2_400
                else -> (text.length / 4).coerceAtLeast(1)
            }
        }

        val savedUserMessages = mutableListOf<String>()
        var returnedToolResult: Map<String, String>? = null
        var debugProbeTraceId: String? = null
        coEvery {
            conversationRepository.addMessage(any(), eq("user"), capture(savedUserMessages), any(), any())
        } returns "user-msg-id"
        every { inferenceEngine.generateDebugLoadSkillNativeContinuationProbe(any()) } answers {
            debugProbeTraceId = firstArg()
            flow {
                returnedToolResult = realToolSet.loadSkill("run_intent")
                emit(GenerationResult.Token("Instructions loaded."))
                emit(GenerationResult.Complete(durationMs = 1L))
            }
        }

        val viewModel = createViewModel()
        viewModel.uiState.launchIn(backgroundScope)
        advanceUntilIdle()

        viewModel.onInputChanged("__orchtest:load_skill_native_continuation")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertEquals(mapOf("result" to "run_intent instructions"), returnedToolResult)
        assertFalse(realToolSet.loadSkillResultAbortedInCurrentAttempt())
        assertTrue(savedUserMessages.isEmpty(), "safe probe must not persist its synthetic command")
        val budgetLog = debugLogMessages.single { it.startsWith("generation_context_budget ") }
        assertTrue(debugProbeTraceId != null)
        assertTrue(budgetLog.contains("generation_id=$debugProbeTraceId"))
        assertTrue(budgetLog.contains("app_context_window=4000"))
        assertTrue(budgetLog.contains("estimated_prior_fixed_tokens=2400"))
        assertTrue(budgetLog.contains("current_prompt_excluding_rag_tokens=1495"))
        val budget = Regex("max_tool_result_tokens=(\\d+)")
            .find(budgetLog)?.groupValues?.get(1)?.toInt()
        assertEquals(576, budget)
        verify(exactly = 1) { inferenceEngine.generateDebugLoadSkillNativeContinuationProbe(any()) }
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `DEBUG zero budget abort persists honest failure and same VM followup replays before generation`() = runTest(dispatcher) {
        setupLoadSkill(SkillResult.Success("instructions"))

        val honestFailure =
            "I wasn't able to complete that action — please try again, or try phrasing it differently."
        val lifecycleEvents = mutableListOf<String>()
        val replayedSystemPrompts = mutableListOf<String>()
        val savedUserMessages = mutableListOf<String>()
        val savedUserConversationIds = mutableListOf<String>()
        every { quickIntentRouter.route(any()) } answers {
            QuickIntentRouter.RouteResult.FallThrough(input = firstArg<String>())
        }
        every { inferenceEngine.abortGenerationBeforeToolContinuation() } answers {
            lifecycleEvents += "tool_abort"
        }
        coEvery { inferenceEngine.updateSystemPrompt(any()) } answers {
            lifecycleEvents += "replay"
            replayedSystemPrompts += firstArg<String>()
        }
        coEvery {
            conversationRepository.addMessage(
                capture(savedUserConversationIds),
                eq("user"),
                capture(savedUserMessages),
                any(),
                any(),
            )
        } returns "user-msg-id"
        coEvery {
            conversationRepository.addMessage(any(), eq("assistant"), capture(savedContents), any(), any())
        } answers {
            if (thirdArg<String>() == honestFailure) lifecycleEvents += "failure_persisted"
            "assistant-msg-${savedContents.size}"
        }
        var returnedToolResult: Map<String, String>? = null
        var zeroBudgetAbortObserved = false
        var debugProbeTraceId: String? = null
        every { inferenceEngine.generateDebugLoadSkillAbortProbe(any()) } answers {
            debugProbeTraceId = firstArg()
            flow {
                lifecycleEvents += "synthetic_callback"
                returnedToolResult = realToolSet.loadSkill("run_intent")
                zeroBudgetAbortObserved = realToolSet.loadSkillResultAbortedInCurrentAttempt()
            }
        }
        every { inferenceEngine.generate(any()) } returns flow {
            lifecycleEvents += "normal_generate"
            emit(GenerationResult.Token("Shadows form when light is blocked."))
            emit(GenerationResult.Complete(durationMs = 1L))
        }

        val viewModel = createViewModel()
        viewModel.uiState.launchIn(backgroundScope)
        advanceUntilIdle()
        lifecycleEvents.clear()

        viewModel.onInputChanged("__orchtest:load_skill_abort_replay")
        viewModel.sendMessage()
        advanceUntilIdle()

        verify(exactly = 1) { inferenceEngine.generateDebugLoadSkillAbortProbe(any()) }
        verify(exactly = 1) { inferenceEngine.abortGenerationBeforeToolContinuation() }
        coVerify(exactly = 1) { inferenceEngine.generate(any()) }
        coVerify(exactly = 1) {
            conversationRepository.addMessage(
                any(),
                eq("assistant"),
                eq(honestFailure),
                any(),
                any(),
            )
        }
        assertEquals(emptyMap<String, String>(), returnedToolResult)
        assertTrue(zeroBudgetAbortObserved)
        assertEquals(1, savedContents.count { it == honestFailure })
        assertEquals(
            listOf("replay", "synthetic_callback", "tool_abort", "failure_persisted", "replay", "normal_generate"),
            lifecycleEvents,
        )
        assertEquals(
            listOf(
                "Run the load_skill abort replay probe.",
                "Explain why shadows form in one sentence.",
            ),
            savedUserMessages,
        )
        assertEquals(listOf("conv-new", "conv-new"), savedUserConversationIds)
        assertTrue(replayedSystemPrompts.last().contains("Run the load_skill abort replay probe."))
        assertTrue(replayedSystemPrompts.last().contains(honestFailure))
        assertEquals("Shadows form when light is blocked.", savedContents.last())
        val budgetLogs = debugLogMessages.filter { it.startsWith("generation_context_budget ") }
        assertEquals(2, budgetLogs.size)
        assertTrue(debugProbeTraceId != null)
        assertTrue(budgetLogs.first().contains("generation_id=$debugProbeTraceId"))
        assertTrue(budgetLogs.first().contains("max_tool_result_tokens=0"))
        val followUpBudget = Regex("max_tool_result_tokens=(\\d+)")
            .find(budgetLogs.last())?.groupValues?.get(1)?.toInt()
        assertTrue(requireNotNull(followUpBudget) > 0)
        assertFalse(budgetLogs.any { it.contains("Run the load_skill abort replay probe.") })
        verify { Log.i("KernelAI", "debug_load_skill_abort_probe=honest_failure_persisted") }
        verify { Log.i("KernelAI", "debug_load_skill_abort_probe=follow_up_injected same_conversation=true") }
        verify {
            Log.i(
                "KernelAI",
                "debug_load_skill_abort_probe=history_replayed probe=true honest_failure=true",
            )
        }
        verify { Log.i("KernelAI", "debug_load_skill_abort_probe=follow_up_generation sandbox=active") }
        verify { Log.i("KernelAI", "debug_load_skill_abort_probe=follow_up_flow_settled") }
        verify(exactly = 0) {
            quickIntentRouter.route("Explain why shadows form in one sentence.")
        }
        coVerify(exactly = 0) { ragRepository.indexMessage(any(), any(), any()) }
        coVerify(exactly = 0) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
    }

    @Test
    fun `M user cancellation after load_skill does not continue or persist failure`() = runTest(dispatcher) {
        setupLoadSkill()

        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "set an alarm for 7 AM",
        )
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"

        val viewModel = createViewModel()
        advanceUntilIdle()
        every { inferenceEngine.generate(any()) } returns flow {
            realToolSet.loadSkill("run_intent")
            viewModel.cancelGeneration()
        }

        viewModel.onInputChanged("set an alarm for 7 AM")
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify(exactly = 1) { inferenceEngine.generate(any()) }
        assertFalse(savedContents.any { it.contains("wasn't able to complete that action") })
        assertFalse(viewModel.getConversationAsText().contains("wasn't able to complete that action"))
        coVerify(exactly = 0) {
            conversationRepository.addMessage(any(), eq("assistant"), any(), any(), any())
        }
    }

    @Test
    fun `personal memory pre-route isolates prior history without resetting engine or enabling tools`() = runTest(dispatcher) {
        val searchMemory = setupSearchMemory(
            SkillResult.Success("Relevant filtered evidence:\nmy favourite coffee is a flat white"),
        )
        every { inferenceEngine.activeBackend } returns MutableStateFlow(BackendType.GPU)
        every { jandalPersona.nzTruths } returns emptyList()
        every {
            quickIntentRouter.route(any())
        } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }

        val replayedPrompts = mutableListOf<String>()
        coEvery { inferenceEngine.updateSystemPrompt(any()) } answers {
            replayedPrompts += firstArg<String>()
        }
        val generationPrompts = mutableListOf<String>()
        var generationCount = 0
        every { inferenceEngine.generate(capture(generationPrompts)) } answers {
            generationCount++
            if (generationCount == 1) {
                toolChainFlow(tokens = listOf("Earlier answer mentions Pineapple Lumps."))
            } else {
                toolChainFlow(tokens = listOf("Your favourite coffee is a flat white."))
            }
        }

        val viewModel = createViewModel()
        viewModel.setDebugForceGpuConversationResetEachTurn(true)
        advanceUntilIdle()
        viewModel.onInputChanged("Tell me about trains")
        viewModel.sendMessage()
        advanceUntilIdle()

        viewModel.onInputChanged("What's my favourite coffee?")
        viewModel.sendMessage()
        advanceUntilIdle()

        val recallPrompt = generationPrompts.last()
        assertTrue(recallPrompt.contains("Memory search is already complete"))
        assertTrue(recallPrompt.contains("Do not call any tools"))
        assertFalse(recallPrompt.contains("[Tool Use]"))
        assertFalse(recallPrompt.contains("Pineapple Lumps"))
        assertFalse(replayedPrompts.last().contains("Pineapple Lumps"))
        coVerify(exactly = 0) { inferenceEngine.resetConversation() }
        coVerify(exactly = 1) { searchMemory.execute(any()) }
    }

    @Test
    fun `current conversation recall ignores memory classifier guess and preserves full history`() = runTest(dispatcher) {
        val searchMemory = setupSearchMemory(SkillResult.DirectReply("No relevant memories found."))
        every { inferenceEngine.activeBackend } returns MutableStateFlow(BackendType.GPU)
        every { jandalPersona.nzTruths } returns emptyList()
        every { quickIntentRouter.route(any()) } answers {
            val input = firstArg<String>()
            if (input == "What did I say earlier?") {
                QuickIntentRouter.RouteResult.FallThrough(
                    input = input,
                    bestGuess = QuickIntentRouter.MatchedIntent(
                        intentName = "search_memory",
                        params = emptyMap(),
                        source = "classifier",
                    ),
                    bestConfidence = 0.9f,
                )
            } else {
                QuickIntentRouter.RouteResult.FallThrough(input = input)
            }
        }

        val replayedPrompts = mutableListOf<String>()
        coEvery { inferenceEngine.updateSystemPrompt(any()) } answers {
            replayedPrompts += firstArg<String>()
        }
        val generationPrompts = mutableListOf<String>()
        every { inferenceEngine.generate(capture(generationPrompts)) } returns toolChainFlow(
            tokens = listOf("You said the marker was HISTORY-RECALL-604."),
        )

        val viewModel = createViewModel()
        viewModel.setDebugForceGpuConversationResetEachTurn(true)
        advanceUntilIdle()
        viewModel.onInputChanged("Earlier marker: HISTORY-RECALL-604")
        viewModel.sendMessage()
        advanceUntilIdle()

        viewModel.onInputChanged("What did I say earlier?")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(replayedPrompts.last().contains(com.kernel.ai.core.inference.DEFAULT_SYSTEM_PROMPT))
        assertTrue(replayedPrompts.last().contains("HISTORY-RECALL-604"), replayedPrompts.last())
        assertTrue(generationPrompts.last().contains("do not call any tools"))
        assertFalse(generationPrompts.last().contains("[Tool Use]"))
        coVerify(exactly = 0) { searchMemory.execute(any()) }
        coVerify(exactly = 2) { ragRepository.getRelevantContext(any(), any(), any()) }
        verify(exactly = 0) { intentRecoveryOrchestrator.recover(any(), any(), any()) }
    }

    @Test
    fun `CPU personal recall restores full prompt and history before the next normal turn`() = runTest(dispatcher) {
        val searchMemory = setupSearchMemory(
            SkillResult.Success("Relevant filtered evidence:\nmy favourite coffee is a flat white"),
        )
        every { inferenceEngine.activeBackend } returns MutableStateFlow(BackendType.CPU)
        every { jandalPersona.nzTruths } returns emptyList()
        every {
            quickIntentRouter.route(any())
        } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }

        val replayedPrompts = mutableListOf<String>()
        coEvery { inferenceEngine.updateSystemPrompt(any()) } answers {
            replayedPrompts += firstArg<String>()
        }
        val generationPrompts = mutableListOf<String>()
        var generationCount = 0
        every { inferenceEngine.generate(capture(generationPrompts)) } answers {
            generationCount++
            val response = when (generationCount) {
                1 -> "Earlier turn answer."
                2 -> "Your favourite coffee is a flat white."
                else -> "Coffee pairs well with a biscuit."
            }
            toolChainFlow(tokens = listOf(response))
        }

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("Earlier turn marker: CPU-HISTORY-928")
        viewModel.sendMessage()
        advanceUntilIdle()

        viewModel.onInputChanged("What's my favourite coffee?")
        viewModel.sendMessage()
        advanceUntilIdle()

        viewModel.onInputChanged("And what should I have with it?")
        viewModel.sendMessage()
        advanceUntilIdle()

        val restoredPrompt = replayedPrompts.last()
        assertTrue(restoredPrompt.contains(com.kernel.ai.core.inference.DEFAULT_SYSTEM_PROMPT))
        assertTrue(restoredPrompt.contains("CPU-HISTORY-928"), restoredPrompt)
        assertTrue(restoredPrompt.contains("What's my favourite coffee?"), restoredPrompt)
        assertTrue(restoredPrompt.contains("Your favourite coffee is a flat white."), restoredPrompt)
        assertTrue(generationPrompts.last().contains("And what should I have with it?"))
        coVerify(exactly = 0) { inferenceEngine.resetConversation() }
        coVerify(exactly = 1) { searchMemory.execute(any()) }
    }

    @Test
    fun `prior-turn list referent resolves before a matched quick route`() = runTest(dispatcher) {
        val runIntent = mockk<Skill>()
        every { runIntent.name } returns "run_intent"
        val dispatchedCalls = mutableListOf<SkillCall>()
        coEvery { runIntent.execute(any()) } answers {
            dispatchedCalls += firstArg<SkillCall>()
            SkillResult.DirectReply("Added the items to your grocery list.")
        }
        every { skillRegistry.get("run_intent") } returns runIntent
        every { skillRegistry.buildNativeDeclarations() } returns "run_intent: list actions"
        every { jandalPersona.nzTruths } returns emptyList()
        every { quickIntentRouter.route(any()) } answers {
            val input = firstArg<String>()
            if (input.startsWith("Add them")) {
                QuickIntentRouter.RouteResult.RegexMatch(
                    QuickIntentRouter.MatchedIntent(
                        intentName = "add_to_list",
                        params = mapOf("item" to "them", "list_name" to "grocery list"),
                    ),
                )
            } else {
                QuickIntentRouter.RouteResult.FallThrough(input)
            }
        }
        every { inferenceEngine.generate(any()) } returns toolChainFlow(tokens = listOf("Noted."))

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("The items are apples and rice.")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("Add them to my grocery list.")
        viewModel.sendMessage()
        advanceUntilIdle()

        val arguments = dispatchedCalls.single().arguments
        assertEquals("bulk_add_to_list", arguments["intent_name"])
        assertEquals("""["apples","rice"]""", arguments["items"])
        assertEquals("grocery list", arguments["list_name"])
        assertTrue(viewModel.getConversationAsText().contains("Added the items to your grocery list."))
    }

    @Test
    fun `missing add to list item clarification is displayed in chat`() = runTest(dispatcher) {
        setupRunIntent(SkillResult.DirectReply("What would you like to add?"))

        every { quickIntentRouter.route(any()) } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "Add an item to my shopping list.",
        )
        coEvery { inferenceEngine.generate(any()) } returns toolChainFlow(
            tokens = listOf("Please specify an item."),
            chain = {
                realToolSet.runIntent(
                    "add_to_list",
                    """{"item":"an item","list_name":"shopping list"}""",
                )
            },
        )

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("Add an item to my shopping list.")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(viewModel.getConversationAsText().contains("What would you like to add?"))
    }

    @Test
    fun `unresolved favourite item asks instead of querying memory or dispatching a list add`() = runTest(dispatcher) {
        val searchMemory = setupSearchMemory(
            SkillResult.Success("Relevant filtered evidence: my favourite coffee is a flat white"),
        )
        val runIntent = mockk<Skill>()
        every { runIntent.name } returns "run_intent"
        every { skillRegistry.get("run_intent") } returns runIntent
        every { skillRegistry.buildNativeDeclarations() } returns "run_intent: list actions"
        every { jandalPersona.nzTruths } returns emptyList()
        every {
            quickIntentRouter.route(any())
        } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }

        val generationPrompts = mutableListOf<String>()
        every { inferenceEngine.generate(capture(generationPrompts)) } returns toolChainFlow(
            tokens = listOf("This response must not be used."),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("What's my favourite coffee and add it to my shopping list")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(generationPrompts.isEmpty())
        coVerify(exactly = 0) { searchMemory.execute(any()) }
        coVerify(exactly = 0) { runIntent.execute(any()) }
        assertTrue(viewModel.getConversationAsText().contains("Which item do you mean?"))
    }

    @Test
    fun `anaphoric action targeting calendar follows normal routing`() = runTest(dispatcher) {
        val runIntent = mockk<Skill>()
        every { runIntent.name } returns "run_intent"
        every { skillRegistry.get("run_intent") } returns runIntent
        every { jandalPersona.nzTruths } returns emptyList()
        every {
            quickIntentRouter.route(any())
        } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }

        val generationPrompts = mutableListOf<String>()
        every { inferenceEngine.generate(capture(generationPrompts)) } returns toolChainFlow(
            tokens = listOf("What calendar event should I add?"),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("Add it to my calendar.")
        viewModel.sendMessage()
        advanceUntilIdle()

        verify { quickIntentRouter.route("Add it to my calendar.") }
        assertTrue(generationPrompts.isNotEmpty())
        coVerify(exactly = 0) { runIntent.execute(any()) }
        assertTrue(viewModel.getConversationAsText().contains("What calendar event should I add?"))
    }

    @Test
    fun `non-personal remember questions use normal retrieval instead of memory pre-route`() = runTest(dispatcher) {
        val searchMemory = setupSearchMemory(SkillResult.DirectReply("No relevant memories found."))
        every { jandalPersona.nzTruths } returns emptyList()
        every {
            quickIntentRouter.route(any())
        } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }
        every { inferenceEngine.generate(any()) } returnsMany listOf(
            toolChainFlow(tokens = listOf("A pavlova is a meringue-based dessert.")),
            toolChainFlow(tokens = listOf("Waitangi Day marks the signing of Te Tiriti o Waitangi.")),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()
        listOf(
            "Do you remember what a pavlova is?",
            "What do you remember about Waitangi Day?",
        ).forEach { query ->
            viewModel.onInputChanged(query)
            viewModel.sendMessage()
            advanceUntilIdle()
        }

        assertEquals(
            listOf(
                "A pavlova is a meringue-based dessert.",
                "Waitangi Day marks the signing of Te Tiriti o Waitangi.",
            ),
            savedContents,
        )
        coVerify(exactly = 0) { searchMemory.execute(any()) }
        coVerify(exactly = 2) { ragRepository.getRelevantContext(any(), any(), any()) }
    }

    @Test
    fun `personal recall clears a classifier confirmation before later affirmation`() = runTest(dispatcher) {
        val searchMemory = setupSearchMemory(
            SkillResult.Success("Filtered evidence:\nmy favourite coffee is a flat white"),
        )
        val runIntent = mockk<Skill>()
        every { runIntent.name } returns "run_intent"
        coEvery { runIntent.execute(any()) } returns SkillResult.DirectReply("Flashlight toggled")
        every { skillRegistry.get("run_intent") } returns runIntent
        every { jandalPersona.nzTruths } returns emptyList()

        val uncertainIntent = QuickIntentRouter.MatchedIntent(
            intentName = "toggle_flashlight_on",
            params = emptyMap(),
            source = "classifier",
        )
        every { quickIntentRouter.route(any()) } answers {
            if (firstArg<String>() == "What do you remember about me?") {
                QuickIntentRouter.RouteResult.ClassifierMatch(
                    intent = uncertainIntent,
                    confidence = 0.7f,
                    needsConfirmation = true,
                )
            } else {
                QuickIntentRouter.RouteResult.FallThrough(input = firstArg())
            }
        }
        val generationPrompts = mutableListOf<String>()
        var generationCount = 0
        every { inferenceEngine.generate(capture(generationPrompts)) } answers {
            generationCount++
            toolChainFlow(
                tokens = listOf(if (generationCount == 1) "I remember the saved fact." else "Yes is understood."),
            )
        }

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("What do you remember about me?")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("yes")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(generationPrompts.first().contains("Memory search is already complete"))
        assertFalse(generationPrompts.first().contains("Offer to do it for you"))
        assertFalse(generationPrompts.first().contains("toggle_flashlight_on"))
        coVerify(exactly = 1) { searchMemory.execute(any()) }
        coVerify(exactly = 0) { runIntent.execute(any()) }
        assertEquals("Yes is understood.", savedContents.last())
    }

    private fun scriptedOk(text: String): List<GenerationResult> =
        listOf(GenerationResult.Token(text), GenerationResult.Complete(durationMs = 0))

    private fun scriptedBlank(): List<GenerationResult> = listOf(GenerationResult.Complete(durationMs = 0))

    private fun scriptedHarness(events: MutableList<String>, replies: List<List<GenerationResult>>) {
        var n = 0
        coEvery { inferenceEngine.generate(any()) } answers {
            val i = n++
            events += "generate:${firstArg<String>()}"
            flowOf(*replies[i].toTypedArray())
        }
        coEvery { inferenceEngine.updateSystemPrompt(any()) } answers {
            events += "system:${firstArg<String>()}"
            Unit
        }
        coEvery { inferenceEngine.resetConversation() } answers {
            events += "reset"
            Unit
        }
        every { quickIntentRouter.route(any()) } answers {
            QuickIntentRouter.RouteResult.FallThrough(input = firstArg())
        }
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"
        coEvery { conversationRepository.addMessage(any(), eq("assistant"), capture(savedContents), any(), any()) } returnsMany
            listOf("a1", "a2", "a3", "a4", "a5", "a6")
        coEvery { inferenceEngine.generateOnce(any(), any(), any()) } returns "Fruit list"
    }

    private fun generateIndices(events: List<String>) = events.indices.filter { events[it].startsWith("generate:") }

    @Test
    fun `blank retry on turn 2 rebuilds once with turn 1 and sends attempt 2 as bare text`() = runTest(dispatcher) {
        val events = mutableListOf<String>()
        scriptedHarness(events, listOf(scriptedOk("OK"), scriptedBlank(), scriptedOk("Plums.")))
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("Here is a list: apples, pears, plums. Reply with OK.")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("Which item came third?")
        viewModel.sendMessage()
        advanceUntilIdle()

        val g = generateIndices(events)
        assertEquals(3, g.size)
        val segment = events.subList(g[1] + 1, g[2])
        assertEquals(0, segment.count { it == "reset" }, "segment=$segment")
        val systems = segment.filter { it.startsWith("system:") }
        assertEquals(1, systems.size, "exactly one rebuild, was $segment")
        val sys = systems.single()
        assertEquals(1, Regex(Regex.escape("apples, pears, plums")).findAll(sys).count(), sys)
        assertFalse(sys.contains("Which item came third?"), "current turn must not be in history")
        assertEquals(1, Regex(Regex.escape("[Previous conversation context]")).findAll(sys).count())
        assertEquals("generate:Which item came third?", events[g[2]])
        assertEquals("Plums.", savedContents.last())
        assertFalse(savedContents.any { it.isBlank() }, "blank attempt must not be persisted: $savedContents")
    }

    @Test
    fun `blank retry on a tool-query turn does not leave the next turn on a MINIMAL history-less prompt`() = runTest(dispatcher) {
        coEvery { conversationRepository.getConversation(any()) } answers {
            ConversationEntity(id = firstArg(), title = "Existing title", createdAt = 1L, updatedAt = 1L)
        }
        val events = mutableListOf<String>()
        scriptedHarness(
            events,
            listOf(scriptedOk("OK"), scriptedBlank(), scriptedOk("Plums are a fruit."), scriptedOk("Plums.")),
        )
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("Here is a list: apples, pears, plums. Reply with OK.")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("Look up the third item for me")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("And which came last?")
        viewModel.sendMessage()
        advanceUntilIdle()

        val g = generateIndices(events)
        assertEquals(4, g.size, "events=$events")
        val lastSystemBeforeTurn3 = events.subList(0, g[3]).last { it.startsWith("system:") }
        assertTrue(
            lastSystemBeforeTurn3.contains("apples, pears, plums"),
            "turn 3 runs on a prompt without turn 1: ${lastSystemBeforeTurn3.take(300)}",
        )
    }

    @Test
    fun `a second blank still schedules a rebuild before the next turn`() = runTest(dispatcher) {
        val events = mutableListOf<String>()
        scriptedHarness(events, listOf(scriptedOk("OK"), scriptedBlank(), scriptedBlank(), scriptedOk("Plums.")))
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("Here is a list: apples, pears, plums. Reply with OK.")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("Which item came third?")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("And which came last?")
        viewModel.sendMessage()
        advanceUntilIdle()

        val g = generateIndices(events)
        assertEquals(4, g.size, "events=$events")
        val beforeTurn3 = events.subList(g[2] + 1, g[3])
        assertTrue(
            beforeTurn3.any { it.startsWith("system:") || it == "reset" },
            "turn 3 reuses the session that produced two blanks: $beforeTurn3",
        )
    }

    @Test
    fun `blank first-pass test hook is DEBUG-only`() {
        val command = "__orchtest:blank_first_pass:Which item came third?"
        assertTrue(isBlankFirstPassTestCommand(command, isDebugBuild = true))
        assertFalse(isBlankFirstPassTestCommand(command, isDebugBuild = false))
        assertFalse(isBlankFirstPassTestCommand("Which item came third?", isDebugBuild = true))
    }

    @Test
    fun `blank first-pass hook runs the real blank guard and replays turn 1 into attempt 2`() = runTest(dispatcher) {
        val events = mutableListOf<String>()
        scriptedHarness(events, listOf(scriptedOk("OK"), scriptedOk("Plums are third."), scriptedOk("Plums.")))
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("Here is a list: apples, pears, plums. Reply with OK.")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("__orchtest:blank_first_pass:Which item came third?")
        viewModel.sendMessage()
        advanceUntilIdle()

        val g = generateIndices(events)
        assertEquals(3, g.size, "events=$events")
        val segment = events.subList(g[1] + 1, g[2])
        val sys = segment.single { it.startsWith("system:") }
        assertTrue(sys.contains("apples, pears, plums"), sys.take(300))
        assertEquals("generate:Which item came third?", events[g[2]])
        assertEquals("Plums.", savedContents.last())
        coVerify(exactly = 0) {
            conversationRepository.addMessage(any(), eq("user"), match { it.contains("__orchtest") }, any(), any())
        }
    }

    @Test
    fun `blank retry on a tool-routed follow-up rebuilds with the turn history`() = runTest(dispatcher) {
        val events = mutableListOf<String>()
        scriptedHarness(events, listOf(scriptedOk("OK"), scriptedBlank(), scriptedOk("Plums.")))
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("Here is a list: apples, pears, plums. Reply with OK.")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("Look up the third item for me")
        viewModel.sendMessage()
        advanceUntilIdle()

        val g = generateIndices(events)
        assertEquals(3, g.size, "events=$events")
        val sys = events.subList(g[1] + 1, g[2]).single { it.startsWith("system:") }
        assertTrue(sys.contains("[Previous conversation context]"), "rebuild dropped history: ${sys.take(300)}")
        assertTrue(sys.contains("apples, pears, plums"), "rebuild dropped turn 1: ${sys.take(300)}")
        assertEquals("Plums.", savedContents.last())
    }

    @Test
    fun `history replay after two blanks on a tool-routed follow-up keeps the turn history`() = runTest(dispatcher) {
        val events = mutableListOf<String>()
        scriptedHarness(events, listOf(scriptedOk("OK"), scriptedBlank(), scriptedBlank(), scriptedOk("Plums.")))
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("Here is a list: apples, pears, plums. Reply with OK.")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("Look up the third item for me")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("Look up the last item for me")
        viewModel.sendMessage()
        advanceUntilIdle()

        val g = generateIndices(events)
        assertEquals(4, g.size, "events=$events")
        val sys = events.subList(g[2] + 1, g[3]).last { it.startsWith("system:") }
        assertTrue(sys.contains("[Previous conversation context]"), "replay dropped history: ${sys.take(300)}")
        assertTrue(sys.contains("apples, pears, plums"), "replay dropped turn 1: ${sys.take(300)}")
    }


    // ---- PR #2405 review scratch tests (not part of the PR) ----
    private fun reviewOk(text: String): List<GenerationResult> =
        listOf(GenerationResult.Token(text), GenerationResult.Complete(durationMs = 0))
    private fun reviewBlank(): List<GenerationResult> = listOf(GenerationResult.Complete(durationMs = 0))

    private fun reviewHarness(events: MutableList<String>, replies: List<List<GenerationResult>>) {
        var n = 0
        coEvery { inferenceEngine.generate(any()) } answers {
            val i = n++
            events += "generate:${firstArg<String>()}"
            flowOf(*replies[i].toTypedArray())
        }
        coEvery { inferenceEngine.updateSystemPrompt(any()) } answers {
            events += "system:${firstArg<String>()}"
            Unit
        }
        coEvery { inferenceEngine.resetConversation() } answers {
            events += "reset"
            Unit
        }
        every { quickIntentRouter.route(any()) } answers {
            QuickIntentRouter.RouteResult.FallThrough(input = firstArg())
        }
        coEvery { conversationRepository.addMessage(any(), eq("user"), any(), any(), any()) } returns "user-msg-id"
        coEvery { conversationRepository.addMessage(any(), eq("assistant"), capture(savedContents), any(), any()) } returnsMany
            listOf("a1", "a2", "a3", "a4", "a5", "a6")
        coEvery { inferenceEngine.generateOnce(any(), any(), any()) } returns "Fruit list"
    }

    private fun generateIdx(events: List<String>) = events.indices.filter { events[it].startsWith("generate:") }

    @Test
    fun `REVIEW R2 blank retry on a first-turn tool query restores FULL history for the next turn`() = runTest(dispatcher) {
        // Tool-routed turn 1 has no history, so its retry rebuild falls back to MINIMAL. The next turn must rebuild
        // with FULL and turn 1 in history; without the restore it continues the MINIMAL live KV (H1).
        coEvery { conversationRepository.getConversation(any()) } answers {
            ConversationEntity(id = firstArg(), title = "Existing title", createdAt = 1L, updatedAt = 1L)
        }
        val events = mutableListOf<String>()
        reviewHarness(events, listOf(reviewBlank(), reviewOk("Plums are a fruit."), reviewOk("Plums.")))
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("Look up the third item for me") // looksLikeToolQuery: "look up"
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("And which came last?")
        viewModel.sendMessage()
        advanceUntilIdle()

        val g = generateIdx(events)
        assertEquals(3, g.size, "events=$events")
        val beforeTurn2 = events.subList(g[1] + 1, g[2])
        assertTrue(
            beforeTurn2.any { it.startsWith("system:") && it.contains("[Previous conversation context]") },
            "turn 2 has no rebuild with history: $beforeTurn2",
        )
    }

    @Test
    fun `REVIEW R3 a second blank still schedules a rebuild before the next turn`() = runTest(dispatcher) {
        val events = mutableListOf<String>()
        reviewHarness(events, listOf(reviewOk("OK"), reviewBlank(), reviewBlank(), reviewOk("Plums.")))
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("Here is a list: apples, pears, plums. Reply with OK.")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("Which item came third?")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("And which came last?")
        viewModel.sendMessage()
        advanceUntilIdle()

        val g = generateIdx(events)
        assertEquals(4, g.size, "events=$events")
        val beforeTurn3 = events.subList(g[2] + 1, g[3])
        assertTrue(
            beforeTurn3.any { it.startsWith("system:") || it == "reset" },
            "turn 3 reuses the session that produced two blanks: $beforeTurn3",
        )
    }
}
