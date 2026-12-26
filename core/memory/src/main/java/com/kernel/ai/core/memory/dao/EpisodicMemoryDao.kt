package com.kernel.ai.core.memory.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.kernel.ai.core.memory.entity.EpisodicMemoryEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface EpisodicMemoryDao {

    /** Every stored memory, archived ones too: a forget must find them all. */
    @Query("SELECT * FROM episodic_memories ORDER BY createdAt DESC")
    suspend fun getAll(): List<EpisodicMemoryEntity>

    /** Puts a forgotten row back with every column (#2960). Only for a live conversation; see [insertIfConversationLive]. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun restore(entity: EpisodicMemoryEntity)

    @Query("SELECT * FROM episodic_memories WHERE conversationId = :conversationId ORDER BY createdAt DESC")
    suspend fun getByConversation(conversationId: String): List<EpisodicMemoryEntity>

    /** Active memories only: an archived one is not recalled, so the same text must be saved again to be known (#1828). */
    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM episodic_memories
            WHERE conversationId = :conversationId
              AND content = :content
              AND status = 'active'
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

    /**
     * Archives the active memories saved before [cutoffMs] and not recalled since (#1828). Nothing is deleted. Returns how
     * many were archived.
     */
    @Query(
        "UPDATE episodic_memories SET status = 'archived' " +
            "WHERE status = 'active' AND createdAt < :cutoffMs AND lastAccessedAt < :cutoffMs",
    )
    suspend fun archiveUnusedSince(cutoffMs: Long): Int

    /**
     * Archives all but the [keep] active memories that were saved or recalled last (#1828). A memory never recalled has
     * `lastAccessedAt` 0, so the time it was saved counts too: a new memory is not the first to go. Returns how many.
     */
    @Query(
        "UPDATE episodic_memories SET status = 'archived' WHERE status = 'active' AND rowId NOT IN (" +
            "SELECT rowId FROM episodic_memories WHERE status = 'active' " +
            "ORDER BY MAX(createdAt, lastAccessedAt) DESC, rowId DESC LIMIT :keep)",
    )
    suspend fun archiveAllButNewest(keep: Int): Int

    /** A search returned this memory. If it was archived while the search ran, it is active again (#1828). */
    @Query("UPDATE episodic_memories SET lastAccessedAt = :timestamp, status = REPLACE(status, 'archived', 'active') WHERE id = :id")
    suspend fun updateLastAccessedAt(id: String, timestamp: Long)

    @Query("SELECT * FROM episodic_memories ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<EpisodicMemoryEntity>>

    @Query("DELETE FROM episodic_memories WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT rowId FROM episodic_memories WHERE id = :id LIMIT 1")
    suspend fun getRowIdById(id: String): Long?

    /**
     * The user's edit of a saved text (#1828). New text is the user's own, and the old said date is not its date. Saving the
     * same text again only confirms it. Call it through the repository, which also drops the source links of the old text.
     */
    @Query(
        "UPDATE episodic_memories SET content = :content, vectorized = 0, last_confirmed_at = :confirmedAt, " +
            "said_at = CASE WHEN content = :content THEN said_at END, " +
            "origin = CASE WHEN content != :content THEN 'user_edited' " +
            "WHEN origin IN ('user_stated', 'user_edited') THEN origin ELSE 'user_confirmed' END WHERE id = :id",
    )
    suspend fun updateContent(id: String, content: String, confirmedAt: Long)

    /** The rows a search may return, newest first: a replaced or archived memory takes no place in the results (#1828). */
    @Query("SELECT rowId FROM episodic_memories WHERE status = 'active' ORDER BY rowId DESC LIMIT :limit")
    suspend fun getActiveRowIds(limit: Int): List<Long>

    /** Ids of the memories that any of [ids] replaced (#1828). */
    @Query("SELECT id FROM episodic_memories WHERE superseded_by IN (:ids)")
    suspend fun getIdsReplacedBy(ids: List<String>): List<String>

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

    /** Active memories only: recall adds these to a hit from the same chat. */
    // Caller must ensure list is non-empty — Room generates invalid SQL for IN () with empty lists.
    @Query("SELECT * FROM episodic_memories WHERE conversationId IN (:conversationIds) AND status = 'active' ORDER BY createdAt DESC")
    suspend fun getByConversationIds(conversationIds: List<String>): List<EpisodicMemoryEntity>

    /**
     * Active rows among [rowIds] whose conversation still exists (#2941). Recall reads through this, so a memory left behind
     * by a deleted chat is never returned, even before the orphan clean-up in [deleteOrphansReturningRowIds] has run. Nor is
     * one that was archived while the search ran (#1828).
     * Caller must ensure list is non-empty.
     */
    @Query(
        "SELECT * FROM episodic_memories WHERE rowId IN (:rowIds) AND status = 'active' " +
            "AND conversationId IN (SELECT id FROM conversations) ORDER BY createdAt DESC",
    )
    suspend fun getLiveByRowIds(rowIds: List<Long>): List<EpisodicMemoryEntity>

    /**
     * Inserts an episodic memory only if its conversation still exists, in one statement (#2941). A distillation that
     * finishes after its chat was deleted writes nothing back. Returns nothing; read the row id with [getRowIdById].
     */
    @Query(
        """
        INSERT INTO episodic_memories (id, conversationId, content, createdAt, accessCount, lastAccessedAt, vectorized, said_at, origin)
        SELECT :id, :conversationId, :content, :createdAt, 0, 0, 0, :saidAt, :origin
        WHERE EXISTS (SELECT 1 FROM conversations WHERE id = :conversationId)
        """,
    )
    suspend fun insertIfConversationExists(
        id: String,
        conversationId: String,
        content: String,
        createdAt: Long,
        saidAt: Long?,
        origin: String,
    )

    /**
     * Insert for a live conversation, returning the new row id, or null when the conversation is gone (#2941).
     * Runs in one transaction, so the row id read back is the row this call wrote.
     */
    @Transaction
    suspend fun insertIfConversationLive(entity: EpisodicMemoryEntity): Long? {
        insertIfConversationExists(entity.id, entity.conversationId, entity.content, entity.createdAt, entity.saidAt, entity.origin)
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
