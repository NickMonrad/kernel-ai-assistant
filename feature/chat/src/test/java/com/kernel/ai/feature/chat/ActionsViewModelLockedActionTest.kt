package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.inference.InferenceGenerationService
import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.memory.dao.QuickActionDao
import com.kernel.ai.core.memory.entity.QuickActionEntity
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.intent.LockedActionReplies
import com.kernel.ai.core.skills.slot.SlotSpec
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
import io.mockk.clearMocks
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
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
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * #2673 (PR #2682): the voice quick action on a locked phone (wake word or side key overlay). A HIGH call is handed to
 * chat, which asks the question aloud; the next voice command while it waits is its answer, sent to the conversation
 * that asked. Slots are asked first and a slot answer never confirms.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ActionsViewModelLockedActionTest {

    private val dispatcher = StandardTestDispatcher()

    private val quickIntentRouter: QuickIntentRouter = mockk(relaxed = true)
    private val skillRegistry: SkillRegistry = mockk()
    private val quickActionDao: QuickActionDao = mockk()
    private val voiceInputController: VoiceInputController = mockk(relaxed = true)
    private val voiceOutputController: VoiceOutputController = mockk(relaxed = true)
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk()
    private val voiceInputEvents = MutableSharedFlow<VoiceInputEvent>()
    private val voiceOutputEvents = MutableSharedFlow<VoiceOutputEvent>()

    private val runs = mutableListOf<SkillCall>()
    private val runIntent = object : Skill {
        override val name = "run_intent"
        override val description = "Run intent"
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult {
            runs += call
            return result
        }
    }

    private var result: SkillResult = SkillResult.Success("done")
    private var locked = true
    private var optIn = true
    private var nextHold = 100
    private lateinit var viewModel: ActionsViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0
        mockkObject(InferenceGenerationService.Companion)
        every { InferenceGenerationService.endVoiceHandoff(any()) } just Runs
        locked = true
        optIn = true
        runs.clear()
        LockedActionGate.install(locked = { locked }, optIn = { optIn })
        LockedActionGate.beginTurn(null)
        LockedActionGate.cancelPending()

        every { quickActionDao.observeAll() } returns flowOf(emptyList<QuickActionEntity>())
        coEvery { quickActionDao.insert(any()) } just Runs
        every { skillRegistry.get(any()) } answers { if (firstArg<String>() == "run_intent") runIntent else null }
        every { voiceInputController.events } returns voiceInputEvents
        every { voiceInputController.notices } returns MutableSharedFlow<VoiceNotice>(replay = 1)
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        coEvery { voiceOutputController.openStreamingSession(any()) } returns object : VoiceOutputStreamingSession {
            override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult = VoiceOutputResult.Spoken
        }
        coEvery { voiceOutputController.speak(any()) } returns VoiceOutputResult.Spoken
        every { voiceOutputController.events } returns voiceOutputEvents
        every { voiceOutputController.replyAccepted } returns MutableStateFlow(false)
        every { voiceOutputPreferences.spokenResponsesEnabled } returns MutableStateFlow(true)
        every { voiceOutputPreferences.autoSpeak } returns flowOf(true)
        every { voiceOutputPreferences.maxSpokenSentences } returns flowOf(0)
        every { voiceOutputPreferences.placeDidYouMeanEnabled } returns flowOf(false)
        every { quickIntentRouter.pendingSlotFor(any(), any()) } returns null
        every { quickIntentRouter.nextMissingSlot(any(), any()) } returns null

        viewModel = newViewModel()
    }

    private fun newViewModel(carryOnChat: CarryOnChat? = null) = ActionsViewModel(
        quickIntentRouter = quickIntentRouter,
        slotValidationRegistry = SlotValidationRegistry(),
        skillRegistry = skillRegistry,
        quickActionDao = quickActionDao,
        speechStopCoordinator = SpeechStopCoordinator(voiceOutputController),
        voiceInputController = voiceInputController,
        voiceOutputController = voiceOutputController,
        voiceOutputPreferences = voiceOutputPreferences,
        startListeningCuePlayer = mockk<StartListeningCuePlayer>(relaxed = true),
        voiceInputPreferences = mockk(relaxed = true),
        savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        kokoroBackgroundWarmUp = mockk(relaxed = true),
        carryOnChat = carryOnChat,
    )

    @AfterEach
    fun tearDown() {
        LockedActionGate.install(locked = { false }, optIn = { false })
        LockedActionGate.cancelPending()
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
        unmockkObject(InferenceGenerationService.Companion)
    }

    private fun routeRemoval(text: String) {
        every { quickIntentRouter.route(text) } returns QuickIntentRouter.RouteResult.RegexMatch(
            QuickIntentRouter.MatchedIntent("remove_important_date", mapOf("label" to "gate test day")),
        )
    }

    @Test
    fun `locked with the setting ON, a voice HIGH request is handed to chat for its spoken question, not refused (#2682 item 3)`() =
        runTest(dispatcher) {
            val events = mutableListOf<ActionsViewModel.UiEvent>()
            backgroundScope.launch { viewModel.events.collect { events += it } }
            routeRemoval("delete gate test day from my important dates")

            viewModel.executeAction("delete gate test day from my important dates", InputMode.Voice, holdSeq = 7)
            advanceUntilIdle()

            assertTrue(runs.isEmpty(), "nothing runs before the spoken yes")
            assertEquals(
                listOf(ActionsViewModel.UiEvent.NavigateToChat("delete gate test day from my important dates", speakResponse = true, holdSeq = 7)),
                events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>(),
            )
            assertTrue(LockedActionGate.handoffWaitingFor("delete gate test day from my important dates"))
        }

    @Test
    fun `a typed Actions request for a HIGH action still says open chat and holds nothing`() = runTest(dispatcher) {
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        backgroundScope.launch { viewModel.events.collect { events += it } }
        routeRemoval("delete gate test day from my important dates")

        viewModel.executeAction("delete gate test day from my important dates", InputMode.Text)
        advanceUntilIdle()

        assertTrue(runs.isEmpty())
        assertTrue(events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>().isEmpty())
        assertFalse(LockedActionGate.handoffWaitingFor("delete gate test day from my important dates"))
        io.mockk.coVerify {
            quickActionDao.insert(match { it.resultText == LockedActionReplies.OPEN_CHAT })
        }
    }

    @Test
    fun `while a held action waits, the next voice command goes to the conversation that asked (#2682 item 2)`() =
        runTest(dispatcher) {
            LockedActionGate.beginTurn("conv-hold")
            LockedActionGate.check(SkillCall("remove_important_date", mapOf("label" to "gate test day"), route = IntentRoute.LLM_TOOL))
            assertTrue(LockedActionGate.isHeldIn("conv-hold"))
            val events = mutableListOf<ActionsViewModel.UiEvent>()
            backgroundScope.launch { viewModel.events.collect { events += it } }

            viewModel.executeAction("no", InputMode.Voice, holdSeq = 9)
            advanceUntilIdle()

            assertEquals(
                listOf(ActionsViewModel.UiEvent.NavigateToChat("no", speakResponse = true, holdSeq = 9, conversationId = "conv-hold")),
                events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>(),
            )
            io.mockk.verify(exactly = 0) { quickIntentRouter.route("no") }
            assertTrue(LockedActionGate.isHeldIn("conv-hold"), "the hold waits for that conversation to answer it")
        }

    @Test
    fun `an answer that runs before the Actions screen collects its events still reaches the asking conversation (S21, 17 Dec)`() =
        runTest(dispatcher) {
            LockedActionGate.beginTurn("conv-hold")
            LockedActionGate.check(SkillCall("remove_important_date", mapOf("label" to "gate test day"), route = IntentRoute.LLM_TOOL))

            // A quick action delivered to a stopped screen runs before ActionsScreen subscribes.
            viewModel.executeAction("yes", InputMode.Voice, holdSeq = 3)
            runCurrent()
            val events = mutableListOf<ActionsViewModel.UiEvent>()
            backgroundScope.launch { viewModel.events.collect { events += it } }
            advanceUntilIdle()

            assertEquals(
                listOf(ActionsViewModel.UiEvent.NavigateToChat("yes", speakResponse = true, holdSeq = 3, conversationId = "conv-hold")),
                events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>(),
            )
        }

    @Test
    fun `slots are asked first, the slot answer yes never confirms, and the question reads back the whole action (#2682 item 4)`() =
        runTest(dispatcher) {
            val events = mutableListOf<ActionsViewModel.UiEvent>()
            backgroundScope.launch { viewModel.events.collect { events += it } }
            every { quickIntentRouter.route("send a text to Mum") } returns QuickIntentRouter.RouteResult.NeedsSlot(
                intent = QuickIntentRouter.MatchedIntent(intentName = "send_sms", params = mapOf("contact" to "Mum")),
                missingSlot = SlotSpec(name = "message", promptTemplate = "What would you like to say to {contact}?"),
            )

            viewModel.executeAction("send a text to Mum", InputMode.Voice)
            advanceUntilIdle()
            // The slot question comes first: no gate question, nothing held, nothing run.
            assertEquals("send_sms", viewModel.pendingSlot.value?.request?.intentName)
            assertFalse(LockedActionGate.handoffWaitingFor("send a text to Mum"))

            viewModel.onSlotReply("yes", InputMode.Voice)
            advanceUntilIdle()

            assertTrue(runs.isEmpty(), "a slot answer of yes must not confirm the send: runs=$runs")
            assertEquals(
                listOf(ActionsViewModel.UiEvent.NavigateToChat("send a text to Mum", speakResponse = true)),
                events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>(),
            )
            io.mockk.coVerify {
                quickActionDao.insert(match { it.resultText == "Text Mum “yes”? Say yes to send it." })
            }
            assertTrue(LockedActionGate.handoffWaitingFor("send a text to Mum"))
        }

    @Test
    fun `M3, a voice command that is not yes or no cancels a live hold and runs as itself (#2682 M3)`() = runTest(dispatcher) {
        LockedActionGate.beginTurn("conv-hold")
        LockedActionGate.check(SkillCall("remove_important_date", mapOf("label" to "gate test day"), route = IntentRoute.LLM_TOOL))
        assertTrue(LockedActionGate.isHeldIn("conv-hold"))
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        backgroundScope.launch { viewModel.events.collect { events += it } }
        every { quickIntentRouter.route("set a timer for 5 minutes") } returns QuickIntentRouter.RouteResult.RegexMatch(
            QuickIntentRouter.MatchedIntent("set_timer", mapOf("minutes" to "5")),
        )

        viewModel.executeAction("set a timer for 5 minutes", InputMode.Voice, holdSeq = 5)
        advanceUntilIdle()

        assertFalse(LockedActionGate.isHeldIn("conv-hold"), "the hold is cancelled by a command that is not an answer")
        assertTrue(events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>().isEmpty(), "$events")
        assertTrue(runs.any { it.arguments["intent_name"] == "set_timer" }, "the timer runs in Actions: $runs")
    }

    /** The real router's answers. The skill is a recorder, so nothing dials. */
    private fun useRealRouter() {
        val router = QuickIntentRouter()
        every { quickIntentRouter.route(any()) } answers { router.route(firstArg()) }
        every { quickIntentRouter.isEmergencyCall(any(), any()) } answers { router.isEmergencyCall(firstArg(), secondArg()) }
        every { quickIntentRouter.pendingSlotFor(any(), any()) } answers { router.pendingSlotFor(firstArg(), secondArg()) }
    }

    @ParameterizedTest
    @CsvSource(
        value = [
            "turn on the lights and call 111,111",
            "turn on the torch and call 111,111",
            "turn on the lights and call one one one,111",
            "call 111 and text mum,111",
            "call 111 and turn on the torch,111",
            "stop the music and call an ambulance,an ambulance",
            "set a timer for 5 minutes and call the police,the police",
            "turn on the torch and call the police and call an ambulance,the police",
            "he's not breathing call 111 and turn on the torch,111",
            "text Sam Wilson and call 111,111",
            "call 111 and add milk to the shopping list,111",
            "call one one one and add milk to the shopping list,111",
            "he told me to get out call the police,the police",
            "turn on the torch and call triple nought,000",
        ],
    )
    fun `a joined emergency request opens the dialler here, with no screen to collect a hand-off`(query: String, contact: String) =
        runTest(dispatcher) {
            useRealRouter()
            for (mode in InputMode.entries) for (lockedPhone in listOf(true, false)) for (screenFirst in listOf(true, false)) {
                val case = "$mode locked=$lockedPhone screenFirst=$screenFirst"
                locked = lockedPhone
                runs.clear()
                viewModel = newViewModel()
                val events = mutableListOf<ActionsViewModel.UiEvent>()
                val collector = { backgroundScope.launch { viewModel.events.collect { events += it } } }
                val early = if (screenFirst) collector() else null
                runCurrent()

                viewModel.executeAction(query, mode, holdSeq = 4)
                advanceUntilIdle()
                val job = early ?: collector()
                advanceUntilIdle()

                assertEquals(listOf(mapOf("intent_name" to "make_call", "contact" to contact)), runs.map { it.arguments }, case)
                assertTrue(events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>().isEmpty(), "$case $events")
                job.cancel()
            }
        }

    /** #2990: before, the save left with the hand-off, and both were lost when no screen listened. */
    @ParameterizedTest
    @ValueSource(strings = ["Note that the bins go out on Tuesday. I've fallen.", "Make a note that the bins go out on Tuesday. I've fallen.", "Remember the bins go out on Tuesday. I've fallen."])
    fun `a note beside words for the model is saved here, with no screen to collect the hand-off`(query: String) = runTest(dispatcher) {
        useRealRouter()
        locked = false
        for (mode in InputMode.entries) for (hasScreen in listOf(true, false)) {
            runs.clear()
            viewModel = newViewModel()
            val events = mutableListOf<ActionsViewModel.UiEvent>()
            val screen = if (hasScreen) backgroundScope.launch { viewModel.events.collect { events += it } } else null
            viewModel.executeAction(query, mode, holdSeq = 4)
            advanceUntilIdle()

            assertEquals(listOf("the bins go out on Tuesday. I've fallen"), runs.map { it.arguments["content"] }, "$mode $hasScreen")
            assertEquals(if (hasScreen) listOf(query) else emptyList(), events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>().map { it.query })
            assertEquals(if (hasScreen) 1 else 0, SavedInPlace.take(query).size)
            screen?.cancel()
        }
    }

    /** #2990: a save that fails or asks was dropped with the hand-off, with no reply and no history row. */
    @Test
    fun `with no screen, a note says what happened to it, also when the save fails or asks`() = runTest(dispatcher) {
        useRealRouter()
        val query = "Note that my passport runs out in May, this is important. When should I renew it?"
        val spoken = mutableListOf<String>()
        coEvery { voiceOutputController.openStreamingSession(any()) } returns object : VoiceOutputStreamingSession {
            override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult = VoiceOutputResult.Spoken.also { spoken += text }
        }
        coEvery { voiceOutputController.speak(any()) } answers { VoiceOutputResult.Spoken.also { spoken += firstArg<VoiceSpeakRequest>().text } }
        val replies = mapOf(
            SkillResult.DirectReply("What would you like me to remember?") to "What would you like me to remember?",
            SkillResult.Failure("save_memory", "I couldn't save that.") to "Action failed: I couldn't save that.",
            SkillResult.Success("Saved your note.") to "Saved your note.",
        )
        for ((saveResult, reply) in replies) for (mode in InputMode.entries) for (isLocked in listOf(true, false)) {
            val case = "$reply $mode locked=$isLocked"
            result = saveResult
            locked = isLocked
            runs.clear()
            spoken.clear()
            clearMocks(quickActionDao, answers = false)
            val holdSeq = nextHold++
            viewModel = newViewModel()
            viewModel.executeAction(query, mode, holdSeq = holdSeq)
            advanceUntilIdle()

            assertEquals(1, runs.size, case)
            coVerify(exactly = 1) { quickActionDao.insert(any()) }
            coVerify(exactly = 1) { quickActionDao.insert(match { it.resultText == reply && it.userQuery == query }) }
            // Every failed quick action is spoken with this line; the row says why.
            val line = if (saveResult is SkillResult.Failure) "That action failed. Check the action history for details." else reply
            assertEquals(if (mode == InputMode.Voice) line else null, spoken.lastOrNull(), case)
            // The hold lasts until the spoken reply ends (#2000).
            if (mode == InputMode.Voice) {
                verify(exactly = 0) { InferenceGenerationService.endVoiceHandoff(holdSeq) }
                voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
                advanceUntilIdle()
            }
            verify(exactly = 1) { InferenceGenerationService.endVoiceHandoff(holdSeq) }
            assertEquals(0, SavedInPlace.take(query).size, case)
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "add call 111 to my list and turn on the torch", "turn on the torch and set a timer for 5 minutes",
            "don't call 111 and turn on the torch", "turn on the torch and call Mum",
        ],
    )
    fun `another joined request runs nothing here`(query: String) = runTest(dispatcher) {
        useRealRouter()
        locked = false
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        backgroundScope.launch { viewModel.events.collect { events += it } }
        runCurrent()

        viewModel.executeAction(query, InputMode.Text)
        advanceUntilIdle()

        assertTrue(runs.none { it.arguments["intent_name"] == "make_call" }, "$runs")
        assertEquals(listOf(ActionsViewModel.UiEvent.NavigateToChat(query, speakResponse = false)), events)
    }

    @Test
    fun `the reply to a joined emergency request names what was not done (#3064)`() = runTest(dispatcher) {
        useRealRouter()
        for (mode in InputMode.entries) for (lockedPhone in listOf(true, false)) {
            locked = lockedPhone
            viewModel = newViewModel()
            viewModel.executeAction("turn on the torch and call 111", mode)
            advanceUntilIdle()
        }
        val reply = "done I haven't done the rest yet: turn on the torch. Ask me again."
        coVerify(exactly = 4) { quickActionDao.insert(match { it.resultText == reply }) }
        coVerify(exactly = 2) { voiceOutputController.openStreamingSession(match { "turn on the torch" in it.text }) }
    }

    @Test
    fun `a joined emergency request is not held up by an open question (#3064)`() = runTest(dispatcher) {
        useRealRouter()
        for (command in listOf("turn on the torch and call 111", "he's not breathing call 111 and turn on the torch")) {
            runs.clear()
            viewModel = newViewModel()
            viewModel.executeAction("remind me", InputMode.Voice)
            advanceUntilIdle()
            assertTrue(viewModel.pendingSlot.value != null, "the question is open")

            viewModel.executeAction(command, InputMode.Voice)
            advanceUntilIdle()

            assertEquals(listOf(mapOf("intent_name" to "make_call", "contact" to "111")), runs.map { it.arguments }, command)
            assertEquals(null, viewModel.pendingSlot.value)
        }
    }

    /** #3064: the voice normaliser adds "nine eleven" up to 20. As who to call it is 911. */
    @ParameterizedTest
    @CsvSource(
        "nine eleven,911", "one eleven,111", "one twelve,112", "nine one one,911", "triple zero,000",
        "Mum,", "Aroha Smith,", "oh two one five five five oh one two three,", "twenty one,",
    )
    fun `a spoken number as who to call keeps its digits`(answer: String, emergency: String?) = runTest(dispatcher) {
        useRealRouter()
        locked = false
        viewModel = newViewModel()
        viewModel.executeAction("make a call", InputMode.Voice)
        advanceUntilIdle()
        assertEquals("contact", viewModel.pendingSlot.value?.request?.missingSlot?.name)

        viewModel.onSlotReply(answer, InputMode.Voice)
        advanceUntilIdle()

        val call = runs.single().arguments
        assertEquals("make_call", call["intent_name"])
        val contact = call.getValue("contact")
        assertEquals(emergency != null, QuickIntentRouter().isEmergencyCall("call $contact"), "$answer -> $contact")
        val expected = if (emergency == null && VoiceCommandNormalizer.looksLikeStandaloneNumberPhrase(answer)) VoiceCommandNormalizer.normalizeSpokenNumbers(answer) else answer
        assertEquals(expected, contact)
        if (emergency != null) {
            val said = QuickIntentRouter().route("call $contact") as QuickIntentRouter.RouteResult.RegexMatch
            assertEquals(emergency, said.intent.params["contact"])
        }
    }

    @ParameterizedTest
    @CsvSource("911,911", "nine one one,911", "triple zero,000", "Emergency!,emergency services")
    fun `only an emergency number as a new command ends the open question (#3064)`(command: String, contact: String) = runTest(dispatcher) {
        useRealRouter()
        for (question in listOf("remind me", "make a call", "send a message")) {
            for (mode in listOf(InputMode.Voice, InputMode.Text)) {
                runs.clear()
                viewModel = newViewModel()
                viewModel.executeAction(question, InputMode.Voice)
                advanceUntilIdle()
                assertTrue(viewModel.pendingSlot.value != null, "$question asks something")
                runs.clear()
                viewModel.executeAction(command, mode)
                advanceUntilIdle()
                assertEquals(listOf(mapOf("intent_name" to "make_call", "contact" to contact)), runs.map { it.arguments }, "$question $mode")
            }
        }
    }

    // ── #3389: follow-ups go on in the last chat ──

    private val spoken = mutableListOf<String>()

    private fun carryOnTo(choice: CarryOnChat.Choice): CarryOnChat {
        every { quickIntentRouter.route(any()) } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }
        coEvery { voiceOutputController.openStreamingSession(any()) } returns object : VoiceOutputStreamingSession {
            override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
                spoken += text
                return VoiceOutputResult.Spoken
            }
        }
        return mockk {
            every { exchanges.takeChatAtRequest() } returns "on-screen"
            coEvery { forSpokenWords("on-screen") } returns choice
        }
    }

    @Test
    fun `a spoken follow-up goes on in the last chat and a typed one does not (#3389)`() = runTest(dispatcher) {
        val vm = newViewModel(carryOnTo(CarryOnChat.Choice.Same("chat-a")))
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }

        vm.executeAction("make it vegan", InputMode.Voice, holdSeq = 7)
        advanceUntilIdle()
        vm.executeAction("make it vegan", InputMode.Text)
        advanceUntilIdle()

        val handOffs = events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>()
        assertEquals(
            ActionsViewModel.UiEvent.NavigateToChat("make it vegan", speakResponse = true, holdSeq = 7, conversationId = "chat-a", carryOn = true),
            handOffs[0],
        )
        assertEquals(null, handOffs[1].conversationId)
        assertFalse(handOffs[1].carryOn)
    }

    @Test
    fun `a follow-up that may not go on while locked says so and opens a new chat (#3389)`() = runTest(dispatcher) {
        val vm = newViewModel(carryOnTo(CarryOnChat.Choice.NewWhileLocked))
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }

        vm.executeAction("what did I just ask", InputMode.Voice, holdSeq = 7)
        advanceUntilIdle()

        assertEquals("Your phone is locked, so this is a new chat.", spoken.joinToString(" ").trim())
        val handOff = events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>().single()
        assertEquals(null, handOff.conversationId)
        assertFalse(handOff.carryOn)
    }

    @Test
    fun `words for the model wait for the screen, and the user is told when none comes (#3389)`() = runTest(dispatcher) {
        val vm = newViewModel(carryOnTo(CarryOnChat.Choice.Same("chat-a")))
        vm.executeAction("make it vegan", InputMode.Voice, holdSeq = 7)
        testScheduler.advanceTimeBy(3_000)
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        val screen = launch { vm.events.collect { events += it } }
        advanceUntilIdle()
        assertEquals(1, events.filterIsInstance<ActionsViewModel.UiEvent.NavigateToChat>().size, "a late screen still gets the words")
        screen.cancel()
        advanceUntilIdle()

        spoken.clear()
        vm.executeAction("and a dessert", InputMode.Voice, holdSeq = 8)
        advanceUntilIdle()
        assertTrue(spoken.joinToString(" ").contains(LockedActionReplies.FAILED), "$spoken")
    }
}
