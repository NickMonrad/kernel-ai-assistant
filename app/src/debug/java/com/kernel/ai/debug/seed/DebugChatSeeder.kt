package com.kernel.ai.debug.seed

import java.util.UUID

/** One stored message as the seeder sees it: whether it already has an embedding row. */
data class SeedMessageRow(val id: String, val conversationId: String, val embedded: Boolean)

data class SeedEpisodicRow(val id: String, val conversationId: String)

/**
 * Room-free view of the storage the seeder touches. The Room implementation ([RoomSeedStore]) goes through the
 * production repositories; tests use an in-memory fake.
 */
interface SeedStore {
    suspend fun conversationIds(): List<String>

    suspend fun messageRows(): List<SeedMessageRow>

    suspend fun episodicRows(): List<SeedEpisodicRow>

    suspend fun coreRowCount(): Int

    /**
     * Writes one chat and its messages in one transaction, with the chat's distillation marker set after the last
     * message, so the idle sweep never picks it up. Returns the stored message ids in order.
     */
    suspend fun insertChat(conversationId: String, title: String, messages: List<SeedMessage>): List<String>

    /** Embeds and indexes one message through the production RAG path. Returns nothing; check [hasEmbedding]. */
    suspend fun indexMessage(messageId: String, conversationId: String, content: String)

    suspend fun hasEmbedding(messageId: String): Boolean

    /** Deletes one episodic memory through the production memory repository (removes its vector too). */
    suspend fun deleteEpisodic(episodicId: String)

    /** Deletes one chat through the production conversation delete path (vectors, then cascade). */
    suspend fun deleteConversation(conversationId: String)
}

data class SeedReport(
    val chats: Int,
    val messages: Int,
    val embedded: Int,
    val missingMessageIds: List<String>,
) {
    /** Complete only when every seeded message has its embedding. */
    val complete: Boolean get() = missingMessageIds.isEmpty()
}

data class ClearReport(val chatsDeleted: Int, val episodicDeleted: Int)

data class SeedStatus(
    val seededChats: Int,
    val allChats: Int,
    val seededMessages: Int,
    val seededMessagesEmbedded: Int,
    val allMessages: Int,
    val allMessagesEmbedded: Int,
    val episodicRows: Int,
    val seededEpisodicRows: Int,
    val coreRows: Int,
) {
    val seededMessagesWithoutEmbedding: Int get() = seededMessages - seededMessagesEmbedded
    val allMessagesWithoutEmbedding: Int get() = allMessages - allMessagesEmbedded
}

/** Thrown when SEED would add to chats it already holds. Run CLEAR first. */
class SeedRefusedException(message: String) : IllegalStateException(message)

class DebugChatSeeder(
    private val store: SeedStore,
    private val nonce: () -> String = { UUID.randomUUID().toString().take(8) },
) {

    suspend fun seededChatCount(): Int = store.conversationIds().count(DebugChatSeedPlan::isSeededConversationId)

    /**
     * Writes the corpus for [request]. Refuses when seeded chats already exist, so a repeat seed never doubles them.
     * [log] receives one line per chat, for logcat.
     */
    suspend fun seed(request: SeedRequest, log: (String) -> Unit = {}): SeedReport {
        val existing = seededChatCount()
        if (existing > 0) {
            throw SeedRefusedException("seeded_chats_exist=$existing: run CLEAR before SEED")
        }
        val runNonce = nonce()
        var messageCount = 0
        var embedded = 0
        val missing = mutableListOf<String>()
        SeedCorpus.build(request).forEach { chat ->
            val conversationId = DebugChatSeedPlan.conversationId(request.seed, chat.index, runNonce)
            val messageIds = store.insertChat(conversationId, chat.title, chat.messages)
            messageIds.zip(chat.messages).forEach { (messageId, message) ->
                store.indexMessage(messageId, conversationId, message.content)
                messageCount++
                if (store.hasEmbedding(messageId)) embedded++ else missing += messageId
            }
            log("debug_chat_seed chat=${chat.index}/${request.chats} messages=${messageIds.size} embedded_so_far=$embedded")
        }
        return SeedReport(request.chats, messageCount, embedded, missing)
    }

    /** Deletes only chats whose id carries [DebugChatSeedPlan.ID_PREFIX], with their episodic memories. */
    suspend fun clear(): ClearReport {
        val seeded = store.conversationIds().filter(DebugChatSeedPlan::isSeededConversationId).toSet()
        // Matched by prefix, not by the chat list: an episodic row can outlive its chat.
        var episodicDeleted = 0
        store.episodicRows().filter { DebugChatSeedPlan.isSeededConversationId(it.conversationId) }.forEach {
            store.deleteEpisodic(it.id)
            episodicDeleted++
        }
        seeded.forEach { store.deleteConversation(it) }
        return ClearReport(chatsDeleted = seeded.size, episodicDeleted = episodicDeleted)
    }

    suspend fun status(): SeedStatus = statusOf(
        conversationIds = store.conversationIds(),
        messages = store.messageRows(),
        episodic = store.episodicRows(),
        coreRows = store.coreRowCount(),
    )

    companion object {
        /** Pure counting, separated so the rules are unit-tested. */
        fun statusOf(
            conversationIds: List<String>,
            messages: List<SeedMessageRow>,
            episodic: List<SeedEpisodicRow>,
            coreRows: Int,
        ): SeedStatus {
            val seededIds = conversationIds.filter(DebugChatSeedPlan::isSeededConversationId).toSet()
            val seededMessages = messages.filter { it.conversationId in seededIds }
            return SeedStatus(
                seededChats = seededIds.size,
                allChats = conversationIds.size,
                seededMessages = seededMessages.size,
                seededMessagesEmbedded = seededMessages.count { it.embedded },
                allMessages = messages.size,
                allMessagesEmbedded = messages.count { it.embedded },
                episodicRows = episodic.size,
                seededEpisodicRows = episodic.count { DebugChatSeedPlan.isSeededConversationId(it.conversationId) },
                coreRows = coreRows,
            )
        }
    }
}
