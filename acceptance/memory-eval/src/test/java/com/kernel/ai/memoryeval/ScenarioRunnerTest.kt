package com.kernel.ai.memoryeval

import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.OneShotOutcome
import com.kernel.ai.core.memory.dao.ConversationDao
import com.kernel.ai.core.memory.dao.EpisodicMemoryDao
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.CoreMemoryEntity
import com.kernel.ai.core.memory.entity.EpisodicMemoryEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.repository.ConversationRepository
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.usecase.EpisodicDistillationUseCase
import com.kernel.ai.core.skills.natives.StoredRequestTurns
import com.kernel.ai.core.skills.natives.UnaskedSecretsFilter
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Runs the real distillation use case over an in-memory store and a scripted engine. */
class ScenarioRunnerTest {

    private val scenario = ScenarioSet.parse(File("src/main/assets/${ScenarioSet.ASSET}").readText())
        .scenarios.first { it.id == "add-second-dog" }

    private val chats = mutableMapOf<String, ConversationEntity>()
    private val messages = mutableListOf<MessageEntity>()
    private val stored = mutableListOf<EpisodicMemoryEntity>()

    private val conversationDao = mockk<ConversationDao> {
        coEvery { insert(any()) } answers { firstArg<ConversationEntity>().let { chats[it.id] = it } }
        coEvery { getById(any()) } answers { chats[firstArg()] }
        coEvery { updateLastDistilledAt(any(), any()) } answers {
            chats.computeIfPresent(firstArg()) { _, chat -> chat.copy(lastDistilledAt = secondArg()) }
        }
    }
    private val messageDao = mockk<MessageDao> {
        coEvery { insert(any()) } answers { messages += firstArg<MessageEntity>() }
        coJustRun { markDistilled(any(), any()) }
        coEvery { getByConversation(any()) } answers { messages.filter { it.conversationId == firstArg<String>() } }
        coEvery { getModelFacingByConversation(any()) } answers { messages.filter { it.conversationId == firstArg<String>() } }
        coEvery { getModelFacingByConversationSince(any(), any()) } answers {
            messages.filter { it.conversationId == firstArg<String>() && it.timestamp > secondArg<Long>() }
        }
    }
    private val episodicDao = mockk<EpisodicMemoryDao> { coEvery { getAll() } answers { stored.toList() } }
    private val memories = mockk<MemoryRepository>(relaxed = true) {
        coEvery { getAllCoreMemories() } returns emptyList()
        coEvery { addEpisodicMemory(any(), any(), any()) } answers {
            val id = "m${stored.size}"
            stored += EpisodicMemoryEntity(id = id, conversationId = firstArg(), content = secondArg(), createdAt = 0)
            id
        }
        // Production stores a run's memories and stamps the chat in one transaction (#1828, #2939).
        coEvery { storeDistillation(any(), any(), any(), any(), any()) } answers {
            val chatId = firstArg<String>()
            @Suppress("UNCHECKED_CAST")
            (arg<List<Pair<String, FloatArray>>>(3)).forEach { (content, _) ->
                stored += EpisodicMemoryEntity(id = "m${stored.size}", conversationId = chatId, content = content, createdAt = 0)
            }
            chats.computeIfPresent(chatId) { _, chat -> chat.copy(lastDistilledAt = arg<Long>(4)) }
            true
        }
    }
    private val embedding = mockk<EmbeddingEngine> { coEvery { embedDocument(any()) } returns FloatArray(3) }
    private val conversations = mockk<ConversationRepository> {
        every { observeConversations() } returns flowOf(emptyList())
        coJustRun { deleteOrphanEpisodicMemories() }
        coJustRun { markForgetCommand(any()) }
    }

    private fun runnerWith(vararg outcomes: OneShotOutcome): Pair<ScenarioRunner, InferenceEngine> {
        val real = mockk<InferenceEngine>(relaxed = true) {
            every { resolvedMaxTokens } returns MutableStateFlow(7000)
            coEvery { generateOnceOutcome(any(), any(), any(), any()) } returnsMany outcomes.toList()
        }
        var clock = 0L
        val engine = RecordingEngine(real) { clock.also { clock += 500 } }
        val runner = ScenarioRunner(
            EpisodicDistillationUseCase(
                messageDao, conversationDao, memories, engine, embedding, mockk(),
                summaryFilter = UnaskedSecretsFilter(), requestOnlyTurns = StoredRequestTurns(),
            ),
            engine, embedding, conversationDao, messageDao, episodicDao, conversations, memories,
            wallClockMs = { 1_800_000_000_000 }, elapsedMs = { clock },
        )
        return runner to real
    }

