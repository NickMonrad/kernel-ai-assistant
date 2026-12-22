package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import kotlinx.coroutines.flow.MutableSharedFlow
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
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.LockedActionGate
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
 * ADR 0023 step 2 (a2.1b): a joined request in chat. Each clause runs through the clause runner, one card each, and a stop,
 * a failure or a hand-off follows the rules in the ADR. The router is a mock that returns a hand-built Clauses result.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelMultiClauseTest : ChatViewModelTestFixture() {

    @AfterEach
    override fun tearDown() {
        super.tearDown()
        // The lock gate is process-wide: put it back as the other chat tests expect it.
        LockedActionGate.install(locked = { false }, optIn = { false })
        LockedActionGate.cancelPending()
    }

    private val joinedInput = "set a timer for 5 minutes and turn on the torch"

    private val voiceInputEvents = MutableSharedFlow<VoiceInputEvent>(extraBufferCapacity = 8)

    /**
     * Seeds the conversation with a finished exchange, as a restored chat has it. The window is wide enough that the
     * context block is sent (a narrower window drops it, which is correct but not what these tests check).
     */
    private fun seedExchange() {
        every { inferenceEngine.resolvedMaxTokens } returns MutableStateFlow(7000)
        coEvery { modelSettingsRepository.getSettings(any()) } returns ModelSettingsEntity(
            modelId = "gemma_4_e4b",
            contextWindowSize = 7000,
            temperature = 0.7f,
            topP = 0.9f,
            topK = 64,
            showThinkingProcess = false,
            speculativeDecodingEnabled = false,
            updatedAt = 1L,
        )
        coEvery { conversationRepository.getMessagesOnce(any()) } returns listOf(
            MessageEntity(id = "seed-u", conversationId = "conv-existing", role = "user", content = "my favourite colour is blue", thinkingText = null, timestamp = 1L),
            MessageEntity(id = "seed-a", conversationId = "conv-existing", role = "assistant", content = "Noted.", thinkingText = null, timestamp = 2L),
        )
    }

    /** A skill that counts its runs, answers with [reply], and runs [onRun] first. */
    private class FakeSkill(
        override val name: String,
        private val reply: SkillResult,
        private val onRun: () -> Unit = {},
    ) : Skill {
        override val description = name
        override val schema = SkillSchema()
        var runs = 0

        override suspend fun execute(call: SkillCall): SkillResult {
            runs++
            onRun()
            return reply
        }
    }

    private fun clause(text: String, result: RouteResult) = RouteResult.Clauses.Clause(text, result)

    private fun regex(name: String, params: Map<String, String> = emptyMap()) =
        RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent(name, params))

    private fun joined(
        vararg clauses: RouteResult.Clauses.Clause,
        input: String = joinedInput,
        handOff: RouteResult.FallThrough? = null,
        skipped: List<String> = emptyList(),
    ) = RouteResult.Clauses(input, clauses.toList(), handOff, skipped)

    /** A skill that needs a calendar permission the first time, with [contextParams] as the real handler gives them. */
    private class PermissionSkill(
        override val name: String,
        private val contextParams: Map<String, String>,
    ) : Skill {
        override val description = name
        override val schema = SkillSchema()
        val seen = mutableListOf<Map<String, String>>()

        override suspend fun execute(call: SkillCall): SkillResult {
            seen += call.arguments
            return if (seen.size == 1) {
                SkillResult.CapabilityRequired(CapabilityKey.CalendarWrite, name, contextParams)
            } else {
                SkillResult.Success("Added the dentist.")
            }
        }
    }

    /**
     * Sends [text] in chat. Only [joinedInput] routes to [route]; any other text goes to the real router. [skills] are the
     * only skills the registry knows, and [modelReply] lets a hand-off reach the (stubbed) model.
     */
    private fun TestScope.sendTurn(
        route: RouteResult,
        skills: List<Skill>,
        text: String = joinedInput,
        locked: Boolean = false,
        optIn: Boolean = false,
        modelReply: Boolean = false,
        voice: Boolean = false,
        beforeSend: (ChatViewModel) -> Unit = {},
    ): ChatViewModel {
        LockedActionGate.install(locked = { locked }, optIn = { optIn })
        LockedActionGate.beginTurn(null)
        val router = mockk<QuickIntentRouter>(relaxed = true)
        every { router.route(any()) } answers {
            if (firstArg<String>() == text) route else realRouter.route(firstArg())
        }
        every { router.pendingSlotFor(any(), any()) } returns null
        assistantContents.clear()
        assistantToolCalls.clear()
        coEvery {
            conversationRepository.addMessage(any(), "assistant", capture(assistantContents), any(), captureNullable(assistantToolCalls))
        } returns "assistant-msg"
        every { skillRegistry.get(any()) } answers { skills.firstOrNull { it.name == firstArg<String>() } }
        if (modelReply) {
            every { inferenceEngine.generate(any()) } returns flowOf(GenerationResult.Complete(durationMs = 1L))
        }
        if (voice) {
            // A dictated turn: the transcript is what the mic heard, and the reply is spoken (autoSpeak is on).
            every { voiceInputController.events } returns voiceInputEvents
            coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        }
        val viewModel = createViewModel(router)
        advanceUntilIdle()
        beforeSend(viewModel)
        if (voice) {
            viewModel.startVoiceInput()
            advanceUntilIdle()
            voiceInputEvents.tryEmit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, text, captureSessionId = 1L))
        } else {
            viewModel.onInputChanged(text)
            viewModel.sendMessage()
        }
        advanceUntilIdle()
        return viewModel
    }

    /** Every assistant message the chat saves, in order, with the tool call it carries (if any). */
    private val assistantContents = mutableListOf<String>()
    private val assistantToolCalls = mutableListOf<String?>()

    private fun ChatViewModel.assistantTexts(): List<String> = assistantContents.toList()

    /** The tool-call JSON of each card, in order. A card is a clause that ran with its own bubble. */
    private fun ChatViewModel.cards(): List<String> = assistantToolCalls.filterNotNull()

    @Test
    fun `the one spoken line joins the parts in order and drops blanks`() {
        assertEquals("Timer set for 5 minutes. Torch is on.", clauseSpeechLine(listOf("Timer set for 5 minutes.", "", " Torch is on. ")))
        assertEquals("", clauseSpeechLine(listOf(" ", "")))
    }

    @Test
    fun `the spoken line adds a full stop to a part that does not end a sentence`() {
        assertEquals("Timer set for 5 minutes. Torch is on! Mum is called?", clauseSpeechLine(listOf("Timer set for 5 minutes", "Torch is on!", "Mum is called?")))
    }

    @Test
    fun `two deterministic clauses run in order, one card each`() = runTest(dispatcher) {
        val timer = FakeSkill("set_timer", SkillResult.DirectReply("Timer set for 5 minutes."))
        val torch = FakeSkill("toggle_flashlight_on", SkillResult.DirectReply("Torch is on."))
        val route = joined(
            clause("set a timer for 5 minutes", regex("set_timer", mapOf("duration" to "5 minutes"))),
            clause("turn on the torch", regex("toggle_flashlight_on")),
        )

        val vm = sendTurn(route, listOf(timer, torch))

        assertEquals(1, timer.runs)
        assertEquals(1, torch.runs)
        val cards = vm.cards()
        assertEquals(2, cards.size)
        assertTrue(cards[0].contains("set_timer"))
        assertTrue(cards[1].contains("toggle_flashlight_on"))
        assertTrue(vm.assistantTexts().containsAll(listOf("Timer set for 5 minutes.", "Torch is on.")))
    }

    @Test
    fun `in voice mode a dropped negated part is in the same spoken line, after the part that ran`() = runTest(dispatcher) {
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(true)
        every { voiceOutputPreferences.spokenResponsesEnabled } returns MutableStateFlow(true)
        val torch = FakeSkill("toggle_flashlight_on", SkillResult.DirectReply("Torch is on."))
        val route = joined(
            clause("turn on the torch", regex("toggle_flashlight_on")),
            skipped = listOf("don't cancel the alarm"),
        )

        sendTurn(route, listOf(torch), voice = true)

        coVerify(exactly = 1) {
            voiceOutputController.openStreamingSession(
                VoiceSpeakRequest(clauseSpeechLine(listOf("Torch is on.", "I won't cancel the alarm."))),
            )
        }
    }

    @Test
    fun `a dropped negated part is said as I won't in the reply, and never runs`() = runTest(dispatcher) {
        val torch = FakeSkill("toggle_flashlight_off", SkillResult.DirectReply("Torch is off."))
        val route = joined(
            clause("turn off the torch", regex("toggle_flashlight_off")),
            skipped = listOf("don't cancel the alarm"),
        )

        val vm = sendTurn(route, listOf(torch))

        assertEquals(1, torch.runs)
        assertTrue(vm.assistantTexts().contains("I won't cancel the alarm."), "replies: ${vm.assistantTexts()}")
    }

    @Test
    fun `a slot in clause 2 stops the run and names clause 3, and a later turn that answers it runs no earlier clause again`() = runTest(dispatcher) {
        val timer = FakeSkill("set_timer", SkillResult.DirectReply("Timer set for 5 minutes."))
        val torch = FakeSkill("toggle_flashlight_on", SkillResult.DirectReply("Torch is on."))
        val route = joined(
            clause("set a timer for 5 minutes", regex("set_timer", mapOf("duration" to "5 minutes"))),
            clause(
                "remind me to call mum",
                RouteResult.NeedsSlot(
                    QuickIntentRouter.MatchedIntent("add_reminder", mapOf("item" to "call mum")),
                    com.kernel.ai.core.skills.slot.SlotSpec("time", "When?"),
                ),
            ),
            clause("turn on the torch", regex("toggle_flashlight_on")),
        )

        val vm = sendTurn(route, listOf(timer, torch), modelReply = true)

        assertEquals(1, timer.runs)
        assertEquals(0, torch.runs)
        verify(exactly = 1) { slotFillerManager.startSlotFill(any(), any()) }
        assertTrue(vm.assistantTexts().any { it.contains("turn on the torch") && it.contains("haven't done the rest") })

        // The user answers the time. That is a new turn, so clause 1 is not run again.
        sendTurnAgain(vm, "at 9am")
        assertEquals(1, timer.runs)
    }

    /** A second message in the same chat: the router sends it to the real router, not to the joined route. */
    private fun TestScope.sendTurnAgain(vm: ChatViewModel, text: String) {
        vm.onInputChanged(text)
        vm.sendMessage()
        advanceUntilIdle()
    }

    @Test
    fun `a permission card stops the run and names the clause after it`() = runTest(dispatcher) {
        val weather = FakeSkill(
            "get_weather",
            SkillResult.CapabilityRequired(CapabilityKey.WeatherCurrentLocation, "get_weather", emptyMap()),
        )
        val torch = FakeSkill("toggle_flashlight_on", SkillResult.DirectReply("Torch is on."))
        val route = joined(
            clause("what's the weather here", regex("get_weather")),
            clause("turn on the torch", regex("toggle_flashlight_on")),
        )

        val vm = sendTurn(route, listOf(weather, torch))

        assertEquals(0, torch.runs)
        assertTrue(vm.assistantTexts().any { it.contains("turn on the torch") && it.contains("haven't done the rest") })
    }

    @Test
    fun `an SMS draft stops the run, and the call after it is named and not run`() = runTest(dispatcher) {
        val sms = FakeSkill("send_sms", SkillResult.Success("Draft ready for Mum."))
        val call = FakeSkill("make_call", SkillResult.Success("Calling Mum."))
        val route = joined(
            clause("text mum I'm running late", regex("send_sms", mapOf("message" to "I'm running late"))),
            clause("call mum", regex("make_call", mapOf("contact" to "mum"))),
        )

        val vm = sendTurn(route, listOf(sms, call))

        assertEquals(1, sms.runs)
        assertEquals(0, call.runs)
        assertTrue(vm.assistantTexts().any { it.contains("call mum") && it.contains("haven't done the rest") })
    }

    @Test
    fun `a failed clause does not stop the others, and the model is refused a retry of the failed one`() = runTest(dispatcher) {
        val alarm = FakeSkill("set_alarm", SkillResult.Failure("set_alarm", "I couldn't set that alarm."))
        val torch = FakeSkill("toggle_flashlight_on", SkillResult.DirectReply("Torch is on."))
        val gate = slot<FramedTurnGate?>()
        coEvery { kernelAIToolSet.withFramedTurnGate<Any?>(captureNullable(gate), any()) } coAnswers {
            secondArg<suspend () -> Any?>().invoke()
        }
        val route = joined(
            clause("set an alarm for 6", regex("set_alarm")),
            clause("turn on the torch", regex("toggle_flashlight_on")),
            clause("tell me a joke", RouteResult.FallThrough(input = "tell me a joke")),
        )

        val vm = sendTurn(route, listOf(alarm, torch), modelReply = true)

        assertEquals(1, alarm.runs)
        assertEquals(1, torch.runs)
        assertTrue(vm.assistantTexts().contains("I couldn't set that alarm."))
        val armed = gate.captured!!
        assertFalse(armed.readOnly)
        assertEquals(FramedTurnGate.REFUSAL, armed.refusalForIntent("set_alarm"))
        assertEquals(FramedTurnGate.ALREADY_DONE, armed.refusalForIntent("toggle_flashlight_on"))
        assertNull(armed.refusalForSkill("load_skill"))
    }

    @Test
    fun `a framed clause never reaches the model with a mutating tool, and runs nothing in place`() = runTest(dispatcher) {
        val timer = FakeSkill("set_timer", SkillResult.DirectReply("Timer set for 5 minutes."))
        val gate = slot<FramedTurnGate?>()
        coEvery { kernelAIToolSet.withFramedTurnGate<Any?>(captureNullable(gate), any()) } coAnswers {
            secondArg<suspend () -> Any?>().invoke()
        }
        val route = joined(
            clause(
                "remember to set a timer",
                RouteResult.FallThrough(input = "remember to set a timer", frame = QuickIntentRouter.FallThroughFrame.UnsafeClauses),
            ),
            clause("turn on the torch", RouteResult.FallThrough(input = "turn on the torch")),
        )

        sendTurn(route, listOf(timer), modelReply = true)

        assertEquals(0, timer.runs)
        val armed = gate.captured!!
        assertTrue(armed.readOnly)
        assertNotNull(armed.refusalForSkill("set_timer"))
        assertNotNull(armed.refusalForSkill("run_intent", "set_timer"))
        assertNull(armed.refusalForSkill("get_weather"))
    }

    @Test
    fun `a refused locked clause fails with its unlock line, and the parts after it still run`() = runTest(dispatcher) {
        val torch = FakeSkill("toggle_flashlight_on", SkillResult.DirectReply("Torch is on."))
        val remove = FakeSkill("remove_important_date", SkillResult.Success("Removed the date."))
        val route = joined(
            clause("remove the gate test day", regex("remove_important_date", mapOf("label" to "gate test day"))),
            clause("turn on the torch", regex("toggle_flashlight_on")),
        )

        val vm = sendTurn(route, listOf(torch, remove), locked = true, optIn = false)

        assertEquals(0, remove.runs)
        assertEquals(1, torch.runs)
        assertEquals(1, vm.cards().size)
        assertFalse(vm.assistantTexts().any { it.contains("haven't done the rest") })
    }

    @Test
    fun `a locked clause the user is asked about stops the run, and the clauses after it are not run`() = runTest(dispatcher) {
        val torch = FakeSkill("toggle_flashlight_on", SkillResult.DirectReply("Torch is on."))
        val remove = FakeSkill("remove_important_date", SkillResult.Success("Removed the date."))
        val route = joined(
            clause("remove the gate test day", regex("remove_important_date", mapOf("label" to "gate test day"))),
            clause("turn on the torch", regex("toggle_flashlight_on")),
        )

        val vm = sendTurn(route, listOf(torch, remove), locked = true, optIn = true)

        assertEquals(0, remove.runs)
        assertEquals(0, torch.runs)
        assertTrue(vm.assistantTexts().any { it.contains("turn on the torch") && it.contains("haven't done the rest") })
    }

    @Test
    fun `a list that does not exist yet is answered as a plain reply, the way the single path answers it`() = runTest(dispatcher) {
        val lists = FakeSkill(
            "get_list_items",
            SkillResult.Failure("get_list_items", "I couldn't find a list called packing."),
        )
        val torch = FakeSkill("toggle_flashlight_on", SkillResult.DirectReply("Torch is on."))
        val route = joined(
            clause("what is on my packing list", regex("get_list_items", mapOf("list_name" to "packing"))),
            clause("turn on the torch", regex("toggle_flashlight_on")),
        )

        val vm = sendTurn(route, listOf(lists, torch))

        assertTrue(vm.assistantTexts().contains("You don't have a packing list yet."))
        assertEquals(1, torch.runs)
        assertFalse(vm.assistantTexts().any { it.contains("couldn't find a list") })
    }

    @Test
    fun `a navigate clause opens another app, so the call after it is named and not run`() = runTest(dispatcher) {
        val navigate = FakeSkill("navigate_to", SkillResult.Success("Opening home."))
        val call = FakeSkill("make_call", SkillResult.Success("Calling Mum."))
        val route = joined(
            clause("navigate home", regex("navigate_to", mapOf("destination" to "home"))),
            clause("call mum", regex("make_call", mapOf("contact" to "mum"))),
        )

        val vm = sendTurn(route, listOf(navigate, call))

        assertEquals(1, navigate.runs)
        assertEquals(0, call.runs)
        assertTrue(vm.assistantTexts().any { it.contains("call mum") && it.contains("haven't done the rest") })
    }

    @Test
    fun `a joined request in an active meal plan goes to the planner, and no clause runs`() = runTest(dispatcher) {
        coEvery { mealPlanSessionRepository.hasActiveSessionForConversation(any()) } returns true
        val timer = FakeSkill("set_timer", SkillResult.DirectReply("Timer set for 5 minutes."))
        val torch = FakeSkill("toggle_flashlight_on", SkillResult.DirectReply("Torch is on."))
        val route = joined(
            clause("set a timer for 5 minutes", regex("set_timer", mapOf("duration" to "5 minutes"))),
            clause("turn on the torch", regex("toggle_flashlight_on")),
        )

        sendTurn(route, listOf(timer, torch))

        assertEquals(0, timer.runs)
        assertEquals(0, torch.runs)
        coVerify(exactly = 1) { mealPlannerCoordinator.ingestUserMessage(any(), joinedInput, any(), any()) }
    }

    @Test
    fun `a hand-off to the model names the failed part, and leaves out the clauses that ran`() = runTest(dispatcher) {
        val torch = FakeSkill("toggle_flashlight_on", SkillResult.DirectReply("Torch is on."))
        val timer = FakeSkill("set_timer", SkillResult.Failure("set_timer", "Timer length is not clear."))
        val prompts = mutableListOf<String>()
        every { inferenceEngine.generate(capture(prompts)) } returns flowOf(GenerationResult.Complete(durationMs = 1L))
        val route = joined(
            clause("turn on the torch", regex("toggle_flashlight_on")),
            clause("set a timer for some time", regex("set_timer", mapOf("duration" to "some time"))),
            clause("forget that I like jazz", regex("forget_memory")),
        )

        // Not modelReply: that would replace the capturing stub above.
        sendTurn(route, listOf(torch, timer))

        assertEquals(1, torch.runs)
        val handOffPrompt = prompts.last()
        assertTrue(handOffPrompt.contains("Timer length is not clear."))
        assertFalse(handOffPrompt.contains("Torch is on."))
    }

    @Test
    fun `with the lock opt-in on, a high-risk clause is held and asked, and does not run before a yes`() = runTest(dispatcher) {
        val remove = FakeSkill("remove_important_date", SkillResult.Success("Removed the date."))
        val route = joined(
            clause("turn on the torch", regex("toggle_flashlight_on")),
            clause("remove the gate test day", regex("remove_important_date", mapOf("label" to "gate test day"))),
        )

        sendTurn(route, listOf(FakeSkill("toggle_flashlight_on", SkillResult.DirectReply("Torch is on.")), remove), locked = true, optIn = true)

        assertEquals(0, remove.runs)
        assertTrue(LockedActionGate.isHeldIn("conv-existing"))
    }

    @Test
    fun `a calendar clause that needs permission keeps its full params for the retry after the grant`() = runTest(dispatcher) {
        // The real handler's permission card carries the title only (NativeIntentHandler), not the date or time.
        val calendar = PermissionSkill("create_calendar_event", contextParams = mapOf("title" to "dentist"))
        val params = mapOf("title" to "dentist", "date" to "2026-12-24", "time" to "09:30")
        val route = joined(
            clause("book the dentist on the 24th at 9:30", regex("create_calendar_event", params)),
            clause("turn on the torch", regex("toggle_flashlight_on")),
        )

        val vm = sendTurn(route, listOf(calendar, FakeSkill("toggle_flashlight_on", SkillResult.DirectReply("Torch is on."))))
        assertEquals(1, calendar.seen.size)
        assertEquals(params, calendar.seen.single())

        vm.onCalendarPermissionGranted()
        advanceUntilIdle()

        assertEquals(2, calendar.seen.size)
        assertEquals("2026-12-24", calendar.seen[1]["date"])
        assertEquals("09:30", calendar.seen[1]["time"])
    }

    @Test
    fun `a cancel stops the clauses not yet run`() = runTest(dispatcher) {
        lateinit var vmRef: ChatViewModel
        val timer = FakeSkill("set_timer", SkillResult.DirectReply("Timer set for 5 minutes."), onRun = { vmRef.cancelGeneration() })
        val torch = FakeSkill("toggle_flashlight_on", SkillResult.DirectReply("Torch is on."))
        val route = joined(
            clause("set a timer for 5 minutes", regex("set_timer", mapOf("duration" to "5 minutes"))),
            clause("turn on the torch", regex("toggle_flashlight_on")),
        )

        sendTurn(route, listOf(timer, torch), beforeSend = { vmRef = it })

        assertEquals(1, timer.runs)
        assertEquals(0, torch.runs)
    }

    @Test
    fun `weather answers in app, so a timer after it runs and nothing is named as not run`() = runTest(dispatcher) {
        val weather = FakeSkill("get_weather", SkillResult.DirectReply("It is 18 degrees in Porirua."))
        val timer = FakeSkill("set_timer", SkillResult.DirectReply("Timer set for 5 minutes."))
        val route = joined(
            clause("what's the weather in Porirua", regex("get_weather", mapOf("location" to "Porirua"))),
            clause("set a timer for 5 minutes", regex("set_timer", mapOf("duration" to "5 minutes"))),
        )

        val vm = sendTurn(route, listOf(weather, timer), text = "weather then timer")

        assertEquals(1, weather.runs)
        assertEquals(1, timer.runs)
        assertEquals(2, vm.cards().size)
        assertFalse(vm.assistantTexts().any { it.contains("haven't done the rest") })
    }

    @Test
    fun `in voice mode the parts before a permission card and the card are one spoken line`() = runTest(dispatcher) {
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(true)
        every { voiceOutputPreferences.spokenResponsesEnabled } returns MutableStateFlow(true)
        val timer = FakeSkill("set_timer", SkillResult.DirectReply("Timer set for 5 minutes."))
        val calendar = PermissionSkill("create_calendar_event", contextParams = mapOf("title" to "dentist"))
        val route = joined(
            clause("set a timer for 5 minutes", regex("set_timer", mapOf("duration" to "5 minutes"))),
            clause("book the dentist", regex("create_calendar_event", mapOf("title" to "dentist"))),
        )

        val vm = sendTurn(route, listOf(timer, calendar), voice = true)

        val permissionLine = vm.assistantTexts().last()
        coVerify(exactly = 1) {
            voiceOutputController.openStreamingSession(VoiceSpeakRequest(clauseSpeechLine(listOf("Timer set for 5 minutes.", permissionLine))))
        }
    }

    @Test
    fun `a calendar event with no title is handed to the model, not run`() = runTest(dispatcher) {
        val calendar = FakeSkill("create_calendar_event", SkillResult.Success("Added the event."))
        val torch = FakeSkill("toggle_flashlight_on", SkillResult.DirectReply("Torch is on."))
        val prompts = mutableListOf<String>()
        every { inferenceEngine.generate(capture(prompts)) } returns flowOf(GenerationResult.Complete(durationMs = 1L))
        val route = joined(
            clause("add something on the 24th", regex("create_calendar_event", mapOf("date" to "2026-12-24"))),
            clause("turn on the torch", regex("toggle_flashlight_on")),
        )

        sendTurn(route, listOf(calendar, torch))

        assertEquals(0, calendar.runs)
        assertEquals(1, torch.runs)
        assertTrue(prompts.isNotEmpty(), "the model must be asked, because the event has no title")
    }

    @Test
    fun `the replayed history is the conversation before the joined turn, not its own clauses`() = runTest(dispatcher) {
        seedExchange()
        val timer = FakeSkill("set_timer", SkillResult.DirectReply("Timer set for 5 minutes."))
        val torch = FakeSkill("toggle_flashlight_on", SkillResult.DirectReply("Torch is on."))
        val systemPrompts = mutableListOf<String>()
        coEvery { inferenceEngine.updateSystemPrompt(capture(systemPrompts)) } returns Unit
        val route = joined(
            clause("set a timer for 5 minutes", regex("set_timer", mapOf("duration" to "5 minutes"))),
            clause("turn on the torch", regex("toggle_flashlight_on")),
            clause("forget that I like jazz", regex("forget_memory")),
        )

        sendTurn(route, listOf(timer, torch))

        val replay = systemPrompts.last()
        assertTrue(replay.contains("my favourite colour is blue"), "the earlier exchange is replayed")
        // The joined turn's user message is stored under its engine content, the hand-off text. It must not replay.
        assertFalse(replay.contains("forget that I like jazz"), "the joined turn is not replayed as history")
        assertFalse(replay.contains("Timer set for 5 minutes."), "the joined turn's cards are not replayed as history")
    }

    @Test
    fun `the anaphora context is the exchange before the joined turn, not its own cards`() = runTest(dispatcher) {
        seedExchange()
        val timer = FakeSkill("set_timer", SkillResult.DirectReply("Timer set for 5 minutes."))
        val torch = FakeSkill("toggle_flashlight_on", SkillResult.DirectReply("Torch is on."))
        val prompts = mutableListOf<String>()
        every { inferenceEngine.generate(capture(prompts)) } returns flowOf(GenerationResult.Complete(durationMs = 1L))
        val route = joined(
            clause("why is that so", RouteResult.FallThrough(input = "why is that so")),
            clause("set a timer for 5 minutes", regex("set_timer", mapOf("duration" to "5 minutes"))),
            clause("turn on the torch", regex("toggle_flashlight_on")),
        )

        sendTurn(route, listOf(timer, torch))

        // The turn may ask the model twice; the first ask carries the context block.
        assertTrue(
            prompts.any { it.contains("[Context: previous exchange]\nUser: my favourite colour is blue\nJandal: Noted.") },
            "the context block must be the exchange before this turn",
        )
    }

    @Test
    fun `a whole input that is a known NZ question does not short-circuit a joined route's clauses and the model`() = runTest(dispatcher) {
        // The NZ answer reads the whole input. A real joined input is not one question, so this route's input is the question
        // itself: the guard is what keeps the local answer off a joined turn.
        every { jandalPersona.nzTruths } returns listOf(
            JandalPersona.NzTruthEntry(
                id = "nz_test",
                term = "Waitangi Day",
                category = "culture",
                definition = "New Zealand's national day, marking the signing of the Treaty of Waitangi on 6 February 1840.",
                triggerContext = "When the user asks about Waitangi Day",
                vibeLevel = 2,
                vectorText = "Waitangi Day. National day. Treaty of Waitangi.",
                metadataJson = "{}",
            ),
        )
        val torch = FakeSkill("toggle_flashlight_on", SkillResult.DirectReply("Torch is on."))
        val prompts = mutableListOf<String>()
        every { inferenceEngine.generate(capture(prompts)) } returns flowOf(GenerationResult.Complete(durationMs = 1L))
        val question = "what is Waitangi Day"
        val route = joined(
            clause("turn on the torch", regex("toggle_flashlight_on")),
            clause("why is that so", RouteResult.FallThrough(input = "why is that so")),
            input = question,
        )

        sendTurn(route, listOf(torch), text = question)

        assertEquals(1, torch.runs)
        assertTrue(prompts.isNotEmpty(), "the hand-off must reach the model; the local NZ answer must not end the turn")
    }

    @Test
    fun `a recall question in a joined request does not turn the model into a history-only answer`() = runTest(dispatcher) {
        val torch = FakeSkill("toggle_flashlight_on", SkillResult.DirectReply("Torch is on."))
        val prompts = mutableListOf<String>()
        every { inferenceEngine.generate(capture(prompts)) } returns flowOf(GenerationResult.Complete(durationMs = 1L))
        val recall = "what did I ask you earlier about dinner, and about lunch"
        val route = joined(
            clause("what did I ask you earlier about dinner", RouteResult.FallThrough(input = "what did I ask you earlier about dinner")),
            clause("the torch", regex("toggle_flashlight_on")),
            input = recall,
        )

        sendTurn(route, listOf(torch), text = recall)

        assertEquals(1, torch.runs)
        assertTrue(prompts.isNotEmpty(), "the hand-off must reach the model")
        assertTrue(
            prompts.none { it.contains("The user is asking about this conversation's history") },
            "a joined request is not a history-only question",
        )
    }

    @Test
    fun `an SMS draft card carries the same request JSON the single path shows for that intent`() = runTest(dispatcher) {
        val sms = FakeSkill("send_sms", SkillResult.Success("Draft ready for Mum."))
        val route = joined(
            clause("text mum I'm running late", regex("send_sms", mapOf("message" to "I'm running late", "contact" to "mum"))),
            clause("call mum", regex("make_call", mapOf("contact" to "mum"))),
        )

        val vm = sendTurn(route, listOf(sms))

        assertEquals(1, vm.cards().size)
        assertTrue(vm.cards().single().contains(mapOf("message" to "I'm running late", "contact" to "mum").toString()))
    }

    /** A save skill that records the content each save is asked to store (#2951). */
    private class RecordingSaveSkill : Skill {
        override val name = "save_memory"
        override val description = name
        override val schema = SkillSchema()
        val contents = mutableListOf<String>()

        override suspend fun execute(call: SkillCall): SkillResult {
            val content = call.arguments["content"].orEmpty()
            contents += content
            return SkillResult.Success("\u2713 Saved: \"$content\".")
        }
    }

    /**
     * #2951: a remember request with a statement in the same message. The router's own result is sent through the chat, so
     * the test covers the real routing. One save runs with [expectedContent], one confirmation is shown, nothing is refused,
     * and the model is not asked to answer.
     */
    private fun TestScope.assertRememberSavesOnce(text: String, expectedContent: String) {
        val save = RecordingSaveSkill()
        every { inferenceEngine.isReady } returns MutableStateFlow(true)

        val vm = sendTurn(realRouter.route(text), listOf(save), text = text, modelReply = true)

        assertEquals(listOf(expectedContent), save.contents, text)
        assertEquals(1, vm.assistantTexts().size, vm.assistantTexts().toString())
        assertFalse(vm.assistantTexts().any { it.contains("I can't do that in this reply") }, text)
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a request beside a remember request is saved at once and the model answers the request`() = runTest(dispatcher) {
        val save = RecordingSaveSkill()
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        val text = "Please remember my shed code is 4417. Search for plumbers in Napier."
        val vm = sendTurn(realRouter.route(text), listOf(save), text = text, modelReply = true)
        assertEquals(listOf("my shed code is 4417"), save.contents, text)
        assertTrue(vm.assistantTexts().size >= 2, vm.assistantTexts().toString())
    }

    // #2956 (save and answer). The save runs at once; the model answers the rest in the same turn.

    /** The model's reply to the hand-off. Returns the prompts it was given. */
    private fun TestScope.modelSays(reply: String): MutableList<String> {
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        // The fixture's mock hides the tool confirmation check, so no tool is the terminal one.
        every { kernelAIToolSet.terminalToolName() } returns null
        val prompts = mutableListOf<String>()
        every { inferenceEngine.generate(capture(prompts)) } returns flowOf(
            GenerationResult.Token(reply),
            GenerationResult.Complete(durationMs = 1L),
        )
        return prompts
    }

    private class FailingSaveSkill : Skill {
        override val name = "save_memory"
        override val description = name
        override val schema = SkillSchema()

        override suspend fun execute(call: SkillCall): SkillResult =
            SkillResult.Failure(skillName = name, error = "The memory store is full.")
    }

    @Test
    fun `a call for help beside a real save shows the model's reply unchanged, whatever it says about the save`() = runTest(dispatcher) {
        val text = "Remember my gate code is 7719. I've fallen."
        listOf(
            "I've saved your gate code. Stay still and call 111 if you can't get up.",
            "Noted. Stay still and call 111 if you can't get up.",
            "Stay still and call 111 if you can't get up.",
            "Got it, I've saved your gate code. Stay still and call 111 if you can't get up.",
            "Done! Stay still and call 111 if you can't get up.",
            "All done. Stay still and call 111 if you can't get up.",
            "Sure thing. Stay still and call 111 if you can't get up.",
        ).forEach { reply ->
            val save = RecordingSaveSkill()
            val prompts = modelSays(reply)
            val vm = sendTurn(realRouter.route(text), listOf(save), text = text)
            // The help call is not kept as a fact (review item 4): the save holds the fact alone.
            assertEquals(listOf("my gate code is 7719"), save.contents, reply)
            assertEquals(reply, vm.assistantTexts().last(), reply)
            assertTrue(vm.assistantTexts().none { it.contains("haven't saved") }, reply)
            assertTrue(prompts.any { it.contains("Do not save it again") }, "the hand-off note says the save is done: $reply")
        }
    }

    @Test
    fun `a failed save is never called saved`() = runTest(dispatcher) {
        val text = "Remember my gate code is 7719. I've fallen."
        modelSays("I've saved your gate code. Stay still and call 111 if you can't get up.")
        val vm = sendTurn(realRouter.route(text), listOf(FailingSaveSkill()), text = text)
        assertTrue(vm.assistantTexts().none { it.contains("I've saved your gate code") }, vm.assistantTexts().toString())
    }

    @Test
    fun `a false claim of another action is still caught when a save really ran`() = runTest(dispatcher) {
        val text = "Remember my gate code is 7719. It's freezing, warm the house up."
        val save = RecordingSaveSkill()
        modelSays("I've turned on the heater.")
        val vm = sendTurn(realRouter.route(text), listOf(save), text = text)
        // Round 2 rule: "It's freezing" is a statement about the house, kept with the fact; the request goes to the model.
        assertTrue(save.contents.single().startsWith("my gate code is 7719"), text)
        assertTrue(vm.assistantTexts().none { it.contains("I've turned on the heater") }, vm.assistantTexts().toString())
    }

    @Test
    fun `a take-back of a remember request saves nothing and gives exactly one reply with no model call`() = runTest(dispatcher) {
        val text = "Remember my gate code is 7719. Don't save that."
        val save = RecordingSaveSkill()
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        val vm = sendTurn(realRouter.route(text), listOf(save), text = text)
        assertEquals(emptyList<String>(), save.contents, text)
        assertEquals(1, vm.assistantTexts().size, vm.assistantTexts().toString())
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a remember request with a statement after it saves the whole text once, with one confirmation and no model turn`() =
        runTest(dispatcher) {
            assertRememberSavesOnce(
                "Please remember my shed code is 4417. It is only a test fact.",
                "my shed code is 4417. It is only a test fact",
            )
        }

    @Test
    fun `a statement before a remember request stays in the saved text, with one save and no model turn`() = runTest(dispatcher) {
        assertRememberSavesOnce(
            "It is only a test fact. Please remember my shed padlock code is 4417.",
            "My shed padlock code is 4417. It is only a test fact",
        )
    }

    /** #2956 H5: a save that asks a question stored nothing. */
    private class QuestionSaveSkill : Skill {
        override val name = "save_memory"
        override val description = name
        override val schema = SkillSchema()

        override suspend fun execute(call: SkillCall): SkillResult =
            SkillResult.DirectReply("Do you want me to remember the pancakes recipe?")
    }

    @Test
    fun `a save that only asks a question is not shown as saved (H5)`() = runTest(dispatcher) {
        val text = "Remember the pancakes recipe. What's a good side dish?"
        modelSays("Try a fruit salad.")
        val vm = sendTurn(realRouter.route(text), listOf(QuestionSaveSkill()), text = text)
        assertTrue(vm.assistantTexts().none { it.contains("I've saved") }, vm.assistantTexts().toString())
    }

    /** #2956 H6: a claim of a call, a text or a list add, after a real memory save that did none of them, is not shown. */
    @Test
    fun `false claims of a call, a text or a list add are not shown after a real memory save (H6)`() = runTest(dispatcher) {
        val text = "Remember my gate code is 7719. I've fallen."
        for (claim in listOf("Got it, I've called 111.", "Done! I've texted Mum.", "All done, an ambulance is on the way.", "I've added milk to your list.")) {
            val save = RecordingSaveSkill()
            modelSays(claim)
            val vm = sendTurn(realRouter.route(text), listOf(save), text = text)
            assertTrue(vm.assistantTexts().none { it.contains(claim) }, claim + " :: " + vm.assistantTexts())
        }
    }
}
