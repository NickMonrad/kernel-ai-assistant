package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceOutputEvent
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** #2703: "After lunch set a timer for 10 minutes" asks first. Real router; a recorder stands for every skill. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelLaterActionTest : ChatViewModelTestFixture() {

    override val slotFillerManager = SlotFillerManager(IntentContractRegistry())
    private val ran = mutableListOf<Map<String, String>>()
    private val voiceInputEvents = MutableSharedFlow<VoiceInputEvent>()
    private val voiceOutputEvents = MutableSharedFlow<VoiceOutputEvent>()
    private val question = "I can't start a timer later. Do you want me to start it now?"

    private fun recordSkills() {
        every { skillRegistry.get(any()) } answers {
            val skill = firstArg<String>()
            if (skill == "run_intent") recorder else null
        }
        every { slotValidationRegistry.validateParams(any(), any()) } returns null
        every { voiceInputController.events } returns voiceInputEvents
        every { voiceOutputController.events } returns voiceOutputEvents
    }

    private val recorder = object : Skill {
        override val name = "run_intent"
        override val description = "Recorder"
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult {
            ran += call.arguments
            return SkillResult.DirectReply("Done.")
        }
    }

    private fun TestScope.chat(vararg messages: String): ChatViewModel {
        recordSkills()
        val vm = createViewModel()
        advanceUntilIdle()
        messages.forEach { say(vm, it) }
        return vm
    }

    private fun TestScope.say(vm: ChatViewModel, text: String) {
        vm.onInputChanged(text)
        vm.sendMessage()
        advanceUntilIdle()
    }

    private val names get() = ran.map { it["intent_name"] }

    @Test
    fun `it asks and starts nothing, and the model has no turn`() = runTest(dispatcher) {
        val vm = chat("After lunch set a timer for 10 minutes")
        assertTrue(vm.getConversationAsText().endsWith("Jandal: $question"), vm.getConversationAsText())
        assertTrue(ran.isEmpty())
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["yes", "Yes please.", "yeah", "sure", "ok do it", "āe"])
    fun `a yes starts the timer once`(yes: String) = runTest(dispatcher) {
        val vm = chat("After lunch set a timer for 10 minutes", yes)
        assertEquals(listOf("600"), ran.map { it["duration_seconds"] })
        assertTrue(vm.getConversationAsText().endsWith("Jandal: Done."), vm.getConversationAsText())
        say(vm, "yes")
        assertEquals(1, ran.size)
    }

    @ParameterizedTest
    @ValueSource(strings = ["no", "No thanks", "nah", "not now", "never mind"])
    fun `a no leaves it and the model has no turn`(no: String) = runTest(dispatcher) {
        val vm = chat("after work turn on the torch", no)
        assertTrue(vm.getConversationAsText().endsWith("Jandal: Okay, I'll leave it."), vm.getConversationAsText())
        say(vm, "yes")
        assertTrue(ran.isEmpty())
    }

    @Test
    fun `a yes counts only straight after the question`() = runTest(dispatcher) {
        chat("after work turn on the torch", "how far is the moon", "yes")
        assertTrue(ran.isEmpty())
    }

    @Test
    fun `another command runs in its place and the held one is dropped`() = runTest(dispatcher) {
        chat("after work turn on the torch", "set a timer for 5 minutes", "yes")
        assertEquals(listOf("set_timer"), names)
    }

    @Test
    fun `both parts of a joined request run on a yes`() = runTest(dispatcher) {
        chat("after dinner set a timer for 10 minutes and turn on the torch", "yes")
        assertEquals(listOf("set_timer", "toggle_flashlight_on"), names)
    }

    @Test
    fun `a missing length is asked after the yes`() = runTest(dispatcher) {
        val vm = chat("after lunch set a timer", "yes")
        assertTrue(ran.isEmpty())
        assertTrue(slotFillerManager.hasPendingFor("conv-existing"), vm.getConversationAsText())
        say(vm, "10 minutes")
        assertEquals(listOf("set_timer"), names)
    }

    @Test
    fun `a call for help after the question calls, and a later yes runs nothing old`() = runTest(dispatcher) {
        chat("after work turn on the torch", "call 111", "yes")
        assertEquals(listOf("make_call"), names)
    }

    @Test
    fun `by voice the mic opens again for the answer`() = runTest(dispatcher) {
        recordSkills()
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        spokenResponsesEnabled.value = true
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(true)
        val vm = createViewModel()
        advanceUntilIdle()
        speak(vm)
        coVerify(exactly = 2) { voiceInputController.startListening(any()) }
    }

    @Test
    fun `on a locked phone the question says to unlock and opens no mic`() = runTest(dispatcher) {
        LockedActionGate.install(locked = { true }, optIn = { true }, openAnswerMic = { true })
        try {
            recordSkills()
            coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
            spokenResponsesEnabled.value = true
            every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(true)
            val vm = createViewModel()
            advanceUntilIdle()
            speak(vm)
            assertTrue(vm.getConversationAsText().endsWith("$question Unlock your phone to answer."), vm.getConversationAsText())
            coVerify(exactly = 1) { voiceInputController.startListening(any()) }
        } finally {
            LockedActionGate.install(locked = { false }, optIn = { true })
        }
    }

    private suspend fun TestScope.speak(vm: ChatViewModel) {
        vm.startVoiceInput()
        voiceInputEvents.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "after lunch set a timer for ten minutes", captureSessionId = 1L))
        advanceUntilIdle()
        assertTrue(question in vm.getConversationAsText(), vm.getConversationAsText())
        voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStarted(question))
        advanceUntilIdle()
        repeat(2) {
            voiceOutputEvents.emit(VoiceOutputEvent.SpeakingStopped)
            advanceUntilIdle()
        }
    }
}
