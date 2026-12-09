package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.core.inference.ContextWindowManager
import com.kernel.ai.core.inference.MINIMAL_SYSTEM_PROMPT
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.hardware.recommendedMaxTokensFor
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.inference.PersonaMode
import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.inference.download.ModelDownloadManager
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.google.ai.edge.litertlm.InternalJsonTool
import com.google.ai.edge.litertlm.tool
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.rag.RagRepository
import com.kernel.ai.core.memory.repository.ConversationRepository
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.ModelSettingsRepository
import com.kernel.ai.core.memory.repository.MealPlanSessionRepository
import com.kernel.ai.core.skills.mealplan.MealPlannerCoordinator
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.memory.usecase.EpisodicDistillationUseCase
import com.kernel.ai.core.memory.usecase.VerboseLoggingPreferenceUseCase
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.RunIntentSkill
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.intent.IntentRecoveryOrchestrator
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.inference.auth.HuggingFaceAuthRepository
import com.kernel.ai.core.memory.prefs.ChatPreferences
import com.kernel.ai.core.model.availability.GatedModelStatusRepository
import org.json.JSONObject
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelToolUsePromptTest {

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
    private val kernelAIToolSet: KernelAIToolSet = mockk(relaxed = true)
    private val toolProvider: com.google.ai.edge.litertlm.ToolProvider = mockk(relaxed = true)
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

    @BeforeEach
    fun setUp() {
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
        every { inferenceEngine.generateWithDebugTrace(any(), any()) } answers {
            inferenceEngine.generate(firstArg())
        }
        every { inferenceEngine.generate(any()) } returns flowOf(GenerationResult.Complete(durationMs = 1L))
        coEvery { inferenceEngine.updateSystemPrompt(any()) } just runs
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
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any()) } returnsMany listOf("user-msg", "assistant-msg")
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
        every { skillRegistry.buildNativeDeclarations() } answers {
            "  - run_intent: Perform a native Android device action.\n" +
            "  - save_memory: Saves an important fact or preference.\n" +
            "  - get_system_info: Returns current device info.\n" +
            "  - query_wikipedia: Look up a topic on Wikipedia."
        }
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
    }

    private fun createViewModel(): ChatViewModel {
        return ChatViewModel(
            savedStateHandle = androidx.lifecycle.SavedStateHandle(),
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
        )
    }

    @Test
    fun `buildToolUsePrompt contains action priority rule`() {
        val p = createViewModel().buildToolUsePrompt()
        assertTrue(p.contains("Device actions and list/note requests MUST use run_intent"), "Missing action rule\n$p")
    }

    @Test
    fun `buildToolUsePrompt contains calendar scheduling rule`() {
        val p = createViewModel().buildToolUsePrompt()
        assertTrue(p.contains("Use run_intent(create_calendar_event)"), "Missing calendar rule\n$p")
        assertTrue(p.contains("reserve") || p.contains("block") || p.contains("schedule"), "Missing reservation language\n$p")
    }

    @Test
    fun `buildToolUsePrompt says date time words alone not calendar`() {
        val p = createViewModel().buildToolUsePrompt()
        assertTrue(p.contains("Date/time words alone") || p.contains("do NOT make a request a calendar action"),
            "Missing date/time narrowing\n$p")
    }

    @Test
    fun `buildToolUsePrompt distinguishes memory keep from calendar keep`() {
        val p = createViewModel().buildToolUsePrompt()
        assertTrue(p.contains("keep Friday free") && p.contains("RESERVE TIME"), "Missing keep distinction\n$p")
    }

    @Test
    fun `buildToolUsePrompt contains memory vs action distinction`() {
        val p = createViewModel().buildToolUsePrompt()
        assertTrue(p.contains("personal facts") && p.contains("save_memory") && p.contains("run_intent"), "Missing mem/action distinction\n$p")
    }

    @Test
    fun `buildToolUsePrompt requires filtered memory recall evidence`() {
        val p = createViewModel().buildToolUsePrompt().lowercase()
        assertTrue(
            p.contains("what do you remember about me") &&
                p.contains("must call search_memory before answering") &&
                p.contains("only that tool's filtered results") &&
                p.contains("concise list"),
            "Missing grounded personal memory recall routing\n$p",
        )
    }

    @Test
    fun `buildToolUsePrompt says do not use info tools for actions`() {
        val p = createViewModel().buildToolUsePrompt()
        assertTrue(p.contains("get_system_info") && p.contains("query_wikipedia"), "Missing info tool exclusion\n$p")
    }

    @Test
    fun `buildToolUsePrompt honors explicit skill discovery requests`() {
        val p = createViewModel().buildToolUsePrompt()
        val normalizedPrompt = p.lowercase()
        assertTrue(
            normalizedPrompt.contains("explicitly asks for skill instructions") &&
                normalizedPrompt.contains("load_skill as the first tool call") &&
                normalizedPrompt.contains("wait for success before any action tool") &&
                normalizedPrompt.contains("do not reload the same skill during this request"),
            "Missing one-time explicit load_skill discovery path\n$p"
        )
    }

    @Test
    fun `buildToolUsePrompt routes list and note contents away from memory search`() {
        val p = createViewModel().buildToolUsePrompt()
        assertTrue(p.contains("read/change a user list or note") && p.contains("do NOT use search_memory"),
            "Missing list/note action routing\n$p")
    }

    @Test
    fun `calendar rule says reservation blocking booking scheduling time creates event`() {
        val p = createViewModel().buildToolUsePrompt()
        assertTrue(p.contains("reserve") || p.contains("block") || p.contains("book") || p.contains("schedule"),
            "Calendar rule must mention reserving/blocking/booking/scheduling time\n$p")
    }

    @Test
    fun `calendar rule says date time words alone do not make calendar action`() {
        val p = createViewModel().buildToolUsePrompt()
        assertTrue(p.contains("Date/time words alone") || p.contains("do NOT make a request a calendar action"),
            "Calendar rule must clarify date/time words alone are not sufficient\n$p")
    }

    @Test
    fun `calendar rule says alarms timers reminders retain their intents`() {
        val p = createViewModel().buildToolUsePrompt()
        val hasAlarmsTimers = p.contains("Alarms") && p.contains("timers") && p.contains("reminders")
        val hasRetain = p.contains("retain their existing intents") || p.contains("retain their existing")
        assertTrue(hasAlarmsTimers && hasRetain,
            "Calendar rule must clarify alarms/timers/reminders retain their intents\n$p")
    }

    // #1961: E-2B (MID_RANGE) LiteRT rejected a ~3.4k-token tool-path prefill at 3072.
    // Estimate = fixed tool-path text + serialized native tool declarations from the real
    // KernelAIToolSet provider + RESPONSE_RESERVE, using the app's 3 chars/token estimator.
    // The sum is ~5.1k tokens, so this fails at 3072 and 4000 and passes at the detector value.
    @Test
    fun `tool-path prompt with native declarations and reply reserve fits MID_RANGE window`() {
        val fixedToolPath = MINIMAL_SYSTEM_PROMPT +
            createViewModel().buildToolUsePrompt() +
            toolTurnInstruction(isFirstReply = true).orEmpty()
        val required = ContextWindowManager().estimateTokens(fixedToolPath + nativeToolDeclarations()) +
            ContextWindowManager.RESPONSE_RESERVE
        val window = recommendedMaxTokensFor(HardwareTier.MID_RANGE, KernelModel.GEMMA_4_E2B)
        assertTrue(required <= window,
            "Tool-path prompt + declarations + reserve needs $required tokens, MID_RANGE window is $window\n")
    }

    // #1961 reason for 7000: a load_skill("run_intent") result must still fit after the tool-path prompt.
    // Compact run_intent instructions are the smallest result LoadSkillSkill returns. Their JSON envelope,
    // added to the same prefill and reply reserve, needs more than 5.5k tokens here. A window below that
    // withholds every load_skill result ("Insufficient context").
    @Test
    fun `tool-path prompt plus compact run_intent load_skill envelope fits MID_RANGE window`() {
        val fixedToolPath = MINIMAL_SYSTEM_PROMPT +
            createViewModel().buildToolUsePrompt() +
            toolTurnInstruction(isFirstReply = true).orEmpty()
        val compactRunIntent = RunIntentSkill(mockk(relaxed = true)).compactInstructions
        val loadSkillEnvelope = JSONObject(mapOf("result" to compactRunIntent)).toString()
        val estimator = ContextWindowManager()
        val required = estimator.estimateTokens(fixedToolPath + nativeToolDeclarations()) +
            ContextWindowManager.RESPONSE_RESERVE +
            estimator.estimateTokens(loadSkillEnvelope)
        val window = recommendedMaxTokensFor(HardwareTier.MID_RANGE, KernelModel.GEMMA_4_E2B)
        assertTrue(required <= window,
            "Tool-path prompt + declarations + reserve + compact run_intent envelope needs $required tokens, " +
                "MID_RANGE window is $window\n")
    }

    private fun nativeToolDeclarations(): String {
        val provider = tool(KernelAIToolSet(dagger.Lazy { mockk<SkillRegistry>(relaxed = true) }))
        val provideTools = provider.javaClass.methods.single { it.name.startsWith("provideTools") }
        @Suppress("UNCHECKED_CAST")
        val tools = provideTools.invoke(provider) as Map<String, InternalJsonTool>
        return tools.toSortedMap().values.joinToString("\n") { it.getToolDescription().toString() }
    }
}
