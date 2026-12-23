package com.kernel.ai.core.memory.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.kernel.ai.core.memory.entity.MessageEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageDao {

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY timestamp ASC")
    fun observeByConversation(conversationId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY timestamp ASC, rowid ASC")
    suspend fun getByConversation(conversationId: String): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY timestamp DESC, rowid DESC LIMIT 1")
    suspend fun getLatestByConversation(conversationId: String): MessageEntity?
    /** Messages the model may see or index: not forgotten and not a forget command (#2939). */
    @Query("SELECT * FROM messages WHERE forget_state IS NULL ORDER BY timestamp ASC")
    suspend fun getAllForEmbedding(): List<MessageEntity>

    /** The chat's messages in order, with what the forget flow needs to find exchanges (#2875, #2939). Forgotten ones included. */
    @Query("SELECT id, role, forget_state AS forgetState FROM messages WHERE conversationId = :conversationId ORDER BY timestamp ASC, rowid ASC")
    suspend fun chatMarkers(conversationId: String): List<MessageMarker>

    /** Ids of the chat's forgotten or forget-command messages: a distillation checks its sources against these (#2939). */
    @Query("SELECT id FROM messages WHERE conversationId = :conversationId AND forget_state IS NOT NULL")
    suspend fun forgottenIdsInConversation(conversationId: String): List<String>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND timestamp > :since ORDER BY timestamp ASC")
    suspend fun getByConversationSince(conversationId: String, since: Long): List<MessageEntity>

    /** Model-facing reads (#2939): distillation uses these, so forgotten and command turns are never distilled. */
    @Query(
        "SELECT * FROM messages WHERE conversationId = :conversationId AND timestamp > :since " +
            "AND forget_state IS NULL ORDER BY timestamp ASC",
    )
    suspend fun getModelFacingByConversationSince(conversationId: String, since: Long): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND forget_state IS NULL ORDER BY timestamp ASC, rowid ASC")
    suspend fun getModelFacingByConversation(conversationId: String): List<MessageEntity>

    /** Model-facing lookup for recall (#2939): a marked message is never returned to the model. */
    @Query("SELECT * FROM messages WHERE id IN (:ids) AND forget_state IS NULL")
    suspend fun getModelFacingByIds(ids: List<String>): List<MessageEntity>

    @Query("UPDATE messages SET forget_state = :state WHERE id IN (:ids) AND forget_state IS NULL")
    suspend fun markForgetState(ids: List<String>, state: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(message: MessageEntity)

    @Query("UPDATE messages SET content = :content WHERE id = :id")
    suspend fun updateContent(id: String, content: String)

    @Query("UPDATE messages SET content = :content, thinkingText = :thinkingText WHERE id = :id")
    suspend fun updateContentAndThinking(id: String, content: String, thinkingText: String?)

    @Query("SELECT * FROM messages WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<String>): List<MessageEntity>

    @Query("UPDATE messages SET toolCallJson = :toolCallJson WHERE id = :id")
    suspend fun updateToolCallJson(id: String, toolCallJson: String?)

    @Query("UPDATE messages SET exchange_tokens = :tokens WHERE id = :id")
    suspend fun updateExchangeTokens(id: String, tokens: Int?)

    /** #2880: a stored count covers a user message and its reply, so an edit to either drops the counts of the whole chat. */
    @Query("UPDATE messages SET exchange_tokens = NULL WHERE conversationId = (SELECT conversationId FROM messages WHERE id = :id)")
    suspend fun clearExchangeTokensInChatOf(id: String)

    @Query("UPDATE messages SET engine_content = :engineContent WHERE id = :id")
    suspend fun updateEngineContent(id: String, engineContent: String?)
}

/** A message's id, role and forget state, for finding forgotten exchanges (#2939). */
data class MessageMarker(val id: String, val role: String, val forgetState: String?)
