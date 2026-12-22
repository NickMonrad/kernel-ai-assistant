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

    @Query("SELECT rowId FROM core_memories ORDER BY lastAccessedAt ASC, accessCount ASC LIMIT :count")
    suspend fun getOldestRowIds(count: Int): List<Long>

    @Query("DELETE FROM core_memories WHERE rowId IN (:rowIds)")
    suspend fun deleteByRowIds(rowIds: List<Long>)

    /**
     * Select the [count] oldest rowIds and delete those rows in one Room transaction, so the
     * returned rowIds are exactly the rows removed. Callers use them to delete the vectors.
     */
    @Transaction
    suspend fun getOldestRowIdsAndDelete(count: Int): List<Long> {
        val rowIds = getOldestRowIds(count)
        if (rowIds.isNotEmpty()) deleteByRowIds(rowIds)
        return rowIds
    }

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

    @Query("UPDATE core_memories SET content = :content, vectorized = 0 WHERE id = :id")
    suspend fun updateContent(id: String, content: String)

    @Query("SELECT rowId FROM core_memories WHERE id = :id LIMIT 1")
    suspend fun getRowIdById(id: String): Long?

    @Query("SELECT * FROM core_memories WHERE vectorized = 0")
    suspend fun getUnvectorized(): List<CoreMemoryEntity>

    @Query("UPDATE core_memories SET vectorized = 1 WHERE rowId = :rowId")
    suspend fun markVectorized(rowId: Long)

    @Query("UPDATE core_memories SET vectorized = 0")
    suspend fun markAllUnvectorized()

    /** True when at least one core memory row has a vector (#2940: tells a lost index from a fresh one). */
    @Query("SELECT EXISTS(SELECT 1 FROM core_memories WHERE vectorized = 1)")
    suspend fun hasVectorized(): Boolean
}
