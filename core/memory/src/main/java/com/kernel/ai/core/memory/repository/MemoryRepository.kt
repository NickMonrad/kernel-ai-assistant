package com.kernel.ai.core.memory.repository

import com.kernel.ai.core.memory.entity.CoreMemoryEntity
import com.kernel.ai.core.memory.entity.EpisodicMemoryEntity
import com.kernel.ai.core.memory.entity.KiwiMemoryEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.profile.ProfileSentence
import com.kernel.ai.core.memory.profile.ProfileText
import com.kernel.ai.core.memory.profile.UserProfileYaml
import kotlinx.coroutines.flow.Flow

interface MemoryRepository {
    /** Store a volatile, conversation-scoped memory that no single message states. [origin] is a [MemoryOrigin]. */
    suspend fun addEpisodicMemory(
        conversationId: String,
        content: String,
        embeddingVector: FloatArray,
        origin: String = MemoryOrigin.UNKNOWN,
    ): String
    /** True when this chat has an active episodic memory with exactly this text. */
    suspend fun hasEpisodicMemory(conversationId: String, content: String): Boolean
    /**
     * Store a permanent cross-conversation memory. [origin] is a [MemoryOrigin]. [sourceMessageIds] are the messages it came
     * from (#1828): those that are stored user messages and not forgotten are linked, in the transaction that saves it.
     * With [statesFact], only the newest of them whose text passes it is linked; without one, the date said stays unknown.
     */
    suspend fun addCoreMemory(
        content: String,
        source: String = "user",
        embeddingVector: FloatArray,
        category: String = "user",
        term: String = "",
        definition: String = "",
        triggerContext: String = "",
        vibeLevel: Int = 1,
        metadataJson: String = "{}",
        origin: String = MemoryOrigin.UNKNOWN,
        sourceMessageIds: List<String> = emptyList(),
        statesFact: ((String) -> Boolean)? = null,
    ): String
    /** Search BOTH tiers; core ranked above episodic. Agent identity memories use separate topK.
     *  Kiwi (NZ corpus) entries are also searched and merged into the result (using [kiwiTopK]). */
    suspend fun searchMemories(
        queryVector: FloatArray,
        coreTopK: Int = 10,
        episodicTopK: Int = 5,
        identityTopK: Int = 5,
        kiwiTopK: Int = 10,
    ): List<MemorySearchResult>
    /** Observe all core memories (for UI). */
    fun observeCoreMemories(): Flow<List<CoreMemoryEntity>>
    /** Snapshot of all core memories ordered by most-recently-accessed first. */
    suspend fun getAllCoreMemories(): List<CoreMemoryEntity>
    /** Observe the count of stored episodic memories, archived ones included (for UI). */
    fun observeEpisodicCount(): Flow<Int>
    /** Record that core memories with the given [ids] were accessed (increments accessCount). */
    suspend fun recordCoreMemoryAccess(ids: List<String>)
    /**
     * Observe all episodic memories, archived ones included, ordered by most recent first. For the Memory screen and for
     * forgetting, which must reach every stored memory. Anything that feeds an answer must take only active ones (#1828).
     */
    fun observeEpisodicMemories(): Flow<List<EpisodicMemoryEntity>>
    /**
     * Archives episodic memories not saved or recalled in the last 30 days, and those beyond the 500 used last (#1828).
     * Deletes only episodic memories whose chat is gone. Core memories are never touched.
     */
    suspend fun prune()
    /** The user edited a core memory: saves the text, drops the source links of the old text (#1828), optionally updates its vector. */
    suspend fun updateCoreMemory(id: String, newContent: String, newVector: FloatArray? = null)
    /** The user edited an episodic memory: saves the text, drops the source links of the old text (#1828), and re-embeds it. */
    suspend fun updateEpisodicMemory(id: String, newContent: String, newVector: FloatArray)
    /** Count core memories by source (e.g. "jandal_persona"). Used to detect stale seeded flag. */
    suspend fun countCoreMemoriesBySource(source: String): Int
    /** Delete all core memories from a given source (e.g. "jandal_persona") for clean re-seeding. */
    suspend fun deleteAllCoreMemoriesBySource(source: String)

    /**
     * Drop and recreate the core vec table to purge ghost entries (orphaned vec rows with no
     * corresponding Room row). Marks Room rows unvectorized so the semantic-index migration
     * rebuilds all vectors from canonical content on next use.
     */
    suspend fun resetCoreVecTable()

    /** Upsert a kiwi memory entity and its embedding vector into the kiwi vec table. */
    suspend fun upsertKiwiMemory(entity: KiwiMemoryEntity, embeddingVector: FloatArray)
    /**
     * Stores seed rows with their vectors (#3331). The rows go in as one Room insert, so all of them or none are stored.
     * The vectors are written whatever the index state: a later rebuild re-embeds from the stored text. The caller sets
     * its seeded flag only after this returns, so a kill part-way leaves a seed that the next start replaces.
     */
    suspend fun insertKiwiRowsWithVectors(rows: List<Pair<KiwiMemoryEntity, FloatArray>>)
    /** Delete all kiwi memories from a given source (e.g. "jandal_persona") for clean re-seeding. */
    suspend fun deleteAllKiwiMemoriesBySource(source: String)
    /**
     * Drop and recreate the kiwi vec table to purge ghost entries. Marks kiwi rows unvectorized so
     * the semantic-index migration rebuilds all vectors from canonical content on next use.
     */
    suspend fun resetKiwiVecTable()
    /** Observe all kiwi memories (for UI). */
    fun observeAllKiwiMemories(): Flow<List<KiwiMemoryEntity>>
    /** Return all kiwi memories as a snapshot list. */
    suspend fun getAllKiwiMemories(): List<KiwiMemoryEntity>

