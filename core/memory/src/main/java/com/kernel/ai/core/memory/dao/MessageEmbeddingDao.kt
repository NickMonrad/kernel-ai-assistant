package com.kernel.ai.core.memory.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.kernel.ai.core.memory.entity.MessageEmbeddingEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageEmbeddingDao {

    /** Insert a new embedding record and return the auto-generated rowId. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(entity: MessageEmbeddingEntity): Long

    /** Fetch a single record by its sqlite-vec rowId. */
    @Query("SELECT * FROM message_embeddings WHERE rowId = :rowId LIMIT 1")
    suspend fun getByRowId(rowId: Long): MessageEmbeddingEntity?

    /** Fetch records for a list of rowIds (returned from vector search). */
    @Query("SELECT * FROM message_embeddings WHERE rowId IN (:rowIds)")
    suspend fun getByRowIds(rowIds: List<Long>): List<MessageEmbeddingEntity>

    /** Fetch records for a list of rowIds scoped to a specific conversation (pushes
     *  conversationId predicate into SQL to prevent cross-conversation topK starvation). */
    @Query("SELECT * FROM message_embeddings WHERE rowId IN (:rowIds) AND conversationId = :conversationId")
    suspend fun getByRowIdsForConversation(rowIds: List<Long>, conversationId: String): List<MessageEmbeddingEntity>

    /** Every embedding row of one conversation (#2875: the candidate set for same-chat retrieval). */
    @Query("SELECT * FROM message_embeddings WHERE conversationId = :conversationId ORDER BY rowId")
    suspend fun getForConversation(conversationId: String): List<MessageEmbeddingEntity>

    /**
     * Inserts the embedding row only while the message may be indexed: not forgotten (#2939) and not left out by chat
     * (#2988). The check and the insert share one transaction, so a mark that commits first leaves nothing behind. Null when
     * the message is marked or missing.
     */
    @Transaction
    suspend fun insertIfModelFacing(entity: MessageEmbeddingEntity): Long? {
        val block = indexBlockById(entity.messageId) ?: return null
        if (block.isNotEmpty()) return null
        val rowId = insert(entity)
        return rowId.takeIf { it > 0L }
    }

    /** Why the message may not be indexed: its forget state, or "excluded" (#2988). Empty when it may be; null when it is missing. */
    @Query(
        "SELECT CASE WHEN forget_state IS NOT NULL THEN forget_state WHEN index_excluded = 1 THEN 'excluded' ELSE '' END " +
            "FROM messages WHERE id = :messageId",
    )
    suspend fun indexBlockById(messageId: String): String?

    /** rowIds of the embeddings of [messageIds] (used when those messages are forgotten, #2939). */
    @Query("SELECT rowId FROM message_embeddings WHERE messageId IN (:messageIds)")
    suspend fun getRowIdsForMessages(messageIds: List<String>): List<Long>

    @Query("DELETE FROM message_embeddings WHERE messageId IN (:messageIds)")
    suspend fun deleteForMessages(messageIds: List<String>)

    /** Check whether a message has already been indexed. */
    @Query("SELECT rowId FROM message_embeddings WHERE messageId = :messageId LIMIT 1")
    suspend fun getRowIdForMessage(messageId: String): Long?

    /** All rowIds for embeddings belonging to a specific conversation (used before cascade delete). */
    @Query("SELECT rowId FROM message_embeddings WHERE conversationId = :conversationId")
    suspend fun getRowIdsForConversation(conversationId: String): List<Long>
    @Query("DELETE FROM message_embeddings")
    suspend fun deleteAll()

    /** Live count of indexed messages — Room re-emits on every write to message_embeddings. */
    @Query("SELECT COUNT(*) FROM message_embeddings")
    fun observeCount(): Flow<Int>

    /** Live count of distinct conversations that have at least one indexed message. */
    @Query("SELECT COUNT(DISTINCT conversationId) FROM message_embeddings")
    fun observeDistinctConversationCount(): Flow<Int>

    /** True when any message has an indexed vector row (#2940: tells a lost message index from a fresh one). */
    @Query("SELECT EXISTS(SELECT 1 FROM message_embeddings)")
    suspend fun hasAny(): Boolean

    /** Every rowId in the message index (#2940 integrity check). */
    @Query("SELECT rowId FROM message_embeddings")
    suspend fun getAllRowIds(): List<Long>

    @Query("DELETE FROM message_embeddings WHERE rowId IN (:rowIds)")
    suspend fun deleteByRowIds(rowIds: List<Long>)
}
