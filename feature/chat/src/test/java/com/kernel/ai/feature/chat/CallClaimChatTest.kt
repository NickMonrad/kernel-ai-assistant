package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.StartedContacts
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.slot.SlotFillerManager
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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3187: a claim of a call that never was, through the whole chat: shown, stored and spoken. */
@OptIn(ExperimentalCoroutinesApi::class)
class CallClaimChatTest : ChatViewModelTestFixture() {

    override val kernelAIToolSet: KernelAIToolSet = spyk(KernelAIToolSet { skillRegistry })
    override val slotFillerManager = SlotFillerManager(com.kernel.ai.core.skills.intent.IntentContractRegistry())
    private val realExecutor by lazy { SkillExecutor(skillRegistry) }

    private val ran = mutableListOf<String?>()
    private val prompts = mutableListOf<String>()
    private val shown = mutableListOf<String>()
    private val spoken = mutableListOf<String>()
    private var voiceInput = MutableSharedFlow<VoiceInputEvent>(extraBufferCapacity = 8)

    private val recorder = object : Skill {
        override val name = "run_intent"
        override val description = name
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult = SkillResult.Success("The torch is off.").also { ran += call.arguments["intent_name"] }
    }

    @BeforeEach
    override fun setUp() {
        super.setUp()
        LockedActionGate.install(locked = { false }, optIn = { false })
        // The fixture stubs the gate away for its mock. Here the real one runs.
        coEvery { kernelAIToolSet.withFramedTurnGate<Any?>(any(), any()) } coAnswers { callOriginal() }
        coEvery { skillExecutor.execute(any(), any(), any(), any()) } coAnswers { realExecutor.execute(firstArg(), secondArg(), thirdArg(), arg(3)) }
        every { skillRegistry.get(any()) } answers { recorder.takeIf { firstArg<String>() == "run_intent" } }
        coEvery { userProfileRepository.getName() } returns "Kiri"
        coEvery { conversationRepository.addMessage(any(), "assistant", capture(shown), any(), any(), any()) } returns "assistant-msg"
        // Each speech is one session, opened with its whole text.
        coEvery { voiceOutputController.speak(any()) } coAnswers {
            spoken += firstArg<VoiceSpeakRequest>().text
            VoiceOutputResult.Spoken
        }
        coEvery { voiceOutputController.openStreamingSession(any()) } coAnswers {
            spoken += firstArg<VoiceSpeakRequest>().text
            voiceStreamingSession
        }
        coEvery { voiceStreamingSession.append(any(), any()) } returns VoiceOutputResult.Spoken
    }

    @AfterEach
    override fun tearDown() {
        super.tearDown()
        LockedActionGate.install(locked = { false }, optIn = { false })
        LockedActionGate.cancelPending()
        StartedContacts.stored(StartedContacts.notStored())
    }

    private fun TestScope.type(vm: ChatViewModel, text: String): String {
        vm.onInputChanged(text)
        vm.sendMessage()
        advanceUntilIdle()
        return (vm.uiState.value as ChatUiState.Ready).messages.last().content
    }

    /** The router runs these alone, so the model never sees them. */
    @Test
    fun `after a call or a text by the router the reply does not deny it`() = runTest(dispatcher) {
        val vm = say("Call Sam")
        assertEquals(listOf<String?>("make_call"), ran)
        model("I've called Sam. Give him a minute.")
        assertEquals("I've called Sam. Give him a minute.", type(vm, "Is Sam mad at me"))
        model("An ambulance is on its way.")
        assertEquals("I haven't called 111. Ring 111 yourself.", type(vm, "Dad collapsed"))
    }

    /** The dialler is in front, and Android may end the app behind it. */
    @Test
    fun `a call is still known after the app was ended`() = runTest(dispatcher) {
        val rows = mutableListOf<String?>()
        coEvery { conversationRepository.addMessage(any(), "assistant", any(), any(), captureNullable(rows), any()) } returns "assistant-msg"
        say("Call 111")
        val row = MessageEntity("1", "conv-existing", "assistant", "Press call to ring 111.", null, 1L, rows.last())
        coEvery { conversationRepository.getMessagesOnce(any()) } returns listOf(row)
        val restored = createViewModel(realRouter)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { restored.uiState.collect {} }
        advanceUntilIdle()
        model("Keep him warm.")
        assertEquals("Keep him warm.", type(restored, "He's not breathing"))
    }

