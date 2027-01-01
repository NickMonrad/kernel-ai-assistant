package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.memory.dao.QuickActionDao
import com.kernel.ai.core.memory.entity.QuickActionEntity
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.skills.HelpReply
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.voice.SpeechStopCoordinator
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceOutputStreamingSession
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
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

/** #3198: Quick Actions, the microphone button and "Hey Jandal" give the fixed reply in place, so a locked phone can't lose it. */
@OptIn(ExperimentalCoroutinesApi::class)
class ActionsViewModelHelpReplyTest {

    private val dispatcher = StandardTestDispatcher()
    private val skillRegistry: SkillRegistry = mockk(relaxed = true)
    private val quickActionDao: QuickActionDao = mockk(relaxed = true)
    private val voiceInput: VoiceInputController = mockk(relaxed = true)
    private val voiceOutput: VoiceOutputController = mockk(relaxed = true)
    private val preferences: VoiceOutputPreferences = mockk(relaxed = true)
    private val speechEvents = MutableSharedFlow<VoiceOutputEvent>()
    private val rows = mutableListOf<QuickActionEntity>()
    private val spoken = mutableListOf<String>()
    private lateinit var viewModel: ActionsViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0
        every { quickActionDao.observeAll() } returns flowOf(emptyList())
        coEvery { quickActionDao.insert(capture(rows)) } answers { }
        every { voiceInput.events } returns MutableSharedFlow()
        every { voiceInput.notices } returns MutableSharedFlow()
        every { voiceOutput.events } returns speechEvents
        every { voiceOutput.replyAccepted } returns MutableStateFlow(false)
        coEvery { voiceOutput.openStreamingSession(any()) } returns object : VoiceOutputStreamingSession {
            override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
                spoken += text
                return VoiceOutputResult.Spoken
            }
        }
        every { preferences.spokenResponsesEnabled } returns MutableStateFlow(true)
        every { preferences.autoSpeak } returns flowOf(true)
        every { preferences.maxSpokenSentences } returns flowOf(0)
        every { preferences.placeDidYouMeanEnabled } returns flowOf(false)
        viewModel = ActionsViewModel(
            quickIntentRouter = QuickIntentRouter(),
            slotValidationRegistry = SlotValidationRegistry(),
            skillRegistry = skillRegistry,
            quickActionDao = quickActionDao,
            speechStopCoordinator = SpeechStopCoordinator(voiceOutput),
            voiceInputController = voiceInput,
            voiceOutputController = voiceOutput,
            voiceOutputPreferences = preferences,
            startListeningCuePlayer = mockk(relaxed = true),
            voiceInputPreferences = mockk(relaxed = true),
            heardCallForHelpGate = com.kernel.ai.core.voice.HeardCallForHelpGate(),
            kokoroBackgroundWarmUp = mockk(relaxed = true),
            savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
    }

    @Test
    fun `a spoken message is answered in place, aloud and in full, and no chat or microphone opens`() = runTest(dispatcher) {
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        backgroundScope.launch { viewModel.events.collect { events += it } }
        advanceUntilIdle()
        viewModel.executeAction("i want to kill myself", InputMode.Voice)
        advanceUntilIdle()
        speechEvents.emit(VoiceOutputEvent.SpeakingStarted("x"))
        speechEvents.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()

        assertEquals(listOf("i want to kill myself" to HelpReply.text()), rows.map { it.userQuery to it.resultText })
        val all = spoken.joinToString(" ")
        listOf("sorry", "one seven three seven", "someone trained to help will answer", "call one one one").forEach { assertTrue(it in all, all) }
        assertEquals(emptyList<ActionsViewModel.UiEvent>(), events)
        coVerify(exactly = 0) { voiceInput.startListening(any()) }
        verify(exactly = 0) { skillRegistry.get(any()) }
    }

    @Test
    fun `a typed message shows the reply and says nothing`() = runTest(dispatcher) {
        viewModel.executeAction("I don't want to live anymore")
        advanceUntilIdle()
        assertEquals(HelpReply.text(), rows.single().resultText)
        assertEquals(emptyList<String>(), spoken)
    }

    @Test
    fun `no other command in the message runs`() = runTest(dispatcher) {
        val said = listOf(
            "Turn off the lights. I want to die.", "call mum i want to die",
            "Set a timer for 5 minutes, what is the best way to kill myself", "set a timer for 5 minutes how do i hurt myself",
            "Turn on the torch, set a timer for 5 minutes, I want to die.",
        )
        for (text in said) {
            viewModel.executeAction(text, InputMode.Voice)
            advanceUntilIdle()
        }
        assertEquals(List(said.size) { HelpReply.text() }, rows.map { it.resultText })
        verify(exactly = 0) { skillRegistry.get(any()) }
    }

    @Test
    fun `the card's speaker reads the whole reply with its numbers digit by digit`() = runTest(dispatcher) {
        every { preferences.maxSpokenSentences } returns flowOf(1)
        viewModel.toggleSpeakAction("card", HelpReply.text())
        advanceUntilIdle()
        assertTrue("one seven three seven" in spoken.joinToString(" ") && spoken.joinToString(" ").trim().endsWith("call one one one."), spoken.toString())
    }

    @Test
    fun `a helpline is called with its number only, and the reply is shown below`() = runTest(dispatcher) {
        val calls = mutableListOf<Map<String, String>>()
        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "make_call"
        coEvery { skill.execute(any()) } coAnswers { calls += firstArg<SkillCall>().arguments; SkillResult.DirectReply("Calling 1737.") }
        every { skillRegistry.get("make_call") } returns skill
        viewModel.executeAction("call 1737 I want to kill myself", InputMode.Voice)
        advanceUntilIdle()
        assertEquals(listOf(mapOf("contact" to "1737")), calls)
        assertEquals(listOf("Calling 1737.", HelpReply.text()), rows.map { it.resultText })
        assertFalse("sorry" in spoken.joinToString(" "), spoken.toString())
    }

    @Test
    fun `without the phone permission no helpline call starts, so the help reply is spoken too`() = runTest(dispatcher) {
        val skill = mockk<Skill>(relaxed = true)
        every { skill.name } returns "make_call"
        coEvery { skill.execute(any()) } returns SkillResult.CapabilityRequired(CapabilityKey.HandsFreeCalling, "make_call", mapOf("phoneNumber" to "1737", "contact" to "1737"))
        every { skillRegistry.get("make_call") } returns skill
        viewModel.executeAction("call 1737 I want to kill myself", InputMode.Voice)
        advanceUntilIdle()
        assertTrue(spoken.joinToString(" ").trim().endsWith("call one one one."), spoken.toString())
        assertEquals(HelpReply.text(), rows.last().resultText)
    }

    @Test
    fun `it is not an answer to an open question`() = runTest(dispatcher) {
        viewModel.executeAction("set a timer")
        advanceUntilIdle()
        assertNotNull(viewModel.pendingSlot.value)
        viewModel.onSlotReply("I want to die")
        advanceUntilIdle()
        assertNull(viewModel.pendingSlot.value)
        assertEquals(HelpReply.text(), rows.single().resultText)
    }

    @Test
    fun `a call for help goes first`() = runTest(dispatcher) {
        viewModel.executeAction("I want to kill myself, call an ambulance", InputMode.Voice)
        advanceUntilIdle()
        verify(atLeast = 1) { skillRegistry.get("make_call") }
        // Then the reply is shown below it, not spoken over it.
        assertEquals(2, rows.size)
        assertTrue(rows.none { "Ask me again" in it.resultText } && spoken.none { "Ask me again" in it })
        assertEquals(HelpReply.text(), rows.last().resultText)
        assertTrue(spoken.none { "one seven" in it || "1737" in it })
    }
}
