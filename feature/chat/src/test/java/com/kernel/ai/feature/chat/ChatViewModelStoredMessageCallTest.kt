package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.RecoveryResult
import com.kernel.ai.core.skills.StartedContact
import com.kernel.ai.core.skills.StartedContacts
import com.kernel.ai.core.skills.natives.StoredRequestTurns
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.feature.chat.model.toolCallInfoFromJson
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #2922: the chat summary reads what chat stored. Here chat itself stores the turns, and the summary's rule reads them. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelStoredMessageCallTest : ChatViewModelTestFixture() {

    override val slotFillerManager = SlotFillerManager(IntentContractRegistry())
    private val stored = mutableListOf<MessageEntity>()
    private val leftOutOfIndex = mutableSetOf<String>()
    private var result: SkillResult = SkillResult.Success("SMS composer opened for Stephen Haleworth.")

    @BeforeEach
    fun recordWrites() {
        every { kernelAIToolSet.terminalToolName() } returns null
        fun store(id: String, role: String, text: String, call: String?) {
            stored += MessageEntity(id, "c", role, text, null, stored.size.toLong(), toolCallJson = call)
        }
        coEvery { conversationRepository.addUserMessageMarkingPending(any(), any(), any(), any()) } answers {
            store(secondArg(), "user", thirdArg(), null)
            secondArg<String>()
        }
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } answers {
            store(arg(5), secondArg(), thirdArg(), arg(4))
            arg<String>(5)
        }
        coEvery { conversationRepository.excludeFromIndex(any()) } answers { leftOutOfIndex += firstArg<List<String>>() }
        coEvery { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) } returns ""
        every { skillRegistry.get("run_intent") } returns mockk<Skill>(relaxed = true) {
            every { name } returns "run_intent"
            coEvery { execute(any()) } answers { result }
        }
        listOf("send_sms", "send_email", "make_call").forEach { every { skillRegistry.get(it) } returns null }
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("That sounds lovely."), GenerationResult.Complete(durationMs = 1L))
    }

    /** #3187: a reply may only be told of what was really started. The stored call says nothing of that. */
    private fun assertStarted(vararg intents: String) {
        assertEquals(intents.toList(), stored.flatMap { StartedContacts.of(it.toolCallJson) }.map { it.intent })
        assertEquals(emptyList<StartedContact>(), StartedContacts.notStored())
    }

    /** The user messages that the chat summary reads, after [texts] were sent in one chat. */
    private fun TestScope.summarised(vararg texts: String, router: QuickIntentRouter = realRouter): List<String> {
        val vm = createViewModel(router)
        advanceUntilIdle()
        for (text in texts) {
            vm.onInputChanged(text)
            vm.sendMessage()
            advanceUntilIdle()
        }
        val messages = stored.map { it.copy(indexExcluded = it.id in leftOutOfIndex) }
        assertEquals(texts.toList(), messages.filter { it.role == "user" }.map { it.content })
        val requests = StoredRequestTurns().find(messages)
        return messages.filter { it.role == "user" && it.id !in requests }.map { it.content }
    }

    @Test
    fun `the words of a routed text stay out, the facts after it stay in`() = runTest(dispatcher) {
        val facts = arrayOf("I started a pottery class on Thursdays", "What should I make first in the pottery class?", "I have a small kiln in the garage")

        assertEquals(facts.toList(), summarised("Text Stephen Haleworth I'm running late", *facts))
        assertNull(toolCallInfoFromJson(stored[1].toolCallJson), "the chat shows no card for the text")
        assertStarted("send_sms")
        assertEquals(listOf(null, null, null), stored.filter { it.role == "assistant" }.drop(1).map { it.toolCallJson })
    }

    @Test
    fun `the words stay out when the text failed`() = runTest(dispatcher) {
        result = SkillResult.Failure("send_sms", "I couldn't find Stephen Haleworth in your contacts.")
        assertEquals(emptyList<String>(), summarised("Text Stephen Haleworth I'm running late"))
        assertStarted()
    }

    @Test
    fun `the words stay out when the app asks for a part of the message`() = runTest(dispatcher) {
        assertEquals(emptyList<String>(), summarised("Send a text to Stephen Haleworth", "I'm running late"))
    }

    @Test
    fun `the words of an email stay out while the app asks for the rest`() = runTest(dispatcher) {
        assertEquals(emptyList<String>(), summarised("Email Tom I'm sick today", "I'm sick"))
        assertStarted()
    }

    @Test
    fun `the words of an email stay out as answers`() = runTest(dispatcher) {
        result = SkillResult.Success("Email composer opened to tom@example.com.")
        assertEquals(emptyList<String>(), summarised("Email Tom", "I'm sick", "I won't be in today"))
    }

    @Test
    fun `the words stay out when the app offers to send them`() = runTest(dispatcher) {
        val text = "let Sarah know I'm running late"
        every { intentRecoveryOrchestrator.recover(any(), any(), any()) } returns RecoveryResult.AskConfirmation(
            intentName = "send_sms",
            params = mapOf("contact" to "Sarah", "message" to "I'm running late"),
            message = "Shall I send a message to Sarah?",
        )
        val router = mockk<QuickIntentRouter>(relaxed = true) {
            every { route(any()) } answers {
                QuickIntentRouter.RouteResult.FallThrough(firstArg(), QuickIntentRouter.MatchedIntent("send_sms", emptyMap()), 0.7f)
            }
        }
        assertEquals(emptyList<String>(), summarised(text, router = router))
        assertStarted()
    }

    @Test
    fun `a call stays out`() = runTest(dispatcher) {
        result = SkillResult.Success("Calling Stephen Haleworth")
        assertEquals(emptyList<String>(), summarised("Call Stephen Haleworth"))
        assertStarted("make_call")
    }
}
