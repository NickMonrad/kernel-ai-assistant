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

    @Query("SELECT * FROM memory_sources WHERE core_memory_id = :memoryId ORDER BY said_at ASC, row_id ASC")
    suspend fun getForCoreMemory(memoryId: String): List<MemorySourceEntity>

    @Query("SELECT * FROM memory_sources WHERE episodic_memory_id = :memoryId ORDER BY said_at ASC, row_id ASC")
    suspend fun getForEpisodicMemory(memoryId: String): List<MemorySourceEntity>
}