    /**
     * Messages the forget intent may match: not forgotten and not forget commands (#2939). [excludeMessageId] is the
     * request being handled; it is left out by id.
     */
    suspend fun messagesForForgetMatching(excludeMessageId: String?): List<ForgetMessageSource>

    /**
     * The given memories and every memory they replaced: what [forgetMemoriesAndMessages] deletes for these ids. With the
     * messages each came from, which can only be read before the delete drops the links (#3116).
     */
    suspend fun memoriesToForget(coreIds: List<String>, episodicIds: List<String>): List<ForgetMemorySource>

    /** Counts forgets run in this process. A distillation that read before a forget does not store (#2939). */
    fun forgetEpoch(): Long

    /**
     * A forget question was asked. Counted like a forget, so a distillation that read before the question does not
     * store the fact while the user is still deciding (#2939).
     */
    fun forgetAsked()

    /**
     * Stores distilled [memories] and stamps the chat, in one transaction, unless a forget ran since [forgetEpochAtRead] or
     * marked one of [sourceMessageIds]. Returns false, with nothing stored, when either holds. Vectors are written after
     * the commit. Each memory is linked to every user message of the run: which of them a sentence rests on is not known
     * (#1828). The messages are marked as distilled in the same transaction.
     */
    suspend fun storeDistillation(
        conversationId: String,
        sourceMessageIds: List<String>,
        forgetEpochAtRead: Long,
        memories: List<Pair<String, FloatArray>>,
        distilledAtMs: Long,
    ): Boolean

    /**
     * Forgets the given core and episodic memories, with every memory they replaced and their source links, removes every
     * other memory's link to [messageIds], and marks [messageIds] as forgotten, in one Room transaction, so a
     * crash cannot leave a memory deleted while its message stays searchable (#2939). Vectors go after the commit.
     * The only way to delete a user's memory: "forget X" and the Memory screen both end here (#3116).
     *
     * [profile] takes sentences out of the user profile in the same transaction (#3009): either all of it goes or none.
     *
     * With [undo], what goes is held in memory for a short time, so [undoForget] can bring it back (#2960).
     * @throws ForgetProfileChangedException with nothing changed, when the profile is no longer the text that was matched.
     */
    suspend fun forgetMemoriesAndMessages(
        coreIds: List<String>,
        episodicIds: List<String>,
        messageIds: List<String>,
        profile: ForgetProfileEdit? = null,
        undo: ForgetUndoNote? = null,
    )

    /**
     * Brings back what the last forget removed, in one Room transaction (#2960). Vectors are made again after it. Null when
     * nothing is held: see [ForgetUndo]. [replyId]: only when that message is the reply to that forget. A failure changes
     * nothing, and what is held stays for another try.
     */
    suspend fun undoForget(replyId: String? = null): ForgetUndone?

    /**
     * The messages, oldest first, that the forget with the reply [replyId] hid and that state what was forgotten
     * ([ForgetUndoNote.messagesToDelete]). Empty once it can't be undone any more (#2939).
     */
    suspend fun messagesToDelete(replyId: String): List<MessageEntity>

    /**
     * Deletes [messageIds], which the question showed, and [talkIds]: only those of [messagesToDelete]
     * or that are marked as talk about forgetting. Whole rows, with their index rows and vectors (#2939). They can't come back; an undo still brings
     * back the rest. Null, with nothing deleted, when that forget can't be undone any more. A failure deletes nothing.
     */
    suspend fun deleteHiddenMessages(replyId: String, messageIds: List<String>, talkIds: List<String>): DeletedMessages?
}

/**
 * Takes [sentences] out of the user profile (#3009). [expectedText] is the profile they were found in. [structure] takes the
 * same facts out of the parsed profile, which is what the system prompt uses. No model runs.
 */
class ForgetProfileEdit(
    val expectedText: String,
    val sentences: List<ProfileSentence>,
    val structure: (UserProfileYaml) -> UserProfileYaml,
) {
    val newText: String = ProfileText.without(expectedText, sentences)
}

/** The profile was edited between the matching and the forget, so nothing was forgotten (#3009). */
class ForgetProfileChangedException : IllegalStateException("The user profile changed during a forget")

/** A memory about to be deleted, with the ids of the user messages it is linked to (#3116). */
data class ForgetMemorySource(
    val id: String,
    val content: String,
    val isCore: Boolean,
    /** False for what Jandal ships with or says about itself: no chat message is the source of that. */
    val isUserFact: Boolean,
    val messageIds: List<String>,
)

/** A chat message the forget intent can match, with the text it states (#2939). */
data class ForgetMessageSource(
    val id: String,
    val conversationId: String,
    val role: String,
    val content: String,
)
