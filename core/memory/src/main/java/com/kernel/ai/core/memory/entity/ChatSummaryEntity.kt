package com.kernel.ai.core.memory.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A summary of the earlier messages of one chat, with the messages it was made from (#2881, ADR-0025). It is prompt state for
 * that chat only: never an episodic memory or a user fact, and never on the Memory screens. The messages stay as they are.
 *
 * It covers every message from [firstMessageId] to [lastMessageId] in the order of the chat. It goes with its chat by the
 * foreign key, and with a covered message that is forgotten through [com.kernel.ai.core.memory.dao.ChatSummaryDao].
 */
@Entity(
    tableName = "chat_summaries",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversation_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("conversation_id")],
)
data class ChatSummaryEntity(
    /** Also the row id of its vector. Never used twice, so a vector left behind cannot belong to a later summary. */
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "row_id") val rowId: Long = 0,
    @ColumnInfo(name = "conversation_id") val conversationId: String,
    @ColumnInfo(name = "first_message_id") val firstMessageId: String,
    @ColumnInfo(name = "last_message_id") val lastMessageId: String,
    /** 1 when it was made from messages alone, otherwise one more than the summary it was made from. */
    val generation: Int,
    /** The version of the prompt and text layout that wrote [text]. The producer sets it. */
    @ColumnInfo(name = "schema_version") val schemaVersion: Int,
    val text: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    val vectorized: Boolean = false,
)
