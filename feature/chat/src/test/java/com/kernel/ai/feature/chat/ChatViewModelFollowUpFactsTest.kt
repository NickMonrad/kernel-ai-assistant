package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.inference.PersonaMode
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.repository.MemorySearchResult
import io.mockk.coEvery
import io.mockk.every
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3401: which found facts stand in front of a follow-up in the prompt. All names and facts are made up. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelFollowUpFactsTest : ChatViewModelTestFixture() {
    private val sisterFact = MemorySearchResult(id = "1", content = "Barnaby's sister Moe lives in Napier", source = "core", score = 0.27f)
    private val nzFact = MemorySearchResult(
        id = "2", content = "", source = "kiwi", score = 0.32f, term = "COVID-19 (The Team of 5 Million)", definition = "A strict lockdown.",
    )

    @BeforeEach
    fun setUpChat() {
        every { jandalPersona.currentPersonaMode } returns PersonaMode.HALF
        every { jandalPersona.buildGreetingInstruction(any(), any(), any()) } returns "GREETING RULE"
        every { jandalPersona.nzTruths } returns emptyList()
        every { kernelAIToolSet.terminalToolName() } returns null
        coEvery { userProfileRepository.getName() } returns "Barnaby"
        coEvery { ragRepository.getRelevantContext(any(), any(), any(), any(), any(), any()) } answers {
            val keep = arg<((MemorySearchResult) -> Boolean)?>(5) ?: { true }
            listOf(sisterFact, nzFact).filter(keep).joinToString("\n") { "FOUND ${it.content}${it.term}" }
        }
        var ids = 0
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } answers { "m${ids++}" }
    }

    /** The prompts the model gets for [questions]; it answers the first one with [firstReply]. */
    private fun prompts(firstReply: String, vararg questions: String): List<String> {
        val prompts = mutableListOf<String>()
        every { inferenceEngine.generate(capture(prompts)) } answers {
            flowOf(GenerationResult.Token(if (prompts.size == 1) firstReply else "Done."), GenerationResult.Complete(durationMs = 0))
        }
        runTest(dispatcher) {
            val viewModel = createViewModel()
            viewModel.uiState.launchIn(backgroundScope)
            advanceUntilIdle()
            for (question in questions) {
                viewModel.onInputChanged(question)
                viewModel.sendMessage()
                advanceUntilIdle()
            }
        }
        assertEquals(questions.size, prompts.size, prompts.joinToString("\n---\n"))
        return prompts
    }

    @Test
    fun `a follow-up about a writer does not get the fact about the user's sister`() {
        val (first, second) = prompts("Kia ora Barnaby. Jane Austen wrote it.", "Who wrote Pride and Prejudice?", "When was she born?")
        assertTrue("sister Moe" in first, first)
        assertFalse("FOUND" in second, second)
        assertEquals("[System: GREETING RULE]\n\nWhen was she born?", second)
    }

    @Test
    fun `a follow-up about a person who was just named keeps that person's fact only`() {
        val second = prompts("Moe is your sister.", "Who is Moe?", "Where does she work?")[1]
        assertTrue("sister Moe" in second, second)
        assertFalse("COVID-19" in second, second)
    }

    @Test
    fun `a follow-up about what the user can eat gets every found fact and the last exchange`() {
        for (question in listOf("Can I eat it?", "What happens if I eat it?", "When can I take it?", "Can I eat that?")) {
            val (first, second) = prompts("A Spanish rice dish with seafood.", "What is paella?", question)
            assertFalse("[Context: previous exchange]" in first, first)
            assertTrue("sister Moe" in second && "COVID-19" in second, second)
            assertTrue("[Context: previous exchange]\nUser: What is paella?\nJandal: A Spanish rice dish with seafood." in second, second)
        }
    }

    /** On the S21, "Can I eat it?" in a reopened chat was answered with "I'm not sure what it refers to". */
    @Test
    fun `in a reopened chat the same question gets both too`() {
        coEvery { conversationRepository.getMessagesOnce("conv-existing") } returns listOf(
            MessageEntity(id = "old-1", conversationId = "conv-existing", role = "user", content = "What is paella?", thinkingText = null, timestamp = 1),
            MessageEntity(id = "old-2", conversationId = "conv-existing", role = "assistant", content = "A rice dish with seafood.", thinkingText = null, timestamp = 2),
        )
        val prompt = prompts("Done.", "Can I eat it?").single()
        assertTrue("sister Moe" in prompt && "COVID-19" in prompt, prompt)
        assertTrue("[Context: previous exchange]\nUser: What is paella?\nJandal: A rice dish with seafood." in prompt, prompt)
    }

    @Test
    fun `a first question about food has no last exchange to show`() {
        assertFalse("[Context: previous exchange]" in prompts("Yes.", "Is it safe to eat raw eggs?").single())
    }

    @Test
    fun `how do I spell it still gets the last exchange and no found facts`() {
        val second = prompts("A Spanish rice dish with seafood.", "What is paella?", "How do I spell it?")[1]
        assertTrue("[Context: previous exchange]" in second && "seafood" in second, second)
        assertFalse("FOUND" in second, second)
    }

    @Test
    fun `a first question and one that does not point back get every found fact`() {
        for (prompt in prompts("Paris.", "How many people live there?", "Name three birds")) {
            assertTrue("sister Moe" in prompt && "COVID-19" in prompt, prompt)
        }
    }
}
