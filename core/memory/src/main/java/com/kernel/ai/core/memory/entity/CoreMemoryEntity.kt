package com.kernel.ai.core.memory.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "core_memories", indices = [Index("id", unique = true)])
data class CoreMemoryEntity(
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0,
    val id: String,  // UUID
    val content: String,
    val createdAt: Long,
    val lastAccessedAt: Long,
    val accessCount: Int = 0,
    val source: String,  // "user" or "dreaming"
    val vectorized: Boolean = false,
    /** Separates user facts from agent identity (NZ knowledge). Default "user" for backward compat. */
    val category: String = "user",
    // ── NZ truth structured fields (default empty for user memories) ──────────
    /** Short display name for this truth (e.g. "Jandal", "Pavlova"). */
    val term: String = "",
    /** Human-readable explanation injected into the prompt. */
    val definition: String = "",
    /** Hint describing when this truth should surface. */
    val triggerContext: String = "",
    /** Vibe metadata (1 subtle/serious to 5 high-energy); per-vibe cutoffs await calibration. */
    val vibeLevel: Int = 1,
    /** JSON string of metadata tags/era (e.g. {"tags":["food"],"era":"timeless"}). */
    val metadataJson: String = "{}",
    /** One of [MemoryStatus][com.kernel.ai.core.memory.repository.MemoryStatus] (#1828). Only active rows are recalled. */
    @ColumnInfo(name = "status", defaultValue = "active") val status: String = "active",
    /** The `id` of the memory that replaced this one, or null (#1828). */
    @ColumnInfo(name = "superseded_by") val supersededBy: String? = null,
    /** When the user said it, or null when that is not known. [createdAt] is when it was saved. */
    @ColumnInfo(name = "said_at") val saidAt: Long? = null,
    /** When it stopped being true, or null. */
    @ColumnInfo(name = "valid_to") val validTo: Long? = null,
    /** One of [MemoryOrigin][com.kernel.ai.core.memory.repository.MemoryOrigin]. */
    @ColumnInfo(name = "origin", defaultValue = "unknown") val origin: String = "unknown",
    /** When the user last edited or accepted the saved text, or null. Saying it the first time does not set this. */
    @ColumnInfo(name = "last_confirmed_at") val lastConfirmedAt: Long? = null,
)
