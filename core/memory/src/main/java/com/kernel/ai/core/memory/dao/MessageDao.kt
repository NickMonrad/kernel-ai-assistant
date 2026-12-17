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
    @Query("SELECT * FROM messages ORDER BY timestamp ASC")
    suspend fun getAllForEmbedding(): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND timestamp > :since ORDER BY timestamp ASC")
    suspend fun getByConversationSince(conversationId: String, since: Long): List<MessageEntity>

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

    @Query("UPDATE messages SET engine_content = :engineContent WHERE id = :id")
    suspend fun updateEngineContent(id: String, engineContent: String?)
}
