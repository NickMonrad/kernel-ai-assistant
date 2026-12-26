package com.kernel.ai.core.memory.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import com.kernel.ai.core.memory.entity.ChatSummaryEntity

/** Summaries of a chat's earlier messages (#2881). Every read of a text is for one chat, or by row id for the vector index. */
@Dao
interface ChatSummaryDao {

    /** Only [com.kernel.ai.core.memory.repository.ChatSummaryRepository] may call it: it checks the messages first. */
    @Insert
    suspend fun insert(summary: ChatSummaryEntity): Long

    @Query("SELECT * FROM chat_summaries WHERE conversation_id = :conversationId ORDER BY generation DESC, row_id DESC LIMIT 1")
    suspend fun latest(conversationId: String): ChatSummaryEntity?

    @Query("DELETE FROM chat_summaries WHERE conversation_id = :conversationId")
    suspend fun deleteForConversation(conversationId: String)

    /** For a confirmed forget, in its transaction. See MemoryRepositoryImpl.forgetMemoriesAndMessages. */
    @Query("DELETE FROM chat_summaries")
    suspend fun deleteAll()

    /**
     * Deletes the summaries that cover any of [messageIds]. Call it in the transaction that marks, unmarks or deletes the
     * messages, and before a delete, as it needs their place in the chat. After the commit, call
     * [com.kernel.ai.core.memory.vector.dropStraySummaryVectors].
     */
    @Transaction
    suspend fun deleteCovering(messageIds: Collection<String>) {
        for (summary in forChatsOf(messageIds)) {
            val covered = coveredMessageIds(summary)
            if (covered.isEmpty() || messageIds.any { it in covered }) deleteByRowId(summary.rowId)
        }
    }

    /** The ids of every message from the first to the last source message. Empty when either is gone: then nothing is known. */
    @Transaction
    suspend fun coveredMessageIds(summary: ChatSummaryEntity): Set<String> {
        val ids = messageIdsInOrder(summary.conversationId)
        val first = ids.indexOf(summary.firstMessageId)
        val last = ids.indexOf(summary.lastMessageId)
        return if (first < 0 || last < first) emptySet() else ids.subList(first, last + 1).toSet()
    }

    @Query(
        "SELECT * FROM chat_summaries WHERE conversation_id IN " +
            "(SELECT conversationId FROM messages WHERE id IN (:messageIds))",
    )
    suspend fun forChatsOf(messageIds: Collection<String>): List<ChatSummaryEntity>

    @Query("SELECT id FROM messages WHERE conversationId = :conversationId ORDER BY timestamp ASC, rowid ASC")
    suspend fun messageIdsInOrder(conversationId: String): List<String>

    @Query("DELETE FROM chat_summaries WHERE row_id = :rowId")
    suspend fun deleteByRowId(rowId: Long)

    // ── The vector index: see EmbeddingIndexMigration ─────────────────────────────────────────────────────────────────

    @Query("SELECT row_id FROM chat_summaries")
    suspend fun getAllRowIds(): List<Long>

    @Query("SELECT row_id FROM chat_summaries WHERE vectorized = 1")
    suspend fun getVectorizedRowIds(): List<Long>

    @Query("SELECT row_id FROM chat_summaries WHERE vectorized = 0")
    suspend fun getUnvectorizedRowIds(): List<Long>

    @Query("SELECT text FROM chat_summaries WHERE row_id = :rowId")
    suspend fun getTextByRowId(rowId: Long): String?

    @Query("UPDATE chat_summaries SET vectorized = 1 WHERE row_id = :rowId")
    suspend fun markVectorized(rowId: Long)

    @Query("UPDATE chat_summaries SET vectorized = 1 WHERE row_id = :rowId AND text = :text")
    suspend fun markVectorizedIfText(rowId: Long, text: String): Int

    @Query("UPDATE chat_summaries SET vectorized = 0 WHERE row_id IN (:rowIds)")
    suspend fun markUnvectorizedByRowIds(rowIds: List<Long>)

    @Query("UPDATE chat_summaries SET vectorized = 0")
    suspend fun markAllUnvectorized()
}
