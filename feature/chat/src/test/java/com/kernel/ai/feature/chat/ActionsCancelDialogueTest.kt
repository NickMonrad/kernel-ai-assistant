package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.memory.dao.QuickActionDao
import com.kernel.ai.core.memory.entity.QuickActionEntity
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.voice.NO_SPEECH_WINDOW_EXHAUSTED
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceSpeakRequest
import androidx.lifecycle.viewModelScope
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3421: whole dialogues in Quick Actions, typed and by voice, with the real router and intent handler. What counts is which alarms are left. */
@OptIn(ExperimentalCoroutinesApi::class)
class ActionsCancelDialogueTest {

    private val dispatcher = StandardTestDispatcher()
    private val table = ClockTable()
    private val heard = MutableSharedFlow<VoiceInputEvent>()
    private val spoken = MutableSharedFlow<VoiceOutputEvent>()
    private val said = mutableListOf<String>()
    private val stored = mutableListOf<QuickActionEntity>()
    private val voiceInput: VoiceInputController = mockk(relaxed = true)
    private val voiceOutput: VoiceOutputController = mockk(relaxed = true)
    private val preferences: VoiceOutputPreferences = mockk(relaxed = true)
    private val registry: SkillRegistry = mockk()
    private val dao: QuickActionDao = mockk()
    private val spokenResponses = MutableStateFlow(true)
    private var micOpened = 0
    private lateinit var actions: ActionsViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        LockedActionGate.install(locked = { false }, optIn = { false })
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0
        every { dao.observeAll() } returns flowOf(emptyList())
        coEvery { dao.insert(capture(stored)) } just Runs
        every { voiceInput.events } returns heard
        every { voiceInput.notices } returns MutableSharedFlow(replay = 1)
        coEvery { voiceInput.startListening(any()) } answers {
            micOpened++
            VoiceInputStartResult.Started(1L)
        }
        every { voiceOutput.events } returns spoken
        coEvery { voiceOutput.speak(any()) } coAnswers {
            said += firstArg<VoiceSpeakRequest>().text
            VoiceOutputResult.Spoken
        }
        every { preferences.spokenResponsesEnabled } returns spokenResponses
        every { preferences.placeDidYouMeanEnabled } returns flowOf(false)
        every { registry.get(any()) } answers { table.skill.takeIf { firstArg<String>() == "run_intent" } }
        open()
    }

    private fun open() {
        if (::actions.isInitialized) actions.viewModelScope.cancel()
        actions = ActionsViewModel(
            quickIntentRouter = QuickIntentRouter(intentContractRegistry = IntentContractRegistry()),
            slotValidationRegistry = SlotValidationRegistry(),
            skillRegistry = registry,
            quickActionDao = dao,
            speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(mockk(relaxed = true)),
            voiceInputController = voiceInput,
            voiceOutputController = voiceOutput,
            voiceOutputPreferences = preferences,
            startListeningCuePlayer = mockk(relaxed = true),
            voiceInputPreferences = mockk(relaxed = true),
            kokoroBackgroundWarmUp = mockk(relaxed = true),
            savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )
        table.alarms.clear()
        table.timers.clear()
        table.ran.clear()
        table.skipped.clear()
        stored.clear()
        table.alarm("six", 6, "Clinic")
        table.alarm("gym", 7, "Gym")
        said.clear()
    }

    @AfterEach
    fun tearDown() {
        LockedActionGate.install(locked = { false }, optIn = { false })
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
    }

    private fun TestScope.say(text: String, mode: InputMode = InputMode.Text) {
        if (actions.pendingSlot.value == null) actions.executeAction(text, mode) else actions.onSlotReply(text, mode)
        advanceTimeBy(1_000)
    }

    @Test
    fun `plain answers`() = runTest(dispatcher) {
        for (yes in listOf("um yes", "yes cancel that", "yes cancel the 6am alarm", "go on then", "yes the clinic one")) {
            open()
            say("I don't need the alarm for 6am")
            say(yes)
            assertEquals(setOf("gym"), table.ids(), yes)
        }
        for (unclear in listOf("no cancel it", "ok thanks", "hang on", "the other one")) {
            open()
            say("I don't need the alarm for 6am")
            repeat(2) {
                say(unclear)
                assertNotNull(actions.pendingSlot.value, unclear)
            }
            say(unclear)
            assertNull(actions.pendingSlot.value)
            assertEquals(setOf("six", "gym"), table.ids(), unclear)
            assertEquals("OK, I haven't cancelled it. Your alarm is still on.", stored.last().resultText)
        }
    }

    @Test
    fun `only tomorrow's ring of a daily alarm is skipped`() = runTest(dispatcher) {
        for (reply in listOf("just cancel tomorrow's alarm", "yes just tomorrow's alarm", "yes cancel the one for tomorrow")) {
            open()
            table.alarms.clear()
            table.alarm("daily", 6, isDaily = true)
            say("I don't need the alarm for 6am")
            say(reply)
            assertEquals(listOf("daily"), table.skipped, reply)
            assertEquals(setOf("daily"), table.ids(), reply)
        }
    }

    @Test
    fun `a dropped question first says that the alarm is still on`() = runTest(dispatcher) {
        for (reply in listOf("yes and set one for 7", "yes cancel the 7am alarm", "make it 7", "turn it off tomorrow")) {
            open()
            say("I don't need the alarm for 6am")
            say(reply)
            assertTrue("six" in table.ids(), reply)
            assertTrue(stored.first { "haven't cancelled" in it.resultText }.resultText.endsWith(" alarm, so it's still on."), "$reply: ${stored.map { it.resultText }}")
        }
        open()
        say("I don't need the alarm for 6am")
        say("what's the capital of France")
        assertTrue(stored.none { "still on" in it.resultText })
    }

    @Test
    fun `which timer`() = runTest(dispatcher) {
        for ((reply, left) in listOf("keep the 5 minute one" to 2, "pause the 5 minute timer" to 2, "set a timer for 5 minutes" to 2, "the 5 minute one" to 1, "both" to 0)) {
            open()
            table.timer("five", null, 5)
            table.timer("pasta", "pasta", 10)
            say("I don't need the timers")
            say(reply)
            assertEquals(left, table.timers.size, reply)
            assertEquals(2, table.alarms.size, reply)
        }
    }

    private suspend fun TestScope.hear(text: String) {
        heard.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.SlotReply, text, captureSessionId = 1L))
        runCurrent()
        advanceTimeBy(1_000)
    }

    private suspend fun TestScope.silence() {
        heard.emit(VoiceInputEvent.Error(VoiceCaptureMode.SlotReply, "No speech heard. Try again.", captureSessionId = 1L, category = NO_SPEECH_WINDOW_EXHAUSTED))
        runCurrent()
        advanceTimeBy(1_000)
    }

    private suspend fun TestScope.spokenThenMic() {
        val before = micOpened
        spoken.emit(VoiceOutputEvent.SpeakingStarted(said.last()))
        runCurrent()
        spoken.emit(VoiceOutputEvent.SpeakingStopped)
        runCurrent()
        advanceTimeBy(300)
        assertEquals(before, micOpened)
        advanceTimeBy(100)
        assertEquals(before + 1, micOpened)
    }

    private suspend fun TestScope.askByVoice() {
        open()
        runCurrent()
        say("I don't need the alarm for 6am", InputMode.Voice)
        assertTrue(said.last().endsWith("Shall I cancel it?"), said.toString())
        spokenThenMic()
    }

    @Test
    fun `cancel it counts at once and after a silent re-ask`() = runTest(dispatcher) {
        askByVoice()
        hear("cancel it")
        assertEquals(setOf("gym"), table.ids())
        askByVoice()
        silence()
        spokenThenMic()
        hear("yes cancel it")
        assertEquals(setOf("gym"), table.ids())
    }

    @Test
    fun `that the alarm is still on is spoken before the reply, once`() = runTest(dispatcher) {
        coEvery { voiceOutput.openStreamingSession(any()) } returns mockk(relaxed = true) {
            coEvery { append(any(), any()) } coAnswers {
                said += firstArg<String>()
                VoiceOutputResult.Spoken
            }
        }
        askByVoice()
        hear("yes cancel the gym alarm")
        assertEquals(setOf("six"), table.ids())
        val reply = said.drop(1).joinToString(" ")
        assertTrue(reply.startsWith("I haven't cancelled your ") && "so it's still on. Cancelled" in reply, said.toString())
        say("I don't need the alarm for 6am", InputMode.Voice)
        assertFalse("haven't cancelled" in said.last(), said.last())
        open()
        say("I don't need the alarm for 6am")
        say("yes cancel the gym alarm")
        say("I don't need the alarm for 6am", InputMode.Voice)
        assertFalse("haven't cancelled" in said.last(), said.last())
    }

    @Test
    fun `the end of the question about tomorrow is an echo`() = runTest(dispatcher) {
        open()
        table.alarms.clear()
        table.alarm("daily", 6, isDaily = true)
        say("I don't need my alarm tomorrow", InputMode.Voice)
        assertTrue(said.last().endsWith("Shall I skip it just for tomorrow?"), said.toString())
        spokenThenMic()
        hear("just for tomorrow")
        assertEquals(emptyList<String>(), table.skipped)
        spokenThenMic()
        hear("yes")
        assertEquals(listOf("daily"), table.skipped)
    }

    @Test
    fun `a spoken skip it skips tomorrow`() = runTest(dispatcher) {
        for (yes in listOf("skip it", "yes, skip it", "skip that")) {
            open()
            table.alarms.clear()
            table.alarm("daily", 6, isDaily = true)
            say("I don't need my alarm tomorrow", InputMode.Voice)
            spokenThenMic()
            hear(yes)
            assertEquals(listOf("daily"), table.skipped, yes)
            assertEquals(setOf("daily"), table.ids(), yes)
        }
    }

    @Test
    fun `an echo and thanks that nobody said cancel nothing`() = runTest(dispatcher) {
        for (noise in listOf("shall I cancel it", "Okay. Thank you.", "ok thanks", "thank you")) {
            askByVoice()
            hear(noise)
            assertEquals(setOf("six", "gym"), table.ids(), noise)
            assertNotNull(actions.pendingSlot.value, noise)
        }
    }

    @Test
    fun `a silent re-ask on a locked phone says no name`() = runTest(dispatcher) {
        askByVoice()
        assertTrue("Clinic" in said.last())
        LockedActionGate.install(locked = { true }, optIn = { false })
        silence()
        assertFalse("Clinic" in said.last(), said.last())
        assertFalse("Clinic" in actions.pendingSlot.value!!.request.promptMessage)
        assertTrue(said.last().startsWith("Sorry, I didn't catch that. You have an alarm for"), said.last())
    }
}
