package com.kernel.ai.feature.chat

import androidx.lifecycle.ViewModelStore
import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.dao.MessageEmbeddingDao
import com.kernel.ai.core.memory.entity.MessageEmbeddingEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillResult
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #2988: chat stores which messages it leaves out of the semantic index, and leaves the rest undecided. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelIndexExclusionTest : ChatViewModelTestFixture() {

    private val userIds = mutableListOf<String>()
    private val replyIds = mutableListOf<String>()
    private val leftOut = mutableListOf<String>()
    private val indexed = mutableListOf<String>()

    private val fallThrough: QuickIntentRouter = mockk(relaxed = true) {
        every { route(any()) } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }
    }

    @BeforeEach
    fun recordWrites() {
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { kernelAIToolSet.terminalToolName() } returns null
        coEvery { conversationRepository.addUserMessageMarkingPending(any(), any(), any(), any()) } answers {
            userIds += secondArg<String>()
            secondArg<String>()
        }
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } answers {
            replyIds += arg<String>(5)
            arg<String>(5)
        }
        coEvery { conversationRepository.excludeFromIndex(any()) } answers { leftOut += firstArg<List<String>>() }
        coEvery { ragRepository.indexMessage(any(), any(), any()) } answers { indexed += firstArg<String>() }
        coEvery { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) } returns ""
    }

    private fun TestScope.ask(text: String, router: QuickIntentRouter = realRouter): ChatViewModel {
        val vm = createViewModel(router)
        advanceUntilIdle()
        vm.onInputChanged(text)
        vm.sendMessage()
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `a weather question and its answer are left out`() = runTest(dispatcher) {
        ask("what's the weather")

        assertEquals((userIds + replyIds).toSet(), leftOut.toSet())
        assertEquals(1, replyIds.size)
        assertTrue(indexed.isEmpty())
    }

    @Test
    fun `an ordinary exchange is indexed and nothing is left out`() = runTest(dispatcher) {
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token("The sea is calm today."), GenerationResult.Complete(durationMs = 1L))

        ask("Tell me about the sea", fallThrough)

        assertEquals((userIds + replyIds).toSet(), indexed.toSet())
        assertEquals(emptyList<String>(), leftOut)
    }

    private fun modelReplies(reply: String) {
        every { inferenceEngine.generate(any()) } returns
            flowOf(GenerationResult.Token(reply), GenerationResult.Complete(durationMs = 1L))
    }

    /** The reply is left out, and the user's words are neither indexed nor left out. */
    private fun assertOnlyReplyLeftOut() {
        assertEquals(1, userIds.size)
        assertEquals(1, replyIds.size)
        assertEquals(replyIds, leftOut)
        assertTrue(indexed.isEmpty())
    }

    @Test
    fun `a save the model only claimed keeps the user's words indexable`() = runTest(dispatcher) {
        modelReplies("I've saved that to memory.")
        val vm = ask("My locker number is 14B, please remember it", fallThrough)

        assertTrue(vm.getConversationAsText().contains("I wasn't able to complete that action"), vm.getConversationAsText())
        assertOnlyReplyLeftOut()
    }

    @Test
    fun `a leaked raw tool call keeps the user's words indexable`() = runTest(dispatcher) {
        modelReplies("<|tool_call>call:save_memory{content:\"locker number 14B\"}<tool_call|>")
        val vm = ask("My locker number is 14B, please remember it", fallThrough)

        assertTrue(vm.getConversationAsText().contains("I wasn't able to complete that action"), vm.getConversationAsText())
        assertOnlyReplyLeftOut()
    }

    @Test
    fun `a replaced claim keeps the user's words indexable`() = runTest(dispatcher) {
        modelReplies("Consider it saved.")
        val vm = ask("Remember that my locker number is 14B", fallThrough)

        assertTrue(vm.getConversationAsText().contains("I haven't"), vm.getConversationAsText())
        assertOnlyReplyLeftOut()
    }

    @Test
    fun `a failed tool keeps the user's words indexable`() = runTest(dispatcher) {
        // A failed save or run_intent indexes them at once: see ChatViewModelSaveTurnIndexTest (#3278).
        failedTool("get_weather")
        ask("My locker number is 14B, please remember it", fallThrough)

        assertOnlyReplyLeftOut()
    }

    private fun failedTool(name: String) {
        modelReplies("Something went wrong.")
        every { kernelAIToolSet.terminalToolName() } returns name
        every { kernelAIToolSet.terminalToolSucceeded() } returns false
        every { kernelAIToolSet.terminalToolFailed() } returns true
        every { kernelAIToolSet.terminalToolResult() } returns "I couldn't save that."
    }

    @Test
    fun `a forget request stays left out when its claim is replaced`() = runTest(dispatcher) {
        modelReplies("I've forgotten your test pet's name.")
        ask("Please forget my test pet's name.", fallThrough)

        assertTrue(indexed.isEmpty())
        assertEquals((userIds + replyIds).toSet(), leftOut.toSet())
    }

    @Test
    fun `a forget request stays left out when its tool or the engine fails`() = runTest(dispatcher) {
        failedTool("forget_memory")
        ask("Please forget my test pet's name.", fallThrough)
        assertEquals((userIds + replyIds).toSet(), leftOut.toSet())

        every { kernelAIToolSet.terminalToolName() } returns null
        every { inferenceEngine.generate(any()) } returns flow { throw IllegalStateException("engine failed") }
        ask("Please forget my test pet's name.", fallThrough)
        assertEquals(2, userIds.size)
        assertEquals((userIds + replyIds).toSet(), leftOut.toSet())
    }

    @Test
    fun `only a request to forget counts as one`() {
        listOf(
            "Please forget my locker number", "Can you forget that?", "I want you to forget it", "Jandal, forget my locker number",
            "My sister moved. Forget her old address", "Delete what I told you about my locker", "Please erase the memory of my locker",
        ).forEach { assertTrue(asksToForget(it), it) }
        listOf(
            "My locker number is 14B, don't forget it", "Don’t forget my locker number is 14B", "Never forget my locker number",
            "I always forget my locker number, it's 14B", "Remember I need to remove the tiles", "My locker number is 14B",
            "I'd like to forget this week, my locker is 14B", "I'll probably forget, so save that my locker is 14B",
            "Remember I need to remove my wisdom teeth on 5 May", "Mum tends to forget her pills at 8, remember that",
            "Don't let me ever forget my locker is 14B", "Remove my old tiles on 5 May", "Forget-me-nots grow by my locker",
        ).forEach { assertFalse(asksToForget(it), it) }
    }

    @Test
    fun `a failed turn leaves out its error text but not the user's words`() = runTest(dispatcher) {
        every { inferenceEngine.generate(any()) } returns flow { throw IllegalStateException("engine failed") }

        ask("My sister lives by the sea", fallThrough)

        assertEquals(1, replyIds.size)
        assertEquals(replyIds, leftOut)
    }

    private fun TestScope.askAndStop(text: String) {
        val stopped = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("The sea is"))
            stopped.await()
        }
        every { inferenceEngine.cancelGeneration() } answers { stopped.complete(Unit) }
        val vm = ask(text, fallThrough)
        vm.cancelGeneration()
        advanceUntilIdle()
        assertEquals(1, userIds.size)
    }

    @Test
    fun `a stopped turn leaves nothing out`() = runTest(dispatcher) {
        askAndStop("Tell me about the sea")
        assertEquals(emptyList<String>(), leftOut)
    }

    @Test
    fun `a stopped forget request is left out`() = runTest(dispatcher) {
        askAndStop("Please forget my test pet's name.")
        assertEquals(userIds, leftOut)
    }

    @Test
    fun `a save the router runs that fails keeps the user's words indexable`() = runTest(dispatcher) {
        val failing = mockk<Skill>(relaxed = true) {
            coEvery { execute(any()) } returns SkillResult.Failure("save_memory", "I couldn't save that.")
        }
        every { skillRegistry.get("save_memory") } returns failing
        val vm = ask("Remember that my locker number is 14B")

        assertTrue(vm.getConversationAsText().contains("I couldn't save that."), vm.getConversationAsText())
        verify(exactly = 0) { inferenceEngine.generate(any()) }
        assertOnlyReplyLeftOut()
    }

    @Test
    fun `a joined save that fails keeps the user's words indexable`() = runTest(dispatcher) {
        val failing = mockk<Skill>(relaxed = true) {
            coEvery { execute(any()) } returns SkillResult.Failure("save_memory", "I couldn't save that.")
        }
        every { skillRegistry.get("save_memory") } returns failing
        fun clause(text: String, intent: String) = QuickIntentRouter.RouteResult.Clauses.Clause(
            text,
            QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent(intent, emptyMap())),
        )
        val text = "remember that my locker number is 14B and what's the weather"
        val joined = mockk<QuickIntentRouter>(relaxed = true) {
            every { route(any()) } returns QuickIntentRouter.RouteResult.Clauses(
                text,
                listOf(clause("remember that my locker number is 14B", "save_memory"), clause("what's the weather", "get_weather")),
                handOff = null,
            )
            every { pendingSlotFor(any(), any()) } returns null
        }
        ask(text, joined)

        assertEquals(1, userIds.size)
        assertEquals(2, replyIds.size)
        assertEquals(replyIds.toSet(), leftOut.toSet())
    }

    /** The saved messages, as Room would hold them after the turn. */
    private fun savedMessages(texts: Map<String, String>) = texts.map { (id, text) ->
        MessageEntity(
            id = id,
            conversationId = "conv-existing",
            role = if (id in userIds) "user" else "assistant",
            content = text,
            thinkingText = null,
            timestamp = 1L,
            indexExcluded = id in leftOut,
        )
    }

    /** Runs a real full rebuild over [messages] and returns the ids it gave a row. */
    private suspend fun rowsAfterFullRebuild(messages: List<MessageEntity>): List<String> {
        val rows = mutableListOf<String>()
        var identity: String? = null
        val messageDao = mockk<MessageDao>(relaxed = true) {
            coEvery { getAllForEmbedding() } returns messages
        }
        val embeddingDao = mockk<MessageEmbeddingDao>(relaxed = true) {
            coEvery { indexBlockById(any()) } answers {
                if (messages.single { it.id == firstArg<String>() }.indexExcluded) "excluded" else ""
            }
            coEvery { getRowIdForMessage(any()) } returns null
            coEvery { getByRowId(any()) } answers { MessageEmbeddingEntity(firstArg(), rows[firstArg<Long>().toInt() - 1], "conv-existing") }
            coEvery { getByRowIds(any()) } answers {
                firstArg<List<Long>>().map { MessageEmbeddingEntity(it, rows[it.toInt() - 1], "conv-existing") }
            }
            coEvery { insertIfModelFacing(any()) } answers {
                rows += firstArg<MessageEmbeddingEntity>().messageId
                rows.size.toLong()
            }
        }
        val migration = EmbeddingIndexMigration(
            embeddingEngine = mockk { coEvery { embedDocument(any()) } returns FloatArray(EmbeddingIndexMigration.DIMENSIONS) { 0.1f } },
            vectorStore = mockk(relaxed = true) {
                every { hasTable(any()) } returns true
                every { rowIds(EmbeddingIndexMigration.MESSAGE_TABLE) } answers { rows.indices.map { it + 1L }.toSet() }
            },
            messageDao = messageDao,
            messageEmbeddingDao = embeddingDao,
            coreMemoryDao = mockk(relaxed = true),
            episodicMemoryDao = mockk(relaxed = true),
            kiwiMemoryDao = mockk(relaxed = true),
            modelPreferences = mockk(relaxed = true) {
                coEvery { getEmbeddingIndexIdentity() } answers { identity }
                coEvery { setEmbeddingIndexIdentity(any()) } answers { identity = firstArg() }
            },
            context = mockk {
                every { filesDir } returns File("build/no-such-dir")
                every { getExternalFilesDir(any()) } returns null
            },
        )
        assertTrue(migration.awaitRepair())
        return rows
    }

    private val recallQuestion = "What's my favourite coffee?"
    private val searchAnswer = "Your favourite coffee is a flat white."

    private fun memorySearchFinds(evidence: String) {
        val search = mockk<Skill>(relaxed = true) {
            every { name } returns "search_memory"
            coEvery { execute(any()) } returns SkillResult.Success(evidence)
        }
        every { skillRegistry.get("search_memory") } returns search
    }

    @Test
    fun `a search answer stays out of the index after a full rebuild (#3050)`() = runTest(dispatcher) {
        memorySearchFinds("my favourite coffee is a flat white")
        modelReplies(searchAnswer)
        ask(recallQuestion, fallThrough)

        assertEquals(userIds, indexed)
        val messages = savedMessages(mapOf(userIds.single() to recallQuestion, replyIds.single() to searchAnswer))
        assertEquals(userIds, rowsAfterFullRebuild(messages))
    }

    @Test
    fun `a stopped search answer stays out of the index after a full rebuild (#3050)`() = runTest(dispatcher) {
        memorySearchFinds("my favourite coffee is a flat white")
        askAndStop(recallQuestion)

        assertTrue(indexed.isEmpty())
        val messages = savedMessages(mapOf(userIds.single() to recallQuestion, replyIds.single() to "The sea is"))
        assertEquals(userIds, rowsAfterFullRebuild(messages))
    }

    @Test
    fun `a stopped answer after the model searched the memory is left out (#3050)`() = runTest(dispatcher) {
        every { kernelAIToolSet.searchedMemoryInTurn() } returns true
        askAndStop("Tell me about the pet we talked about")

        assertTrue(indexed.isEmpty())
        assertEquals(replyIds, leftOut)
    }

    @Test
    fun `a search answer cut off by closing the chat is left out (#3050)`() = runTest(dispatcher) {
        memorySearchFinds("my favourite coffee is a flat white")
        every { inferenceEngine.generate(any()) } returns flow {
            emit(GenerationResult.Token("Your favourite"))
            awaitCancellation()
        }
        val saved = mutableListOf<String>()
        coEvery { conversationRepository.addMessage(any(), "assistant", any(), any(), any(), any()) } answers {
            saved += thirdArg<String>()
            "cut-off"
        }
        val vm = ask(recallQuestion, fallThrough)
        ViewModelStore().apply { put("chat", vm) }.clear()
        advanceUntilIdle()

        assertEquals(listOf("Your favourite"), saved)
        assertEquals(listOf("cut-off"), leftOut)
    }

    @Test
    fun `a reply saved during a forget is marked and left out (#3050)`() = runTest(dispatcher) {
        val marked = mutableListOf<String>()
        coEvery { conversationRepository.markIfForgotSince(any(), any()) } answers {
            marked += firstArg<String>()
            true
        }
        modelReplies("Biscuit will love that.")
        ask("What can I bake for the dog?", fallThrough)

        assertEquals(replyIds, marked)
        assertEquals(replyIds, leftOut)
    }

    @Test
    fun `an exclusion that cannot be stored does not fail the turn`() = runTest(dispatcher) {
        coEvery { conversationRepository.excludeFromIndex(any()) } throws IllegalStateException("disk full")

        val vm = ask("what's the weather")

        assertTrue(vm.getConversationAsText().contains("partly cloudy"), vm.getConversationAsText())
    }
}
