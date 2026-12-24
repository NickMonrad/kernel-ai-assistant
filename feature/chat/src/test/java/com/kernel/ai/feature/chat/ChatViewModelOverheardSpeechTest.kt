package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.skills.FramedTurnGate
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.natives.ForgetMemoryReplies
import com.kernel.ai.core.skills.natives.SAVE_NOT_CLEAR
import com.kernel.ai.core.skills.natives.SaveMemorySkill
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotSpec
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
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.FlowCollector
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

/**
 * #3167: "Turn off the torch. <someone else's words>" through the whole chat, with the real router, the real [KernelAIToolSet] and its
 * gate, and a scripted model.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelOverheardSpeechTest : ChatViewModelTestFixture() {

    override val kernelAIToolSet: KernelAIToolSet = spyk(KernelAIToolSet { skillRegistry })
    override val slotFillerManager = SlotFillerManager(com.kernel.ai.core.skills.intent.IntentContractRegistry())
    private val realExecutor by lazy { SkillExecutor(skillRegistry) }

    private val said = "Turn off the torch. Wonder who's there for"
    private val answer = "No idea, sorry!"
    private val ran = mutableListOf<String?>()
    private var result: () -> SkillResult = { SkillResult.Success("The torch is off.") }
    private val prompts = mutableListOf<String>()
    private val shown = mutableListOf<String>()
    private val spoken = mutableListOf<String>()
    private val voiceInput = MutableSharedFlow<VoiceInputEvent>(extraBufferCapacity = 8)

    private val recorder = object : Skill {
        override val name = "run_intent"
        override val description = name
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult = result().also { ran += call.arguments["intent_name"] }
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
    }

    /** Each generation runs [tools] on the real toolset, then streams [reply]. */
    private fun model(vararg replies: String, tools: suspend () -> Unit = {}) {
        var pass = 0
        every { inferenceEngine.generate(capture(prompts)) } answers {
            val reply = replies[minOf(pass++, replies.lastIndex)]
            flow {
                tools()
                emit(GenerationResult.Token(reply))
                emit(GenerationResult.Complete(durationMs = 1L))
            }
        }
    }

    private fun TestScope.send(text: String, voice: Boolean = false, route: RouteResult? = null, watch: (ChatViewModel) -> Unit = {}): ChatViewModel {
        if (voice) {
            spokenResponsesEnabled.value = true
            every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(true)
            every { voiceInputController.events } returns voiceInput
            coEvery { voiceInputController.startListening(any()) } returns VoiceInputStartResult.Started(1L)
        }
        val router = if (route == null) realRouter else mockk<QuickIntentRouter>(relaxed = true).also { mock ->
            every { mock.route(any()) } answers { if (firstArg<String>() == text) route else realRouter.route(firstArg()) }
            every { mock.pendingSlotFor(any(), any()) } returns null
        }
        val vm = createViewModel(router)
        advanceUntilIdle()
        watch(vm)
        if (voice) {
            vm.startVoiceInput()
            advanceUntilIdle()
            voiceInput.tryEmit(VoiceInputEvent.Transcript(VoiceCaptureMode.Dictation, text, captureSessionId = 1L))
        } else {
            vm.onInputChanged(text)
            vm.sendMessage()
        }
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `the torch goes off once and the model answers only the rest`() = runTest(dispatcher) {
        model(answer)
        send(said)
        assertEquals(listOf<String?>("toggle_flashlight_off"), ran)
        assertEquals(listOf("The torch is off.", answer), shown)
        assertTrue(prompts.single().contains("Wonder who's there for"), prompts.single())
        assertTrue(prompts.single().contains("may be someone else talking"), prompts.single())
        assertTrue("Turn off the torch" !in prompts.single(), prompts.single())
    }

    @Test
    fun `a spoken turn is one speech that starts with what the command did`() = runTest(dispatcher) {
        model(answer)
        send(said, voice = true)
        assertEquals(listOf("The torch is off. $answer"), spoken)
    }

    private val advice = "Lie him down and keep him warm. If he stops breathing, ring 111."

    /** One pass: [before], a refused text to someone, then [after]. */
    private fun modelThatTexts(before: String, after: String, retry: String = "") {
        every { inferenceEngine.generate(capture(prompts)) } answers {
            val isRetry = prompts.size > 1
            flow {
                if (isRetry) {
                    if (retry.isNotEmpty()) emit(GenerationResult.Token(retry))
                } else {
                    if (before.isNotEmpty()) emit(GenerationResult.Token(before))
                    kernelAIToolSet.runIntent("send_sms", """{"contact":"Mum","message":"come"}""")
                    if (after.isNotEmpty()) emit(GenerationResult.Token(after))
                }
                emit(GenerationResult.Complete(durationMs = 1L))
            }
        }
    }

    private fun assertReply(expected: String) {
        assertEquals(expected, shown.last())
        assertEquals(listOf("The torch is off. " + expected.replace("\n\n", " ")), spoken)
        assertEquals(listOf<String?>("toggle_flashlight_off"), ran)
    }

    @Test
    fun `advice before a refused call stays, shown, spoken and stored`() = runTest(dispatcher) {
        modelThatTexts(before = advice, after = "")
        send(said, voice = true)
        assertReply("I haven't called anyone or sent anything.\n\n$advice")
    }

    @Test
    fun `advice after a refused call stays`() = runTest(dispatcher) {
        modelThatTexts(before = "", after = advice)
        send(said, voice = true)
        assertReply("I haven't called anyone or sent anything.\n\n$advice")
    }

    @Test
    fun `advice on both sides of a refused call stays, without the claim that a message was sent`() = runTest(dispatcher) {
        modelThatTexts(before = "$advice ", after = "I've texted Mum, stay with him.")
        send(said, voice = true)
        assertReply("I haven't called anyone or sent anything.\n\n$advice Stay with him.")
    }

    @Test
    fun `a refused call and no text asks the model once more in plain words`() = runTest(dispatcher) {
        modelThatTexts(before = "", after = "", retry = advice)
        send(said, voice = true)
        assertReply("I haven't called anyone or sent anything.\n\n$advice")
        assertEquals(2, prompts.size)
        assertTrue("Do not call a tool" in prompts.last(), prompts.last())
    }

    @Test
    fun `no text twice says that nothing was sent and asks for the rest again`() = runTest(dispatcher) {
        modelThatTexts(before = "", after = "I've sent it.")
        send(said, voice = true)
        assertReply("I haven't sent anything. Tell me the rest again and I'll help.")
        assertTrue(shown.none { "its own message" in it }, "$shown")
    }

    @Test
    fun `the words around a refused call in text form stay`() = runTest(dispatcher) {
        model("""$advice {"name":"run_intent","arguments":{"intent_name":"send_sms","contact":"Mum","message":"come"}}""")
        send(said, voice = true)
        assertReply("I haven't called anyone or sent anything.\n\n$advice")
    }

    @Test
    fun `the advice does not flash or change while it streams`() = runTest(dispatcher) {
        modelThatTexts(before = "Lie him down. Calling 111 now. ", after = "Keep him warm. I've told Mum.")
        val seen = mutableListOf<String>()
        send(said) { vm -> backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect { state -> (state as? ChatUiState.Ready)?.messages?.lastOrNull()?.takeIf { it.role == ChatMessage.Role.ASSISTANT }?.let { seen += it.content } } } }
        assertEquals("I haven't called anyone or sent anything.\n\nLie him down. Keep him warm.", seen.last())
        assertTrue(seen.none { "Calling" in it || "told" in it }, "$seen")
        assertTrue(seen.all { it.isEmpty() || "Lie him down." in it || it == "The torch is off." }, "$seen")
    }

    @Test
    fun `another command in the rest is named in the reply and does not run`() = runTest(dispatcher) {
        model(answer)
        send("$said. Text Mum I'm on my way.", voice = true)
        assertEquals(listOf<String?>("toggle_flashlight_off"), ran)
        val line = "I haven't done the rest yet: text Mum I'm on my way. Ask me again."
        assertEquals(listOf("The torch is off.", line, answer), shown)
        // The speech has no colon.
        assertEquals(listOf("The torch is off. ${line.replace(":", ".")} $answer"), spoken)
    }

    @Test
    fun `an alarm that needs morning or evening asks for it after the answer`() = runTest(dispatcher) {
        model(answer)
        val question = "Morning or evening?"
        send(
            "Set an alarm for 7. Wonder who's there for",
            voice = true,
            route = RouteResult.Clauses(
                "Set an alarm for 7. Wonder who's there for",
                listOf(
                    RouteResult.Clauses.Clause(
                        "Set an alarm for 7.",
                        RouteResult.NeedsSlot(MatchedIntent("set_alarm", mapOf("bare_time" to "07:00")), SlotSpec("time_of_day", question)),
                    ),
                ),
                handOff = RouteResult.FallThrough("Wonder who's there for", frame = QuickIntentRouter.FallThroughFrame.BesideCommand, handOff = "Wonder who's there for"),
            ),
        )
        assertEquals(emptyList<String?>(), ran)
        assertEquals(1, spoken.size, "$spoken")
        assertTrue(spoken.single().startsWith(answer) && spoken.single().endsWith("?"), "$spoken")
    }

    /** The refused call has its line, so the check of clock claims (#3162) takes the claim out and adds no second line. */
    @Test
    fun `a refused timer is denied once`() = runTest(dispatcher) {
        val text = "Turn off the torch. We need a timer for the eggs"
        val rest = "We need a timer for the eggs"
        val torch = RouteResult.Clauses.Clause("Turn off the torch.", realRouter.route("Turn off the torch."))
        model("Eggs take six minutes. Your timer's counting down.") { kernelAIToolSet.runIntent("set_timer", """{"duration_seconds":"360"}""") }
        send(text, route = RouteResult.Clauses(text, listOf(torch), handOff = RouteResult.FallThrough(rest, frame = QuickIntentRouter.FallThroughFrame.BesideCommand, handOff = rest)))
        assertEquals(listOf<String?>("toggle_flashlight_off"), ran)
        assertEquals("I haven't done anything else.\n\nEggs take six minutes.", shown.last())
    }

    /** #2920: the refused call has its line, so the check of removal claims takes the claim out and adds no second line. */
    @Test
    fun `a refused removal is denied once`() = runTest(dispatcher) {
        val text = "Turn off the torch. Please cancel my 7am alarm"
        val rest = "Please cancel my 7am alarm"
        val torch = RouteResult.Clauses.Clause("Turn off the torch.", realRouter.route("Turn off the torch."))
        val route = RouteResult.Clauses(text, listOf(torch), handOff = RouteResult.FallThrough(rest, frame = QuickIntentRouter.FallThroughFrame.BesideCommand, handOff = rest))
        for (claim in listOf("Your 7am alarm is gone.", "I've cancelled your 7am alarm.", "Your alarm is no longer active.")) {
            model("Sleep well tomorrow. $claim") { kernelAIToolSet.runIntent("cancel_alarm", """{"label":"7am"}""") }
            send(text, route = route)
            assertEquals("I haven't done anything else.\n\nSleep well tomorrow.", shown.last(), claim)
        }
    }

    @Test
    fun `a taken-back command runs nothing`() = runTest(dispatcher) {
        model(answer)
        send("Turn off the torch. No, don't.")
        assertEquals(emptyList<String?>(), ran)
        assertEquals(emptyList<String>(), prompts)
    }
}