    @Test
    fun `replays the chats through the real distillation and scores what it stored`() = runTest {
        val (runner, real) = runnerWith(
            OneShotOutcome.Completed("The user has a dog named Moss.\nThe user set a timer for the dog Moss."),
            OneShotOutcome.Completed("The user adopted another dog named Pepper."),
        )
        val run = runner.run(scenario, repeat = 1)

        assertEquals(listOf(StepStatus.DONE, StepStatus.DONE), run.steps.map { it.status })
        // Production's own filter dropped the timer line; the raw output keeps it for reading.
        assertEquals(listOf("The user has a dog named Moss."), run.steps[0].after.map { it.text })
        assertTrue(run.steps[0].calls.single().raw.contains("timer"))
        assertEquals(500, run.steps[0].calls.single().durationMs)
        assertEquals(emptyList<String>(), ExtractionScorer.score(scenario, run).failures)

        coVerify(exactly = 1) { real.generateOnceOutcome(match { "User: we adopted another dog" in it }, any(), false, false) }
    }

    @Test
    fun `forget turns are marked as the app marks them, and a same-chat source is forgotten`() = runTest {
        val forget = ScenarioSet.parse(File("src/main/assets/${ScenarioSet.ASSET}").readText())
            .scenarios.first { it.id == "forget-in-same-chat" }
        val (runner, _) = runnerWith(OneShotOutcome.Completed(""))
        runner.run(forget, repeat = 1)
        // The forget-flow turns are commands: the request, the app's question, the yes and the confirmation. Nothing else is.
        coVerify(exactly = 1) { conversations.markForgetCommand(match { it.size == 4 }) }
        // The fact stated in this chat is the one source. Nothing is deleted: no memory exists yet and the runner runs no forget.
        coVerify(exactly = 1) {
            memories.forgetMemoriesAndMessages(
                coreIds = emptyList(), episodicIds = emptyList(), messageIds = match { it.size == 1 }, profile = any(), undo = any(),
            )
        }
    }

    @Test
    fun `clear really deletes the chats, their memories and the saved memories`() = runTest {
        val chat = ConversationEntity(id = "old-chat", title = null, createdAt = 0, updatedAt = 0)
        every { conversations.observeConversations() } returns flowOf(listOf(chat))
        coJustRun { conversations.deleteConversation(any()) }
        val saved = mockk<CoreMemoryEntity> { every { source } returns "user" }
        coEvery { memories.getAllCoreMemories() } returns listOf(saved)
        val (runner, _) = runnerWith()
        runner.clear()
        coVerify(exactly = 1) { conversations.deleteConversation(chat) }
        coVerify(exactly = 1) { conversations.deleteOrphanEpisodicMemories() }
        coVerify(exactly = 1) { memories.deleteAllCoreMemoriesBySource("user") }
    }

    @Test
    fun `a busy engine stops the scenario and is not scored as a bad memory`() = runTest {
        val (runner, _) = runnerWith(OneShotOutcome.Busy)
        val run = runner.run(scenario, repeat = 1)
        assertEquals(listOf(StepStatus.NOT_FINISHED), run.steps.map { it.status })
        assertEquals("Busy", run.steps.single().calls.single().outcome)
    }

    @Test
    fun `chats keep their dates and tool replies`() = runTest {
        val (runner, _) = runnerWith(OneShotOutcome.Completed(""), OneShotOutcome.Completed(""))
        val forget = ScenarioSet.parse(File("src/main/assets/${ScenarioSet.ASSET}").readText())
            .scenarios.first { it.id == "forget-in-later-chat" }
        runner.run(forget, repeat = 1)
        val days = chats.values.map { (1_800_000_000_000 - it.createdAt) / 86_400_000 }
        assertEquals(listOf(40L, 3L), days.sortedDescending())
        assertTrue(messages.any { it.toolCallJson?.contains("\"skillName\":\"forget_memory\"") == true })
        assertFalse(messages.any { it.role == "user" && it.toolCallJson != null })
    }

    @Test
    fun `the prompt fingerprint ignores the chat and the length hint but not the wording`() {
        val first = RecordingEngine.fingerprint("sys", "Summarise in 3–5 sentences.\n[CONVERSATION]\nUser: hi")
        assertEquals(first, RecordingEngine.fingerprint("sys", "Summarise in 6–10 sentences.\n[CONVERSATION]\nUser: bye"))
        assertNotEquals(first, RecordingEngine.fingerprint("sys", "List in 3–5 sentences.\n[CONVERSATION]\nUser: hi"))
        assertNotEquals(first, RecordingEngine.fingerprint("other", "Summarise in 3–5 sentences.\n[CONVERSATION]\nUser: hi"))
    }
}
