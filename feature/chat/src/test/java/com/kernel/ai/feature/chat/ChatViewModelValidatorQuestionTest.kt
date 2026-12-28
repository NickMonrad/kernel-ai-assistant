package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.slot.placeReplyRunsOtherCommandWithoutLookup
import com.kernel.ai.core.skills.slot.isPlaceSlot
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.skills.intent.RecoveryResult
import io.mockk.coEvery
import io.mockk.every
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2965 — when a validator's question is shown, the question is opened so the next message answers it. A rejected value
 * for a slot with a contract opens that slot with the intent's other params kept. A slot with no contract opens nothing.
 *
 * Every name here is made up. Calls go to a test recorder, never to a phone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelValidatorQuestionTest : ChatViewModelTestFixture() {

    // Real slot filler so the pending question and the reply flow are the production ones.
    override val slotFillerManager = SlotFillerManager(IntentContractRegistry())

    private val convId = "conv-existing"

    /** A run_intent skill that records each call, so a test can assert what a slot answer dispatched. */
    private fun capturingRunIntent(calls: MutableList<SkillCall>): Skill = object : Skill {
        override val name = "run_intent"
        override val description = "Test native intent dispatcher"
        override val schema = SkillSchema()

        override suspend fun execute(call: SkillCall): SkillResult {
            calls += call
            return SkillResult.Success("Done.")
        }
    }

    /** The fixture's registry is a mock that passes everything; delegate to the production validators. */
    private fun useRealValidators() {
        val real = SlotValidationRegistry()
        every { slotValidationRegistry.validateParams(any(), any()) } answers { real.validateParams(firstArg(), secondArg()) }
        every { slotValidationRegistry.validate(any(), any(), any()) } answers {
            real.validate(firstArg(), secondArg(), thirdArg())
        }
    }

    /** The real router, with [intent] and [params] as its route for any text, so each case controls the params. */
    private fun routerReturning(intent: String, params: Map<String, String>): QuickIntentRouter {
        val router = spyk(QuickIntentRouter(intentContractRegistry = IntentContractRegistry()))
        val result = QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent(intent, params))
        every { router.route(any()) } returns result
        every { router.routePayload(any(), any()) } returns result
        return router
    }

    @Test
    fun `a long contact after ring opens the contact question and My wife answers it`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("Ring my wife or you could do the shopping list")
        vm.sendMessage()
        advanceUntilIdle()

        // The validator's question is shown and the contact question is open, so nothing has run yet.
        assertTrue(vm.getConversationAsText().contains("Who would you like to call?"), vm.getConversationAsText())
        assertTrue(slotFillerManager.hasPendingFor(convId), "expected a pending contact question: ${vm.getConversationAsText()}")
        assertEquals(0, calls.size, "must not execute before the contact is answered")

        vm.onInputChanged("My wife")
        vm.sendMessage()
        advanceUntilIdle()

        // The answer fills contact and goes to the intent; the model is not called for it.
        assertEquals(1, calls.size, "expected the call to run once: ${vm.getConversationAsText()}")
        assertEquals("make_call", calls.single().arguments["intent_name"])
        assertEquals("My wife", calls.single().arguments["contact"])
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a long contact for a text opens the contact question and keeps the message`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("send_sms") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(
            routerReturning("send_sms", mapOf("contact" to "my wife or you could do the shopping list", "message" to "running late")),
        )
        advanceUntilIdle()

        vm.onInputChanged("text my wife running late")
        vm.sendMessage()
        advanceUntilIdle()

        val pending = requireNotNull(slotFillerManager.pendingRequestFor(convId)) {
            "expected a pending text question: ${vm.getConversationAsText()}"
        }
        assertEquals("contact", pending.missingSlot.name)
        assertEquals("running late", pending.existingParams["message"], "the other value is kept")
        assertEquals(0, calls.size)

        vm.onInputChanged("My wife")
        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(1, calls.size, vm.getConversationAsText())
        assertEquals("send_sms", calls.single().arguments["intent_name"])
        assertEquals("My wife", calls.single().arguments["contact"])
        assertEquals("running late", calls.single().arguments["message"])
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `an invalid timer duration opens the duration question and the answer sets the timer`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("set_timer") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(routerReturning("set_timer", mapOf("duration_seconds" to "forever", "label" to "tea")))
        advanceUntilIdle()

        vm.onInputChanged("set a timer for forever")
        vm.sendMessage()
        advanceUntilIdle()

        val pending = requireNotNull(slotFillerManager.pendingRequestFor(convId)) {
            "expected a pending duration question: ${vm.getConversationAsText()}"
        }
        assertEquals("duration_seconds", pending.missingSlot.name)
        assertEquals("tea", pending.existingParams["label"], "the label is kept")
        assertEquals(0, calls.size)

        vm.onInputChanged("5 minutes")
        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(1, calls.size, vm.getConversationAsText())
        assertEquals("set_timer", calls.single().arguments["intent_name"])
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `an invalid reminder time keeps the item and the answer sets the reminder`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("add_reminder") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(routerReturning("add_reminder", mapOf("item" to "ring the bank", "time" to "tell me a joke")))
        advanceUntilIdle()

        vm.onInputChanged("remind me to ring the bank tell me a joke")
        vm.sendMessage()
        advanceUntilIdle()

        val pending = requireNotNull(slotFillerManager.pendingRequestFor(convId)) {
            "expected a pending time question: ${vm.getConversationAsText()}"
        }
        assertEquals("time", pending.missingSlot.name)
        assertEquals("ring the bank", pending.existingParams["item"], "the multi-slot intent keeps its other value")
        assertEquals(0, calls.size)

        vm.onInputChanged("5pm")
        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(1, calls.size, vm.getConversationAsText())
        assertEquals("add_reminder", calls.single().arguments["intent_name"])
        assertEquals("ring the bank", calls.single().arguments["item"])
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `an invalid list name opens the list question and keeps the item`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("add_to_list") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(
            routerReturning("add_to_list", mapOf("item" to "milk", "list_name" to "the one we keep for the weekend trip to the lake")),
        )
        advanceUntilIdle()

        vm.onInputChanged("add milk to the one we keep for the weekend trip to the lake")
        vm.sendMessage()
        advanceUntilIdle()

        val pending = requireNotNull(slotFillerManager.pendingRequestFor(convId)) {
            "expected a pending list question: ${vm.getConversationAsText()}"
        }
        assertEquals("list_name", pending.missingSlot.name)
        assertEquals("milk", pending.existingParams["item"])
        assertEquals(0, calls.size)

        vm.onInputChanged("shopping")
        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(1, calls.size, vm.getConversationAsText())
        assertEquals("add_to_list", calls.single().arguments["intent_name"])
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a voice answer to the contact question fills it, as text does`() = runTest(dispatcher) {
        useRealValidators()
        val voiceEvents = MutableSharedFlow<VoiceInputEvent>()
        val voiceOutputEvents = MutableSharedFlow<VoiceOutputEvent>()
        every { voiceInputController.events } returns voiceEvents
        every { voiceOutputController.events } returns voiceOutputEvents
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Dictation) } returns VoiceInputStartResult.Started(1L)
        coEvery { voiceInputController.startListening(VoiceCaptureMode.SlotReply) } returns VoiceInputStartResult.Started(1L)
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel()
        advanceUntilIdle()

        vm.startVoiceInput()
        runCurrent()
        voiceEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Dictation, 1L))
        voiceEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Ring my wife or you could do the shopping list", 1L))
        runCurrent()
        advanceUntilIdle()

        assertTrue(slotFillerManager.hasPendingFor(convId), "expected a pending contact question: ${vm.getConversationAsText()}")
        assertEquals(0, calls.size)

        // The question is spoken, then the mic reopens for the reply (a slot question reopens it after speaking).
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Who would you like to call?"))
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        advanceUntilIdle()
        vm.startVoiceInput()
        runCurrent()
        voiceEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Dictation, 1L))
        voiceEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "My wife", 1L))
        runCurrent()
        advanceUntilIdle()

        assertEquals(1, calls.size, vm.getConversationAsText())
        assertEquals("My wife", calls.single().arguments["contact"])
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `never mind after the contact question cancels it and runs nothing`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("Ring my wife or you could do the shopping list")
        vm.sendMessage()
        advanceUntilIdle()
        vm.onInputChanged("never mind")
        vm.sendMessage()
        advanceUntilIdle()

        assertFalse(slotFillerManager.hasPendingFor(convId), vm.getConversationAsText())
        assertEquals(0, calls.size)
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a new request after the validator question is read as a reply, as after a missing contact`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("Ring my wife or you could do the shopping list")
        vm.sendMessage()
        advanceUntilIdle()
        vm.onInputChanged("What's the weather?")
        vm.sendMessage()
        advanceUntilIdle()

        // Today's rule for an open contact question, which the validator question now shares: the name check accepts
        // "What's the weather?" as a three-word name, so it is the answer. Validator limits are out of scope (#2965).
        assertEquals(1, calls.size, vm.getConversationAsText())
        assertEquals("What's the weather", calls.single().arguments["contact"])
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `the same new request after a missing contact question is read the same way`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(routerReturning("make_call", emptyMap()))
        advanceUntilIdle()

        vm.onInputChanged("call someone")
        vm.sendMessage()
        advanceUntilIdle()
        assertTrue(slotFillerManager.hasPendingFor(convId), "expected the missing-contact question: ${vm.getConversationAsText()}")

        vm.onInputChanged("What's the weather?")
        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(1, calls.size, vm.getConversationAsText())
        assertEquals("What's the weather", calls.single().arguments["contact"])
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `the retry cap keeps the question open after misses 1 and 2 and ends it at 3`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("Ring my wife or you could do the shopping list")
        vm.sendMessage()
        advanceUntilIdle()
        // Each reply is too long to be a name. The cap is two misses, so the third ends the question.
        repeat(2) { miss ->
            vm.onInputChanged("one two three four five six seven eight nine")
            vm.sendMessage()
            advanceUntilIdle()
            assertTrue(slotFillerManager.hasPendingFor(convId), "question must stay open after miss ${miss + 1}: ${vm.getConversationAsText()}")
        }
        vm.onInputChanged("one two three four five six seven eight nine")
        vm.sendMessage()
        advanceUntilIdle()

        assertFalse(slotFillerManager.hasPendingFor(convId), "question must end at miss 3: ${vm.getConversationAsText()}")
        assertEquals(0, calls.size)
    }

    @Test
    fun `No to the contact question asks again and dispatches nothing`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("Ring my wife or you could do the shopping list")
        vm.sendMessage()
        advanceUntilIdle()
        vm.onInputChanged("No")
        vm.sendMessage()
        advanceUntilIdle()

        assertTrue(slotFillerManager.hasPendingFor(convId), "the question must stay open: ${vm.getConversationAsText()}")
        assertEquals(0, calls.size, "No must not dial a contact whose name contains it")
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a contact answer with a full stop is read as the name`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("Ring my wife or you could do the shopping list")
        vm.sendMessage()
        advanceUntilIdle()
        vm.onInputChanged("My wife.")
        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(1, calls.size, vm.getConversationAsText())
        assertEquals("My wife", calls.single().arguments["contact"])
    }

    @Test
    fun `a rejected list name drops its creation name and the answer uses the new name only`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("add_to_list") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        // The real router: the list phrase is longer than the list-name validator allows.
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("Add milk to the one we keep for the weekend trip list")
        vm.sendMessage()
        advanceUntilIdle()
        val pending = requireNotNull(slotFillerManager.pendingRequestFor(convId)) {
            "expected a list question: ${vm.getConversationAsText()}"
        }
        assertEquals("list_name", pending.missingSlot.name)
        assertFalse("list_name" in pending.existingParams, "the rejected name is dropped: ${pending.existingParams}")
        assertFalse("list_name_for_creation" in pending.existingParams, "the creation name is dropped: ${pending.existingParams}")

        vm.onInputChanged("camping")
        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(1, calls.size, vm.getConversationAsText())
        assertEquals("camping", calls.single().arguments["list_name"])
        assertFalse("list_name_for_creation" in calls.single().arguments, "a list with the rejected name must not be made: ${calls.single().arguments}")
    }

    @Test
    fun `a text to a long contact asks for the message first, then the contact, and keeps the message`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("send_sms") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("Text my wife or you could do the shopping list")
        vm.sendMessage()
        advanceUntilIdle()
        vm.onInputChanged("running late")
        vm.sendMessage()
        advanceUntilIdle()

        // The message is complete, so the completed fill is validated: the rejected contact opens its question.
        val pending = requireNotNull(slotFillerManager.pendingRequestFor(convId)) {
            "expected the contact question after the message: ${vm.getConversationAsText()}"
        }
        assertEquals("contact", pending.missingSlot.name)
        assertEquals("running late", pending.existingParams["message"])
        assertEquals(0, calls.size, "nothing is sent before the contact is answered")

        vm.onInputChanged("My wife")
        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(1, calls.size, vm.getConversationAsText())
        assertEquals("send_sms", calls.single().arguments["intent_name"])
        assertEquals("My wife", calls.single().arguments["contact"])
        assertEquals("running late", calls.single().arguments["message"])
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `an email to a long contact keeps the subject and body and sends to My wife`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("send_email") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("Email my wife or you could do the shopping list")
        vm.sendMessage()
        advanceUntilIdle()
        val first = requireNotNull(slotFillerManager.pendingRequestFor(convId)) {
            "expected a pending question: ${vm.getConversationAsText()}"
        }
        // The missing subject is asked first; the rejected contact is caught when the email completes (B3).
        assertEquals("subject", first.missingSlot.name, "missing slots are asked before the completed fill is validated")

        // Answer whichever slot is open, by name, until the email is complete.
        val answers = mapOf("contact" to "My wife", "subject" to "lunch", "body" to "running late")
        repeat(4) {
            val open = slotFillerManager.pendingRequestFor(convId) ?: return@repeat
            vm.onInputChanged(answers.getValue(open.missingSlot.name))
            vm.sendMessage()
            advanceUntilIdle()
        }

        assertEquals(1, calls.size, vm.getConversationAsText())
        assertEquals("send_email", calls.single().arguments["intent_name"])
        assertEquals("My wife", calls.single().arguments["contact"])
        assertEquals("running late", calls.single().arguments["body"])
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a confirmed recovery with a rejected contact asks for the contact, then confirmation, then dispatches once`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        // A recovery guess: the router finds no intent, and the orchestrator asks to confirm a call to a long contact.
        val router = spyk(QuickIntentRouter(intentContractRegistry = IntentContractRegistry()))
        val fallThrough = QuickIntentRouter.RouteResult.FallThrough(
            input = "call the wife",
            bestGuess = QuickIntentRouter.MatchedIntent("make_call", emptyMap(), source = "classifier"),
            bestConfidence = 0.9f,
        )
        every { router.route(any()) } returns fallThrough
        every { router.routePayload(any(), any()) } returns fallThrough
        coEvery { intentRecoveryOrchestrator.recover(any(), any(), any()) } returns RecoveryResult.AskConfirmation(
            intentName = "make_call",
            params = mapOf("contact" to "my wife or you could do the shopping list"),
            message = "Shall I call that?",
        )
        val vm = createViewModel(router)
        advanceUntilIdle()

        vm.onInputChanged("call the wife")
        vm.sendMessage()
        advanceUntilIdle()

        // "yes" confirms, but the confirmed contact is rejected: the contact question opens, as a recovery question.
        vm.onInputChanged("yes")
        vm.sendMessage()
        advanceUntilIdle()
        assertTrue(slotFillerManager.hasPendingFor(convId), vm.getConversationAsText())
        assertTrue(slotFillerManager.isRecovery(convId), "the recovery flag is kept on the question")
        assertEquals(0, calls.size, "nothing dispatched before the contact is answered")

        // The name completes the fill; a high-risk recovered call asks for confirmation before it runs.
        vm.onInputChanged("My wife")
        vm.sendMessage()
        advanceUntilIdle()
        assertTrue(vm.getConversationAsText().contains("All set. Shall I go ahead?"), vm.getConversationAsText())
        assertEquals(0, calls.size, "nothing dispatched before the second yes")

        vm.onInputChanged("yes")
        vm.sendMessage()
        advanceUntilIdle()
        assertEquals(1, calls.size, vm.getConversationAsText())
        assertEquals("make_call", calls.single().arguments["intent_name"])
        assertEquals("My wife", calls.single().arguments["contact"])
    }

    @Test
    fun `a joined request with a long contact stops at the contact question and says what is left`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("make_call") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("Ring my wife or you could do the shopping list and turn on the torch")
        vm.sendMessage()
        advanceUntilIdle()

        assertTrue(slotFillerManager.hasPendingFor(convId), vm.getConversationAsText())
        assertTrue(vm.getConversationAsText().contains("Who would you like to call?"), vm.getConversationAsText())
        // The run stops at the question: the torch clause is not run, and the reply says what is left.
        assertTrue(calls.none { it.arguments["intent_name"]?.startsWith("toggle_flashlight") == true }, "torch must not run: $calls")
        assertTrue(vm.getConversationAsText().contains("haven't done the rest yet"), vm.getConversationAsText())
    }

    private val tooLongDestination = "one two three four five six seven eight nine ten eleven twelve thirteen"

    /** The real router with the production intent contracts, so a reply is read as the app reads it (#2979 review). */
    private val contractRouter = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    /** A direct get_weather skill that records each call, as production dispatches it. */
    private fun capturingWeather(calls: MutableList<SkillCall>): Skill = object : Skill {
        override val name = "get_weather"
        override val description = "Test weather"
        override val schema = SkillSchema()

        override suspend fun execute(call: SkillCall): SkillResult {
            calls += call
            return SkillResult.Success("Done.")
        }
    }

    @Test
    fun `a refused destination opens the destination question and the answer runs navigate_to`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("navigate_to") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(contractRouter)
        advanceUntilIdle()

        vm.onInputChanged("take me to $tooLongDestination")
        vm.sendMessage()
        advanceUntilIdle()

        assertTrue(vm.getConversationAsText().contains("Where would you like to go?"), vm.getConversationAsText())
        assertTrue(slotFillerManager.hasPendingFor(convId), vm.getConversationAsText())
        assertEquals(0, calls.size, "must not navigate before the destination is answered")

        vm.onInputChanged("Taupo")
        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(1, calls.size, vm.getConversationAsText())
        assertEquals("navigate_to", calls.single().arguments["intent_name"])
        assertEquals("Taupo", calls.single().arguments["destination"])
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a voice answer to the destination question runs navigate_to`() = runTest(dispatcher) {
        useRealValidators()
        val voiceEvents = MutableSharedFlow<VoiceInputEvent>()
        val voiceOutputEvents = MutableSharedFlow<VoiceOutputEvent>()
        every { voiceInputController.events } returns voiceEvents
        every { voiceOutputController.events } returns voiceOutputEvents
        coEvery { voiceInputController.startListening(VoiceCaptureMode.Dictation) } returns VoiceInputStartResult.Started(1L)
        coEvery { voiceInputController.startListening(VoiceCaptureMode.SlotReply) } returns VoiceInputStartResult.Started(1L)
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("navigate_to") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(contractRouter)
        advanceUntilIdle()

        vm.startVoiceInput()
        runCurrent()
        voiceEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Dictation, 1L))
        voiceEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "take me to $tooLongDestination", 1L))
        runCurrent()
        advanceUntilIdle()

        assertTrue(slotFillerManager.hasPendingFor(convId), "expected a pending destination question: ${vm.getConversationAsText()}")
        assertEquals(0, calls.size)

        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted("Where would you like to go?"))
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        advanceUntilIdle()
        vm.startVoiceInput()
        runCurrent()
        voiceEvents.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Dictation, 1L))
        voiceEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "Taupo", 1L))
        runCurrent()
        advanceUntilIdle()

        assertEquals(1, calls.size, vm.getConversationAsText())
        assertEquals("Taupo", calls.single().arguments["destination"])
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `never mind after the destination question cancels it and navigates nowhere`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("navigate_to") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(contractRouter)
        advanceUntilIdle()

        vm.onInputChanged("take me to $tooLongDestination")
        vm.sendMessage()
        advanceUntilIdle()
        // The question is open before the cancel, so the cancel is what ends it.
        assertTrue(slotFillerManager.hasPendingFor(convId), "question must be open first: ${vm.getConversationAsText()}")
        vm.onInputChanged("never mind")
        vm.sendMessage()
        advanceUntilIdle()

        assertFalse(slotFillerManager.hasPendingFor(convId), vm.getConversationAsText())
        assertEquals(0, calls.size)
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a second refused destination asks again and the third miss ends the question`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("navigate_to") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(contractRouter)
        advanceUntilIdle()

        vm.onInputChanged("take me to $tooLongDestination")
        vm.sendMessage()
        advanceUntilIdle()
        repeat(2) { miss ->
            vm.onInputChanged(tooLongDestination)
            vm.sendMessage()
            advanceUntilIdle()
            assertTrue(slotFillerManager.hasPendingFor(convId), "question must stay open after miss ${miss + 1}: ${vm.getConversationAsText()}")
        }
        vm.onInputChanged(tooLongDestination)
        vm.sendMessage()
        advanceUntilIdle()

        assertFalse(slotFillerManager.hasPendingFor(convId), "question must end at miss 3: ${vm.getConversationAsText()}")
        assertEquals(0, calls.size)
    }

    @Test
    fun `a full navigate command repeated as the third miss does not reopen the question in that turn`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("navigate_to") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(contractRouter)
        advanceUntilIdle()

        vm.onInputChanged("take me to $tooLongDestination")
        vm.sendMessage()
        advanceUntilIdle()
        repeat(2) {
            vm.onInputChanged(tooLongDestination)
            vm.sendMessage()
            advanceUntilIdle()
        }
        // The third miss is the whole command again. The cap ends the question on it; the same refusal must not reopen it.
        vm.onInputChanged("take me to $tooLongDestination")
        vm.sendMessage()
        advanceUntilIdle()

        assertFalse(slotFillerManager.hasPendingFor(convId), "must not reopen in the turn that ended it: ${vm.getConversationAsText()}")
        assertEquals(0, calls.size)
    }

    @Test
    fun `a navigate reply with its own destination fills the question as Taupo`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("navigate_to") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(contractRouter)
        advanceUntilIdle()

        vm.onInputChanged("take me to $tooLongDestination")
        vm.sendMessage()
        advanceUntilIdle()
        vm.onInputChanged("navigate to Taupo")
        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(1, calls.size, vm.getConversationAsText())
        assertEquals("Taupo", calls.single().arguments["destination"])
    }

    @Test
    fun `a timer reply to the destination question drops it and runs as the timer`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("navigate_to") } returns null
        every { skillRegistry.get("set_timer") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(contractRouter)
        advanceUntilIdle()

        vm.onInputChanged("take me to $tooLongDestination")
        vm.sendMessage()
        advanceUntilIdle()
        vm.onInputChanged("set a timer for 5 minutes")
        vm.sendMessage()
        advanceUntilIdle()

        assertFalse(slotFillerManager.hasPendingFor(convId), vm.getConversationAsText())
        assertEquals("set_timer", calls.single().arguments["intent_name"], vm.getConversationAsText())
        assertEquals("300", calls.single().arguments["duration_seconds"])
    }

    @Test
    fun `a cancel phrase for navigation ends the destination question and navigates nowhere`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("navigate_to") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(contractRouter)
        advanceUntilIdle()

        vm.onInputChanged("take me to $tooLongDestination")
        vm.sendMessage()
        advanceUntilIdle()
        vm.onInputChanged("cancel navigation")
        vm.sendMessage()
        advanceUntilIdle()

        assertFalse(slotFillerManager.hasPendingFor(convId), vm.getConversationAsText())
        assertEquals(0, calls.size)
    }

    @Test
    fun `a refused weather place opens the place question and the answer gets the weather`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("get_weather") } returns capturingWeather(calls)
        val vm = createViewModel(contractRouter)
        advanceUntilIdle()

        vm.onInputChanged("what's the weather in 1")
        vm.sendMessage()
        advanceUntilIdle()

        assertTrue(slotFillerManager.hasPendingFor(convId), vm.getConversationAsText())
        assertEquals(0, calls.size)

        vm.onInputChanged("in Taupo")
        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(1, calls.size, vm.getConversationAsText())
        assertEquals("Taupo", calls.single().arguments["location"])
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `here for the weather place runs the weather with no place`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("get_weather") } returns capturingWeather(calls)
        val vm = createViewModel(contractRouter)
        advanceUntilIdle()

        vm.onInputChanged("what's the weather in 1")
        vm.sendMessage()
        advanceUntilIdle()
        vm.onInputChanged("here")
        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(1, calls.size, vm.getConversationAsText())
        assertNull(calls.single().arguments["location"], "no place: the phone's own place is used")
    }

    @Test
    fun `no is not a weather place, so the question asks again`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("get_weather") } returns capturingWeather(calls)
        val vm = createViewModel(contractRouter)
        advanceUntilIdle()

        vm.onInputChanged("what's the weather in 1")
        vm.sendMessage()
        advanceUntilIdle()
        vm.onInputChanged("no")
        vm.sendMessage()
        advanceUntilIdle()

        assertTrue(slotFillerManager.hasPendingFor(convId), vm.getConversationAsText())
        assertEquals(0, calls.size)
    }

    @Test
    fun `a refused alarm day opens the day question, keeps the time, and the answer sets the alarm`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("set_alarm") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(routerReturning("set_alarm", mapOf("time" to "7:00", "day" to "funday")))
        advanceUntilIdle()

        vm.onInputChanged("set an alarm for 7 am on funday")
        vm.sendMessage()
        advanceUntilIdle()

        val pending = requireNotNull(slotFillerManager.pendingRequestFor(convId)) { vm.getConversationAsText() }
        assertEquals("day", pending.missingSlot.name)
        assertEquals("7:00", pending.existingParams["time"], "the time is kept")
        assertEquals(0, calls.size)

        vm.onInputChanged("Monday")
        vm.sendMessage()
        advanceUntilIdle()

        assertEquals(1, calls.size, vm.getConversationAsText())
        assertEquals("set_alarm", calls.single().arguments["intent_name"])
        assertEquals("7:00", calls.single().arguments["time"])
        assertEquals("monday", calls.single().arguments["day"]?.lowercase())
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a place question the cap ends on a third refused reply says OK, I'll leave that, and the next reply does not reopen it`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("navigate_to") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(contractRouter)
        advanceUntilIdle()

        vm.onInputChanged("take me to $tooLongDestination")
        vm.sendMessage()
        advanceUntilIdle()
        repeat(2) {
            vm.onInputChanged(tooLongDestination)
            vm.sendMessage()
            advanceUntilIdle()
        }
        vm.onInputChanged(tooLongDestination)
        vm.sendMessage()
        advanceUntilIdle()
        val afterCap = vm.getConversationAsText()
        assertTrue(afterCap.contains("OK, I'll leave that."), "the cap must say it left the question: $afterCap")
        assertFalse(afterCap.endsWith("Where would you like to go?"), "the question must not be asked again: $afterCap")
        assertFalse(slotFillerManager.hasPendingFor(convId))

        vm.onInputChanged("Taupo")
        vm.sendMessage()
        advanceUntilIdle()
        assertFalse(slotFillerManager.hasPendingFor(convId), "the next reply must not reopen it")
        assertTrue(calls.none { it.arguments["destination"] == "Taupo" }, "the answer after the cap is not a destination")
    }

    @Test
    fun `sweep - each place name answers the destination question as the place, and runs nothing else`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("navigate_to") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(contractRouter)
        advanceUntilIdle()
        val failures = mutableListOf<String>()
        for (name in PlaceReplySweep.placeNames) {
            calls.clear()
            vm.onInputChanged("take me to $tooLongDestination")
            vm.sendMessage()
            advanceUntilIdle()
            vm.onInputChanged(name)
            vm.sendMessage()
            advanceUntilIdle()
            val navigations = calls.filter { it.arguments["intent_name"] == "navigate_to" }
            val others = calls.filter { it.arguments["intent_name"] != "navigate_to" }
            if (others.isNotEmpty() || navigations.size != 1 || navigations.single().arguments["destination"] != name) {
                failures += "'$name' ran ${calls.map { it.arguments["intent_name"] }}"
            }
        }
        println("SWEEP chat places=${PlaceReplySweep.placeNames.size} failures=${failures.size} ${failures.take(20)}")
        assertTrue(failures.isEmpty(), "place names that ran something else: $failures")
    }

    @Test
    fun `sweep - each command as the reply to the destination question drops it and runs nothing as a place`() = runTest(dispatcher) {
        useRealValidators()
        val calls = mutableListOf<SkillCall>()
        every { skillRegistry.get("navigate_to") } returns null
        every { skillRegistry.get("run_intent") } returns capturingRunIntent(calls)
        val vm = createViewModel(contractRouter)
        advanceUntilIdle()
        val failures = mutableListOf<String>()
        // Only commands the real router reads as a command are swept. A reply it cannot read ("text mum") is still read as
        // the place, as before (reported as an exception in the PR); the count of those is printed.
        val sweepRouter = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())
        val routed = PlaceReplySweep.commandReplies.filter { sweepRouter.route(it) !is QuickIntentRouter.RouteResult.FallThrough }
        val unrouted = PlaceReplySweep.commandReplies - routed.toSet()
        println("SWEEP chat unrouted=${unrouted.size} ${unrouted.take(100)}")
        // The shape rule decides which replies are commands; the others are places and are swept as names above.
        val commands = routed.filter { placeReplyRunsOtherCommandWithoutLookup(it, sweepRouter.route(it), "navigate_to", "destination") }
        for (command in commands) {
            calls.clear()
            vm.onInputChanged("take me to $tooLongDestination")
            vm.sendMessage()
            advanceUntilIdle()
            vm.onInputChanged(command)
            vm.sendMessage()
            advanceUntilIdle()
            val asPlace = calls.any { it.arguments["intent_name"] == "navigate_to" }
            // The command may open its own question (set a timer asks how long): only a place question still open is a failure.
            val openPlace = slotFillerManager.pendingRequestFor(convId)?.let { isPlaceSlot(it.missingSlot.name) } == true
            if (openPlace || asPlace) {
                failures += "'$command' openPlace=$openPlace asPlace=$asPlace"
            }
        }
        println("SWEEP chat commands=${commands.size} kept_as_place=${routed.size - commands.size} failures=${failures.size} ${failures.take(20)}")
        assertTrue(failures.isEmpty(), "commands kept as places or left the question open: $failures")
    }
}
