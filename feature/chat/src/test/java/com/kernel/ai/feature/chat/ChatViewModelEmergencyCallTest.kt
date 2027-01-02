package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotSpec
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #3126: a call for help while the model loads or answers, and when the reset of a handed-over command fails. The skill is a
 * recorder, so nothing dials. The intro chat is in [ChatViewModelIntroTest].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelEmergencyCallTest : ChatViewModelTestFixture() {

    override val slotFillerManager = SlotFillerManager(IntentContractRegistry())
    private val generating = MutableStateFlow(false)
    private val ready = MutableStateFlow(true)
    private val voiceEvents = MutableSharedFlow<VoiceInputEvent>()
    private val contacts = mutableListOf<String?>()

    @BeforeEach
    override fun setUp() {
        super.setUp()
        every { inferenceEngine.isGenerating } returns generating
        every { inferenceEngine.isReady } returns ready
        every { voiceInputController.events } returns voiceEvents
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any()) } returns "msg"
        val skill = mockk<Skill>()
        every { skill.name } returns "make_call"
        coEvery { skill.execute(any()) } coAnswers {
            contacts += firstArg<SkillCall>().arguments["contact"]
            SkillResult.DirectReply("Press call to ring 111.")
        }
        every { skillRegistry.get("make_call") } returns skill
    }

    /** The draft that a send would use. */
    private fun ChatViewModel.inputText(): String =
        (ChatViewModel::class.java.getDeclaredField("_inputText").apply { isAccessible = true }.get(this) as MutableStateFlow<*>).value as String

    private fun send(vm: ChatViewModel, text: String) {
        vm.onInputChanged(text)
        vm.sendMessage()
    }

    /** Words the microphone already has when the model gets busy. */
    private suspend fun TestScope.speakWhile(vm: ChatViewModel, text: String, busy: () -> Unit) {
        vm.startVoiceInput()
        runCurrent()
        busy()
        voiceEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, text, captureSessionId = 1L))
        runCurrent()
    }

    @Test
    fun `spoken words reach the phone app while an answer is generated, and the answer goes on`() = runTest(dispatcher) {
        val finish = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            generating.value = true
            emit(GenerationResult.Token("Once upon "))
            finish.await()
            emit(GenerationResult.Token("a time."))
            generating.value = false
            emit(GenerationResult.Complete(durationMs = 1L))
        }
        val vm = createViewModel()
        advanceUntilIdle()

        speakWhile(vm, "call an ambulance dad's collapsed") {
            send(vm, "Tell me a long story about a dragon")
            runCurrent()
            assertTrue(generating.value)
        }

        assertEquals(listOf<String?>("an ambulance"), contacts)
        assertTrue(generating.value, "the call must not wait for the answer")
        assertTrue(vm.getConversationAsText().contains("Press call to ring 111."))
        verify(exactly = 0) { inferenceEngine.cancelGeneration() }

        finish.complete(Unit)
        advanceUntilIdle()
        assertTrue(vm.getConversationAsText().contains("Once upon a time."), vm.getConversationAsText())
        verify(exactly = 1) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `other spoken words while an answer is generated are still not a turn`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        speakWhile(vm, "call the police station") { generating.value = true }
        advanceUntilIdle()

        assertEquals(emptyList<String?>(), contacts)
        assertFalse(vm.getConversationAsText().contains("police station"))
    }

    @Test
    fun `the keyboard's Send key while an answer is generated sends only a call for help`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        generating.value = true

        vm.onInputChanged("What's the capital of France?")
        vm.sendCallForHelpWhileGenerating()
        advanceUntilIdle()
        assertEquals("", vm.getConversationAsText())

        vm.onInputChanged("Call 111!")
        vm.sendCallForHelpWhileGenerating()
        advanceUntilIdle()
        assertEquals(listOf<String?>("111"), contacts)
        assertEquals("You: Call 111!\nJandal: Press call to ring 111.", vm.getConversationAsText())
        verify(exactly = 0) { inferenceEngine.cancelGeneration() }
    }

    @Test
    fun `a call for help while an answer is generated says which command was not done`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        generating.value = true

        vm.onInputChanged("Turn on the torch and call 111")
        vm.sendCallForHelpWhileGenerating()
        advanceUntilIdle()

        assertEquals(listOf<String?>("111"), contacts)
        assertEquals(
            "You: Turn on the torch and call 111\nJandal: Press call to ring 111. I haven't done the rest yet: turn on the torch. Ask me again.",
            vm.getConversationAsText(),
        )
    }

    @Test
    fun `the keyboard's Send key while the model loads again sends only a call for help and keeps other text`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        ready.value = false

        vm.onInputChanged("What's the capital of France?")
        vm.sendCallForHelpWhileReloading()
        advanceUntilIdle()
        assertEquals("", vm.getConversationAsText())
        assertEquals("What's the capital of France?", vm.inputText())
        verify(exactly = 0) { inferenceEngine.generate(any()) }

        vm.onInputChanged("Call 111!")
        vm.sendCallForHelpWhileReloading()
        advanceUntilIdle()
        assertEquals(listOf<String?>("111"), contacts)

        // The load ended just before the tap: an ordinary message.
        ready.value = true
        vm.onInputChanged("What's the capital of France?")
        vm.sendCallForHelpWhileReloading()
        advanceUntilIdle()
        verify(exactly = 1) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `spoken words reach the phone app while the model loads`() = runTest(dispatcher) {
        val loaded = CompletableDeferred<Unit>()
        val vm = createViewModel()
        advanceUntilIdle()
        // The model was dropped from memory. The next message loads it again, which takes a while.
        ready.value = false
        coEvery { inferenceEngine.initialize(any()) } coAnswers { loaded.await() }

        speakWhile(vm, "I need an ambulance") {
            send(vm, "Tell me a long story about a dragon")
            runCurrent()
        }

        assertEquals(listOf<String?>("an ambulance"), contacts)
        assertFalse(loaded.isCompleted)
        loaded.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `a call for help from Quick Actions does not need the reset, which stays for the next message`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        coEvery { inferenceEngine.resetConversation() } throws IllegalStateException("reset failed")
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } throws IllegalStateException("reset failed")

        vm.submitInitialQueryIfNeeded("He's not breathing, call 111")
        advanceUntilIdle()

        assertEquals(listOf<String?>("111"), contacts)
        assertTrue(vm.getConversationAsText().contains("Press call to ring 111."))

        coVerify(exactly = 1) { conversationRepository.renameConversation(any(), "He's not breathing, call 111…") }

        // The due reset is still made (and fails) before another message is routed.
        send(vm, "call 111 2345")
        advanceUntilIdle()
        assertEquals(1, contacts.size)
    }

    @Test
    fun `a dictated message keeps its words while an answer is generated, and a bare call ends the question`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        slotFillerManager.startSlotFill(
            "conv-existing",
            PendingSlotRequest(intentName = "send_sms", existingParams = mapOf("contact" to "Sam"), missingSlot = SlotSpec(name = "message", promptTemplate = "And?")),
        )
        generating.value = true

        vm.onInputChanged("Dad fell, I need an ambulance")
        vm.sendCallForHelpWhileGenerating()
        advanceUntilIdle()
        assertEquals(emptyList<String?>(), contacts)
        assertTrue(slotFillerManager.hasPendingFor("conv-existing"))

        vm.onInputChanged("Call an ambulance!")
        vm.sendCallForHelpWhileGenerating()
        advanceUntilIdle()
        assertEquals(listOf<String?>("an ambulance"), contacts)
        assertFalse(slotFillerManager.hasPendingFor("conv-existing"))
    }
}
