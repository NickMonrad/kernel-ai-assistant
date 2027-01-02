package com.kernel.ai.feature.chat

import androidx.lifecycle.SavedStateHandle
import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.intent.LockedActionReplies
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3389: a follow-up said to "Hey Jandal" goes on in the last chat, on the route that ChatScreen uses. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelCarryOnTest : ChatViewModelTestFixture() {

    private val clock = TestClock()
    private val file = MemoryExchangeFile()
    private val exchanges = exchangeStore(CoroutineScope(dispatcher), clock, file)
    override val carryOnChat = CarryOnChat(exchanges, conversationRepository, mealPlanSessionRepository)

    private var lockedNow = false
    private var optInNow = false
    private val installed = mutableListOf<String>()
    private val asked = mutableListOf<String>()
    private val replies = mutableListOf<String>()
    private val speech = MutableSharedFlow<VoiceOutputEvent>()

    @BeforeEach
    override fun setUp() {
        super.setUp()
        LockedActionGate.install(locked = { lockedNow }, optIn = { optInNow })
        LockedActionGate.beginTurn(null)
        coEvery { inferenceEngine.updateSystemPrompt(capture(installed)) } just runs
        coEvery { userProfileRepository.get() } returns "PROFILE_LINE"
        coEvery { conversationRepository.createConversation() } returns NEW_CHAT
        coEvery { conversationRepository.getMessagesOnce(CHAT) } returns history("tell me a soup recipe", "Try SOUP_OF_LENTILS.")
        coEvery { conversationRepository.addMessage(any(), "assistant", any(), any(), any(), any()) } answers {
            replies += thirdArg<String>()
            "assistant-${replies.size}"
        }
        coEvery { conversationRepository.addMessage(any(), "user", any(), any(), any(), any()) } returns "user-msg"
        every { inferenceEngine.generate(any()) } answers {
            asked += firstArg<String>()
            flowOf(GenerationResult.Token("Here you go."), GenerationResult.Complete(durationMs = 1L, contextTokenCount = 1000))
        }
        every { voiceOutputController.events } returns speech
        // No tool ran: the real toolset returns null here. A relaxed mock would invent one.
        every { kernelAIToolSet.terminalToolName() } returns null
        every { kernelAIToolSet.terminalToolResult() } returns null
        every { kernelAIToolSet.terminalToolSpokenSummary() } returns null
        every { kernelAIToolSet.terminalToolPresentation() } returns null
        every { kernelAIToolSet.lastToolCapabilityRequired() } returns null
    }

    @AfterEach
    override fun tearDown() {
        LockedActionGate.install(locked = { false }, optIn = { false })
        LockedActionGate.cancelPending()
        super.tearDown()
    }

    private fun history(vararg turns: String) = turns.mapIndexed { i, text ->
        MessageEntity(
            id = "m$i", conversationId = CHAT, role = if (i % 2 == 0) "user" else "assistant", content = text,
            thinkingText = null, timestamp = i.toLong(),
        )
    }

    private fun toModel(): QuickIntentRouter = mockk<QuickIntentRouter>(relaxed = true).also { router ->
        every { router.route(any()) } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }
        every { router.routePayload(any(), any()) } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }
        every { router.isEmergencyCall(any(), any()) } returns false
    }

    private fun carriedState(query: String, carryOn: Boolean = true) =
        SavedStateHandle(mapOf("conversationId" to CHAT, "initialQuery" to query, "carryOn" to carryOn))

    private fun TestScope.open(query: String, state: SavedStateHandle = carriedState(query), speak: Boolean = false): ChatViewModel {
        val vm = createViewModel(router = toModel(), savedState = state)
        advanceUntilIdle()
        vm.submitInitialQueryIfNeeded(query, speakResponse = speak)
        advanceUntilIdle()
        return vm
    }

    /** The last exchange was in [CHAT]: locked or not, and with a question before an action or not. */
    private suspend fun lastExchange(personal: Boolean = true, openYesNo: Boolean = false) {
        val turn = exchanges.turnStarted(CHAT, isNewChat = true, personalAllowed = personal)
        exchanges.turnEnded(CHAT, turn, openYesNo, stillSpeaking = false)
    }

    @Test
    fun `the follow-up is asked with the history of the chat, after one rebuild`() = runTest(dispatcher) {
        lastExchange()
        open("make it vegan")

        assertEquals(1, asked.size)
        assertEquals(1, installed.size, "each rebuild costs seconds on a phone (#1920)")
        coVerify(exactly = 0) { inferenceEngine.resetConversation() }
        assertTrue(installed.single().contains("SOUP_OF_LENTILS"))
        coVerify(exactly = 0) { conversationRepository.createConversation() }
    }

    @Test
    fun `the same words twice both get an answer`() = runTest(dispatcher) {
        lastExchange()
        coEvery { conversationRepository.getMessagesOnce(CHAT) } returns history("tell me a joke", "One.", "another one", "Two.")
        open("another one")
        assertEquals(1, asked.size)
    }

    @Test
    fun `the follow-up runs once when the screen is restored`() = runTest(dispatcher) {
        lastExchange()
        val state = carriedState("another one")
        open("another one", state)
        open("another one", state)
        assertEquals(1, asked.size)
    }

    @Test
    fun `a screen restored from before the submit does not ask again when the words are already saved (#1467)`() = runTest(dispatcher) {
        lastExchange()
        val before = history("tell me a joke", "One.", "another one", "Two.")
        coEvery { conversationRepository.getMessagesOnce(CHAT) } returns before
        val state = carriedState("another one")
        createViewModel(router = toModel(), savedState = state)
        advanceUntilIdle()
        val snapshot = state.keys().associateWith { state.get<Any?>(it) }

        coEvery { conversationRepository.getMessagesOnce(CHAT) } returns
            before + MessageEntity(id = "m9", conversationId = CHAT, role = "user", content = "another one", thinkingText = null, timestamp = 9L)
        open("another one", SavedStateHandle(snapshot))
        assertEquals(0, asked.size)
    }

    @Test
    fun `locked with the setting off, a chat said only while locked keeps its history and stays without the profile`() = runTest(dispatcher) {
        lockedNow = true
        lastExchange(personal = false)
        open("make it vegan")

        assertEquals(1, asked.size)
        assertTrue(installed.last().contains("SOUP_OF_LENTILS"))
        assertFalse(installed.last().contains("PROFILE_LINE"))
        assertTrue(exchanges.isAllLocked(CHAT))
    }

    @Test
    fun `locked with the setting off, a chat with an unlocked turn is not opened`() = runTest(dispatcher) {
        lastExchange(personal = true)
        lockedNow = true // after Actions chose this chat
        open("what did I just ask")

        coVerify(exactly = 1) { conversationRepository.createConversation() }
        coVerify(exactly = 0) { conversationRepository.getMessagesOnce(CHAT) }
        assertEquals(1, asked.size)
        assertFalse((installed + asked).any { it.contains("SOUP_OF_LENTILS") || it.contains("PROFILE_LINE") })
        assertEquals(NEW_CHAT, exchanges.last()?.chatId)
    }

    @Test
    fun `locked with the setting on, a chat with an unlocked turn goes on`() = runTest(dispatcher) {
        lastExchange(personal = true)
        lockedNow = true
        optInNow = true
        open("make it vegan")
        assertTrue(installed.last().contains("SOUP_OF_LENTILS"))
    }

    @Test
    fun `a locked turn in an open chat gets no earlier words, also not for a word like that`() = runTest(dispatcher) {
        val vm = createViewModel(router = toModel())
        coEvery { conversationRepository.getMessagesOnce(any()) } returns history("my code word is", "SOUP_OF_LENTILS")
        advanceUntilIdle()
        lockedNow = true
        vm.onInputChanged("save that")
        vm.sendMessage()
        advanceUntilIdle()
        assertEquals(1, asked.size)
        assertFalse(asked.single().contains("SOUP_OF_LENTILS"))
        assertFalse(installed.last().contains("SOUP_OF_LENTILS"))
    }

    @Test
    fun `a screen restored while locked stays in its chat`() = runTest(dispatcher) {
        lastExchange()
        val state = carriedState("make it vegan")
        open("make it vegan", state)
        lockedNow = true
        createViewModel(router = toModel(), savedState = state)
        advanceUntilIdle()
        coVerify(exactly = 0) { conversationRepository.createConversation() }
    }

    @Test
    fun `a chat deleted or archived in between is a new chat`() = runTest(dispatcher) {
        lastExchange()
        coEvery { conversationRepository.getConversation(CHAT) } returns null
        open("make it vegan")
        coVerify(exactly = 1) { conversationRepository.createConversation() }
        coVerify(exactly = 0) { conversationRepository.addMessage(CHAT, any(), any(), any(), any(), any()) }

        coEvery { conversationRepository.getConversation(CHAT) } returns
            ConversationEntity(id = CHAT, title = null, createdAt = 1L, updatedAt = 1L, archivedAt = 2L)
        open("make it vegan")
        coVerify(exactly = 2) { conversationRepository.createConversation() }
    }

    @Test
    fun `a bare yes to a question that closed with its screen runs nothing and does not reach the model`() = runTest(dispatcher) {
        lastExchange(openYesNo = true)
        open("yes")
        assertEquals(listOf(LockedActionReplies.LAPSED), replies)
        assertTrue(asked.isEmpty())
        assertFalse(exchanges.hasOpenYesNo(CHAT), "the question is answered")
    }

    @Test
    fun `a bare no to a question that closed with its screen gets its fixed line`() = runTest(dispatcher) {
        lastExchange(openYesNo = true)
        open("no")
        assertEquals(listOf(LockedActionReplies.CANCELLED), replies)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `a question before an action is noted at the end of its turn, and its yes in the same screen still works`() = runTest(dispatcher) {
        val router = toModel()
        every { router.route("lights please") } returns QuickIntentRouter.RouteResult.ClassifierMatch(
            QuickIntentRouter.MatchedIntent("toggle_flashlight_on", emptyMap()), confidence = 0.8f, needsConfirmation = true,
        )
        val vm = createViewModel(router = router, conversationId = CHAT)
        advanceUntilIdle()
        vm.onInputChanged("lights please")
        vm.sendMessage()
        advanceUntilIdle()
        assertTrue(exchanges.hasOpenYesNo(CHAT))
        assertEquals(true, file.saved?.openYesNo)

        vm.onInputChanged("yes")
        vm.sendMessage()
        advanceUntilIdle()
        assertFalse(replies.contains(LockedActionReplies.LAPSED))
        assertFalse(exchanges.hasOpenYesNo(CHAT))
    }

    @Test
    fun `a bare yes or no counts with punctuation and in all the router's words`() = runTest(dispatcher) {
        val yes = listOf("Yes, please.", "okay.", "Sure!", "Go ahead.", "confirm")
        val no = listOf("nah", "No, thanks.", "Yeah, nah.", "don’t")
        for (words in yes + no) {
            lastExchange(openYesNo = true)
            open(words)
        }
        assertEquals(yes.map { LockedActionReplies.LAPSED } + no.map { LockedActionReplies.CANCELLED }, replies)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `a yes with more words is not a bare yes`() = runTest(dispatcher) {
        for (words in listOf("Yes, and add milk", "no, make it Tuesday")) {
            lastExchange(openYesNo = true)
            open(words)
        }
        assertEquals(2, asked.size)
    }

    @Test
    fun `an open question for a detail ends when the chat on the screen is old`() = runTest(dispatcher) {
        lastExchange()
        clock.nowMs += 2 * 60_000
        open("call mum")
        io.mockk.verify(exactly = 0) { slotFillerManager.dropPending(CHAT) }

        clock.nowMs += 4 * 60_000
        open("how do I poach an egg")
        io.mockk.verify(exactly = 1) { slotFillerManager.dropPending(CHAT) }
    }

    @Test
    fun `other words after an open question, and a yes to the model's own question, go to the model`() = runTest(dispatcher) {
        lastExchange(openYesNo = true)
        open("what about tomorrow")
        lastExchange(openYesNo = false)
        open("yes")
        assertEquals(2, asked.size)
    }

    @Test
    fun `an answer for an existing chat without carry on is still a command of its own (#2673, #1190)`() = runTest(dispatcher) {
        open("make it vegan", carriedState("make it vegan", carryOn = false))
        assertEquals(1, asked.size)
        assertFalse(installed.any { it.contains("SOUP_OF_LENTILS") })
    }

    @Test
    fun `a typed chat is the last exchange and is not safe for a locked phone`() = runTest(dispatcher) {
        val vm = createViewModel(router = toModel(), conversationId = CHAT)
        advanceUntilIdle()
        vm.onInputChanged("tell me more")
        vm.sendMessage()
        advanceUntilIdle()
        assertEquals(CHAT, file.saved?.chatId)
        assertEquals(false, file.saved?.allLocked)
    }

    @Test
    fun `a new chat asked while locked is safe to go on`() = runTest(dispatcher) {
        lockedNow = true
        open("tell me a soup recipe", SavedStateHandle(mapOf("initialQuery" to "tell me a soup recipe", "minimalContext" to true)))
        assertEquals(NEW_CHAT, file.saved?.chatId)
        assertEquals(true, file.saved?.allLocked)
    }

    @Test
    fun `the 3 minutes start when the spoken answer stops`() = runTest(dispatcher) {
        spokenResponsesEnabled.value = true
        every { voiceOutputPreferences.autoSpeak } returns MutableStateFlow(true)
        coEvery { voiceOutputController.speak(any()) } returns VoiceOutputResult.Spoken
        coEvery { voiceOutputController.openStreamingSession(any()) } returns voiceStreamingSession
        coEvery { voiceStreamingSession.append(any(), any()) } returns VoiceOutputResult.Spoken
        lastExchange()
        open("tell me a long story", speak = true)

        clock.nowMs += 4 * 60_000
        assertTrue(exchanges.isRecent(exchanges.last()!!), "still speaking")
        speech.emit(VoiceOutputEvent.SpeakingStopped)
        advanceUntilIdle()
        clock.nowMs += 2 * 60_000
        assertTrue(exchanges.isRecent(exchanges.last()!!))
        clock.nowMs += 2 * 60_000
        assertFalse(exchanges.isRecent(exchanges.last()!!))
    }

    @Test
    fun `only a chat on the screen is noted for a spoken command`() = runTest(dispatcher) {
        val vm = createViewModel(router = toModel(), conversationId = CHAT)
        vm.onScreenResumed()
        advanceUntilIdle()
        exchanges.noteChatAtRequest(spoken = true)
        assertEquals(CHAT, exchanges.takeChatAtRequest())
        vm.onScreenStopped(screenOff = false)
        exchanges.noteChatAtRequest(spoken = true)
        assertEquals(null, exchanges.takeChatAtRequest())
    }

    private companion object {
        const val CHAT = "chat-a"
        const val NEW_CHAT = "chat-new"
    }
}
