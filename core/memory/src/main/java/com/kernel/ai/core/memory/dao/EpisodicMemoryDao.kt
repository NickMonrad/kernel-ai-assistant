package com.kernel.ai.core.memory.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import com.kernel.ai.core.memory.entity.EpisodicMemoryEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface EpisodicMemoryDao {

    @Query("SELECT * FROM episodic_memories ORDER BY createdAt DESC")
    suspend fun getAll(): List<EpisodicMemoryEntity>

    @Query("SELECT * FROM episodic_memories WHERE conversationId = :conversationId ORDER BY createdAt DESC")
    suspend fun getByConversation(conversationId: String): List<EpisodicMemoryEntity>

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM episodic_memories
            WHERE conversationId = :conversationId
              AND content = :content
        )
        """,
    )
    suspend fun existsByConversationAndContent(conversationId: String, content: String): Boolean

    @Query("DELETE FROM episodic_memories WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT COUNT(*) FROM episodic_memories")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM episodic_memories")
    fun observeCount(): Flow<Int>

    @Query("SELECT rowId FROM episodic_memories WHERE createdAt < :cutoffMs AND lastAccessedAt < :cutoffMs")
    suspend fun getRowIdsOlderThan(cutoffMs: Long): List<Long>

    @Query("DELETE FROM episodic_memories WHERE createdAt < :cutoffMs AND lastAccessedAt < :cutoffMs")
    suspend fun deleteOlderThan(cutoffMs: Long)

    @Query("SELECT rowId FROM episodic_memories ORDER BY createdAt ASC LIMIT :count")
    suspend fun getOldestRowIds(count: Int): List<Long>

    @Query("""
        DELETE FROM episodic_memories WHERE rowId IN (
            SELECT rowId FROM episodic_memories ORDER BY createdAt ASC LIMIT :count
        )
    """)
    suspend fun deleteOldestBeyondLimit(count: Int)

    @Query("SELECT rowId FROM episodic_memories ORDER BY lastAccessedAt ASC LIMIT :count")
    suspend fun getOldestRowIdsByLRU(count: Int): List<Long>

    @Query("DELETE FROM episodic_memories WHERE rowId IN (:rowIds)")
    suspend fun deleteByRowIds(rowIds: List<Long>)

    @Transaction
    suspend fun getRowIdsAndDeleteByLRU(count: Int): List<Long> {
        val rowIds = getOldestRowIdsByLRU(count)
        if (rowIds.isNotEmpty()) deleteByRowIds(rowIds)
        return rowIds
    }

    @Query("UPDATE episodic_memories SET lastAccessedAt = :timestamp WHERE id = :id")
    suspend fun updateLastAccessedAt(id: String, timestamp: Long)

    @Query("SELECT * FROM episodic_memories ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<EpisodicMemoryEntity>>

    @Query("DELETE FROM episodic_memories WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT rowId FROM episodic_memories WHERE id = :id LIMIT 1")
    suspend fun getRowIdById(id: String): Long?

    @Query("UPDATE episodic_memories SET content = :content, vectorized = 0 WHERE id = :id")
    suspend fun updateContent(id: String, content: String)

    @Transaction
    suspend fun getRowIdAndDelete(id: String): Long? {
        val rowId = getRowIdById(id)
        if (rowId != null) deleteById(id)
        return rowId
    }

    @Query("SELECT rowId FROM episodic_memories WHERE vectorized = 0")
    suspend fun getUnvectorizedRowIds(): List<Long>

    @Query("SELECT * FROM episodic_memories WHERE vectorized = 0")
    suspend fun getUnvectorized(): List<EpisodicMemoryEntity>

    @Query("UPDATE episodic_memories SET vectorized = 1 WHERE rowId = :rowId")
    suspend fun markVectorized(rowId: Long)

    // Caller must ensure list is non-empty — Room generates invalid SQL for IN () with empty lists.
    @Query("SELECT * FROM episodic_memories WHERE conversationId IN (:conversationIds) ORDER BY createdAt DESC")
    suspend fun getByConversationIds(conversationIds: List<String>): List<EpisodicMemoryEntity>

    /**
     * Rows among [rowIds] whose conversation still exists (#2941). Recall reads through this, so a memory left behind by a
     * deleted chat is never returned, even before the orphan clean-up in [deleteOrphansReturningRowIds] has run.
     * Caller must ensure list is non-empty.
     */
    @Query(
        "SELECT * FROM episodic_memories WHERE rowId IN (:rowIds) " +
            "AND conversationId IN (SELECT id FROM conversations) ORDER BY createdAt DESC",
    )
    suspend fun getLiveByRowIds(rowIds: List<Long>): List<EpisodicMemoryEntity>

    /**
     * Inserts an episodic memory only if its conversation still exists, in one statement (#2941). A distillation that
     * finishes after its chat was deleted writes nothing back. Returns nothing; read the row id with [getRowIdById].
     */
    @Query(
        """
        INSERT INTO episodic_memories (id, conversationId, content, createdAt, accessCount, lastAccessedAt, vectorized)
        SELECT :id, :conversationId, :content, :createdAt, 0, 0, 0
        WHERE EXISTS (SELECT 1 FROM conversations WHERE id = :conversationId)
        """,
    )
    suspend fun insertIfConversationExists(id: String, conversationId: String, content: String, createdAt: Long)

    /**
     * Insert for a live conversation, returning the new row id, or null when the conversation is gone (#2941).
     * Runs in one transaction, so the row id read back is the row this call wrote.
     */
    @Transaction
    suspend fun insertIfConversationLive(entity: EpisodicMemoryEntity): Long? {
        insertIfConversationExists(entity.id, entity.conversationId, entity.content, entity.createdAt)
        return getRowIdById(entity.id)
    }

    @Query("SELECT rowId FROM episodic_memories WHERE conversationId NOT IN (SELECT id FROM conversations)")
    suspend fun getOrphanRowIds(): List<Long>

    @Query("DELETE FROM episodic_memories WHERE conversationId NOT IN (SELECT id FROM conversations)")
    suspend fun deleteOrphans()

    /**
     * Removes episodic memories whose conversation no longer exists (#2941), and returns their row ids so the caller can
     * drop the vector entries. Rows of a live conversation are never matched.
     */
    @Transaction
    suspend fun deleteOrphansReturningRowIds(): List<Long> {
        val rowIds = getOrphanRowIds()
        if (rowIds.isNotEmpty()) deleteOrphans()
        return rowIds
    }

    /** True when at least one episodic row has a vector (#2940: tells a lost index from a fresh one). */
    @Query("SELECT EXISTS(SELECT 1 FROM episodic_memories WHERE vectorized = 1)")
    suspend fun hasVectorized(): Boolean

    @Query("UPDATE episodic_memories SET vectorized = 0")
    suspend fun markAllUnvectorized()

    /** Every rowId in the table, whether or not it has a vector (#2940 integrity check). */
    @Query("SELECT rowId FROM episodic_memories")
    suspend fun getAllRowIds(): List<Long>

    /** rowIds of the rows Room says have a vector (#2940 integrity check). */
    @Query("SELECT rowId FROM episodic_memories WHERE vectorized = 1")
    suspend fun getVectorizedRowIds(): List<Long>

    @Query("UPDATE episodic_memories SET vectorized = 0 WHERE rowId IN (:rowIds)")
    suspend fun markUnvectorizedByRowIds(rowIds: List<Long>)

    /** Marks the row vectorized only if its text is still the text the vector was made from (#2940). Returns rows updated. */
    @Query("UPDATE episodic_memories SET vectorized = 1 WHERE rowId = :rowId AND content = :content")
    suspend fun markVectorizedIfContent(rowId: Long, content: String): Int

    /** The row's current text, or null when the row is gone (#2940). */
    @Query("SELECT content FROM episodic_memories WHERE rowId = :rowId")
    suspend fun getContentByRowId(rowId: Long): String?
}
