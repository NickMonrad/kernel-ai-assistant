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
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.IntentRecoveryOrchestrator
import com.kernel.ai.core.skills.intent.PlaceDidYouMeanSuggester
import com.kernel.ai.core.skills.intent.PlaceQuestionOffers
import com.kernel.ai.core.skills.intent.PlaceSuggestion
import com.kernel.ai.core.skills.intent.lookupMissQuestion
import com.kernel.ai.core.skills.mealplan.MealPlannerCoordinator
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_CONFIRM
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_ID
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_LIST
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_OPTIONS
import com.kernel.ai.core.skills.slot.ContactChoiceOption
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_NAME
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_ASKED_AT
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_SLOT
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotSpec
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
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.slot
import io.mockk.spyk
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #2079 typed chat path for the "Did you mean <place>?" question. The suggester is mocked: these tests
 * cover the ViewModel's ask, yes, no, drop and fall-through logic. Matcher behaviour is in core/skills.
 *
 * The matcher runs on Dispatchers.Default (real time), so the helpers pump the test scheduler without
 * advancing virtual time; the question's bound is virtual and only the fall-through tests advance it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatContactChoiceTest {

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
    private val slotFillerManager: SlotFillerManager = SlotFillerManager(IntentContractRegistry())
    private val slotValidationRegistry: SlotValidationRegistry = SlotValidationRegistry()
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

    /** The router under test. A test swaps in a spy to give a classifier offer that needs a yes. */
    private var router: QuickIntentRouter = QuickIntentRouter()

    private val runIntentCalls = mutableListOf<SkillCall>()
    private val runIntentSkill = object : Skill {
        override val name = "run_intent"
        override val description = "Run intent"
        override val schema = SkillSchema()

        override suspend fun execute(call: SkillCall): SkillResult {
            runIntentCalls += call
            return SkillResult.DirectReply("Done.")
        }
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
        runIntentCalls.clear()
        router = QuickIntentRouter()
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


        every { skillRegistry.get("navigate_to") } returns navigateSkill
        every { skillRegistry.get("run_intent") } returns runIntentSkill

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
    }

    private fun createViewModel(): ChatViewModel = ChatViewModel(
        savedStateHandle = SavedStateHandle(mapOf("conversationId" to "conv-existing")),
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

    private fun destinations() = navigateRuns.map { it.arguments["destination"] }

    private fun runIntentNames() = runIntentCalls.map { it.arguments["intent_name"] }

    // ── #2980: "Did you mean Mary Smith?" in chat. Made-up names; no call is placed. ──

    private val smsRuns = mutableListOf<SkillCall>()
    private var capabilityOnYes = false
    private val smsSkill = object : Skill {
        override val name = "send_sms"
        override val description = "Send SMS"
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult {
            smsRuns += call
            if (call.arguments[CONTACT_CHOICE_CONFIRM] != null && call.arguments[CONTACT_CHOICE_ID] == null) {
                // A name the user gave: asked as "Did you mean Tom Hale?", never run at once (review r3 H2).
                return SkillResult.SlotQuestion(
                    PendingSlotRequest(
                        intentName = "send_sms",
                        existingParams = call.arguments - CONTACT_CHOICE_CONFIRM + mapOf(
                            CONTACT_CHOICE_ID to "9",
                            CONTACT_CHOICE_NAME to call.arguments["contact"].orEmpty(),
                            CONTACT_CHOICE_ASKED_AT to java.time.LocalDateTime.now().toString(),
                        ),
                        missingSlot = SlotSpec(CONTACT_CHOICE_SLOT, "Did you mean {contact_choice_name}?"),
                    ),
                )
            }
            if (capabilityOnYes && call.arguments[CONTACT_CHOICE_ID] != null) {
                return SkillResult.CapabilityRequired(
                    capabilityKey = CapabilityKey.ContactLookup,
                    skillName = "send_sms",
                    contextParams = mapOf("contact" to "Mary Smith"),
                )
            }
            return if (call.arguments[CONTACT_CHOICE_ID] == null && call.arguments["contact"] == "Mark Smith") {
                SkillResult.SlotQuestion(
                    PendingSlotRequest(
                        intentName = "send_sms",
                        existingParams = call.arguments + mapOf(
                            CONTACT_CHOICE_ID to "7",
                            CONTACT_CHOICE_NAME to "Mary Smith",
                            CONTACT_CHOICE_ASKED_AT to java.time.LocalDateTime.now().toString(),
                        ),
                        missingSlot = SlotSpec(CONTACT_CHOICE_SLOT, "Did you mean {contact_choice_name}?"),
                    ),
                )
            } else {
                SkillResult.DirectReply("SMS composer opened.")
            }
        }
    }

    private fun stubSmsRoute() {
        router = spyk(QuickIntentRouter())
        every { skillRegistry.get("send_sms") } returns smsSkill
        every { router.route("text Mark Smith hi") } returns QuickIntentRouter.RouteResult.RegexMatch(
            QuickIntentRouter.MatchedIntent(
                intentName = "send_sms",
                params = mapOf("contact" to "Mark Smith", "message" to "hi"),
            ),
        )
    }

    @Test
    fun `a close match asks in chat and sends nothing`() = runTest(dispatcher) {
        stubSmsRoute()
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "text Mark Smith hi")
        advanceUntilIdle()

        assertTrue(vm.getConversationAsText().contains("Did you mean Mary Smith?"), vm.getConversationAsText())
        assertEquals(1, smsRuns.size)
        coVerify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `yes in chat sends once, to the bound contact id`() = runTest(dispatcher) {
        stubSmsRoute()
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "text Mark Smith hi")
        advanceUntilIdle()

        send(vm, "yes")
        advanceUntilIdle()

        assertEquals(listOf<Any?>("7"), smsRuns.drop(1).map { it.arguments[CONTACT_CHOICE_ID] })
        coVerify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `no in chat sends nothing`() = runTest(dispatcher) {
        stubSmsRoute()
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "text Mark Smith hi")
        advanceUntilIdle()

        send(vm, "no")
        advanceUntilIdle()

        assertEquals(1, smsRuns.size)
    }

    @Test
    fun `a new name in chat asks Did you mean Tom Hale, and its echo calls nobody`() = runTest(dispatcher) {
        stubSmsRoute()
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "text Mark Smith hi")
        advanceUntilIdle()

        send(vm, "Tom Hale")
        advanceUntilIdle()

        val last = smsRuns.last()
        assertEquals("true", last.arguments[CONTACT_CHOICE_CONFIRM])
        assertNull(last.arguments[CONTACT_CHOICE_ID])
        assertTrue(vm.getConversationAsText().contains("Did you mean Tom Hale?"), vm.getConversationAsText())

        val runs = smsRuns.size
        send(vm, "Did you mean Tom Hale")
        advanceUntilIdle()
        assertEquals(runs, smsRuns.size)
    }

    /** Review r3 item 4: a yes whose skill needs a permission gets the permission card, not "Something went wrong." */
    @Test
    fun `a yes that needs a permission in chat shows the permission card (review r3 item 4)`() = runTest(dispatcher) {
        stubSmsRoute()
        capabilityOnYes = true
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "text Mark Smith hi")
        advanceUntilIdle()

        send(vm, "yes")
        advanceUntilIdle()

        assertFalse(vm.getConversationAsText().contains("Something went wrong."), vm.getConversationAsText())
    }

    // ── #2980: a locked phone. The gate holds the action; the name is said only when the setting allows it. ──

    @AfterEach
    fun resetLockGate() {
        LockedActionGate.install(locked = { false }, optIn = { false })
    }

    @Test
    fun `locked with the setting off gives no name and runs nothing`() = runTest(dispatcher) {
        LockedActionGate.install(locked = { true }, optIn = { false })
        stubSmsRoute()
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "text Mark Smith hi")
        advanceUntilIdle()

        assertEquals(0, smsRuns.size)
        assertTrue(!vm.getConversationAsText().contains("Did you mean"), vm.getConversationAsText())
    }

    @Test
    fun `locked with the setting on, a close match asks again through the gate, and a second yes dials the bound id`() = runTest(dispatcher) {
        LockedActionGate.install(locked = { true }, optIn = { true })
        stubSmsRoute()
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "text Mark Smith hi")
        advanceUntilIdle()
        assertEquals(0, smsRuns.size)

        send(vm, "yes")
        advanceUntilIdle()
        // The yes ran the said name once (the skill answered with the question); nothing is sent yet.
        assertEquals(1, smsRuns.size)
        assertTrue(vm.getConversationAsText().contains("Text Mary Smith"), vm.getConversationAsText())

        send(vm, "yes")
        advanceUntilIdle()
        assertEquals(listOf<Any?>("7"), smsRuns.drop(1).map { it.arguments[CONTACT_CHOICE_ID] })
    }

    /**
     * Review r1 H1: a locked yes re-runs the held call through run_intent. The real handler's question has no intent_name,
     * so the re-run must take the held call's arguments and add the question's params, or run_intent refuses it.
     */
    @Test
    fun `a locked run_intent close match re-runs with intent_name and then dials the bound id`() = runTest(dispatcher) {
        LockedActionGate.install(locked = { true }, optIn = { true })
        val runIntentRuns = mutableListOf<SkillCall>()
        val runIntentWithQuestion = object : Skill {
            override val name = "run_intent"
            override val description = "Run intent"
            override val schema = SkillSchema()

            override suspend fun execute(call: SkillCall): SkillResult {
                runIntentRuns += call
                if (call.arguments["intent_name"] != "send_sms") return SkillResult.Failure("run_intent", "no intent_name")
                if (call.arguments[CONTACT_CHOICE_ID] == null) {
                    // The handler's question: the said params and the bound id, with no intent_name.
                    val params = mapOf(
                        "contact" to "Mark Smith",
                        "message" to "hi",
                        CONTACT_CHOICE_ID to "7",
                        CONTACT_CHOICE_NAME to "Mary Smith",
                    )
                    return SkillResult.SlotQuestion(
                        com.kernel.ai.core.skills.slot.PendingSlotRequest(
                            intentName = "send_sms",
                            existingParams = params,
                            missingSlot = com.kernel.ai.core.skills.slot.SlotSpec(
                                name = CONTACT_CHOICE_SLOT,
                                promptTemplate = "Did you mean {$CONTACT_CHOICE_NAME}?",
                            ),
                        ),
                    )
                }
                return SkillResult.Success("sent to Mary Smith")
            }
        }
        every { skillRegistry.get("run_intent") } returns runIntentWithQuestion
        router = spyk(QuickIntentRouter())
        every { router.route("text Mark Smith hi") } returns QuickIntentRouter.RouteResult.RegexMatch(
            QuickIntentRouter.MatchedIntent(
                intentName = "run_intent",
                params = mapOf("intent_name" to "send_sms", "contact" to "Mark Smith", "message" to "hi"),
            ),
        )
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "text Mark Smith hi")
        advanceUntilIdle()
        send(vm, "yes")
        advanceUntilIdle()
        // The re-run asks through the gate again on a locked phone; the second yes dials the bound id.
        send(vm, "yes")
        advanceUntilIdle()

        // Call 1 is the first yes (the question). The re-run is held by the gate, so only the second yes runs call 2.
        assertEquals(2, runIntentRuns.size)
        assertEquals("send_sms", runIntentRuns.last().arguments["intent_name"])
        assertEquals("7", runIntentRuns.last().arguments[CONTACT_CHOICE_ID])
        assertTrue(vm.getConversationAsText().contains("sent to Mary Smith"), vm.getConversationAsText())
    }

    /**
     * Review r1 M1 / H3: a command the router recognises ends an open did-you-mean question. The command runs, and a
     * later yes does not dial the bound contact.
     */
    @Test
    fun `a typed command ends an open did-you-mean question, runs, and a later yes dials nobody`() = runTest(dispatcher) {
        stubSmsRoute()
        val torchRuns = mutableListOf<SkillCall>()
        val torch = object : Skill {
            override val name = "toggle_flashlight"
            override val description = "Torch"
            override val schema = SkillSchema()

            override suspend fun execute(call: SkillCall): SkillResult {
                torchRuns += call
                return SkillResult.DirectReply("Torch on.")
            }
        }
        every { skillRegistry.get("toggle_flashlight") } returns torch
        every { router.route("turn on the torch") } returns QuickIntentRouter.RouteResult.RegexMatch(
            QuickIntentRouter.MatchedIntent("toggle_flashlight", mapOf("state" to "on")),
        )
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "text Mark Smith hi")
        advanceUntilIdle()
        assertTrue(vm.getConversationAsText().contains("Did you mean Mary Smith?"), vm.getConversationAsText())

        send(vm, "turn on the torch")
        advanceUntilIdle()
        assertEquals(1, torchRuns.size)
        assertTrue(vm.getConversationAsText().contains("Torch on."), vm.getConversationAsText())

        send(vm, "yes")
        advanceUntilIdle()
        // The question ran the said name once; the later yes found no open question, so nothing was dialled.
        assertEquals(1, smsRuns.size)
    }

    /** #3022 and #3125 beside #2994, real router: a taken back command or a call for help ends the question; a later yes texts nobody. */
    @Test
    fun `a taken back command or a call for help ends an open did-you-mean question`() = runTest(dispatcher) {
        stubSmsRoute()
        val calls = mutableListOf<SkillCall>()
        val callSkill = object : Skill {
            override val name = "make_call"
            override val description = "Call"
            override val schema = SkillSchema()

            override suspend fun execute(call: SkillCall): SkillResult {
                calls += call
                return SkillResult.DirectReply("Press call to ring 111.")
            }
        }
        every { skillRegistry.get("make_call") } returns callSkill
        val vm = createViewModel()
        advanceUntilIdle()

        for ((reply, callsAfter) in listOf("Delete all my alarms. No, don't." to 0, "call the police" to 1)) {
            smsRuns.clear()
            send(vm, "text Mark Smith hi")
            advanceUntilIdle()
            assertEquals(CONTACT_CHOICE_SLOT, slotFillerManager.pendingRequest?.missingSlot?.name, reply)

            send(vm, reply)
            advanceUntilIdle()
            assertNull(slotFillerManager.pendingRequest, reply)
            assertEquals(callsAfter, calls.size, reply)

            send(vm, "yes")
            advanceUntilIdle()
            assertEquals(1, smsRuns.size, reply)
        }
    }

    /** The lock state the gate reads; the H2 tests change it between turns. */
    private var phoneLocked = false

    /**
     * A real RunIntentSkill over a stubbed NativeIntentHandler. The said name asks "Did you mean Mary Smith?" (the
     * handler's question shape: no intent_name in its params). A call with the bound id 7 reaches Mary.
     */
    private fun stubRealRunIntentOverHandler(handlerCalls: MutableList<Map<String, String>>) {
        val handler = mockk<com.kernel.ai.core.skills.natives.NativeIntentHandler>()
        coEvery { handler.handle(any(), any(), any(), any()) } answers {
            val params = secondArg<Map<String, String>>()
            handlerCalls += params
            when {
                params[CONTACT_CHOICE_ID] == "7" -> SkillResult.DirectReply("Done for Mary Smith.")
                params[CONTACT_CHOICE_ID] == null && params["contact"] == "Mark Smith" -> SkillResult.SlotQuestion(
                    com.kernel.ai.core.skills.slot.PendingSlotRequest(
                        intentName = firstArg<String>(),
                        existingParams = params + mapOf(CONTACT_CHOICE_ID to "7", CONTACT_CHOICE_NAME to "Mary Smith"),
                        missingSlot = com.kernel.ai.core.skills.slot.SlotSpec(
                            name = CONTACT_CHOICE_SLOT,
                            promptTemplate = "Did you mean {$CONTACT_CHOICE_NAME}?",
                        ),
                    ),
                )
                else -> SkillResult.Failure("run_intent", "unexpected call")
            }
        }
        // Production reaches make_call and send_sms only through run_intent; the relaxed registry must not answer for them.
        every { skillRegistry.get(any()) } returns null
        every { skillRegistry.get("run_intent") } returns com.kernel.ai.core.skills.RunIntentSkill(handler)
        router = spyk(QuickIntentRouter())
        every { router.route(H2_PHRASE) } returns QuickIntentRouter.RouteResult.RegexMatch(
            QuickIntentRouter.MatchedIntent(
                intentName = "run_intent",
                params = mapOf("intent_name" to h2Intent, "contact" to "Mark Smith") + h2Extra,
            ),
        )
    }

    private var h2Phrase = ""
    private var h2Intent = ""
    private var h2Extra: Map<String, String> = emptyMap()
    private val H2_PHRASE: String get() = h2Phrase

    /**
     * Runs one lock scenario. [between] sets the phone state before each reply: [steps] are the replies, in order.
     * Whatever the lock state, the first yes never reaches Mary, and Mary is reached exactly once, by the last yes.
     */
    private fun runLockScenario(
        phrase: String,
        intent: String,
        extra: Map<String, String>,
        lockedAtStart: Boolean,
        between: (step: Int) -> Unit,
        steps: List<String>,
    ) = runTest(dispatcher) {
        LockedActionGate.cancelPending()
        LockedActionGate.beginTurn("h2")
        h2Phrase = phrase; h2Intent = intent; h2Extra = extra
        phoneLocked = lockedAtStart
        LockedActionGate.install(locked = { phoneLocked }, optIn = { true })
        val calls = mutableListOf<Map<String, String>>()
        stubRealRunIntentOverHandler(calls)
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, phrase)
        advanceUntilIdle()
        steps.forEachIndexed { i, text ->
            between(i)
            send(vm, text)
            advanceUntilIdle()
            if (i == 0) {
                assertFalse(vm.getConversationAsText().contains("Done for Mary Smith."), "the first yes dialled Mary")
            }
        }
        assertTrue(vm.getConversationAsText().contains("Done for Mary Smith."), vm.getConversationAsText())
        assertEquals(1, calls.count { it[CONTACT_CHOICE_ID] == "7" })
        LockedActionGate.install(locked = { false }, optIn = { false })
    }

    // H2 scenario 1: locked all the way. The re-run is held, and the second yes is the one that dials Mary.
    @Test fun `H2 locked all the way asks about Mary before calling, for a call`() = runLockScenario(
        "call Mark Smith", "make_call", emptyMap(), lockedAtStart = true, between = { _ -> },
        steps = listOf("yes", "yes"),
    )
    @Test fun `H2 locked all the way asks about Mary before texting, for a text`() = runLockScenario(
        "text Mark Smith hi", "send_sms", mapOf("message" to "hi"), lockedAtStart = true, between = { _ -> },
        steps = listOf("yes", "yes"),
    )

    // H2 scenario 2: unlocked before the first yes. The re-run opens the normal did-you-mean question; only its yes calls.
    @Test fun `H2 unlocked before the first yes asks Did you mean Mary, for a call`() = runLockScenario(
        "call Mark Smith", "make_call", emptyMap(), lockedAtStart = true, between = { i -> if (i == 0) phoneLocked = false },
        steps = listOf("yes", "yes"),
    )
    @Test fun `H2 unlocked before the first yes asks Did you mean Mary, for a text`() = runLockScenario(
        "text Mark Smith hi", "send_sms", mapOf("message" to "hi"), lockedAtStart = true, between = { i -> if (i == 0) phoneLocked = false },
        steps = listOf("yes", "yes"),
    )

    // H2 scenario 3: unlocked between the first and second yes. The held yes named Mary, so the call runs.
    @Test fun `H2 unlocked between the first and second yes dials Mary, for a call`() = runLockScenario(
        "call Mark Smith", "make_call", emptyMap(), lockedAtStart = true, between = { i -> if (i == 1) phoneLocked = false },
        steps = listOf("yes", "yes"),
    )
    @Test fun `H2 unlocked between the first and second yes dials Mary, for a text`() = runLockScenario(
        "text Mark Smith hi", "send_sms", mapOf("message" to "hi"), lockedAtStart = true, between = { i -> if (i == 1) phoneLocked = false },
        steps = listOf("yes", "yes"),
    )

    // H2 scenario 4: locked again before the last yes. The completed did-you-mean yes is held by the gate for Mary.
    @Test fun `H2 locked again before the last yes is held for Mary, for a call`() = runLockScenario(
        "call Mark Smith", "make_call", emptyMap(), lockedAtStart = false, between = { i -> if (i == 0) phoneLocked = true },
        steps = listOf("yes", "yes"),
    )
    @Test fun `H2 locked again before the last yes is held for Mary, for a text`() = runLockScenario(
        "text Mark Smith hi", "send_sms", mapOf("message" to "hi"), lockedAtStart = false, between = { i -> if (i == 0) phoneLocked = true },
        steps = listOf("yes", "yes"),
    )

    private fun awaitText(vm: ChatViewModel, expected: String) {
        repeat(300) {
            if (vm.getConversationAsText().contains(expected)) return
            dispatcher.scheduler.advanceUntilIdle()
            Thread.sleep(10)
        }
        fail<Unit>("no reply containing '$expected'; conversation: ${vm.getConversationAsText()}")
    }

    /** Review H3: a place question replaces an open call question; the yes runs the place, and nobody is called. */
    @Test
    fun `H3 a place question ends an open call question, and its yes navigates and calls nobody`() = runTest(dispatcher) {
        LockedActionGate.install(locked = { false }, optIn = { false })
        val calls = mutableListOf<Map<String, String>>()
        stubRealRunIntentOverHandler(calls)
        h2Phrase = "call Mark Smith"; h2Intent = "make_call"; h2Extra = emptyMap()
        every { router.route("call Mark Smith") } returns QuickIntentRouter.RouteResult.RegexMatch(
            QuickIntentRouter.MatchedIntent("run_intent", mapOf("intent_name" to "make_call", "contact" to "Mark Smith")),
        )
        every { skillRegistry.get("navigate_to") } returns navigateSkill
        every { suggester.suggest(any()) } returns null
        every { suggester.suggest("Porirwa") } returns com.kernel.ai.core.skills.intent.PlaceSuggestion("Porirua", 0..6)
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "call Mark Smith")
        advanceUntilIdle()
        assertTrue(vm.getConversationAsText().contains("Did you mean Mary Smith?"), vm.getConversationAsText())

        send(vm, "navigate to Porirwa")
        // The place matcher answers on its own thread, so the question is awaited, as the place tests do.
        awaitText(vm, "Did you mean Porirua?")

        send(vm, "yes")
        advanceUntilIdle()
        assertEquals(listOf<Any?>("Porirua"), navigateRuns.map { it.arguments["destination"] })
        assertTrue(calls.none { it[CONTACT_CHOICE_ID] == "7" }, "nobody was called through the Mary id")
    }

    /**
     * Review H5: a recovery confirmation (the orchestrator asked "Call Mark Smith?") whose yes opens the did-you-mean
     * question. The question is the only reply, and the model is not run after it.
     */
    @Test
    fun `H5 a recovery yes that opens a did-you-mean question gives one reply and no model call`() = runTest(dispatcher) {
        LockedActionGate.install(locked = { false }, optIn = { false })
        val calls = mutableListOf<Map<String, String>>()
        h2Phrase = "could you ring Mark Smith for me"; h2Intent = "make_call"; h2Extra = emptyMap()
        stubRealRunIntentOverHandler(calls)
        every { router.route("could you ring Mark Smith for me") } returns QuickIntentRouter.RouteResult.FallThrough(
            input = "could you ring Mark Smith for me",
            bestGuess = QuickIntentRouter.MatchedIntent("make_call", mapOf("contact" to "Mark Smith")),
            bestConfidence = 0.9f,
        )
        coEvery { intentRecoveryOrchestrator.recover(any(), any(), any()) } returns
            com.kernel.ai.core.skills.intent.RecoveryResult.AskConfirmation(
                intentName = "make_call",
                params = mapOf("contact" to "Mark Smith"),
                message = "Call Mark Smith?",
            )
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "could you ring Mark Smith for me")
        advanceUntilIdle()
        send(vm, "yes")
        advanceUntilIdle()

        val text = vm.getConversationAsText()
        assertEquals(1, Regex("Did you mean Mary Smith\\?").findAll(text).count(), text)
        coVerify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    // Review r2: the email path through the same four lock cases.
    @Test fun `H2 email locked all the way asks about Mary before sending`() = runLockScenario(
        "email Mark Smith hi", "send_email", mapOf("body" to "hi", "subject" to "hi"), lockedAtStart = true,
        between = { _ -> }, steps = listOf("yes", "yes"),
    )
    @Test fun `H2 email unlocked before the first yes asks Did you mean Mary`() = runLockScenario(
        "email Mark Smith hi", "send_email", mapOf("body" to "hi", "subject" to "hi"), lockedAtStart = true,
        between = { i -> if (i == 0) phoneLocked = false }, steps = listOf("yes", "yes"),
    )
    @Test fun `H2 email unlocked between the yeses dials Mary`() = runLockScenario(
        "email Mark Smith hi", "send_email", mapOf("body" to "hi", "subject" to "hi"), lockedAtStart = true,
        between = { i -> if (i == 1) phoneLocked = false }, steps = listOf("yes", "yes"),
    )
    @Test fun `H2 email locked again before the last yes is held for Mary`() = runLockScenario(
        "email Mark Smith hi", "send_email", mapOf("body" to "hi", "subject" to "hi"), lockedAtStart = false,
        between = { i -> if (i == 0) phoneLocked = true }, steps = listOf("yes", "yes"),
    )

    /** Review r2 rule 3: another action's verb ends an open call question and never reaches Mary by her id. */
    @Test
    fun `text Tom Hale with a call open dials nobody through Mary's id`() = runTest(dispatcher) {
        LockedActionGate.install(locked = { false }, optIn = { false })
        val calls = mutableListOf<Map<String, String>>()
        h2Phrase = "call Mark Smith"; h2Intent = "make_call"; h2Extra = emptyMap()
        stubRealRunIntentOverHandler(calls)
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "call Mark Smith")
        advanceUntilIdle()
        assertTrue(vm.getConversationAsText().contains("Did you mean Mary Smith?"), vm.getConversationAsText())

        send(vm, "text Tom Hale")
        advanceUntilIdle()
        send(vm, "yes")
        advanceUntilIdle()
        assertTrue(calls.none { it[CONTACT_CHOICE_ID] == "7" }, "Mary's id was used")
        assertFalse(vm.getConversationAsText().contains("Done for Mary Smith."), vm.getConversationAsText())
    }

    /** Review r4 item 1: a cut-off partial counts only as a clear yes or no; anything else is a missed reply. */
    private suspend fun TestScope.chatPartial(vm: ChatViewModel, text: String) {
        vm.startVoiceInput()
        advanceUntilIdle()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Command, text, captureSessionId = 1L, fromPartial = true))
        advanceUntilIdle()
    }

    @Test
    fun `a partial yes in chat answers the did-you-mean question (review r4 item 1)`() = runTest(dispatcher) {
        stubSmsRoute()
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "text Mark Smith hi")
        advanceUntilIdle()

        chatPartial(vm, "yes")

        assertEquals(listOf<Any?>("7"), smsRuns.drop(1).map { it.arguments[CONTACT_CHOICE_ID] })
    }

    @Test
    fun `a partial yes no in chat is a missed reply, not an answer (review r4 item 1)`() = runTest(dispatcher) {
        stubSmsRoute()
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "text Mark Smith hi")
        advanceUntilIdle()
        val before = smsRuns.size

        chatPartial(vm, "yes no")

        assertEquals(before, smsRuns.size)
    }

    @Test
    fun `a partial Tom in chat is a missed reply, not a name (review r4 item 1)`() = runTest(dispatcher) {
        stubSmsRoute()
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "text Mark Smith hi")
        advanceUntilIdle()
        val before = smsRuns.size

        chatPartial(vm, "Tom")

        assertEquals(before, smsRuns.size)
    }

    @Test
    fun `a partial turn on in chat is a missed reply, not a command (review r4 item 1)`() = runTest(dispatcher) {
        stubSmsRoute()
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "text Mark Smith hi")
        advanceUntilIdle()
        val before = smsRuns.size

        chatPartial(vm, "turn on")

        assertEquals(before, smsRuns.size)
    }

    /** #3054: "call mum" with two mums, on a locked phone: a yes calls nobody, the name picks one, and the gate asks for that one. */
    @Test
    fun `two mums on a locked phone are asked about, and the picked one needs its own yes`() = runTest(dispatcher) {
        LockedActionGate.cancelPending()
        LockedActionGate.install(locked = { true }, optIn = { true })
        try {
            val calls = mutableListOf<SkillCall>()
            every { skillRegistry.get("make_call") } returns object : Skill {
                override val name = "make_call"
                override val description = "Call"
                override val schema = SkillSchema()

                override suspend fun execute(call: SkillCall): SkillResult {
                    calls += call
                    call.arguments[CONTACT_CHOICE_ID]?.let { return SkillResult.DirectReply("Calling contact $it.") }
                    val options = listOf("Mum Jane", "Mum Susan").mapIndexed { i, name -> ContactChoiceOption("${i + 1}", name, name, "021$i") }
                    return SkillResult.SlotQuestion(
                        PendingSlotRequest(
                            intentName = "make_call",
                            existingParams = call.arguments + mapOf(
                                CONTACT_CHOICE_OPTIONS to ContactChoiceOption.toJson(options),
                                CONTACT_CHOICE_LIST to "Mum Jane or Mum Susan",
                                CONTACT_CHOICE_ASKED_AT to java.time.LocalDateTime.now().toString(),
                            ),
                            missingSlot = SlotSpec(CONTACT_CHOICE_SLOT, "I found more than one mum: {contact_choice_list}. Who do you mean?"),
                        ),
                    )
                }
            }
            val vm = createViewModel()
            advanceUntilIdle()
            for (said in listOf("call mum", "yes")) {
                send(vm, said)
                advanceUntilIdle()
            }
            assertTrue(vm.getConversationAsText().contains("I found more than one mum: Mum Jane or Mum Susan."), vm.getConversationAsText())
            // The stored request is what was asked, never the contacts' ids and numbers (review of #3218, N3).
            val requests = vm.messagesSnapshot.mapNotNull { it.toolCall?.requestJson }
            assertTrue(requests.any { "mum" in it }, requests.toString())
            assertFalse(requests.any { "0210" in it || CONTACT_CHOICE_OPTIONS in it }, requests.toString())
            send(vm, "Susan")
            advanceUntilIdle()
            assertTrue(vm.getConversationAsText().contains("Call Mum Susan? Say yes to call."), vm.getConversationAsText())
            assertFalse(vm.getConversationAsText().contains("Calling contact"), vm.getConversationAsText())
            send(vm, "yes")
            advanceUntilIdle()
            assertTrue(vm.getConversationAsText().contains("Calling contact 2."), vm.getConversationAsText())
            assertEquals(1, calls.count { CONTACT_CHOICE_ID in it.arguments })
        } finally {
            LockedActionGate.cancelPending()
            LockedActionGate.install(locked = { false }, optIn = { false })
        }
    }
}
