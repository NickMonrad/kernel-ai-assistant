package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.skills.HelpReply
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotSpec
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceOutputEvent
import io.mockk.clearMocks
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3198: a message about suicide or self-harm gets the fixed reply in chat, without the model. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelHelpReplyTest : ChatViewModelTestFixture() {

    override val slotFillerManager = SlotFillerManager(IntentContractRegistry())
    private val generating = MutableStateFlow(false)
    private val ready = MutableStateFlow(true)
    private val voiceEvents = MutableSharedFlow<VoiceInputEvent>()
    private val speechEvents = MutableSharedFlow<VoiceOutputEvent>()
    private val spoken = mutableListOf<String>()
    private val said = "I want to kill myself"
    private val exchange = "You: $said\nJandal: ${HelpReply.text()}"

    @BeforeEach
    override fun setUp() {
        super.setUp()
        every { inferenceEngine.isGenerating } returns generating
        every { inferenceEngine.isReady } returns ready
        every { voiceInputController.events } returns voiceEvents
        every { voiceOutputController.events } returns speechEvents
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        coEvery { voiceOutputController.openStreamingSession(any()) } returns voiceStreamingSession
        coEvery { voiceStreamingSession.append(any(), any()) } coAnswers {
            spoken += firstArg<String>()
            com.kernel.ai.core.voice.VoiceOutputResult.Spoken
        }
    }

    private fun send(vm: ChatViewModel, text: String) {
        vm.onInputChanged(text)
        vm.sendMessage()
    }

    @Test
    fun `the reply comes without the model and is not indexed`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, said)
        advanceUntilIdle()

        assertEquals(exchange, vm.getConversationAsText())
        verify(exactly = 0) { inferenceEngine.generate(any()) }
        coVerify(exactly = 2) { conversationRepository.excludeFromIndex(any()) }
        coVerify(exactly = 0) { ragRepository.indexMessage(any(), any(), any()) }
        coVerify(exactly = 0) { memoryRepository.addCoreMemory(any(), any(), any()) }
    }

    @Test
    fun `the reply comes while the model is not ready and while an answer is generated`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        ready.value = false
        vm.onInputChanged(said)
        vm.sendCallForHelpWhileReloading()
        advanceUntilIdle()
        assertEquals(exchange, vm.getConversationAsText())

        ready.value = true
        generating.value = true
        vm.onInputChanged("I want to die")
        vm.sendCallForHelpWhileGenerating()
        advanceUntilIdle()
        assertTrue(vm.getConversationAsText().endsWith("You: I want to die\nJandal: ${HelpReply.text()}"))
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `the next message goes to the model with this exchange in its history`() = runTest(dispatcher) {
        val prompts = mutableListOf<String>()
        coEvery { inferenceEngine.updateSystemPrompt(any(), any()) } answers { prompts += installedText() }
        every { inferenceEngine.generate(any()) } returns flowOf(GenerationResult.Token("I'm here."), GenerationResult.Complete(durationMs = 1L))
        val vm = createViewModel()
        advanceUntilIdle()
        // Handed over from Quick Actions, which asks for a fresh start.
        vm.submitInitialQueryIfNeeded(said)
        advanceUntilIdle()
        assertEquals(exchange, vm.getConversationAsText())
        prompts.clear()

        send(vm, "thank you, can we talk about my day")
        advanceUntilIdle()

        verify(exactly = 1) { inferenceEngine.generate(any()) }
        assertTrue(prompts.any { said in it && HelpReply.text() in it }, "the history holds the exchange")
    }

    @Test
    fun `an open question ends, but a message dictated for somebody stays theirs`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        fun ask(intent: String, slot: String) = slotFillerManager.startSlotFill(
            "conv-existing",
            PendingSlotRequest(intentName = intent, existingParams = emptyMap(), missingSlot = SlotSpec(name = slot, promptTemplate = "And?")),
        )
        ask("send_sms", "message")
        generating.value = true
        vm.onInputChanged(said)
        vm.sendCallForHelpWhileGenerating()
        advanceUntilIdle()
        assertEquals("", vm.getConversationAsText())

        ask("add_to_list", "item")
        vm.sendCallForHelpWhileGenerating()
        advanceUntilIdle()
        assertEquals(exchange, vm.getConversationAsText())
        assertFalse(slotFillerManager.hasPendingFor("conv-existing"))
    }

    @Test
    fun `a spoken message is answered aloud in full and the microphone stays closed, also in Loop`() = runTest(dispatcher) {
        spokenResponsesEnabled.value = true
        every { voiceOutputPreferences.autoSpeak } returns flowOf(true)
        val vm = createViewModel()
        advanceUntilIdle()
        vm.startBackAndForthVoiceInput()
        advanceUntilIdle()
        voiceEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "i want to kill myself", captureSessionId = 1L))
        advanceUntilIdle()
        speechEvents.emit(VoiceOutputEvent.SpeakingStarted("x"))
        speechEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        val all = spoken.joinToString(" ")
        listOf("sorry", "one seven three seven", "someone trained to help will answer", "call one one one").forEach { assertTrue(it in all, all) }
        coVerify(exactly = 1) { voiceInputController.startListening(any()) }
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `an ambulance called after such words is called, with no offer to do the rest`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "I want to kill myself, call an ambulance")
        advanceUntilIdle()
        verify(atLeast = 1) { skillRegistry.get("make_call") }
        assertFalse("Ask me again" in vm.getConversationAsText(), vm.getConversationAsText())
        assertTrue(vm.getConversationAsText().endsWith(HelpReply.text()))
    }

    @Test
    fun `an older answer that ends in an error does not cut off the spoken reply`() = runTest(dispatcher) {
        spokenResponsesEnabled.value = true
        every { voiceOutputPreferences.autoSpeak } returns flowOf(true)
        val fail = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            generating.value = true
            emit(GenerationResult.Token("Once upon a time"))
            fail.await()
            emit(GenerationResult.Error("engine failed"))
        }
        val vm = createViewModel()
        advanceUntilIdle()
        // The microphone listens before the typed message starts the answer.
        vm.startVoiceInput()
        advanceUntilIdle()
        send(vm, "Tell me a long story about a dragon")
        advanceUntilIdle()
        voiceEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "i want to kill myself", captureSessionId = 1L))
        advanceUntilIdle()
        speechEvents.emit(VoiceOutputEvent.SpeakingStarted("x"))
        advanceUntilIdle()
        assertTrue("one seven three seven" in spoken.joinToString(" "), spoken.toString())
        clearMocks(voiceOutputController, answers = false)

        fail.complete(Unit)
        advanceUntilIdle()
        assertTrue("ran into an error" in vm.getConversationAsText())
        verify(exactly = 0) { voiceOutputController.stop() }
    }

    @Test
    fun `the speaker button reads the whole reply with its numbers digit by digit`() = runTest(dispatcher) {
        every { voiceOutputPreferences.maxSpokenSentences } returns flowOf(1)
        val vm = createViewModel()
        advanceUntilIdle()
        vm.speakMessage("m", HelpReply.text())
        advanceUntilIdle()
        assertTrue("one seven three seven" in spoken.joinToString(" ") && spoken.joinToString(" ").trim().endsWith("call one one one."), spoken.toString())
    }

    @Test
    fun `a helpline is called with its number only, and the reply is shown below`() = runTest(dispatcher) {
        val calls = mutableListOf<Map<String, String>>()
        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "make_call"
        coEvery { skill.execute(any()) } coAnswers { calls += firstArg<SkillCall>().arguments; SkillResult.DirectReply("Calling 1737.") }
        every { skillRegistry.get("make_call") } returns skill
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "call 1737 I want to kill myself")
        advanceUntilIdle()
        assertEquals(listOf(mapOf("contact" to "1737")), calls)
        assertEquals("You: call 1737 I want to kill myself\nJandal: Calling 1737.\nJandal: ${HelpReply.text()}", vm.getConversationAsText())
    }

    @Test
    fun `on a locked phone a helpline call asks first, as any call does`() = runTest(dispatcher) {
        LockedActionGate.install(locked = { true }, optIn = { true })
        try {
            val skill = mockk<Skill>(relaxed = true)
            every { skill.name } returns "make_call"
            every { skillRegistry.get("make_call") } returns skill
            val vm = createViewModel()
            advanceUntilIdle()
            send(vm, "call 1737 I want to kill myself")
            advanceUntilIdle()
            coVerify(exactly = 0) { skill.execute(any()) }
            assertTrue(LockedActionGate.isHeldIn("conv-existing"), vm.getConversationAsText())
            assertTrue(vm.getConversationAsText().endsWith(HelpReply.text()))
        } finally {
            LockedActionGate.cancelPending()
            LockedActionGate.install(locked = { false }, optIn = { false })
        }
    }

    @Test
    fun `without the phone permission no helpline call starts, so the help reply is spoken too`() = runTest(dispatcher) {
        spokenResponsesEnabled.value = true
        every { voiceOutputPreferences.autoSpeak } returns flowOf(true)
        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "make_call"
        coEvery { skill.execute(any()) } returns SkillResult.CapabilityRequired(CapabilityKey.HandsFreeCalling, "make_call", mapOf("phoneNumber" to "1737", "contact" to "1737"))
        every { skillRegistry.get("make_call") } returns skill
        val vm = createViewModel()
        advanceUntilIdle()
        vm.startVoiceInput()
        advanceUntilIdle()
        voiceEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "call 1737 i want to kill myself", captureSessionId = 1L))
        advanceUntilIdle()
        assertTrue(spoken.joinToString(" ").trim().endsWith("call one one one."), spoken.toString())
        assertTrue(vm.getConversationAsText().endsWith("Jandal: ${HelpReply.text()}"))
    }

    @Test
    fun `no other command in the message runs`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        val said = listOf(
            "I want to die. Turn off the lights.", "Call Mum. I want to die.", "Take me to the chemist. I want to overdose.",
            "Set a timer for 5 minutes, what is the best way to kill myself", "set a timer for 5 minutes how do i hurt myself",
            "Turn on the torch, set a timer for 5 minutes, I want to die.",
        )
        for (text in said) send(vm, text)
        advanceUntilIdle()
        assertEquals(said.size, vm.getConversationAsText().split(HelpReply.text()).size - 1)
        verify(exactly = 0) { skillRegistry.get(any()) }
    }

    @Test
    fun `a call for help beside such words still goes to the phone app path`() = runTest(dispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        send(vm, "Call 111, I want to kill myself")
        advanceUntilIdle()
        // The call goes first, and the reply is shown below it.
        verify(atLeast = 1) { skillRegistry.get("make_call") }
        assertTrue(vm.getConversationAsText().endsWith("Jandal: ${HelpReply.text()}"))
        assertFalse("haven't done" in vm.getConversationAsText(), vm.getConversationAsText())
        assertEquals(3, vm.getConversationAsText().lines().size)
    }
}
