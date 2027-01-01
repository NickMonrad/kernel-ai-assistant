package com.kernel.ai.core.memory.repository

import android.util.Log
import androidx.room.withTransaction
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.dao.CoreMemoryDao
import com.kernel.ai.core.memory.dao.EpisodicMemoryDao
import com.kernel.ai.core.memory.dao.KiwiMemoryDao
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.dao.SourceMessage
import com.kernel.ai.core.memory.dao.MessageEmbeddingDao
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.CoreMemoryEntity
import com.kernel.ai.core.memory.entity.EpisodicMemoryEntity
import com.kernel.ai.core.memory.entity.KiwiMemoryEntity
import com.kernel.ai.core.memory.entity.MemorySourceEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.profile.ProfileRemovals
import com.kernel.ai.core.memory.profile.UserProfileYaml
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import com.kernel.ai.core.memory.vector.VectorStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MemoryRepositoryImpl @Inject constructor(
    private val episodicDao: EpisodicMemoryDao,
    private val coreDao: CoreMemoryDao,
    private val kiwiMemoryDao: KiwiMemoryDao,
    private val indexMigration: EmbeddingIndexMigration,
    private val vectorStore: VectorStore,
    private val db: KernelDatabase,
    private val messageDao: MessageDao,
    private val messageEmbeddingDao: MessageEmbeddingDao,
) : MemoryRepository {

    companion object {
        private const val TAG = "KernelAI"
        private const val EPISODIC_VEC_TABLE = "episodic_memories_vec"
        private const val CORE_VEC_TABLE = "core_memories_vec"
        private const val KIWI_VEC_TABLE = "kiwi_memories_vec"
        /** Active episodic memories. Those beyond it are archived. */
        private const val EPISODIC_ACTIVE_MAX = 500
        /** Rows one search may name. Each id is a bound SQL variable, and SQLite allows 32,766. Past this the newest are kept. */
        private const val MAX_SEARCH_ROWS = 30_000
        /** Ids per SQL IN list, well below SQLite's variable limit. */
        private const val IN_LIST_CHUNK = 500
        /** An episodic memory is archived when it was saved, and last recalled, longer ago than this: 30 days. */
        private const val EPISODIC_UNUSED_MS = 30L * 24 * 60 * 60 * 1000
        // Phase B cutoffs are fit per consumer on calibration queries and checked on held-out queries.
        private const val CORE_MAX_DISTANCE = 0.789f
        private const val EPISODIC_MAX_DISTANCE = 0.666f
        private val IDENTITY_MAX_DISTANCE_BY_VIBE = floatArrayOf(0.759f, 0.764f, 0.737f, 0.720f, 0.691f)
        private val KIWI_MAX_DISTANCE_BY_VIBE = floatArrayOf(0.564f, 0.731f, 0.667f, 0.620f, 0.500f)
        private fun maxDistanceForVibe(vibeLevel: Int, limits: FloatArray): Float =
            limits.getOrNull(vibeLevel - 1) ?: -1f
        /** Minimum content length for an episodic entry to be stored by the chat summary and to appear in search results.
         *  Guards against short model hallucinations ("Nick", "You: Here") polluting results. It only catches fragments:
         *  "Moss is a huntaway." is a whole fact in 19 characters (#3307). */
        internal const val MIN_EPISODIC_CONTENT_LENGTH = 12
    }

    private val forgetEpochCounter = java.util.concurrent.atomic.AtomicLong(0L)

    // AtomicBoolean + Mutex for thread-safe lazy table creation
    private val episodicVecTableCreated = AtomicBoolean(false)
    private val episodicVecMutex = Mutex()
    private val coreVecTableCreated = AtomicBoolean(false)
    private val coreVecMutex = Mutex()
    private val coreVecDimensions = AtomicInteger(0)
    private val kiwiVecTableCreated = AtomicBoolean(false)
    private val kiwiVecMutex = Mutex()
    private val kiwiVecDimensions = AtomicInteger(0)

    override suspend fun addEpisodicMemory(
        conversationId: String,
        content: String,
        embeddingVector: FloatArray,
        origin: String,
    ): String {
        val indexCurrent = indexMigration.ensureCurrent()
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val entity = EpisodicMemoryEntity(
            id = id,
            conversationId = conversationId,
            content = content,
            createdAt = now,
            vectorized = false,
            origin = origin,
        )
        // Written only if the conversation still exists, so a distillation that finishes after its chat was deleted
        // cannot put a memory back (#2941).
        val rowId = episodicDao.insertIfConversationLive(entity)
        if (rowId == null) {
            Log.i(TAG, "Episodic memory skipped: conversation no longer exists")
            return id
        }
        writeEpisodicVector(id, rowId, embeddingVector, indexCurrent)
        prune()
        Log.d(TAG, "Added episodic memory id=$id rowId=$rowId")
        return id
    }

    /** Writes the vector of an episodic row that is already stored (#2941 drops it again if the chat went meanwhile). */
    private suspend fun writeEpisodicVector(id: String, rowId: Long, embeddingVector: FloatArray, indexCurrent: Boolean) {
        if (indexCurrent && rowId > 0 && embeddingVector.isNotEmpty()) {
            ensureEpisodicVecTable(embeddingVector.size)
            vectorStore.upsert(EPISODIC_VEC_TABLE, rowId, embeddingVector)
            episodicDao.markVectorized(rowId)
            // The chat may have been deleted while the vector was written. Drop the vector then, so none is left behind (#2941).
            if (episodicDao.getRowIdById(id) == null) {
                runCatching { vectorStore.delete(EPISODIC_VEC_TABLE, rowId) }
                    .onFailure { Log.w(TAG, "Failed to drop vector of deleted episodic rowId=$rowId: ${it.message}") }
            }
        }
    }

    override suspend fun hasEpisodicMemory(conversationId: String, content: String): Boolean =
        episodicDao.existsByConversationAndContent(conversationId, content)

    override suspend fun addCoreMemory(
        content: String,
        source: String,
        embeddingVector: FloatArray,
        category: String,
        term: String,
        definition: String,
        triggerContext: String,
        vibeLevel: Int,
        metadataJson: String,
        origin: String,
        sourceMessageIds: List<String>,
        statesFact: ((String) -> Boolean)?,
    ): String {
        val indexCurrent = indexMigration.ensureCurrent()
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val entity = CoreMemoryEntity(
            id = id,
            content = content,
            createdAt = now,
            lastAccessedAt = now,
            source = source,
            vectorized = false,
            category = category,
            term = term,
            definition = definition,
            triggerContext = triggerContext,
            vibeLevel = vibeLevel,
            metadataJson = metadataJson,
            origin = origin,
            // The user is saying it now, unless a stored source message below gives the time.
            saidAt = now.takeIf { origin == MemoryOrigin.USER_STATED },
        )
        val rowId = if (sourceMessageIds.isEmpty()) {
            coreDao.insert(entity)
        } else {
            // The sources are read in the transaction that links them, so a message forgotten meanwhile gets no link (#2939).
            db.withTransaction {
                val stored = memorySources(sourceMessageIds)
                val sources = if (statesFact == null) stored
                else listOfNotNull(stored.filter { statesFact(it.content) }.maxByOrNull { it.timestamp })
                val inserted = coreDao.insert(entity.copy(saidAt = sources.maxOfOrNull { it.timestamp } ?: entity.saidAt))
                db.memorySourceDao().insertAll(
                    sources.map {
                        MemorySourceEntity(
                            coreMemoryId = id,
                            messageId = it.id,
                            conversationId = it.conversationId,
                            saidAt = it.timestamp,
                        )
                    },
                )
                inserted
            }
        }
        if (indexCurrent && rowId > 0 && embeddingVector.isNotEmpty()) {
            ensureCoreVecTable(embeddingVector.size)
            vectorStore.upsert(CORE_VEC_TABLE, rowId, embeddingVector)
            coreDao.markVectorized(rowId)
        }
        prune()
        Log.d(TAG, "Added core memory id=$id rowId=$rowId source=$source")
        return id
    }

    private suspend fun memorySources(messageIds: List<String>): List<SourceMessage> =
        messageIds.distinct().chunked(IN_LIST_CHUNK).flatMap { messageDao.getMemorySources(it) }

    // Remove flag-guards: persisted vec tables must be searched after app restart.
    // runCatching already swallows "no such table" when no embeddings have been stored.
    override suspend fun searchMemories(
        queryVector: FloatArray,
        coreTopK: Int,
        episodicTopK: Int,
        identityTopK: Int,
        kiwiTopK: Int,
    ): List<MemorySearchResult> {
        if (!indexMigration.ensureCurrent()) return emptyList()
        val results = mutableListOf<MemorySearchResult>()

        runCatching {
            // Retrieve the shared core table once, then apply independent cutoffs after category split. Only active rows are
            // searched, so a replaced or archived near-duplicate takes no place in the top-k (#1828).
            val fetchTopK = coreTopK + identityTopK
            val rawCoreResults = vectorStore.searchInRowIds(
                CORE_VEC_TABLE, queryVector, fetchTopK, coreDao.getActiveRowIds(MAX_SEARCH_ROWS),
            )
            Log.d(TAG, "Core vec search: ${rawCoreResults.size} raw results, distances=${rawCoreResults.map { "%.3f".format(it.distance) }}")
            val rowIds = rawCoreResults.map { it.rowId }
            if (rowIds.isNotEmpty()) {
                val entities = coreDao.getAll().filter { it.vectorized && it.rowId in rowIds }
                val distanceMap = rawCoreResults.associate { it.rowId to it.distance }

                // Split by category before thresholding so each consumer uses its calibrated bound.
                val userEntities = entities
                    .filter { it.category != "agent_identity" && it.source != "jandal_persona" }
                    .filter { (distanceMap[it.rowId] ?: Float.MAX_VALUE) <= CORE_MAX_DISTANCE }
                    .sortedBy { distanceMap[it.rowId] ?: Float.MAX_VALUE }
                    .take(coreTopK)
                val identityEntities = entities
                    .filter { it.category == "agent_identity" }
                    .filter {
                        (distanceMap[it.rowId] ?: Float.MAX_VALUE) <= maxDistanceForVibe(it.vibeLevel, IDENTITY_MAX_DISTANCE_BY_VIBE)
                    }
                    .sortedBy { distanceMap[it.rowId] ?: Float.MAX_VALUE }
                    .take(identityTopK)
                val combined = userEntities + identityEntities

                combined.forEach { entity ->
                    results.add(
                        MemorySearchResult(
                            id = entity.id,
                            content = entity.content,
                            source = "core",
                            score = 1f - (distanceMap[entity.rowId] ?: 1f),
                            lastAccessedAt = entity.lastAccessedAt,
                            term = entity.term,
                            definition = entity.definition,
                        )
                    )
                }
                runCatching {
                    val now = System.currentTimeMillis()
                    coreDao.incrementAccessStatsAndNotify(combined.map { it.id }, now)
                }.onFailure { Log.w(TAG, "incrementAccessStatsAndNotify failed: ${it.message}") }
            }
        }.onFailure { Log.w(TAG, "Core memory search failed: ${it.message}") }

        runCatching {
            if (episodicTopK <= 0) return@runCatching
            val rawEpisodicResults = vectorStore.searchInRowIds(
                EPISODIC_VEC_TABLE, queryVector, episodicTopK, episodicDao.getActiveRowIds(MAX_SEARCH_ROWS),
            )
            Log.d(TAG, "Episodic vec search: ${rawEpisodicResults.size} raw results, distances=${rawEpisodicResults.map { "%.4f".format(it.distance) }}")
            val episodicResults = rawEpisodicResults.filter { it.distance <= EPISODIC_MAX_DISTANCE }
            val rowIds = episodicResults.map { it.rowId }
            if (rowIds.isNotEmpty()) {
                // Only rows whose conversation still exists: a memory of a deleted chat is never recalled (#2941).
                val entities = episodicDao.getLiveByRowIds(rowIds)
                    .filter { it.vectorized && it.rowId in rowIds && it.content.length >= MIN_EPISODIC_CONTENT_LENGTH }
                val distanceMap = episodicResults.associate { it.rowId to it.distance }
                entities.forEach { entity ->
                    results.add(
                        MemorySearchResult(
                            id = entity.id,
                            content = entity.content,
                            source = "episodic",
                            score = 1f - (distanceMap[entity.rowId] ?: 1f),
                            lastAccessedAt = entity.lastAccessedAt,
                            conversationId = entity.conversationId,
                        )
                    )
                }
                // A recalled memory is not archived for another 30 days (#167, #1828)
                val now = System.currentTimeMillis()
                entities.forEach { entity ->
                    runCatching {
                        episodicDao.updateLastAccessedAt(entity.id, now)
                    }.onFailure { Log.w(TAG, "updateLastAccessedAt failed for ${entity.id}: ${it.message}") }
                }
            }
        }.onFailure { Log.w(TAG, "Episodic memory search failed: ${it.message}") }

        // ── Kiwi (NZ corpus) search ────────────────────────────────────────
        if (kiwiTopK > 0) {
            runCatching {
                val rawKiwiResults = vectorStore.search(KIWI_VEC_TABLE, queryVector, kiwiTopK)
                Log.d(TAG, "Kiwi vec search: ${rawKiwiResults.size} raw results, distances=${rawKiwiResults.map { "%.3f".format(it.distance) }}")
                val rowIds = rawKiwiResults.map { it.rowId }
                if (rowIds.isNotEmpty()) {
                    val entities = kiwiMemoryDao.getByRowIds(rowIds)
                    val distanceMap = rawKiwiResults.associate { it.rowId to it.distance }
                    val filtered = entities
                        .filter {
                            (distanceMap[it.rowId] ?: Float.MAX_VALUE) <= maxDistanceForVibe(it.vibeLevel, KIWI_MAX_DISTANCE_BY_VIBE)
                        }
                        .sortedBy { distanceMap[it.rowId] ?: Float.MAX_VALUE }
                        .take(kiwiTopK)
                    filtered.forEach { entity ->
                        results.add(
                            MemorySearchResult(
                                id = entity.id,
                                content = entity.content,
                                source = "kiwi",
                                score = 1f - (distanceMap[entity.rowId] ?: 1f),
                                lastAccessedAt = entity.lastAccessedAt,
                                term = entity.term,
                                definition = entity.definition,
                            )
                        )
                    }
                    runCatching {
                        val now = System.currentTimeMillis()
                        kiwiMemoryDao.incrementAccessStatsAndNotify(filtered.map { it.id }, now)
                    }.onFailure { Log.w(TAG, "kiwi incrementAccessStats failed: ${it.message}") }
                }
            }.onFailure { Log.w(TAG, "Kiwi memory search failed: ${it.message}") }
        }

        return results
    }

    private class DeletedRows(val core: List<Long>, val episodic: List<Long>)

    /**
     * Deletes the memories, every memory they replaced, and so on down the chain, in either table (#1828). Their source links
     * go by foreign key. A memory that replaced one of them stays. Call it in a transaction, then [deleteVectors] after it.
     * Rows are deleted before the next step looks, so a loop in the chain ends.
     */
    private suspend fun deleteWithReplaced(coreIds: List<String>, episodicIds: List<String>): DeletedRows {
        val coreRows = mutableListOf<Long>()
        val episodicRows = mutableListOf<Long>()
        var core = coreIds.distinct()
        var episodic = episodicIds.distinct()
        while (core.isNotEmpty() || episodic.isNotEmpty()) {
            core.forEach { id -> coreDao.getRowIdAndDelete(id)?.let(coreRows::add) }
            episodic.forEach { id -> episodicDao.getRowIdAndDelete(id)?.let(episodicRows::add) }
            val deleted = (core + episodic).chunked(IN_LIST_CHUNK)
            core = deleted.flatMap { coreDao.getIdsReplacedBy(it) }
            episodic = deleted.flatMap { episodicDao.getIdsReplacedBy(it) }
        }
        return DeletedRows(coreRows, episodicRows)
    }

    /** After the commit. A failure leaves only a vector with no row, which is never recalled and which the next check drops. */
    private suspend fun deleteVectors(rows: DeletedRows, messageRows: List<Long> = emptyList()) = withContext(Dispatchers.IO) {
        fun drop(table: String, rowId: Long) = runCatching { vectorStore.delete(table, rowId) }
            .onFailure { Log.w(TAG, "vec delete failed table=$table rowId=$rowId: ${it.message}") }
        rows.core.forEach { drop(CORE_VEC_TABLE, it) }
        rows.episodic.forEach { drop(EPISODIC_VEC_TABLE, it) }
        messageRows.forEach { drop(EmbeddingIndexMigration.MESSAGE_TABLE, it) }
    }

    override suspend fun updateCoreMemory(id: String, newContent: String, newVector: FloatArray?) {
        val indexCurrent = indexMigration.ensureCurrent()
        db.withTransaction {
            db.memorySourceDao().deleteForEditedCoreMemory(id, newContent)
            coreDao.updateContent(id, newContent, System.currentTimeMillis())
        }
        val rowId = coreDao.getRowIdById(id)
        if (indexCurrent && newVector != null && newVector.isNotEmpty() && rowId != null && rowId > 0) {
            ensureCoreVecTable(newVector.size)
            vectorStore.upsert(CORE_VEC_TABLE, rowId, newVector)
            coreDao.markVectorized(rowId)
        }
        Log.d(TAG, "Updated core memory id=$id")
    }

    override suspend fun updateEpisodicMemory(id: String, newContent: String, newVector: FloatArray) {
        val indexCurrent = indexMigration.ensureCurrent()
        db.withTransaction {
            db.memorySourceDao().deleteForEditedEpisodicMemory(id, newContent)
            episodicDao.updateContent(id, newContent, System.currentTimeMillis())
        }
        val rowId = episodicDao.getRowIdById(id)
        if (indexCurrent && newVector.isNotEmpty() && rowId != null && rowId > 0) {
            ensureEpisodicVecTable(newVector.size)
            vectorStore.upsert(EPISODIC_VEC_TABLE, rowId, newVector)
            episodicDao.markVectorized(rowId)
        }
        Log.d(TAG, "Updated episodic memory id=$id")
    }

    override fun observeCoreMemories(): Flow<List<CoreMemoryEntity>> = coreDao.observeAll()

    override suspend fun getAllCoreMemories(): List<CoreMemoryEntity> = coreDao.getAll()

    override fun observeEpisodicCount(): Flow<Int> = episodicDao.observeCount()

    override fun observeEpisodicMemories(): Flow<List<EpisodicMemoryEntity>> = episodicDao.observeAll()

    override suspend fun recordCoreMemoryAccess(ids: List<String>) {
        if (ids.isEmpty()) return
        runCatching {
            val now = System.currentTimeMillis()
            coreDao.incrementAccessStatsAndNotify(ids, now)
            Log.d(TAG, "Recorded access for ${ids.size} core memories")
        }.onFailure { Log.w(TAG, "recordCoreMemoryAccess failed: ${it.message}") }
    }

    override suspend fun messagesForForgetMatching(excludeMessageId: String?): List<ForgetMessageSource> =
        withContext(Dispatchers.IO) {
            // The request being handled is left out by id: a repeated request or another message cannot stand in for it.
            messageDao.getAllModelFacing()
                .filter { it.id != excludeMessageId }
                .map { ForgetMessageSource(it.id, it.conversationId, it.role, it.content) }
        }

    override suspend fun memoriesToForget(coreIds: List<String>, episodicIds: List<String>): List<ForgetMemorySource> =
        withContext(Dispatchers.IO) {
            db.withTransaction {
                val core = coreDao.getAll()
                val episodic = episodicDao.getAll()
                val going = withReplaced(coreIds + episodicIds, core, episodic)
                core.filter { it.id in going }.map { m ->
                    val links = db.memorySourceDao().getForCoreMemory(m.id).map { it.messageId }
                    ForgetMemorySource(m.id, m.content, isCore = true, isUserFact = m.category == "user", messageIds = links)
                } + episodic.filter { it.id in going }.map { m ->
                    val links = db.memorySourceDao().getForEpisodicMemory(m.id).map { it.messageId }
                    ForgetMemorySource(m.id, m.content, isCore = false, isUserFact = true, messageIds = links)
                }
            }
        }

    /** The same chain as [deleteWithReplaced]: ids are UUIDs, so one set serves both tables. */
    private fun withReplaced(ids: List<String>, core: List<CoreMemoryEntity>, episodic: List<EpisodicMemoryEntity>): Set<String> {
        val replaced = (core.map { it.supersededBy to it.id } + episodic.map { it.supersededBy to it.id })
            .groupBy({ it.first }, { it.second })
        val going = LinkedHashSet<String>()
        var next: List<String> = ids.distinct()
        while (next.isNotEmpty()) next = next.filter(going::add).flatMap { replaced[it].orEmpty() }
        return going
    }

    override fun forgetEpoch(): Long = forgetEpochCounter.get()

    override fun forgetAsked() {
        forgetEpochCounter.incrementAndGet()
    }

    override suspend fun storeDistillation(
        conversationId: String,
        sourceMessageIds: List<String>,
        forgetEpochAtRead: Long,
        memories: List<Pair<String, FloatArray>>,
        distilledAtMs: Long,
    ): Boolean {
        // Brought current before the transaction: a rebuild holds the index lock and needs the database, so waiting for
        // it inside a transaction could deadlock (#2939).
        val indexCurrent = indexMigration.ensureCurrent()
        val now = System.currentTimeMillis()
        val written: List<Triple<String, Long?, FloatArray>> = withContext(Dispatchers.IO) {
            db.withTransaction {
                if (forgetEpochCounter.get() != forgetEpochAtRead || ForgetState.isForgetting()) return@withTransaction null
                val forgotten = messageDao.forgottenIdsInConversation(conversationId).toSet()
                if (sourceMessageIds.any { it in forgotten }) return@withTransaction null
                val sources = memorySources(sourceMessageIds)
                val saidAt = sources.maxOfOrNull { it.timestamp }
                val rows = memories.map { (content, vector) ->
                    val id = UUID.randomUUID().toString()
                    val entity = EpisodicMemoryEntity(
                        id = id,
                        conversationId = conversationId,
                        content = content,
                        createdAt = now,
                        vectorized = false,
                        origin = MemoryOrigin.MODEL_EXTRACTED,
                        saidAt = saidAt,
                    )
                    val rowId = episodicDao.insertIfConversationLive(entity)
                    if (rowId != null) {
                        db.memorySourceDao().insertAll(
                            sources.map {
                                MemorySourceEntity(
                                    episodicMemoryId = id,
                                    messageId = it.id,
                                    conversationId = it.conversationId,
                                    saidAt = it.timestamp,
                                )
                            },
                        )
                    }
                    Triple(id, rowId, vector)
                }
                sourceMessageIds.chunked(IN_LIST_CHUNK).forEach { messageDao.markDistilled(it, distilledAtMs) }
                db.conversationDao().updateLastDistilledAt(conversationId, distilledAtMs)
                rows
            }
        } ?: return false
        // Vectors after the commit: only rows and the chat's stamp are in the transaction.
        written.forEach { (id, rowId, vector) ->
            if (rowId == null) Log.i(TAG, "Distilled memory skipped: conversation no longer exists")
            else writeEpisodicVector(id, rowId, vector, indexCurrent)
        }
        prune()
        return true
    }

    override suspend fun forgetMemoriesAndMessages(
        coreIds: List<String>,
        episodicIds: List<String>,
        messageIds: List<String>,
        profile: ForgetProfileEdit?,
        undo: ForgetUndoNote?,
    ) = withContext<Unit>(NonCancellable) {
        indexMigration.ensureCurrent()
        var held: ForgetUndo.Held? = null
        val messageRows = mutableListOf<Long>()
        val ids = messageIds.distinct()
        val deleted = db.withTransaction {
            val before = undo?.let { readForUndo(coreIds + episodicIds, ids, profile, it) }
            if (profile != null) removeFromProfile(profile)
            val rows = deleteWithReplaced(coreIds, episodicIds)
            if (ids.isNotEmpty()) {
                messageRows += messageEmbeddingDao.getRowIdsForMessages(ids)
                messageEmbeddingDao.deleteForMessages(ids)
                messageDao.markForgetState(ids, ForgetState.FORGOTTEN)
                // A memory that stays must not name a forgotten message as its source (#1828).
                db.memorySourceDao().deleteForMessages(ids)
            }
            // Counted even when nothing was marked: a memory deleted alone also stops an in-flight distillation (#2939).
            forgetEpochCounter.incrementAndGet()
            ForgetState.forgetRan()
            if (profile != null) ProfileRemovals.add(profile.sentences)
            held = before?.invoke(ForgetState.forgets())
            rows
        }
        // Only now is it forgotten. A forget without an undo ends the undo of the one before it.
        held?.let(ForgetUndo::keep) ?: ForgetUndo.clear()
        // Vectors go after the commit. A failure leaves only an orphan vector, which the next rebuild drops.
        deleteVectors(deleted, messageRows)
        if (ids.isNotEmpty()) ForgetState.changed()
        Log.i(TAG, "Forgot ${deleted.core.size} core and ${deleted.episodic.size} episodic memories, ${ids.size} messages")
    }

    /** Reads in the forget's transaction, before it changes anything, what an undo must put back (#2960). */
    private suspend fun readForUndo(
        memoryIds: List<String>,
        messageIds: List<String>,
        edit: ForgetProfileEdit?,
        note: ForgetUndoNote,
    ): (Long) -> ForgetUndo.Held {
        val core = coreDao.getAll()
        val episodic = episodicDao.getAll()
        val going = withReplaced(memoryIds, core, episodic)
        val sources = db.memorySourceDao()
        val links = core.filter { it.id in going }.flatMap { sources.getForCoreMemory(it.id) } +
            episodic.filter { it.id in going }.flatMap { sources.getForEpisodicMemory(it.id) } + sources.getForMessages(messageIds)
        val linked = links.mapNotNull { it.coreMemoryId ?: it.episodicMemoryId }.toSet() - going
        val texts = (core.map { it.id to it.content } + episodic.map { it.id to it.content }).filter { it.first in linked }.toMap()
        // Those already marked are not in the list: another forget hid them, and an undo of this one must not show them.
        val hidden = messageDao.getModelFacingByIds(messageIds).map { it.id }
        val indexRows = messageEmbeddingDao.getByRowIds(messageEmbeddingDao.getRowIdsForMessages(messageIds))
        val profile = if (edit == null) null else db.userProfileDao().get()
        return { forgets ->
            ForgetUndo.Held(
                core.filter { it.id in going }, episodic.filter { it.id in going }, links.distinctBy { it.rowId }, texts, hidden,
                indexRows, profile, edit?.newText, edit?.sentences.orEmpty().map { it.text }, note, forgets,
            )
        }
    }

    override suspend fun undoForget(replyId: String?): ForgetUndone? = withContext(NonCancellable) {
        val slot = ForgetUndo.take(replyId) ?: return@withContext null
        val done = try {
            // A later forget may have run since the take. It can have hidden the same messages, so nothing comes back.
            db.withTransaction { if (ForgetState.forgets() == slot.held.forgets) restore(slot.held) else null }
        } catch (e: Throwable) {
            ForgetUndo.putBack(slot)
            throw e
        } ?: return@withContext null
        ForgetState.changed()
        indexMigration.indexAgain(slot.held.indexRows.map { it.messageId })
        Log.i(TAG, "Undid a forget: ${slot.held.core.size} core and ${slot.held.episodic.size} episodic memories, ${done.messages} messages")
        done
    }

    /** In one transaction. The rows come back with their own row ids, so nothing that points at them changes. */
    private suspend fun restore(held: ForgetUndo.Held): ForgetUndone {
        // A chat summary that is being written now has not read the messages that come back, so it is not stored (#2939).
        forgetEpochCounter.incrementAndGet()
        // Told again since the forget: that memory stays, and what the old one replaced or was linked to is now its own.
        val savedAgain = coreDao.getAll().filter { it.category == "user" && it.status == MemoryStatus.ACTIVE }
        val nowIs = held.core.filter { it.status == MemoryStatus.ACTIVE }.mapNotNull { old ->
            savedAgain.firstOrNull { it.content.equals(old.content, ignoreCase = true) }?.let { old.id to it.id }
        }.toMap()
        fun currentId(id: String?) = nowIs[id] ?: id
        held.core.filter { it.id !in nowIs }.forEach { coreDao.insert(it.copy(vectorized = false, supersededBy = currentId(it.supersededBy))) }
        val liveChats = held.episodic.map { it.conversationId }.distinct().filter { db.conversationDao().getById(it) != null }
        val (episodic, lost) = held.episodic.partition { it.conversationId in liveChats }
        episodic.forEach { episodicDao.restore(it.copy(vectorized = false, supersededBy = currentId(it.supersededBy))) }

        val texts = (coreDao.getAll().map { it.id to it.content } + episodicDao.getAll().map { it.id to it.content }).toMap()
        db.memorySourceDao().insertAll(
            held.links.map { it.copy(coreMemoryId = currentId(it.coreMemoryId)) }.filter {
                val id = it.coreMemoryId ?: it.episodicMemoryId
                id in texts && (id !in held.linkedText || held.linkedText[id] == texts[id])
            },
        )
        val messages = if (held.messageIds.isEmpty()) 0 else messageDao.unmarkForgotten(held.messageIds)
        held.indexRows.forEach { messageEmbeddingDao.insertIfModelFacing(it) }

        val isProfileSame = held.profile != null && db.userProfileDao().get()?.profileText == held.profileAfter
        if (isProfileSame) held.profile?.let { db.userProfileDao().upsert(it) }
        return ForgetUndone(
            memories = held.core.filter { it.id in held.note.memoryIds }.map { it.content } +
                episodic.filter { it.id in held.note.memoryIds }.map { it.content },
            summaries = episodic.count { it.id in held.note.summaryIds },
            lostSummaries = lost.count { it.id in held.note.summaryIds || it.id in held.note.memoryIds },
            messages = messages,
            lostMessages = held.messageIds.size - messages,
            profile = held.profileSentences,
            isProfileLost = held.profile != null && !isProfileSame,
            dates = held.note.dates,
            replacement = held.note.replacement,
        )
    }

    override suspend fun messagesToDelete(replyId: String): List<MessageEntity> =
        messageDao.getByIds(ForgetUndo.messagesToDelete(replyId)).filter { it.forgetState == ForgetState.FORGOTTEN }.sortedBy { it.timestamp }

    override suspend fun deleteHiddenMessages(replyId: String, messageIds: List<String>, talkIds: List<String>) = withContext(NonCancellable) {
        val slot = ForgetUndo.take(replyId) ?: return@withContext null
        var vectorRows = emptyList<Long>()
        val gone = try {
            db.withTransaction {
                if (ForgetState.forgets() != slot.held.forgets) return@withTransaction null
                val rows = messageDao.getByIds(messageIds + talkIds).filter {
                    if (it.id in slot.held.messageIds) it.forgetState == ForgetState.FORGOTTEN && it.id in slot.held.toDelete else it.forgetState == ForgetState.COMMAND
                }
                val ids = rows.map { it.id }
                // The forget dropped their index rows and vectors already. This also gets a vector that it failed to drop.
                vectorRows = messageEmbeddingDao.getRowIdsForMessages(ids) + slot.held.indexRows.filter { it.messageId in ids }.map { it.rowId }
                messageDao.deleteByIds(ids)
                val chats = rows.map { it.conversationId }.distinct().mapNotNull { db.conversationDao().getById(it) }
                val (untitled, titled) = chats.filter { it.title != null }.partition { chat -> rows.any { it.isTitleOf(chat) } }
                untitled.forEach { db.conversationDao().clearTitle(it.id) }
                rows to DeletedMessages(
                    count = ids.count { it in messageIds },
                    canUndo = slot.held.without(ids.toSet()) != null,
                    untitledChats = untitled.map { it.id }.toSet(),
                    hasTitleLeft = titled.isNotEmpty(),
                )
            }
        } catch (e: Throwable) {
            ForgetUndo.putBack(slot)
            throw e
        } ?: return@withContext null
        val (rows, result) = gone
        val ids = rows.map { it.id }.toSet()
        slot.held.without(ids)?.let { ForgetUndo.putBackRest(slot, it) }
        ForgetState.remove(ids)
        vectorRows.distinct().forEach { runCatching { vectorStore.delete(EmbeddingIndexMigration.MESSAGE_TABLE, it) } }
        Log.i(TAG, "Deleted ${result.count} forgotten messages and ${ids.size - result.count} about forgetting them")
        result
    }

    /** The chat named itself after its first message: see the placeholder title in ChatViewModel. */
    private fun MessageEntity.isTitleOf(chat: ConversationEntity) = chat.title == content.trim().replace('\n', ' ').take(40) + "…"

    /** In the forget's transaction, so it throws before anything else is written (#3009). */
    private suspend fun removeFromProfile(edit: ForgetProfileEdit) {
        val dao = db.userProfileDao()
        val stored = dao.get()?.takeIf { it.profileText == edit.expectedText } ?: throw ForgetProfileChangedException()
        val structure = stored.structuredJson?.takeIf { edit.newText.isNotBlank() }?.let(UserProfileYaml::fromJson)
            ?.let(edit.structure)?.takeUnless { it.isEmpty() }
        dao.upsert(stored.copy(profileText = edit.newText, updatedAt = System.currentTimeMillis(), structuredJson = structure?.toJson()))
    }

    /**
     * Archives old and surplus episodic memories (#1828). Only memories whose chat is gone are deleted. An archived memory
     * keeps its row, its source links and its vector, so a delete or a forget removes it like any other memory. Search passes
     * only the active row ids, so the vector takes no place in the results.
     */
    override suspend fun prune() {
        indexMigration.ensureCurrent()

        // Orphan clean-up (#2941): episodic memories whose chat was deleted before chat deletes removed them. Runs on
        // every prune, so the leftovers go at the first memory saved after the update.
        val orphanRowIds = episodicDao.deleteOrphansReturningRowIds()
        if (orphanRowIds.isNotEmpty()) Log.i(TAG, "Removed ${orphanRowIds.size} orphaned episodic memories")
        orphanRowIds.forEach { runCatching { vectorStore.delete(EPISODIC_VEC_TABLE, it) } }

        val archived = episodicDao.archiveUnusedSince(System.currentTimeMillis() - EPISODIC_UNUSED_MS) +
            episodicDao.archiveAllButNewest(EPISODIC_ACTIVE_MAX)
        if (archived > 0) Log.i(TAG, "Archived $archived episodic memories")

        // Core memories are never pruned: the user saved them, so only the user deletes them (#2940, #1828).
    }

    private suspend fun ensureEpisodicVecTable(dimensions: Int) {
        if (episodicVecTableCreated.get()) return
        episodicVecMutex.withLock {
            if (!episodicVecTableCreated.get()) {
                vectorStore.createTable(EPISODIC_VEC_TABLE, dimensions)
                episodicVecTableCreated.set(true)
                Log.i(TAG, "Created episodic vec table dim=$dimensions")
            }
        }
    }

    private suspend fun ensureCoreVecTable(dimensions: Int) {
        if (coreVecTableCreated.get()) return
        coreVecMutex.withLock {
            if (!coreVecTableCreated.get()) {
                vectorStore.createTable(CORE_VEC_TABLE, dimensions)
                coreVecDimensions.set(dimensions)
                coreVecTableCreated.set(true)
                Log.i(TAG, "Created core vec table dim=$dimensions")
            }
        }
    }

    private suspend fun ensureKiwiVecTable(dimensions: Int) {
        if (kiwiVecTableCreated.get()) return
        kiwiVecMutex.withLock {
            if (!kiwiVecTableCreated.get()) {
                vectorStore.createTable(KIWI_VEC_TABLE, dimensions)
                kiwiVecDimensions.set(dimensions)
                kiwiVecTableCreated.set(true)
                Log.i(TAG, "Created kiwi vec table dim=$dimensions")
            }
        }
    }

    override suspend fun countCoreMemoriesBySource(source: String): Int =
        coreDao.countBySource(source)

    override suspend fun deleteAllCoreMemoriesBySource(source: String) {
        indexMigration.ensureCurrent()
        val rowIds = coreDao.getRowIdsAndDeleteBySource(source)
        rowIds.forEach { rowId ->
            runCatching { vectorStore.delete(CORE_VEC_TABLE, rowId) }
                .onFailure { Log.w(TAG, "core vec delete failed rowId=$rowId: ${it.message}") }
        }
    }

    override suspend fun resetCoreVecTable() {
        if (!indexMigration.ensureCurrent()) {
            coreDao.markAllUnvectorized()
            return
        }
        coreVecMutex.withLock {
            val dim = coreVecDimensions.get()
            vectorStore.dropTable(CORE_VEC_TABLE)
            if (dim > 0) {
                vectorStore.createTable(CORE_VEC_TABLE, dim)
                Log.i(TAG, "Reset core vec table dim=$dim — all ghost entries purged")
            } else {
                Log.i(TAG, "Reset core vec table — will recreate lazily (dim not yet known)")
            }
            coreVecTableCreated.set(dim > 0)
        }
        coreDao.markAllUnvectorized()
    }

    override suspend fun upsertKiwiMemory(entity: KiwiMemoryEntity, embeddingVector: FloatArray) {
        val indexCurrent = indexMigration.ensureCurrent()
        val rowId = kiwiMemoryDao.insert(entity)
        if (indexCurrent && rowId > 0 && embeddingVector.isNotEmpty()) {
            ensureKiwiVecTable(embeddingVector.size)
            vectorStore.upsert(KIWI_VEC_TABLE, rowId, embeddingVector)
            kiwiMemoryDao.markVectorized(rowId)
        }
        Log.d(TAG, "Upserted kiwi memory id=${entity.id} rowId=$rowId")
    }

    override suspend fun deleteAllKiwiMemoriesBySource(source: String) {
        indexMigration.ensureCurrent()
        val rowIds = kiwiMemoryDao.getRowIdsBySource(source)
        rowIds.forEach { runCatching { vectorStore.delete(KIWI_VEC_TABLE, it) } }
        kiwiMemoryDao.deleteBySource(source)
    }

    override suspend fun insertKiwiRowsWithVectors(rows: List<Pair<KiwiMemoryEntity, FloatArray>>) {
        if (rows.isEmpty()) return
        val dimensions = rows.first().second.size
        require(dimensions > 0 && rows.all { it.second.size == dimensions }) { "Seed vectors must share one dimension" }
        // Checked first: a rebuild drops and recreates the vec tables. While one runs, a vector written now would hit a
        // missing table, so the rows go in unvectorized and the rebuild fills them from the shipped vectors (#3331 H1).
        val indexCurrent = indexMigration.ensureCurrent()
        val rowIds = kiwiMemoryDao.insertAll(rows.map { it.first })
        if (!indexCurrent) {
            Log.i(TAG, "Stored ${rows.size} kiwi seed rows; the index is rebuilding, so their vectors come from the rebuild")
            return
        }
        ensureKiwiVecTable(dimensions)
        var vectorized = 0
        rows.forEachIndexed { index, (_, vector) ->
            val rowId = rowIds[index]
            // OnConflict IGNORE returns -1 for a row whose id already exists; the seed replaces those beforehand.
            check(rowId > 0) { "Kiwi seed row was not stored" }
            try {
                vectorStore.upsert(KIWI_VEC_TABLE, rowId, vector)
                kiwiMemoryDao.markVectorized(rowId)
                vectorized++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Left unvectorized: the next repair embeds it from the shipped vector.
                Log.w(TAG, "Kiwi seed row $rowId not vectorized: ${e.javaClass.simpleName}")
            }
        }
        Log.i(TAG, "Stored ${rows.size} kiwi seed rows, $vectorized with vectors")
    }

    override suspend fun resetKiwiVecTable() {
        if (!indexMigration.ensureCurrent()) {
            kiwiMemoryDao.markAllUnvectorized()
            return
        }
        kiwiVecMutex.withLock {
            val dim = kiwiVecDimensions.get().takeIf { it > 0 } ?: coreVecDimensions.get()
            vectorStore.dropTable(KIWI_VEC_TABLE)
            if (dim > 0) {
                vectorStore.createTable(KIWI_VEC_TABLE, dim)
                kiwiVecDimensions.set(dim)
                Log.i(TAG, "Reset kiwi vec table dim=$dim — all ghost entries purged")
            } else {
                Log.i(TAG, "Reset kiwi vec table — will recreate lazily (dim not yet known)")
            }
            kiwiVecTableCreated.set(dim > 0)
        }
        kiwiMemoryDao.markAllUnvectorized()
    }


    override fun observeAllKiwiMemories(): Flow<List<KiwiMemoryEntity>> = kiwiMemoryDao.observeAll()

    override suspend fun getAllKiwiMemories(): List<KiwiMemoryEntity> = kiwiMemoryDao.getAll()
}
