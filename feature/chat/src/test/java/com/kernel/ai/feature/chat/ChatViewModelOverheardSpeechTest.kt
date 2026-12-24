package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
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
import kotlinx.coroutines.test.TestScope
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
        coEvery { skillExecutor.execute(any(), any()) } coAnswers { realExecutor.execute(firstArg(), secondArg()) }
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

    private fun TestScope.send(text: String, voice: Boolean = false, route: RouteResult? = null): ChatViewModel {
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

    @Test
    fun `a model that wants to act runs nothing, and the reply gives no advice on how to ask`() = runTest(dispatcher) {
        model("I've sent it.") { kernelAIToolSet.runIntent("send_sms", """{"contact":"Mum","message":"who's there"}""") }
        send(said)
        assertEquals(listOf<String?>("toggle_flashlight_off"), ran)
        assertEquals("I haven't done anything else.", shown.last())
        assertTrue(shown.none { "its own message" in it }, "$shown")
    }

    @Test
    fun `when the model has nothing to say, the user is not asked to repeat anything`() = runTest(dispatcher) {
        model("")
        send(said, voice = true)
        assertEquals("I haven't done anything else.", shown.last())
        assertEquals(listOf("The torch is off. I haven't done anything else."), spoken)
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

    @Test
    fun `a taken-back command runs nothing`() = runTest(dispatcher) {
        model(answer)
        send("Turn off the torch. No, don't.")
        assertEquals(emptyList<String?>(), ran)
        assertEquals(emptyList<String>(), prompts)
    }
}
