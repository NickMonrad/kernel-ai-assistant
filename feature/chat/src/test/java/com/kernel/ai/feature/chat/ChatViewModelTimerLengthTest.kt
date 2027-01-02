package com.kernel.ai.feature.chat

import io.mockk.verify
import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceSpeakRequest
import com.kernel.ai.feature.chat.model.ChatMessage
import com.kernel.ai.feature.chat.model.ChatUiState
import io.mockk.coEvery
import io.mockk.every
import io.mockk.spyk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3347: a model's set_timer call runs for the length of the user's message, and the reply, shown and spoken, gives that length. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTimerLengthTest : ChatViewModelTestFixture() {

    override val kernelAIToolSet: KernelAIToolSet = spyk(KernelAIToolSet { skillRegistry })
    override val slotFillerManager = SlotFillerManager(IntentContractRegistry())
    private val realExecutor by lazy { SkillExecutor(skillRegistry) }

    private val ran = mutableListOf<Map<String, String>>()
    private val shown = mutableListOf<String>()
    private var modelAnswer = "Sure."

    private val recorder = object : Skill {
        override val name = "run_intent"
        override val description = name
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult {
            ran += call.arguments
            val seconds = call.arguments["duration_seconds"]?.toInt() ?: return SkillResult.Success("Added milk to your shopping list.")
            return SkillResult.Success("Timer set for ${seconds / 60} minutes.")
        }
    }

    @BeforeEach
    override fun setUp() {
        super.setUp()
        LockedActionGate.install(locked = { false }, optIn = { false })
        coEvery { kernelAIToolSet.withFramedTurnGate<Any?>(any(), any()) } coAnswers { callOriginal() }
        coEvery { skillExecutor.execute(any(), any(), any(), any()) } coAnswers { realExecutor.execute(firstArg(), secondArg(), thirdArg(), arg(3)) }
        every { skillRegistry.get(any()) } answers { recorder.takeIf { firstArg<String>() == "run_intent" } }
        coEvery { conversationRepository.addMessage(any(), "assistant", capture(shown), any(), any(), any()) } returns "assistant-msg"
        every { inferenceEngine.generate(any()) } answers {
            flow {
                emit(GenerationResult.Token(modelAnswer))
                emit(GenerationResult.Complete(durationMs = 1L))
            }
        }
    }

    private fun TestScope.send(text: String) {
        val model = createViewModel(conversationId = "conv-existing")
        advanceUntilIdle()
        model.onInputChanged(text)
        model.sendMessage()
        advanceUntilIdle()
    }

    @Test
    fun `a text call for 7 minutes from a message that says 17 runs as 17 and shows the app's confirmation`() = runTest(dispatcher) {
        modelAnswer = """{"name": "run_intent", "arguments": {"intent_name": "set_timer", "duration_minutes": "7"}}"""
        send("set a timer for 17")

        assertEquals("1020", ran.single()["duration_seconds"])
        assertTrue(shown.contains("Timer set for 17 minutes."), shown.toString())
        assertFalse(shown.any { Regex("\\b7 minutes").containsMatchIn(it) }, shown.toString())
    }

    private val spoken = mutableListOf<String>()
    private val seen = mutableListOf<String>()

    /** Says [text] to a model that writes [before], sets 7 minutes, does [more] and writes [after]. Every state of the bubble is in [seen]. */
    private fun TestScope.say(text: String, after: List<String>, before: String = "", more: () -> Unit = {}): String {
        val voiceInput = MutableSharedFlow<VoiceInputEvent>(extraBufferCapacity = 8)
        spokenResponsesEnabled.value = true
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(true)
        every { voiceInputController.events } returns voiceInput
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        coEvery { voiceOutputController.speak(any()) } coAnswers { spoken += firstArg<VoiceSpeakRequest>().text; VoiceOutputResult.Spoken }
        coEvery { voiceOutputController.openStreamingSession(any()) } coAnswers { spoken += firstArg<VoiceSpeakRequest>().text; voiceStreamingSession }
        coEvery { voiceOutputController.openPreSynthesisedSession(any()) } returns voiceStreamingSession
        coEvery { voiceStreamingSession.release(any()) } coAnswers { spoken += "early: " + firstArg<VoiceSpeakRequest>().text; true }
        coEvery { voiceStreamingSession.append(any(), any()) } returns VoiceOutputResult.Spoken
        every { inferenceEngine.generate(any()) } answers {
            flow {
                if (before.isNotEmpty()) { emit(GenerationResult.Token(before)); delay(1_000) }
                kernelAIToolSet.runIntent("set_timer", """{"duration_minutes":"7"}""")
                more()
                seen.clear()
                after.forEach { emit(GenerationResult.Token(it)); delay(1_000) }
                emit(GenerationResult.Complete(durationMs = 1L))
            }
        }
        val model = createViewModel(QuickIntentRouter())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            model.uiState.collect { state -> (state as? ChatUiState.Ready)?.messages?.lastOrNull()?.takeIf { it.role == ChatMessage.Role.ASSISTANT }?.let { seen += it.content } }
        }
        advanceUntilIdle()
        model.startVoiceInput()
        advanceUntilIdle()
        voiceInput.tryEmit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, text, captureSessionId = 1L))
        advanceUntilIdle()
        assertEquals("1020", ran.first()["duration_seconds"])
        return shown.last()
    }

    private fun assertHeard(expected: String) = assertEquals(listOf(expected.replace("\n\n", " ")), spoken.map { it.replace("\n\n", " ") })

    @Test
    fun `the answer to a second question stays, and the wrong length is never on the screen after the call`() = runTest(dispatcher) {
        val reply = say("Setus 17 mine timer. What's the capital of France?", listOf("A timer ", "for 7 ", "minutes has been set. ", "The capital ", "of France is Paris."))

        assertEquals("A timer for 17 minutes has been set. The capital of France is Paris.", reply)
        assertHeard(reply)
        assertTrue(seen.any { it == "A timer for 17 minutes has been set." || it == "A timer for 17 minutes has been set. " }, seen.toString())
        assertFalse(seen.any { "for 7" in it }, seen.toString())
    }

    @Test
    fun `other minutes in the answer survive`() = runTest(dispatcher) {
        val reply = say("Setus 17 mine timer. How long do I boil eggs", listOf("I've set a timer for 7 minutes. ", "Boil eggs for 7 minutes for soft, or 10 minutes for hard."))

        assertEquals("I've set a timer for 17 minutes. Boil eggs for 7 minutes for soft, or 10 minutes for hard.", reply)
        assertHeard(reply)
    }

    @Test
    fun `another tool after the timer keeps both, and nobody denies the timer`() = runTest(dispatcher) {
        val reply = say("Setus 17 mine timer. Also milk goes on the shopping list", listOf("I've set a timer for 7 minutes and added milk to your shopping list.")) {
            kernelAIToolSet.runIntent("add_to_list", """{"item":"milk","list_name":"shopping"}""")
        }

        assertEquals(2, ran.size)
        assertEquals("I've set a timer for 17 minutes and added milk to your shopping list.", reply)
        assertHeard(reply)
    }

    @Test
    fun `a model that says nothing of the timer gets the app's line`() = runTest(dispatcher) {
        assertEquals("Timer set for 17 minutes.\n\nParis.", say("Setus 17 mine timer. What's the capital of France?", listOf("Paris.")))
        assertHeard("Timer set for 17 minutes. Paris.")
    }

    @Test
    fun `a wrong length written before the call is not spoken`() = runTest(dispatcher) {
        say("Time me for 17 minutes", listOf("Done."), before = "Okay, I'm starting a timer for 7 minutes now. Just a moment while I do that")

        assertFalse(spoken.any { "7 minutes" in it && "17 minutes" !in it }, spoken.toString())
    }

    @Test
    fun `a new send clears the last turn's correction before its reply`() = runTest(dispatcher) {
        modelAnswer = """{"name": "run_intent", "arguments": {"intent_name": "set_timer", "duration_minutes": "7"}}"""
        send("set a timer for 17")
        modelAnswer = "Sure."
        send("what's the weather")

        verify(atLeast = 2) { kernelAIToolSet.clearTimerCorrection() }
        assertFalse(shown.last().contains("Timer set for 17 minutes."), shown.toString())
    }

    @Test
    fun `a text call with a duration key and no unit runs as the message says`() = runTest(dispatcher) {
        modelAnswer = """{"name": "run_intent", "arguments": {"intent_name": "set_timer", "duration": "7"}}"""
        send("Time me for 17 minutes")

        assertEquals("1020", ran.single()["duration_seconds"])
        assertFalse(ran.single().containsKey("duration"), ran.single().toString())
        assertTrue(shown.contains("Timer set for 17 minutes."), shown.toString())
    }
}
