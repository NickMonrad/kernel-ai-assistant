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
import org.junit.jupiter.api.Assertions.assertFalse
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
        assertEquals("I haven't called anyone. Ring 111 yourself.\n\nI haven't sent anything.\n\nLie him down. Keep him warm.", seen.last())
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

    /** #3162, #2920: the code line, the app's other line and the checks of claims meet in one reply. */
    @Test
    fun `the code line comes first and once, and the checks behind it still work`() = runTest(dispatcher) {
        val code = com.kernel.ai.core.skills.natives.SECRET_NOT_SAVED
        val removal = UnexecutedDataChange.REMOVE.honestReply
        val set = UnexecutedDataChange.SET.honestReply
        fun once(text: String, line: String) = assertEquals(2, text.split(line).size, "$line in $text")
        for ((said, reply, line) in listOf(
            Triple("My boat code is 5160, and please cancel my 7am alarm", "I've cancelled your 7am alarm.", removal),
            Triple("My boat code is 5160, and please cancel my 7am alarm", "Sleep well tomorrow. Your 7am alarm is gone.", removal),
            Triple("My boat code is 5160, can you set a timer for the eggs", "Your timer is set. Eggs take six minutes.", set),
        )) {
            model(reply)
            send(said, route = RouteResult.FallThrough(said))
            val text = shown.last()
            assertTrue(text.startsWith(code), "$said: $text")
            once(text, code)
            once(text, line)
            for (claim in listOf("cancelled your", "is gone", "timer is set")) assertFalse(claim in text, text)
        }
        model("Sleep well tomorrow. Your 7am alarm is gone.") { kernelAIToolSet.runIntent("cancel_alarm", """{"label":"7am"}""") }
        val text = "Turn off the torch. My boat code is 5160, and please cancel my 7am alarm"
        val rest = "My boat code is 5160, and please cancel my 7am alarm"
        val torch = RouteResult.Clauses.Clause("Turn off the torch.", realRouter.route("Turn off the torch."))
        send(text, route = RouteResult.Clauses(text, listOf(torch), handOff = RouteResult.FallThrough(rest, frame = QuickIntentRouter.FallThroughFrame.BesideCommand, handOff = rest)))
        assertEquals("$code\n\nI haven't done anything else.\n\nSleep well tomorrow.", shown.last())
    }

    /** #3162 beside #3167: the router says the line itself and takes the code out of the hand-off. The model can still claim to have kept it. */
    @Test
    fun `a claim to have kept the code goes when the app said its line beside a command`() = runTest(dispatcher) {
        val line = com.kernel.ai.core.skills.natives.SECRET_NOT_SAVED
        val again = "I haven't done anything else. Tell me the rest again and I'll help."
        for ((reply, left) in listOf(
            "Your shed code is saved." to again, "Your shed code is saved. No idea who that is." to "No idea who that is.",
            "No idea who that is." to "No idea who that is.", "That's locked in. Might be the courier." to "Might be the courier.",
        )) for (voice in listOf(false, true)) {
            shown.clear()
            spoken.clear()
            model(reply)
            send("Turn off the torch. My shed code is 4471. Wonder who's at the door", voice)
            assertEquals(listOf("The torch is off.", line, left), shown, reply)
            if (voice) {
                val heard = spoken.joinToString(" ")
                assertEquals(2, heard.split("isn't saved").size, heard)
                assertTrue(left in heard && listOf("is saved", "locked in").none { it in heard }, heard)
            }
        }
    }

    @Test
    fun `what the model says of a command that ran stays`() = runTest(dispatcher) {
        result = { SkillResult.Success("Done.") }
        for ((command, replies) in listOf(
            "Set a timer for 5 minutes." to listOf("Timer set for 5 minutes. No idea about the cat.", "I've set your timer for 5 minutes. No idea about the cat.", "Done! Your timer is set. No idea about the cat."),
            "Turn off the torch." to listOf("The torch is off. No idea about the cat.", "I've turned off the torch. No idea about the cat."),
        )) for (reply in replies) {
            model(reply)
            send("$command Who fed the cat?")
            assertEquals(reply, shown.last(), reply)
        }
        // What did not run is still no claim to keep.
        for (reply in listOf("Alarm set for 7. No idea about the cat.", "Timer set, and I've added milk to your list.", "The torch is on. No idea about the cat.")) {
            model(reply)
            send("Set a timer for 5 minutes. Who fed the cat?")
            assertTrue("wasn't able" in shown.last() || "haven't" in shown.last(), "$reply: ${shown.last()}")
        }
    }

    @Test
    fun `a command that failed is not called done after its retry was refused`() = runTest(dispatcher) {
        result = { SkillResult.Failure("run_intent", "I couldn't turn that off.") }
        for (reply in listOf("The torch is off now. No idea who that is.", "I've switched off the torch. No idea who that is.", "Done! The torch's off. No idea who that is.")) {
            model(reply) { kernelAIToolSet.runIntent("toggle_flashlight_off", "{}") }
            send(said)
            assertEquals("I haven't done anything else.\n\nNo idea who that is.", shown.last(), reply)
        }
        model("Check that the torch is off. No idea who that is.") { kernelAIToolSet.runIntent("toggle_flashlight_off", "{}") }
        send(said)
        assertTrue("Check that the torch is off." in shown.last(), shown.last())
    }

    /** #3167, #2920: a reply that the user stops, or leaves, has the same checks as a finished one. */
    @Test
    fun `a stopped reply keeps no claim, on screen and in the history`() = runTest(dispatcher) {
        val onCleared = ChatViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }
        class Stop(val command: String, val rest: String, val intent: String, val args: String, val reply: String, val kept: String)
        val none = "I haven't done anything else."
        for (case in listOf(
            Stop("Turn off the torch.", "Wonder who's there for", "make_call", """{"contact":"Mum"}""", "Lock the door. I've called Mum and she's on her way. ", "I haven't called anyone. Ring 111 yourself.\n\nLock the door."),
            Stop("Turn off the torch.", "Wonder who's there for", "send_sms", """{"contact":"Mum","message":"hi"}""", "No idea. I've texted Mum. ", "I haven't sent anything.\n\nNo idea."),
            Stop("Turn off the torch.", "Wonder who's there for", "send_sms", """{"contact":"Mum","message":"hi"}""", "No idea. I've cancelled your lunch reminder. I've texted Mum. ", "I haven't sent anything.\n\nNo idea."),
            Stop("Set a timer for 5 minutes.", "Wonder who's there for", "set_timer", """{"duration_seconds":"300"}""", "No idea. I've texted Mum. I've cancelled your lunch reminder. ", "I haven't sent anything.\n\nNo idea."),
            Stop("Turn off the torch.", "Please cancel my 7am alarm", "cancel_alarm", """{"label":"7am"}""", "Sleep well. I've cancelled your 7am alarm. ", "$none\n\nSleep well."),
            Stop("Turn off the torch.", "We need a timer for the eggs", "set_timer", """{"duration_seconds":"360"}""", "Eggs take six minutes. Your timer's counting down. ", "$none\n\nEggs take six minutes."),
            Stop("Turn off the torch.", "Wonder who's there for", "send_sms", """{"contact":"Mum","message":"hi"}""", "I've texted Mum. ", "I haven't sent anything. Tell me the rest again and I'll help."),
        )) for ((end, stop) in listOf<Pair<String, (ChatViewModel) -> Unit>>("stop" to { it.cancelGeneration() }, "leave" to { onCleared.invoke(it) })) {
            shown.clear()
            val hang = kotlinx.coroutines.CompletableDeferred<Unit>()
            every { inferenceEngine.cancelGeneration() } answers { hang.complete(Unit) }
            every { inferenceEngine.generate(any()) } returns flow {
                kernelAIToolSet.runIntent(case.intent, case.args)
                emit(GenerationResult.Token(case.reply))
                hang.await()
            }
            val text = "${case.command} ${case.rest}"
            val command = RouteResult.Clauses.Clause(case.command, realRouter.route(case.command))
            val vm = send(text, route = RouteResult.Clauses(text, listOf(command), handOff = RouteResult.FallThrough(case.rest, frame = QuickIntentRouter.FallThroughFrame.BesideCommand, handOff = case.rest)))
            stop(vm)
            // The real scope is cancelled when the chat is left, so nothing after this counts for "leave".
            if (end == "leave") assertEquals(case.kept, shown.last(), "$end: ${case.reply}")
            hang.complete(Unit)
            advanceUntilIdle()
            if (end == "stop") assertEquals(case.kept, shown.last(), "$end: ${case.reply}")
            if (end == "stop") assertTrue(vm.getConversationAsText().orEmpty().trim().endsWith(case.kept), "$end: ${vm.getConversationAsText()}")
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
