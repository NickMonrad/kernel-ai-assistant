package com.kernel.ai.core.memory.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.kernel.ai.core.memory.entity.CoreMemoryEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CoreMemoryDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(entity: CoreMemoryEntity): Long

    @Query("SELECT * FROM core_memories ORDER BY lastAccessedAt DESC")
    suspend fun getAll(): List<CoreMemoryEntity>

    @Query("SELECT * FROM core_memories ORDER BY lastAccessedAt DESC")
    fun observeAll(): Flow<List<CoreMemoryEntity>>

    @Query("DELETE FROM core_memories WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT COUNT(*) FROM core_memories WHERE source = :source")
    suspend fun countBySource(source: String): Int

    @Query("DELETE FROM core_memories WHERE source = :source")
    suspend fun deleteBySource(source: String)

    @Query("SELECT rowId FROM core_memories WHERE source = :source")
    suspend fun getRowIdsBySource(source: String): List<Long>

    /**
     * Read the rowIds for [source] and delete those rows in one Room transaction, so the
     * returned rowIds are exactly the rows removed. Callers use them to delete the vectors.
     */
    @Transaction
    suspend fun getRowIdsAndDeleteBySource(source: String): List<Long> {
        val rowIds = getRowIdsBySource(source)
        deleteBySource(source)
        return rowIds
    }

    /**
     * Read the rowId for [id] and delete that row in one Room transaction. Returns null when
     * no row matched. Callers use the rowId to delete the vector.
     */
    @Transaction
    suspend fun getRowIdAndDelete(id: String): Long? {
        val rowId = getRowIdById(id)
        if (rowId != null) delete(id)
        return rowId
    }

    @Query("SELECT COUNT(*) FROM core_memories")
    suspend fun count(): Int

    @Query("UPDATE core_memories SET accessCount = :accessCount, lastAccessedAt = :lastAccessedAt WHERE id = :id")
    suspend fun updateAccess(id: String, accessCount: Int, lastAccessedAt: Long)

    @Query("UPDATE core_memories SET accessCount = accessCount + 1, lastAccessedAt = :lastAccessedAt WHERE id = :id")
    suspend fun updateAccessStats(id: String, lastAccessedAt: Long)

    @Query("UPDATE core_memories SET accessCount = accessCount + 1, lastAccessedAt = :lastAccessedAt WHERE id IN (:ids)")
    suspend fun updateAccessStatsBatch(ids: List<String>, lastAccessedAt: Long)

    /**
     * Batch-update entities using Room's type-safe @Update annotation, which guarantees
     * the InvalidationTracker is notified and any [observeAll] Flow re-emits with the
     * latest values. Used by [MemoryRepositoryImpl] after access-stat updates so that
     * the Memory screen reflects current counts without a manual screen refresh.
     */
    @Update
    suspend fun updateAllEntities(entities: List<CoreMemoryEntity>)

    /**
     * Atomically increment accessCount and update lastAccessedAt for [ids] in a single
     * transaction. Wrapping [updateAccessStatsBatch] in @Transaction guarantees both:
     * 1. Atomicity — no concurrent read-modify-write can interleave between rows.
     * 2. InvalidationTracker notification on commit — [observeAll] Flow re-emits.
     */
    @Transaction
    suspend fun incrementAccessStatsAndNotify(ids: List<String>, lastAccessedAt: Long) {
        updateAccessStatsBatch(ids, lastAccessedAt)
    }

    /**
     * The user's edit of a saved text (#1828). New text is the user's own, and the old said date is not its date. Saving the
     * same text again only confirms it. Call it through the repository, which also drops the source links of the old text.
     */
    @Query(
        "UPDATE core_memories SET content = :content, vectorized = 0, last_confirmed_at = :confirmedAt, " +
            "said_at = CASE WHEN content = :content THEN said_at END, " +
            "origin = CASE WHEN content != :content THEN 'user_edited' " +
            "WHEN origin IN ('user_stated', 'user_edited') THEN origin ELSE 'user_confirmed' END WHERE id = :id",
    )
    suspend fun updateContent(id: String, content: String, confirmedAt: Long)

    /** The rows a search may return, newest first: a replaced or archived memory takes no place in the results (#1828). */
    @Query("SELECT rowId FROM core_memories WHERE status = 'active' ORDER BY rowId DESC LIMIT :limit")
    suspend fun getActiveRowIds(limit: Int): List<Long>

    /** Ids of the memories that any of [ids] replaced (#1828). */
    @Query("SELECT id FROM core_memories WHERE superseded_by IN (:ids)")
    suspend fun getIdsReplacedBy(ids: List<String>): List<String>

    @Query("SELECT rowId FROM core_memories WHERE id = :id LIMIT 1")
    suspend fun getRowIdById(id: String): Long?

    @Query("SELECT rowId FROM core_memories WHERE vectorized = 0")
    suspend fun getUnvectorizedRowIds(): List<Long>

    @Query("SELECT * FROM core_memories WHERE vectorized = 0")
    suspend fun getUnvectorized(): List<CoreMemoryEntity>

    @Query("UPDATE core_memories SET vectorized = 1 WHERE rowId = :rowId")
    suspend fun markVectorized(rowId: Long)

    @Query("UPDATE core_memories SET vectorized = 0")
    suspend fun markAllUnvectorized()

    /** True when at least one core memory row has a vector (#2940: tells a lost index from a fresh one). */
    @Query("SELECT EXISTS(SELECT 1 FROM core_memories WHERE vectorized = 1)")
    suspend fun hasVectorized(): Boolean

    /** Every rowId in the table, whether or not it has a vector (#2940 integrity check). */
    @Query("SELECT rowId FROM core_memories")
    suspend fun getAllRowIds(): List<Long>

    /** rowIds of the rows Room says have a vector (#2940 integrity check). */
    @Query("SELECT rowId FROM core_memories WHERE vectorized = 1")
    suspend fun getVectorizedRowIds(): List<Long>

    @Query("UPDATE core_memories SET vectorized = 0 WHERE rowId IN (:rowIds)")
    suspend fun markUnvectorizedByRowIds(rowIds: List<Long>)

    /** Marks the row vectorized only if its text is still the text the vector was made from (#2940). Returns rows updated. */
    @Query("UPDATE core_memories SET vectorized = 1 WHERE rowId = :rowId AND content = :content")
    suspend fun markVectorizedIfContent(rowId: Long, content: String): Int

    /** The row's current text, or null when the row is gone (#2940). */
    @Query("SELECT content FROM core_memories WHERE rowId = :rowId")
    suspend fun getContentByRowId(rowId: Long): String?
}
