package com.kernel.ai.core.memory.repository

import android.util.Log
import androidx.room.withTransaction
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.entity.ChatSummaryEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.rag.forgottenExchangeIds
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import com.kernel.ai.core.memory.vector.VectorStore
import com.kernel.ai.core.memory.vector.dropStraySummaryVectors
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** What a new summary is made from (#2881): [previous], if there is one, and every message after it that may be used. */
class ChatSummarySource internal constructor(
    val conversationId: String,
    val previous: ChatSummaryEntity?,
    /** Oldest first, never empty. */
    val messages: List<MessageEntity>,
    internal val forgetEpoch: Long,
)

/**
 * The stored summary of a chat's earlier messages (#2881, ADR-0025). A chat has at most one: a new one covers all that the
 * one before it covered, and replaces it. Nothing in the app writes one yet (#2882).
 */
@Singleton
class ChatSummaryRepository @Inject constructor(
    private val db: KernelDatabase,
    private val memoryRepository: MemoryRepository,
    private val indexMigration: EmbeddingIndexMigration,
    private val vectorStore: VectorStore,
) {
    /** The summary of this chat that may be used now. Read it each time: a forget can delete it at any moment. */
    suspend fun current(conversationId: String): ChatSummaryEntity? =
        db.chatSummaryDao().latest(conversationId)?.takeIf { db.chatSummaryDao().coveredMessageIds(it).isNotEmpty() }

    /**
     * Reads what a summary up to and including [throughMessageId] is made from. Forgotten exchanges are left out, as in
     * recall. Null when there is nothing new to summarise.
     */
    suspend fun readSource(conversationId: String, throughMessageId: String): ChatSummarySource? {
        // Before the messages: a forget or an undo from here on makes [store] refuse.
        val forgetEpoch = memoryRepository.forgetEpoch()
        val previous = current(conversationId)
        val messages = db.messageDao().getByConversation(conversationId)
        val start = if (previous == null) 0 else messages.indexOfFirst { it.id == previous.lastMessageId } + 1
        val end = messages.indexOfFirst { it.id == throughMessageId }
        if (end < start || (previous != null && start == 0)) return null
        val hidden = forgottenExchangeIds(db.messageDao().chatMarkers(conversationId))
        val usable = messages.subList(start, end + 1).filter { it.id !in hidden }
        return if (usable.isEmpty()) null else ChatSummarySource(conversationId, previous, usable, forgetEpoch)
    }

    /**
     * Saves [text], made from [source], in place of the summary before it, in one transaction. Its vector follows in the
     * background. Null, with nothing changed, when [text] is blank, or when since [source] was read a forget or an undo ran,
     * one of its messages was hidden or deleted, or another summary was saved.
     */
    suspend fun store(source: ChatSummarySource, text: String, schemaVersion: Int): ChatSummaryEntity? {
        if (text.isBlank()) return null
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) {
            val summaries = db.chatSummaryDao()
            val saved = db.withTransaction {
                if (memoryRepository.forgetEpoch() != source.forgetEpoch || ForgetState.isForgetting()) return@withTransaction null
                if (summaries.latest(source.conversationId)?.rowId != source.previous?.rowId) return@withTransaction null
                val markers = db.messageDao().chatMarkers(source.conversationId)
                val usable = markers.map { it.id }.toSet() - forgottenExchangeIds(markers)
                if (source.messages.any { it.id !in usable }) return@withTransaction null
                val summary = ChatSummaryEntity(
                    conversationId = source.conversationId,
                    firstMessageId = source.previous?.firstMessageId ?: source.messages.first().id,
                    lastMessageId = source.messages.last().id,
                    generation = (source.previous?.generation ?: 0) + 1,
                    schemaVersion = schemaVersion,
                    text = text.trim(),
                    createdAt = System.currentTimeMillis(),
                )
                summaries.deleteForConversation(source.conversationId)
                summary.copy(rowId = summaries.insert(summary))
            }
            if (saved == null) {
                Log.i(TAG, "Chat summary not saved: its messages changed since they were read")
            } else {
                vectorStore.dropStraySummaryVectors(summaries)
                // Finds the row without a vector and embeds it in the background.
                indexMigration.ensureCurrent()
            }
            saved
        }
    }

    private companion object {
        const val TAG = "ChatSummary"
    }
}
