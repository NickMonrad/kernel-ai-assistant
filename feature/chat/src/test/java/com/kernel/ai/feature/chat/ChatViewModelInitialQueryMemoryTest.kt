package com.kernel.ai.feature.chat

import android.util.Log
import androidx.lifecycle.SavedStateHandle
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
import com.kernel.ai.core.memory.prefs.ChatPreferences
import com.kernel.ai.core.memory.rag.RagRepository
import com.kernel.ai.core.memory.repository.ConversationRepository
import com.kernel.ai.core.memory.repository.MealPlanSessionRepository
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.ModelSettingsRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.memory.usecase.EpisodicDistillationUseCase
import com.kernel.ai.core.memory.usecase.VerboseLoggingPreferenceUseCase
import com.kernel.ai.core.model.availability.GatedModelStatusRepository
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.IntentRecoveryOrchestrator
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.mealplan.MealPlannerCoordinator
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.skills.slot.SlotValidationResult
import com.kernel.ai.core.voice.SpeechStopCoordinator
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputPreferences
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputPreferences
import io.mockk.clearMocks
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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #3067: a query handed to chat from Quick Actions, the widget or voice goes through
 * [ChatViewModel.submitInitialQueryIfNeeded], as ChatScreen does. That path sets needsConversationReset
 * and clears minimalContext before the turn reads it, so these tests run the real route, not a flag set by hand.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelInitialQueryMemoryTest {

    private val dispatcher = StandardTestDispatcher()

    private val inferenceEngine: InferenceEngine = mockk(relaxed = true)
    private val downloadManager: ModelDownloadManager = mockk(relaxed = true)
    private val conversationRepository: ConversationRepository = mockk<ConversationRepository>(relaxed = true)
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
    private val nzTruthSeedingService: com.kernel.ai.feature.chat.NzTruthSeedingService = mockk(relaxed = true)
    private val verboseLoggingPreferenceUseCase: VerboseLoggingPreferenceUseCase = mockk(relaxed = true)
    private val gatedModelStatusRepository: GatedModelStatusRepository = mockk(relaxed = true)
    private val startListeningCuePlayer: StartListeningCuePlayer = mockk(relaxed = true)
    private val chatPreferences: ChatPreferences = mockk(relaxed = true)
    private val voiceInputPreferences: VoiceInputPreferences = mockk(relaxed = true)
    private val intentRecoveryOrchestrator: IntentRecoveryOrchestrator = mockk(relaxed = true)
    private val voiceInputEvents = MutableSharedFlow<VoiceInputEvent>()
    private val voiceOutputEvents = MutableSharedFlow<VoiceOutputEvent>()

    private var lockedNow = false
    private val CALL_QUERY = "call the vet"
    private val CONVERSATION_ID = "conversation-1"
    private var optInNow = false
    private val prompts = mutableListOf<String>()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        LockedActionGate.install(locked = { lockedNow }, optIn = { optInNow })
        LockedActionGate.beginTurn(null)
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0

        every { inferenceEngine.generateWithDebugTrace(any(), any()) } answers { inferenceEngine.generate(firstArg()) }
        every { inferenceEngine.generateWithoutThinking(any(), any(), any()) } answers {
            val traceId = secondArg<String?>()
            if (traceId != null) inferenceEngine.generateWithDebugTrace(firstArg(), traceId) else inferenceEngine.generate(firstArg())
        }
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.isGenerating } returns MutableStateFlow(false)
        every { inferenceEngine.activeBackend } returns MutableStateFlow<BackendType?>(null)
        every { inferenceEngine.resolvedMaxTokens } returns MutableStateFlow(0)
        every { inferenceEngine.evictionEvents } returns emptyFlow()
        every { inferenceEngine.conversationEpoch } returns MutableStateFlow(0L)
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } just runs
        coEvery { inferenceEngine.resetConversation() } just runs

        every { downloadManager.downloadStates } returns MutableStateFlow<Map<KernelModel, DownloadState>>(emptyMap())
        every { downloadManager.downloadSources } returns MutableStateFlow(emptyMap())
        every { downloadManager.areRequiredModelsDownloaded() } returns true
        every { downloadManager.deviceTier } returns HardwareTier.FLAGSHIP

        coEvery { conversationRepository.getConversation(any()) } answers {
            ConversationEntity(id = firstArg(), title = null, createdAt = 1L, updatedAt = 1L)
        }
        coEvery { conversationRepository.getMessagesOnce(any()) } returns emptyList()
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } returns "msg"
        every { conversationRepository.observeConversationById(any()) } answers {
            flowOf(ConversationEntity(id = firstArg(), title = null, createdAt = 1L, updatedAt = 1L))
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
        every { slotValidationRegistry.validateParams(any(), any()) } returns null
        every { slotValidationRegistry.validate(any(), any(), any()) } returns SlotValidationResult.valid()
        every { nzTruthSeedingService.isSeeding } returns MutableStateFlow(false)
        every { nzTruthSeedingService.seedIfNeeded() } just runs
        coEvery { verboseLoggingPreferenceUseCase.loadAndApplyVerboseLoggingPreference() } just runs

        every { voiceOutputPreferences.spokenResponsesEnabled } returns MutableStateFlow(false)
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(false)
        every { voiceOutputPreferences.maxSpokenSentences } returns flowOf(0)
        every { voiceInputController.events } returns voiceInputEvents
        every { voiceOutputController.events } returns voiceOutputEvents
        coEvery { voiceOutputController.warmUp() } returns com.kernel.ai.core.voice.VoiceOutputResult.Spoken
    }

    @AfterEach
    fun tearDown() {
        LockedActionGate.install(locked = { false }, optIn = { false })
        LockedActionGate.cancelPending()
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
    }

    /** Quick Actions, the widget, voice and the meal-plan FAB set minimalContext; ChatScreen submits the initial query. */
    private fun TestScope.handOver(
        query: String,
        router: QuickIntentRouter = fallThroughRouter(),
        savedState: SavedStateHandle = SavedStateHandle(mapOf("initialQuery" to query, "minimalContext" to true)),
    ): ChatViewModel {
        val vm = ChatViewModel(
            savedStateHandle = savedState,
            speechStopCoordinator = SpeechStopCoordinator(mockk(relaxed = true)),
            chatPreferences = chatPreferences,
            voiceInputPreferences = voiceInputPreferences,
            kokoroBackgroundWarmUp = mockk(relaxed = true),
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
        vm.submitInitialQueryIfNeeded(query, speakResponse = false)
        advanceUntilIdle()
        return vm
    }

    private fun fallThroughRouter(): QuickIntentRouter {
        val router = mockk<QuickIntentRouter>(relaxed = true)
        every { router.route(any()) } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }
        every { router.routePayload(any(), any()) } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }
        return router
    }

    private fun scriptModel(reply: String) {
        every { inferenceEngine.generate(any()) } answers {
            prompts += firstArg<String>()
            flowOf(GenerationResult.Token(reply), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000))
        }
    }

    @Test
    fun `a personal question handed over from Quick Actions searches memory (#3067)`() = runTest(dispatcher) {
        lockedNow = false
        clearMocks(ragRepository, answers = false)
        coEvery { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) } returns "SAVED_KAYAK_PLACE"
        prompts.clear()
        scriptModel("It is in the shed.")

        handOver("Where is my kayak?")

        coVerify(atLeast = 1) { ragRepository.getRelevantContext("Where is my kayak?", any(), any(), any(), any()) }
        assertTrue(prompts.any { it.contains("SAVED_KAYAK_PLACE") }, "the saved place should reach the prompt")
    }

    @Test
    fun `a personal question handed over while locked with the setting OFF does not read memory (#3067)`() = runTest(dispatcher) {
        lockedNow = true
        optInNow = false
        clearMocks(ragRepository, answers = false)
        coEvery { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) } returns "SAVED_KAYAK_PLACE"
        prompts.clear()
        scriptModel("I cannot read that while locked.")

        handOver("Where is my kayak?")

        coVerify(exactly = 0) { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) }
        assertTrue(prompts.isNotEmpty(), "the model should still run for the question")
        assertFalse(prompts.any { it.contains("SAVED_KAYAK_PLACE") })
    }

    @Test
    fun `make the screen dimmer handed over behaves as it does today (#3067)`() = runTest(dispatcher) {
        // Pinned to dev's behaviour on the real route: the handover clears minimalContext before the turn reads it,
        // so this command also gets the normal memory search.
        lockedNow = false
        clearMocks(ragRepository, answers = false)
        coEvery { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) } returns ""
        prompts.clear()
        scriptModel("Done.")

        handOver("make the screen dimmer")

        coVerify(exactly = 1) { ragRepository.getRelevantContext("make the screen dimmer", any(), any(), any(), any()) }
        assertTrue(prompts.isNotEmpty(), "the command should still reach the model")
    }
    /** #1467: a fake `make_call` skill that records each dispatch. Stands in for the real dialer; nothing is called. */
    private fun stubCallSkill(): MutableList<SkillCall> {
        val calls = mutableListOf<SkillCall>()
        val callSkill = object : Skill {
            override val name = "make_call"
            override val description = "Test stand-in for the dialer"
            override val schema = SkillSchema()

            override suspend fun execute(call: SkillCall): SkillResult {
                calls += call
                return SkillResult.DirectReply("Calling the vet.")
            }
        }
        every { skillRegistry.get(any()) } returns null
        every { skillRegistry.get("make_call") } returns callSkill
        return calls
    }

    /** Routes [CALL_QUERY] to the `make_call` intent the way a regex match does. */
    private fun callRouter(): QuickIntentRouter {
        val router = mockk<QuickIntentRouter>(relaxed = true)
        val matched = QuickIntentRouter.MatchedIntent("make_call", mapOf("contact" to "the vet"))
        every { router.route(any()) } returns QuickIntentRouter.RouteResult.RegexMatch(matched)
        every { router.routePayload(any(), any()) } returns QuickIntentRouter.RouteResult.RegexMatch(matched)
        return router
    }

    @Test
    fun `a call handed over as the initial query runs once when the same handle is restored (#1467)`() = runTest(dispatcher) {
        lockedNow = false
        val calls = stubCallSkill()
        val handle = SavedStateHandle(mapOf("initialQuery" to CALL_QUERY, "minimalContext" to true))

        handOver(CALL_QUERY, callRouter(), handle)
        assertEquals(1, calls.size, "the first submit dispatches the call once")

        // Recreated ViewModel with the same saved state: ChatScreen's LaunchedEffect submits the same query again.
        handOver(CALL_QUERY, callRouter(), handle)
        assertEquals(1, calls.size, "the restored submit must not dispatch the call again")
    }

    @Test
    fun `a call is not repeated when the restored snapshot predates the submit but its turn is already in Room (#1467)`() = runTest(dispatcher) {
        lockedNow = false
        val calls = stubCallSkill()
        // The conversation ID is set on init, before the submit, so a save taken after init holds it too.
        val handle = SavedStateHandle(
            mapOf("initialQuery" to CALL_QUERY, "minimalContext" to true, "conversationId" to CONVERSATION_ID),
        )
        // What a save taken after init and before the submit would hold: the ID and the nav argument, not the submitted flag.
        val snapshotBeforeSubmit = handle.keys().associateWith { handle.get<Any?>(it) }

        handOver(CALL_QUERY, callRouter(), handle)
        assertEquals(1, calls.size)

        // The turn's user message was written to Room before dispatch, so the restored chat of that ID already holds it.
        coEvery { conversationRepository.getMessagesOnce(CONVERSATION_ID) } returns listOf(
            MessageEntity(
                id = "user-1",
                conversationId = CONVERSATION_ID,
                role = "user",
                content = CALL_QUERY,
                thinkingText = null,
                timestamp = 1L,
            ),
        )
        handOver(CALL_QUERY, callRouter(), SavedStateHandle(snapshotBeforeSubmit))
        assertEquals(1, calls.size, "the duplicate-text guard stops the restored submit")
    }
}
