package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.inference.InferenceGenerationService
import com.kernel.ai.core.memory.dao.QuickActionDao
import com.kernel.ai.core.memory.entity.QuickActionEntity
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.PlaceDidYouMeanSuggester
import com.kernel.ai.core.skills.intent.PlaceQuestionOffers
import com.kernel.ai.core.skills.intent.PlaceSuggestion
import com.kernel.ai.core.skills.intent.lookupMissQuestion
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.voice.SpeechStopCoordinator
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceNotice
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceOutputStreamingSession
import com.kernel.ai.core.voice.VoiceSpeakRequest
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #2230: the geocoder-miss offer on the Actions screen. A weather request whose place the geocoder misses asks
 * "Did you mean <place>?" by voice, with the same yes/no and silence rules as the #2079 question. A yes runs the
 * request's own shape with the place swapped ("7 day forecast for Rupeo" → "7 day forecast for Ruapehu").
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ActionsPlaceMissOfferTest {

    private val dispatcher = StandardTestDispatcher()

    private val quickIntentRouter: QuickIntentRouter = mockk()
    private val skillRegistry: SkillRegistry = mockk()
    private val quickActionDao: QuickActionDao = mockk()
    private val voiceInputController: VoiceInputController = mockk()
    private val voiceOutputController: VoiceOutputController = mockk()
    private val speechStopCoordinator = SpeechStopCoordinator(voiceOutputController)
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk()
    private val startListeningCuePlayer: StartListeningCuePlayer = mockk(relaxed = true)
    private val voiceInputPreferences: com.kernel.ai.core.voice.VoiceInputPreferences = mockk(relaxed = true)
    private val suggester: PlaceDidYouMeanSuggester = mockk()
    private val offers = PlaceQuestionOffers()
    private val voiceInputEvents = MutableSharedFlow<VoiceInputEvent>()
    private val voiceInputNotices = MutableSharedFlow<VoiceNotice>(replay = 1)
    private val voiceOutputEvents = MutableSharedFlow<VoiceOutputEvent>()
    private val spokenResponsesEnabled = MutableStateFlow(true)
    private val placeDidYouMeanOn = MutableStateFlow(true)

    /** Text appended through streaming sessions; non-slot replies such as the drop notice go this way. */
    private val streamedText = mutableListOf<String>()

    /** Every weather call, in order, so a test can see whether Rupeo ran again after a no. */
    private val weatherRuns = mutableListOf<SkillCall>()
    private val weatherSkill: Skill = object : Skill {
        override val name = "get_weather"
        override val description = "Weather"
        override val schema = SkillSchema()

        override suspend fun execute(call: SkillCall): SkillResult {
            weatherRuns += call
            return when (call.arguments["location"]) {
                "Rupeo" -> {
                    offers.offer(lookupMissQuestion("Rupeo", PlaceSuggestion("Ruapehu", 0..4)))
                    SkillResult.DirectReply(content = "Did you mean Ruapehu?")
                }
                else -> SkillResult.DirectReply(content = "7-day forecast for ${call.arguments["location"]}: fine.")
            }
        }
    }

    private val prompt = "Did you mean Ruapehu?"
    private val retryPrompt = "Sorry, I didn't catch that. $prompt"
    private val dropped = "Okay, I didn't act on that."
    private val politeEnd = "Okay. Try another place, like \"weather in Brisbane\"."

    private lateinit var viewModel: ActionsViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        weatherRuns.clear()
        streamedText.clear()
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0
        every { quickActionDao.observeAll() } returns flowOf(emptyList<QuickActionEntity>())
        coEvery { quickActionDao.insert(any()) } just Runs
        every { voiceInputController.events } returns voiceInputEvents
        every { voiceInputController.notices } returns voiceInputNotices
        every { voiceInputController.stopListening() } just Runs
        coEvery { voiceInputController.prewarm() } just Runs
        coEvery {
            voiceInputController.startListening(VoiceCaptureMode.SlotReply)
        } returns VoiceInputStartResult.Started(1L)
        coEvery { voiceOutputController.warmUp() } returns VoiceOutputResult.Spoken
        coEvery { voiceOutputController.speak(any()) } returns VoiceOutputResult.Spoken
        every { voiceOutputController.events } returns voiceOutputEvents
        every { voiceOutputController.stop() } just Runs
        coEvery { voiceOutputController.openStreamingSession(any()) } answers {
            object : VoiceOutputStreamingSession {
                override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
                    streamedText += text
                    return VoiceOutputResult.Spoken
                }
            }
        }
        every { voiceOutputPreferences.spokenResponsesEnabled } returns spokenResponsesEnabled
        every { voiceOutputPreferences.autoSpeak } returns flowOf(true)
        every { voiceOutputPreferences.maxSpokenSentences } returns flowOf(0)
        every { voiceOutputPreferences.placeDidYouMeanEnabled } returns placeDidYouMeanOn
        every { quickIntentRouter.pendingSlotFor(any(), any()) } returns null
        every { quickIntentRouter.isEmergencyCall(any(), any()) } returns false

        // No pre-route near miss: the place question in this file only comes from the geocoder-miss offer.
        every { suggester.suggest(any()) } returns null

        every { quickIntentRouter.route("7 day forecast for Rupeo") } returns weatherIntent("Rupeo")
        every { quickIntentRouter.route("7 day forecast for Ruapehu") } returns weatherIntent("Ruapehu")
        every { skillRegistry.get("get_weather") } returns weatherSkill

        viewModel = newViewModel()
    }

    private fun newViewModel() = ActionsViewModel(
        quickIntentRouter = quickIntentRouter,
        slotValidationRegistry = SlotValidationRegistry(),
        skillRegistry = skillRegistry,
        quickActionDao = quickActionDao,
        speechStopCoordinator = speechStopCoordinator,
        voiceInputController = voiceInputController,
        voiceOutputController = voiceOutputController,
        voiceOutputPreferences = voiceOutputPreferences,
        startListeningCuePlayer = startListeningCuePlayer,
        voiceInputPreferences = voiceInputPreferences,
        kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
        placeDidYouMeanSuggester = suggester,
        placeQuestionOffers = offers,
            savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
    )

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
    }

    /** The place-question matcher runs on Dispatchers.Default in real time; pump the scheduler for ~1 s to let it land. */
    private fun TestScope.settle() {
        repeat(200) {
            Thread.sleep(5)
            runCurrent()
        }
        advanceUntilIdle()
    }

    @Test
    fun `the place question keeps its voice hold until it is spoken and stopped (#2264)`() = runTest(dispatcher) {
        mockkObject(InferenceGenerationService.Companion)
        every { InferenceGenerationService.holdForAcceptedReply() } returns 7
        every { InferenceGenerationService.endVoiceHandoff(any()) } just Runs
        try {
            viewModel.executeAction("7 day forecast for Rupeo", InputMode.Voice)
            settle()
            verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(7) }

            finishSpeech(prompt)
            verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(7) }
        } finally {
            unmockkObject(InferenceGenerationService.Companion)
        }
    }

    @Test
    fun `voice miss asks the offer and runs nothing until a yes`() = runTest(dispatcher) {
        viewModel.executeAction("7 day forecast for Rupeo", InputMode.Voice)
        settle()

        coVerify(exactly = 1) { voiceOutputController.speak(match<VoiceSpeakRequest> { it.text == prompt }) }
        coVerify(exactly = 0) { quickActionDao.insert(match { it.resultText == "Did you mean Ruapehu?" }) }
        assertEquals(listOf("Rupeo"), weatherRuns.map { it.arguments["location"] })

        finishSpeech(prompt)
        coVerify(exactly = 1) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
    }

    @Test
    fun `yes runs the request's own shape with the suggested place, once`() = runTest(dispatcher) {
        viewModel.executeAction("7 day forecast for Rupeo", InputMode.Voice)
        settle()
        finishSpeech(prompt)

        viewModel.onSlotReply("Yes")
        settle()

        coVerify(exactly = 1) { quickIntentRouter.route("7 day forecast for Ruapehu") }
        assertEquals(listOf("Rupeo", "Ruapehu"), weatherRuns.map { it.arguments["location"] })
        coVerify(exactly = 1) {
            quickActionDao.insert(match { it.resultText == "7-day forecast for Ruapehu: fine." })
        }
    }

    @Test
    fun `no ends politely and does not run the heard place again`() = runTest(dispatcher) {
        viewModel.executeAction("7 day forecast for Rupeo", InputMode.Voice)
        settle()
        finishSpeech(prompt)

        viewModel.onSlotReply("No")
        settle()

        assertEquals(1, streamedText.count { it.contains("Try another place") })
        assertEquals(listOf("Rupeo"), weatherRuns.map { it.arguments["location"] })
    }

    @Test
    fun `two silences re-ask then drop without running anything`() = runTest(dispatcher) {
        viewModel.executeAction("7 day forecast for Rupeo", InputMode.Voice)
        settle()
        finishSpeech(prompt)

        silentReply()
        finishSpeech(retryPrompt)
        silentReply()
        finishSpeech(retryPrompt)
        coVerify(exactly = 3) { voiceInputController.startListening(VoiceCaptureMode.SlotReply) }
        silentReply()
        advanceUntilIdle()

        assertEquals(1, streamedText.count { it.contains(dropped) })
        assertEquals(listOf("Rupeo"), weatherRuns.map { it.arguments["location"] })
    }

    @Test
    fun `typed input answers the offer too`() = runTest(dispatcher) {
        viewModel.executeAction("7 day forecast for Rupeo", InputMode.Text)
        settle()
        coVerify(exactly = 1) {
            quickActionDao.insert(match { it.resultText == prompt })
        }
        coVerify(exactly = 0) { voiceOutputController.speak(match<VoiceSpeakRequest> { it.text == prompt }) }

        viewModel.executeAction("yes", InputMode.Text)
        settle()

        assertEquals(listOf("Rupeo", "Ruapehu"), weatherRuns.map { it.arguments["location"] })
    }

    @Test
    fun `typed no ends politely`() = runTest(dispatcher) {
        viewModel.executeAction("7 day forecast for Rupeo", InputMode.Text)
        settle()

        viewModel.executeAction("no", InputMode.Text)
        settle()

        coVerify(exactly = 1) { quickActionDao.insert(match { it.resultText == politeEnd }) }
        assertEquals(listOf("Rupeo"), weatherRuns.map { it.arguments["location"] })
    }

    @Test
    fun `an offer left by another surface never prompts an unrelated command`() = runTest(dispatcher) {
        // Chat (or another run) left an offer behind. The next command must not speak it.
        offers.offer(lookupMissQuestion("Porirwa", PlaceSuggestion("Porirua", 0..6)))
        every { quickIntentRouter.route("7 day forecast for Ruapehu") } returns weatherIntent("Ruapehu")
        coEvery { skillRegistry.get("get_weather") } returns weatherSkill
        viewModel.executeAction("7 day forecast for Ruapehu", InputMode.Voice)
        settle()

        coVerify(exactly = 0) { voiceOutputController.speak(match<VoiceSpeakRequest> { it.text == "Did you mean Porirua?" }) }
        verify(exactly = 0) { quickIntentRouter.route("yes") }
        assertEquals(listOf("Ruapehu"), weatherRuns.map { it.arguments["location"] })
    }

    private fun weatherIntent(location: String) = QuickIntentRouter.RouteResult.RegexMatch(
        QuickIntentRouter.MatchedIntent(
            intentName = "get_weather",
            params = mapOf("location" to location),
        ),
    )

    /** Emulates TTS of [spoken] finishing, then the 350 ms mic re-arm. */
    private suspend fun TestScope.finishSpeech(spoken: String) {
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(spoken))
        runCurrent()
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        advanceTimeBy(350)
        runCurrent()
    }

    private suspend fun TestScope.silentReply() {
        voiceInputEvents.emit(
            VoiceInputEvent.Error(VoiceCaptureMode.SlotReply, "Didn't hear anything.", captureSessionId = 1L),
        )
        runCurrent()
    }
}
