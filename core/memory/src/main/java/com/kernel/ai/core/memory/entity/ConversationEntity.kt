package com.kernel.ai.core.memory.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    val title: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val lastDistilledAt: Long? = null,
    val archivedAt: Long? = null,
    val pinned: Boolean = false,
    @ColumnInfo(name = "sort_order") val sortOrder: Int = 0,
    /** User message whose reply is in flight; set with the message insert, cleared when the turn ends (#2389). */
    val pendingReplyUserMsgId: String? = null,
    /** [com.kernel.ai.core.memory.turn.ProcessToken] of the process that started the pending turn (#2389). */
    val pendingReplyProcessToken: String? = null,
)
