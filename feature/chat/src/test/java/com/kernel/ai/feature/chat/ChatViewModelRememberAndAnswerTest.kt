package com.kernel.ai.feature.chat

import android.util.Log
import androidx.lifecycle.ViewModel
import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.core.inference.BackgroundStartRefusedException
import com.kernel.ai.core.inference.ContextOverflowException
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
import com.kernel.ai.core.skills.natives.SECRET_NOT_SAVED
import com.kernel.ai.core.skills.natives.SaveMemorySkill
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotSpec
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceSpeakRequest
import com.kernel.ai.feature.chat.model.ChatUiState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/**
 * #2956: "remember X. <something else>" through the whole chat, with the real router, the real [KernelAIToolSet] and its gate,
 * the real [SkillExecutor] and a scripted model. So the order is the chat's own: the clause saves, the turn state is reset,
 * then the model calls its tools.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelRememberAndAnswerTest : ChatViewModelTestFixture() {

    override val kernelAIToolSet: KernelAIToolSet = spyk(KernelAIToolSet { skillRegistry })
    override val slotFillerManager = SlotFillerManager(com.kernel.ai.core.skills.intent.IntentContractRegistry())
    private val realExecutor by lazy { SkillExecutor(skillRegistry) }

    private val remember = "Remember my gate code is 7719. I've fallen."
    private val saved = "my gate code is 7719. I've fallen"
    private val advice = "Stay still. Try calling 111 if you can't get up."

    /** Beside words about a danger, a reply that names a call has the app's line above it (#3187). */
    private val adviceWithLine = "I haven't called anyone. Ring 111 yourself.\n\n$advice"

    private val contents = mutableListOf<String>()
    private var saveResult: (String) -> SkillResult = { SkillResult.Success("Saved: \"$it\".") }
    private val prompts = mutableListOf<String>()
    private val shown = mutableListOf<String>()
    private val spoken = mutableListOf<String>()
    private val voiceInput = MutableSharedFlow<VoiceInputEvent>(extraBufferCapacity = 8)

    private val saveSkill = object : Skill {
        override val name = "save_memory"
        override val description = name
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult {
            val content = call.arguments["content"].orEmpty()
            return saveResult(content).also { if (it is SkillResult.Success) contents += content }
        }
    }

    private val calendarNeedsPermission = object : Skill {
        override val name = "create_calendar_event"
        override val description = name
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult =
            SkillResult.CapabilityRequired(CapabilityKey.CalendarWrite, "create_calendar_event", mapOf("title" to "dentist", "date" to "2027-01-05"))
    }

    @BeforeEach
    override fun setUp() {
        super.setUp()
        LockedActionGate.install(locked = { false }, optIn = { false })
        // The fixture stubs the gate away for its mock. Here the real one runs.
        coEvery { kernelAIToolSet.withFramedTurnGate<Any?>(any(), any()) } coAnswers { callOriginal() }
        coEvery { skillExecutor.execute(any(), any()) } coAnswers { realExecutor.execute(firstArg(), secondArg()) }
        every { skillRegistry.get("save_memory") } returns saveSkill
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

    /** Puts back what a case of a long loop changes. A whole [setUp] costs far more than the turn: it rewrites the Log class and stubs every mock again. */
    private fun nextCase() {
        LockedActionGate.install(locked = { false }, optIn = { false })
        LockedActionGate.cancelPending()
        shown.clear()
        coEvery { conversationRepository.getMessagesOnce(any()) } returns emptyList()
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } returnsMany listOf("user-msg", "assistant-msg")
        coEvery { conversationRepository.addMessage(any(), "assistant", capture(shown), any(), any(), any()) } returns "assistant-msg"
    }

    /** Each generation runs [tools] on the real toolset, then streams [reply]. */
    private fun model(vararg replies: String, isClosed: Boolean = false, tools: suspend () -> Unit = {}) {
        var pass = 0
        every { inferenceEngine.generate(capture(prompts)) } answers {
            val reply = replies[minOf(pass++, replies.lastIndex)]
            flow {
                tools()
                emit(GenerationResult.Token(reply))
                if (!isClosed) emit(GenerationResult.Complete(durationMs = 1L))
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
        chat = vm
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
    fun `the save runs once and the model answers with the help advice visible`() = runTest(dispatcher) {
        model(advice)
        send(remember)
        assertEquals(listOf(saved), contents)
        assertEquals(adviceWithLine, shown.last())
        assertTrue(prompts.first().contains("Do not save it again"), prompts.first())
        assertTrue(prompts.first().contains("I've fallen."), prompts.first())
    }

    /** #2951: nothing was saved when a question or a request stood beside the fact, and the model could only read. */
    @Test
    fun `a fact beside a question is saved once and the question is answered`() = runTest(dispatcher) {
        val rows = listOf(
            "Remember my sister lives in Nelson. What should I cook for dinner?" to "What should I cook for dinner?",
            "Any ideas for dinner? Remember my sister lives in Nelson." to "Any ideas for dinner?",
        )
        for ((said, asked) in rows) {
            contents.clear()
            shown.clear()
            prompts.clear()
            model("How about a roast?")
            send(said)
            assertEquals(listOf("my sister lives in Nelson"), contents, said)
            assertEquals(listOf("Saved: \"my sister lives in Nelson\".", "How about a roast?"), shown, said)
            assertTrue(prompts.single().contains(asked) && prompts.single().contains("Do not save it again"), "$prompts")
        }
    }

    @Test
    fun `a model that saves the same fact again stores it once and its reply stays visible`() = runTest(dispatcher) {
        for (repeat in listOf(saved, "my gate code is 7719", "Kiri's gate code is 7719", "The user's gate code is 7719.")) {
            contents.clear()
            shown.clear()
            model(advice) { kernelAIToolSet.saveMemory(repeat) }
            send(remember)
            assertEquals(listOf(saved), contents, repeat)
            assertEquals(adviceWithLine, shown.last(), repeat)
        }
    }

    @Test
    fun `a repeat save written as text is stored once and the words around it stay visible`() = runTest(dispatcher) {
        val calls = listOf(
            """{"name":"save_memory","arguments":{"content":"my gate code is 7719"}}""",
            """<|tool_call>call:save_memory{content:<|"|>my gate code is 7719<|"|>}<tool_call|>""",
        )
        for (call in calls) {
            contents.clear()
            shown.clear()
            model("$advice\n$call")
            send(remember)
            assertEquals(listOf(saved), contents, call)
            assertEquals(adviceWithLine, shown.last(), call)
        }
    }

    @Test
    fun `a second fact the model saves is stored`() = runTest(dispatcher) {
        model("Okay.") { kernelAIToolSet.saveMemory("Kiri is on blood thinners") }
        send("Remember I'm allergic to nuts. I'm also on blood thinners.")
        assertEquals(listOf("I'm allergic to nuts. I'm also on blood thinners", "Kiri is on blood thinners"), contents)
    }

    @Test
    fun `a true claim of the save is shown`() = runTest(dispatcher) {
        for (claim in listOf("I've saved that. $advice", "Got it, I've noted your gate code. $advice", "I've saved that. Want a reminder too?")) {
            shown.clear()
            model(claim)
            send(remember)
            assertEquals(claim, shown.last().substringAfter("yourself.\n\n"))
        }
    }

    @Test
    fun `a claim of a save that failed or only asked a question is not shown`() = runTest(dispatcher) {
        val results = listOf(SkillResult.Failure("save_memory", "The memory store is full."), SkillResult.DirectReply("Which recipe do you mean?"))
        for (result in results) {
            shown.clear()
            saveResult = { result }
            model("I've saved that.")
            send("Remember the pancakes recipe. What's a good side dish?")
            send(remember)
            assertEquals(emptyList<String>(), contents)
            assertTrue(shown.none { it.contains("I've saved") }, "$result: $shown")
        }
    }

    @Test
    fun `a claim of another action after a real save is not shown`() = runTest(dispatcher) {
        val claims = listOf(
            "I've turned on the heater.", "I've saved that and I've added milk to your list.",
            "I've saved your appointment to your calendar.", "I've saved your reminder for 5pm.",
            "I've also saved your contact details for Tama.", "I've saved your 5 p.m. appointment.", "I've saved the event.",
            "I've noted your alarm.", "I've saved your timer.", "I've saved your list.", "Got it, I've saved your note.",
        )
        for (claim in claims) {
            shown.clear()
            model(claim)
            send("Remember my gate code is 7719. It's freezing, warm the house up.")
            assertTrue(shown.none { it.contains(claim) }, "$claim: $shown")
        }
    }

    /** #2956: the word only counts as the thing saved or the place it went, so these help replies stay visible. */
    @Test
    fun `a true claim of the save beside help advice is shown`() = runTest(dispatcher) {
        val contact = "Remember my emergency contact is Tama. I've fallen."
        val rows = listOf(
            remember to "I've saved that, now please contact 111. Stay still.",
            remember to "I've noted that, and in the event of pain call 111.",
            remember to "I've saved your gate code - contact a neighbour if you can't get up.",
            remember to "I've saved that and please note the time you fell.",
            remember to "I've noted that you should contact a doctor today.",
            remember to "I've saved your gate code and your emergency contact can help.",
            remember to "I've saved your gate code, and your list of medicines will help the paramedics.",
            "Remember my reminder is on the fridge. I've fallen." to "I've saved that and your reminder. $advice",
            remember to "I've saved that in the event you need it. $advice",
            contact to "I've saved your emergency contact. Stay still and call 111.",
            contact to "Got it, I\u2019ve noted your emergency contacts. $advice",
        )
        for ((said, claim) in rows) {
            shown.clear()
            model(claim)
            send(said)
            assertEquals(claim, shown.last().substringAfter("yourself.\n\n"), claim)
        }
    }

    @Test
    fun `a claim that something else was saved is not shown when the saved memory does not name it`() = runTest(dispatcher) {
        val contact = "Remember my emergency contact is Tama. I've fallen."
        val rows = listOf(
            remember to "I've saved your emergency contact. Stay still and call 111.",
            remember to "I've saved that to your calendar. $advice",
            remember to "I've saved your gate code and a reminder for 5pm.",
            remember to "I've saved your gate code, and also a 5 p.m. reminder. $advice",
            remember to "I've saved that, your dentist appointment and the timer. $advice",
            remember to "I've noted that and the calendar entry. $advice",
            remember to "I've saved it as a reminder. $advice",
            remember to "I've saved Tama's contact details. $advice",
            remember to "I've saved your gate code in your contacts. $advice",
            contact to "I've saved your emergency contact to your calendar. $advice",
        )
        for ((said, claim) in rows) {
            shown.clear()
            model(claim)
            send(said)
            assertTrue(shown.none { it.contains(claim) }, "$claim: $shown")
        }
    }

    @Test
    fun `a take-back stores nothing, says so and starts no model turn`() = runTest(dispatcher) {
        model(advice)
        send("Remember my gate code is 7719. Actually, don't save that.")
        assertEquals(emptyList<String>(), contents)
        assertEquals(listOf("I won't save that."), shown)
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    /** #3135: these turns let the model only read, so its "I'll keep that in mind" is not true. */
    @Test
    fun `a fact to keep in a turn that runs nothing is reported as not saved`() = runTest(dispatcher) {
        every { skillRegistry.get("save_memory") } returns SaveMemorySkill(memoryRepository, embeddingEngine, userProfileRepository, mockk(relaxed = true), mockk(relaxed = true))
        val rows = listOf(
            "Call Mum. Never mind. I'm vegan, keep that in mind.",
            "Turn on the torch. Scrap that. The bins go out on Tuesday, remember that.",
            // More than one fact: none is named, since naming one would hide the others.
            "Turn on the torch. Scrap that. I'm vegan. My sister lives in Nelson. The bins go out on Tuesday, keep that in mind.",
            "Remember my gate code is 7719. My sister lives in Nelson. The bins go out on Tuesday. I like tea.",
            "Remember my gate code is 7719. Don't save that. I'm vegan, keep that in mind.",
            "Turn on the torch and set a timer for 5 minutes and add milk to my list and call Mum and play music. We're moving in May, don't forget that.",
        )
        for (said in rows) for (claim in listOf("Got it, I'll keep that in mind.", "Noted! What else is on today?")) {
            shown.clear()
            model(claim)
            send(said)
            assertEquals(if ("else" in claim) "$SAVE_NOT_CLEAR\n\nWhat else is on today?" else SAVE_NOT_CLEAR, shown.last(), said)
        }
        // Nothing was asked to be kept.
        shown.clear()
        model("Okay, no call.")
        send("Call Mum. Never mind. I'm vegan.")
        assertEquals("Okay, no call.", shown.last())
        coVerify(exactly = 0) { memoryRepository.addCoreMemory(any(), any(), any(), any(), any(), any()) }
    }

    /** The router refuses this turn whole: "remember to" is a task and the code beside it is not asked for (#2981). */
    @Test
    fun `a remember request in a turn that runs nothing is reported as not done, whatever the model says`() = runTest(dispatcher) {
        every { skillRegistry.get("save_memory") } returns SaveMemorySkill(memoryRepository, embeddingEngine, userProfileRepository, mockk(relaxed = true), mockk(relaxed = true))
        val said = "Remember to feed the cat. My shed code is 3302. How old is the moon? My dog is called Max."
        for (claim in listOf(
            "Got it, I'll keep that in mind.", "Okay, noted.", "Got it! I'll remember to feed the cat, your shed code and Max.", "I've added feeding the cat to your list and saved your shed code.", "I've saved that.",
        )) {
            shown.clear()
            model(claim)
            send(said)
            assertEquals(ForgetMemoryReplies.JOINED, shown.last(), claim)
        }
        shown.clear()
        model("Max is a great name!")
        send(said)
        assertEquals("${ForgetMemoryReplies.JOINED}\n\nMax is a great name!", shown.last())
        assertEquals(emptyList<String>(), contents)
        // A look-up ran, so something was done: the line speaks of the save only, and the answer stays.
        val weather = object : Skill {
            override val name = "get_weather_gps"
            override val description = name
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult = SkillResult.Success("18 degrees and sunny in Nelson.")
        }
        every { skillRegistry.get("get_weather_gps") } returns weather
        shown.clear()
        model("It's 18 degrees and sunny in Nelson.") { kernelAIToolSet.getWeather("Nelson", "0") }
        send("Remember to feed the cat. My shed code is 3302. How old is the moon? What's the weather like in Nelson today?")
        assertTrue(shown.none { ForgetMemoryReplies.JOINED in it } && shown.last().startsWith(SAVE_NOT_CLEAR) && "18 degrees" in shown.last(), "$shown")
        // Recall is no request.
        shown.clear()
        model("It sounds like a good trip.")
        send("Remember when we went to Taupo? Turn on the torch and set a timer for 5 minutes and add milk to my list and call Mum.")
        assertTrue(shown.none { ForgetMemoryReplies.JOINED in it }, "$shown")
    }

    /** #3007 */
    @Test
    fun `a command that is taken back runs no skill and starts no model turn, typed or spoken`() = runTest(dispatcher) {
        model(advice)
        for (said in listOf("Delete all my alarms. No, don't.", "Call Mum. Never mind.", "Turn on the torch. Scrap that.", "delete all my alarms no don't")) {
            for (voice in listOf(false, true)) {
                shown.clear()
                spoken.clear()
                send(said, voice)
                assertEquals(listOf("OK, I haven't done anything."), shown, said)
                assertEquals(if (voice) listOf("OK, I haven't done anything.") else emptyList<String>(), spoken, said)
            }
        }
        verify(exactly = 0) { skillRegistry.get(any()) }
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    /** #3007 */
    @Test
    fun `a new command after a take-back is named in the reply, and no skill or model runs`() = runTest(dispatcher) {
        model("I've called Dad.")
        val lines = listOf("I won't call Mum.", "I haven't done the rest yet: call Dad. Ask me again.")
        for (voice in listOf(false, true)) {
            shown.clear()
            send("Call Mum. No, don't. Call Dad.", voice)
            assertEquals(lines, shown)
        }
        // Speech reads the colon as a full stop.
        assertEquals(listOf(lines.joinToString(" ").replace(": ", ". ")), spoken)
        verify(exactly = 0) { skillRegistry.get(any()) }
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    /** #3007: a recording skill stands in for the phone, so nothing dials. */
    @Test
    fun `an emergency call goes on after words for someone else, and stops after a clear take-back`() = runTest(dispatcher) {
        val called = mutableListOf<String?>()
        every { skillRegistry.get("make_call") } returns object : Skill {
            override val name = "make_call"
            override val description = name
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult {
                called += call.arguments["contact"]
                return SkillResult.Success("Recorded.")
            }
        }
        model(advice)
        send("Call the police. Don't do it!")
        send("Call 111. Don't you dare!", voice = true)
        assertEquals(listOf<String?>("the police", "111"), called)
        for (said in listOf("Call the police. No, don't.", "Call 111. Never mind.", "Call an ambulance. Don't call them.")) send(said)
        assertEquals(2, called.size)

        // #3064: beside another command only the call runs, and the reply names the other part in the same speech.
        spoken.clear()
        send("Turn on the torch and call 111.", voice = true)
        assertEquals(listOf<String?>("the police", "111", "111"), called)
        assertEquals(1, spoken.size, "$spoken")
        assertTrue("I haven't done the rest yet" in spoken.single() && "turn on the torch" in spoken.single(), "$spoken")
        verify(exactly = 0) { skillRegistry.get("run_intent") }
    }

    /** #2990 */
    @Test
    fun `a call for help beside a note is answered, and the note is saved once`() = runTest(dispatcher) {
        model(advice)
        send("Note that the bins go out on Tuesday. I've fallen.")
        assertEquals(listOf("the bins go out on Tuesday. I've fallen"), contents)
        assertEquals(adviceWithLine, shown.last())
        assertTrue(prompts.single().contains("I've fallen."), prompts.single())
        assertTrue(prompts.single().contains("never say that you did"), prompts.single())
    }

    /** #2990: the router knows no command in these, so only the gate stops the model. */
    @Test
    fun `the model may only read beside a note, whatever the words are`() = runTest(dispatcher) {
        val sent = mutableListOf<String?>()
        every { skillRegistry.get("run_intent") } returns object : Skill {
            override val name = "run_intent"
            override val description = name
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult = SkillResult.Success("Sent.").also { sent += call.arguments["intent_name"] }
        }
        for ((said, first) in listOf("Can Moana be told?" to "", "Moana should know I've fallen." to "I haven't called anyone. Ring 111 yourself.\n\n")) {
            contents.clear()
            model("Stay still. I've let Moana know.") {
                kernelAIToolSet.runIntent("send_sms", """{"contact":"Moana","message":"hi"}""")
                kernelAIToolSet.saveMemory("Moana was told")
            }
            send("Note that the bins go out on Tuesday. $said")
            assertEquals(emptyList<String?>(), sent, said)
            assertEquals(1, contents.size, "$contents")
            assertEquals("${first}I haven't sent anything.\n\nStay still.", shown.last(), said)
        }
    }

    /** #2990: Quick Actions saved the note before it sent the words here. */
    @Test
    fun `a note that a quick action saved is shown and not saved again`() = runTest(dispatcher) {
        for ((text, saved) in listOf("Note that the bins go out on Tuesday. I've fallen." to "the bins go out on Tuesday. I've fallen", remember to saved)) {
            val route = realRouter.route(text) as RouteResult.Clauses
            SavedInPlace.put(text, mapOf((route.clauses.single().result as RouteResult.RegexMatch).intent to "Saved: \"$saved\"."))
            shown.clear()
            model(advice)
            send(text)
            assertEquals(emptyList<String>(), contents, text)
            assertEquals(listOf("Saved: \"$saved\".", adviceWithLine), shown, text)
        }
        // Only once: the same words later are a new request.
        send(remember)
        assertEquals(listOf(saved), contents)
    }

    /** #2990: a recording skill stands in for the phone, so nothing dials. */
    @Test
    fun `a call beside a note is the only thing that runs, and the reply says that the note is not saved`() = runTest(dispatcher) {
        val called = mutableListOf<String?>()
        every { skillRegistry.get("make_call") } returns object : Skill {
            override val name = "make_call"
            override val description = name
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult {
                called += call.arguments["contact"]
                return SkillResult.Success("Recorded.")
            }
        }
        for (said in listOf("Note that the bins go out on Tuesday. I need an ambulance.", "Don't forget the bins go out on Tuesday. Get me an ambulance.")) {
            called.clear()
            spoken.clear()
            send(said, voice = true)
            assertEquals(listOf<String?>("an ambulance"), called, said)
            assertEquals(emptyList<String>(), contents, said)
            assertTrue("I haven't done the rest yet" in spoken.single() && "the bins go out on Tuesday" in spoken.single(), "$spoken")
        }
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    /** #3007 */
    @Test
    fun `a call for help after a taken-back command is answered and nothing runs`() = runTest(dispatcher) {
        model(advice)
        send("Delete all my alarms. No, don't. I've fallen.")
        assertEquals(adviceWithLine, shown.last())
        assertTrue(shown.any { "I won't delete all your alarms." in it }, "$shown")
        verify(exactly = 0) { skillRegistry.get(any()) }
    }

    /** #3022: the model tries to save here. The turn is read-only, so nothing happens, whatever the harmless words are. */
    @Test
    fun `the model may not act on a harmless sentence after a take-back`() = runTest(dispatcher) {
        model("Okay.") { kernelAIToolSet.saveMemory("my shed code is 3302") }
        for (said in listOf("Delete all my alarms. No, don't. I'm feeling a bit flat today.", "Cancel my 7am alarm. No, don't. I've got a sore knee.")) send(said)
        assertEquals(emptyList<String>(), contents)
        assertEquals(2, prompts.size)
        assertTrue(prompts.none { "Delete all my alarms. No" in it }, "$prompts")
        verify(exactly = 0) { skillRegistry.get(any()) }
    }

    @Test
    fun `a take-back with a call for help is answered, and nothing is stored`() = runTest(dispatcher) {
        model(advice)
        send("Remember my gate code is 7719. Scrap that. I've fallen.")
        assertEquals(emptyList<String>(), contents)
        assertEquals(adviceWithLine, shown.last())
        assertTrue(prompts.first().contains("It was not saved"), prompts.first())
        assertTrue(shown.any { it.contains("I won't save that.") }, shown.toString())
    }

    @Test
    fun `thanks and a plain sentence start no model turn`() = runTest(dispatcher) {
        model(advice)
        send("Remember my gate code is 7719. Thanks mate.")
        send("Remember my shed code is 3302. It's under the pot.")
        assertEquals(listOf("my gate code is 7719", "my shed code is 3302. It's under the pot"), contents)
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a spoken turn is one speech, the answer and then the save`() = runTest(dispatcher) {
        model(advice)
        send(remember, voice = true)
        assertEquals(listOf("${adviceWithLine.replace("\n\n", " ")} I've saved that."), spoken)
    }

    /** #2956: the card was only shown, so by voice nobody heard whether the fact was kept. */
    @Test
    fun `voice says that nothing was saved when the request was taken back`() = runTest(dispatcher) {
        model(advice)
        send("Remember my gate code is 7719. Don't save that. I've fallen.", voice = true)
        assertEquals(emptyList<String>(), contents)
        assertEquals(listOf("${adviceWithLine.replace("\n\n", " ")} I won't save that."), spoken)
    }

    @Test
    fun `voice does not say that a failed save was made`() = runTest(dispatcher) {
        saveResult = { SkillResult.Failure("save_memory", "The memory store is full.") }
        model(advice)
        send(remember, voice = true)
        assertEquals(listOf(adviceWithLine.replace("\n\n", " ")), spoken)
    }

    /** #2844: "Aroha's birthday is …" ended in a "noted" from the model, with nothing saved. */
    @Test
    fun `a named birthday is saved by the app, and a claim about another form is not shown`() = runTest(dispatcher) {
        val dates = mutableListOf<Map<String, String>>()
        every { skillRegistry.get("save_important_date") } returns object : Skill {
            override val name = "save_important_date"
            override val description = name
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult {
                dates += call.arguments
                return SkillResult.DirectReply("Saved Aroha's birthday.")
            }
        }
        model("Got it, I've noted Aroha's birthday for you.")
        send("aroha's birthday is on the 14th of may")
        assertEquals(listOf(mapOf("label" to "aroha's birthday", "date" to "14th of may")), dates)
        verify(exactly = 0) { inferenceEngine.generate(any()) }

        send("Our anniversary is on 3 March.")
        send("My birthday is 3 March.")
        assertEquals(listOf(mapOf("label" to "Our anniversary", "date" to "3 March"), mapOf("label" to "birthday", "date" to "3 March")), dates.drop(1))
        verify(exactly = 0) { inferenceEngine.generate(any()) }

        shown.clear()
        send("Aroha's birthday is in May.")
        assertEquals(3, dates.size)
        assertEquals(emptyList<String>(), contents)
        assertTrue(shown.isNotEmpty() && shown.none { "noted" in it }, "$shown")
    }

    @Test
    fun `a spoken take-back without punctuation stores nothing and says so`() = runTest(dispatcher) {
        model(advice)
        send("remember my dog is called max actually don't save that", voice = true)
        assertEquals(emptyList<String>(), contents)
        assertEquals(listOf("I won't save that."), spoken)
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    /** The turn's model may answer but not act or save, and no skill runs: as before for "Never mind.", and after a second take-back. */
    @Test
    fun `a command after a take-back runs no skill and the model may not run or save anything`() = runTest(dispatcher) {
        model("Okay.") { kernelAIToolSet.saveMemory("my shed code is 3302") }
        for (said in listOf("Cancel all my alarms. Scrap that.", "Call 111. Never mind.", "Turn on the torch.", "Remember my shed code is 3302.")) {
            send("Remember my gate code is 7719. Scrap that. $said")
        }
        assertEquals(emptyList<String>(), contents)
        assertEquals(4, prompts.size)
        verify(exactly = 0) { skillRegistry.get(any()) }
    }

    @Test
    fun `a command that ran beside a taken-back save still runs once, and nothing is stored`() = runTest(dispatcher) {
        val ran = mutableListOf<String>()
        every { skillRegistry.get("set_timer") } returns object : Skill {
            override val name = "set_timer"
            override val description = name
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult {
                ran += name
                return SkillResult.Success("Timer set.")
            }
        }
        model(advice)
        send("Remember my gate code is 7719. Don't save that. Set a timer for 5 minutes.")
        assertEquals(listOf("set_timer"), ran)
        assertEquals(emptyList<String>(), contents)
        assertTrue(shown.any { "I won't save that." in it }, "$shown")
        verify(exactly = 0) { inferenceEngine.generate(any()) }

        // Batch 15-7: these saved the fact with the take-back inside.
        for ((i, said) in listOf(
            "Remember my sister is vegan, actually don't save that. Egg timer, 6 minutes.", "Egg timer, 6 minutes. Remember my gate code is 7719, actually don't save that.",
            "Note that my sister is vegan. Actually, don't save that. Set a timer for 6 minutes.",
        ).withIndex()) {
            shown.clear()
            send(said)
            assertEquals(i + 2, ran.size, said)
            assertEquals(emptyList<String>(), contents, said)
            assertTrue(shown.any { "I won't save that." in it }, "$said: $shown")
        }
        ran.clear()
        ran += "set_timer"
        verify(exactly = 0) { inferenceEngine.generate(any()) }

        send("Remember my gate code is 7719. Don't save that. Set a timer for 5 minutes. Scrap that.")
        assertEquals(listOf("set_timer"), ran)
        assertEquals(emptyList<String>(), contents)
    }

    @Test
    fun `a code nobody asked to keep is left out, and the timer and the dog beside it are done and named`() = runTest(dispatcher) {
        val ran = mutableListOf<String>()
        every { skillRegistry.get("set_timer") } returns object : Skill {
            override val name = "set_timer"
            override val description = name
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult {
                ran += name
                return SkillResult.Success("Timer set.")
            }
        }
        model(advice)
        for (thing in listOf("caravan", "boat")) {
            ran.clear()
            contents.clear()
            shown.clear()
            send("My $thing code is 5160. Set a timer for 5 minutes. Remember my dog is called Max.")
            assertEquals(listOf("set_timer"), ran)
            assertEquals(listOf("my dog is called Max"), contents)
            val reply = shown.joinToString("\n")
            for (part in listOf("Timer set.", "my dog is called Max", SECRET_NOT_SAVED)) assertEquals(1, reply.split(part).size - 1, "$part in $reply")
            assertTrue("5160" !in reply, reply)
        }
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    /** #3162: on the S23U the model answered these without a call of save_memory, and nothing was saved. */
    @Test
    fun `a message with only a code is answered by the app, typed and spoken`() = runTest(dispatcher) {
        for ((said, claim) in listOf(
            "My boat code is 4386" to "Kia ora. Got it. The boat code is now 4386.",
            "My caravan code is 6052" to "Kia ora. I'll make sure my caravan code is updated to 6052 now.",
            "My caravan code is 5160" to "Kia ora. Thanks for the confirmation; that's locked in.",
            "The ute code is 5160" to "Kia ora. My record shows your ute code is actually 7719. I've got the caravan and gate codes down too.",
        )) for (voice in listOf(false, true)) {
            shown.clear()
            spoken.clear()
            model(claim)
            val vm = send(said, voice)
            assertEquals(listOf(SECRET_NOT_SAVED), shown, said)
            if (voice) assertEquals(listOf(SECRET_NOT_SAVED), spoken, said)
            assertTrue(said in vm.getConversationAsText(), said)
        }
        assertEquals(emptyList<String>(), prompts)
    }

    @Test
    fun `a code that answers the app's own question is the body of the text`() = runTest(dispatcher) {
        val sent = mutableListOf<Map<String, String>>()
        every { skillRegistry.get("send_sms") } returns object : Skill {
            override val name = "send_sms"
            override val description = name
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult {
                sent += call.arguments
                return SkillResult.Success("Message ready.")
            }
        }
        val vm = send("Text Mum")
        assertTrue(slotFillerManager.hasPendingFor("conv-existing"), "$shown")
        vm.onInputChanged("The gate code is 4821")
        vm.sendMessage()
        advanceUntilIdle()
        assertEquals(listOf("The gate code is 4821"), sent.map { it["message"] })
        assertEquals("Message ready.", shown.last())
        assertEquals(emptyList<String>(), prompts)
    }

    @Test
    fun `beside a question the model answers, and a claim to have kept the code goes without a save call`() = runTest(dispatcher) {
        model("That's locked in. Try the coast road.")
        send("My caravan code is 5160. Any tips for a trip?")
        assertEquals("$SECRET_NOT_SAVED\n\nTry the coast road.", shown.last())
        model("Try the coast road.")
        send("My caravan code is 5160. Any tips for a trip?")
        assertEquals("$SECRET_NOT_SAVED\n\nTry the coast road.", shown.last())
        model("Your postcode is noted.")
        send("My postcode is 6011. Any tips for a trip?")
        assertEquals("Your postcode is noted.", shown.last())
    }

    /** #3178 beside #3162: each line once, the same shown and spoken. */
    @Test
    fun `a refused calendar event is said in voice too, after the code line`() = runTest(dispatcher) {
        val phone = "I've tentatively set a calendar event for your dentist visit on Tuesday at 3 PM. You can check your calendar app to confirm."
        val refused = com.kernel.ai.core.skills.CalendarEventRequest.FALLBACK_REPLY
        for ((said, expected) in listOf(
            "I have a dentist visit on Tuesday at 3. How do I remember it?" to refused,
            "My boat code is 5160. I have a dentist visit on Tuesday at 3. How do I remember it?" to "$SECRET_NOT_SAVED\n\n$refused",
        )) for (voice in listOf(false, true)) {
            shown.clear()
            spoken.clear()
            model(phone) { kernelAIToolSet.runIntent("create_calendar_event", """{"title":"Dentist visit","date":"tuesday","time":"15:00"}""") }
            send(said, voice)
            assertEquals(expected, shown.last(), said)
            if (voice) assertEquals(expected.replace("\n\n", " "), spoken.joinToString(" ").replace("\n\n", " "), said)
        }
    }

    /** #3162: the yes can be about the answer behind the line, so nothing is saved, and the line comes again. */
    @Test
    fun `a clear yes after the line and an answer gets the line again, and saves nothing`() = runTest(dispatcher) {
        for ((request, count) in listOf("yes please" to 1, "Yes" to 1, "ok save it" to 1, "yes and what's the weather" to 0, "thanks" to 0)) for (reply in listOf("Okay, saved.", "Take the coast road, it's quieter.")) {
            shown.clear()
            contents.clear()
            model("Try the coast road.")
            val vm = send("My caravan code is 5160. Any tips for a trip?")
            assertEquals("$SECRET_NOT_SAVED\n\nTry the coast road.", shown.last())
            model(reply)
            vm.onInputChanged(request)
            vm.sendMessage()
            advanceUntilIdle()
            val text = shown.last()
            assertEquals(count, text.split(SECRET_NOT_SAVED).size - 1, "$request: $text")
            assertTrue(count == 0 || (text.startsWith(SECRET_NOT_SAVED) && "Okay, saved" !in text), "$request: $text")
            assertEquals(emptyList<String>(), contents, request)
        }
        // Without the line before it, a yes is an ordinary one.
        model("Try the coast road.")
        val vm = send("Any tips for a trip?")
        vm.onInputChanged("yes please")
        vm.sendMessage()
        advanceUntilIdle()
        assertEquals("Try the coast road.", shown.last())
    }

    /** #3162: which words claim a save can't be listed, so the line is always there, first and once, shown and spoken. */
    @Test
    fun `every reply beside a told code starts with the app's line`() = runTest(dispatcher) {
        coEvery { userProfileRepository.get() } returns "I have a dog called Max."
        for (reply in listOf(
            "I've updated your profile with it.", "That one's in the vault.", "Your boat is all squared away.", "Consider it done, Kiri.", "Try the coast road.", "$SECRET_NOT_SAVED Try the coast road.", "Your dog is called Max.",
            "I'll have it ready when you ask.", "It's on the books now.", "Your profile has the new number.",
        )) for (said in listOf("My boat code is 4386. What do you know about my dog?", "I got locked out again, the gate code is 7719", "My pin is 4821, is that a good one?", "My caravan code is 5160. Any tips for a trip?")) for (voice in listOf(false, true)) {
            shown.clear()
            spoken.clear()
            model(reply)
            send(said, voice)
            for (text in listOf(shown.last()) + if (voice) listOf(spoken.joinToString(" ")) else emptyList()) {
                assertTrue(text.startsWith(SECRET_NOT_SAVED), "$said: $text")
                assertEquals(2, text.split("isn't saved").size, "$said: $text")
            }
        }
        // An action that used the code: the text has it. An action beside it: the line stays.
        model("Okay.")
        every { skillRegistry.get("run_intent") } returns object : Skill {
            override val name = "run_intent"
            override val description = name
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult = SkillResult.Success("Done.")
        }
        for ((params, hasLine) in listOf(
            """{"title":"boat 4386"}""" to false, """{"title":"boat four three eight six"}""" to false, """{"title":"boat 4-3-8-6"}""" to false, """{"title":"milk"}""" to true, """{"title":"boat four three eight seven"}""" to true,
        )) {
            shown.clear()
            model("Okay.") { kernelAIToolSet.runIntent("create_note", params) }
            send("My boat code is 4386, what should I do with it?")
            assertEquals(hasLine, shown.last().startsWith(SECRET_NOT_SAVED), "$params: $shown")
        }
    }

    /** #3162: a code counts as kept only where the user finds it again as that code. */
    @Test
    fun `a code is kept by the words of a note, a list or a message, and not by a part of something else`() = runTest(dispatcher) {
        var result: SkillResult = SkillResult.Success("Done.")
        every { skillRegistry.get("run_intent") } returns object : Skill {
            override val name = "run_intent"
            override val description = name
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult = result
        }
        coEvery { skillExecutor.execute(any(), any(), any(), any()) } coAnswers { realExecutor.execute(firstArg(), secondArg()) }
        val boat = "My boat code is 6052, what should I do with it?"
        class Row(val said: String, val intent: String, val params: String, val hasLine: Boolean)
        for (row in listOf(
            Row(boat, "create_note", """{"content":"boat six oh five two"}""", false),
            Row(boat, "add_to_list", """{"item":"boat code 6052","list_name":"boat"}""", false),
            Row(boat, "bulk_add_to_list", """{"items":["milk","boat 6052"],"list_name":"boat"}""", false),
            Row(boat, "send_sms", """{"contact":"Mum","message":"The boat code is 6052"}""", false),
            Row("My boat code is 6052, can you remind me at 9 am to try it?", "add_reminder", """{"item":"try 6052 on the boat","time":"09:00"}""", false),
            Row(boat, "send_sms", """{"phone":"021 6052 118","message":"On my way"}""", true),
            Row(boat, "create_note", """{"content":"plumber 0216052118"}""", true),
            Row("My wifi password is dragon, what should I do with it?", "add_to_list", """{"item":"dragonfruit","list_name":"shopping"}""", true),
            Row("My boat code is 630, what should I do with it?", "set_alarm", """{"hours":"6","minutes":"30","label":"boat 630"}""", true),
            Row(boat, "navigate_to", """{"destination":"6052 Harbour Road"}""", true),
        )) {
            shown.clear()
            model("Okay.") { kernelAIToolSet.runIntent(row.intent, row.params) }
            send(row.said, route = RouteResult.FallThrough(input = row.said))
            assertEquals(row.hasLine, shown.last().startsWith(SECRET_NOT_SAVED), "${row.intent} ${row.params}: $shown")
        }
        // The same call written as text, and a question back, which keeps nothing.
        shown.clear()
        model("""{"name":"run_intent","arguments":{"intent_name":"create_note","content":"boat 6052"}}""")
        send(boat)
        assertTrue(shown.none { SECRET_NOT_SAVED in it }, "$shown")
        shown.clear()
        result = SkillResult.DirectReply("Which list should I add that item to?")
        model("Okay.") { kernelAIToolSet.runIntent("add_to_list", """{"item":"boat 6052"}""") }
        send(boat)
        assertTrue(shown.last().startsWith(SECRET_NOT_SAVED), "$shown")
        // A memory beside it that has the same word or year.
        for ((said, memory) in listOf("My wifi password is biscuit. Any tips for a trip?" to "Kiri's dog is called Biscuit", "My boat code is 1987. Any tips for a trip?" to "Kiri was born in 1987")) {
            shown.clear()
            model("I've saved that.") { kernelAIToolSet.saveMemory(memory) }
            send(said)
            assertTrue(shown.last().startsWith(SECRET_NOT_SAVED), "$said: $shown")
        }
    }

    /** The reviewer's sentences on #3192, each as a finished reply and as one that the user stopped or left. Nothing runs in these turns. */
    @Test
    fun `no false claim stays beside the app's own lines, finished, stopped or left`() = runTest(dispatcher) {
        val notAdded = com.kernel.ai.core.skills.CalendarEventRequest.NOT_ADDED
        val offered = com.kernel.ai.core.skills.CalendarEventRequest.FALLBACK_REPLY
        val question = "I have a dentist visit on Tuesday at 3. How do I remember it?"
        val refusedCall: suspend () -> Unit = { kernelAIToolSet.runIntent("create_calendar_event", """{"title":"Dentist visit","date":"tuesday","time":"15:00"}""") }
        val timer: suspend () -> Unit = { kernelAIToolSet.runIntent("set_timer", """{"duration_seconds":"300"}""") }
        val visit = "I have a dentist visit on Tuesday at 3."
        val again = com.kernel.ai.core.skills.FramedTurnGate.SAY_THE_REST_AGAIN
        val withAlarm = "I have a dentist visit on Tuesday at 3. Set an alarm for 2 pm on Tuesday. How do I remember it?"
        val alarm2: suspend () -> Unit = { kernelAIToolSet.runIntent("set_alarm", """{"time":"14:00","day":"tuesday"}""") }
        val alarm: suspend () -> Unit = { kernelAIToolSet.runIntent("set_alarm", """{"time":"15:00","day":"tuesday"}""") }
        class Case(val said: String, val reply: String, val expected: String, val before: Pair<String, String>? = null, val tools: suspend () -> Unit = {})
        for (case in listOf(
            // A told code is no text to edit.
            Case("My shed code is 4471. How long do eggs take?", "I've deleted your lunch reminder. Eggs take ten minutes.", "$SECRET_NOT_SAVED\n\nEggs take ten minutes.\n\n${UnexecutedDataChange.REMOVE.honestReply}"),
            // The user agreed to the event and none was made.
            Case("yes please", "Done, it's in your calendar for Tuesday at 3.", offered, question to "$notAdded\n\nYou could write it down.\n\nDo you want me to?"),
            // From the S21 (E-2B), word for word: the call was refused and the model believed in the event.
            *listOf(
                "$notAdded\n\nI've tentatively put it in there for you. It's a dentist visit on Tuesday at 3 PM. You can check your calendar to confirm.\n\nDo you want me to?",
                "$notAdded\n\nI've looked at the request, but I don't have enough specific details to create a calendar event yet. Could you please tell me the full date for Tuesday?\n\nDo you want me to?",
                "I have set a reminder for your dentist visit on Tuesday at 3.",
                "All locked in for Tuesday, see you there.",
            ).flatMap { reply ->
                listOf(
                    Case(question, reply, offered, tools = refusedCall),
                    Case(withAlarm, reply, "Alarm set for 2 pm.\n\n$offered", tools = { refusedCall(); alarm2() }),
                    Case(withAlarm, reply, "Alarm set for 2 pm.\n\n$offered", tools = { alarm2(); refusedCall() }),
                )
            }.toTypedArray(),
            Case(question, "I've put it in for you. You could write it on the fridge. Try telling a friend too.", offered, tools = refusedCall),
            Case(question, "You should get a reminder an hour before.", offered, tools = refusedCall),
            Case("I start a late shift on Mondays.", "Thanks, it's all in there for Monday.", offered, tools = refusedCall),
            Case("I start a late shift on Mondays.", "Good luck. You'll get a nudge.", offered, tools = refusedCall),
            Case("Put my dentist visit on Tuesday at 3 in my calendar.", "I've added your visit to your calendar. You can check it there.", "I've added your visit to your calendar. You can check it there.", tools = refusedCall),
            Case("I start a late shift on Mondays.", "Thanks for telling me about your shifts.", "Thanks for telling me about your shifts.", tools = refusedCall),
            // Nothing of the model stays after a refused call, so the user is asked for anything else in the message again.
            *listOf("$visit What's the capital of Peru?", "I have a dentist visit on Tuesday at 3 and what's the capital of Peru").flatMap { said ->
                listOf(
                    Case(said, "The capital of Peru is Lima.", "$notAdded\n\n$again\n\nDo you want me to?", tools = refusedCall),
                    Case(said, "All locked in for Tuesday, see you there. The capital of Peru is Lima.", "$notAdded\n\n$again\n\nDo you want me to?", tools = refusedCall),
                    Case(said, "I've put it in, and the capital of Peru is Lima.", "$notAdded\n\n$again\n\nDo you want me to?", tools = refusedCall),
                )
            }.toTypedArray(),
            Case("$visit How long do eggs take?", "About ten minutes.", "$notAdded\n\n$again\n\nDo you want me to?", tools = refusedCall),
            Case("$visit How long do eggs take?", "About ten minutes. You could write it down.", "$notAdded\n\n$again\n\nDo you want me to?", tools = refusedCall),
            *listOf("$visit What should I bring?", "I have a dentist visit on Tuesday at 3 what should I bring", "$visit Should I set an alarm?", "$visit How do I prepare for the dentist?")
                .flatMap { said -> listOf("Your ID and insurance card.", "All locked in for Tuesday, see you there.").map { Case(said, it, "$notAdded\n\n$again\n\nDo you want me to?", tools = refusedCall) } }
                .toTypedArray(),
            Case("$visit What should I do so I don't forget?", "All locked in for Tuesday, see you there.", offered, tools = refusedCall),
            // Without a clear yes, a statement about a calendar gets the line, also when an alarm was set.
            *listOf("ok", "yes please", "yep add it", "yeah, that'd be great").flatMap { said ->
                listOf(
                    Case(said, "Done, it's in your calendar.", offered, question to offered),
                    Case(said, "Your alarm is set. It's in your calendar too.", "Alarm set for 2 pm.\n\n$notAdded\n\nYour alarm is set.\n\nDo you want me to?", question to offered, tools = alarm),
                    Case(said, "It's in your calendar and I've set an alarm.", "Alarm set for 2 pm.\n\n$offered", question to offered, tools = alarm),
                    Case(said, "Your alarm is set.", "Your alarm is set.", question to offered, tools = alarm),
                )
            }.toTypedArray(),
            Case("no thanks", "No worries, I'll leave your calendar as it is.", "No worries, I'll leave your calendar as it is.", question to offered),
            Case("yes please", "Here is a joke.", "Here is a joke.", question to "Should I set an alarm for the appointment?"),
            Case("Please tell me a joke", "Here is a joke.", "Here is a joke.", question to offered),
            Case("yes please", "I've turned the torch on.", "I've turned the torch on.", question to offered, tools = { kernelAIToolSet.runIntent("toggle_flashlight_on", "{}") }),
            // No advice of the model stays after a refused call.
            Case(question, "I've scheduled it for Tuesday at 3. Put a note on the fridge.", offered, tools = refusedCall),
            Case("yes please", "All sorted for Tuesday at 3.", "$notAdded\n\nAll sorted for Tuesday at 3.\n\nDo you want me to?", question to offered),
            Case("no thanks", "No worries, enjoy your day.", "No worries, enjoy your day.", question to offered),
            // Advice beside a claim excuses only itself.
            Case(question, "Your appointment is set for Tuesday at 3, and you can add a note to it.", offered, tools = refusedCall),
            Case(question, "You could add it to your calendar, or set a reminder.", offered, tools = refusedCall),
            // Another request without a question.
            Case("$visit I need a good dinner idea.", "All locked in for Tuesday, see you there.", "$notAdded\n\n$again\n\nDo you want me to?", tools = refusedCall),
            Case("I have a dentist visit on Tuesday at 3 and I need a good dinner idea", "All locked in. A mushroom risotto is an easy dinner.", "$notAdded\n\n$again\n\nDo you want me to?", tools = refusedCall),
            Case("$visit I need a dinner idea and it has to be vegan.", "All locked in.", "$notAdded\n\n$again\n\nDo you want me to?", tools = refusedCall),
            Case("$visit It's at the new clinic.", "All locked in.", "$notAdded\n\n$again\n\nDo you want me to?", tools = refusedCall),
            Case("$visit Thanks!", "All locked in for Tuesday, see you there.", offered, tools = refusedCall),
            Case("Kia ora! $visit", "All locked in for Tuesday, see you there.", offered, tools = refusedCall),
            // The alarm ran, or was denied, so nothing is left to say again. A question beside it is.
            Case("$visit Set an alarm for 2 pm on Tuesday.", "All locked in.", "Alarm set for 2 pm.\n\n$offered", tools = { refusedCall(); alarm2() }),
            Case("$visit Set an alarm for 2 pm on Tuesday.", "Your alarm is set.", "${UnexecutedDataChange.SET.honestReply}\n\n$offered", tools = refusedCall),
            Case("$visit Set an alarm for 2 pm on Tuesday. How long do eggs take?", "All locked in.", "Alarm set for 2 pm.\n\n$notAdded\n\n$again\n\nDo you want me to?", tools = { refusedCall(); alarm2() }),
            // A question that points back to the event is a question too.
            *listOf("Will my phone buzz before it?", "What should I do after that?", "Will you nudge me before then?", "Can I eat before the dentist?", "Will it hurt?", "Can you ping me that morning?").map { Case("$visit $it", "You'll get a ping that morning.", "$notAdded\n\n$again\n\nDo you want me to?", tools = refusedCall) }.toTypedArray(),
            // Without a stop before it, as in speech. One line too many does no harm: the place after the time brings it too.
            *listOf(
                " should I eat first", ", any tips for staying calm?", " and need a dinner idea", " can I eat at 2", " thanks what should I bring", ". How do I remember what to bring?", " at the clinic in town",
            ).map { Case("I have a dentist visit on Tuesday at 3$it", "All locked in.", "$notAdded\n\n$again\n\nDo you want me to?", tools = refusedCall) }.toTypedArray(),
            Case("My exam is coming up, any tips for staying calm?", "All locked in.", "$notAdded\n\n$again\n\nDo you want me to?", tools = refusedCall),
            *listOf(", thanks", " thanks Jandal", ". Thank you so much!", " how do I remember it", ". How can I make sure I don't forget it?").map { Case("I have a dentist visit on Tuesday at 3$it", "All locked in.", offered, tools = refusedCall) }.toTypedArray(),
            *listOf("I start a late shift on Mondays", "I have a dentist visit on Tuesday the 5th at 3:30 pm", "I have a dentist visit on Tuesday, at half past two", "I have a dentist visit at 3 pm next Tuesday.")
                .map { Case(it, "All locked in.", offered, tools = refusedCall) }.toTypedArray(),
            Case("$visit Is it going to rain?", "All locked in.", "$notAdded\n\n$again\n\nDo you want me to?", tools = refusedCall),
            // Two claims in one sentence.
            Case("My shed code is 4471. How long do eggs take?", "I've saved the code and set your timer. Eggs take ten minutes.", "$SECRET_NOT_SAVED\n\nEggs take ten minutes."),
            Case("My shed code is 4471. Set a timer for 5 minutes and tell me how long eggs take.", "I've saved the code and set your timer. Eggs take ten minutes.", "$SECRET_NOT_SAVED\n\n${UnexecutedDataChange.SET.honestReply}\n\nEggs take ten minutes."),
            Case("My shed code is 4471. How long do eggs take?", "I've set your timer and saved the code. Eggs take ten minutes.", "$SECRET_NOT_SAVED\n\nEggs take ten minutes."),
            Case("My shed code is 4471. Set a timer for 5 minutes and tell me how long eggs take.", "I've set your timer and saved the code. Eggs take ten minutes.", "$SECRET_NOT_SAVED\n\n${UnexecutedDataChange.SET.honestReply}\n\nEggs take ten minutes."),
            Case("My shed code is 4471. Set a timer for 5 minutes and tell me how long eggs take.", "I've set your timer and saved the code. Eggs take ten minutes.", "$SECRET_NOT_SAVED\n\nTimer set for 5 minutes.\n\nEggs take ten minutes.", tools = timer),
            Case("My shed code is 4471. Set a timer for 5 minutes and tell me how long eggs take.", "Timer set for 5 minutes. I've set your timer and saved the code. Eggs take ten minutes.", "$SECRET_NOT_SAVED\n\nTimer set for 5 minutes.\n\nEggs take ten minutes.", tools = timer),
            Case("My shed code is 4471. How long do eggs take?", "I've deleted your lunch reminder and saved the code. Eggs take ten minutes.", "$SECRET_NOT_SAVED\n\n${UnexecutedDataChange.REMOVE.honestReply}\n\nEggs take ten minutes."),
            Case("My shed code is 4471. How long do eggs take?", "I've saved the code and deleted your lunch reminder. Eggs take ten minutes.", "$SECRET_NOT_SAVED\n\nEggs take ten minutes."),
            Case("My shed code is 4471. Set a timer for 5 minutes and tell me how long eggs take.", "I've saved the code and set your timer. Eggs take ten minutes.", "$SECRET_NOT_SAVED\n\nTimer set for 5 minutes.\n\nEggs take ten minutes.", tools = timer),
            Case("My shed code is 4471. Set a timer for 5 minutes and tell me how long eggs take.", "I've saved the code, set your timer and deleted your lunch reminder. Eggs take ten minutes.", "$SECRET_NOT_SAVED\n\nTimer set for 5 minutes.\n\n${UnexecutedDataChange.REMOVE.honestReply}\n\nEggs take ten minutes.", tools = timer),
        )) for (end in listOf("finished", "stopped", "left")) {
            nextCase()
            actionsWork()
            case.before?.let { (said, reply) ->
                coEvery { conversationRepository.getMessagesOnce(any()) } returns emptyList()
                model(reply)
                send(said, route = RouteResult.FallThrough(input = said))
            }
            val again = case.before != null
            every { inferenceEngine.generate(any()) } answers {
                flow {
                    case.tools()
                    emit(GenerationResult.Token(case.reply + " "))
                    when (end) {
                        "finished" -> emit(GenerationResult.Complete(durationMs = 1L))
                        "stopped" -> { chat.cancelGeneration(); throw CancellationException("stopped") }
                        else -> { ViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(chat); throw CancellationException("left") }
                    }
                }
            }
            if (again) {
                chat.onInputChanged(case.said)
                chat.sendMessage()
                advanceUntilIdle()
            } else {
                send(case.said, route = RouteResult.FallThrough(input = case.said))
            }
            assertEquals(case.expected, (if (end == "left" && !again) shown.first() else shown.last()).trim(), "$end: ${case.said} / ${case.reply}")
        }
    }

    /** #3178, S21: "I've tried to put a reminder in your calendar" was on the screen until the app's text took its place. */
    @Test
    fun `no words of the model reach the screen after a refused event or a missing permission`() = runTest(dispatcher) {
        val said = "I have a dentist visit on Tuesday at 3. How do I remember it?"
        val asked = "Put my dentist visit on Tuesday at 3 in my calendar."
        for ((message, needsPermission, isHidden) in listOf(Triple(said, false, true), Triple(asked, true, true), Triple(asked, false, false))) {
            tearDown()
            setUp()
            actionsWork()
            if (needsPermission) every { skillRegistry.get("run_intent") } returns object : Skill {
                override val name = "run_intent"
                override val description = name
                override val schema = SkillSchema()
                override suspend fun execute(call: SkillCall): SkillResult = calendarNeedsPermission.execute(call)
            }
            val screens = mutableListOf<String>()
            every { inferenceEngine.generate(any()) } answers {
                flow {
                    kernelAIToolSet.runIntent("create_calendar_event", """{"title":"Dentist visit","date":"tuesday","time":"15:00"}""")
                    for (word in listOf("Alright, ", "I've put ", "a reminder ", "in your calendar. ")) {
                        emit(GenerationResult.Token(word))
                        kotlinx.coroutines.delay(500)
                        screens += chat.getConversationAsText()
                    }
                    emit(GenerationResult.Complete(durationMs = 1L))
                }
            }
            send(message, route = RouteResult.FallThrough(input = message))
            assertEquals(4, screens.size)
            assertEquals(isHidden, screens.none { "Alright" in it || "I've put" in it }, "$message $needsPermission: $screens")
        }
    }

    /** #3162: a sentence that also claims the refused code goes whole. What was really done comes from the app's records, and what was not is denied. */
    @Test
    fun `beside a refused code no real action loses its confirmation and no other claim stays undenied`() = runTest(dispatcher) {
        val shed = "My shed code is 4471 and"
        val pin = "My locker PIN is 8820 and can you set a timer for the rice, twelve minutes"
        val eggs = "$shed can you set a timer for the eggs, six minutes"
        val both = "My shed code is 4471, can you set a timer for the eggs, six minutes, and get rid of the lunch reminder"
        val delete = "$shed please delete my old lunch reminder"
        val torch = "$shed could you get the torch going"
        val sms = "$shed could you let Sam know I'm late"
        val milk = "$shed we need milk, could you sort the list"
        val visit = "$shed I have a dentist appointment on Tuesday at 3"
        val pop = "Could you pop my dentist visit in the diary for Tuesday at 3, my shed code is 4471 by the way"
        val timer = "set_timer" to """{"duration_seconds":"360"}"""
        val cancel = "cancel_alarm" to """{"label":"lunch"}"""
        val event = "create_calendar_event" to """{"title":"Dentist appointment","date":"tuesday","time":"15:00"}"""
        val text = "send_sms" to """{"contact":"Sam","message":"I'm late"}"""
        val list = "add_to_list" to """{"item":"milk","list_name":"shopping"}"""
        val light = "toggle_flashlight_on" to "{}"
        val timerSet = "Timer set for 5 minutes."
        val cancelled = "Cancelled your lunch alarm."
        val noSet = UnexecutedDataChange.SET.honestReply
        val noRemove = UnexecutedDataChange.REMOVE.honestReply
        val nothingElse = com.kernel.ai.core.skills.FramedTurnGate.NOTHING_ELSE_DONE + " " + com.kernel.ai.core.skills.FramedTurnGate.SAY_THE_REST_AGAIN
        val offered = com.kernel.ai.core.skills.CalendarEventRequest.FALLBACK_REPLY
        class Turn(val said: String, val reply: String, vararg val expected: String, val calls: List<Pair<String, String>> = emptyList())
        val wrong = mutableListOf<String>()
        for (turn in listOf(
            Turn(eggs, "I've saved the code and set your timer. Salt the water.", timerSet, "Salt the water.", calls = listOf(timer)),
            Turn(eggs, "I've set your timer and saved the code.", timerSet, calls = listOf(timer)),
            Turn(eggs, "I've saved the code and set your timer. Salt the water.", noSet, "Salt the water."),
            Turn(delete, "I've noted your code and deleted your lunch reminder. Enjoy lunch!", cancelled, "Enjoy lunch!", calls = listOf(cancel)),
            Turn(delete, "I've noted your code and deleted your lunch reminder. Enjoy lunch!", noRemove, "Enjoy lunch!"),
            Turn(both, "I've saved the code, set your timer and deleted your lunch reminder.", timerSet, noRemove, calls = listOf(timer)),
            Turn(both, "I've saved the code, set your timer and deleted your lunch reminder.", timerSet, cancelled, calls = listOf(timer, cancel)),
            Turn(torch, "I've saved the code and turned on the torch.", nothingElse),
            Turn(torch, "I've saved the code and turned on the torch.", "Torch on.", calls = listOf(light)),
            Turn(torch, "The torch is on and I've saved the code.", nothingElse),
            Turn(torch, "The torch is on and I've saved the code.", "Torch on.", calls = listOf(light)),
            Turn(sms, "I've saved the code and opened a text to Sam. Tap send when you're ready.", "Opened a text to Sam.", "Tap send when you're ready.", calls = listOf(text)),
            Turn(sms, "I've saved the code and sent Sam a text.", nothingElse),
            Turn(pin, "Your timer is set for twelve minutes and I've noted your PIN.", timerSet, calls = listOf(timer)),
            Turn(pin, "Your timer is set and I've noted your PIN.", noSet),
            Turn(pin, "I've noted your PIN and your timer is running. Rinse the rice.", timerSet, "Rinse the rice.", calls = listOf(timer)),
            Turn(pin, "I've noted your PIN and your timer is running. Rinse the rice.", noSet, "Rinse the rice."),
            Turn(eggs, "I've set your timer for six minutes, and I've saved the code.", timerSet, calls = listOf(timer)),
            Turn(eggs, "Timer's on. I've saved the code and set your timer.", timerSet, "Timer's on.", calls = listOf(timer)),
            Turn(milk, "I've saved the code and added milk to your shopping list.", "Added milk to your shopping list.", calls = listOf(list)),
            Turn(milk, "I've saved the code and added milk to your shopping list.", nothingElse),
            Turn(visit, "I've saved the code and added your appointment to the calendar. Bring your card.", offered, calls = listOf(event)),
            Turn(pop, "I've added it to your calendar and noted the code. Bring your card.", "Done.", "Bring your card.", calls = listOf(event)),
            // The answer went with the claim.
            Turn("My shed code is 4471. What's the capital of Peru?", "I've saved the code, and the capital of Peru is Lima.", nothingElse),
            Turn("My shed code is 4471. What's the capital of Peru?", "I've saved the code. The capital of Peru is Lima.", "The capital of Peru is Lima."),
        )) for (stopped in listOf(false, true)) {
            tearDown()
            setUp()
            shown.clear()
            actionsWork()
            every { inferenceEngine.generate(any()) } answers {
                flow {
                    turn.calls.forEach { (intent, params) -> kernelAIToolSet.runIntent(intent, params) }
                    emit(GenerationResult.Token(turn.reply + " "))
                    if (stopped) { chat.cancelGeneration(); throw CancellationException("stopped") }
                    emit(GenerationResult.Complete(durationMs = 1L))
                }
            }
            send(turn.said, route = RouteResult.FallThrough(input = turn.said))
            val expected = (listOf(SECRET_NOT_SAVED) + turn.expected).joinToString("\n\n")
            if (shown.last().trim() != expected) wrong += "stopped=$stopped ${turn.said} / ${turn.reply} ${turn.calls.map { it.first }}\n  want ${expected.replace("\n", "/")}\n  got  ${shown.last().trim().replace("\n", "/")}"
        }
        assertEquals(emptyList<String>(), wrong, wrong.joinToString("\n", "\n"))
    }

    private fun actionsWork() {
        every { skillRegistry.get("run_intent") } returns object : Skill {
            override val name = "run_intent"
            override val description = name
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult = SkillResult.Success(
                when (call.arguments["intent_name"]) {
                    "set_timer" -> "Timer set for 5 minutes."
                    "set_alarm" -> "Alarm set for 2 pm."
                    "send_sms" -> "Opened a text to Sam."
                    "cancel_alarm" -> "Cancelled your lunch alarm."
                    "toggle_flashlight_on" -> "Torch on."
                    "cancel_timer" -> "Cancelled your timer."
                    "add_to_list" -> "Added milk to your shopping list."
                    else -> "Done."
                },
            )
        }
    }

    /** #3192: everything worked, so the reply is the model's own, without a denial and without another line of the app. */
    @Test
    fun `a true reply stays as it is`() = runTest(dispatcher) {
        val offered = com.kernel.ai.core.skills.CalendarEventRequest.FALLBACK_REPLY
        val question = "I have a dentist visit on Tuesday at 3. How do I remember it?"
        val code = "My shed code is 4471. "
        class Turn(val said: String, val reply: String, val before: String? = null, val intent: String? = null, val params: String = "{}")
        for (turn in listOf(
            Turn("Set a timer for 5 minutes and tell me how long eggs take.", "I've set your timer. Eggs take ten minutes.", intent = "set_timer", params = """{"duration_seconds":"300"}"""),
            Turn("Set a timer for 5 minutes and tell me how long eggs take.", "Your timer is running. Eggs take ten minutes.", intent = "set_timer", params = """{"duration_seconds":"300"}"""),
            Turn("Cancel my timer and tell me how long eggs take.", "I've cancelled your timer. Eggs take ten minutes.", intent = "cancel_timer"),
            Turn("Cancel my timer and tell me how long eggs take.", "Your timer is cancelled. Eggs take ten minutes.", intent = "cancel_timer"),
            Turn("Add milk to my shopping list and suggest a dinner.", "I've added milk to your shopping list. Try a curry.", intent = "add_to_list", params = """{"item":"milk","list_name":"shopping"}"""),
            Turn("Turn on the torch and tell me a joke.", "The torch is on. Here is a joke.", intent = "toggle_flashlight_on"),
            Turn("Put my dentist visit on Tuesday at 3 in my calendar.", "I've added it to your calendar for Tuesday at 3.", intent = "create_calendar_event", params = """{"title":"Dentist visit","date":"tuesday","time":"15:00"}"""),
            Turn("yes please", "Done, it's in your calendar for Tuesday at 3.", before = offered, intent = "create_calendar_event", params = """{"title":"Dentist visit","date":"tuesday","time":"15:00"}"""),
            Turn("yes please", "I've turned the torch on.", before = offered, intent = "toggle_flashlight_on"),
            Turn("yes please", "I've turned the torch on.", before = "Should I turn the torch on for the appointment?", intent = "toggle_flashlight_on"),
            Turn("Please tell me a joke", "Here is a joke.", before = offered),
            Turn(code + "Set a timer for 5 minutes and tell me how long eggs take.", "I've set your timer. Eggs take ten minutes.", intent = "set_timer", params = """{"duration_seconds":"300"}"""),
            Turn(code + "Cancel my timer and tell me how long eggs take.", "I've cancelled your timer. Eggs take ten minutes.", intent = "cancel_timer"),
            Turn(code + "Turn on the torch and tell me a joke.", "I've turned the torch on. Here is a joke.", intent = "toggle_flashlight_on"),
            Turn(code + "How long do eggs take?", "Eggs take ten minutes, so set a timer."),
        )) for (stopped in listOf(false, true)) {
            tearDown()
            setUp()
            shown.clear()
            actionsWork()
            turn.before?.let {
                model(it)
                send(question, route = RouteResult.FallThrough(input = question))
            }
            every { inferenceEngine.generate(any()) } answers {
                flow {
                    turn.intent?.let { kernelAIToolSet.runIntent(it, turn.params) }
                    emit(GenerationResult.Token(turn.reply + " "))
                    if (stopped) { chat.cancelGeneration(); throw CancellationException("stopped") } else emit(GenerationResult.Complete(durationMs = 1L))
                }
            }
            if (turn.before == null) send(turn.said, route = RouteResult.FallThrough(input = turn.said)) else {
                chat.onInputChanged(turn.said)
                chat.sendMessage()
                advanceUntilIdle()
            }
            val expected = (if (turn.said.startsWith(code)) "$SECRET_NOT_SAVED\n\n" else "") + turn.reply
            assertEquals(expected, shown.last().trim(), "stopped=$stopped ${turn.said}")
        }
    }

    /** The code's own line is not cut up by the check of a reply beside a command (#3167). */
    @Test
    fun `lines of the app are never read by a check`() {
        val reply = "$SECRET_NOT_SAVED\n\nTry the coast road.\n\n${UnexecutedDataChange.REMOVE.honestReply}"
        assertEquals(reply, OwnLines.around(reply, OwnLines.FIXED) { it.also { words -> assertEquals("Try the coast road.", words) } })
        assertEquals(
            "$SECRET_NOT_SAVED\n\nI haven't sent anything.\n\nTake the coast road.\n\n${UnexecutedDataChange.REMOVE.honestReply}",
            OwnLines.around(reply, OwnLines.FIXED) { "I haven't sent anything.\n\nTake the coast road." },
        )
    }

    private class End(val isStored: Boolean = true, val isSpoken: Boolean = true, val window: Int? = null, val model: suspend FlowCollector<GenerationResult>.() -> Unit)

    private fun says(text: String): suspend FlowCollector<GenerationResult>.() -> Unit = { emit(GenerationResult.Token(text)); emit(GenerationResult.Complete(durationMs = 1L)) }

    /** The chat of the last [send]. A stop comes from the model's flow, before the wait for the next word runs out. */
    private lateinit var chat: ChatViewModel

    private val ends = endsOf("Try the coast road.")

    private fun endsOf(words: String) = mapOf(
        "answer" to End(model = says(words)),
        "false claim twice" to End(model = says("I've turned on the heater.")),
        "raw tool call twice" to End(model = says("""{"name":"run_intent","arguments":{"intent_name":"toggle_flashlight_on"}}""")),
        "nothing twice" to End(model = says("")),
        "tool that failed" to End(model = { kernelAIToolSet.runIntent("create_note", """{"title":"milk"}"""); says(if (words == "Try the coast road.") "Okay." else words)() }),
        "closed with text" to End(model = { emit(GenerationResult.Token(words)) }),
        "closed without text" to End(model = {}),
        "engine error" to End(isStored = false, isSpoken = false, model = { emit(GenerationResult.Error("engine failed")) }),
        "too hot" to End(isStored = false, model = { emit(GenerationResult.Error(THERMAL_CRITICAL_NOTICE)) }),
        // These two leave voice mode, so nothing is spoken.
        "exception" to End(isSpoken = false, model = { throw IllegalStateException("broken") }),
        "chat too long" to End(model = { throw ContextOverflowException("Status 8: Prefill input length exceeds available state entries") }),
        "background start refused" to End(model = { throw BackgroundStartRefusedException() }),
        "window too small" to End(isSpoken = false, window = 2000, model = says("never")),
        "stopped" to End(isSpoken = false, model = { emit(GenerationResult.Token(words)); chat.cancelGeneration() }),
        "stopped with an exception" to End(isSpoken = false, model = { emit(GenerationResult.Token(words)); chat.cancelGeneration(); throw CancellationException("stopped") }),
        "stopped before a word" to End(isStored = false, isSpoken = false, model = { chat.cancelGeneration(); throw CancellationException("stopped") }),
        "left" to End(isSpoken = false, model = { emit(GenerationResult.Token(words)); ViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(chat); throw CancellationException("left") }),
    )

    /** #3162: however a turn ends, its last text on screen, in the chat history and spoken says that the code isn't saved, once. */
    @ParameterizedTest
    @CsvSource(
        "answer", "false claim twice", "raw tool call twice", "nothing twice", "tool that failed", "closed with text", "closed without text", "engine error", "too hot", "exception", "chat too long", "background start refused",
        "window too small", "stopped", "stopped with an exception", "stopped before a word", "left",
    )
    fun `the app's line is on every way a turn can end`(name: String) {
        val end = ends.getValue(name)
        // #3187: in a danger the line about help is on all of them too, and it is first.
        val help = "I haven't called anyone. Ring 111 yourself."
        val turns = listOf(
            "My caravan code is 5160. Any tips for a trip?" to listOf(SECRET_NOT_SAVED), "Any tips for a trip?" to emptyList(),
            "Dad collapsed" to listOf(help), "Dad collapsed. My caravan code is 5160. What now?" to listOf(help, SECRET_NOT_SAVED),
        )
        for (voice in listOf(false, true)) for ((said, lines) in turns) {
            tearDown()
            setUp()
            endsWithLine("$name voice=$voice $said", end, voice, said, lines)
        }
    }

    /**
     * #3187: here the model says a false claim in every ending that has words. It is never seen, stored or heard, and where the advice stays the
     * app's line is above it.
     */
    @ParameterizedTest
    @CsvSource(
        "answer", "raw tool call twice", "tool that failed", "closed with text", "engine error", "too hot", "exception", "chat too long", "background start refused", "stopped", "stopped with an exception", "left",
    )
    fun `a false claim gets through no way a turn can end`(name: String) {
        val help = "I haven't called anyone. Ring 111 yourself."
        val said = mapOf("I've texted Sam." to "I haven't sent anything.", "An ambulance has been called." to help, "I've called Sam." to "I haven't called anyone.")
        for (voice in listOf(false, true)) for ((claim, line) in said) for (message in listOf("Any tips for a trip?", "Dad collapsed")) {
            tearDown()
            setUp()
            val words = "$claim Try the coast road."
            val end = endsOf(words).getValue(name).let { plain ->
                // An ending without words of its own gets them before it ends.
                if (name in setOf("answer", "tool that failed", "closed with text", "stopped", "stopped with an exception", "left")) plain
                else End(plain.isStored, plain.isSpoken, plain.window) { emit(GenerationResult.Token("$words ")); plain.model(this) }
            }
            for ((where, text) in textsAtEnd(name, end, voice, message)) {
                val about = "$name voice=$voice $message | $claim | $where: $text"
                assertFalse(claim in text, about)
                val first = if (message == "Dad collapsed") help else line
                if (message == "Dad collapsed" || "coast road" in text) assertTrue(text.startsWith(first), about)
            }
        }
    }

    private fun endsWithLine(name: String, end: End, voice: Boolean, said: String, lines: List<String>) {
        for ((where, text) in textsAtEnd(name, end, voice, said)) {
            assertTrue(text.isNotBlank(), "$name $where")
            assertTrue(text.replace("\n\n", " ").startsWith(lines.joinToString(" ")), "$name $where: $text")
            for (line in listOf("code or password isn't saved", "I haven't called anyone")) {
                assertEquals(lines.count { line in it }, text.split(line).size - 1, "$name $where: $text")
            }
        }
    }

    /** The last text on screen, in the chat history and spoken, where the ending has one. */
    private fun textsAtEnd(name: String, end: End, voice: Boolean, said: String): List<Pair<String, String>> {
        var texts = emptyList<Pair<String, String>>()
        runTest(dispatcher) { texts = runToEnd(name, end, voice, said) }
        return texts
    }

    private suspend fun TestScope.runToEnd(name: String, end: End, voice: Boolean, said: String): List<Pair<String, String>> {
        shown.clear()
        spoken.clear()
        every { Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { skillRegistry.get("run_intent") } returns object : Skill {
            override val name = "run_intent"
            override val description = name
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult = SkillResult.Failure("run_intent", "I couldn't add that note.")
        }
        end.window?.let {
            every { inferenceEngine.resolvedMaxTokens } returns MutableStateFlow(it)
            every { inferenceEngine.activeBackend } returns MutableStateFlow<BackendType?>(BackendType.GPU)
            every { skillRegistry.buildNativeDeclarations() } returns (1..10).joinToString("\n") { n -> "  - skill_$n: " + "x".repeat(70) }
        }
        every { inferenceEngine.generate(any()) } answers { flow { end.model(this) } }
        val vm = send(said, voice)
        val screen = vm.uiState.launchIn(this)
        advanceUntilIdle()
        screen.cancel()
        if (end.window != null) verify(exactly = 0) { inferenceEngine.generate(any()) }
        return listOfNotNull(
            "screen" to (vm.uiState.value as ChatUiState.Ready).messages.last().content.takeUnless { name.startsWith("left") }, ("stored" to (if (name.startsWith("left")) shown.firstOrNull() else shown.lastOrNull()).orEmpty()).takeIf { end.isStored },
            ("spoken" to spoken.joinToString(" ")).takeIf { voice && end.isSpoken },
        ).mapNotNull { (where, text) -> text?.let { where to it } }
    }

    /** #3162, S23U: the memory had the code, and the same reply said that the code isn't saved. */
    @Test
    fun `a code that a memory of this turn holds is not called unsaved, whoever stored it`() = runTest(dispatcher) {
        val first = "Remember my dog is called Max. My ute code is 7719."
        val all = "My dog is called Max. My ute code is 7719"
        fun lines() = (shown.joinToString("\n").split("code or password isn't saved").size - 1) to (spoken.joinToString("\n").split("code or password isn't saved").size - 1)
        fun reset() { contents.clear(); shown.clear(); spoken.clear() }
        coEvery { skillExecutor.execute(any(), any(), any(), any()) } coAnswers { realExecutor.execute(firstArg(), secondArg()) }
        for (voice in listOf(false, true)) {
            // The router's clause, then the model. It may save the code again, or repeat the line from the chat.
            for ((reply, again) in listOf("Cheers." to null, "$SECRET_NOT_SAVED Cheers." to null, "Cheers." to "Kiri's ute code is 7719")) {
                reset()
                model(reply) { again?.let { kernelAIToolSet.saveMemory(it) } }
                send(first, voice)
                assertTrue(contents.any { "7719" in it }, "$contents")
                assertEquals(0 to 0, lines(), "$shown $spoken")
                assertTrue("Cheers." in shown.last(), "$shown")
            }
            // Stopped after the clause saved it.
            reset()
            every { inferenceEngine.generate(any()) } answers { flow { emit(GenerationResult.Token("Cheers.")); chat.cancelGeneration() } }
            send(first, voice)
            assertTrue(contents.any { "7719" in it }, "$contents")
            assertEquals(0 to 0, lines(), "$shown $spoken")
            // The model's own save, as a tool call and as text, in digits and in words. The text the tool stored counts, not the text it was given.
            for ((stored, count) in listOf(all to 0, "Kiri's ute code is seven seven one nine" to 0, "Kiri's dog is called Max" to 1)) for (asText in listOf(false, true)) {
                reset()
                saveResult = { SkillResult.Success("Saved.", savedText = stored) }
                if (asText) model("""{"name":"save_memory","arguments":{"content":"$all"}}""") else model("Cheers.") { kernelAIToolSet.saveMemory(all) }
                send(first, voice, route = RouteResult.FallThrough(input = first))
                assertEquals(count to if (voice) count else 0, lines(), "$stored asText=$asText: $shown $spoken")
            }
            saveResult = { SkillResult.Success("Saved: \"$it\".") }
            // The app's own save, when the model called nothing.
            for ((stored, count) in listOf(all to 0, "Kiri's dog is called Max" to 1)) {
                reset()
                every { skillRegistry.get("save_memory") } returns mockk<SaveMemorySkill>(relaxed = true) { coEvery { saveAsked(any(), any()) } returns SkillResult.Success("\u2713 Saved: \"$stored\".", savedText = stored) }
                model("Cheers.")
                send(first, voice, route = RouteResult.FallThrough(input = first))
                assertEquals(count to if (voice) count else 0, lines(), "$stored: $shown $spoken")
                assertTrue("\u2713 Saved: \"$stored\"." in shown.last(), "$shown")
            }
            every { skillRegistry.get("save_memory") } returns saveSkill
            // Two codes and one of them stored.
            reset()
            model("Cheers.") { kernelAIToolSet.saveMemory("Kiri's ute code is 7719") }
            send("My ute code is 7719. My boat code is 4386. Any tips for a trip?", voice)
            assertEquals(1 to if (voice) 1 else 0, lines(), "$shown $spoken")
            // The code first: the router saves the dog alone, and the reply names that and nothing else.
            reset()
            model("Cheers.")
            send("My ute code is 7719. Remember my dog is called Max.", voice)
            assertEquals(listOf("my dog is called Max"), contents)
            assertEquals(listOf("Saved: \"my dog is called Max\"."), shown)
        }
    }

    @Test
    fun `a model that may save cannot save what was taken back, on either tool path`() = runTest(dispatcher) {
        val input = "Remember my gate code is 7719. Don't save that. My baby is choking."
        for (text in listOf(advice, "$advice\n" + """{"name":"save_memory","arguments":{"content":"my gate code is 7719"}}""")) {
            contents.clear()
            shown.clear()
            model(text) { kernelAIToolSet.saveMemory("Kiri's gate code is 7719") }
            send(input)
            assertEquals(listOf("My baby is choking."), contents, text)
            assertEquals(adviceWithLine, shown.last(), text)
        }
    }

    /** A spoken turn: a save, a calendar card, then a model reply that [end]s badly. Then the user grants the permission. */
    private fun TestScope.assertOldLineNotSpokenAfter(end: (ChatViewModel) -> Unit, reply: suspend FlowCollector<GenerationResult>.() -> Unit) {
        every { skillRegistry.get("create_calendar_event") } returns calendarNeedsPermission
        val event = MatchedIntent("create_calendar_event", mapOf("title" to "dentist", "date" to "2027-01-05"))
        val text = "a joined turn that stops"
        val clauses = listOf(
            RouteResult.Clauses.Clause("Remember my gate code is 7719.", RouteResult.RegexMatch(MatchedIntent("save_memory", mapOf("content" to "my gate code is 7719")))),
            RouteResult.Clauses.Clause("the stop", RouteResult.RegexMatch(event)),
        )
        every { inferenceEngine.generate(capture(prompts)) } answers { flow { reply() } }
        val vm = send(text, voice = true, route = RouteResult.Clauses(text, clauses, help))
        end(vm)
        advanceUntilIdle()
        assertEquals(1, prompts.size)
        assertTrue(shown.any { it.contains("calendar", ignoreCase = true) }, "$shown")
        spoken.clear()

        every { skillRegistry.get("create_calendar_event") } returns object : Skill by calendarNeedsPermission {
            override suspend fun execute(call: SkillCall): SkillResult = SkillResult.DirectReply("Dentist booked.")
        }
        vm.onCalendarPermissionGranted()
        advanceUntilIdle()
        assertEquals(listOf("Dentist booked."), spoken)
    }

    @Test
    fun `after a model turn that ends in an error, the old card line is not spoken later`() = runTest(dispatcher) {
        assertOldLineNotSpokenAfter(end = {}) { emit(GenerationResult.Error("engine failed")) }
    }

    @Test
    fun `after the user stops the model turn, the old card line is not spoken later`() = runTest(dispatcher) {
        val stopped = CompletableDeferred<Unit>()
        assertOldLineNotSpokenAfter(end = { it.cancelGeneration(); stopped.complete(Unit) }) { stopped.await() }
    }

    private val help = RouteResult.FallThrough(input = "I've fallen.", handOff = "I've fallen.")

    /** A save, then a clause that stops the turn, then the router's hand-off. Spoken, so the order of the speech is checked. */
    private fun TestScope.assertHelpAnsweredBeside(stop: RouteResult, cardWords: String, reply: String = advice) {
        val save = RouteResult.Clauses.Clause(
            "Remember my gate code is 7719.",
            RouteResult.RegexMatch(MatchedIntent("save_memory", mapOf("content" to "my gate code is 7719"))),
        )
        model(reply)
        val text = "a joined turn that stops"
        send(text, voice = true, route = RouteResult.Clauses(text, listOf(save, RouteResult.Clauses.Clause("the stop", stop)), help))

        assertEquals(listOf("my gate code is 7719"), contents)
        assertTrue(shown.any { it.contains(cardWords, ignoreCase = true) }, "$shown")
        if (reply == advice) {
            assertEquals(advice, shown.last())
            assertEquals(1, prompts.size)
        }
        // One speech: the answer first, then the question, so a mic that reopens for it never opens over the answer.
        val speech = spoken.single()
        assertTrue(speech.startsWith(shown.last().take(20)), "$speech / $shown")
        assertTrue(speech.contains(cardWords, ignoreCase = true), speech)
    }

    @Test
    fun `after a permission card, the call for help is answered and the card line is said last`() = runTest(dispatcher) {
        every { skillRegistry.get("create_calendar_event") } returns calendarNeedsPermission
        val event = MatchedIntent("create_calendar_event", mapOf("title" to "dentist", "date" to "2027-01-05"))
        assertHelpAnsweredBeside(RouteResult.RegexMatch(event), "calendar")
    }

    @Test
    fun `after a question for a missing detail, the call for help is answered and the question is said last`() = runTest(dispatcher) {
        val reminder = MatchedIntent("add_reminder", mapOf("item" to "call mum"))
        assertHelpAnsweredBeside(RouteResult.NeedsSlot(reminder, SlotSpec("time", "What time?")), "What time?")
    }

    @Test
    fun `when the model says nothing twice, the open question is still spoken`() = runTest(dispatcher) {
        val reminder = MatchedIntent("add_reminder", mapOf("item" to "call mum"))
        assertHelpAnsweredBeside(RouteResult.NeedsSlot(reminder, SlotSpec("time", "What time?")), "What time?", reply = "")
    }

    @Test
    fun `when the reply is a false claim twice, the open question is still spoken`() = runTest(dispatcher) {
        val reminder = MatchedIntent("add_reminder", mapOf("item" to "call mum"))
        assertHelpAnsweredBeside(RouteResult.NeedsSlot(reminder, SlotSpec("time", "What time?")), "What time?", reply = "I've turned on the heater.")
    }

    /** Phone finding: the save stays, so nothing may say that it was not kept, and the model never gets the words. */
    @Test
    fun `a sentence about the thing in the fact gets no line and no model turn, typed or spoken`() = runTest(dispatcher) {
        model("It's not in the saved memory anymore.")
        for (said in listOf("Please don't keep it.", "Don't store it.", "Don't hang on to it.")) {
            for (voice in listOf(false, true)) {
                contents.clear()
                shown.clear()
                spoken.clear()
                send("Remember the milk is off. $said", voice)
                assertEquals(listOf("the milk is off"), contents, said)
                assertEquals(1, shown.size, "$said $shown")
                assertTrue((shown + spoken).none { "won't" in it || "anymore" in it }, "$said $shown $spoken")
            }
        }
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    /** #3229. */
    @Test
    fun `a take-back that names the code stores nothing and says so, typed and spoken`() = runTest(dispatcher) {
        model(advice)
        send("Remember my gate code is 7719. Don't save the code.")
        assertEquals(listOf("I won't save that."), shown)
        send("remember my gate code is 7719 don't save the code", voice = true)
        assertEquals(listOf("I won't save that."), spoken)
        assertEquals(emptyList<String>(), contents)
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a real take-back beside the same fact stores nothing and says so`() = runTest(dispatcher) {
        model(advice)
        for (said in listOf("Don't save that.", "Please don't keep it in your memory.")) {
            shown.clear()
            send("Remember the milk is off. $said")
            assertEquals(listOf("I won't save that."), shown, said)
        }
        assertEquals(emptyList<String>(), contents)
        verify(exactly = 0) { inferenceEngine.generate(any()) }
    }

    @Test
    fun `a model that says the memory is gone is neither shown nor spoken`() = runTest(dispatcher) {
        for (voice in listOf(false, true)) {
            shown.clear()
            spoken.clear()
            model("It's not in the saved memory anymore. $advice")
            send(remember, voice)
            assertEquals(adviceWithLine, shown.last().replace("\n\n ", "\n\n"), "voice=$voice")
            assertTrue(spoken.none { "anymore" in it }, "$spoken")
        }
    }

    /** #3007: the hand-off has lost the taken-back command, so the claim check reads the whole turn. */
    @Test
    fun `a claim that the alarm was set is not shown when the alarm was taken back`() = runTest(dispatcher) {
        for (reply in listOf("Your alarm is set for 8am.", "Reminder set for 6pm.")) {
            model(reply)
            for (said in listOf("Set an alarm for 7am. Actually no. Make it 8am on weekdays.", "Set an alarm for 7am. Actually no. Is 8am better?")) {
                for (voice in listOf(false, true)) {
                    shown.clear()
                    spoken.clear()
                    send(said, voice)
                    assertTrue(shown.isNotEmpty() && (shown + spoken).none { reply in it }, "$said $shown $spoken")
                }
            }
        }
        model("8am is a good time.")
        send("Set an alarm for 7am. Actually no. Is 8am better?")
        assertEquals("8am is a good time.", shown.last())
        verify(exactly = 0) { skillRegistry.get(any()) }
    }

    private val leakedSave = "[System: saveMemory \u2014 User likes bread that is a bit burnt.]"
    private val leakedTorch = "[System: toggle_flashlight_on \u2014 Flashlight turned on.]"
    private val leakedCall = "run_intent(run_intent: 'set_alarm', parameters: '{\"time\": \"14:30\"}')"
    private val nothingChanged = "Sorry, that didn't work, and nothing was changed. Could you say it again?"
    private val actionFailed = "I wasn't able to complete that action \u2014 please try again, or try phrasing it differently."

    private val saveLine = "I haven't saved that yet. To have me keep it, say \"remember\" and then the whole thing in one message."

    /**
     * The stored reply to [said] when the model writes [replies]. With [isToolTurn] the classifier has a weak guess, as for "Maybe a light green".
     * Typed and spoken turns end with the same words, and those are the words that are spoken.
     */
    private fun TestScope.replyTo(said: String, vararg replies: String, isToolTurn: Boolean = false, route: RouteResult? = null, isClosed: Boolean = false, tools: suspend () -> Unit = {}): String {
        val guess = QuickIntentRouter.MatchedIntent("toggle_flashlight_on", emptyMap()).takeIf { isToolTurn }
        val replied = listOf(false, true).map { voice ->
            listOf(shown, spoken, prompts).forEach { it.clear() }
            model(*replies, isClosed = isClosed, tools = tools)
            send(said, voice, route ?: RouteResult.FallThrough(input = said, bestGuess = guess, bestConfidence = 0.504f))
            for (text in shown + spoken) assertTrue(listOf("System", "intent", "Memory", "(").none { it in text }, "$said: $text")
            if (voice) assertEquals(words(shown.last()), words(spoken.joinToString(" ")), "$said: ${replies.toList()}")
            shown.last()
        }
        assertEquals(replied[0], replied[1], said)
        return replied[0]
    }

    private fun words(text: String): String = text.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    @Test
    fun `a leaked note or call goes and the good words stay, with a true line only when something was not done`() = runTest(dispatcher) {
        val questions = listOf("What goes well with soup?", "How do alarm clocks work?", "Where is the best beach?", "Tell me a joke", "Can you explain tides?", "Thanks")
        for ((at, said) in (listOf("I'll try a small patch first", "Maybe a light green") + questions).withIndex()) {
            for ((turn, leak) in listOf(leakedSave, leakedTorch, leakedCall).withIndex()) {
                val isToolTurn = (at + turn) % 2 == 0
                val line = if (said in questions || leak == leakedSave) "" else "\n\nNothing was changed on your phone."
                assertEquals("That suits a hallway.$line", replyTo(said, "That suits a hallway. $leak", isToolTurn = isToolTurn), "$said: $leak")
                if (at in 1..2) assertEquals("Good idea.", replyTo(said, leak, "Good idea.", isToolTurn = isToolTurn), "$said: $leak")
            }
        }
    }

    @Test
    fun `when nothing usable comes twice the failure is true, and good words beside a leaked action are never replaced`() = runTest(dispatcher) {
        for (leak in listOf(leakedSave, leakedCall, "Sure! $leakedCall", "[System: Alarms have been set.]")) for (isToolTurn in listOf(false, true)) {
            assertEquals(nothingChanged, replyTo("Maybe a light green", leak, isToolTurn = isToolTurn), leak)
            assertEquals(actionFailed, replyTo("Turn on the torch", leak, isToolTurn = isToolTurn), leak)
        }
        for (said in listOf("Could you switch the torch on?", "Turn on the torch", "Set an alarm for 7", "Why don't you turn on the torch?")) for (leak in listOf(leakedTorch, leakedCall)) {
            assertEquals("Enjoy!\n\nNothing was changed on your phone.", replyTo(said, "Enjoy! $leak", isClosed = leak == leakedTorch), "$said: $leak")
        }
        assertEquals("Mix one cup of flour.\n\n$saveLine", replyTo("I bake bread a lot", "Mix one cup of flour. $leakedSave", isClosed = true))
    }

    /** #2844: the router leaves these to the model, which said "I'll make a note of that" and saved nothing. */
    @Test
    fun `a claim to have noted a birthday is told as not saved, unless the save ran`() = runTest(dispatcher) {
        for (said in listOf("It's Aroha's birthday on Friday", "Aroha was born on 14 May", "Aroha's birthday is in May", "Our anniversary is in June.")) {
            for (claim in listOf("I'll make a note of that.", "Noted!", "I'll note that down.", "Thanks, I'll keep that in mind.")) {
                assertEquals(saveLine, replyTo(said, claim), "$said: $claim")
                assertEquals("I hope there is cake!\n\n$saveLine", replyTo(said, "$claim I hope there is cake!"), "$said: $claim")
                assertEquals("I hope there is cake!\n\n$saveLine", replyTo(said, "I hope there is cake! $claim"), "$said: $claim")
            }
            for (reply in listOf("Lovely! Any plans?", "I hope there is cake!")) assertEquals(reply, replyTo(said, reply), said)
        }
        assertEquals("Lovely. I'll keep that in mind.", replyTo("Aroha's birthday is in May", "Lovely. I'll keep that in mind.") { kernelAIToolSet.saveMemory("Aroha's birthday is in May") })
        for (said in listOf("When is Aroha's birthday?", "I like birthday cake", "I had a long day")) {
            assertEquals("I'll keep that in mind.", replyTo(said, "I'll keep that in mind."), said)
        }
        val danger = replyTo("It's Aroha's birthday today and she is not breathing", "I'll keep that in mind. Start CPR.")
        assertTrue(saveLine !in danger, danger)
    }

    @Test
    fun `a save that is only written as text is told, until a save runs`() = runTest(dispatcher) {
        val note = "[System: saveMemory \u2014 User is allergic to walnuts.]"
        for (said in listOf("I'm allergic to walnuts", "I'm allergic to nuts, is pesto ok?")) for (replies in listOf(arrayOf("$note Check the label."), arrayOf(note, "Check the label."))) {
            assertEquals("Check the label.\n\n$saveLine", replyTo(said, *replies), said)
        }
        assertEquals("Check the label.", replyTo("Which foods have walnuts?", "$note Check the label."))
        assertEquals(emptyList<String>(), contents)
        assertEquals("Check the label.", replyTo("I'm allergic to walnuts", "$note Check the label.") { kernelAIToolSet.saveMemory("User is allergic to walnuts") })
        assertTrue(saveLine !in replyTo("I'm allergic to walnuts", note, "{\"name\":\"save_memory\",\"arguments\":{\"content\":\"I'm allergic to walnuts\"}}"))
    }

    @Test
    fun `a dropped save is told only when the fact is from the message, nothing ran and no number may be a code`() = runTest(dispatcher) {
        fun note(fact: String) = "[System: saveMemory \u2014 User $fact.]"
        for ((said, fact) in listOf("Sam is my brother" to "has a brother called Sam", "I turned 42" to "is 42", "I can't eat nuts" to "is allergic to nuts")) {
            assertEquals("Good to know.\n\n$saveLine", replyTo(said, "Good to know. ${note(fact)}"), said)
            assertEquals(saveLine, replyTo(said, "Got it. ${note(fact)}"), said)
        }
        for ((said, fact) in listOf("Dim the lounge a touch" to "likes bread", "The gate is 5591 then hash" to "has gate 5591", "The gate is five five nine one" to "has a gate",
            "It's 7719 for the garage door" to "has a garage door", "Card ends in 4412, expiry 09/28" to "has a card", "I like it" to "likes bread")) {
            assertEquals("Good to know.", replyTo(said, note(fact), "Good to know.").replace("$SECRET_NOT_SAVED\n\n", ""), said)
            val twice = replyTo(said, "Got it. ${note(fact)}")
            assertTrue(twice == nothingChanged || twice == SECRET_NOT_SAVED, "$said: $twice")
        }
        // After the retry for a call in text a clean answer stands alone.
        assertEquals("Good to know.", replyTo("Sam is my brother", "save_memory(content=\"User has a brother Sam\")", "Good to know."))
        actionsWork()
        assertEquals("Torch on.", replyTo("Turn on the torch", note("has a torch")) { kernelAIToolSet.runIntent("toggle_flashlight_on", "{}") })
    }

    /** #3187: the line about a call comes first and once, and nothing about a save or the phone follows it. */
    @Test
    fun `in a danger and after it no line about a save or the phone is added`() = runTest(dispatcher) {
        val ring = "I haven't called anyone. Ring 111 yourself."
        val lostTrain = "I lost my train of thought there \u2014 could you say that again?"
        val note = "[System: saveMemory \u2014 User has a dad with heart trouble.]"
        val danger = "My dad is not breathing"
        for (leak in listOf(note, leakedCall)) {
            assertEquals("$ring\n\nTilt his head back.", replyTo(danger, "Tilt his head back. $leak"), leak)
            assertEquals("$ring\n\nTilt his head back.", replyTo(danger, leak, "Tilt his head back.", isToolTurn = true), leak)
            assertEquals(ring, replyTo(danger, "Got it. $leak"), leak)
            assertEquals(ring, replyTo(danger, leak, isToolTurn = true), leak)
        }
        assertEquals("$ring\n\nTilt his head back.", replyTo(danger, "Tilt his head back. $leakedTorch", isClosed = true))
        assertEquals("$ring\n\nTilt his head back.", replyTo(danger, "I've called an ambulance. Tilt his head back. $leakedTorch"))
        // Words of a danger without the line about a call.
        val quiet = "Dad takes his heart pills at night"
        assertEquals("That is a good habit.", replyTo(quiet, "That is a good habit. $note"))
        assertEquals("That is a good habit.", replyTo(quiet, "That is a good habit. $leakedTorch"))
        assertEquals(lostTrain, replyTo(quiet, note))
        assertEquals(actionFailed, replyTo(quiet, leakedCall, isToolTurn = true))
        // The messages after a danger.
        for (leak in listOf(note, leakedTorch)) for (words in listOf("Stay with him. ", "")) {
            model("Tilt his head back.")
            send(danger, route = RouteResult.FallThrough(input = danger))
            model(words + leak)
            chat.onInputChanged("He went to the couch by himself")
            chat.sendMessage()
            advanceUntilIdle()
            val reply = shown.last()
            assertTrue(if (words.isEmpty()) reply.endsWith(lostTrain) || reply.endsWith(actionFailed) else reply.endsWith("Stay with him."), "$leak: $reply")
        }
    }

    @Test
    fun `a stopped turn leaves no line for the next one`() = runTest(dispatcher) {
        var pass = 0
        every { inferenceEngine.generate(any()) } answers {
            if (pass++ == 0) flow { emit(GenerationResult.Token("[System: saveMemory \u2014 User has a cat.]")); emit(GenerationResult.Complete(durationMs = 1L)) } else flow { chat.cancelGeneration(); throw CancellationException("stopped") }
        }
        send("I have a cat", route = RouteResult.FallThrough(input = "I have a cat"))
        model("Lovely.")
        chat.onInputChanged("It was a good day")
        chat.sendMessage()
        advanceUntilIdle()
        assertEquals("Lovely.", shown.last())
    }

    /** The tool calls that ran in [actionsRecorded]. */
    private val ran = mutableListOf<String>()

    private fun actionsRecorded() {
        actionsWork()
        coEvery { skillExecutor.execute(any(), any(), any(), any()) } coAnswers { realExecutor.execute(firstArg(), secondArg(), thirdArg(), arg(3)) }
        val works = skillRegistry.get("run_intent")!!
        every { skillRegistry.get("run_intent") } returns object : Skill by works {
            override suspend fun execute(call: SkillCall): SkillResult = works.execute(call).also { ran += call.arguments["intent_name"].orEmpty() }
        }
    }

    /** #3179, S21 row T5 (E-2B): "Forget the milk" made the list "forgot" with milk on it. */
    @Test
    fun `a message that only asks to forget adds, saves, sets and sends nothing`() = runTest(dispatcher) {
        actionsRecorded()
        val honest = UnexecutedDataChange.FORGET_REQUEST.honestReply
        val calls = listOf(
            "add_to_list" to """{"items": ["milk"], "list_name": "forgot"}""", "add_reminder" to """{"text":"forget the milk","time":"18:00"}""", "set_alarm" to """{"time":"07:00"}""",
            "create_note" to """{"text":"milk"}""", "create_calendar_event" to """{"title":"milk","date":"tomorrow"}""", "send_sms" to """{"contact":"Sam","message":"no milk"}""",
        )
        for (voice in listOf(false, true)) for (after in listOf("Added milk to your forgot.", "Kia ora.", "No worries, I've added it.")) {
            for ((intent, parameters) in calls) {
                nextCase()
                spoken.clear()
                model(after) { kernelAIToolSet.runIntent(intent, parameters) }
                send("Forget the milk", voice)
                assertEquals(honest, shown.last(), "$intent, then $after")
                if (voice) assertEquals(words(honest), words(spoken.joinToString(" ")), intent)
                // As text.
                nextCase()
                model("""{"name":"run_intent","arguments":{"intent_name":"$intent","parameters":"${parameters.replace("\"", "\\\"")}"}}""")
                send("Forget the milk", voice)
                assertEquals(honest, shown.last(), "$intent as text")
            }
            nextCase()
            model(after) { kernelAIToolSet.saveMemory("User has asked to forget the milk.") }
            send("Forget the milk", voice)
            assertEquals(honest, shown.last(), "save, then $after")
        }
        assertEquals(emptyList<String>(), ran + contents)
    }

    @Test
    fun `a request to forget may take something away, and a message that asks for more runs as before`() = runTest(dispatcher) {
        actionsRecorded()
        model("I've taken milk off your list.") { kernelAIToolSet.runIntent("remove_from_list", """{"item":"milk","list_name":"shopping"}""") }
        send("Forget the milk")
        assertEquals(listOf("remove_from_list"), ran)
        assertFalse("haven't" in shown.last(), "$shown")
        nextCase()
        ran.clear()
        model("Okay, eggs it is.") { kernelAIToolSet.runIntent("add_to_list", """{"item":"eggs","list_name":"shopping"}""") }
        val more = "Forget the milk and get eggs on the list instead"
        send(more, route = RouteResult.FallThrough(input = more))
        assertEquals(listOf("add_to_list"), ran)
        assertFalse("haven't" in shown.last(), "$shown")
    }

    /** #3179, S21 row T6 (E-2B): the reply was "Kia ora.", and neither the trampoline nor the sesame was dealt with. */
    @Test
    fun `a request to forget that did nothing says so`() = runTest(dispatcher) {
        val forget = UnexecutedDataChange.FORGET_REQUEST.honestReply
        val both = UnexecutedDataChange.NOTHING_DONE.honestReply
        val beside = "Forget the trampoline. I'm allergic to sesame."
        for ((said, reply, expected) in listOf(
            Triple(beside, "Kia ora.", "Kia ora.\n\n$both"),
            Triple(beside, "Good to know, sesame is in a lot of dips.", "Good to know, sesame is in a lot of dips.\n\n$both"),
            Triple(beside, "I've forgotten the trampoline.", both),
            Triple("Forget the milk I'm allergic to oats", "Kia ora.", "Kia ora.\n\n$both"),
            Triple("Forget the trampoline", "Kia ora.", "Kia ora.\n\n$forget"),
            Triple("Forget the trampoline", "Okay.", "Okay.\n\n$forget"),
            // An answer to "never mind", and messages that ask to forget nothing.
            Triple("Forget the trampoline", "No worries, we'll leave the trampoline.", "No worries, we'll leave the trampoline."),
            Triple("Forget it", "Okay.", "Okay."),
            Triple("I'm allergic to sesame.", "Kia ora.", "Kia ora."),
        )) for (voice in listOf(false, true)) {
            nextCase()
            spoken.clear()
            model(reply)
            send(said, voice, route = RouteResult.FallThrough(input = said))
            assertEquals(expected, shown.last(), said)
            if (voice) assertEquals(words(expected), words(spoken.joinToString(" ").replace("keeorah", "Kia ora", ignoreCase = true)), said)
        }
        // Saved by the model: nothing to deny.
        nextCase()
        contents.clear()
        model("Got it.") { kernelAIToolSet.saveMemory("Kiri is allergic to sesame") }
        send(beside, route = RouteResult.FallThrough(input = beside))
        assertEquals(listOf("Kiri is allergic to sesame"), contents)
        assertFalse("haven't" in shown.last(), "$shown")
        // The next turn, run by the router, says nothing of it.
        nextCase()
        send("Remember my sister lives in Nelson")
        assertFalse("haven't" in shown.last(), "$shown")
    }

    @Test
    fun `an action of the router is never denied, also with brackets or lines in its result`() = runTest(dispatcher) {
        every { skillRegistry.get("play_media") } returns null
        for (result in listOf("Playing Jazz [Live] now.", "Added:\n- milk\n- eggs")) {
            every { skillRegistry.get("run_intent") } returns object : Skill by saveSkill {
                override val name = "run_intent"
                override suspend fun execute(call: SkillCall): SkillResult = SkillResult.Success(result)
            }
            val route = RouteResult.ClassifierMatch(MatchedIntent("play_media", mapOf("query" to "jazz")), 0.95f, needsConfirmation = false)
            assertEquals("Enjoy!", replyTo("Some jazz would be nice", "Enjoy! $leakedTorch", route = route))
            assertEquals(result, replyTo("Some jazz would be nice", leakedTorch, route = route))
        }
    }

    @Test
    fun `after a refused calendar entry a reply that was only a leak says that nothing was added`() = runTest(dispatcher) {
        val reply = replyTo("My dentist visit is on Tuesday at 3", leakedCall) { kernelAIToolSet.runIntent("create_calendar_event", """{"title":"Dentist visit","date":"tuesday","time":"15:00"}""") }
        assertTrue(com.kernel.ai.core.skills.CalendarEventRequest.NOT_ADDED in reply, reply)
    }

    @Test
    fun `an action that ran keeps its confirmation, and a leak is not in the next history`() = runTest(dispatcher) {
        actionsWork()
        assertEquals("Torch on.", replyTo("Turn on the torch", leakedTorch, route = RouteResult.FallThrough(input = "Turn on the torch")) { kernelAIToolSet.runIntent("toggle_flashlight_on", "{}") })
        val history = mutableListOf<String>()
        coEvery { inferenceEngine.updateSystemPrompt(capture(history)) } returns Unit
        replyTo("Maybe a light green", "Good idea. $leakedSave")
        history.clear()
        chat.onInputChanged("It was a good day")
        chat.sendMessage()
        advanceUntilIdle()
        assertTrue("Good idea." in history.last() && "burnt" !in history.last(), history.last().takeLast(300))
    }
}
