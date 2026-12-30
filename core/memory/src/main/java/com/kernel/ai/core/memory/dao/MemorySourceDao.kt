package com.kernel.ai.core.memory.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.kernel.ai.core.memory.entity.MemorySourceEntity

/** The links between memories and the messages they came from (#1828). Links of a deleted memory go by foreign key. */
@Dao
interface MemorySourceDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(sources: List<MemorySourceEntity>)

    /** Call it in the transaction that marks the messages, so a forgotten message is never named by a link (#2939). */
    @Query("DELETE FROM memory_sources WHERE message_id IN (:messageIds)")
    suspend fun deleteForMessages(messageIds: List<String>)

    /** The links that [deleteForMessages] is about to drop (#2960). */
    @Query("SELECT * FROM memory_sources WHERE message_id IN (:messageIds)")
    suspend fun getForMessages(messageIds: List<String>): List<MemorySourceEntity>

    /** Drops the links of a memory whose text is about to become [newContent]. The same text keeps them. */
    @Query(
        "DELETE FROM memory_sources WHERE core_memory_id = :id " +
            "AND EXISTS (SELECT 1 FROM core_memories WHERE id = :id AND content != :newContent)",
    )
    suspend fun deleteForEditedCoreMemory(id: String, newContent: String)

    /** As [deleteForEditedCoreMemory]. */
    @Query(
        "DELETE FROM memory_sources WHERE episodic_memory_id = :id " +
            "AND EXISTS (SELECT 1 FROM episodic_memories WHERE id = :id AND content != :newContent)",
    )
    suspend fun deleteForEditedEpisodicMemory(id: String, newContent: String)

    @Query("SELECT * FROM memory_sources WHERE core_memory_id = :memoryId ORDER BY said_at ASC, row_id ASC")
    suspend fun getForCoreMemory(memoryId: String): List<MemorySourceEntity>

    @Query("SELECT * FROM memory_sources WHERE episodic_memory_id = :memoryId ORDER BY said_at ASC, row_id ASC")
    suspend fun getForEpisodicMemory(memoryId: String): List<MemorySourceEntity>
}
