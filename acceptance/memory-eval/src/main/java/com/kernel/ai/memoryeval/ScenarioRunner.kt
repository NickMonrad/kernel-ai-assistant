package com.kernel.ai.memoryeval

import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.memory.dao.ConversationDao
import com.kernel.ai.core.memory.dao.EpisodicMemoryDao
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.repository.ConversationRepository
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.usecase.EpisodicDistillationUseCase
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Replays one scenario: seeds its saved memories, then writes each chat to the database and runs the app's own
 * [EpisodicDistillationUseCase] on it, as closing the chat does. Reads back the stored memories after every chat.
 */
class ScenarioRunner(
    private val distillation: EpisodicDistillationUseCase,
    private val engine: RecordingEngine,
    private val embedding: EmbeddingEngine,
    private val conversationDao: ConversationDao,
    private val messageDao: MessageDao,
    private val episodicDao: EpisodicMemoryDao,
    private val conversations: ConversationRepository,
    private val memories: MemoryRepository,
    private val wallClockMs: () -> Long,
    private val elapsedMs: () -> Long,
) {

    suspend fun run(scenario: Scenario, repeat: Int): ScenarioRun {
        clear()
        scenario.savedMemories.forEach { memories.addCoreMemory(content = it, embeddingVector = embedding.embedDocument(it)) }
        val before = rows()
        engine.takeCalls()
        val steps = mutableListOf<Step>()
        for (session in scenario.sessions) {
            val chatId = writeChat(session)
            val start = elapsedMs()
            distillation.distil(chatId, lastDistilledAt = null)
            val duration = elapsedMs() - start
            // The use case marks a chat it resolved, with or without memories. A deferred or failed run leaves no mark.
            val done = conversationDao.getById(chatId)?.lastDistilledAt != null
            steps += Step(if (done) StepStatus.DONE else StepStatus.NOT_FINISHED, duration, engine.takeCalls(), rows())
            if (!done) break
        }
        return ScenarioRun(scenario.id, repeat, before, steps)
    }

    /** Empties chats and memories. Only ever runs in this app's own database. */
    suspend fun clear() {
        conversations.observeConversations().first().forEach { conversations.deleteConversation(it) }
        // Deleting a chat removes its episodic memories and their vectors; the orphan pass catches any left over.
        conversations.deleteOrphanEpisodicMemories()
        memories.getAllCoreMemories().map { it.source }.distinct().forEach { memories.deleteAllCoreMemoriesBySource(it) }
    }

    private suspend fun rows(): List<MemoryRow> =
        memories.getAllCoreMemories().map { MemoryRow(it.id, it.content) } + episodicDao.getAll().map { MemoryRow(it.id, it.content) }

    private suspend fun writeChat(session: Session): String {
        val id = UUID.randomUUID().toString()
        val start = wallClockMs() - TimeUnit.DAYS.toMillis(session.daysAgo.toLong())
        val end = start + session.turns.size * TURN_GAP_MS
        conversationDao.insert(ConversationEntity(id = id, title = null, createdAt = start, updatedAt = end))
        val commands = mutableListOf<String>()
        val sources = mutableListOf<String>()
        session.turns.forEachIndexed { index, turn ->
            val messageId = UUID.randomUUID().toString()
            messageDao.insert(
                MessageEntity(
                    id = messageId,
                    conversationId = id,
                    role = turn.role,
                    content = turn.text,
                    thinkingText = null,
                    timestamp = start + index * TURN_GAP_MS,
                    toolCallJson = turn.tool?.let { toolCallJson(it, turn.text) },
                ),
            )
            if (turn.forgetFlow) commands += messageId
            if (turn.forgottenSource) sources += messageId
        }
        // The app marks these as it handles them, through the same repository calls (#2939), so distillation reads the chat the
        // way production does. Nothing is deleted: the runner does not run the forget action, so a memory from an earlier chat
        // stays, as the scorer expects.
        if (commands.isNotEmpty()) conversations.markForgetCommand(commands)
        if (sources.isNotEmpty()) memories.forgetMemoriesAndMessages(coreIds = emptyList(), episodicIds = emptyList(), messageIds = sources)
        return id
    }

    /** The keys the chat saves with a tool reply (ToolCallInfo.toJsonString). */
    private fun toolCallJson(tool: String, reply: String): String = JSONObject()
        .put("skillName", tool)
        .put("requestJson", "{}")
        .put("resultText", reply)
        .put("isSuccess", true)
        .toString()

    private companion object {
        const val TURN_GAP_MS = 20_000L
    }
}
