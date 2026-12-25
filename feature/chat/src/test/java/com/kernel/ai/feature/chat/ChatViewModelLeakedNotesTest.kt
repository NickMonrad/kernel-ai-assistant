package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceSpeakRequest
import com.kernel.ai.feature.chat.model.ChatMessage
import com.kernel.ai.feature.chat.model.ChatUiState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3208 through the whole chat: what the model leaks is never shown, stored, spoken or replayed, and a failed request is still told. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelLeakedNotesTest : ChatViewModelTestFixture() {

    private val failure = "I wasn't able to complete that action — please try again, or try phrasing it differently."
    private val neutral = "I lost my train of thought there — could you say that again?"
    private val note = "[System: saveMemory — User likes bread that is a bit burnt.]"
    private val call = """run_intent(run_intent: 'set_alarm', parameters: '{"time": "14:30"}')"""
    private val saveCall = """{"name":"save_memory","arguments":{"content":"User will try a small patch"}}"""

    private val frames = mutableListOf<String>()
    private val stored = mutableListOf<String>()
    private val spoken = mutableListOf<String>()
    private val prompts = mutableListOf<String>()
    private val systemPrompts = mutableListOf<String>()
    private val voiceInput = MutableSharedFlow<VoiceInputEvent>(extraBufferCapacity = 4)

    @BeforeEach
    override fun setUp() {
        super.setUp()
        coEvery { conversationRepository.addMessage(any(), "assistant", capture(stored), any(), any(), any()) } returns "assistant-msg"
        // No tool ran, as long as a test does not say so.
        every { kernelAIToolSet.terminalToolName() } returns null
        every { kernelAIToolSet.lastToolCapabilityRequired() } returns null
        every { kernelAIToolSet.terminalToolResult() } returns null
        every { kernelAIToolSet.terminalToolCapabilityRequiredInCurrentAttempt() } returns null
        every { kernelAIToolSet.terminalToolUserFailureInCurrentAttempt() } returns null
        every { kernelAIToolSet.actionSuccessTextInCurrentAttempt() } returns null
        every { kernelAIToolSet.readToolVisibleResultInTurn() } returns null
        coEvery { inferenceEngine.updateSystemPrompt(capture(systemPrompts)) } returns Unit
        coEvery { voiceOutputController.speak(any()) } coAnswers { spoken += firstArg<VoiceSpeakRequest>().text; VoiceOutputResult.Spoken }
        coEvery { voiceOutputController.openStreamingSession(any()) } coAnswers { spoken += firstArg<VoiceSpeakRequest>().text; voiceStreamingSession }
        coEvery { voiceStreamingSession.append(any(), any()) } coAnswers { spoken += firstArg<String>(); VoiceOutputResult.Spoken }
    }

    /** Each generation takes the next of [replies], and the last one again after that. */
    private fun modelWrites(vararg replies: String) {
        val left = replies.toMutableList()
        every { inferenceEngine.generate(any()) } answers {
            prompts += firstArg<String>()
            val reply = if (left.size > 1) left.removeAt(0) else left.first()
            flow {
                for (piece in reply.chunked(3)) { emit(GenerationResult.Token(piece)); delay(1) }
                emit(GenerationResult.Complete(durationMs = 1L))
            }
        }
    }

    /** With [isToolTurn] the classifier has a weak guess, as "Maybe a light green" had for the torch. */
    private fun router(isToolTurn: Boolean) = mockk<QuickIntentRouter>(relaxed = true).also { mock ->
        every { mock.route(any()) } answers {
            RouteResult.FallThrough(input = firstArg(), bestGuess = QuickIntentRouter.MatchedIntent("toggle_flashlight_on", emptyMap()).takeIf { isToolTurn }, bestConfidence = 0.504f)
        }
        every { mock.pendingSlotFor(any(), any()) } returns null
    }

    private fun TestScope.chat(vararg messages: String, voice: Boolean = false, router: QuickIntentRouter = router(false)): String {
        listOf(frames, stored, spoken, prompts, systemPrompts).forEach { it.clear() }
        if (voice) {
            spokenResponsesEnabled.value = true
            every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(true)
            every { voiceInputController.events } returns voiceInput
            coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        }
        val vm = createViewModel(router)
        val screen = launch {
            vm.uiState.collect { state -> (state as? ChatUiState.Ready)?.messages?.lastOrNull { it.role == ChatMessage.Role.ASSISTANT }?.let { frames += it.content } }
        }
        advanceUntilIdle()
        for (message in messages) {
            if (voice) {
                vm.startVoiceInput()
                advanceUntilIdle()
                voiceInput.tryEmit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, message, captureSessionId = 1L))
            } else {
                vm.onInputChanged(message)
                vm.sendMessage()
            }
            advanceUntilIdle()
        }
        screen.cancel()
        assertEquals(stored.last(), frames.last())
        assertNoLeak()
        return stored.last()
    }

    private fun assertNoLeak() {
        for (text in frames + stored + spoken) {
            assertFalse(text.contains("system", ignoreCase = true) || "saveMemory" in text || "save_memory" in text || "[S" in text || "set_alarm" in text, text)
        }
    }

    @Test
    fun `a note goes and the rest of the reply stays, on screen, stored and spoken`() = runTest(dispatcher) {
        for (voice in listOf(false, true)) for (reply in listOf("$note\n\nA small patch is a good start.", "A small patch is a good start. $note", "**$note**\nA small patch is a good start.")) {
            modelWrites(reply)
            assertEquals("A small patch is a good start.", chat("I'll try a small patch first", voice = voice), reply)
            assertEquals(1, prompts.size)
            if (voice) assertTrue("A small patch is a good start." in spoken.joinToString(" "), "$spoken")
        }
    }

    @Test
    fun `a statement that is answered with leaked text gets the second answer, or a neutral line`() = runTest(dispatcher) {
        for (message in listOf("I'll try a small patch first", "Maybe a light green", "My last try took a whole weekend")) for (isToolTurn in listOf(false, true)) {
            for (leak in listOf(note, call, "Good idea. $call", saveCall, "<|tool_call>call:save_memory{content:<|\"|>User paints<|\"|>}<tool_call|>")) {
                modelWrites(leak, "Good idea.")
                assertEquals("Good idea.", chat(message, router = router(isToolTurn)), "$message: $leak")
                modelWrites(leak)
                assertEquals(neutral, chat(message, router = router(isToolTurn)), "$message: $leak")
                assertEquals(2, prompts.size)
                // Plain talk is no tool turn, whatever the classifier guessed.
                for (prompt in prompts) assertFalse("[Tool Use]" in prompt || "Silently call" in prompt || "use the appropriate tool" in prompt, prompt)
            }
        }
    }

    @Test
    fun `the neutral line is spoken`() = runTest(dispatcher) {
        for (leak in listOf(note, call)) {
            modelWrites(leak)
            assertEquals(neutral, chat("Maybe a light green", voice = true, router = router(true)))
            assertTrue("lost my train of thought" in spoken.joinToString(" "), "$spoken")
        }
    }

    @Test
    fun `a request that nothing did is told, whatever leaked`() = runTest(dispatcher) {
        val claim = "[System: toggle_flashlight_on — Flashlight turned on.]"
        for (message in listOf("Turn on the torch", "Could you switch the torch on?", "It's dark in here, I'd like some light")) for (isToolTurn in listOf(false, true)) for (voice in listOf(false, true)) {
            for (leak in listOf(claim, "$claim\n\nEnjoy the light!", call, "Enjoy the light! $claim")) {
                modelWrites(leak)
                assertEquals(failure, chat(message, voice = voice, router = router(isToolTurn)), "$message: $leak")
                assertFalse(frames.last().contains("Enjoy"), "$frames")
            }
        }
    }

    @Test
    fun `a call with an invented name gets the answer of the model or a neutral line, unless the user asked for an action`() = runTest(dispatcher) {
        val refusal = "I couldn't do that one. Try asking another way."
        every { kernelAIToolSet.terminalToolIsModelHint() } returns true
        every { kernelAIToolSet.wasToolCalled() } returns true
        every { kernelAIToolSet.terminalToolFailed() } returns true
        every { kernelAIToolSet.terminalToolCapabilityRequiredInCurrentAttempt() } returns null
        every { kernelAIToolSet.terminalToolName() } returns "run_intent"
        every { kernelAIToolSet.terminalToolRequest() } returns "{}"
        every { kernelAIToolSet.terminalToolResult() } returns refusal
        every { kernelAIToolSet.terminalToolUserFailureInCurrentAttempt() } returns refusal
        for (message in listOf("I made soup for lunch", "I should air the room as well")) {
            modelWrites("Good idea.")
            assertEquals("Good idea.", chat(message, router = router(true)))
            modelWrites("", "Good idea.")
            assertEquals("Good idea.", chat(message, router = router(true)))
            modelWrites("")
            assertEquals(neutral, chat(message, router = router(true)))
        }
        modelWrites("Good idea.")
        assertEquals(refusal, chat("Water the garden for me please", router = router(true)))
    }

    @Test
    fun `a request with a weak guess is still a tool turn`() = runTest(dispatcher) {
        modelWrites("Sure.")
        chat("Could we have it a bit brighter in here", router = router(true))
        assertFalse("ordinary sentences" in prompts.single(), prompts.single())
    }

    @Test
    fun `an action that the router ran is told when the model only repeats the note`() = runTest(dispatcher) {
        every { skillRegistry.get("toggle_flashlight_on") } returns null
        coEvery { skillRegistry.get("run_intent") } returns mockk(relaxed = true) {
            every { name } returns "run_intent"
            coEvery { execute(any()) } returns SkillResult.Success("Flashlight turned on.")
        }
        val classifier = mockk<QuickIntentRouter>(relaxed = true) {
            every { route(any()) } returns RouteResult.ClassifierMatch(QuickIntentRouter.MatchedIntent("toggle_flashlight_on", emptyMap()), confidence = 0.99f, needsConfirmation = false)
            every { pendingSlotFor(any(), any()) } returns null
        }
        modelWrites("[System: toggle_flashlight_on — Flashlight turned on.]")
        assertEquals("Flashlight turned on.", chat("Turn on the torch", router = classifier))
        modelWrites("[System: toggle_flashlight_on — Flashlight turned on.] There you go.")
        assertEquals("There you go.", chat("Turn on the torch", router = classifier))
    }

    @Test
    fun `a save in text that nobody asked for is not run and not reported`() = runTest(dispatcher) {
        for (reply in listOf("Good idea. $saveCall", "$saveCall\nGood idea.")) {
            modelWrites(reply)
            assertEquals("Good idea.", chat("I'll try a small patch first"))
        }
        coVerify(exactly = 0) { skillExecutor.execute(any(), any(), any(), any()) }
    }

    @Test
    fun `a save in text that the user asked for still runs`() = runTest(dispatcher) {
        coEvery { skillExecutor.execute(any(), any(), any(), any()) } returns SkillResult.Success("✓ Saved.")
        modelWrites(saveCall)
        assertEquals("✓ Saved.", chat("Please remember that I'll try a small patch first"))
    }

    @Test
    fun `the next turn starts from a history without the leak`() = runTest(dispatcher) {
        for (leak in listOf(note, call, "$note A small patch is a good start.")) {
            modelWrites(leak, leak, "Right.")
            chat("I'll try a small patch first", "It was a good day")
            val rebuilt = systemPrompts.last().substringAfter("[Previous conversation context]")
            assertTrue("I'll try a small patch first" in rebuilt, rebuilt)
            assertFalse("saveMemory" in rebuilt || "set_alarm" in rebuilt, rebuilt)
        }
    }

    @Test
    fun `a stop inside a note keeps only the words before it`() = runTest(dispatcher) {
        lateinit var vm: ChatViewModel
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("A small patch is a good start. [System: saveMem"))
            vm.cancelGeneration()
            throw kotlinx.coroutines.CancellationException("stopped")
        }
        vm = createViewModel(router(false))
        advanceUntilIdle()
        vm.onInputChanged("I'll try a small patch first")
        vm.sendMessage()
        advanceUntilIdle()
        assertEquals(listOf("A small patch is a good start."), stored)
        assertFalse("ystem" in vm.getConversationAsText().orEmpty(), vm.getConversationAsText())
    }
}
