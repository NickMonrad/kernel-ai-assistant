package com.kernel.ai.core.memory.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("conversationId")],
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    /** "user" or "assistant" */
    val role: String,
    val content: String,
    val thinkingText: String?,
    val timestamp: Long,
    val toolCallJson: String? = null,
    /** A framed turn's hand-off text, which the engine keeps in place of the full message (ADR 0023, #2668). Null otherwise. */
    @ColumnInfo(name = "engine_content") val engineContent: String? = null,
    /** #2939: null, "forgotten" (the fact was forgotten) or "command" (a forget request, answer or question). Text stays visible. */
    @ColumnInfo(name = "forget_state") val forgetState: String? = null,
    /**
     * On a reply: the native tokens a history replay of this exchange (the user message and this reply) takes, from the
     * engine's count when the turn ran (#2880). Null when it is not known. The replay then estimates it from the text.
     */
    @ColumnInfo(name = "exchange_tokens") val exchangeTokens: Int? = null,
    /**
     * #2988: true when chat decided not to index this message (#614), so no rebuild or repair indexes it either. False when
     * it is indexed, when no decision was reached, and for messages saved before this column.
     */
    @ColumnInfo(name = "index_excluded", defaultValue = "0") val indexExcluded: Boolean = false,
    /**
     * #1828: when a finished distillation run read this message, or null while it has not. With [forgetState] this is the
     * message's tidying state: forgotten or command means excluded, otherwise a time means done and null means pending.
     * It is per message because the chat's `lastDistilledAt` also covers a message that arrived while the run worked.
     */
    @ColumnInfo(name = "distilled_at") val distilledAt: Long? = null,
)
