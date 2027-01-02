package com.kernel.ai.feature.chat

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import com.google.ai.edge.litertlm.ToolProvider
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.inference.PersonaMode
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
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.IntentRecoveryOrchestrator
import com.kernel.ai.core.skills.intent.PlaceDidYouMeanSuggester
import com.kernel.ai.core.skills.intent.PlaceQuestionOffers
import com.kernel.ai.core.skills.mealplan.MealPlannerCoordinator
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotSpec
import com.kernel.ai.core.skills.slot.SlotValidationResult
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.skills.slot.WHICH_REMINDER_CANDIDATES
import com.kernel.ai.core.skills.slot.WHICH_REMINDER_LIST_ID
import com.kernel.ai.core.skills.slot.WHICH_REMINDER_SELECTION
import com.kernel.ai.core.skills.slot.WHICH_REMINDER_SLOT
import com.kernel.ai.core.voice.SpeechStopCoordinator
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceOutputEvent
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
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
 * #2413 chat path with a real [SlotFillerManager]: a typed cancel ends the open question, and a non-answer that
 * the miss cap ends runs as a normal turn with the question gone. The other chat tests mock the manager, so they
 * cannot show what the ViewModel does with the real [com.kernel.ai.core.skills.slot.SlotFillResult.Abandoned].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelSlotCapTest {

    private val dispatcher = StandardTestDispatcher()
    private val convId = "conv-existing"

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
    private val slotFillerManager = SlotFillerManager(IntentContractRegistry())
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

    @BeforeEach
    fun setUp() {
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
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0

        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.isGenerating } returns MutableStateFlow(false)
        every { inferenceEngine.activeBackend } returns MutableStateFlow(null)
        every { inferenceEngine.resolvedMaxTokens } returns MutableStateFlow(0)
        every { inferenceEngine.evictionEvents } returns emptyFlow()
        every { inferenceEngine.conversationEpoch } returns MutableStateFlow(0L)
        every { inferenceEngine.generateWithDebugTrace(any(), any()) } answers {
            inferenceEngine.generate(firstArg())
        }
        every { inferenceEngine.generate(any()) } returns emptyFlow()
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } just runs
        coEvery { inferenceEngine.resetConversation() } just runs

        every { downloadManager.downloadStates } returns MutableStateFlow(emptyMap())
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

        every { nzTruthSeedingService.isSeeding } returns MutableStateFlow(false)
        every { nzTruthSeedingService.seedIfNeeded() } just runs
        coEvery { verboseLoggingPreferenceUseCase.loadAndApplyVerboseLoggingPreference() } just runs

        every { voiceOutputPreferences.spokenResponsesEnabled } returns MutableStateFlow(false)
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(false)
        every { voiceOutputPreferences.maxSpokenSentences } returns flowOf(0)
        every { voiceOutputPreferences.placeDidYouMeanEnabled } returns MutableStateFlow(false)
        every { voiceInputController.events } returns voiceInputEvents
        every { voiceOutputController.events } returns voiceOutputEvents
        coEvery { voiceOutputController.warmUp() } returns VoiceOutputResult.Spoken
        coEvery { voiceOutputController.speak(any()) } returns VoiceOutputResult.Spoken

        every { suggester.suggest(any()) } returns null
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
    }

    private fun createViewModel(): ChatViewModel = ChatViewModel(
        savedStateHandle = SavedStateHandle(mapOf("conversationId" to convId)),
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
        placeQuestionOffers = PlaceQuestionOffers(),
            savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
    )

    /** Opens the time question for an add_reminder the user has already named, as the chat path does. */
    private fun openTimeQuestion() {
        slotFillerManager.startSlotFill(
            convId,
            PendingSlotRequest(
                intentName = "add_reminder",
                existingParams = mapOf("item" to "call the plumber"),
                missingSlot = SlotSpec(name = "time", promptTemplate = "What time should I remind you?"),
            ),
        )
    }

    /** Sends [text] and lets the ViewModel's coroutine run to its next suspension. */
    private fun TestScope.send(vm: ChatViewModel, text: String) {
        vm.onInputChanged(text)
        vm.sendMessage()
        runCurrent()
    }

    @Test
    fun `a typed cancel word ends the open time question and runs no turn`() = runTest(dispatcher) {
        openTimeQuestion()
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "cancel")

        assertTrue(vm.getConversationAsText().contains("OK, cancelled."))
        assertFalse(slotFillerManager.hasPendingFor(convId))
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a third non-answer past the cap ends the question and runs as a normal turn`() = runTest(dispatcher) {
        openTimeQuestion()
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "Tell me a joke.")
        assertTrue(vm.getConversationAsText().contains("Sorry, I didn't understand that time"))
        assertTrue(slotFillerManager.hasPendingFor(convId))

        send(vm, "Banana.")
        assertTrue(vm.getConversationAsText().contains("Sorry, I didn't understand that time"))
        assertTrue(slotFillerManager.hasPendingFor(convId))

        send(vm, "What is the capital of France.")

        assertFalse(slotFillerManager.hasPendingFor(convId))
        assertTrue(vm.getConversationAsText().contains("What is the capital of France."))
        verify(exactly = 1) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `the which-one question registers a slot and the Friday answer removes only that reminder`() = runTest(dispatcher) {
        val thursday = java.time.LocalDateTime.of(2026, 12, 17, 9, 0)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val friday = java.time.LocalDateTime.of(2026, 12, 18, 9, 0)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        slotFillerManager.startSlotFill(
            convId,
            PendingSlotRequest(
                intentName = "remove_from_list",
                existingParams = mapOf(
                    "item" to "call the vet",
                    "list_name" to "reminders",
                    WHICH_REMINDER_LIST_ID to "2",
                    WHICH_REMINDER_CANDIDATES to """[{"id":3,"time":$thursday},{"id":4,"time":$friday}]""",
                ),
                missingSlot = SlotSpec(
                    name = WHICH_REMINDER_SLOT,
                    promptTemplate = "I found more than one reminder for \"call the vet\". Which one did you mean? Thursday 9:00 am or Friday 9:00 am",
                ),
            ),
        )

        val captured = mutableListOf<Map<String, String>>()
        val removeSkill = mockk<Skill>()
        every { removeSkill.name } returns "remove_from_list"
        coEvery { removeSkill.execute(any()) } coAnswers {
            captured += firstArg<SkillCall>().arguments
            SkillResult.DirectReply("Removed it from your reminders.")
        }
        every { skillRegistry.get("remove_from_list") } returns removeSkill

        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "the Friday one")
        advanceUntilIdle()

        // The slot resolved to the Friday reminder only, cleared, and the removal ran with just that id.
        assertFalse(slotFillerManager.hasPendingFor(convId))
        assertEquals(1, captured.size)
        assertEquals("[4]", captured.single()[WHICH_REMINDER_SELECTION])
    }

    // ── #3031: an emergency call is never an answer. The skill is a recorder, so nothing dials. ──

    private fun recordCalls(): List<Map<String, String>> {
        val calls = mutableListOf<Map<String, String>>()
        val skill = mockk<Skill>()
        every { skill.name } returns "make_call"
        coEvery { skill.execute(any()) } coAnswers {
            calls += firstArg<SkillCall>().arguments
            SkillResult.DirectReply("Press call to ring 111.")
        }
        every { skillRegistry.get("make_call") } returns skill
        return calls
    }

    private fun ask(intentName: String, slotName: String, params: Map<String, String> = emptyMap()) = slotFillerManager.startSlotFill(
        convId,
        PendingSlotRequest(intentName = intentName, existingParams = params, missingSlot = SlotSpec(name = slotName, promptTemplate = "And?")),
    )

    @Test
    fun `an emergency call drops an open question and runs`() = runTest(dispatcher) {
        val calls = recordCalls()
        ask("add_reminder", "time", mapOf("item" to "call the plumber"))
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "Call 111, he's not breathing")
        advanceUntilIdle()

        assertFalse(slotFillerManager.hasPendingFor(convId))
        assertEquals(listOf("111"), calls.map { it["contact"] })
        assertTrue(vm.getConversationAsText().contains("Press call to ring 111."))
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    /** #3064: the phone app opens and no other part of the sentence runs, in either order. The reply names the other part. */
    @Test
    fun `an emergency call beside another command is the only part that runs`() = runTest(dispatcher) {
        for (text in listOf("turn on the torch and call 111", "he's not breathing call 111 and turn on the torch", "turn on the torch. Call 111. I've fallen.")) {
            val calls = recordCalls()
            ask("add_reminder", "time", mapOf("item" to "call the plumber"))
            val vm = createViewModel()
            advanceUntilIdle()

            send(vm, text)
            advanceUntilIdle()

            assertEquals(listOf("111"), calls.map { it["contact"] }, text)
            val shown = vm.getConversationAsText()
            assertTrue(shown.indexOf("Press call to ring 111.") in 0 until shown.indexOf("I haven't done the rest yet: turn on the torch. Ask me again."), shown)
            assertFalse(slotFillerManager.hasPendingFor(convId))
        }
        verify(exactly = 0) { skillRegistry.get("toggle_flashlight_on") }
        verify(exactly = 0) { skillRegistry.get("run_intent") }
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `an emergency call goes past an active meal plan`() = runTest(dispatcher) {
        val calls = recordCalls()
        coEvery { mealPlanSessionRepository.hasActiveSessionForConversation(any()) } returns true
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "I need an ambulance")
        advanceUntilIdle()

        assertEquals(listOf("an ambulance"), calls.map { it["contact"] })
        io.mockk.coVerify(exactly = 0) { mealPlannerCoordinator.ingestUserMessage(any(), any(), any(), any()) }
    }

    @Test
    fun `a dictated message keeps the words, and only a bare emergency call runs`() = runTest(dispatcher) {
        val calls = recordCalls()
        val sent = mutableListOf<Map<String, String>>()
        val sms = mockk<Skill>()
        every { sms.name } returns "send_sms"
        coEvery { sms.execute(any()) } coAnswers {
            sent += firstArg<SkillCall>().arguments
            SkillResult.DirectReply("Draft ready.")
        }
        every { skillRegistry.get("send_sms") } returns sms
        val vm = createViewModel()
        advanceUntilIdle()

        ask("send_sms", "message", mapOf("contact" to "Sam"))
        send(vm, "Dad fell, I need an ambulance")
        advanceUntilIdle()
        assertEquals(listOf("Dad fell, I need an ambulance"), sent.map { it["message"] })
        assertEquals(emptyList<Any?>(), calls)

        ask("send_sms", "message", mapOf("contact" to "Sam"))
        send(vm, "Call 111!")
        advanceUntilIdle()
        assertEquals(1, sent.size)
        assertEquals(listOf("111"), calls.map { it["contact"] })
    }

    // ── #3176: after a slot answer, every result type is handled as a command given in one go handles it. ──

    /** What the chat shows for each message: its bubble text and the result on its tool chip. */
    private fun shownText(vm: ChatViewModel): String = vm.messagesSnapshot.joinToString("\n") { msg ->
        listOfNotNull(msg.content, msg.toolCall?.resultText).joinToString(" ")
    }

    /** Stubs a valid slot value and the skill that runs after the answer; [results] are returned in order. */
    private fun stubSlotAnswer(vararg results: SkillResult) {
        every { slotValidationRegistry.validate(any(), any(), any()) } returns SlotValidationResult.valid()
        val skill = mockk<Skill>()
        every { skill.name } returns "add_reminder"
        coEvery { skill.execute(any()) } returnsMany results.toList()
        every { skillRegistry.get("add_reminder") } returns skill
    }

    /** Answers the open time question, typed or by voice, and lets the turn finish. */
    private suspend fun TestScope.answerTimeQuestion(vm: ChatViewModel, answer: String, voice: Boolean) {
        if (voice) {
            coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
            vm.startVoiceInput()
            runCurrent()
            voiceInputEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Dictation, 1L))
            voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, answer, captureSessionId = 1L))
        } else {
            vm.onInputChanged(answer)
            vm.sendMessage()
        }
        advanceUntilIdle()
    }

    /** Opens the time question, answers it once, and checks the chat shows [expected] and no slot stays open. */
    private suspend fun TestScope.slotAnswerShows(result: SkillResult, voice: Boolean, expected: String) {
        stubSlotAnswer(result)
        ask("add_reminder", "time", mapOf("item" to "call the plumber"))
        val vm = createViewModel()
        advanceUntilIdle()

        answerTimeQuestion(vm, "5pm", voice)

        assertTrue(shownText(vm).contains(expected), "voice=$voice shown=${shownText(vm)}")
        assertFalse(slotFillerManager.hasPendingFor(convId), "voice=$voice")
    }

    @Test
    fun `typed slot answer shows a direct reply and leaves no slot open`() = runTest(dispatcher) {
        slotAnswerShows(SkillResult.DirectReply("Reminder set for 5pm."), voice = false, expected = "Reminder set for 5pm.")
    }

    @Test
    fun `voice slot answer shows a direct reply and leaves no slot open`() = runTest(dispatcher) {
        slotAnswerShows(SkillResult.DirectReply("Reminder set for 5pm."), voice = true, expected = "Reminder set for 5pm.")
    }

    @Test
    fun `typed slot answer shows a success and leaves no slot open`() = runTest(dispatcher) {
        slotAnswerShows(SkillResult.Success("Added it to your reminders."), voice = false, expected = "Added it to your reminders.")
    }

    @Test
    fun `voice slot answer shows a success and leaves no slot open`() = runTest(dispatcher) {
        slotAnswerShows(SkillResult.Success("Added it to your reminders."), voice = true, expected = "Added it to your reminders.")
    }

    @Test
    fun `typed slot answer shows a failure and leaves no slot open`() = runTest(dispatcher) {
        slotAnswerShows(SkillResult.Failure(skillName = "add_reminder", error = "Could not add that reminder."), voice = false, expected = "Could not add that reminder.")
    }

    @Test
    fun `voice slot answer shows a failure and leaves no slot open`() = runTest(dispatcher) {
        slotAnswerShows(SkillResult.Failure(skillName = "add_reminder", error = "Could not add that reminder."), voice = true, expected = "Could not add that reminder.")
    }

    @Test
    fun `typed slot answer asks for a missing calendar permission and leaves no slot open`() = runTest(dispatcher) {
        slotAnswerShows(
            SkillResult.CapabilityRequired(CapabilityKey.CalendarWrite, skillName = "add_reminder"),
            voice = false,
            expected = "I need Calendar read and write access to add events.",
        )
    }

    @Test
    fun `voice slot answer asks for a missing calendar permission and leaves no slot open`() = runTest(dispatcher) {
        slotAnswerShows(
            SkillResult.CapabilityRequired(CapabilityKey.CalendarWrite, skillName = "add_reminder"),
            voice = true,
            expected = "I need Calendar read and write access to add events.",
        )
    }

    /** Opens the time question, the skill asks a second question, and the next reply answers that question. */
    private suspend fun TestScope.slotQuestionIsAnswered(voice: Boolean) {
        val question = PendingSlotRequest(
            intentName = "add_reminder",
            existingParams = mapOf("item" to "call the plumber"),
            missingSlot = SlotSpec(name = "time", promptTemplate = "Which time did you mean? 5pm or 6pm"),
        )
        stubSlotAnswer(SkillResult.SlotQuestion(question), SkillResult.DirectReply("Reminder set for 6pm."))
        ask("add_reminder", "time", mapOf("item" to "call the plumber"))
        val vm = createViewModel()
        advanceUntilIdle()

        answerTimeQuestion(vm, "5pm", voice)

        assertTrue(shownText(vm).contains("Which time did you mean? 5pm or 6pm"), "voice=$voice")
        assertTrue(slotFillerManager.hasPendingFor(convId), "voice=$voice")

        answerTimeQuestion(vm, "6pm", voice)

        assertTrue(shownText(vm).contains("Reminder set for 6pm."), "voice=$voice")
        assertFalse(slotFillerManager.hasPendingFor(convId), "voice=$voice")
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `typed slot answer that asks a question keeps it open for the next reply`() = runTest(dispatcher) {
        slotQuestionIsAnswered(voice = false)
    }

    @Test
    fun `voice slot answer that asks a question keeps it open for the next reply`() = runTest(dispatcher) {
        slotQuestionIsAnswered(voice = true)
    }

    @Test
    fun `typed slot answer with an unknown skill shows a plain failure and leaves no slot open`() = runTest(dispatcher) {
        slotAnswerShows(SkillResult.UnknownSkill("add_reminder"), voice = false, expected = "Something went wrong.")
    }

    @Test
    fun `voice slot answer with an unknown skill shows a plain failure and leaves no slot open`() = runTest(dispatcher) {
        slotAnswerShows(SkillResult.UnknownSkill("add_reminder"), voice = true, expected = "Something went wrong.")
    }

    @Test
    fun `typed slot answer with a parse error shows a plain failure and leaves no slot open`() = runTest(dispatcher) {
        slotAnswerShows(SkillResult.ParseError(rawOutput = "{", reason = "bad json"), voice = false, expected = "Something went wrong.")
    }

    @Test
    fun `voice slot answer with a parse error shows a plain failure and leaves no slot open`() = runTest(dispatcher) {
        slotAnswerShows(SkillResult.ParseError(rawOutput = "{", reason = "bad json"), voice = true, expected = "Something went wrong.")
    }
}
