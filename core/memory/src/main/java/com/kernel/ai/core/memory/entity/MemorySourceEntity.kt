package com.kernel.ai.core.memory.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One user message that a saved memory came from (#1828). A memory can have several. Exactly one of [coreMemoryId] and
 * [episodicMemoryId] is set.
 *
 * The link belongs to the memory: it goes when the memory goes, by the foreign keys. It has no foreign key to the message
 * or the chat, on purpose. A core memory outlives its chat, and [conversationId] and [saidAt] must outlive it too, to tell
 * in how many chats, and when, the user said it. Forgetting a message removes its links in the same transaction (#2939).
 */
@Entity(
    tableName = "memory_sources",
    foreignKeys = [
        ForeignKey(
            entity = CoreMemoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["core_memory_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = EpisodicMemoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["episodic_memory_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index("core_memory_id", "message_id", unique = true),
        Index("episodic_memory_id", "message_id", unique = true),
        Index("message_id"),
    ],
)
data class MemorySourceEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "row_id") val rowId: Long = 0,
    @ColumnInfo(name = "core_memory_id") val coreMemoryId: String? = null,
    @ColumnInfo(name = "episodic_memory_id") val episodicMemoryId: String? = null,
    @ColumnInfo(name = "message_id") val messageId: String,
    @ColumnInfo(name = "conversation_id") val conversationId: String,
    /** When the user sent the message. */
    @ColumnInfo(name = "said_at") val saidAt: Long,
)
