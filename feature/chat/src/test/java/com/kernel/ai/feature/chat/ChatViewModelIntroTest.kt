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
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.IntentRecoveryOrchestrator
import com.kernel.ai.core.skills.intent.PlaceDidYouMeanSuggester
import com.kernel.ai.core.skills.intent.PlaceQuestionOffers
import com.kernel.ai.core.skills.mealplan.MealPlannerCoordinator
import com.kernel.ai.core.skills.natives.SECRET_NOT_SAVED
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotSpec
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.voice.SpeechStopCoordinator
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceOutputEvent
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkStatic
import io.mockk.coVerify
import io.mockk.verify
import kotlinx.coroutines.CancellationException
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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #2530 intro chat: the first reply goes to the profile and never reaches Gemma. Skip saves nothing. The
 * intro clears on Stop and after the first reply, so the next turn is normal chat.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelIntroTest {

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
        coEvery { inferenceEngine.updateSystemPrompt(any()) } just runs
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
        coEvery { conversationRepository.createConversation() } returns "conv-new"
        coEvery { userProfileRepository.getName() } returns null
        every { userProfileRepository.maxLength } returns 2000
        coEvery { userProfileRepository.get() } returns ""
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
    }

    private fun createViewModel(state: SavedStateHandle = SavedStateHandle(mapOf("introChat" to true))): ChatViewModel = ChatViewModel(
        savedStateHandle = state,
        speechStopCoordinator = SpeechStopCoordinator(mockk(relaxed = true)),
        chatPreferences = chatPreferences,
        voiceInputPreferences = voiceInputPreferences,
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
        kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
    )

    private fun TestScope.send(vm: ChatViewModel, text: String) {
        vm.onInputChanged(text)
        vm.sendMessage()
        advanceUntilIdle()
    }

    /** #3126. The skill is a recorder, so nothing dials. */
    @Test
    fun `a call for help in the intro opens the phone app, saves nothing to the profile and keeps the question open`() = runTest(dispatcher) {
        val contacts = mutableListOf<String?>()
        val skill = mockk<com.kernel.ai.core.skills.Skill>()
        every { skill.name } returns "make_call"
        coEvery { skill.execute(any()) } coAnswers {
            contacts += firstArg<com.kernel.ai.core.skills.SkillCall>().arguments["contact"]
            com.kernel.ai.core.skills.SkillResult.DirectReply("Press call to ring 111.")
        }
        every { skillRegistry.get("make_call") } returns skill
        val state = SavedStateHandle(mapOf("introChat" to true))
        val vm = createViewModel(state)
        advanceUntilIdle()

        send(vm, "I'm hurt, call an ambulance")

        assertTrue(contacts == listOf("an ambulance"), "$contacts")
        assertTrue(vm.getConversationAsText().contains("Press call to ring 111."))
        coVerify(exactly = 0) { userProfileRepository.saveRaw(any()) }
        coVerify(exactly = 0) { userProfileRepository.save(any()) }
        assertTrue(state.get<Boolean>("introPending") == true)

        send(vm, "Test User. I called the police once.")
        assertTrue(contacts.size == 1, "$contacts")
        coVerify(exactly = 1) { userProfileRepository.save("Test User. I called the police once.") }
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a new intro chat opens with the on-screen opening and no Gemma turn`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        assertTrue(vm.getConversationAsText().contains("Tell me a bit about yourself so I can help you better."))
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `the first reply is saved to the profile and never sent to Gemma`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "Test User. I'm a nurse.")

        coVerify(exactly = 1) { userProfileRepository.save("Test User. I'm a nurse.") }
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a code in the first reply stays out of the profile unless the user asks for it`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "Test User. I'm a nurse. My PIN is 4821.")

        coVerify(exactly = 1) { userProfileRepository.save("Test User. I'm a nurse.") }
        assertTrue(vm.getConversationAsText().contains(SECRET_NOT_SAVED))
    }

    @Test
    fun `a first reply that is only a code saves nothing, and an asked code is saved`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "My PIN is 4821")
        coVerify(exactly = 0) { userProfileRepository.save(any()) }
        assertFalse(vm.getConversationAsText().contains("I've saved that"))

        val asking = createViewModel()
        advanceUntilIdle()
        send(asking, "I'm a nurse. Remember my PIN is 4821.")
        coVerify(exactly = 1) { userProfileRepository.save("I'm a nurse. Remember my PIN is 4821.") }
        assertFalse(asking.getConversationAsText().contains(SECRET_NOT_SAVED))
    }

    @Test
    fun `a request beside the introduction stays out of the profile, and the reply says it was not done (#2922)`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "Test User. I'm a nurse. Set an alarm for 7.")

        coVerify(exactly = 1) { userProfileRepository.save("Test User. I'm a nurse.") }
        assertTrue(vm.getConversationAsText().contains(IntroChat.REQUEST_NOT_DONE))
    }

    @Test
    fun `a first reply that is only a request is not saved and goes its usual way (#2922)`() = runTest(dispatcher) {
        for (request in listOf("Set an alarm for 7", "Forget that my dog is called Biscuit")) {
            val vm = createViewModel()
            advanceUntilIdle()
            send(vm, request)

            coVerify(exactly = 0) { userProfileRepository.save(any()) }
            coVerify(exactly = 0) { userProfileRepository.saveRaw(any()) }
            assertFalse(vm.getConversationAsText().contains("saved that to your profile"))
        }
    }

    @Test
    fun `the confirmation names the user from the saved profile`() = runTest(dispatcher) {
        coEvery { userProfileRepository.getName() } returns "Test User"
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "Test User. I'm a nurse.")

        assertTrue(vm.getConversationAsText().contains("Thanks, Test User — I've saved that to your profile."))
        assertFalse(vm.getConversationAsText().contains(IntroChat.SAVING_PLACEHOLDER))
    }

    @Test
    fun `skip saves nothing and replies with the normal-chat line`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "skip")

        coVerify(exactly = 0) { userProfileRepository.save(any()) }
        assertTrue(vm.getConversationAsText().contains(IntroChat.SKIP_REPLY))
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `stop clears the intro, so the next message is not saved to the profile`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.cancelGeneration()
        advanceUntilIdle()
        send(vm, "Test User. I'm a nurse.")

        coVerify(exactly = 0) { userProfileRepository.save(any()) }
    }

    @Test
    fun `after the first reply, later messages are normal chat and not saved`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "Test User. I'm a nurse.")
        send(vm, "What's the weather like?")

        coVerify(exactly = 1) { userProfileRepository.save(any()) }
        assertTrue(vm.getConversationAsText().contains("What's the weather like?"))
    }

    @Test
    fun `an ordinary chat does not open with the intro`() = runTest(dispatcher) {
        val vm = createViewModel(SavedStateHandle())
        advanceUntilIdle()

        assertFalse(vm.getConversationAsText().contains("Tell me a bit about yourself"))
    }

    @Test
    fun `a restored chat still treats the next reply as the intro`() = runTest(dispatcher) {
        val restored = SavedStateHandle(mapOf("conversationId" to convId, "introPending" to true))
        val vm = createViewModel(restored)
        advanceUntilIdle()

        send(vm, "Test User. I'm a nurse.")

        coVerify(exactly = 1) { userProfileRepository.save("Test User. I'm a nurse.") }
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a re-intro appends to the existing profile instead of replacing it`() = runTest(dispatcher) {
        coEvery { userProfileRepository.get() } returns "Old fact."
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "Test User. I'm a nurse.")

        coVerify(exactly = 1) { userProfileRepository.save("Old fact.\nTest User. I'm a nurse.") }
    }

    @Test
    fun `a skip on a re-intro writes nothing`() = runTest(dispatcher) {
        coEvery { userProfileRepository.get() } returns "Old fact."
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "skip it for now")

        coVerify(exactly = 0) { userProfileRepository.save(any()) }
        coVerify(exactly = 0) { userProfileRepository.saveRaw(any()) }
    }

    @Test
    fun `leaving during extraction still keeps the raw text`() = runTest(dispatcher) {
        coEvery { userProfileRepository.save(any()) } throws CancellationException("left the chat")
        val vm = createViewModel()
        advanceUntilIdle()

        send(vm, "Test User. I'm a nurse.")

        coVerify(exactly = 1) { userProfileRepository.saveRaw("Test User. I'm a nurse.") }
        assertFalse(vm.getConversationAsText().contains(IntroChat.SAVING_PLACEHOLDER))
    }
}
