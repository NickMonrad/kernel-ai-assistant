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
import com.kernel.ai.core.inference.auth.HuggingFaceAuthRepository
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
 * Chat path test for [QuickIntentRouter] integration — verifies that in-chat text input
 * routes through QIR (Tier 2) before falling through to the LLM (Tier 3).
 *
 * Uses a real [QuickIntentRouter] (no classifier, regex-only) to prove deterministic
 * routing, unlike the mocked QIR tests in [ChatViewModelVoiceTest].
 *
 * Run with: ./gradlew :feature:chat:testDebugUnitTest --tests "*.ChatViewModelQuickIntentRouterTest"
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelQuickIntentRouterTest {

    private val dispatcher = StandardTestDispatcher()

    // Mocked dependencies (everything except QIR)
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
    private val voiceStreamingSession: VoiceOutputStreamingSession = mockk(relaxed = true)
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

    // Real QIR (no classifier — regex-only)
    private val realRouter = QuickIntentRouter()

    private var weatherSkillResult: SkillResult = SkillResult.Success("Currently 18°C and partly cloudy in your area.")

    private val weatherSkill = object : Skill {
        override val name = "get_weather"
        override val description = "Get weather"
        override val schema = SkillSchema()

        override suspend fun execute(call: SkillCall): SkillResult = weatherSkillResult
    }

    private val spokenResponsesEnabled = MutableStateFlow(false)

    @BeforeEach
    fun setUp() {
        // Thinking-off sends (#2419) share the scripted generate() queue.
        every { inferenceEngine.generateWithoutThinking(any(), any(), any()) } answers {
            val traceId = secondArg<String?>()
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
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any()) } returnsMany
            listOf("user-msg", "assistant-msg")
        every { conversationRepository.observeConversationById(any()) } answers {
            val id = firstArg<String>()
            flowOf(ConversationEntity(id = id, title = null, createdAt = 1L, updatedAt = 1L))
        }

        // Auth
        every { authRepository.isAuthenticated } returns MutableStateFlow(false)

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
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
    }

    @ParameterizedTest(name = "\"{0}\" routes through QIR, not LLM")
    @ValueSource(strings = [
        "what's the weather",
        "whats the weather",
        "what is the weather",
        "weather",
        "weather here",
        "local weather",
        "what's the weather here",
        "what's the forecast",
        "what is the forecast",
        "forecast",
        "whats the forecast",
        "what's the 5-day forecast",
        "what's the 5 day forecast",
        "5-day forecast",
        "5 day forecast",
        "five day forecast",
    ])
    fun `weather query routes through QIR regex match`(input: String) = runTest(dispatcher) {
        // Verify QIR route returns a RegexMatch (not FallThrough)
        val routeResult = realRouter.route(input)
        val isRegexMatch = routeResult is QuickIntentRouter.RouteResult.RegexMatch
        assert(isRegexMatch) { "Expected RegexMatch for '$input' but got ${routeResult::class.simpleName}" }

        // Create ChatViewModel with real QIR
        val viewModel = createViewModel()
        advanceUntilIdle()

        // Send text input
        viewModel.onInputChanged(input)
        viewModel.sendMessage()
        advanceUntilIdle()

        // Verify the LLM was NOT called → QIR routed it before reaching Tier 3
        verify(exactly = 0) { inferenceEngine.generate(any()) }

        // Verify the response was added to chat
        val chatText = viewModel.getConversationAsText()
        assert(chatText.contains("partly cloudy") || chatText.contains("weather")) {
            "Expected weather response in chat for '$input' but got: $chatText"
        }
    }

    @Test
    fun `weather capability required opens contextual dialog without assistant failure`() = runTest(dispatcher) {
        val input = "what's the weather"
        weatherSkillResult = SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.WeatherCurrentLocation,
            skillName = "get_weather",
        )

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged(input)
        viewModel.sendMessage()
        advanceUntilIdle()

        verify(exactly = 0) { inferenceEngine.generate(any()) }
        assertEquals(ChatViewModel.WeatherLocationState(), viewModel.weatherLocationState.value)
        val conversation = viewModel.getConversationAsText()
        assertEquals(1, conversation.lines().count { it.startsWith("You:") })
        assertEquals(0, conversation.lines().count { it.startsWith("Jandal:") })
        assertFalse(conversation.contains("Location access"))
    }

    @Test
    fun `chat displays deterministic todo and grocery list reads`() = runTest(dispatcher) {
        val calls = mutableListOf<SkillCall>()
        val runIntentSkill = object : Skill {
            override val name = "run_intent"
            override val description = "Test native intent dispatcher"
            override val schema = SkillSchema()

            override suspend fun execute(call: SkillCall): SkillResult {
                calls += call
                return when (call.arguments["list_name_for_creation"]) {
                    "todo" -> SkillResult.DirectReply("To-do list (1 item): • buy oat milk")
                    "grocery" -> SkillResult.DirectReply("Grocery list (1 item): • buy apples")
                    else -> SkillResult.Failure(
                        "get_list_items",
                        "I couldn't find a list called \"${call.arguments["list_name"]}\".",
                    )
                }
            }
        }
        every { skillRegistry.get("get_list_items") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill

        val viewModel = createViewModel()
        advanceUntilIdle()
        listOf(
            "show my todo list" to "To-do list (1 item):",
            "read out my grocery list" to "Grocery list (1 item):",
        ).forEach { (query, expectedReply) ->
            viewModel.onInputChanged(query)
            viewModel.sendMessage()
            advanceUntilIdle()
            assertTrue(
                viewModel.getConversationAsText().contains(expectedReply),
                "Expected '$query' to display '$expectedReply': ${viewModel.getConversationAsText()}",
            )
        }

        assertEquals(listOf("todo", "grocery"), calls.map { it.arguments["list_name_for_creation"] })
        assertEquals(listOf("todo list", "grocery list"), calls.map { it.arguments["list_name"] })
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `missing list gets a friendly chat reply`() = runTest(dispatcher) {
        val runIntentSkill = object : Skill {
            override val name = "run_intent"
            override val description = "Test native intent dispatcher"
            override val schema = SkillSchema()

            override suspend fun execute(call: SkillCall): SkillResult =
                SkillResult.Failure(
                    "get_list_items",
                    "I couldn't find a list called \"packing list\".",
                )
        }
        every { skillRegistry.get("get_list_items") } returns null
        every { skillRegistry.get("run_intent") } returns runIntentSkill

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("show my packing list")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(
            viewModel.getConversationAsText().contains("You don't have a packing list yet."),
            viewModel.getConversationAsText(),
        )
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `grant retries weather skill and appends only one assistant message`() = runTest(dispatcher) {
        weatherSkillResult = SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.WeatherCurrentLocation,
            skillName = "get_weather",
        )
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("what's the weather")
        viewModel.sendMessage()
        advanceUntilIdle()

        weatherSkillResult = SkillResult.Success("Currently 18°C and partly cloudy in your area.")
        viewModel.onWeatherLocationPermissionGranted()
        advanceUntilIdle()

        val conversation = viewModel.getConversationAsText()
        assertNull(viewModel.weatherLocationState.value)
        assertEquals(1, conversation.lines().count { it.startsWith("You:") })
        assertEquals(1, conversation.lines().count { it.startsWith("Jandal:") })
        assertTrue(viewModel.getConversationAsText().contains("partly cloudy"))
    }

    @Test
    fun `first weather denial remains retryable`() = runTest(dispatcher) {
        val viewModel = submitWeatherCapabilityRequest()
        advanceUntilIdle()

        viewModel.onWeatherLocationPermissionDenied(shouldShowRationale = false)

        assertEquals(ChatViewModel.WeatherLocationState(), viewModel.weatherLocationState.value)
    }

    @Test
    fun `second weather denial becomes blocked repair state`() = runTest(dispatcher) {
        val viewModel = submitWeatherCapabilityRequest()
        advanceUntilIdle()

        viewModel.onWeatherLocationPermissionDenied(shouldShowRationale = true)
        viewModel.onWeatherLocationPermissionDenied(shouldShowRationale = false)

        assertEquals(
            ChatViewModel.WeatherLocationState(isPermanentlyDenied = true),
            viewModel.weatherLocationState.value,
        )
    }

    @Test
    fun `location settings grant retries pending weather request`() = runTest(dispatcher) {
        weatherSkillResult = SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.WeatherCurrentLocation,
            skillName = "get_weather",
        )
        val viewModel = submitWeatherCapabilityRequest()
        advanceUntilIdle()
        viewModel.onWeatherLocationOpenAppPermissions()
        advanceUntilIdle()
        weatherSkillResult = SkillResult.Success("Weather restored.")
        viewModel.onChatWeatherLocationRepairResumeCheck(hasPermission = true)
        advanceUntilIdle()

        assertNull(viewModel.weatherLocationState.value)
        assertTrue(viewModel.getConversationAsText().contains("Weather restored."))
    }

    @Test
    fun `location settings return without grant restores blocked repair state`() = runTest(dispatcher) {
        val viewModel = submitWeatherCapabilityRequest()
        advanceUntilIdle()

        viewModel.onWeatherLocationOpenAppPermissions()
        advanceUntilIdle()
        viewModel.onChatWeatherLocationRepairResumeCheck(hasPermission = false)

        assertEquals(
            ChatViewModel.WeatherLocationState(isPermanentlyDenied = true),
            viewModel.weatherLocationState.value,
        )
    }

    @Test
    fun `named place fallback clears pending weather permission and guides chat input`() = runTest(dispatcher) {
        val viewModel = submitWeatherCapabilityRequest()
        advanceUntilIdle()

        val errorState = async {
            viewModel.uiState
                .filterIsInstance<ChatUiState.Ready>()
                .first()
        }
        viewModel.onWeatherLocationTypePlace()
        assertNull(viewModel.weatherLocationState.value)
        assertEquals(
            "Type a place name in the chat input, like \"weather in Tokyo\".",
            errorState.await().error,
        )
    }

    @Test
    fun `not now dismisses pending weather permission without assistant output`() = runTest(dispatcher) {
        val viewModel = submitWeatherCapabilityRequest()
        advanceUntilIdle()

        viewModel.dismissWeatherLocationDialog()

        assertNull(viewModel.weatherLocationState.value)
        assertEquals(
            1,
            viewModel.getConversationAsText().lines().count { it.startsWith("You:") },
        )
    }

    @Test
    fun `contact capability required gives human guidance instead of the skill name`() = runTest(dispatcher) {
        weatherSkillResult = SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.ContactLookup,
            skillName = "get_weather",
        )
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("what's the weather")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertNull(viewModel.weatherLocationState.value)
        val text = viewModel.getConversationAsText()
        assertTrue(text.contains("I need contact access to do that. Turn it on in Jandal Settings, under App Permissions."))
        assertFalse(text.contains("Permission required"))
    }

    @Test
    fun `dnd capability required shows human guidance without the toggle skill name`() = runTest(dispatcher) {
        weatherSkillResult = SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.DoNotDisturbControl,
            skillName = "toggle_dnd_off",
        )
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("what's the weather")
        viewModel.sendMessage()
        advanceUntilIdle()

        val text = viewModel.getConversationAsText()
        assertTrue(text.contains("I need Do Not Disturb access to do that. Turn it on in Jandal Settings, under App Permissions."))
        assertFalse(text.contains("toggle_dnd_off"))
        assertEquals("Open App Permissions", viewModel.settingsActionState.value?.actions?.single()?.label)
        assertEquals(APP_PERMISSIONS_DESTINATION, viewModel.settingsActionState.value?.actions?.single()?.deepLink?.destination)
    }

    @Test
    fun `capability without an App Permissions row offers no settings button`() = runTest(dispatcher) {
        weatherSkillResult = SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.DefaultAssistant,
            skillName = "get_weather",
        )
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("what's the weather")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(viewModel.getConversationAsText().contains("Choose Jandal in Android Settings."))
        assertNull(viewModel.settingsActionState.value)
    }

    @Test
    fun `weather permission request emits runtime launcher event`() = runTest(dispatcher) {
        val viewModel = submitWeatherCapabilityRequest()
        advanceUntilIdle()
        val event = async { viewModel.events.first() }

        viewModel.onWeatherLocationRequestPermission()

        assertEquals(ChatViewModel.UiEvent.RequestWeatherLocationPermission, event.await())
    }

    @Test
    fun `calendar grant re-runs the pending read request and answers it`() = runTest(dispatcher) {
        var calendarResult: SkillResult = SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.CalendarLookup,
            skillName = "read_calendar_events",
        )
        val calendarSkill = object : Skill {
            override val name = "read_calendar_events"
            override val description = "Read calendar events"
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult = calendarResult
        }
        every { skillRegistry.get("read_calendar_events") } returns calendarSkill
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("what's on my calendar today")
        viewModel.sendMessage()
        advanceUntilIdle()
        assertTrue(
            viewModel.getConversationAsText().contains("Allow it when prompted"),
            viewModel.getConversationAsText(),
        )

        calendarResult = SkillResult.Success("You have 1 event today: Dentist at 9 AM.")
        viewModel.onCalendarPermissionGranted()
        advanceUntilIdle()

        val text = viewModel.getConversationAsText()
        assertTrue(text.contains("You have 1 event today: Dentist at 9 AM."), text)
        // Denial/grant clears the pending request: a second grant must not re-run it.
        viewModel.onCalendarPermissionGranted()
        advanceUntilIdle()
        assertEquals(text, viewModel.getConversationAsText())
    }

    @Test
    fun `calendar denial drops the pending read request`() = runTest(dispatcher) {
        val calendarSkill = object : Skill {
            override val name = "read_calendar_events"
            override val description = "Read calendar events"
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult = SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.CalendarLookup,
                skillName = "read_calendar_events",
            )
        }
        every { skillRegistry.get("read_calendar_events") } returns calendarSkill
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("what's on my calendar today")
        viewModel.sendMessage()
        advanceUntilIdle()
        val before = viewModel.getConversationAsText()

        viewModel.onCalendarPermissionDenied()
        viewModel.onCalendarPermissionGranted()
        advanceUntilIdle()

        assertEquals(before, viewModel.getConversationAsText())
    }

    @Test
    fun `pending calendar create re-runs exactly once across repeated grants`() = runTest(dispatcher) {
        var executions = 0
        var result: SkillResult = SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.CalendarWrite,
            skillName = "read_calendar_events",
        )
        val calendarSkill = object : Skill {
            override val name = "read_calendar_events"
            override val description = "Read calendar events"
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult {
                executions++
                return result
            }
        }
        every { skillRegistry.get("read_calendar_events") } returns calendarSkill
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("what's on my calendar today")
        viewModel.sendMessage()
        advanceUntilIdle()
        assertEquals(1, executions)

        result = SkillResult.Success("Added the event.")
        viewModel.onCalendarPermissionGranted()
        advanceUntilIdle()
        viewModel.onCalendarPermissionGranted()
        advanceUntilIdle()

        assertEquals(2, executions)
        assertTrue(viewModel.getConversationAsText().contains("Added the event."))
    }

    @Test
    fun `pending calendar request does not re-run in a new conversation`() = runTest(dispatcher) {
        var executions = 0
        val calendarSkill = object : Skill {
            override val name = "read_calendar_events"
            override val description = "Read calendar events"
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult {
                executions++
                return SkillResult.CapabilityRequired(
                    capabilityKey = CapabilityKey.CalendarLookup,
                    skillName = "read_calendar_events",
                )
            }
        }
        every { skillRegistry.get("read_calendar_events") } returns calendarSkill
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("what's on my calendar today")
        viewModel.sendMessage()
        advanceUntilIdle()
        assertEquals(1, executions)

        viewModel.startNewConversation()
        advanceUntilIdle()
        viewModel.onCalendarPermissionGranted()
        advanceUntilIdle()

        assertEquals(1, executions)
    }

    @Test
    fun `weather with location still routes through QIR and preserves location`() = runTest(dispatcher) {
        val input = "what's the weather in London"

        // Verify QIR routes to weather with location param
        val routeResult = realRouter.route(input)
        assert(routeResult is QuickIntentRouter.RouteResult.RegexMatch) {
            "Expected RegexMatch for '$input' but got ${routeResult::class.simpleName}"
        }
        val intent = (routeResult as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("get_weather", intent.intentName)
        assertEquals("London", intent.params["location"])

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged(input)
        viewModel.sendMessage()
        advanceUntilIdle()

        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `unlisted custom place falls through to model after list lookup`() = runTest(dispatcher) {
        val input = "what do I need from the garden centre"
        var listMissHandled = false
        val runIntentSkill = object : Skill {
            override val name = "run_intent"
            override val description = "Run a native intent"
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult {
                listMissHandled = true
                return SkillResult.Failure(
                    "get_list_items",
                    "I couldn't find a list called \"garden centre\".",
                    fallThroughToModel = true,
                )
            }
        }
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "get_weather" -> weatherSkill
                "run_intent" -> runIntentSkill
                else -> null
            }
        }
        every { inferenceEngine.generate(any()) } returns flowOf(
            GenerationResult.Token("I can help with that."),
            GenerationResult.Complete(durationMs = 1L),
        )

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged(input)
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(listMissHandled)
        verify(exactly = 1) { inferenceEngine.generate(any()) }
        assertTrue(viewModel.getConversationAsText().contains("I can help with that."))
    }

    @Test
    fun `non-weather query falls through to LLM as expected`() = runTest(dispatcher) {
        val input = "tell me a joke"

        // Verify QIR does NOT match this
        val routeResult = realRouter.route(input)
        assert(routeResult is QuickIntentRouter.RouteResult.FallThrough) {
            "Expected FallThrough for '$input' but got ${routeResult::class.simpleName}"
        }

        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onInputChanged(input)
        viewModel.sendMessage()
        advanceUntilIdle()
    }

    @Test
    fun `debug safe run-intent marker initializes a cold engine before generation and closes sandbox`() = runTest(dispatcher) {
        val input = "What day and date is it today, and what is the current local time on this device?"
        val marker = "__orchtest:safe_run_intent:"
        val router = mockk<QuickIntentRouter>()
        val generationPrompts = mutableListOf<String>()
        val systemPrompts = mutableListOf<String>()
        var sandboxOpened = false
        var sandboxClosed = false
        val engineReady = MutableStateFlow(false)
        val modelEvents = mutableListOf<String>()
        every { inferenceEngine.isReady } returns engineReady
        every { downloadManager.areRequiredModelsDownloaded() } returns false
        every { downloadManager.getModelPath(KernelModel.GEMMA_4_E4B) } returns
            "/models/gemma-4-E4B-it.litertlm"
        coEvery { downloadManager.preferredConversationModel() } returns KernelModel.GEMMA_4_E4B
        coEvery { modelSettingsRepository.getSettings("gemma_4_e4b") } returns
            ModelSettingsEntity(
                modelId = "gemma_4_e4b",
                contextWindowSize = 8192,
                temperature = 0.7f,
                topP = 0.9f,
                topK = 64,
                showThinkingProcess = true,
                speculativeDecodingEnabled = false,
                updatedAt = 1L,
            )
        coEvery { inferenceEngine.initialize(any()) } coAnswers {
            modelEvents += "initialize"
            engineReady.value = true
        }

        coEvery { userProfileRepository.get() } returns "PRIVATE_PROFILE_MARKER"
        every { inferenceEngine.generate(capture(generationPrompts)) } answers {
            modelEvents += "generate"
            flowOf(
                GenerationResult.Token("It's 12:00 on Monday, 1 June 2026"),
                GenerationResult.Complete(durationMs = 1L),
            )
        }
        coEvery { inferenceEngine.updateSystemPrompt(capture(systemPrompts)) } just runs
        every { kernelAIToolSet.beginSafeModelTestSandbox() } answers {
            sandboxOpened = true
            AutoCloseable { sandboxClosed = true }
        }

        val viewModel = createViewModel(router)

        val viewModelStore = ViewModelStore().apply { put("safe-run-intent", viewModel) }
        advanceUntilIdle()
        assertFalse(engineReady.value)
        coVerify(exactly = 0) { inferenceEngine.initialize(any()) }
        clearMocks(
            userProfileRepository,
            ragRepository,
            mealPlanSessionRepository,
            conversationRepository,
            router,
            recordedCalls = true,
            answers = false,
        )

        viewModel.onInputChanged(marker + input)
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(sandboxOpened)
        assertTrue(sandboxClosed)
        verify(exactly = 0) { router.route(any()) }
        verify(exactly = 1) { inferenceEngine.generate(any()) }
        assertEquals(listOf("initialize", "generate"), modelEvents)
        coVerify(exactly = 1) { inferenceEngine.initialize(any()) }
        assertTrue(engineReady.value)
        coVerify(exactly = 0) { userProfileRepository.get() }
        coVerify(exactly = 0) { conversationRepository.getMessagesOnce(any()) }
        coVerify(exactly = 0) { ragRepository.getRelevantContext(any(), any(), any()) }
        coVerify(exactly = 0) {
            mealPlanSessionRepository.hasActiveSessionForConversation(any())
        }
        coVerify(exactly = 0) { ragRepository.indexMessage(any(), any(), any()) }
        coVerify(exactly = 0) { conversationRepository.renameConversation(any(), any()) }
        coVerify(exactly = 0) {
            conversationRepository.addMessage(any(), any(), any(), any(), any())
        }

        val safeSystemPrompt = systemPrompts.last()
        assertFalse(safeSystemPrompt.contains("PRIVATE_PROFILE_MARKER"))
        assertFalse(safeSystemPrompt.contains("[Current date and time]"))
        val inferencePrompt = generationPrompts.single()
        assertTrue(inferencePrompt.contains(input))
        assertFalse(inferencePrompt.contains(marker))
        val chatText = viewModel.getConversationAsText()
        assertTrue(chatText.contains(input))
        assertFalse(chatText.contains(marker))
        assertTrue(chatText.contains("12:00"))
        viewModelStore.clear()
        coVerify(exactly = 0) {
            conversationRepository.addMessage(any(), any(), any(), any(), any())
        }
        coVerify(exactly = 0) { mealPlanSessionRepository.hasAnySessionForConversation(any()) }
        coVerify(exactly = 0) { episodicDistillationUseCase.distil(any(), any()) }

    }

    @Test
    fun `typed call lookup failure with recovery actions opens the settings chooser`() = runTest(dispatcher) {
        val input = "call Laurel"
        val intentName = (realRouter.route(input) as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName
        val failure = SkillResult.Failure(
            skillName = intentName,
            error = "I couldn't find Laurel in your contacts. Add them in People & Contacts.",
            actions = listOf(
                SettingsAction(
                    label = "Add Laurel in People & Contacts",
                    deepLink = SettingsDeepLink(destination = ContactLookupRecovery.PEOPLE_DESTINATION),
                ),
            ),
        )
        val failingSkill = mockk<Skill>(relaxed = true)
        every { failingSkill.name } returns intentName
        coEvery { failingSkill.execute(any()) } returns failure
        every { skillRegistry.get(intentName) } returns failingSkill

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged(input)
        viewModel.sendMessage()
        advanceUntilIdle()

        verify(exactly = 0) { inferenceEngine.generate(any()) }
        val state = viewModel.settingsActionState.value
        assertNotNull(state)
        assertEquals(failure.error, state!!.message)
        assertEquals(failure.actions, state.actions)
        assertTrue(viewModel.getConversationAsText().contains(failure.error))
    }

    private suspend fun TestScope.submitWeatherCapabilityRequest(): ChatViewModel {
        weatherSkillResult = SkillResult.CapabilityRequired(
            capabilityKey = CapabilityKey.WeatherCurrentLocation,
            skillName = "get_weather",
        )
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("what's the weather")
        viewModel.sendMessage()
        advanceUntilIdle()
        return viewModel
    }

    @Test
    fun `explicit wikipedia lookup shows the failure instead of crashing when the JS runner throws`() = runTest(dispatcher) {
        // A runner failure (timeout, renderer gone) on the direct chat path must surface as a message (#2134).
        val jsRunner: JsSkillRunner = mockk()
        coEvery { jsRunner.execute("query-wikipedia", mapOf("query" to "Flight of the Conchords")) } throws
            Exception("The JS renderer was interrupted; please try again.")
        every { skillRegistry.get("query_wikipedia") } returns QueryWikipediaSkill(
            jsRunner,
            mockk { every { homeCountryCode() } returns null },
        )
        // E4B not ready: the failure is shown directly rather than handed to the model.
        every { inferenceEngine.isReady } returns MutableStateFlow(false)

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("look up Flight of the Conchords on Wikipedia")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(
            viewModel.getConversationAsText().contains(
                "Wikipedia lookup failed for 'Flight of the Conchords': The JS renderer was interrupted; please try again.",
            ),
        )
    }

    @Test
    fun `explicit wikipedia lookup on a disambiguation page asks which one, not the listing, when the model is not loaded`() = runTest(dispatcher) {
        // #2437: with E4B not ready the explicit path shows the result directly; it must not show the listing.
        val jsRunner: JsSkillRunner = mockk()
        coEvery { jsRunner.execute("query-wikipedia", mapOf("query" to "Queenstown")) } returns
            "Wikipedia disambiguation page for: Queenstown\n\nQueenstown is the name of several human settlements."
        every { skillRegistry.get("query_wikipedia") } returns QueryWikipediaSkill(
            jsRunner,
            mockk { every { homeCountryCode() } returns null },
        )
        every { inferenceEngine.isReady } returns MutableStateFlow(false)

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("look up Queenstown on Wikipedia")
        viewModel.sendMessage()
        advanceUntilIdle()

        val conversation = viewModel.getConversationAsText()
        assertTrue(conversation.contains("Wikipedia lists several topics called Queenstown. Which one did you mean?"))
        assertFalse(conversation.contains("several human settlements"))
        assertFalse(conversation.contains("Do not repeat"))
    }

    @Test
    fun `explicit wikipedia lookup with the model not loaded falls back to the summary and source when Gemma cannot load`() = runTest(dispatcher) {
        // #2437: a Wikipedia turn waits for Gemma; if the load fails, the user still gets the article with its source.
        val jsRunner: JsSkillRunner = mockk()
        coEvery { jsRunner.execute("query-wikipedia", mapOf("query" to "Andy Samberg")) } returns
            "Andy Samberg\n\nAn American comedian.\n\nRead more: https://en.wikipedia.org/wiki/Andy_Samberg"
        every { skillRegistry.get("query_wikipedia") } returns QueryWikipediaSkill(
            jsRunner,
            mockk { every { homeCountryCode() } returns null },
        )
        every { inferenceEngine.isReady } returns MutableStateFlow(false)

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("look up Andy Samberg on Wikipedia")
        viewModel.sendMessage()
        advanceUntilIdle()

        val conversation = viewModel.getConversationAsText()
        assertTrue(conversation.contains("Source: https://en.wikipedia.org/wiki/Andy_Samberg"))
        assertFalse(conversation.contains("Answer the user from this article"))
        assertFalse(conversation.contains("Read more:"))
    }

    @Test
    fun `explicit wikipedia lookup with the model ready sends the article to Gemma, not the screen`() = runTest(dispatcher) {
        // #2437 owner decision: an ordinary article is model input; Gemma writes the reply.
        val jsRunner: JsSkillRunner = mockk()
        coEvery { jsRunner.execute("query-wikipedia", mapOf("query" to "Andy Samberg")) } returns
            "Andy Samberg\n\nAn American comedian.\n\nRead more: https://en.wikipedia.org/wiki/Andy_Samberg"
        every { skillRegistry.get("query_wikipedia") } returns QueryWikipediaSkill(
            jsRunner,
            mockk { every { homeCountryCode() } returns null },
        )
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        val prompt = slot<String>()
        every { inferenceEngine.generate(capture(prompt)) } returns flowOf(GenerationResult.Complete(durationMs = 1L))

        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onInputChanged("look up Andy Samberg on Wikipedia")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(prompt.isCaptured)
        assertTrue(prompt.captured.contains("Answer the user from this article in your own words"))
        assertTrue(prompt.captured.contains("Source: https://en.wikipedia.org/wiki/Andy_Samberg"))
    }

    // ── ADR 0023 PR 2a: framed fall-through ──────────────────────────────────

    private val framedInput = "remember to stop the timer, and turn the heater up a bit"
    private val framedFallThrough = QuickIntentRouter.RouteResult.FallThrough(
        input = framedInput,
        frame = QuickIntentRouter.FallThroughFrame.Statement,
        handOff = "turn the heater up a bit",
        handOffNote = "Added 'stop the timer' to your to-do list",
        framedIntents = setOf("cancel_timer"),
    )

    /** Answers [framedInput] and any extra pairs with their framed results, and every other phrase with the real router. */
    private fun framedRouter(vararg extra: Pair<String, QuickIntentRouter.RouteResult.FallThrough>): QuickIntentRouter {
        val framed = mapOf(framedInput to framedFallThrough) + extra
        val router = mockk<QuickIntentRouter>(relaxed = true)
        every { router.route(any()) } answers {
            val text = firstArg<String>()
            framed[text] ?: realRouter.route(text)
        }
        every { router.routePayload(any(), any()) } answers {
            val text = firstArg<String>()
            framed[text] ?: realRouter.route(text)
        }
        return router
    }

    @Test
    fun `framed fall-through is a non-tool turn that sends only the hand-off text and note, and arms the tool gate`() =
        runTest(dispatcher) {
            val prompts = mutableListOf<String>()
            every { inferenceEngine.isReady } returns MutableStateFlow(true)
            every { inferenceEngine.generate(capture(prompts)) } returns
                flowOf(GenerationResult.Complete(durationMs = 1L))

            val viewModel = createViewModel(framedRouter())
            advanceUntilIdle()
            viewModel.onInputChanged(framedInput)
            viewModel.sendMessage()
            advanceUntilIdle()

            // The first generation is the turn itself; a later call (the title) may carry the raw text.
            val prompt = prompts.first()
            assertTrue(prompt.contains("turn the heater up a bit"), prompt)
            assertTrue(prompt.contains("[System: Added 'stop the timer' to your to-do list]"), prompt)
            assertTrue(prompt.contains(nonToolTurnInstruction()), prompt)
            assertFalse(prompt.contains("remember to stop the timer"), prompt)
            coVerify {
                kernelAIToolSet.withFramedTurnGate<Any?>(match { it != null && it.framedIntents == setOf("cancel_timer") }, any())
            }
        }

    @Test
    fun `engine history keeps the hand-off text and note, not the full framed message`() = runTest(dispatcher) {
        val systemPrompts = mutableListOf<String>()
        val epoch = MutableStateFlow(0L)
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.conversationEpoch } returns epoch
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Sure."), GenerationResult.Complete(durationMs = 1L))
        coEvery { inferenceEngine.updateSystemPrompt(capture(systemPrompts)) } just runs

        val viewModel = createViewModel(framedRouter())
        advanceUntilIdle()
        viewModel.onInputChanged(framedInput)
        viewModel.sendMessage()
        advanceUntilIdle()

        // A new engine epoch makes the next turn replay the conversation history into the system prompt.
        epoch.value = 1L
        viewModel.onInputChanged("tell me a joke")
        viewModel.sendMessage()
        advanceUntilIdle()

        val replay = systemPrompts.last()
        assertTrue(replay.contains("Added 'stop the timer' to your to-do list"), replay)
        assertTrue(replay.contains("turn the heater up a bit"), replay)
        assertFalse(replay.contains("remember to stop the timer"), replay)
    }

    @Test
    fun `a yes after a framed turn does not put the framed payload back into the prompts`() = runTest(dispatcher) {
        val prompts = mutableListOf<String>()
        val systemPrompts = mutableListOf<String>()
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.generate(capture(prompts)) } returns
            flowOf(GenerationResult.Token("Sure."), GenerationResult.Complete(durationMs = 1L))
        coEvery { inferenceEngine.updateSystemPrompt(capture(systemPrompts)) } just runs

        val viewModel = createViewModel(framedRouter())
        advanceUntilIdle()
        viewModel.onInputChanged(framedInput)
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged("yes do it")
        viewModel.sendMessage()
        advanceUntilIdle()

        // The second turn may carry the previous exchange, but only its hand-off, never the framed command.
        assertFalse(prompts.last().contains("remember to stop the timer"), prompts.last())
        assertFalse(systemPrompts.joinToString("\n").contains("remember to stop the timer"))
    }

    @Test
    fun `a framed turn whose first reply is blank retries with the hand-off text and the non-tool instruction only`() =
        runTest(dispatcher) {
            val prompts = mutableListOf<String>()
            every { inferenceEngine.isReady } returns MutableStateFlow(true)
            // First pass: 0 tokens (blank). The retry produces a reply.
            every { inferenceEngine.generate(capture(prompts)) } returnsMany listOf(
                flowOf(GenerationResult.Complete(durationMs = 1L)),
                flowOf(GenerationResult.Token("Noted."), GenerationResult.Complete(durationMs = 1L)),
            )

            val viewModel = createViewModel(framedRouter())
            advanceUntilIdle()
            viewModel.onInputChanged(framedInput)
            viewModel.sendMessage()
            advanceUntilIdle()

            assertTrue(prompts.size >= 2, "Expected a blank first pass and a retry, got ${prompts.size}")
            val retry = prompts[1]
            assertTrue(retry.contains("turn the heater up a bit"), retry)
            assertTrue(retry.contains("[System: ${nonToolTurnInstruction()}]"), retry)
            assertFalse(retry.contains("remember to stop the timer"), retry)
        }

    @Test
    fun `a framed turn never runs the anaphoric list add, even when the previous message names the items`() =
        runTest(dispatcher) {
            val listInput = "add it to my shopping list, and turn the heater up a bit"
            val listFallThrough = QuickIntentRouter.RouteResult.FallThrough(
                input = listInput,
                frame = QuickIntentRouter.FallThroughFrame.Statement,
                handOff = "turn the heater up a bit",
                handOffNote = "Added 'it' to your shopping list",
            )
            val prompts = mutableListOf<String>()
            every { inferenceEngine.isReady } returns MutableStateFlow(true)
            every { inferenceEngine.generate(capture(prompts)) } returns
                flowOf(GenerationResult.Token("Sure."), GenerationResult.Complete(durationMs = 1L))

            val viewModel = createViewModel(framedRouter(listInput to listFallThrough))
            advanceUntilIdle()
            // The previous user message names the item, so an unframed "add it" would add milk.
            viewModel.onInputChanged("The only item is milk.")
            viewModel.sendMessage()
            advanceUntilIdle()
            clearMocks(skillRegistry, answers = false)

            viewModel.onInputChanged(listInput)
            viewModel.sendMessage()
            advanceUntilIdle()

            coVerify(exactly = 0) { skillRegistry.get("run_intent") }
            coVerify(exactly = 0) { skillExecutor.execute(any(), any()) }
            // A later title call may carry the raw text, so take the framed turn's own prompt.
            val framedPrompt = prompts.last { it.contains(nonToolTurnInstruction()) }
            assertTrue(framedPrompt.contains("turn the heater up a bit"), framedPrompt)
            assertFalse(framedPrompt.contains("add it to my shopping list"), framedPrompt)
        }

    @Test
    fun `a framed turn does not continue an active meal plan`() = runTest(dispatcher) {
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Sure."), GenerationResult.Complete(durationMs = 1L))
        coEvery { mealPlanSessionRepository.hasActiveSessionForConversation(any()) } returns true

        val viewModel = createViewModel(framedRouter())
        advanceUntilIdle()
        viewModel.onInputChanged(framedInput)
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify(exactly = 0) { mealPlannerCoordinator.ingestUserMessage(any(), any(), any(), any()) }
        coVerify(exactly = 0) { mealPlannerCoordinator.startOrResume(any()) }
        verify(atLeast = 1) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a conversation loads with no engine text for stored messages and replays their raw text`() = runTest(dispatcher) {
        val storedText = "the kettle note from last week"
        val systemPrompts = mutableListOf<String>()
        val epoch = MutableStateFlow(0L)
        val router = mockk<QuickIntentRouter>(relaxed = true)
        every { router.route(any()) } answers { realRouter.route(firstArg()) }
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.conversationEpoch } returns epoch
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Sure."), GenerationResult.Complete(durationMs = 1L))
        coEvery { inferenceEngine.updateSystemPrompt(capture(systemPrompts)) } just runs
        coEvery { conversationRepository.getMessagesOnce(any()) } returns listOf(
            com.kernel.ai.core.memory.entity.MessageEntity(
                id = "msg-user",
                conversationId = "conv-existing",
                role = "user",
                content = storedText,
                thinkingText = null,
                timestamp = 1L,
            ),
            com.kernel.ai.core.memory.entity.MessageEntity(
                id = "msg-assistant",
                conversationId = "conv-existing",
                role = "assistant",
                content = "Noted.",
                thinkingText = null,
                timestamp = 2L,
            ),
        )

        val viewModel = createViewModel(router)
        advanceUntilIdle()
        assertTrue(viewModel.getConversationAsText().contains(storedText))
        // The load does not route stored messages: no engine text is derived until the history replay needs it.
        verify(exactly = 0) { router.route(storedText) }

        epoch.value = 1L
        viewModel.onInputChanged("tell me a joke")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(systemPrompts.last().contains(storedText), systemPrompts.last())
    }

    @Test
    fun `a framed turn asks the cultural corpus with the hand-off text, not the framed message`() = runTest(dispatcher) {
        val culturalInput = "so what are they called in New Zealand, and turn the heater up a bit"
        val culturalFallThrough = QuickIntentRouter.RouteResult.FallThrough(
            input = culturalInput,
            frame = QuickIntentRouter.FallThroughFrame.Question,
            handOff = "what are they called in New Zealand?",
        )
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Sure."), GenerationResult.Complete(durationMs = 1L))
        coEvery { ragRepository.getCulturalContext(query = any()) } returns "NZ cultural block"

        val viewModel = createViewModel(framedRouter(culturalInput to culturalFallThrough))
        advanceUntilIdle()
        // A prior user turn is needed: the immediate-context path resolves the anaphor from it.
        viewModel.onInputChanged("kumara is a sweet potato")
        viewModel.sendMessage()
        advanceUntilIdle()
        viewModel.onInputChanged(culturalInput)
        viewModel.sendMessage()
        advanceUntilIdle()

        val handOff = FramedTurnGate.handOffText(culturalFallThrough)
        coVerify(atLeast = 1) {
            ragRepository.getCulturalContext(query = "kumara is a sweet potato $handOff")
        }
        coVerify(exactly = 0) {
            ragRepository.getCulturalContext(query = match { it.contains(culturalInput) })
        }
    }

    @Test
    fun `a framed turn retrieves RAG context for the hand-off, not the framed message`() = runTest(dispatcher) {
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("Sure."), GenerationResult.Complete(durationMs = 1L))

        val viewModel = createViewModel(framedRouter())
        advanceUntilIdle()
        viewModel.onInputChanged(framedInput)
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify(atLeast = 1) {
            ragRepository.getRelevantContext(query = FramedTurnGate.handOffText(framedFallThrough), conversationId = any(), maxTokens = any())
        }
        coVerify(exactly = 0) {
            ragRepository.getRelevantContext(query = framedInput, conversationId = any(), maxTokens = any())
        }
    }

    private fun createViewModel(router: QuickIntentRouter = realRouter): ChatViewModel = ChatViewModel(
        savedStateHandle = SavedStateHandle(mapOf("conversationId" to "conv-existing")),
        speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
        chatPreferences = chatPreferences,
        voiceInputPreferences = voiceInputPreferences,
        kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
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
    )

    // ADR 0023, #2668: the hand-off is saved at send time, replayed on reopen, and the framed gate is per generation.

    private val framedHandOff: String get() = FramedTurnGate.handOffText(framedFallThrough)

    @Test
    fun `a framed message saves its hand-off to engine content at send time`() = runTest(dispatcher) {
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.generate(any()) } returns flowOf(GenerationResult.Complete(durationMs = 1L))

        val viewModel = createViewModel(framedRouter())
        advanceUntilIdle()
        viewModel.onInputChanged(framedInput)
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify { conversationRepository.saveEngineContent(any(), framedHandOff) }
    }

    @Test
    fun `a non-framed message stores no engine content`() = runTest(dispatcher) {
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.generate(any()) } returns flowOf(GenerationResult.Complete(durationMs = 1L))

        val viewModel = createViewModel(framedRouter())
        advanceUntilIdle()
        viewModel.onInputChanged("tell me a joke")
        viewModel.sendMessage()
        advanceUntilIdle()

        coVerify(exactly = 0) { conversationRepository.saveEngineContent(any(), any()) }
    }

    @Test
    fun `reopening a chat replays the framed hand-off, never the full framed message`() = runTest(dispatcher) {
        val engineTexts = mutableListOf<String>()
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        coEvery { inferenceEngine.updateSystemPrompt(capture(engineTexts)) } just runs
        every { inferenceEngine.generate(capture(engineTexts)) } returns flowOf(GenerationResult.Complete(durationMs = 1L))
        coEvery { conversationRepository.getMessagesOnce(any()) } returns listOf(
            MessageEntity(
                id = "u1", conversationId = "conv-existing", role = "user", content = framedInput,
                thinkingText = null, timestamp = 1L, engineContent = framedHandOff,
            ),
            MessageEntity(
                id = "a1", conversationId = "conv-existing", role = "assistant", content = "Added.",
                thinkingText = null, timestamp = 2L,
            ),
        )

        val viewModel = createViewModel(framedRouter())
        advanceUntilIdle()
        viewModel.onInputChanged("tell me a joke")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertTrue(engineTexts.any { it.contains("turn the heater up a bit") }, engineTexts.toString())
        assertTrue(engineTexts.none { it.contains("remember to stop the timer") }, engineTexts.toString())
    }

    @Test
    fun `opening a chat routes no stored message`() = runTest(dispatcher) {
        val router = spyk(QuickIntentRouter())
        coEvery { conversationRepository.getMessagesOnce(any()) } returns listOf(
            MessageEntity(
                id = "u1", conversationId = "conv-existing", role = "user", content = framedInput,
                thinkingText = null, timestamp = 1L, engineContent = framedHandOff,
            ),
            MessageEntity(
                id = "u2", conversationId = "conv-existing", role = "user", content = "remind me to cancel the alarm",
                thinkingText = null, timestamp = 2L,
            ),
        )

        createViewModel(router)
        advanceUntilIdle()

        verify(exactly = 0) { router.route(any()) }
        verify(exactly = 0) { router.routePayload(any(), any()) }
    }

    @Test
    fun `an overlapping send does not clear a framed turn's gate, and the new turn runs ungated`() = runTest(dispatcher) {
        // The gate armed on the toolset right now, and the gate each generation ran under, with its prompt.
        var armedNow: FramedTurnGate? = null
        val gateByPrompt = mutableListOf<Pair<String, String?>>()
        // The test double keeps the toolset's contract: one owner at a time, the gate armed for the owner's block only.
        val gateLock = Mutex()
        coEvery { kernelAIToolSet.withFramedTurnGate<Any?>(any(), any()) } coAnswers {
            val gate = firstArg<FramedTurnGate?>()
            val block = secondArg<suspend () -> Any?>()
            gateLock.withLock {
                armedNow = gate
                try {
                    block()
                } finally {
                    armedNow = null
                }
            }
        }
        val releaseFramedTurn = CompletableDeferred<Unit>()
        var generations = 0
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.generate(any()) } answers {
            val prompt = firstArg<String>()
            generations += 1
            val isFirstTurnPass = generations == 1
            flow {
                // Read when the pass runs: the gate is armed for a generation only once its flow is collected.
                gateByPrompt.add(prompt to armedNow?.handOffText)
                if (isFirstTurnPass) releaseFramedTurn.await()
                emit(GenerationResult.Complete(durationMs = 1L))
            }
        }

        val viewModel = createViewModel(framedRouter())
        advanceUntilIdle()
        viewModel.onInputChanged(framedInput)
        viewModel.sendMessage()
        advanceUntilIdle()
        // The framed turn is still generating. A second send starts now.
        viewModel.onInputChanged("tell me a joke")
        viewModel.sendMessage()
        advanceUntilIdle()

        // While the framed turn generates, the second send has not cleared or replaced its gate.
        assertEquals(framedHandOff, armedNow?.handOffText)

        releaseFramedTurn.complete(Unit)
        advanceUntilIdle()

        val framedPasses = gateByPrompt.filter { it.first.contains("turn the heater up a bit") }
        val newTurnPasses = gateByPrompt.filter { it.first.contains("tell me a joke") && !it.first.contains("turn the heater") }
        assertTrue(framedPasses.isNotEmpty(), gateByPrompt.toString())
        assertTrue(framedPasses.all { it.second == framedHandOff }, gateByPrompt.toString())
        assertTrue(newTurnPasses.isNotEmpty(), gateByPrompt.toString())
        assertTrue(newTurnPasses.all { it.second == null }, gateByPrompt.toString())
    }
}

