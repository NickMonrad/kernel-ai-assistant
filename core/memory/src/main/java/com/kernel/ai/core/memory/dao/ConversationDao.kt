package com.kernel.ai.core.memory.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.kernel.ai.core.memory.entity.ConversationEntity
import kotlinx.coroutines.flow.Flow

/** The search condition of [ConversationDao.searchByTitle]; `:query` has its LIKE wildcards escaped. */
private const val TITLE_OR_FIRST_MESSAGE_MATCHES =
    "COALESCE(title, (SELECT m.content FROM messages m WHERE m.conversationId = conversations.id " +
        "AND m.role = 'user' AND m.forget_state IS NULL ORDER BY m.timestamp ASC, m.rowid ASC LIMIT 1)) " +
        "LIKE '%' || :query || '%' ESCAPE '\\'"

@Dao
interface ConversationDao {

    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE archivedAt IS NULL ORDER BY pinned DESC, sort_order ASC, updatedAt DESC")
    fun observeActive(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE archivedAt IS NOT NULL ORDER BY updatedAt DESC")
    fun observeArchived(): Flow<List<ConversationEntity>>

    /** Counts every conversation, archived included; the first-run welcome is dismissed once this is non-zero. */
    @Query("SELECT COUNT(*) FROM conversations")
    fun observeConversationCount(): Flow<Int>

    @Query("SELECT * FROM conversations WHERE id = :id")
    suspend fun getById(id: String): ConversationEntity?

    @Query("SELECT * FROM conversations WHERE id = :id")
    fun observeById(id: String): Flow<ConversationEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(conversation: ConversationEntity)

    @Update
    suspend fun update(conversation: ConversationEntity)

    @Delete
    suspend fun delete(conversation: ConversationEntity)

    @Query("SELECT rowId FROM episodic_memories WHERE conversationId = :conversationId")
    suspend fun getEpisodicRowIds(conversationId: String): List<Long>

    @Query("DELETE FROM episodic_memories WHERE conversationId = :conversationId")
    suspend fun deleteEpisodicByConversation(conversationId: String)

    /**
     * Deletes a chat and its episodic memories in one transaction (#2941). Messages go with the chat by cascade. If any
     * step fails, nothing is removed. Returns the deleted memories' row ids so the caller can drop their vector entries
     * after the commit. Core memories are not touched.
     */
    @Transaction
    suspend fun deleteConversationWithEpisodic(conversation: ConversationEntity): List<Long> {
        val rowIds = getEpisodicRowIds(conversation.id)
        deleteEpisodicByConversation(conversation.id)
        delete(conversation)
        return rowIds
    }

    @Query("UPDATE conversations SET title = :title, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateTitle(id: String, title: String, updatedAt: Long)

    @Query("UPDATE conversations SET title = NULL WHERE id = :id")
    suspend fun clearTitle(id: String)

    @Query("UPDATE conversations SET updatedAt = :updatedAt WHERE id = :id")
    suspend fun touchUpdatedAt(id: String, updatedAt: Long)

    @Query("UPDATE conversations SET lastDistilledAt = :timestamp WHERE id = :id")
    suspend fun updateLastDistilledAt(id: String, timestamp: Long)

    /**
     * Chats never distilled, or changed since their last distillation, with at least [minMessages] messages in the
     * same window distillation reads (since `lastDistilledAt`, or all messages if never distilled), newest first (#2499).
     * The window matches [MessageDao.getByConversationSince], so a chat counted here is one the run can distil.
     */
    @Query(
        "SELECT * FROM conversations c WHERE (c.lastDistilledAt IS NULL OR c.updatedAt > c.lastDistilledAt) " +
            "AND (SELECT COUNT(*) FROM messages m WHERE m.conversationId = c.id " +
            "AND m.forget_state IS NULL " +
            "AND (c.lastDistilledAt IS NULL OR m.timestamp > c.lastDistilledAt)) >= :minMessages " +
            "ORDER BY c.updatedAt DESC",
    )
    suspend fun getUndistilledCandidates(minMessages: Int): List<ConversationEntity>

    /**
     * Chat search. A chat matches on its title. An untitled chat matches on the user's first message that is not
     * forgotten, so it can still be found (#151) but is not listed for every search (#3151). Jandal's replies don't count:
     * a reply can repeat a forgotten fact.
     */
    @Query("SELECT * FROM conversations WHERE $TITLE_OR_FIRST_MESSAGE_MATCHES ORDER BY updatedAt DESC")
    fun searchByTitle(query: String): Flow<List<ConversationEntity>>

    /** [searchByTitle] for the chats that are not archived. */
    @Query("SELECT * FROM conversations WHERE archivedAt IS NULL AND $TITLE_OR_FIRST_MESSAGE_MATCHES ORDER BY updatedAt DESC")
    fun searchActive(query: String): Flow<List<ConversationEntity>>

    /** [searchByTitle] for the archived chats. */
    @Query("SELECT * FROM conversations WHERE archivedAt IS NOT NULL AND $TITLE_OR_FIRST_MESSAGE_MATCHES ORDER BY updatedAt DESC")
    fun searchArchived(query: String): Flow<List<ConversationEntity>>

    @Query("UPDATE conversations SET pinned = CASE WHEN pinned = 1 THEN 0 ELSE 1 END WHERE id = :id")
    suspend fun togglePin(id: String)

    @Query("UPDATE conversations SET archivedAt = :timestamp WHERE id = :id")
    suspend fun archiveConversation(id: String, timestamp: Long)

    @Query("UPDATE conversations SET archivedAt = NULL WHERE id = :id")
    suspend fun restoreConversation(id: String)

    @Query("UPDATE conversations SET archivedAt = :timestamp WHERE id IN (:ids)")
    suspend fun archiveConversations(ids: Collection<String>, timestamp: Long)

    @Query("UPDATE conversations SET archivedAt = NULL WHERE id IN (:ids)")
    suspend fun restoreConversations(ids: Collection<String>)

    @Query("SELECT id FROM conversations WHERE archivedAt IS NOT NULL AND archivedAt < :cutoffMs")
    suspend fun getArchivedIdsBefore(cutoffMs: Long): List<String>

    @Query("DELETE FROM conversations WHERE archivedAt IS NOT NULL AND archivedAt < :cutoffMs")
    suspend fun deleteArchivedOlderThan(cutoffMs: Long)

    @Query(
        "SELECT rowId FROM episodic_memories WHERE conversationId IN " +
            "(SELECT id FROM conversations WHERE archivedAt IS NOT NULL AND archivedAt < :cutoffMs)",
    )
    suspend fun getArchivedEpisodicRowIds(cutoffMs: Long): List<Long>

    @Query(
        "DELETE FROM episodic_memories WHERE conversationId IN " +
            "(SELECT id FROM conversations WHERE archivedAt IS NOT NULL AND archivedAt < :cutoffMs)",
    )
    suspend fun deleteArchivedEpisodicOlderThan(cutoffMs: Long)

    /**
     * Auto-clean-up of archived chats (#2941): deletes the episodic memories of every archived chat past the cutoff, and
     * the chats, in one transaction. Returns the deleted memories' row ids for vector cleanup. Restored or active chats
     * are not matched.
     */
    @Transaction
    suspend fun deleteArchivedOlderThanWithEpisodic(cutoffMs: Long): List<Long> {
        val rowIds = getArchivedEpisodicRowIds(cutoffMs)
        deleteArchivedEpisodicOlderThan(cutoffMs)
        deleteArchivedOlderThan(cutoffMs)
        return rowIds
    }

    @Query("UPDATE conversations SET pendingReplyUserMsgId = :userMsgId, pendingReplyProcessToken = :processToken WHERE id = :id")
    suspend fun setPendingReply(id: String, userMsgId: String, processToken: String)

    /** Clears the marker only if it still names [userMsgId], so a late end of an older turn cannot clear a newer one. */
    @Query(
        "UPDATE conversations SET pendingReplyUserMsgId = NULL, pendingReplyProcessToken = NULL " +
            "WHERE id = :id AND pendingReplyUserMsgId = :userMsgId",
    )
    suspend fun clearPendingReply(id: String, userMsgId: String)

    @Query("UPDATE conversations SET sort_order = :sortOrder WHERE id = :id")
    suspend fun updateSortOrder(id: String, sortOrder: Int)
}
