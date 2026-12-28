package com.kernel.ai.core.memory.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "episodic_memories", indices = [Index("id", unique = true)])
data class EpisodicMemoryEntity(
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0,
    val id: String,  // UUID
    val conversationId: String,
    val content: String,
    val createdAt: Long,
    val accessCount: Int = 0,
    // NOTE: defaults to 0 (not createdAt) due to SQLite migration constraint
    val lastAccessedAt: Long = 0,
    val vectorized: Boolean = false,
    /** One of [MemoryStatus][com.kernel.ai.core.memory.repository.MemoryStatus] (#1828). Only active rows are recalled. */
    @ColumnInfo(name = "status", defaultValue = "active") val status: String = "active",
    /** The `id` of the memory that replaced this one, or null (#1828). */
    @ColumnInfo(name = "superseded_by") val supersededBy: String? = null,
    /**
     * The time of the newest user message of the summarised run, or null. It is not the time of the fact, which may be older:
     * a rule like "the newest fact wins" must not trust it. [createdAt] is when it was saved.
     */
    @ColumnInfo(name = "said_at") val saidAt: Long? = null,
    /** When it stopped being true, or null. */
    @ColumnInfo(name = "valid_to") val validTo: Long? = null,
    /** One of [MemoryOrigin][com.kernel.ai.core.memory.repository.MemoryOrigin]. */
    @ColumnInfo(name = "origin", defaultValue = "unknown") val origin: String = "unknown",
    /** When the user last edited or accepted the saved text, or null. Saying it the first time does not set this. */
    @ColumnInfo(name = "last_confirmed_at") val lastConfirmedAt: Long? = null,
)
