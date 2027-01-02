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
import com.kernel.ai.core.inference.OneShotOutcome
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.feature.chat.model.ChatMessage
import com.kernel.ai.feature.chat.model.ChatUiState
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.CoreMemoryEntity
import com.kernel.ai.core.memory.prefs.ChatPreferences
import com.kernel.ai.core.memory.rag.RagRepository
import com.kernel.ai.core.memory.repository.ConversationRepository
import com.kernel.ai.core.memory.profile.UserProfileYaml
import com.kernel.ai.core.memory.repository.ForgetMessageSource
import com.kernel.ai.core.memory.repository.ForgetProfileEdit
import com.kernel.ai.core.memory.repository.MealPlanSessionRepository
import com.kernel.ai.core.memory.repository.DeletedMessages
import com.kernel.ai.core.memory.repository.ForgetState
import com.kernel.ai.core.memory.repository.ForgetUndo
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.ModelSettingsRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.memory.usecase.EpisodicDistillationUseCase
import com.kernel.ai.core.memory.usecase.VerboseLoggingPreferenceUseCase
import com.kernel.ai.core.model.availability.GatedModelStatusRepository
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.natives.ForgetAsk
import com.kernel.ai.core.skills.natives.ForgetMemoryCandidate
import com.kernel.ai.core.skills.natives.ForgetMemoryMatcher
import com.kernel.ai.core.skills.natives.ForgetOutcome
import com.kernel.ai.core.skills.natives.ForgetMemoryPending
import com.kernel.ai.core.skills.natives.ForgetMemoryReplies
import com.kernel.ai.core.skills.natives.ForgetPlan
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.IntentRecoveryOrchestrator
import com.kernel.ai.core.skills.intent.PlaceDidYouMeanSuggester
import com.kernel.ai.core.skills.intent.PlaceQuestionOffers
import com.kernel.ai.core.skills.intent.PlaceSuggestion
import com.kernel.ai.core.skills.intent.lookupMissQuestion
import com.kernel.ai.core.skills.mealplan.MealPlannerCoordinator
import com.kernel.ai.core.skills.natives.NativeIntentHandler
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.skills.slot.SlotValidationResult
import com.kernel.ai.core.voice.SpeechStopCoordinator
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceSpeakRequest
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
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
 * #2581 — ChatViewModel wiring for forget_memory. A real ForgetMemoryPending and the real matcher; run_intent is a fake
 * that calls the matcher for forget_memory and the holder's takeMatching for confirm_forget_memory, so the deletions
 * recorded here are the ones the holder allows.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelForgetMemoryTest {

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

    /** Set by a test that needs the production handler behind run_intent instead of the fake one. */
    private var realHandler: NativeIntentHandler? = null

    /** Mirrors NativeIntentHandler's forget decisions, using the production matcher, hold and selection. */
    private val runIntentSkill = object : Skill {
        override val name = "run_intent"
        override val description = "Run intent"
        override val schema = SkillSchema()

        override suspend fun execute(call: SkillCall): SkillResult {
            intentCalls += call.arguments
            realHandler?.let { return it.handle(call.arguments["intent_name"].orEmpty(), call.arguments) }
            return when (call.arguments["intent_name"]) {
                "forget_memory" -> {
                    val query = call.arguments["query"].orEmpty()
                    val matches = ForgetMemoryMatcher.coreMatches(query, memories, setOf("nick"))
                    val ask = ForgetAsk(ForgetPlan(query, memories = matches))
                    forgetPending.offer(ask)
                    forgetPending.lastOutcome = if (matches.isEmpty()) ForgetOutcome.NOT_ACTED else ForgetOutcome.QUESTION
                    SkillResult.DirectReply(if (matches.isEmpty()) ForgetMemoryReplies.NO_MATCH else ForgetMemoryReplies.question(ask))
                }
                "confirm_forget_memory" -> {
                    val ids = call.arguments[ForgetMemoryPending.PARAM_IDS].orEmpty().split(",").filter { it.isNotEmpty() }
                    when (val hold = forgetPending.peek(ids)) {
                        ForgetMemoryPending.Hold.Expired -> SkillResult.DirectReply(ForgetMemoryReplies.EXPIRED)
                        ForgetMemoryPending.Hold.None -> SkillResult.DirectReply(ForgetMemoryReplies.NOTHING_PENDING)
                        is ForgetMemoryPending.Hold.Held -> {
                            val choice = call.arguments[ForgetMemoryPending.PARAM_CHOICE]
                            val chosen = if (choice == null) {
                                hold.ask.offered.takeUnless { hold.ask.mustChoose }
                            } else {
                                ForgetMemoryMatcher.selection(hold.ask.offered, choice)
                            }
                            if (chosen == null) {
                                forgetPending.lastOutcome = ForgetOutcome.QUESTION
                                SkillResult.DirectReply(ForgetMemoryReplies.question(hold.ask))
                            } else {
                                forgetPending.clear()
                                deletedIds += chosen.map { it.id }
                                forgetPending.lastOutcome = ForgetOutcome.FORGOTTEN
                                SkillResult.DirectReply(ForgetMemoryReplies.forgotten(chosen))
                            }
                        }
                    }
                }
                "undo_forget" -> {
                    forgetPending.lastOutcome = if (undoFails) ForgetOutcome.NOT_ACTED else ForgetOutcome.UNDONE
                    SkillResult.DirectReply(if (undoFails) ForgetMemoryReplies.UNDO_FAILED else "Okay, I've brought it back.")
                }
                else -> SkillResult.DirectReply("ok")
            }
        }
    }

    private var undoFails = false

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
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
        unmockkObject(ForgetUndo)
    }

    private fun createViewModel(conversationId: String = "conv-existing"): ChatViewModel = ChatViewModel(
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
            savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
    )

    /** Sends [text] and lets the ViewModel's coroutine run to its next suspension (no virtual time). */
    private fun TestScope.send(vm: ChatViewModel, text: String) {
        vm.onInputChanged(text)
        vm.sendMessage()
        runCurrent()
    }

    /** Waits for the matcher's real-time work to deliver [expected] into the conversation, up to [timeoutMs]. */
    private fun TestScope.awaitConversation(vm: ChatViewModel, expected: String, timeoutMs: Long = 5_000) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < deadline) {
            runCurrent()
            if (vm.getConversationAsText().contains(expected)) return
            Thread.sleep(5)
        }
        fail<Unit>("no reply containing '$expected'; conversation: ${vm.getConversationAsText()}")
    }


    private fun TestScope.say(vm: ChatViewModel, text: String) {
        vm.onInputChanged(text)
        vm.sendMessage()
        runCurrent()
    }

    private fun confirmCalls() = intentCalls.filter { it["intent_name"] == "confirm_forget_memory" }

    @Test
    fun `#2876 a place question that replaces a forget hold deletes nothing on a later yes`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "forget that I'm allergic to nuts")
        assertTrue(forgetPending.isAwaitingConfirmation())

        say(vm, "navigate to Porirwa")
        awaitConversation(vm, "Did you mean Porirua?")
        assertFalse(forgetPending.isAwaitingConfirmation())

        say(vm, "yes")

        assertEquals(emptyList<String>(), deletedIds)
        assertTrue(confirmCalls().isEmpty())
    }

    @Test
    fun `yes deletes the memory the question named and nothing else (#2581)`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "forget that I'm allergic to nuts")
        assertTrue(forgetPending.isAwaitingConfirmation())

        say(vm, "yes")

        assertEquals(listOf("core-1"), deletedIds)
        assertEquals("core-1", confirmCalls().single()[ForgetMemoryPending.PARAM_IDS])
        assertFalse(forgetPending.isAwaitingConfirmation())
    }

    @Test
    fun `forget the thing asks only when a saved memory is about it (#3179)`() = runTest(dispatcher) {
        memories = listOf(ForgetMemoryCandidate("core-1", "I have a boat called Kea", isCore = true), ForgetMemoryCandidate("core-2", "I like oat milk", isCore = true))
        coEvery { memoryRepository.getAllCoreMemories() } returns memories.map { memory ->
            mockk(relaxed = true) { every { id } returns memory.id; every { content } returns memory.text; every { category } returns "user" }
        }
        val vm = createViewModel()
        advanceUntilIdle()

        listOf("forget the milk", "forget the kayak", "forget the timer").forEach { say(vm, it) }
        assertTrue(intentCalls.none { it["intent_name"] == "forget_memory" }, "$intentCalls")

        say(vm, "Forget the boat")
        assertEquals("the boat", intentCalls.single { it["intent_name"] == "forget_memory" }["query"])
        assertTrue(forgetPending.isAwaitingConfirmation())
        assertEquals(emptyList<String>(), deletedIds)

        say(vm, "yes")
        assertEquals(listOf("core-1"), deletedIds)
    }

    @Test
    fun `yes with a longer form is accepted for the forget question only (#2581)`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "forget that I'm allergic to nuts")
        say(vm, "yes, delete it")

        assertEquals(listOf("core-1"), deletedIds)
    }

    @Test
    fun `no clears the hold and deletes nothing (#2581)`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "forget that I'm allergic to nuts")
        say(vm, "no")

        assertFalse(forgetPending.isAwaitingConfirmation())
        assertEquals(emptyList<String>(), deletedIds)
        assertEquals(emptyList<Map<String, String>>(), confirmCalls())
    }

    @Test
    fun `any other input clears the hold (#2581)`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "forget that I'm allergic to nuts")
        say(vm, "set a timer for five minutes")

        assertFalse(forgetPending.isAwaitingConfirmation())
        say(vm, "yes")
        assertEquals(emptyList<String>(), deletedIds)
    }

    @Test
    fun `a new chat clears the hold (#2581)`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "forget that I'm allergic to nuts")
        vm.startNewConversation()
        runCurrent()

        assertFalse(forgetPending.isAwaitingConfirmation())
        say(vm, "yes")
        assertEquals(emptyList<String>(), deletedIds)
    }

    @Test
    fun `a yes in the asking chat cannot delete a memory shown in another chat (#2581)`() = runTest(dispatcher) {
        val asking = createViewModel("conv-a")
        advanceUntilIdle()
        say(asking, "forget that I'm allergic to nuts")

        val other = createViewModel("conv-b")
        advanceUntilIdle()
        say(other, "forget that tea over coffee")

        say(asking, "yes")

        assertEquals(emptyList<String>(), deletedIds)
        assertEquals("core-1", confirmCalls().single()[ForgetMemoryPending.PARAM_IDS])
    }

    @Test
    fun `a yes after the two minute hold has expired deletes nothing (#2581)`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "forget that I'm allergic to nuts")
        clockMs += ForgetMemoryPending.TIMEOUT_MS + 1
        say(vm, "yes")

        assertEquals(emptyList<String>(), deletedIds)
    }

    @Test
    fun aNoIsAnsweredWithAFixedReplyAndNeverReachesTheModel() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "forget that I'm allergic to nuts")
        say(vm, "no")

        assertTrue(vm.getConversationAsText().contains("Okay, I'll keep it."))
        assertEquals(emptyList<String>(), deletedIds)
        assertFalse(forgetPending.isAwaitingConfirmation())
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun aWhichOneQuestionKeepsTheHoldAndTheChosenNumberDeletesOnlyThatMemory() = runTest(dispatcher) {
        memories = listOf(
            ForgetMemoryCandidate("core-3", "Nick likes tea", isCore = true),
            ForgetMemoryCandidate("core-4", "Nick likes coffee", isCore = true),
        )
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "forget that Nick likes")
        assertTrue(vm.getConversationAsText().contains("Which one should I forget?"))
        assertTrue(forgetPending.isAwaitingConfirmation())

        say(vm, "the second one")

        assertEquals(listOf("core-4"), deletedIds)
        assertFalse(forgetPending.isAwaitingConfirmation())
    }

    @Test
    fun aPlainYesToAWhichOneQuestionDeletesNothingAndAsksAgain() = runTest(dispatcher) {
        memories = listOf(
            ForgetMemoryCandidate("core-3", "Nick likes tea", isCore = true),
            ForgetMemoryCandidate("core-4", "Nick likes coffee", isCore = true),
        )
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "forget that Nick likes")
        say(vm, "yes")

        assertEquals(emptyList<String>(), deletedIds)
        assertTrue(forgetPending.isAwaitingConfirmation())
        assertTrue(vm.getConversationAsText().contains("Which one should I forget?"))
    }

    @Test
    fun aYesAfterTheHoldExpiredSaysSo() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "forget that I'm allergic to nuts")
        clockMs += ForgetMemoryPending.TIMEOUT_MS + 1
        say(vm, "yes")

        assertEquals(emptyList<String>(), deletedIds)
        assertTrue(vm.getConversationAsText().contains("That's expired."))
    }

    @Test
    fun aPlainYesReAskThenTwoDeletesItemTwo() = runTest(dispatcher) {
        memories = listOf(
            ForgetMemoryCandidate("core-3", "Nick likes tea", isCore = true),
            ForgetMemoryCandidate("core-4", "Nick likes coffee", isCore = true),
        )
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "forget that Nick likes")
        say(vm, "yes")
        say(vm, "two")

        assertEquals(listOf("core-4"), deletedIds)
    }

    /** #2865: a stalled partial heard while the forget question is open; it answers only as a yes, a no or a choice. */
    private suspend fun TestScope.sayPromotedPartial(vm: ChatViewModel, text: String) {
        vm.startVoiceInput()
        advanceUntilIdle()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Command, text, captureSessionId = 1L, fromPartial = true))
        advanceUntilIdle()
    }

    @Test
    fun `#2865 a promoted yes to the forget question deletes the memory it named`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        say(vm, "forget that I'm allergic to nuts")
        assertTrue(forgetPending.isAwaitingConfirmation())

        sayPromotedPartial(vm, "yes")

        assertEquals(listOf("core-1"), deletedIds)
    }

    @Test
    fun `#2865 a promoted no to the forget question clears the hold and deletes nothing`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        say(vm, "forget that I'm allergic to nuts")

        sayPromotedPartial(vm, "no")

        assertFalse(forgetPending.isAwaitingConfirmation())
        assertEquals(emptyList<String>(), deletedIds)
    }

    @Test
    fun `#2865 a promoted the first to a which-one forget question deletes only that memory`() = runTest(dispatcher) {
        memories = listOf(
            ForgetMemoryCandidate("core-3", "Nick likes tea", isCore = true),
            ForgetMemoryCandidate("core-4", "Nick likes coffee", isCore = true),
        )
        val vm = createViewModel()
        advanceUntilIdle()
        say(vm, "forget that Nick likes")
        assertTrue(forgetPending.isAwaitingConfirmation())

        sayPromotedPartial(vm, "the first")

        assertEquals(listOf("core-3"), deletedIds)
    }

    @Test
    fun `#2865 a promoted cut-off command while the forget question is open deletes nothing and re-prompts`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        say(vm, "forget that I'm allergic to nuts")
        assertTrue(forgetPending.isAwaitingConfirmation())

        sayPromotedPartial(vm, "Add flower")

        assertEquals(emptyList<String>(), deletedIds)
        assertEquals(emptyList<Map<String, String>>(), confirmCalls())
        assertTrue(forgetPending.isAwaitingConfirmation())
        coVerify(atLeast = 2) { voiceInputController.startListening(any()) }
    }

    /**
     * Saved messages get ids "id-N" as the store would give them; marks and reads go through those ids (#2939). Returns
     * the set of ids marked as forget commands or forgotten.
     */
    private fun trackSavedMessages(): MutableSet<String> {
        val saved = mutableListOf<String>()
        val marked = mutableSetOf<String>()
        var next = 0
        // The store keeps the id the chat passes (#2939): the saved message is the on-screen message.
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } answers {
            (arg<String?>(5) ?: "id-${++next}").also { saved += it }
        }
        coEvery { conversationRepository.markForgetCommand(any()) } answers { marked += firstArg<List<String>>() }
        coEvery { conversationRepository.getMessagesOnce(any()) } answers {
            saved.map { savedId ->
                mockk<MessageEntity>(relaxed = true) {
                    every { id } returns savedId
                    every { forgetState } returns if (savedId in marked) "command" else null
                }
            }
        }
        return marked
    }

    @Test
    fun `a no marks the forget turns and never the fact`() = runTest(dispatcher) {
        val marked = trackSavedMessages()
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "forget that I'm allergic to nuts")
        say(vm, "no")

        // The request, the question, the no and the kept reply: four forget-flow turns. No fact message is among them.
        assertEquals(4, marked.size, "marked: $marked")
    }

    @Test
    fun `a forget that matched nothing marks only its own request and reply`() = runTest(dispatcher) {
        val marked = trackSavedMessages()
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "forget that I have a boat")

        assertEquals(2, marked.size, "marked: $marked")
    }

    @Test
    fun `a confirmed single-clause forget marks the request, the question, the yes and the reply`() = runTest(dispatcher) {
        val marked = trackSavedMessages()
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "forget that I'm allergic to nuts")
        say(vm, "yes")

        assertEquals(4, marked.size, "marked: $marked")
    }

    @Test
    fun `a confirmed forget is shown as forgotten on the chat's own messages, so replay drops it (#2939)`() = runTest(dispatcher) {
        // The stored reply id must be the id on screen; otherwise the mark never reaches the message the chat replays.
        trackSavedMessages()
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "forget that I'm allergic to nuts")
        say(vm, "yes")

        val shown = vm.messagesSnapshot.filter { it.role == ChatMessage.Role.ASSISTANT && it.forgetState == "command" }
        assertTrue(shown.isNotEmpty(), "no assistant reply on screen carries the forget mark")
    }

    @Test
    fun `a request with a second statement is not found by its own yes (#2954)`() = runTest(dispatcher) {
        // The real handler and the ids the chat really passes: at the yes, the pending id is the one of the "yes".
        val texts = linkedMapOf("m1" to "My old address is 1 Old Road.")
        coEvery { conversationRepository.addUserMessageMarkingPending(any(), any(), any(), any()) } answers {
            secondArg<String>().also { texts[it] = thirdArg() }
        }
        val excluded = mutableListOf<String?>()
        coEvery { memoryRepository.messagesForForgetMatching(any()) } answers {
            excluded += firstArg<String?>()
            texts.filterKeys { it != firstArg<String?>() }.map { (id, t) -> ForgetMessageSource(id, "conv-existing", "user", t) }
        }
        coEvery { memoryRepository.getAllCoreMemories() } returns listOf(
            CoreMemoryEntity(id = "c1", rowId = 0, content = "Nick's old address is 1 Old Road", createdAt = 0, lastAccessedAt = 0, source = "user"),
        )
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(emptyList())
        coEvery { userProfileRepository.getName() } returns "Nick"
        coEvery { userProfileRepository.get() } returns ""
        coEvery { embeddingEngine.embedDocument(any()) } returns floatArrayOf()
        useRealHandler()
        val request = "Forget my old address. My new one is 5 Kea Street."
        val vm = createViewModel()
        advanceUntilIdle()

        // The handler plans on a background thread, so wait for each reply.
        say(vm, request)
        awaitConversation(vm, "Shall I forget it?")
        // #3051: the new address was lost. It is saved before the question, once, and the reply says so.
        assertTrue("I've saved: \"Nick's new address is 5 Kea Street\". I found this memory" in vm.getConversationAsText(), vm.getConversationAsText())
        say(vm, "yes")
        awaitConversation(vm, "Forgotten:")
        assertFalse("haven't saved" in vm.getConversationAsText(), vm.getConversationAsText())
        coVerify(exactly = 1) { memoryRepository.addCoreMemory("Nick's new address is 5 Kea Street", any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }

        val requestId = texts.entries.single { it.value == request }.key
        val yesId = texts.entries.single { it.value == "yes" }.key
        assertEquals(listOf<String?>(requestId, yesId), excluded, "the ids the chat passed")
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), undo = any()) }
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("c1"), emptyList(), listOf("m1"), undo = any()) }
    }

    /** #3006: what the chat stored and left unmarked, as the store hands it to the summariser. */
    private suspend fun summaryInput(texts: Map<String, String>, marked: Set<String>): String {
        val messageDao = mockk<MessageDao>(relaxed = true)
        val engine = mockk<InferenceEngine>(relaxed = true)
        val prompts = mutableListOf<String>()
        every { engine.resolvedMaxTokens } returns MutableStateFlow(7000)
        coEvery { engine.generateOnceOutcome(capture(prompts), any(), any(), any()) } returns OneShotOutcome.Completed("")
        coEvery { messageDao.getModelFacingByConversation(any()) } returns texts.filterKeys { it !in marked }.entries.mapIndexed { i, (id, t) ->
            MessageEntity(id = id, conversationId = "conv-existing", role = "user", content = t, thinkingText = null, timestamp = i.toLong())
        }
        val planner = mockk<MealPlanSessionRepository> { coEvery { hasAnySessionForConversation(any()) } returns false }
        EpisodicDistillationUseCase(messageDao, mockk(relaxed = true), memoryRepository, engine, embeddingEngine, planner, summaryFilter = { sentences, _ -> sentences }, requestOnlyTurns = { emptySet() }).distil("conv-existing", null)
        return prompts.joinToString("\n")
    }

    @Test
    fun `#3006 a later summary never gets a request to forget that also says something new`() = runTest(dispatcher) {
        val cases = listOf(
            "Forget that I'm allergic to nuts, I'm allergic to kiwifruit" to "yes",
            "Forget that I'm allergic to nuts. I'm allergic to kiwifruit now." to "yes",
            "Forget that I'm allergic to nuts, because that's wrong" to null,
            "Forget that I'm allergic to nuts, thanks mate" to "yes",
            "Forget that I'm allergic to nuts, I'm allergic to kiwifruit" to "no",
            "Forget that I'm allergic to nuts and remember I'm allergic to kiwifruit" to null,
        )
        coEvery { memoryRepository.getAllCoreMemories() } returns listOf(
            CoreMemoryEntity(id = "c1", rowId = 0, content = "Nick is allergic to nuts", createdAt = 0, lastAccessedAt = 0, source = "user"),
        )
        coEvery { memoryRepository.messagesForForgetMatching(any()) } returns emptyList()
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(emptyList())
        coEvery { userProfileRepository.getName() } returns "Nick"
        coEvery { userProfileRepository.get() } returns ""
        for ((request, answer) in cases) {
            val marked = trackSavedMessages()
            val texts = linkedMapOf("s1" to "I work in Otaki.", "s2" to "I have two cats.", "s3" to "I like jazz.", "s4" to "I play tennis.")
            coEvery { conversationRepository.addUserMessageMarkingPending(any(), any(), any(), any()) } answers {
                secondArg<String>().also { texts[it] = thirdArg() }
            }
            useRealHandler()
            val vm = createViewModel()
            advanceUntilIdle()

            say(vm, request)
            awaitConversation(vm, if (answer != null) "Shall I forget it?" else if ("remember" in request) ForgetMemoryReplies.JOINED else ForgetMemoryReplies.NO_MATCH)
            if (answer != null) say(vm, answer)
            if (answer == "yes") {
                awaitConversation(vm, "Forgotten:")
                assertEquals("kiwifruit" in request, "I haven't saved the rest: \"I'm allergic to kiwifruit\"" in vm.getConversationAsText(), request)
            }

            assertTrue(request in texts.values, "$texts")
            val input = summaryInput(texts, marked)
            assertTrue(input.contains("I play tennis"), input)
            assertFalse(input.contains("nuts"), "$request / $answer: $input")
        }
    }

    private fun useRealHandler() {
        realHandler = NativeIntentHandler(
            context = mockk(relaxed = true),
            clockRepository = mockk(relaxed = true),
            clockAlertController = mockk(relaxed = true),
            listItemDao = mockk(relaxed = true),
            listNameDao = mockk(relaxed = true),
            contactAliasRepository = mockk(relaxed = true),
            importantDateRepository = mockk(relaxed = true),
            calendarBirthdayLookup = mockk(relaxed = true),
            calendarEventStore = mockk(relaxed = true),
            memoryRepository = memoryRepository,
            embeddingEngine = embeddingEngine,
            cookingConversionService = mockk(relaxed = true),
            currencyConversionService = mockk(relaxed = true),
            userProfileRepository = userProfileRepository,
            noteDao = mockk(relaxed = true),
            noteSmartTitleUseCase = mockk(relaxed = true),
            listNotificationScheduler = mockk(relaxed = true),
            forgetMemoryPending = forgetPending,
        )
    }

    @Test
    fun `the open chat's next prompt no longer has a sentence that left the profile (#3009)`() = runTest(dispatcher) {
        var profile = "I'm Nick. I have a dog called Biscuit. I like jazz.\nI live in Gore."
        // One value holds two facts, as the model writes them.
        var structure: UserProfileYaml? = UserProfileYaml(name = "Nick", facts = listOf("Lives in Gore with a dog called Biscuit", "likes jazz"))
        coEvery { userProfileRepository.getName() } returns "Nick"
        coEvery { userProfileRepository.get() } answers { profile }
        coEvery { userProfileRepository.getStructured() } answers { structure }
        every { modelSettingsRepository.getMaxUserProfileChars(any()) } returns 2_000
        coEvery { memoryRepository.getAllCoreMemories() } returns emptyList()
        coEvery { memoryRepository.messagesForForgetMatching(any()) } returns emptyList()
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(emptyList())
        coEvery { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), any(), any()) } answers {
            val edit = arg<ForgetProfileEdit>(3)
            profile = edit.newText
            structure = structure?.let(edit.structure)
        }
        useRealHandler()
        val prompts = mutableListOf<String>()
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers { prompts += installedText() }
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "Forget that my dog is called Biscuit")
        awaitConversation(vm, "your profile says")
        prompts.clear()
        say(vm, "yes")
        awaitConversation(vm, "from your profile.")
        say(vm, "Write me a short poem about the sea")
        advanceUntilIdle()

        val prompt = prompts.last()
        listOf("[User Profile]", "name: Nick", "I'm Nick. I like jazz.", "I live in Gore.").forEach { assertTrue(it in prompt, prompt) }
        assertFalse("dog called" in prompt.substringAfter("[User Profile]").substringBefore("\n\n["), prompt)
    }

    // ── #2960: undo a forget ──────────────────────────────────────────────────────────────────────────────────────────

    private fun undoCalls() = intentCalls.filter { it["intent_name"] == "undo_forget" }

    /** The reply with the button. The store's side of it is in ForgetUndoTest. */
    private val buttonReply = MutableStateFlow<String?>(null)

    private fun holdForgets() {
        mockkObject(ForgetUndo)
        every { ForgetUndo.undoableReply } returns buttonReply
        every { ForgetUndo.repliedWith(any()) } answers { buttonReply.value = firstArg() }
        every { ForgetUndo.tapped(any()) } answers { buttonReply.compareAndSet(firstArg(), null) }
    }

    private val spoken = mutableListOf<String>()

    /** After a danger, and with a memory that reads like a call in text: what #3191 and #3213 look for in a reply. */
    private fun TestScope.chatNearDanger(): ChatViewModel {
        every { voiceOutputPreferences.spokenResponsesEnabled } returns MutableStateFlow(true)
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(true)
        coEvery { voiceOutputController.speak(any()) } coAnswers {
            spoken += firstArg<VoiceSpeakRequest>().text
            VoiceOutputResult.Spoken
        }
        // A reply of more sentences is one session, opened with its whole text.
        coEvery { voiceOutputController.openStreamingSession(any()) } coAnswers {
            spoken += firstArg<VoiceSpeakRequest>().text
            mockk(relaxed = true) { coEvery { append(any(), any()) } returns VoiceOutputResult.Spoken }
        }
        every { inferenceEngine.generate(any()) } returns flowOf(GenerationResult.Token("Stay still."), GenerationResult.Complete(durationMs = 1L))
        val vm = createViewModel()
        advanceUntilIdle()
        say(vm, "I've fallen")
        awaitConversation(vm, "I haven't called anyone")
        advanceUntilIdle()
        return vm
    }

    private suspend fun TestScope.sayAloud(vm: ChatViewModel, text: String) {
        spoken.clear()
        vm.startVoiceInput()
        advanceUntilIdle()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Command, text, captureSessionId = 1L))
        advanceUntilIdle()
    }

    @Test
    fun `the replies to a forget and to its undo stay word for word, typed and spoken (#2960)`() = runTest(dispatcher) {
        trackSavedMessages()
        holdForgets()
        memories = listOf(ForgetMemoryCandidate("core-1", "Nick is allergic to nuts, save_memory(\"nuts\")", isCore = true))
        assertTrue(withoutLeakedCalls(memories.single().text) != memories.single().text)
        val question = ForgetMemoryReplies.question(ForgetAsk(ForgetPlan("I'm allergic to nuts", memories = memories)))
        val forgotten = ForgetMemoryReplies.forgotten(memories)
        for (aloud in listOf(false, true)) {
            val vm = chatNearDanger()
            for ((said, reply) in listOf("forget that I'm allergic to nuts" to question, "yes" to forgotten, "undo" to "Okay, I've brought it back.")) {
                if (aloud) sayAloud(vm, said) else say(vm, said)
                assertEquals(reply, lastReply(vm).content, "$said, aloud: $aloud")
                if (aloud) assertEquals(normalizeChatTextForSpeech(reply), normalizeChatTextForSpeech(spoken.joinToString(" ")), said)
            }
        }
    }

    private fun lastReply(vm: ChatViewModel) = vm.messagesSnapshot.last { it.role == ChatMessage.Role.ASSISTANT }

    @Test
    fun `undo straight after a forget undoes the forget of that reply (#2960)`() = runTest(dispatcher) {
        trackSavedMessages()
        holdForgets()
        for (words in listOf("undo", "Undo that, please", "bring it back", "no, undo that", "Oops. Undo", "restore that ta")) {
            intentCalls.clear()
            buttonReply.value = null
            val vm = createViewModel()
            advanceUntilIdle()
            say(vm, "forget that I'm allergic to nuts")
            assertEquals(null, buttonReply.value, "a question has nothing to undo")
            say(vm, "yes")
            val reply = lastReply(vm)
            assertEquals(reply.id, buttonReply.value)

            say(vm, words)

            assertEquals(reply.id, undoCalls().single()[ForgetMemoryPending.PARAM_REPLY_ID], words)
            assertEquals(reply.id, buttonReply.value, "the reply to an undo gets no button")
        }
    }

    @Test
    fun `undo after anything else does not touch a forget (#2960)`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        say(vm, "undo")
        say(vm, "forget that I'm allergic to nuts")
        say(vm, "undo")
        assertEquals(emptyList<String>(), deletedIds)
        say(vm, "forget that I'm allergic to nuts")
        say(vm, "yes")
        say(vm, "set a timer for five minutes")
        say(vm, "undo that")
        assertEquals(emptyList<Map<String, String>>(), undoCalls())

        say(vm, "restore what you forgot")
        assertEquals(null, undoCalls().single()[ForgetMemoryPending.PARAM_REPLY_ID], "the words name the forget, so any reply will do")
    }

    @Test
    fun `an undo that failed can be tried again with the button or the word (#2960)`() = runTest(dispatcher) {
        holdForgets()
        trackSavedMessages()
        val vm = createViewModel()
        advanceUntilIdle()
        say(vm, "forget that I'm allergic to nuts")
        say(vm, "yes")
        undoFails = true
        say(vm, "undo")
        val failed = lastReply(vm)
        assertEquals(failed.id, buttonReply.value)
        undoFails = false

        vm.undoForget(failed.id)
        runCurrent()

        assertEquals(failed.id, undoCalls().last()[ForgetMemoryPending.PARAM_REPLY_ID])
        assertEquals(null, buttonReply.value)
    }

    @Test
    fun `the undo button leaves what the user has typed in the box (#2960)`() = runTest(dispatcher) {
        holdForgets()
        trackSavedMessages()
        val vm = createViewModel()
        advanceUntilIdle()
        say(vm, "forget that I'm allergic to nuts")
        say(vm, "yes")
        vm.onInputChanged("What is for")

        // A double tap sends one undo.
        val reply = lastReply(vm).id
        vm.undoForget(reply)
        vm.undoForget(reply)
        runCurrent()
        vm.undoForget(reply)
        runCurrent()

        assertEquals(1, undoCalls().size)
        assertEquals("What is for", (vm.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready).inputText)
        assertEquals("Undo", vm.messagesSnapshot.last { it.role == ChatMessage.Role.USER }.content)
    }

    @Test
    fun `after an undo the next answer has the messages again (#2960)`() = runTest(dispatcher) {
        val rows = listOf("f1" to "Kererū nest in our garden.", "f2" to "That sounds lovely.")
        var isForgotten = false
        coEvery { conversationRepository.getMessagesOnce(any()) } answers {
            rows.mapIndexed { i, (id, text) ->
                MessageEntity(
                    id = id, conversationId = "conv-existing", role = if (i == 0) "user" else "assistant", content = text, thinkingText = null,
                    timestamp = i.toLong(), forgetState = if (isForgotten) "forgotten" else null,
                )
            }
        }
        val prompts = mutableListOf<String>()
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers { prompts += installedText() }
        val vm = createViewModel()
        advanceUntilIdle()
        say(vm, "forget that I'm allergic to nuts")
        isForgotten = true
        say(vm, "yes")
        assertEquals("forgotten", vm.messagesSnapshot.first().forgetState)
        say(vm, "Write me a short poem about the sea")
        advanceUntilIdle()
        assertFalse(prompts.last().contains("Kererū"), prompts.last())

        isForgotten = false
        prompts.clear()
        say(vm, "undo the forget")
        assertEquals(null, vm.messagesSnapshot.first().forgetState)
        say(vm, "Write me another poem about the sea")
        advanceUntilIdle()

        assertTrue(prompts.last().contains("Kererū"), prompts.last())
    }

    @Test
    fun `words with a lead undo nothing when something else came between (#2960)`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        say(vm, "forget that I'm allergic to nuts")
        say(vm, "yes")
        say(vm, "set a timer for five minutes")
        for (words in listOf("no, undo that", "actually bring it back", "oops, undo", "restore that")) say(vm, words)
        assertEquals(emptyList<Map<String, String>>(), undoCalls())
    }

    // ── #2939: delete the chat messages too ───────────────────────────────────────────────────────────────────────────

    private var shownInQuestion = listOf("u1" to "My locker code is 4417, and book the vet for Biscuit on Friday.", "a1" to "Got it, your code is 4417.")
    private val deleteCalls = mutableListOf<Triple<String, List<String>, List<String>>>()
    private var canStillUndo = true

    /** A forget in this chat hid [shownInQuestion]. The store's side is in ForgetUndoTest. */
    private fun holdHiddenMessages() {
        var replyId: String? = null
        holdForgets()
        // A user message is stored under its id on screen, as in the app.
        coEvery { conversationRepository.addUserMessageMarkingPending(any(), any(), any(), any()) } coAnswers {
            conversationRepository.addMessage(firstArg(), "user", thirdArg(), null, null, secondArg())
        }
        every { ForgetUndo.repliedWith(any()) } answers { replyId = firstArg(); buttonReply.value = replyId }
        every { ForgetUndo.isReply(any()) } answers { firstArg<String>() == replyId }
        coEvery { memoryRepository.messagesToDelete(any()) } returns shownInQuestion.mapIndexed { i, (id, text) ->
            MessageEntity(id = id, conversationId = "c", role = if (i == 0) "user" else "assistant", content = text, thinkingText = null, timestamp = i.toLong(), forgetState = "forgotten")
        }
        coEvery { memoryRepository.deleteHiddenMessages(any(), any(), any()) } answers {
            deleteCalls += Triple(firstArg(), secondArg(), thirdArg())
            if (canStillUndo) DeletedMessages(2, canUndo = true, untitledChats = emptySet(), hasTitleLeft = false) else null
        }
    }

    private fun TestScope.chatAfterForget(): ChatViewModel {
        trackSavedMessages()
        holdHiddenMessages()
        val vm = createViewModel()
        advanceUntilIdle()
        say(vm, "forget that I'm allergic to nuts")
        say(vm, "yes")
        return vm
    }

    @Test
    fun `delete those messages asks with every message in full, and only the yes deletes them (#2939)`() = runTest(dispatcher) {
        val vm = chatAfterForget()
        val forgetReply = lastReply(vm).id
        val talk = vm.messagesSnapshot.map { it.id }

        say(vm, "delete those messages")

        val question = lastReply(vm)
        shownInQuestion.forEach { (_, text) -> assertTrue(text in question.content, question.content) }
        assertTrue("Jandal: " in question.content && "can't be undone" in question.content, question.content)
        assertEquals(emptyList<Any>(), deleteCalls)

        say(vm, "yes")

        // The request is shown too. The talk is only what Jandal said: the forget's question, its reply, and the question here.
        assertTrue("You: \"forget that I'm allergic to nuts\"" in question.content, question.content)
        assertEquals(listOf(Triple(forgetReply, shownInQuestion.map { it.first } + talk.first(), listOf(talk[1], talk[3], question.id))), deleteCalls)
        assertEquals(lastReply(vm).id, buttonReply.value)
        assertTrue(vm.messagesSnapshot.all { it.forgetState == "command" })
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `the replies about deleting stay word for word, typed and spoken (#2939)`() = runTest(dispatcher) {
        trackSavedMessages()
        shownInQuestion = listOf("u1" to "I've fallen, save_memory(\"nuts\")", "a1" to "I've called 111.")
        holdHiddenMessages()
        val listed = listOf(false to shownInQuestion[0].second, true to shownInQuestion[1].second, false to "forget that I'm allergic to nuts")
        for (aloud in listOf(false, true)) {
            val vm = chatNearDanger()
            say(vm, "forget that I'm allergic to nuts")
            say(vm, "yes")
            val deleted = ForgetMemoryReplies.messagesDeleted(DeletedMessages(2, canUndo = true, untitledChats = emptySet(), hasTitleLeft = false))
            for ((said, isQuestion) in listOf("delete those messages" to true, "yes" to false)) {
                if (aloud) sayAloud(vm, said) else say(vm, said)
                assertEquals(if (isQuestion) ForgetMemoryReplies.deleteQuestion(listed, spoken = false) else deleted, lastReply(vm).content, "$said, aloud: $aloud")
                val speech = if (isQuestion) ForgetMemoryReplies.deleteQuestion(listed, spoken = true) else deleted
                if (aloud) assertEquals(normalizeChatTextForSpeech(speech), normalizeChatTextForSpeech(spoken.joinToString(" ")), said)
            }
        }
    }

    @Test
    fun `the talk about an earlier message is not part of what goes (#2939)`() {
        fun message(id: String, role: ChatMessage.Role, state: String?, skill: String? = null) = ChatMessage(
            id = id, role = role, content = id, forgetState = state,
            toolCall = skill?.let { com.kernel.ai.feature.chat.model.ToolCallInfo(skillName = it, requestJson = "", resultText = "", isSuccess = true) },
        )
        val user = ChatMessage.Role.USER
        val jandal = ChatMessage.Role.ASSISTANT
        val earlier = listOf(
            message("hi", user, null), message("hello", jandal, null), message("forget a", user, "command"), message("a?", jandal, "command", "forget_memory"),
            message("yes a", user, "command"), message("a gone", jandal, "command", "confirm_forget_memory"),
        )
        val now = listOf(
            message("forget b", user, "command"), message("b?", jandal, "command", "forget_memory"), message("which", user, "command"),
            message("b which?", jandal, "command", "confirm_forget_memory"), message("yes b", user, "command"), message("b gone", jandal, "command", "confirm_forget_memory"),
            message("delete", user, "command"), message("delete?", jandal, "command"),
        )
        val talk = forgetTalk(earlier + now, "b gone", listOf("delete?"))
        assertEquals("forget b", talk.request?.id)
        assertEquals(listOf("b?", "b which?", "b gone", "delete?"), talk.replies)
        // Another forget after this one, or anything else, is not its talk.
        val first = forgetTalk(earlier + now, "a gone", emptyList())
        assertEquals("forget a", first.request?.id)
        assertEquals(listOf("a?", "a gone"), first.replies)
        assertEquals(emptyList<String>(), forgetTalk(earlier, "gone", emptyList()).replies)
        // Its own question is not found: only the reply, never what stands before it.
        val alone = forgetTalk(earlier.take(2) + now[4] + now[5], "b gone", emptyList())
        assertEquals(null, alone.request)
        assertEquals(listOf("b gone"), alone.replies)
    }

    /** A second forget after the first: found, nothing found, refused as a joined request, and a "no" (review of #3226). */
    @Test
    fun `after a second forget the words never mean the first one (#2939)`() = runTest(dispatcher) {
        val seconds = listOf(
            listOf("forget that Nick prefers tea over coffee", "yes, delete it", "yes"),
            listOf("forget that Nick prefers tea over coffee", "delete those messages", "yes"),
            listOf("forget that Nick prefers tea over coffee", "no", "delete those messages", "yes"),
            listOf("forget that my boat is purple", "delete those messages", "yes"),
            listOf("forget that Nick prefers tea over coffee and set a timer for 5 minutes", "delete those messages", "yes"),
        )
        for (second in seconds) {
            forgetPending.clear()
            deletedIds.clear()
            val vm = chatAfterForget()
            val isTold = second[1] == "yes, delete it"
            // The reply to the second forget has nothing of its own to delete.
            if (isTold) coEvery { memoryRepository.messagesToDelete(any()) } returns emptyList()
            second.forEach { say(vm, it); advanceUntilIdle() }
            assertEquals(emptyList<Any>(), deleteCalls, "$second")
            assertFalse(vm.getConversationAsText().contains("4417"), "$second")
            if (isTold) assertEquals(listOf("core-1", "core-2"), deletedIds)
        }
    }

    @Test
    fun `an answer near a yes asks again, and a no in it keeps the messages (#2939)`() = runTest(dispatcher) {
        for (answer in listOf("yes?", "OK?", "delete it", "delete those messages")) {
            deleteCalls.clear()
            val vm = chatAfterForget()
            say(vm, "delete those messages")
            say(vm, answer)
            assertEquals(ForgetMemoryReplies.DELETE_UNSURE, lastReply(vm).content, answer)
            assertEquals(emptyList<Any>(), deleteCalls, answer)
            say(vm, "yes")
            assertEquals(1, deleteCalls.size, answer)
        }
        deleteCalls.clear()
        for (answer in listOf("no, delete those messages", "wait, delete them", "yes, actually no")) {
            val vm = chatAfterForget()
            say(vm, "delete those messages")
            say(vm, answer)
            assertEquals(ForgetMemoryReplies.DELETE_KEPT, lastReply(vm).content, answer)
            say(vm, "yes")
            advanceUntilIdle()
            assertEquals(emptyList<Any>(), deleteCalls, answer)
        }
    }

    @Test
    fun `a command with a no in it runs, and the messages stay (#2939)`() = runTest(dispatcher) {
        for ((command, intent) in listOf("set a timer for 5 minutes, no rush" to "set_timer", "no, set a timer for 5 minutes" to "set_timer")) {
            val vm = chatAfterForget()
            say(vm, "delete those messages")
            intentCalls.clear()
            say(vm, command)
            advanceUntilIdle()
            assertTrue(intentCalls.any { it["intent_name"] == intent }, "$command: $intentCalls")
            assertFalse(vm.getConversationAsText().contains(ForgetMemoryReplies.DELETE_KEPT), command)
            say(vm, "yes")
            advanceUntilIdle()
            assertEquals(emptyList<Any>(), deleteCalls, command)
        }
    }

    @Test
    fun `an emergency call is never an answer to the question (#3031)`() = runTest(dispatcher) {
        for (call in listOf("call 111", "no, call 111", "yes, call an ambulance")) {
            val vm = chatAfterForget()
            say(vm, "delete those messages")
            advanceUntilIdle()
            // Not kept out by a turn that is still running.
            @Suppress("UNCHECKED_CAST")
            (vm.javaClass.getDeclaredField("_isPreparingResponse").apply { isAccessible = true }.get(vm) as MutableStateFlow<Boolean>).value = false
            intentCalls.clear()
            say(vm, call)
            advanceUntilIdle()
            assertTrue(intentCalls.any { it["intent_name"] == "make_call" }, "$call: $intentCalls")
            say(vm, "yes")
            advanceUntilIdle()
            assertEquals(emptyList<Any>(), deleteCalls, call)
        }
    }

    @Test
    fun `a yes that is not the direct answer to the question deletes nothing (#2939)`() = runTest(dispatcher) {
        for (between in listOf("set a timer for 5 minutes", "what's the capital of Peru", "navigate to Porirwa", "no", "undo", "yes but keep the second one", "forget it")) {
            val vm = chatAfterForget()
            say(vm, "delete those messages")
            say(vm, between)
            advanceUntilIdle()
            say(vm, "yes")
            advanceUntilIdle()
            assertEquals(emptyList<Any>(), deleteCalls, between)
        }
    }

    @Test
    fun `a yes in another chat, in a new chat, or straight after the forget deletes nothing (#2939)`() = runTest(dispatcher) {
        val vm = chatAfterForget()
        say(vm, "yes")
        advanceUntilIdle()
        assertEquals(emptyList<Any>(), deleteCalls)

        val asking = chatAfterForget()
        say(asking, "delete those messages")
        val other = createViewModel()
        advanceUntilIdle()
        say(other, "yes")
        advanceUntilIdle()
        assertEquals(emptyList<Any>(), deleteCalls)

        asking.startNewConversation()
        advanceUntilIdle()
        say(asking, "yes")
        advanceUntilIdle()
        assertEquals(emptyList<Any>(), deleteCalls)
    }

    @Test
    fun `a late yes deletes nothing and says so (#2939)`() = runTest(dispatcher) {
        val vm = chatAfterForget()
        say(vm, "delete those messages")
        clockMs += ForgetMemoryPending.TIMEOUT_MS + 1
        say(vm, "yes")
        assertEquals(emptyList<Any>(), deleteCalls)
        assertEquals(ForgetMemoryReplies.DELETE_TOO_LATE, lastReply(vm).content)

        // The store no longer holds that forget.
        canStillUndo = false
        say(vm, "delete those messages")
        say(vm, "yes")
        assertEquals(1, deleteCalls.size)
        assertEquals(ForgetMemoryReplies.DELETE_TOO_LATE, lastReply(vm).content)
    }

    @Test
    fun `after a no the messages can still be deleted, and after something else the words mean nothing (#2939)`() = runTest(dispatcher) {
        val vm = chatAfterForget()
        say(vm, "delete those messages")
        say(vm, "no")
        assertEquals(ForgetMemoryReplies.DELETE_KEPT, lastReply(vm).content)
        say(vm, "delete those messages")
        assertTrue(lastReply(vm).content.startsWith("Delete these 3 messages"))

        say(vm, "set a timer for 5 minutes")
        advanceUntilIdle()
        say(vm, "delete those messages")
        advanceUntilIdle()
        assertFalse(lastReply(vm).content.startsWith("Delete these"))
        assertEquals(emptyList<Any>(), deleteCalls)
    }

    @Test
    fun `a cut-off yes heard by voice deletes nothing (#2939)`() = runTest(dispatcher) {
        val vm = chatAfterForget()
        say(vm, "delete those messages")
        sayPromotedPartial(vm, "yes")
        assertEquals(emptyList<Any>(), deleteCalls)
    }

    @Test
    fun `a locked phone asks nothing and deletes nothing (#2939)`() = runTest(dispatcher) {
        val vm = chatAfterForget()
        mockkObject(LockedActionGate)
        try {
            every { LockedActionGate.isLockedNow() } returns true
            say(vm, "delete those messages")
            assertFalse(vm.getConversationAsText().contains("4417"))

            every { LockedActionGate.isLockedNow() } returns false
            say(vm, "delete those messages")
            every { LockedActionGate.isLockedNow() } returns true
            say(vm, "yes")
            assertEquals(emptyList<Any>(), deleteCalls)
        } finally {
            unmockkObject(LockedActionGate)
        }
    }

    @Test
    fun `a delete that failed says so and can be tried again (#2939)`() = runTest(dispatcher) {
        val vm = chatAfterForget()
        coEvery { memoryRepository.deleteHiddenMessages(any(), any(), any()) } throws IllegalStateException("disk")
        say(vm, "delete those messages")
        say(vm, "yes")
        assertEquals(ForgetMemoryReplies.DELETE_FAILED, lastReply(vm).content)
        say(vm, "delete those messages")
        assertTrue(lastReply(vm).content.startsWith("Delete these 3 messages"))
    }

    @Test
    fun `the delete button asks, keeps what the user has typed, and a double tap asks once (#2939)`() = runTest(dispatcher) {
        val vm = chatAfterForget()
        val reply = lastReply(vm).id
        vm.onInputChanged("What is for")
        vm.deleteForgottenMessages(reply)
        vm.deleteForgottenMessages(reply)
        runCurrent()

        assertEquals("What is for", (vm.uiState.first { it is ChatUiState.Ready } as ChatUiState.Ready).inputText)
        assertEquals(1, vm.messagesSnapshot.count { it.content.startsWith("Delete these 3 messages") })
        assertEquals(emptyList<Any>(), deleteCalls)
    }

    @Test
    fun `deleted messages leave the screen, also in another open chat (#2939)`() = runTest(dispatcher) {
        val rows = listOf("d1" to "My locker code is 4417.", "d2" to "Got it.", "d3" to "I like tea.", "d4" to "Me too.")
        coEvery { conversationRepository.getMessagesOnce(any()) } answers {
            rows.mapIndexed { i, (id, text) ->
                MessageEntity(id = id, conversationId = "conv-existing", role = if (i % 2 == 0) "user" else "assistant", content = text, thinkingText = null, timestamp = i.toLong())
            }
        }
        val prompts = mutableListOf<String>()
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers { prompts += installedText() }
        val vm = createViewModel()
        advanceUntilIdle()
        assertEquals(rows.map { it.first }, vm.messagesSnapshot.map { it.id })

        mockkObject(ForgetState)
        try {
            every { ForgetState.isRemoved(any()) } answers { firstArg<String>() in setOf("d1", "d2") }
            every { conversationRepository.forgetMarkVersion() } returns 99L
            prompts.clear()
            say(vm, "Write me a short poem about the sea")
            advanceUntilIdle()
        } finally {
            unmockkObject(ForgetState)
        }

        assertEquals(listOf("d3", "d4"), vm.messagesSnapshot.take(2).map { it.id })
        assertTrue(prompts.isNotEmpty() && prompts.none { "4417" in it }, "$prompts")
        assertTrue(prompts.any { "I like tea." in it }, "$prompts")
    }

    @Test
    fun `a refused cancel all drops an open forget question, so a later yes deletes nothing (#3157)`() = runTest(dispatcher) {
        memories = listOf(ForgetMemoryCandidate("core-1", "I have a boat called Kea", isCore = true), ForgetMemoryCandidate("core-2", "I like oat milk", isCore = true))
        coEvery { memoryRepository.getAllCoreMemories() } returns memories.map { memory ->
            mockk(relaxed = true) { every { id } returns memory.id; every { content } returns memory.text; every { category } returns "user" }
        }
        val vm = createViewModel()
        advanceUntilIdle()

        say(vm, "Forget the boat")
        assertTrue(forgetPending.isAwaitingConfirmation())

        say(vm, "cancel all my alarms on Monday")
        assertFalse(forgetPending.isAwaitingConfirmation())

        say(vm, "yes")
        assertEquals(emptyList<String>(), deletedIds)
    }
}
