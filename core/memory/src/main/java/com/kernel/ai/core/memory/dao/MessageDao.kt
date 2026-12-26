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
    /** Messages the semantic index may hold: not forgotten, not a forget command (#2939) and not left out by chat (#2988). */
    @Query("SELECT * FROM messages WHERE forget_state IS NULL AND index_excluded = 0 ORDER BY timestamp ASC")
    suspend fun getAllForEmbedding(): List<MessageEntity>

    /** Every message the model may see, including those chat did not index: a forget must reach them too (#2939, #2988). */
    @Query("SELECT * FROM messages WHERE forget_state IS NULL ORDER BY timestamp ASC")
    suspend fun getAllModelFacing(): List<MessageEntity>

    @Query("UPDATE messages SET index_excluded = 1 WHERE id IN (:ids)")
    suspend fun markIndexExcluded(ids: List<String>)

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

    /** Texts of other chats that contain [word], for the check on model-written memories (#2452). [word] holds letters and digits only. */
    @Query(
        "SELECT content FROM messages WHERE conversationId != :conversationId AND forget_state IS NULL " +
            "AND content LIKE '%' || :word || '%' LIMIT :limit",
    )
    suspend fun modelFacingTextsWith(word: String, conversationId: String, limit: Int): List<String>

    @Query("UPDATE messages SET forget_state = :state WHERE id IN (:ids) AND forget_state IS NULL")
    suspend fun markForgetState(ids: List<String>, state: String): Int

    /** The undo of a forget (#2960). A forget command stays one. Returns how many are used again. */
    @Query("UPDATE messages SET forget_state = NULL WHERE id IN (:ids) AND forget_state = 'forgotten'")
    suspend fun unmarkForgotten(ids: List<String>): Int

    /** Whole rows (#2939). Their index rows go with them. */
    @Query("DELETE FROM messages WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>): Int

    /** Records that a finished distillation run read these messages (#1828). */
    @Query("UPDATE messages SET distilled_at = :distilledAtMs WHERE id IN (:ids)")
    suspend fun markDistilled(ids: List<String>, distilledAtMs: Long)

    /** The user messages among [ids] that a memory may name as its source: still stored and not forgotten (#1828, #2939). */
    @Query(
        "SELECT id, conversationId, timestamp, content FROM messages " +
            "WHERE id IN (:ids) AND role = 'user' AND forget_state IS NULL",
    )
    suspend fun getMemorySources(ids: List<String>): List<SourceMessage>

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

    @Query("UPDATE messages SET engine_content = :engineContent WHERE id = :id")
    suspend fun updateEngineContent(id: String, engineContent: String?)
}

/** A message's id, role and forget state, for finding forgotten exchanges (#2939). */
data class MessageMarker(val id: String, val role: String, val forgetState: String?)

/** A user message as the source of a memory (#1828). */
data class SourceMessage(val id: String, val conversationId: String, val timestamp: Long, val content: String)
