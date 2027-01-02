package com.kernel.ai.core.memory.repository

import android.util.Log
import androidx.room.withTransaction
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.dao.ConversationDao
import com.kernel.ai.core.memory.dao.EpisodicMemoryDao
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.dao.MessageEmbeddingDao
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.turn.INTERRUPTED_TURN_NOTICE
import com.kernel.ai.core.memory.turn.LiveTurnRegistry
import com.kernel.ai.core.memory.turn.isCutOff
import com.kernel.ai.core.memory.turn.markerAfterParts
import com.kernel.ai.core.memory.turn.markerProcess
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import com.kernel.ai.core.memory.vector.VectorStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** An interrupted turn that the restore check gave the notice to (#2389). */
data class RecoveredTurn(val sameProcess: Boolean)

@Singleton
class ConversationRepository @Inject constructor(
    private val db: KernelDatabase,
    private val conversationDao: ConversationDao,
    private val messageDao: MessageDao,
    private val embeddingDao: MessageEmbeddingDao,
    private val episodicDao: EpisodicMemoryDao,
    private val vectorStore: VectorStore,
) {

    companion object {
        private const val TAG = "ConversationRepository"
        private const val MESSAGE_VEC_TABLE = "message_embeddings"
    }

    fun observeConversations(): Flow<List<ConversationEntity>> =
        conversationDao.observeAll()

    fun observeActive(): Flow<List<ConversationEntity>> =
        conversationDao.observeActive()

    fun observeArchived(): Flow<List<ConversationEntity>> =
        conversationDao.observeArchived()

    fun observeConversationCount(): Flow<Int> =
        conversationDao.observeConversationCount()

    fun observeConversationById(id: String): Flow<ConversationEntity?> =
        conversationDao.observeById(id)

    fun observeMessages(conversationId: String): Flow<List<MessageEntity>> =
        messageDao.observeByConversation(conversationId)

    suspend fun createConversation(): String {
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        conversationDao.insert(
            ConversationEntity(id = id, title = null, createdAt = now, updatedAt = now)
        )
        return id
    }

    suspend fun addMessage(
        conversationId: String,
        role: String,
        content: String,
        thinkingText: String? = null,
        toolCallJson: String? = null,
        /** The id the chat shows for this message, so the store and the screen agree (#2939). */
        messageId: String = UUID.randomUUID().toString(),
    ): String = insertMessage(messageId, conversationId, role, content, thinkingText, toolCallJson)

    private suspend fun insertMessage(
        id: String,
        conversationId: String,
        role: String,
        content: String,
        thinkingText: String?,
        toolCallJson: String?,
    ): String {
        val now = System.currentTimeMillis()
        messageDao.insert(
            MessageEntity(
                id = id,
                conversationId = conversationId,
                role = role,
                content = content,
                thinkingText = thinkingText,
                timestamp = now,
                toolCallJson = toolCallJson,
            )
        )
        conversationDao.touchUpdatedAt(conversationId, now)
        return id
    }

    /**
     * Marks messages as forget commands (#2939), when the forget flow handled their turn. Their embedding rows go in the
     * same transaction, so a message indexed before it was marked loses its row. Its vector is dropped after the commit.
     */
    suspend fun markForgetCommand(messageIds: List<String>) = mark(messageIds, ForgetState.COMMAND)

    /** See [ForgetState.forgets]: read when a turn starts, and given to [markIfForgotSince] when its reply is saved. */
    fun forgetCount(): Long = ForgetState.forgets()

    /**
     * Marks the saved reply [messageId] as forgotten when a forget runs now, or ran since its turn began at [forgetCountAtStart]
     * (#3050). That forget could not see the reply, and the model wrote it from what it knew before. Returns true when it
     * marked. Call it after the save and before indexing: a forget is then either in the count or finds the saved reply.
     */
    suspend fun markIfForgotSince(messageId: String, forgetCountAtStart: Long): Boolean {
        if (!ForgetState.forgotSince(forgetCountAtStart)) return false
        mark(listOf(messageId), ForgetState.FORGOTTEN)
        return true
    }

    private suspend fun mark(messageIds: List<String>, state: String) = withContext(NonCancellable) {
        val ids = messageIds.distinct()
        if (ids.isEmpty()) return@withContext
        val rowIds = markAndDropRows(ids) {
            messageDao.markForgetState(ids, state)
            db.memorySourceDao().deleteForMessages(ids)
        }
        ForgetState.changed()
        dropVectors(rowIds)
    }

    /**
     * Records that chat decided not to index [messageIds] (#2988), so a rebuild or a repair does not index them. A rebuild
     * may have indexed one between its save and this call, so its index row and vector go too.
     */
    suspend fun excludeFromIndex(messageIds: List<String>) = withContext(NonCancellable) {
        if (messageIds.isEmpty()) return@withContext
        dropVectors(markAndDropRows(messageIds) { messageDao.markIndexExcluded(messageIds) })
    }

    /** Runs [mark] and deletes the messages' index rows in one transaction. Returns those rows, for [dropVectors]. */
    private suspend fun markAndDropRows(ids: List<String>, mark: suspend () -> Unit): List<Long> = db.withTransaction {
        val rows = embeddingDao.getRowIdsForMessages(ids)
        embeddingDao.deleteForMessages(ids)
        mark()
        rows
    }

    private fun dropVectors(rowIds: List<Long>) = rowIds.forEach { rowId ->
        runCatching { vectorStore.delete(EmbeddingIndexMigration.MESSAGE_TABLE, rowId) }
    }

    /** See [ForgetState.version]: changes when any chat's forget marks change in this process (#2939). */
    fun forgetMarkVersion(): Long = ForgetState.version()

    /**
     * Saves a user message under [userMsgId] and marks its reply in flight, in one transaction (#2389). The caller
     * generates [userMsgId] so it can track the turn before this call returns. The turn is registered as live inside
     * the transaction, before the marker commits, so a restore that sees the marker also sees the turn as live.
     * The marker is on the conversation row, so it survives process death. [processToken] identifies the process that
     * owns the turn, for diagnostics.
     */
    suspend fun addUserMessageMarkingPending(
        conversationId: String,
        userMsgId: String,
        content: String,
        processToken: String,
    ): String =
        db.withTransaction {
            insertMessage(userMsgId, conversationId, "user", content, thinkingText = null, toolCallJson = null)
            LiveTurnRegistry.turnStarted(userMsgId)
            conversationDao.setPendingReply(conversationId, userMsgId, processToken)
            userMsgId
        }

    /** Saves a framed user message's hand-off text, which the engine keeps in place of the message (#2668). */
    suspend fun saveEngineContent(userMsgId: String, engineContent: String) {
        messageDao.updateEngineContent(userMsgId, engineContent)
    }

    /** Saves the native tokens that a replay of the exchange ending in [replyId] takes (#2880). */
    suspend fun saveExchangeTokens(replyId: String, tokens: Int) {
        messageDao.updateExchangeTokens(replyId, tokens)
    }

    /**
     * #3384: the first parts of a joined request are done and shown, and the model answers the rest. If the turn is cut off
     * now, the restore check still says so, although the user's message is no longer the last one.
     */
    suspend fun markAnswerStillToCome(conversationId: String, userMsgId: String, processToken: String) {
        db.withTransaction {
            if (conversationDao.getById(conversationId)?.pendingReplyUserMsgId != userMsgId) return@withTransaction
            val last = messageDao.getLatestByConversation(conversationId) ?: return@withTransaction
            conversationDao.setPendingReply(conversationId, userMsgId, markerAfterParts(processToken, last.id))
        }
    }

    /** Clears the in-flight marker when its turn ends, whatever the outcome. Only clears [userMsgId]'s marker (#2389). */
    suspend fun clearPendingReply(conversationId: String, userMsgId: String) {
        conversationDao.clearPendingReply(conversationId, userMsgId)
    }

    /**
     * Restore check (#2389). When the last message is the user message of a marker whose turn is not running in this
     * process, or the last one its finished parts showed ([markAnswerStillToCome]), saves [INTERRUPTED_TURN_NOTICE] and clears the marker in one transaction. Returns null when no notice was
     * saved; otherwise whether the marker was written by [processToken]'s process. Same process means the chat was
     * closed while its turn ran, not a process death.
     */
    suspend fun recoverInterruptedTurn(conversationId: String, processToken: String): RecoveredTurn? =
        db.withTransaction {
            val conversation = conversationDao.getById(conversationId) ?: return@withTransaction null
            val pendingId = conversation.pendingReplyUserMsgId ?: return@withTransaction null
            if (LiveTurnRegistry.isTurnLive(pendingId)) return@withTransaction null
            val last = messageDao.getLatestByConversation(conversationId) ?: return@withTransaction null
            if (!isCutOff(pendingId, conversation.pendingReplyProcessToken, last)) return@withTransaction null
            addMessage(conversationId, "assistant", INTERRUPTED_TURN_NOTICE)
            conversationDao.clearPendingReply(conversationId, pendingId)
            RecoveredTurn(sameProcess = markerProcess(conversation.pendingReplyProcessToken) == processToken)
        }

    suspend fun updateMessage(id: String, content: String, thinkingText: String? = null) {
        messageDao.updateContentAndThinking(id, content, thinkingText)
    }

    suspend fun renameConversation(id: String, title: String) {
        conversationDao.updateTitle(id, title, System.currentTimeMillis())
    }

    /**
     * Deletes a chat, its messages and its episodic memories (#2941). The Room rows go in one transaction, so a failed
     * chat delete keeps its memories. The vector entries are dropped after the commit. A failed vector delete leaves
     * only an unused vector row: recall reads the Room row, which is already gone.
     */
    suspend fun deleteConversation(conversation: ConversationEntity) {
        // Clean up vec entries before Room cascade removes the embedding rows
        withContext(Dispatchers.IO) {
            val rowIds = embeddingDao.getRowIdsForConversation(conversation.id)
            rowIds.forEach { rowId ->
                runCatching { vectorStore.delete(MESSAGE_VEC_TABLE, rowId) }
                    .onFailure { Log.w(TAG, "Failed to delete vec entry rowId=$rowId: ${it.message}") }
            }
        }
        // Not cancellable: once the chat's rows are committed, their vectors must follow, even if the caller is cancelled (#2941).
        withContext(NonCancellable) {
            val episodicRowIds = conversationDao.deleteConversationWithEpisodic(conversation)
            // A forget before this can no longer be undone: what it held may be from this chat (#2960).
            ForgetUndo.clear()
            deleteEpisodicVectors(episodicRowIds)
        }
    }

    /**
     * Orphan pass only (#2941, O1): removes episodic memories whose chat no longer exists, and their vectors. The daily
     * archive clean-up calls this before its retention check, so it runs even when retention is Never.
     */
    suspend fun deleteOrphanEpisodicMemories() {
        withContext(NonCancellable) {
            val rowIds = episodicDao.deleteOrphansReturningRowIds()
            if (rowIds.isNotEmpty()) Log.i(TAG, "Removed ${rowIds.size} orphaned episodic memories")
            deleteEpisodicVectors(rowIds)
        }
    }

    /** Drops vector entries for episodic rows already removed from Room. Best effort: failures are logged, not thrown (#2941). */
    private suspend fun deleteEpisodicVectors(rowIds: List<Long>) {
        if (rowIds.isEmpty()) return
        withContext(Dispatchers.IO) {
            rowIds.forEach { rowId ->
                runCatching { vectorStore.delete(EmbeddingIndexMigration.EPISODIC_TABLE, rowId) }
                    .onFailure { Log.w(TAG, "Failed to delete episodic vec entry rowId=$rowId: ${it.message}") }
            }
        }
    }

    suspend fun togglePin(id: String) {
        conversationDao.togglePin(id)
    }

    suspend fun archiveConversation(id: String) {
        conversationDao.archiveConversation(id, System.currentTimeMillis())
    }

    suspend fun restoreConversation(id: String) {
        conversationDao.restoreConversation(id)
    }

    suspend fun archiveSelected(ids: Set<String>) {
        conversationDao.archiveConversations(ids, System.currentTimeMillis())
    }

    suspend fun restoreSelected(ids: Set<String>) {
        conversationDao.restoreConversations(ids)
    }

    /** Auto-clean-up of archived chats past [cutoffMs]. Deletes their episodic memories too, as a chat delete does (#2941). */
    suspend fun deleteArchivedOlderThan(cutoffMs: Long) {
        val ids = conversationDao.getArchivedIdsBefore(cutoffMs)
        withContext(Dispatchers.IO) {
            ids.forEach { id ->
                val rowIds = embeddingDao.getRowIdsForConversation(id)
                rowIds.forEach { rowId ->
                    runCatching { vectorStore.delete(MESSAGE_VEC_TABLE, rowId) }
                        .onFailure { Log.w(TAG, "Failed to delete vec entry rowId=$rowId: ${it.message}") }
                }
            }
        }
        withContext(NonCancellable) {
            val episodicRowIds = conversationDao.deleteArchivedOlderThanWithEpisodic(cutoffMs)
            if (ids.isNotEmpty()) ForgetUndo.clear()
            deleteEpisodicVectors(episodicRowIds)
        }
    }

    suspend fun reorderConversations(pinnedIds: List<String>, unpinnedIds: List<String>) {
        db.withTransaction {
            pinnedIds.forEachIndexed { index, id -> conversationDao.updateSortOrder(id, index) }
            unpinnedIds.forEachIndexed { index, id -> conversationDao.updateSortOrder(id, index) }
        }
    }

    suspend fun getConversation(id: String): ConversationEntity? =
        conversationDao.getById(id)

    suspend fun getMessagesOnce(conversationId: String): List<MessageEntity> =
        messageDao.getByConversation(conversationId)

    fun searchByTitle(query: String): Flow<List<ConversationEntity>> =
        conversationDao.searchByTitle(query)

    fun searchActive(query: String): Flow<List<ConversationEntity>> =
        conversationDao.searchActive(query)

    fun searchArchived(query: String): Flow<List<ConversationEntity>> =
        conversationDao.searchArchived(query)
}
