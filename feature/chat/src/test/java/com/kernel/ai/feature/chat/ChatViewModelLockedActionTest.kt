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
import com.kernel.ai.core.skills.natives.ForgetMemoryCandidate
import com.kernel.ai.core.skills.natives.ForgetMemoryMatcher
import com.kernel.ai.core.skills.natives.ForgetMemoryPending
import com.kernel.ai.core.skills.natives.ForgetMemoryReplies
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.intent.LockedActionPolicy
import com.kernel.ai.core.skills.intent.LockedActionReplies
import com.kernel.ai.core.memory.profile.UserProfileYaml
import com.kernel.ai.core.skills.intent.IntentRecoveryOrchestrator
import com.kernel.ai.core.skills.intent.PlaceDidYouMeanSuggester
import com.kernel.ai.core.skills.intent.PlaceQuestionOffers
import com.kernel.ai.core.skills.intent.PlaceSuggestion
import com.kernel.ai.core.skills.intent.lookupMissQuestion
import com.kernel.ai.core.skills.mealplan.MealPlannerCoordinator
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.skills.slot.SlotValidationResult
import com.kernel.ai.core.voice.NO_SPEECH_WINDOW_EXHAUSTED
import com.kernel.ai.core.voice.SILENCE_MESSAGE_NO_SPEECH
import com.kernel.ai.core.voice.SpeechStopCoordinator
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceNotice
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceSpeakRequest
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.slot
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import com.kernel.ai.core.inference.BackgroundStartRefusedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #2673 wiring in ChatViewModel, while locked with the setting OFF and ON: a HIGH question and its yes/no, the personal
 * context, the stored-value route, and a refused call ending the turn with the gate's own text.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelLockedActionTest {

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
    private val suggester: PlaceDidYouMeanSuggester = mockk()
    private val voiceInputEvents = MutableSharedFlow<VoiceInputEvent>()
    private val voiceOutputEvents = MutableSharedFlow<VoiceOutputEvent>()
    private val placeDidYouMeanOn = MutableStateFlow(true)

    private val navigateRuns = mutableListOf<SkillCall>()
    private val navigateSkill = object : Skill {
        override val name = "navigate_to"
        override val description = "Navigate"
        override val schema = SkillSchema()

        override suspend fun execute(call: SkillCall): SkillResult {
            navigateRuns += call
            return SkillResult.DirectReply("Navigating.")
        }
    }

    private val offers = PlaceQuestionOffers()

    private var clockMs = 1_000L
    private val forgetPending = ForgetMemoryPending().apply { nowMs = { clockMs } }
    private var memories = listOf(
        ForgetMemoryCandidate("core-1", "Nick is allergic to peanuts and tree nuts", isCore = true),
        ForgetMemoryCandidate("core-2", "Nick prefers tea over coffee", isCore = true),
    )
    private val intentCalls = mutableListOf<Map<String, String>>()
    private val deletedIds = mutableListOf<String>()

    /** Mirrors NativeIntentHandler's forget decisions, using the production matcher, hold and selection. */
    private val runIntentSkill = object : Skill {
        override val name = "run_intent"
        override val description = "Run intent"
        override val schema = SkillSchema()

        override suspend fun execute(call: SkillCall): SkillResult {
            intentCalls += call.arguments
            return when (call.arguments["intent_name"]) {
                "forget_memory" -> {
                    val matches = ForgetMemoryMatcher.matches(call.arguments["query"].orEmpty(), memories)
                    forgetPending.offer(matches)
                    SkillResult.DirectReply(if (matches.isEmpty()) ForgetMemoryReplies.NO_MATCH else ForgetMemoryReplies.question(matches))
                }
                "confirm_forget_memory" -> {
                    val ids = call.arguments[ForgetMemoryPending.PARAM_IDS].orEmpty().split(",").filter { it.isNotEmpty() }
                    when (val hold = forgetPending.peek(ids)) {
                        ForgetMemoryPending.Hold.Expired -> SkillResult.DirectReply(ForgetMemoryReplies.EXPIRED)
                        ForgetMemoryPending.Hold.None -> SkillResult.DirectReply(ForgetMemoryReplies.NOTHING_PENDING)
                        is ForgetMemoryPending.Hold.Held -> {
                            val chosen = ForgetMemoryMatcher.selection(hold.candidates, call.arguments[ForgetMemoryPending.PARAM_CHOICE])
                            if (chosen == null) {
                                SkillResult.DirectReply(ForgetMemoryReplies.question(hold.candidates))
                            } else {
                                forgetPending.clear()
                                deletedIds += chosen.map { it.id }
                                SkillResult.DirectReply(ForgetMemoryReplies.forgotten(chosen))
                            }
                        }
                    }
                }
                else -> SkillResult.DirectReply("ok")
            }
        }
    }

    private var lockedNow = true
    private var optInNow = false

    @BeforeEach
    fun setUpLock() {
        lockedNow = true
        optInNow = false
        LockedActionGate.install(locked = { lockedNow }, optIn = { optInNow })
        LockedActionGate.beginTurn(null)
    }

    @BeforeEach
    fun setUp() {
        // Thinking-off sends (#2419) share the scripted generate() queue.
        every { inferenceEngine.generateWithoutThinking(any(), any(), any()) } answers {
            val traceId = secondArg<String?>()
            if (traceId != null) inferenceEngine.generateWithDebugTrace(firstArg(), traceId) else inferenceEngine.generate(firstArg())
        }
        Dispatchers.setMain(dispatcher)
        navigateRuns.clear()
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
        every { inferenceEngine.generateWithDebugTrace(any(), any()) } answers {
            inferenceEngine.generate(firstArg())
        }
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

        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                "navigate_to" -> navigateSkill
                else -> null
            }
        }

        every { nzTruthSeedingService.isSeeding } returns MutableStateFlow(false)
        every { nzTruthSeedingService.seedIfNeeded() } just runs
        coEvery { verboseLoggingPreferenceUseCase.loadAndApplyVerboseLoggingPreference() } just runs

        every { voiceOutputPreferences.spokenResponsesEnabled } returns MutableStateFlow(false)
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(false)
        every { voiceOutputPreferences.maxSpokenSentences } returns flowOf(0)
        every { voiceOutputPreferences.placeDidYouMeanEnabled } returns placeDidYouMeanOn
        every { voiceInputController.events } returns voiceInputEvents
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        every { voiceOutputController.events } returns voiceOutputEvents
        coEvery { voiceOutputController.warmUp() } returns VoiceOutputResult.Spoken
        // #2241: a re-prompt reports its own start and stop, so the mic reopens only after it has played.
        coEvery { voiceOutputController.speak(any()) } coAnswers {
            val text = firstArg<VoiceSpeakRequest>().text
            if (text.startsWith("Sorry, I didn't catch that.")) {
                voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(text))
                voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
            }
            VoiceOutputResult.Spoken
        }

        // Only "Porirwa" is a near miss; everything else gets no question.
        every { suggester.suggest(any()) } returns null
        every { suggester.suggest("Porirwa") } returns PlaceSuggestion("Porirua", 0..6)
    }

    @AfterEach
    fun tearDown() {
        LockedActionGate.install(locked = { false }, optIn = { false })
        LockedActionGate.clock = { System.currentTimeMillis() }
        LockedActionGate.cancelPending()
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
    }

    private fun createViewModel(
        conversationId: String = "conv-existing",
        router: QuickIntentRouter = QuickIntentRouter(),
    ): ChatViewModel = ChatViewModel(
        savedStateHandle = SavedStateHandle(mapOf("conversationId" to conversationId)),
        speechStopCoordinator = SpeechStopCoordinator(mockk(relaxed = true)),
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

    /** Sends [text] and lets the ViewModel's coroutine run to its next suspension (no virtual time). */
    private fun TestScope.send(vm: ChatViewModel, text: String) {
        vm.onInputChanged(text)
        vm.sendMessage()
        runCurrent()
    }

    private val prompts = mutableListOf<String>()

    private val HELD_QUESTION = "Remove the important date gate test day? Say yes to remove it."

    private fun scriptModel(reply: String) {
        every { inferenceEngine.generate(any()) } answers {
            prompts += firstArg<String>()
            flowOf(GenerationResult.Token(reply), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000))
        }
    }

    /** A router that asks to confirm [intent] when the user says exactly [phrase]; everything else falls through. */
    private fun confirmingRouter(phrase: String, intent: String): QuickIntentRouter {
        val router = mockk<QuickIntentRouter>(relaxed = true)
        every { router.route(any()) } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }
        every { router.routePayload(any(), any()) } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }
        every { router.route(phrase) } returns QuickIntentRouter.RouteResult.ClassifierMatch(
            intent = QuickIntentRouter.MatchedIntent(intent, emptyMap(), "classifier"),
            confidence = 0.6f,
            needsConfirmation = true,
        )
        return router
    }

    @Test
    fun `locked with the setting ON, a spoken yes runs a held confirmation (N10)`() = runTest(dispatcher) {
        optInNow = true
        intentCalls.clear()
        scriptModel("Want me to turn the torch on?")
        val vm = createViewModel(router = confirmingRouter("turn the torch on", "toggle_flashlight_on"))
        advanceUntilIdle()

        send(vm, "turn the torch on")
        advanceUntilIdle()
        assertTrue(intentCalls.none { it["intent_name"] == "toggle_flashlight_on" })
        send(vm, "yes")
        advanceUntilIdle()

        assertTrue(intentCalls.any { it["intent_name"] == "toggle_flashlight_on" })
    }

    @Test
    fun `locked with the setting ON, a sure does not run a held confirmation and drops it (N10)`() = runTest(dispatcher) {
        optInNow = true
        intentCalls.clear()
        scriptModel("Want me to turn the torch on?")
        val vm = createViewModel(router = confirmingRouter("turn the torch on", "toggle_flashlight_on"))
        advanceUntilIdle()

        send(vm, "turn the torch on")
        advanceUntilIdle()
        send(vm, "sure")
        advanceUntilIdle()
        send(vm, "yes")
        advanceUntilIdle()

        assertTrue(intentCalls.none { it["intent_name"] == "toggle_flashlight_on" })
    }

    @Test
    fun `locked with the setting ON, a no to a held confirmation ends the turn with the cancel text (N6)`() = runTest(dispatcher) {
        optInNow = true
        intentCalls.clear()
        prompts.clear()
        scriptModel("Want me to turn the torch on?")
        val vm = createViewModel(router = confirmingRouter("turn the torch on", "toggle_flashlight_on"))
        advanceUntilIdle()
        send(vm, "turn the torch on")
        advanceUntilIdle()
        val modelCallsBeforeNo = prompts.size

        send(vm, "no")
        advanceUntilIdle()

        assertTrue(vm.getConversationAsText().contains(LockedActionReplies.CANCELLED), vm.getConversationAsText())
        assertEquals(modelCallsBeforeNo, prompts.size, "a no must not reach the model")
        assertTrue(intentCalls.none { it["intent_name"] == "toggle_flashlight_on" })
    }

    @Test
    fun `locked with the setting OFF, a held question with a blank model reply still shows the gate text (N3)`() = runTest(dispatcher) {
        optInNow = false
        every { inferenceEngine.generate(any()) } answers {
            LockedActionGate.check(SkillCall("remove_important_date", mapOf("label" to "gate test day"), route = IntentRoute.LLM_TOOL))
            flowOf(GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000))
        }
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "could you sort out the gate test day thing for me")
        advanceUntilIdle()

        assertTrue(vm.getConversationAsText().contains(LockedActionPolicy.UNLOCK_TO_DO), vm.getConversationAsText())
    }

    @Test
    fun `locked with the setting OFF, RAG context does not reach the prompt`() = runTest(dispatcher) {
        optInNow = false
        prompts.clear()
        coEvery { ragRepository.getRelevantContext(any(), any(), any()) } returns "SECRET_RAG_FACT"
        scriptModel("Hi.")
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "tell me a short fact about Rome")
        advanceUntilIdle()

        coVerify(exactly = 0) { ragRepository.getRelevantContext(any(), any(), any()) }
        assertTrue(prompts.isNotEmpty(), "the model should still run for an ordinary question")
        assertFalse(prompts.any { it.contains("SECRET_RAG_FACT") })
    }

    @Test
    fun `locked with the setting ON, RAG context does reach the prompt (control)`() = runTest(dispatcher) {
        optInNow = true
        prompts.clear()
        coEvery { ragRepository.getRelevantContext(any(), any(), any()) } returns "SECRET_RAG_FACT"
        scriptModel("Hi.")
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "tell me a short fact about Rome")
        advanceUntilIdle()

        assertTrue(prompts.any { it.contains("SECRET_RAG_FACT") })
    }

    @Test
    fun `locked with the setting OFF, the profile is left out of the system prompt`() = runTest(dispatcher) {
        optInNow = false
        prompts.clear()
        coEvery { userProfileRepository.get() } returns "SECRET_PROFILE_TEXT"
        scriptModel("Hi.")
        val installed = mutableListOf<String>()
        coEvery { inferenceEngine.updateSystemPrompt(capture(installed)) } just runs
        val vm = createViewModel()
        advanceUntilIdle()
        installed.clear()

        send(vm, "tell me a short fact about Rome")
        advanceUntilIdle()

        assertTrue(prompts.isNotEmpty(), "the model should still run for an ordinary question")
        assertFalse(prompts.any { it.contains("SECRET_PROFILE_TEXT") })
        assertFalse(installed.any { it.contains("SECRET_PROFILE_TEXT") }, "the installed prompt must drop the profile")
    }

    @Test
    fun `locked with the setting ON, the profile reaches the prompt (control)`() = runTest(dispatcher) {
        optInNow = true
        prompts.clear()
        coEvery { userProfileRepository.get() } returns "SECRET_PROFILE_TEXT"
        scriptModel("Hi.")
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "tell me a short fact about Rome")
        advanceUntilIdle()

        coVerify(atLeast = 1) { userProfileRepository.get() }
    }

    @Test
    fun `locked with the setting OFF, a saved-value question says unlock to hear and does not reach the model`() = runTest(dispatcher) {
        optInNow = false
        prompts.clear()
        val memory = mockk<com.kernel.ai.core.memory.repository.MemorySearchResult>(relaxed = true)
        every { memory.content } returns "My dog is called Biscuit"
        coEvery { ragRepository.getAllUserCoreMemories(any()) } returns listOf(memory)
        scriptModel("Hi.")
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "what is my dog called")
        advanceUntilIdle()

        assertTrue(vm.getConversationAsText().contains(LockedActionPolicy.UNLOCK_TO_HEAR), vm.getConversationAsText())
        assertFalse(vm.getConversationAsText().contains("Biscuit"))
        assertTrue(prompts.isEmpty())
    }

    @Test
    fun `locked with the setting OFF, a refused router call ends the turn with the gate text and the model does not run`() = runTest(dispatcher) {
        optInNow = false
        prompts.clear()
        scriptModel("Hi.")
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "delete gate test day from my important dates")
        advanceUntilIdle()

        assertTrue(vm.getConversationAsText().contains(LockedActionPolicy.UNLOCK_TO_DO), vm.getConversationAsText())
        assertTrue(prompts.isEmpty())
    }

    @Test
    fun `locked with the setting OFF, a refused model tool call shows the gate text, not the model reply`() = runTest(dispatcher) {
        optInNow = false
        prompts.clear()
        // The model's tool call goes through the same gate that KernelAIToolSet.runIntent reaches (SkillOutcomeEvents).
        every { inferenceEngine.generate(any()) } answers {
            prompts += firstArg<String>()
            LockedActionGate.check(SkillCall("remove_important_date", mapOf("label" to "gate test day"), route = IntentRoute.LLM_TOOL))
            flowOf(GenerationResult.Token("Sure, I removed it."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000))
        }
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "could you sort out the gate test day thing for me")
        advanceUntilIdle()

        val text = vm.getConversationAsText()
        assertTrue(text.contains(LockedActionPolicy.UNLOCK_TO_DO), text)
        assertFalse(text.contains("Sure, I removed it."), text)
    }

    @Test
    fun `locked with the setting OFF, no installed prompt carries the structured profile across init and turns (N1, N2)`() = runTest(dispatcher) {
        optInNow = false
        prompts.clear()
        coEvery { userProfileRepository.getStructured() } returns UserProfileYaml(name = "SECRET_STRUCT_NAME")
        coEvery { userProfileRepository.get() } returns "SECRET_RAW_PROFILE"
        scriptModel("Hi.")
        val installed = mutableListOf<String>()
        coEvery { inferenceEngine.updateSystemPrompt(capture(installed)) } just runs
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "tell me a short fact about Rome")
        advanceUntilIdle()
        send(vm, "and one about Lisbon")
        advanceUntilIdle()

        assertTrue(installed.isNotEmpty(), "the prompt should be installed")
        assertFalse(installed.any { it.contains("SECRET_STRUCT_NAME") || it.contains("SECRET_RAW_PROFILE") }, "no installed prompt may carry the profile")
        assertFalse(prompts.any { it.contains("SECRET_STRUCT_NAME") || it.contains("SECRET_RAW_PROFILE") })
    }

    @Test
    fun `locked with the setting ON, the structured profile reaches the installed prompt (control, N1)`() = runTest(dispatcher) {
        optInNow = true
        coEvery { userProfileRepository.getStructured() } returns UserProfileYaml(name = "SECRET_STRUCT_NAME")
        every { modelSettingsRepository.getMaxUserProfileChars(any()) } returns 1000
        val installed = mutableListOf<String>()
        coEvery { inferenceEngine.updateSystemPrompt(capture(installed)) } just runs
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "tell me a short fact about Rome")
        advanceUntilIdle()

        assertTrue(installed.any { it.contains("SECRET_STRUCT_NAME") })
    }

    @Test
    fun `locked with the setting ON, a model-path question is shown and a following no cancels it without the model`() = runTest(dispatcher) {
        optInNow = true
        prompts.clear()
        var asks = 0
        every { inferenceEngine.generate(any()) } answers {
            prompts += firstArg<String>()
            if (prompts.size == 1) {
                // The model's tool call reaches the gate the way KernelAIToolSet.runIntent does, and holds for a yes.
                LockedActionGate.check(SkillCall("remove_important_date", mapOf("label" to "gate test day"), route = IntentRoute.LLM_TOOL))
                asks++
            }
            flowOf(GenerationResult.Token("Sure, I removed it."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000))
        }
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "could you sort out the gate test day thing for me")
        advanceUntilIdle()
        assertEquals(1, asks)
        assertTrue(vm.getConversationAsText().contains("Remove the important date gate test day? Say yes to remove it."), vm.getConversationAsText())

        val modelCallsBeforeNo = prompts.size
        send(vm, "no")
        advanceUntilIdle()

        assertEquals(modelCallsBeforeNo, prompts.size, "a no to a held question must not reach the model")
        assertTrue(vm.getConversationAsText().contains(LockedActionReplies.CANCELLED), vm.getConversationAsText())
    }

    @Test
    fun `locked with the setting ON, a HIGH removal asks by voice and the question is shown`() = runTest(dispatcher) {
        optInNow = true
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "delete gate test day from my important dates")
        advanceUntilIdle()

        assertTrue(vm.getConversationAsText().contains("Remove the important date gate test day? Say yes to remove it."), vm.getConversationAsText())
    }

    /**
     * #2673: the model path holds a removal and the generation then ends in [end]. The held question must be shown
     * exactly once and the model must not run again (every terminal outcome delivers the gate text).
     */
    private fun TestScope.heldQuestionThenGenerationEnds(end: () -> kotlinx.coroutines.flow.Flow<GenerationResult>) {
        optInNow = true
        prompts.clear()
        every { inferenceEngine.generate(any()) } answers {
            prompts += firstArg<String>()
            if (prompts.size == 1) {
                LockedActionGate.check(SkillCall("remove_important_date", mapOf("label" to "gate test day"), route = IntentRoute.LLM_TOOL))
            }
            end()
        }
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "could you sort out the gate test day thing for me")
        advanceUntilIdle()

        val text = vm.getConversationAsText()
        assertEquals(1, Regex(Regex.escape(HELD_QUESTION)).findAll(text).count(), text)
        assertEquals(1, prompts.size, "the model is asked once and the gate's text ends the turn")
    }

    @Test
    fun `locked, a held question then a generation error still shows the question once (#2673)`() = runTest(dispatcher) {
        heldQuestionThenGenerationEnds { flow { throw IllegalStateException("generation failed") } }
    }

    @Test
    fun `locked, a held question then a refused background start still shows the question once (#2673)`() = runTest(dispatcher) {
        heldQuestionThenGenerationEnds { flow { throw BackgroundStartRefusedException() } }
    }

    @Test
    fun `locked, a held question then a stop still shows the question once (#2673)`() = runTest(dispatcher) {
        heldQuestionThenGenerationEnds { flow { throw CancellationException("stop") } }
    }

    @Test
    fun `locked, a held question then a complete reply still shows the question once (#2673)`() = runTest(dispatcher) {
        heldQuestionThenGenerationEnds {
            flowOf(GenerationResult.Token("Sure, I removed it."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000))
        }
    }

    /**
     * #2673: a held question on a voice turn. The turn starts from the chat mic, then [end] runs as the generation's outcome.
     */
    private suspend fun TestScope.heldVoiceQuestion(end: () -> kotlinx.coroutines.flow.Flow<GenerationResult>): ChatViewModel {
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(true)
        every { voiceOutputPreferences.spokenResponsesEnabled } returns MutableStateFlow(true)
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        optInNow = true
        prompts.clear()
        every { inferenceEngine.generate(any()) } answers {
            prompts += firstArg<String>()
            if (prompts.size == 1) {
                LockedActionGate.check(SkillCall("remove_important_date", mapOf("label" to "gate test day"), route = IntentRoute.LLM_TOOL))
            }
            end()
        }
        val vm = createViewModel()
        advanceUntilIdle()
        vm.startVoiceInput()
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Command, "could you sort out the gate test day thing for me", captureSessionId = 1L))
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `voice turn, a held question is spoken when the generation errors (#2673)`() = runTest(dispatcher) {
        heldVoiceQuestion { flow { throw IllegalStateException("generation failed") } }
        coVerify { voiceOutputController.openStreamingSession(match<VoiceSpeakRequest> { it.text.contains(HELD_QUESTION) }) }
    }

    @Test
    fun `voice turn, a held question is spoken when the background start is refused (#2673)`() = runTest(dispatcher) {
        heldVoiceQuestion { flow { throw BackgroundStartRefusedException() } }
        coVerify { voiceOutputController.openStreamingSession(match<VoiceSpeakRequest> { it.text.contains(HELD_QUESTION) }) }
    }

    @Test
    fun `voice turn, a held question is spoken when the generation is cancelled without a user stop (#2673)`() = runTest(dispatcher) {
        heldVoiceQuestion { flow { throw CancellationException("stop") } }
        coVerify { voiceOutputController.openStreamingSession(match<VoiceSpeakRequest> { it.text.contains(HELD_QUESTION) }) }
    }

    @Test
    fun `voice turn, a held question is spoken on a complete reply (#2673)`() = runTest(dispatcher) {
        heldVoiceQuestion {
            flowOf(GenerationResult.Token("Sure, I removed it."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000))
        }
        coVerify { voiceOutputController.openStreamingSession(match<VoiceSpeakRequest> { it.text.contains(HELD_QUESTION) }) }
    }

    @Test
    fun `voice turn, a user stop on a held question cancels it and shows no gate text (#2673)`() = runTest(dispatcher) {
        val vm = heldVoiceQuestion { flow { awaitCancellation() } }
        vm.cancelGeneration()
        advanceUntilIdle()

        coVerify(exactly = 0) { voiceOutputController.openStreamingSession(match<VoiceSpeakRequest> { it.text.contains(HELD_QUESTION) }) }
        assertFalse(vm.getConversationAsText().contains(HELD_QUESTION), vm.getConversationAsText())
    }

    // ── PR #2682 round 5: the voice quick-action route on a locked phone ─────────────────────────────────────────────

    private val HANDOFF_QUERY = "delete gate test day from my important dates"

    /** Holds the removal the way a voice quick action does (ActionsViewModel.executeIntent): for the chat it opens. */
    private fun handOffFromQuickAction(query: String = HANDOFF_QUERY) {
        val held = LockedActionGate.check(
            SkillCall("run_intent", mapOf("intent_name" to "remove_important_date", "label" to "gate test day"), route = IntentRoute.QUICK_REGEX),
            outsideChat = true,
            voiceHandoffQuery = query,
        )
        assertEquals(LockedActionGate.HANDOFF_DETAIL, (held as SkillResult.Failure).technicalDetail)
    }

    private fun speakReplies(spokenResponses: Boolean = true) {
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(true)
        every { voiceOutputPreferences.spokenResponsesEnabled } returns MutableStateFlow(spokenResponses)
    }

    /** The hand-off chat: asks the held question for [HANDOFF_QUERY], spoken. */
    private fun TestScope.askedInHandoffChat(conversationId: String = "conv-hold", spokenResponses: Boolean = true): ChatViewModel {
        optInNow = true
        speakReplies(spokenResponses)
        prompts.clear()
        intentCalls.clear()
        scriptModel("Sure, I removed it.")
        handOffFromQuickAction()
        val vm = createViewModel(conversationId = conversationId)
        advanceUntilIdle()
        vm.submitInitialQueryIfNeeded(HANDOFF_QUERY, speakResponse = true)
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `quick action hand-off, the chat shows and speaks the held question without the model or the skill (#2682 item 1)`() =
        runTest(dispatcher) {
            val vm = askedInHandoffChat()

            val text = vm.getConversationAsText()
            assertTrue(text.contains("You: $HANDOFF_QUERY"), text)
            assertTrue(text.contains(HELD_QUESTION), text)
            assertTrue(prompts.isEmpty(), "the question must not wait for the model")
            assertTrue(intentCalls.none { it["intent_name"] == "remove_important_date" })
            coVerify { voiceOutputController.openStreamingSession(match<VoiceSpeakRequest> { it.text.contains(HELD_QUESTION) }) }
            assertTrue(LockedActionGate.isHeldIn("conv-hold"))
        }

    @Test
    fun `the spoken yes, sent to the conversation that asked, runs the held removal without the model (#2682 item 2)`() =
        runTest(dispatcher) {
            askedInHandoffChat()
            // The answer arrives as the quick-action route sends it: a chat opened on the held conversation with the query.
            val answerVm = createViewModel(conversationId = "conv-hold")
            advanceUntilIdle()
            answerVm.submitInitialQueryIfNeeded("yes", speakResponse = true)
            advanceUntilIdle()

            assertTrue(intentCalls.any { it["intent_name"] == "remove_important_date" && it["label"] == "gate test day" }, "$intentCalls")
            assertTrue(prompts.isEmpty(), "a held yes must not reach the model")
            assertTrue(answerVm.getConversationAsText().contains("You: yes"), answerVm.getConversationAsText())
            assertFalse(LockedActionGate.isHeldIn("conv-hold"))
        }

    @Test
    fun `the spoken no, sent to the conversation that asked, cancels without the model and is stored (#2682 item 2)`() =
        runTest(dispatcher) {
            askedInHandoffChat()
            val answerVm = createViewModel(conversationId = "conv-hold")
            advanceUntilIdle()
            answerVm.submitInitialQueryIfNeeded("no", speakResponse = true)
            advanceUntilIdle()

            val text = answerVm.getConversationAsText()
            assertTrue(text.contains("You: no"), text)
            assertTrue(text.contains(LockedActionReplies.CANCELLED), text)
            assertTrue(prompts.isEmpty(), "a held no must not reach the model")
            assertTrue(intentCalls.none { it["intent_name"] == "remove_important_date" })
            coVerify { conversationRepository.addMessage("conv-hold", "assistant", LockedActionReplies.CANCELLED, any(), any()) }
        }

    @Test
    fun `a yes in a different conversation never runs the held action (the device failure in round 4)`() = runTest(dispatcher) {
        askedInHandoffChat()
        // Round 4 sent the typed "no" through a second quick action, which opened a new conversation: it reached the model.
        val other = createViewModel(conversationId = "conv-other")
        advanceUntilIdle()
        other.submitInitialQueryIfNeeded("yes", speakResponse = false)
        advanceUntilIdle()

        assertTrue(intentCalls.none { it["intent_name"] == "remove_important_date" })
        assertTrue(LockedActionGate.isHeldIn("conv-hold"), "the hold still waits for the conversation that asked")
    }

    @Test
    fun `locked, the end of the spoken question opens the lock-screen answer mic once (#2682 item 3)`() = runTest(dispatcher) {
        var micOpens = 0
        LockedActionGate.install(locked = { lockedNow }, optIn = { optInNow }, openAnswerMic = { micOpens++; true })
        askedInHandoffChat()
        assertEquals(0, micOpens, "the mic waits for the question to finish")

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertEquals(1, micOpens)
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        assertEquals(1, micOpens, "the mic opens once")
    }

    @Test
    fun `silence on the answer mic cancels the held action and says so (#2682 item 3)`() = runTest(dispatcher) {
        val vm = askedInHandoffChat()

        assertTrue(LockedActionGate.answerNotHeard())
        advanceUntilIdle()

        assertTrue(vm.getConversationAsText().contains(LockedActionReplies.CANCELLED), vm.getConversationAsText())
        coVerify { voiceOutputController.speak(match<VoiceSpeakRequest> { it.text == LockedActionReplies.CANCELLED }) }
        assertFalse(LockedActionGate.isHeldIn("conv-hold"))
        assertTrue(intentCalls.none { it["intent_name"] == "remove_important_date" })
    }

    /** #2837: a silent capture on the chat mic, the error the chat mic emits when nothing was heard. */
    private suspend fun TestScope.silentChatCapture() {
        voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        runCurrent()
        voiceInputEvents.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.Command,
                message = SILENCE_MESSAGE_NO_SPEECH,
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        runCurrent()
    }

    @Test
    fun `silence on a held question re-asks once, then the second silence cancels it (#2837)`() = runTest(dispatcher) {
        useFakeHoldClock()
        val vm = askedInHandoffChat()
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        vm.startVoiceInput()
        runCurrent()
        silentChatCapture()

        // The first silence speaks "Sorry, I didn't catch that." with the question, then reopens the mic.
        val reAsk = "Sorry, I didn't catch that. $HELD_QUESTION"
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(reAsk))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        assertTrue(LockedActionGate.isHeldIn("conv-hold"), "the re-ask keeps the hold live")
        coVerify(exactly = 2) { voiceInputController.startListening(any()) }
        coVerify { voiceOutputController.speak(match<VoiceSpeakRequest> { it.text == reAsk }) }

        // The second silence cancels with the cancel text, and nothing runs.
        silentChatCapture()
        advanceUntilIdle()
        assertFalse(LockedActionGate.isHeldIn("conv-hold"), "the second silence cancels the hold")
        assertTrue(vm.getConversationAsText().contains(LockedActionReplies.CANCELLED), vm.getConversationAsText())
        assertTrue(prompts.isEmpty(), "silence never reaches the model")
        assertTrue(intentCalls.none { it["intent_name"] == "remove_important_date" })
    }

    @Test
    fun `a no after silence cancelled the held question is answered without the model (#2837)`() = runTest(dispatcher) {
        val vm = askedInHandoffChat()
        assertTrue(LockedActionGate.answerNotHeard())
        advanceUntilIdle()
        prompts.clear()

        send(vm, "no")
        advanceUntilIdle()

        assertTrue(prompts.isEmpty(), "a no after a cancelled hold must not reach the model")
        assertTrue(vm.getConversationAsText().contains("You: no"), vm.getConversationAsText())
        assertTrue(intentCalls.none { it["intent_name"] == "remove_important_date" })
    }

    @Test
    fun `a yes after silence cancelled the held question says it timed out and never reaches the model (#2837)`() = runTest(dispatcher) {
        val vm = askedInHandoffChat()
        assertTrue(LockedActionGate.answerNotHeard())
        advanceUntilIdle()
        prompts.clear()

        send(vm, "yes")
        advanceUntilIdle()

        assertTrue(prompts.isEmpty(), "a yes after a cancelled hold must not reach the model")
        assertTrue(vm.getConversationAsText().contains(LockedActionReplies.LAPSED), vm.getConversationAsText())
        assertTrue(intentCalls.none { it["intent_name"] == "remove_important_date" })
    }

    /** #2837: holds time on a fake clock, with the answer mic open so no lapse timer runs. Reset in tearDown. */
    private var fakeNow = 0L

    private fun useFakeHoldClock() {
        fakeNow = 1_000_000L
        LockedActionGate.install(locked = { lockedNow }, optIn = { optInNow }, openAnswerMic = { true })
        LockedActionGate.clock = { fakeNow }
    }

    @Test
    fun `silence re-asks, the hold lapses before the second silence, and that silence cancels and closes it (#2837)`() =
        runTest(dispatcher) {
            useFakeHoldClock()
            val vm = askedInHandoffChat()
            coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
            vm.startVoiceInput()
            runCurrent()
            silentChatCapture()
            val reAsk = "Sorry, I didn't catch that. $HELD_QUESTION"
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(reAsk))
            runCurrent()
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
            advanceUntilIdle()
            coVerify { voiceOutputController.speak(match<VoiceSpeakRequest> { it.text == reAsk }) }

            // The re-ask used the time, the hold lapses, and only then does the second silence arrive.
            fakeNow += LockedActionGate.PENDING_MS + 1
            silentChatCapture()
            advanceUntilIdle()

            assertFalse(LockedActionGate.isHeldIn("conv-hold"), "the lapsed hold is not live")
            assertTrue(vm.getConversationAsText().contains(LockedActionReplies.CANCELLED), vm.getConversationAsText())
            assertTrue(intentCalls.none { it["intent_name"] == "remove_important_date" })
            // The cancel closed the hold, so a later no is answered without the model.
            prompts.clear()
            send(vm, "no")
            advanceUntilIdle()
            assertTrue(prompts.isEmpty(), "a no after the lapsed silence must not reach the model")
        }

    @Test
    fun `silence with less than the chat re-ask budget left cancels without a re-ask (#2837)`() = runTest(dispatcher) {
        useFakeHoldClock()
        val vm = askedInHandoffChat()
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        vm.startVoiceInput()
        runCurrent()
        fakeNow += LockedActionGate.PENDING_MS - LockedActionGate.CHAT_REASK_MIN_HOLD_MS + 1

        silentChatCapture()
        advanceUntilIdle()

        coVerify(exactly = 1) { voiceInputController.startListening(any()) }
        assertFalse(LockedActionGate.isHeldIn("conv-hold"))
        assertTrue(vm.getConversationAsText().contains(LockedActionReplies.CANCELLED), vm.getConversationAsText())
    }

    @Test
    fun `silence handed off to asr4all cancels without a re-ask (#2837)`() = runTest(dispatcher) {
        useFakeHoldClock()
        val notices = MutableSharedFlow<VoiceNotice>(replay = 1)
        every { voiceInputController.notices } returns notices
        val vm = askedInHandoffChat()
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        vm.startVoiceInput()
        runCurrent()
        notices.tryEmit(VoiceNotice(1L, "Switched to the backup recogniser."))

        silentChatCapture()
        advanceUntilIdle()

        coVerify(exactly = 1) { voiceInputController.startListening(any()) }
        assertFalse(LockedActionGate.isHeldIn("conv-hold"))
        assertTrue(vm.getConversationAsText().contains(LockedActionReplies.CANCELLED), vm.getConversationAsText())
    }

    @Test
    fun `a hold that just lapses in chat, with no timer, answers a later no without the model (#2837)`() = runTest(dispatcher) {
        useFakeHoldClock()
        val vm = askedInHandoffChat()
        fakeNow += LockedActionGate.PENDING_MS + 1
        prompts.clear()

        send(vm, "no")
        advanceUntilIdle()

        assertTrue(prompts.isEmpty(), "a no after a plain lapse must not reach the model")
        assertTrue(vm.getConversationAsText().contains(LockedActionReplies.CANCELLED), vm.getConversationAsText())
    }

    @Test
    fun `a message that is not yes or no ends the closed window, so a later yes reaches the model (#2837)`() = runTest(dispatcher) {
        val vm = askedInHandoffChat()
        assertTrue(LockedActionGate.answerNotHeard())
        advanceUntilIdle()
        scriptModel("Okay.")
        send(vm, "tell me a joke")
        advanceUntilIdle()
        prompts.clear()

        send(vm, "yes")
        advanceUntilIdle()

        assertFalse(vm.getConversationAsText().contains(LockedActionReplies.LAPSED), vm.getConversationAsText())
        assertTrue(prompts.isNotEmpty(), "the later yes is an ordinary message and reaches the model")
    }

    @Test
    fun `a closed hold only answers a yes or no in the conversation that asked (#2837)`() = runTest(dispatcher) {
        askedInHandoffChat()
        assertTrue(LockedActionGate.answerNotHeard())
        advanceUntilIdle()
        scriptModel("Okay.")
        prompts.clear()
        val other = createViewModel(conversationId = "conv-other")
        advanceUntilIdle()

        other.submitInitialQueryIfNeeded("no", speakResponse = false)
        advanceUntilIdle()

        assertTrue(prompts.isNotEmpty(), "a no in another conversation is not the closed hold's answer")
    }

    @Test
    fun `silence after a closed hold takes the command retry, not a second cancel line (#2837 F1)`() = runTest(dispatcher) {
        val vm = askedInHandoffChat()
        assertTrue(LockedActionGate.answerNotHeard())
        advanceUntilIdle()
        assertEquals(1, Regex(Regex.escape(LockedActionReplies.CANCELLED)).findAll(vm.getConversationAsText()).count())
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        vm.startVoiceInput()
        runCurrent()

        silentChatCapture()
        advanceUntilIdle()

        assertEquals(
            1,
            Regex(Regex.escape(LockedActionReplies.CANCELLED)).findAll(vm.getConversationAsText()).count(),
            "the cancel line is said once",
        )
        coVerify { voiceOutputController.speak(match<VoiceSpeakRequest> { it.text == "Sorry, I didn't catch that. Please try again." }) }
    }

    @Test
    fun `unlocking keeps the hold in the hand-off chat, so a yes there still runs it (#2682)`() = runTest(dispatcher) {
        val vm = askedInHandoffChat()
        lockedNow = false

        send(vm, "yes")
        advanceUntilIdle()

        assertTrue(intentCalls.any { it["intent_name"] == "remove_important_date" }, "$intentCalls")
    }

    @Test
    fun `M1, a second hold in a chat that already has an earlier yes still runs on yes (#2682 M1)`() = runTest(dispatcher) {
        askedInHandoffChat()
        // The first answer is its own nav entry (as production opens it), so it has a fresh initial query.
        val firstAnswer = createViewModel(conversationId = "conv-hold")
        advanceUntilIdle()
        firstAnswer.submitInitialQueryIfNeeded("yes", speakResponse = true)
        advanceUntilIdle()
        assertEquals(1, intentCalls.count { it["intent_name"] == "remove_important_date" })

        // A second quick action asks the same kind of question in the same chat.
        val secondQuery = "remove the gate test day again"
        handOffFromQuickAction(query = secondQuery)
        val asking = createViewModel(conversationId = "conv-hold")
        advanceUntilIdle()
        asking.submitInitialQueryIfNeeded(secondQuery, speakResponse = true)
        advanceUntilIdle()
        assertTrue(LockedActionGate.isHeldIn("conv-hold"))

        // Its answer repeats the earlier "yes", in a new entry.
        val secondAnswer = createViewModel(conversationId = "conv-hold")
        advanceUntilIdle()
        secondAnswer.submitInitialQueryIfNeeded("yes", speakResponse = true)
        advanceUntilIdle()

        assertEquals(2, intentCalls.count { it["intent_name"] == "remove_important_date" }, "$intentCalls")
        assertFalse(LockedActionGate.isHeldIn("conv-hold"))
    }

    @Test
    fun `H1, a replayed initial yes cannot confirm a later hold on the same entry (#2682 H1)`() = runTest(dispatcher) {
        askedInHandoffChat()
        val answerEntry = createViewModel(conversationId = "conv-hold")
        advanceUntilIdle()
        // Entry A: its initial query "yes" answers hold 1.
        answerEntry.submitInitialQueryIfNeeded("yes", speakResponse = true)
        advanceUntilIdle()
        assertEquals(1, intentCalls.count { it["intent_name"] == "remove_important_date" })

        // Recreate: entry A replays its initial query with no hold live. Nothing runs.
        answerEntry.submitInitialQueryIfNeeded("yes", speakResponse = true)
        advanceUntilIdle()
        assertEquals(1, intentCalls.count { it["intent_name"] == "remove_important_date" })

        // Hold 2 is asked in the same chat. Entry A replays again: its "yes" must not confirm hold 2.
        val secondQuery = "remove the gate test day again"
        handOffFromQuickAction(query = secondQuery)
        val asking = createViewModel(conversationId = "conv-hold")
        advanceUntilIdle()
        asking.submitInitialQueryIfNeeded(secondQuery, speakResponse = true)
        advanceUntilIdle()
        assertTrue(LockedActionGate.isHeldIn("conv-hold"))

        answerEntry.submitInitialQueryIfNeeded("yes", speakResponse = true)
        advanceUntilIdle()

        assertEquals(1, intentCalls.count { it["intent_name"] == "remove_important_date" }, "$intentCalls")
        assertTrue(LockedActionGate.isHeldIn("conv-hold"), "hold 2 still waits for its own answer")
    }

    @Test
    fun `M-a, a lapse timer cancels only its own hold, and a later hold lapses at its own 45 s (#2682 round 7)`() =
        runTest(dispatcher) {
            LockedActionGate.install(locked = { lockedNow }, optIn = { optInNow }, openAnswerMic = { false })
            run {
                // t=0: hold 1 is asked and its answer mic fails, so its 45 s lapse starts.
                askedInHandoffChat()
                voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
                runCurrent()

                // t=10: hold 1 is answered.
                advanceTimeBy(10_000)
                val answer = createViewModel(conversationId = "conv-hold")
                advanceTimeBy(1_000)
                answer.submitInitialQueryIfNeeded("yes", speakResponse = true)
                runCurrent()
                assertEquals(1, intentCalls.count { it["intent_name"] == "remove_important_date" })

                // t=20: hold 2 starts and its answer mic fails.
                advanceTimeBy(9_000)
                val secondQuery = "remove the gate test day again"
                handOffFromQuickAction(query = secondQuery)
                val asking = createViewModel(conversationId = "conv-hold")
                runCurrent()
                asking.submitInitialQueryIfNeeded(secondQuery, speakResponse = true)
                runCurrent()
                voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
                runCurrent()

                // t=45: hold 1's timer has run out, but hold 2 is still live.
                advanceTimeBy(25_000)
                assertTrue(LockedActionGate.isHeldIn("conv-hold"), "hold 1's timer must not cancel hold 2")
                assertFalse(asking.getConversationAsText().contains(LockedActionReplies.CANCELLED))

                // t=65: hold 2 lapses at its own 45 s.
                advanceTimeBy(20_000)
                advanceUntilIdle()
                assertFalse(LockedActionGate.isHeldIn("conv-hold"))
                assertTrue(asking.getConversationAsText().contains(LockedActionReplies.CANCELLED), asking.getConversationAsText())
            }
        }

    @Test
    fun `M2, a spoken yes to a held action runs while the engine is generating (#2682 M2)`() = runTest(dispatcher) {
        askedInHandoffChat()
        every { inferenceEngine.isGenerating } returns MutableStateFlow(true)

        // The answer is its own nav entry, as production opens it.
        val answerVm = createViewModel(conversationId = "conv-hold")
        advanceUntilIdle()
        answerVm.submitInitialQueryIfNeeded("yes", speakResponse = true)
        advanceUntilIdle()

        assertEquals(1, intentCalls.count { it["intent_name"] == "remove_important_date" }, "$intentCalls")
        assertFalse(LockedActionGate.isHeldIn("conv-hold"))
    }

    @Test
    fun `M4, with no answer mic the held action lapses at 45 s and the chat says it was cancelled (#2682 M4)`() = runTest(dispatcher) {
        LockedActionGate.install(locked = { lockedNow }, optIn = { optInNow }, openAnswerMic = { false })
        val vm = askedInHandoffChat()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        advanceTimeBy(44_000)
        assertFalse(vm.getConversationAsText().contains(LockedActionReplies.CANCELLED), "nothing is said before the lapse")
        assertTrue(LockedActionGate.isHeldIn("conv-hold"), "the hold still waits until 45 s")

        advanceTimeBy(2_000)
        advanceUntilIdle()

        assertTrue(vm.getConversationAsText().contains(LockedActionReplies.CANCELLED), vm.getConversationAsText())
        coVerify { voiceOutputController.speak(match<VoiceSpeakRequest> { it.text == LockedActionReplies.CANCELLED }) }
        assertTrue(intentCalls.none { it["intent_name"] == "remove_important_date" })
    }

    @Test
    fun `M4, an answer given before the lapse clears the hold and nothing is cancelled later (#2682 M4)`() = runTest(dispatcher) {
        LockedActionGate.install(locked = { lockedNow }, optIn = { optInNow }, openAnswerMic = { false })
        val vm = askedInHandoffChat()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        // Short steps only: advanceUntilIdle would run the 45 s lapse before the answer.
        advanceTimeBy(1_000)
        val answerVm = createViewModel(conversationId = "conv-hold")
        advanceTimeBy(1_000)
        answerVm.submitInitialQueryIfNeeded("yes", speakResponse = true)
        advanceTimeBy(1_000)

        advanceTimeBy(60_000)
        advanceUntilIdle()

        assertTrue(intentCalls.count { it["intent_name"] == "remove_important_date" } == 1, "$intentCalls")
        assertFalse(vm.getConversationAsText().contains(LockedActionReplies.CANCELLED), vm.getConversationAsText())
    }

    // #2858: the lock-screen overlay's cancel line must not be cut by the chat's lifecycle stop when the overlay closes.

    private fun TestScope.cancelLineChat(spokenResponses: Boolean, conversationId: String = "conv-hold"): ChatViewModel =
        askedInHandoffChat(conversationId, spokenResponses)

    @Test
    fun `the overlay cancel line survives the lifecycle stop that follows the overlay closing (#2858)`() = runTest(dispatcher) {
        val vm = cancelLineChat(spokenResponses = true)
        clearMocks(voiceOutputController, answers = false)

        assertTrue(LockedActionGate.answerNotHeard())
        runCurrent()
        vm.onScreenStopped(screenOff = false)

        verify(exactly = 0) { voiceOutputController.stop() }
    }

    @Test
    fun `a Home press after the cancel line has played stops speech again (#2858)`() = runTest(dispatcher) {
        val vm = cancelLineChat(spokenResponses = true)
        assertTrue(LockedActionGate.answerNotHeard())
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(LockedActionReplies.CANCELLED))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        clearMocks(voiceOutputController, answers = false)

        vm.onScreenStopped(screenOff = false)

        verify(exactly = 1) { voiceOutputController.stop() }
    }

    @Test
    fun `the guard is one-shot, so a second Home press during the line stops speech (#2858)`() = runTest(dispatcher) {
        val vm = cancelLineChat(spokenResponses = true)
        assertTrue(LockedActionGate.answerNotHeard())
        runCurrent()
        vm.onScreenStopped(screenOff = false)
        clearMocks(voiceOutputController, answers = false)

        vm.onScreenStopped(screenOff = false)

        verify(exactly = 1) { voiceOutputController.stop() }
    }

    @Test
    fun `a normal background with no cancel line still stops speech (#2858)`() = runTest(dispatcher) {
        val vm = cancelLineChat(spokenResponses = true)
        clearMocks(voiceOutputController, answers = false)

        vm.onScreenStopped(screenOff = false)

        verify(exactly = 1) { voiceOutputController.stop() }
    }

    @Test
    fun `with spoken responses off no guard is armed (#2858)`() = runTest(dispatcher) {
        val vm = cancelLineChat(spokenResponses = false)
        assertTrue(LockedActionGate.answerNotHeard())
        runCurrent()
        clearMocks(voiceOutputController, answers = false)

        vm.onScreenStopped(screenOff = false)

        verify(exactly = 1) { voiceOutputController.stop() }
    }

    @Test
    fun `speech that never starts is bounded, so a Home press after the bound stops speech (#2858)`() = runTest(dispatcher) {
        val vm = cancelLineChat(spokenResponses = true)
        assertTrue(LockedActionGate.answerNotHeard())
        runCurrent()
        advanceTimeBy(OVERLAY_CANCEL_GUARD_MS + 1)
        runCurrent()
        clearMocks(voiceOutputController, answers = false)

        vm.onScreenStopped(screenOff = false)

        verify(exactly = 1) { voiceOutputController.stop() }
    }

    @Test
    fun `a stale stop before the cancel line starts does not clear the guard (#2858)`() = runTest(dispatcher) {
        val vm = cancelLineChat(spokenResponses = true)
        assertTrue(LockedActionGate.answerNotHeard())
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        clearMocks(voiceOutputController, answers = false)

        vm.onScreenStopped(screenOff = false)

        verify(exactly = 0) { voiceOutputController.stop() }
    }

    @Test
    fun `another conversation's chat is not guarded by this cancel line (#2858)`() = runTest(dispatcher) {
        cancelLineChat(spokenResponses = true, conversationId = "conv-hold")
        val other = createViewModel(conversationId = "conv-other")
        runCurrent()
        assertTrue(LockedActionGate.answerNotHeard())
        runCurrent()
        clearMocks(voiceOutputController, answers = false)

        other.onScreenStopped(screenOff = false)

        verify(exactly = 1) { voiceOutputController.stop() }
    }

    @Test
    fun `after a guarded stop the cancel line's end does not reopen the mic or speak a stale reply (#2858)`() = runTest(dispatcher) {
        var micOpens = 0
        LockedActionGate.install(locked = { lockedNow }, optIn = { optInNow }, openAnswerMic = { micOpens++; true })
        val vm = cancelLineChat(spokenResponses = true)
        assertTrue(LockedActionGate.answerNotHeard())
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(LockedActionReplies.CANCELLED))
        runCurrent()
        val opensBefore = micOpens
        clearMocks(voiceOutputController, voiceInputController, answers = false)

        vm.onScreenStopped(screenOff = false)
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()

        assertEquals(opensBefore, micOpens, "the mic does not reopen after the cancel line")
        verify(exactly = 0) { voiceOutputController.stop() }
        coVerify(exactly = 0) { voiceInputController.startListening(any()) }
        coVerify(exactly = 0) { voiceOutputController.speak(any()) }
    }
}
