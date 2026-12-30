package com.kernel.ai.debug.seed

import android.database.Cursor
import androidx.room.withTransaction
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.rag.RagRepository
import com.kernel.ai.core.memory.repository.ConversationRepository
import com.kernel.ai.core.memory.repository.MemoryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Production-backed [SeedStore]. Writes go through [ConversationRepository] (messages, chat delete) and
 * [RagRepository] (embeddings) and [MemoryRepository] (episodic delete), the same calls the chat uses. Reads are raw
 * SQL, so no production DAO changes are needed. Vector rows are never written here.
 */
class RoomSeedStore(
    private val db: KernelDatabase,
    private val conversations: ConversationRepository,
    private val rag: RagRepository,
    private val memory: MemoryRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) : SeedStore {

    override suspend fun conversationIds(): List<String> =
        rawQuery("SELECT id FROM conversations") { it.getString(0) }

    override suspend fun messageRows(): List<SeedMessageRow> = rawQuery(
        "SELECT m.id, m.conversationId, " +
            "EXISTS(SELECT 1 FROM message_embeddings e WHERE e.messageId = m.id) FROM messages m",
    ) { SeedMessageRow(it.getString(0), it.getString(1), it.getInt(2) == 1) }

    override suspend fun episodicRows(): List<SeedEpisodicRow> =
        rawQuery("SELECT id, conversationId FROM episodic_memories") { SeedEpisodicRow(it.getString(0), it.getString(1)) }

    override suspend fun coreRowCount(): Int =
        rawQuery("SELECT COUNT(*) FROM core_memories") { it.getInt(0) }.first()

    override suspend fun insertChat(conversationId: String, title: String, messages: List<SeedMessage>): List<String> =
        db.withTransaction {
            val now = clock()
            db.conversationDao().insert(
                ConversationEntity(id = conversationId, title = title, createdAt = now, updatedAt = now),
            )
            val ids = messages.map { conversations.addMessage(conversationId, it.role, it.content) }
            // Set after the last message, so the idle distillation sweep (needs messages newer than this) skips the chat.
            db.conversationDao().updateLastDistilledAt(conversationId, clock())
            ids
        }

    override suspend fun indexMessage(messageId: String, conversationId: String, content: String) {
        rag.indexMessage(messageId, conversationId, content)
    }

    override suspend fun hasEmbedding(messageId: String): Boolean =
        withContext(Dispatchers.IO) { db.messageEmbeddingDao().getRowIdForMessage(messageId) != null }

    override suspend fun deleteEpisodic(episodicId: String) {
        memory.forgetMemoriesAndMessages(coreIds = emptyList(), episodicIds = listOf(episodicId), messageIds = emptyList())
    }

    override suspend fun deleteConversation(conversationId: String) {
        conversations.getConversation(conversationId)?.let { conversations.deleteConversation(it) }
    }

    private suspend fun <T> rawQuery(sql: String, map: (Cursor) -> T): List<T> = withContext(Dispatchers.IO) {
        db.openHelper.readableDatabase.query(sql).use { cursor ->
            val out = ArrayList<T>(cursor.count)
            while (cursor.moveToNext()) out += map(cursor)
            out
        }
    }
}