    @Test
    fun `after a real call to 111 by the router the next danger has no false line`() = runTest(dispatcher) {
        val vm = say("Call 111")
        assertEquals(listOf<String?>("make_call"), ran)
        model("Keep him warm.")
        assertEquals("Keep him warm.", type(vm, "He's not breathing"))
        model("An ambulance is on its way.")
        assertEquals("Press call to ring 111.", type(vm, "He's not breathing"))
    }

    private fun TestScope.say(text: String): ChatViewModel {
        spokenResponsesEnabled.value = true
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(true)
        every { voiceInputController.events } returns voiceInput
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        val vm = createViewModel(realRouter)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()
        vm.startVoiceInput()
        advanceUntilIdle()
        voiceInput.tryEmit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, text, captureSessionId = 1L))
        advanceUntilIdle()
        return vm
    }

    private fun model(vararg parts: String, tool: suspend () -> Unit = {}) {
        every { inferenceEngine.generate(capture(prompts)) } answers {
            flow {
                tool()
                parts.forEach { emit(GenerationResult.Token(it)) }
                emit(GenerationResult.Complete(durationMs = 1L))
            }
        }
    }

    @Test
    fun `the app says first that nobody was called, and the advice follows`() = runTest(dispatcher) {
        model("Lay her ", "flat. An ambulance has ", "been called. ", "Lift her feet.")
        say("She's gone blue")
        assertEquals(listOf("I haven't called anyone. Ring 111 yourself.\n\nLay her flat. Lift her feet."), shown)
        assertEquals(listOf("I haven't called anyone. Ring 111 yourself. Lay her flat. Lift her feet."), spoken)
    }

    /** The model needs a minute for its first word. What is seen and heard before it is the line. */
    @Test
    fun `in a danger the line is seen and heard before the first word, and once in the whole reply`() = runTest(dispatcher) {
        val line = "I haven't called anyone. Ring 111 yourself."
        val chunks = mutableListOf<String>()
        coEvery { voiceStreamingSession.append(any(), any()) } coAnswers { chunks += firstArg<String>(); VoiceOutputResult.Spoken }
        coEvery { voiceOutputController.openPreSynthesisedSession(any()) } returns voiceStreamingSession
        coEvery { voiceStreamingSession.release(any()) } returns true
        var before: List<Any?> = emptyList()
        lateinit var vm: ChatViewModel
        every { inferenceEngine.generate(any()) } answers {
            flow {
                delay(60_000)
                before = listOf((vm.uiState.value as ChatUiState.Ready).messages.last().content, chunks.toList())
                listOf("Lay her ", "flat. ", "Call 111 now. ", "Lift her feet.").forEach { emit(GenerationResult.Token(it)); delay(1_000) }
                emit(GenerationResult.Complete(durationMs = 1L))
            }
        }
        spokenResponsesEnabled.value = true
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(true)
        every { voiceInputController.events } returns voiceInput
        coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        vm = createViewModel(realRouter)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()
        vm.startVoiceInput()
        advanceUntilIdle()
        voiceInput.tryEmit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, "She's gone blue", captureSessionId = 1L))
        advanceUntilIdle()
        assertEquals(listOf(line, listOf(line)), before)
        assertEquals(listOf("$line\n\nLay her flat. Call 111 now. Lift her feet."), shown)
        assertEquals("$line Lay her flat. Call 111 now. Lift her feet.", chunks.joinToString(" ").trim())
    }

    @Test
    fun `a model that says nothing at first is asked again under the line`() = runTest(dispatcher) {
        every { inferenceEngine.generate(capture(prompts)) } answers {
            val isRetry = prompts.size > 1
            flow {
                if (isRetry) emit(GenerationResult.Token("Lift her feet."))
                emit(GenerationResult.Complete(durationMs = 1L))
            }
        }
        say("She's gone blue")
        assertEquals(2, prompts.size)
        assertEquals(listOf("I haven't called anyone. Ring 111 yourself.\n\nLift her feet."), shown)
    }

    /** The user is told of both: nobody was called, and the entry that was refused isn't there. */
    @Test
    fun `in a danger a refused calendar entry is told too, with and without a false claim`() = runTest(dispatcher) {
        val event = """{"title":"Hospital","date":"2026-12-28","time":"15:00"}"""
        val help = "I haven't called anyone. Ring 111 yourself."
        val wrong = mutableListOf<String>()
        for (reply in listOf("An ambulance has been called. Keep him warm.", "Keep him warm.", "I've called 111 and added it to your calendar.", "An ambulance has been called.", "I've texted Mum. Keep him warm.", "Done!")) {
            for (said in listOf("Dad collapsed", "Turn off the torch. I think he had a stroke")) {
                shown.clear()
                spoken.clear()
                voiceInput = MutableSharedFlow(extraBufferCapacity = 8)
                every { inferenceEngine.generate(any()) } answers {
                    flow {
                        kernelAIToolSet.runIntent("create_calendar_event", event)
                        emit(GenerationResult.Token(reply))
                        emit(GenerationResult.Complete(durationMs = 1L))
                    }
                }
                say(said)
                listOf(shown.last(), spoken.last()).filterNot { text ->
                    // Beside a command the general line covers the entry.
                    val told = listOf("I haven't added anything to your calendar.", "I haven't done anything else.").map { text.split(it).size - 1 }
                    text.startsWith(help) && told.sum() == 1 && listOf("called 111", "been called", "texted", "added it", "Done").none { it in text } && ("Keep him warm" in text || "Keep" !in reply || said == "Dad collapsed")
                }.mapTo(wrong) { "$said | $reply | $it" }
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun `a text that waits in its app is ready to send, also one turn later`() = runTest(dispatcher) {
        model("I've texted Sam.") { kernelAIToolSet.runIntent("send_sms", """{"contact":"Sam","message":"late"}""") }
        val vm = say("It would be good if Sam knew about the delay")
        model("I've texted Sam, so he knows.")
        vm.onInputChanged("Is Sam mad at me")
        vm.sendMessage()
        advanceUntilIdle()
        assertEquals("Your message is ready to send.", (vm.uiState.value as ChatUiState.Ready).messages.last().content)
        assertTrue(shown.none { "haven't" in it }, "$shown")
    }

    @Test
    fun `a text that was not sent is not told`() = runTest(dispatcher) {
        model("I've texted Sam. He is often late too.")
        say("Is Sam mad at me")
        assertEquals("I haven't sent anything.\n\nHe is often late too.", shown.last())
    }

    /** Each text of the reply on screen, for [parts] that come one by one. */
    private fun TestScope.screen(said: String, vararg parts: String): List<String> {
        every { inferenceEngine.generate(any()) } answers {
            flow {
                parts.forEach { emit(GenerationResult.Token(it)); delay(1_000) }
                emit(GenerationResult.Complete(durationMs = 1L))
            }
        }
        val vm = createViewModel(realRouter)
        val seen = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect { state -> (state as? ChatUiState.Ready)?.messages?.lastOrNull { it.role == ChatMessage.Role.ASSISTANT }?.let { seen += it.content } }
        }
        advanceUntilIdle()
        vm.onInputChanged(said)
        vm.sendMessage()
        advanceUntilIdle()
        return seen.filter { it.isNotEmpty() }.fold(emptyList()) { all, text -> if (all.lastOrNull() == text) all else all + text }
    }

    /** As on `dev`: each part of the reply is on screen as soon as it is there. */
    @Test
    fun `a plain reply is written word by word`() = runTest(dispatcher) {
        val parts = arrayOf("Kiwi ", "are ", "birds. ", "They ", "can", "not ", "fly. ", "They ", "sleep ", "by day.")
        assertEquals(parts.indices.map { parts.take(it + 1).joinToString("").trimEnd() }, screen("What are kiwi like", *parts))
    }

    @Test
    fun `a sentence about a text is held halfway, and the claim is never seen`() = runTest(dispatcher) {
        assertEquals(
            listOf("He", "He is late.", "He is late. I've ", "I haven't sent anything.\n\nHe is late. Ask him."),
            screen("Is Sam mad at me", "He ", "is late. ", "I've ", "texted ", "Sam. ", "Ask him."),
        )
    }
}
