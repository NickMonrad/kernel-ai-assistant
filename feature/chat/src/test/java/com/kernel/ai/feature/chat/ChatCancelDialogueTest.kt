package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.voice.NO_SPEECH_WINDOW_EXHAUSTED
import com.kernel.ai.core.voice.REASK_CAPTURE_DELAY_MS
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceSpeakRequest
import androidx.lifecycle.viewModelScope
import io.mockk.coEvery
import io.mockk.every
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3421: whole chats, typed and by voice, with the real router, slot manager and intent handler. What counts is which alarms are left. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatCancelDialogueTest : ChatViewModelTestFixture() {

    override val kernelAIToolSet: KernelAIToolSet = spyk(KernelAIToolSet { skillRegistry })
    override val slotFillerManager = SlotFillerManager(IntentContractRegistry())
    private val executor by lazy { SkillExecutor(skillRegistry) }
    private val table = ClockTable()
    private val shown = mutableListOf<String>()
    private val heard = MutableSharedFlow<VoiceInputEvent>()
    private val spoken = MutableSharedFlow<VoiceOutputEvent>()
    private var micOpened = 0
    private var open: ChatViewModel? = null

    /** What the model does when a message reaches it. */
    private var model: () -> String = { "Sure." }

    @BeforeEach
    override fun setUp() {
        super.setUp()
        LockedActionGate.install(locked = { false }, optIn = { false })
        coEvery { kernelAIToolSet.withFramedTurnGate<Any?>(any(), any()) } coAnswers { callOriginal() }
        coEvery { skillExecutor.execute(any(), any(), any(), any()) } coAnswers { executor.execute(firstArg(), secondArg(), thirdArg(), arg(3)) }
        every { skillRegistry.get(any()) } answers { table.skill.takeIf { firstArg<String>() == "run_intent" } }
        coEvery { conversationRepository.addMessage(any(), "assistant", capture(shown), any(), any(), any()) } returns "assistant-msg"
        every { inferenceEngine.generate(any()) } answers {
            flow {
                emit(GenerationResult.Token(model()))
                emit(GenerationResult.Complete(durationMs = 1L))
            }
        }
        every { voiceInputController.events } returns heard
        every { voiceInputController.notices } returns MutableSharedFlow(replay = 1)
        every { voiceOutputController.events } returns spoken
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(true)
        coEvery { voiceInputController.startListening(any()) } answers {
            micOpened++
            VoiceInputStartResult.Started(1L)
        }
        coEvery { voiceOutputController.openPreSynthesisedSession(any()) } returns null
        coEvery { voiceOutputController.openStreamingSession(any()) } returns voiceStreamingSession
        coEvery { voiceStreamingSession.append(any(), any()) } returns VoiceOutputResult.Spoken
        // A re-ask reports its start here. The test says when it ends.
        coEvery { voiceOutputController.speak(any()) } coAnswers {
            spoken.emit(VoiceOutputEvent.SpeakingStarted(firstArg<VoiceSpeakRequest>().text))
            VoiceOutputResult.Spoken
        }
        table.alarm("six", 6)
        table.alarm("gym", 7, "Gym")
    }

    private fun TestScope.chat(vararg messages: String): ChatViewModel {
        val chat = createViewModel(QuickIntentRouter(intentContractRegistry = IntentContractRegistry()), conversationId = "conv-existing").also { open = it }
        advanceUntilIdle()
        for (message in messages) {
            chat.onInputChanged(message)
            chat.sendMessage()
            advanceUntilIdle()
        }
        return chat
    }

    private fun TestScope.type(chat: ChatViewModel, message: String) {
        chat.onInputChanged(message)
        chat.sendMessage()
        advanceUntilIdle()
    }

    private fun fresh() {
        open?.viewModelScope?.cancel()
        table.alarms.clear()
        table.timers.clear()
        table.ran.clear()
        table.alarm("six", 6)
        table.alarm("gym", 7, "Gym")
        slotFillerManager.dropPendingFor("conv-existing")
        shown.clear()
    }

    @Test
    fun `plain answers cancel the one that was named`() = runTest(dispatcher) {
        for (yes in listOf("um yes", "oh yes please", "yes cancel that", "yes cancel the 6am alarm", "yeah go on", "go on then", "cancel it", "delete it", "ok")) {
            fresh()
            chat("I don't need the alarm for 6am", yes)
            assertEquals(setOf("gym"), table.ids(), yes)
            assertEquals(listOf<String?>("ask_to_cancel", "cancel_alarm"), table.ran, yes)
        }
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `no cancel it asks twice and then says that the alarm is on`() = runTest(dispatcher) {
        chat("I don't need the alarm for 6am", "no cancel it", "no cancel it", "no cancel it")
        assertEquals(setOf("six", "gym"), table.ids())
        assertEquals(2, shown.count { it.startsWith("Sorry, I didn't catch that.") })
        assertEquals("OK, I haven't cancelled it. Your alarm is still on.", shown.last())
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `yes to another time never cancels the one that was asked about`() = runTest(dispatcher) {
        chat("I don't need the alarm for 6am", "yes cancel the 7am alarm")
        assertTrue("six" in table.ids())
        fresh()
        chat("I don't need the alarm for 6am", "cancel the 7am alarm")
        assertEquals(setOf("six"), table.ids())
    }

    @Test
    fun `which timer`() = runTest(dispatcher) {
        val left = mapOf(
            "keep the 5 minute one" to setOf("five", "pasta"), "not the 5 minute one" to setOf("five", "pasta"), "leave the 5 minute one" to setOf("five", "pasta"),
            "set a timer for 5 minutes" to setOf("five", "pasta"), "add 5 minutes" to setOf("five", "pasta"), "wait 5 minutes" to setOf("five", "pasta"),
            "pause the 5 minute timer" to setOf("five", "pasta"), "restart the 5 minute timer" to setOf("five", "pasta"), "check the 5 minute timer" to setOf("five", "pasta"),
            "the 5 minute one" to setOf("pasta"), "just the first one" to setOf("pasta"), "cancel the pasta one" to setOf("five"), "both" to emptySet(), "all of them" to emptySet(),
        )
        for ((reply, timers) in left) {
            fresh()
            table.timer("five", null, 5)
            table.timer("pasta", "pasta", 10)
            chat("I don't need the timers", reply)
            assertEquals(timers + setOf("six", "gym"), table.ids(), reply)
        }
    }

    // ---- The model ---------------------------------------------------------------------------------------------------------

    private fun callsCancel(parameters: String = "{}"): () -> String = {
        kernelAIToolSet.runIntent("cancel_alarm", parameters)
        "I've cancelled your alarm."
    }

    @Test
    fun `a lone yes with no question open lets the model cancel nothing`() = runTest(dispatcher) {
        for (yes in listOf("yes", "ok", "yeah sure", "um yes")) {
            fresh()
            model = callsCancel()
            chat(yes)
            assertEquals(setOf("six", "gym"), table.ids(), yes)
            assertEquals("I haven't cancelled any alarms. Which alarm should I cancel?", shown.last(), yes)
        }
        // The question was dropped by another request.
        fresh()
        model = { "Paris." }
        val chat = chat("I don't need the alarm for 6am", "what's the capital of France")
        assertEquals("Paris.", shown.last())
        model = callsCancel()
        type(chat, "yes")
        assertEquals(setOf("six", "gym"), table.ids())
    }

    @Test
    fun `the model still cancels what a message asks for`() = runTest(dispatcher) {
        model = callsCancel()
        chat("please could you sort out the alarm, I want it gone")
        assertEquals(setOf("gym"), table.ids())
    }

    // ---- Voice -------------------------------------------------------------------------------------------------------------

    private suspend fun TestScope.hear(text: String) {
        heard.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.Command, text, captureSessionId = 1L))
        runCurrent()
    }

    private suspend fun TestScope.silence() {
        heard.emit(VoiceInputEvent.Error(VoiceCaptureMode.Command, "No speech heard. Try again.", captureSessionId = 1L, category = NO_SPEECH_WINDOW_EXHAUSTED))
        runCurrent()
    }

    /** Jandal's reply ends. The mic opens by itself a moment later, never earlier. */
    private suspend fun TestScope.spokenThenMic() {
        val before = micOpened
        spoken.emit(VoiceOutputEvent.SpeakingStarted("…"))
        runCurrent()
        spoken.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        advanceTimeBy(REASK_CAPTURE_DELAY_MS - 1)
        assertEquals(before, micOpened, "the mic is closed until the tail of the question is over")
        advanceTimeBy(2)
        runCurrent()
        assertEquals(before + 1, micOpened, "the mic opens for the answer")
    }

    private suspend fun TestScope.askByVoice(): ChatViewModel {
        spokenResponsesEnabled.value = true
        val chat = createViewModel(QuickIntentRouter(intentContractRegistry = IntentContractRegistry()), conversationId = "conv-existing").also { open = it }
        advanceUntilIdle()
        chat.startVoiceInput()
        runCurrent()
        hear("I don't need the alarm for 6am")
        advanceTimeBy(1_000)
        assertTrue(shown.last().endsWith("Shall I cancel it?"), shown.toString())
        spokenThenMic()
        return chat
    }

    @Test
    fun `a spoken cancel it counts in the first capture`() = runTest(dispatcher) {
        askByVoice()
        hear("cancel it")
        advanceTimeBy(1_000)
        assertEquals(setOf("gym"), table.ids())
    }

    @Test
    fun `the question's own echo in the first capture is silence`() = runTest(dispatcher) {
        askByVoice()
        hear("tomorrow shall I cancel it")
        advanceTimeBy(1_000)
        assertEquals(setOf("six", "gym"), table.ids())
        assertTrue(slotFillerManager.hasPendingFor("conv-existing"))
        spokenThenMic()
        hear("yes")
        advanceTimeBy(1_000)
        assertEquals(setOf("gym"), table.ids())
    }

    @Test
    fun `cancel it after a silent re-ask counts`() = runTest(dispatcher) {
        for (yes in listOf("cancel it", "yes cancel it", "cancel the alarm")) {
            fresh()
            askByVoice()
            silence()
            spokenThenMic()
            hear(yes)
            advanceTimeBy(1_000)
            assertEquals(setOf("gym"), table.ids(), yes)
        }
    }

    @Test
    fun `thanks that nobody said cancels nothing`() = runTest(dispatcher) {
        for (noise in listOf("Okay. Thank you.", "ok thanks", "thank you", "Thank you.")) {
            fresh()
            askByVoice()
            hear(noise)
            advanceTimeBy(1_000)
            assertEquals(setOf("six", "gym"), table.ids(), noise)
            assertTrue(slotFillerManager.hasPendingFor("conv-existing"), noise)
        }
    }

    @Test
    fun `silence to the end cancels nothing`() = runTest(dispatcher) {
        askByVoice()
        repeat(2) {
            silence()
            spokenThenMic()
        }
        silence()
        advanceTimeBy(1_000)
        assertEquals(setOf("six", "gym"), table.ids())
        assertFalse(slotFillerManager.hasPendingFor("conv-existing"))
    }
}
