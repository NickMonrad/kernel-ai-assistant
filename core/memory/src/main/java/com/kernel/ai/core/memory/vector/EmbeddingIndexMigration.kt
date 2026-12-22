package com.kernel.ai.core.memory.vector

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.prefs.ModelPreferences
import com.kernel.ai.core.memory.dao.CoreMemoryDao
import com.kernel.ai.core.memory.dao.EpisodicMemoryDao
import com.kernel.ai.core.memory.dao.KiwiMemoryDao
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.dao.MessageEmbeddingDao
import com.kernel.ai.core.memory.entity.MessageEmbeddingEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.turn.isInterruptedTurnNotice
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Keeps the semantic vector indexes in step with Room (#2940).
 *
 * [ensureCurrent] answers one of four states:
 * - CURRENT: the identity matches, every table exists and every row has a vector. Once per process a background
 *   integrity check compares each vec table with Room.
 * - REPAIR: a row has no vector, or a table is missing but no row claims one. Only those rows are embedded.
 * - REBUILD: a definite answer that the indexes are for another model (identity differs), or a table is gone while
 *   rows still claim vectors. The four tables are cleared and everything is embedded again.
 * - UNKNOWN: the store could not answer. Nothing changes, the answer is false, and the next attempt waits out a back-off.
 *
 * Callers never wait for a repair: work starts in the background and the chat path answers at once.
 */
@Singleton
class EmbeddingIndexMigration @Inject constructor(
    private val embeddingEngine: EmbeddingEngine,
    private val vectorStore: VectorStore,
    private val messageDao: MessageDao,
    private val messageEmbeddingDao: MessageEmbeddingDao,
    private val coreMemoryDao: CoreMemoryDao,
    private val episodicMemoryDao: EpisodicMemoryDao,
    private val kiwiMemoryDao: KiwiMemoryDao,
    private val modelPreferences: ModelPreferences,
    @param:ApplicationContext private val context: Context,
) {
    private enum class State { CURRENT, REPAIR, REBUILD, UNKNOWN }

    /** One row table's access to the calls the repair and the integrity check make. */
    private class RowAccess(
        val table: String,
        val allRowIds: suspend () -> List<Long>,
        val vectorizedRowIds: suspend () -> List<Long>,
        val markUnvectorized: suspend (List<Long>) -> Unit,
        val unvectorized: suspend () -> List<Pair<Long, String>>,
        val contentOf: suspend (Long) -> String?,
        val markIfContent: suspend (Long, String) -> Int,
        val markVectorized: suspend (Long) -> Unit,
    )

    private val rowTables: List<RowAccess> by lazy {
        listOf(
            RowAccess(
                table = CORE_TABLE,
                allRowIds = { coreMemoryDao.getAllRowIds() },
                vectorizedRowIds = { coreMemoryDao.getVectorizedRowIds() },
                markUnvectorized = { coreMemoryDao.markUnvectorizedByRowIds(it) },
                unvectorized = { coreMemoryDao.getUnvectorized().map { it.rowId to it.content } },
                contentOf = { coreMemoryDao.getContentByRowId(it) },
                markIfContent = { rowId, content -> coreMemoryDao.markVectorizedIfContent(rowId, content) },
                markVectorized = { coreMemoryDao.markVectorized(it) },
            ),
            RowAccess(
                table = EPISODIC_TABLE,
                allRowIds = { episodicMemoryDao.getAllRowIds() },
                vectorizedRowIds = { episodicMemoryDao.getVectorizedRowIds() },
                markUnvectorized = { episodicMemoryDao.markUnvectorizedByRowIds(it) },
                unvectorized = { episodicMemoryDao.getUnvectorized().map { it.rowId to it.content } },
                contentOf = { episodicMemoryDao.getContentByRowId(it) },
                markIfContent = { rowId, content -> episodicMemoryDao.markVectorizedIfContent(rowId, content) },
                markVectorized = { episodicMemoryDao.markVectorized(it) },
            ),
            RowAccess(
                table = KIWI_TABLE,
                allRowIds = { kiwiMemoryDao.getAllRowIds() },
                vectorizedRowIds = { kiwiMemoryDao.getVectorizedRowIds() },
                markUnvectorized = { kiwiMemoryDao.markUnvectorizedByRowIds(it) },
                unvectorized = { kiwiMemoryDao.getUnvectorized().map { it.rowId to it.content } },
                contentOf = { kiwiMemoryDao.getContentByRowId(it) },
                markIfContent = { rowId, content -> kiwiMemoryDao.markVectorizedIfContent(rowId, content) },
                markVectorized = { kiwiMemoryDao.markVectorized(it) },
            ),
        )
    }

    /** Clock for the back-off, in elapsed-realtime milliseconds. Replaced in tests. */
    internal var elapsedMs: () -> Long = { SystemClock.elapsedRealtime() }

    /** Serialises repair and integrity passes. Nothing on the chat path waits for it. */
    private val repairLock = Mutex()
    private val repairScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val repairRunning = AtomicBoolean(false)
    private val integrityRunning = AtomicBoolean(false)
    private val integrityDone = AtomicBoolean(false)
    @Volatile private var repairJob: Job? = null
    @Volatile private var integrityJob: Job? = null
    /** Set when a message could not be indexed: it has no row, so the state alone would call the index current. */
    @Volatile private var messagesPending = false
    @Volatile private var retryNotBeforeMs = 0L
    @Volatile private var integrityRetryNotBeforeMs = 0L

    /**
     * True when vector search and vector writes may run now. Never waits: a repair or integrity pass starts in the
     * background, and a rebuild or an unknown store answers false.
     */
    suspend fun ensureCurrent(): Boolean = when (inspect()) {
        State.CURRENT -> {
            if (messagesPending) startRepair()
            startIntegrityOnce()
            true
        }
        State.REPAIR -> {
            startRepair()
            true
        }
        State.REBUILD -> {
            startRepair()
            false
        }
        State.UNKNOWN -> {
            retryNotBeforeMs = elapsedMs() + RETRY_BACKOFF_MS
            false
        }
    }

    /**
     * Runs any needed repair now, waiting for one already in flight. Returns true when every index is current
     * afterwards. Used by the startup worker and by tests. It does not run the integrity scan.
     */
    suspend fun awaitRepair(): Boolean {
        repairJob?.join()
        val finished = try {
            runRepair()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Vector index repair failed; a later attempt retries it", e)
            false
        }
        return finished && inspect() == State.CURRENT
    }

    /** Runs the once-per-process integrity check now, if it has not run. True when it has finished. */
    suspend fun awaitIntegrity(): Boolean {
        integrityJob?.join()
        return try {
            integrityPass()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Vector index integrity check failed; a later attempt retries it", e)
            false
        }
    }

    /** Waits for background work to finish. Tests use it; the chat path never does. */
    internal suspend fun joinBackground() {
        repairJob?.join()
        integrityJob?.join()
    }

    private suspend fun inspect(): State = try {
        inspectOrThrow()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // A store that cannot answer is not evidence of damage: nothing changes until it answers (#2940 B1).
        Log.e(TAG, "Could not inspect the vector indexes; leaving them as they are", e)
        State.UNKNOWN
    }

    private suspend fun inspectOrThrow(): State {
        if (modelPreferences.getEmbeddingIndexIdentity() != INDEX_IDENTITY) return State.REBUILD
        val missing = TABLES.filterNot { vectorStore.hasTable(it) }
        if (missing.isNotEmpty()) {
            // A table gone while its rows still claim vectors lost them: only a rebuild restores those.
            val lost = missing.any { claimsVectors(it) }
            return if (lost) State.REBUILD else State.REPAIR
        }
        return if (hasUnvectorizedRows()) State.REPAIR else State.CURRENT
    }

    private suspend fun claimsVectors(table: String): Boolean = when (table) {
        CORE_TABLE -> coreMemoryDao.hasVectorized()
        EPISODIC_TABLE -> episodicMemoryDao.hasVectorized()
        KIWI_TABLE -> kiwiMemoryDao.hasVectorized()
        else -> messageEmbeddingDao.hasAny()
    }

    private suspend fun hasUnvectorizedRows(): Boolean =
        coreMemoryDao.getUnvectorized().isNotEmpty() ||
            episodicMemoryDao.getUnvectorized().isNotEmpty() ||
            kiwiMemoryDao.getUnvectorized().isNotEmpty()

    private fun startRepair() {
        if (elapsedMs() < retryNotBeforeMs) return
        if (!repairRunning.compareAndSet(false, true)) return
        repairJob = repairScope.launch {
            try {
                val finished = runRepair()
                if (finished) retryNotBeforeMs = 0L else retryNotBeforeMs = elapsedMs() + RETRY_BACKOFF_MS
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Vector index repair failed; retrying after a back-off", e)
                retryNotBeforeMs = elapsedMs() + RETRY_BACKOFF_MS
            } finally {
                repairRunning.set(false)
            }
        }
    }

    private fun startIntegrityOnce() {
        if (integrityDone.get() || elapsedMs() < integrityRetryNotBeforeMs) return
        if (!integrityRunning.compareAndSet(false, true)) return
        integrityJob = repairScope.launch {
            try {
                if (!integrityPass()) integrityRetryNotBeforeMs = elapsedMs() + RETRY_BACKOFF_MS
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Vector index integrity check failed; retrying after a back-off", e)
                integrityRetryNotBeforeMs = elapsedMs() + RETRY_BACKOFF_MS
            } finally {
                integrityRunning.set(false)
            }
        }
    }

    private suspend fun integrityPass(): Boolean = repairLock.withLock {
        if (integrityDone.get()) return@withLock true
        runIntegrity()
    }

    /**
     * One pass of the once-per-process check (#2940 B4): vectors with no row are removed, rows Room says are
     * vectorized but have no vector are embedded again, and messages with no index row are indexed. Runs only when
     * the identity is current and no rebuild is due; a rebuild covers it otherwise.
     *
     * Each vec table is scanned before Room is read. A vector written during the scan has its row by the time Room
     * is read, so only rows that are really gone lose their vector.
     */
    private suspend fun runIntegrity(): Boolean {
        val state = inspect()
        if (state == State.REBUILD || state == State.UNKNOWN) return false

        for (access in rowTables) {
            val present = vectorStore.rowIds(access.table)
            val rowIds = access.allRowIds().toSet()
            val vectorized = access.vectorizedRowIds()
            val lost = vectorized.filter { it !in present }
            if (lost.isNotEmpty()) lost.chunked(IN_LIST_CHUNK).forEach { access.markUnvectorized(it) }
            present.filter { it !in rowIds }.forEach { dropVector(access.table, it) }
        }

        val messagePresent = vectorStore.rowIds(MESSAGE_TABLE)
        val messageRowIds = messageEmbeddingDao.getAllRowIds()
        val lostMessageRows = messageRowIds.filter { it !in messagePresent }
        if (lostMessageRows.isNotEmpty()) {
            lostMessageRows.chunked(IN_LIST_CHUNK).forEach { messageEmbeddingDao.deleteByRowIds(it) }
        }
        val rowSet = messageRowIds.toSet()
        messagePresent.filter { it !in rowSet }.forEach { dropVector(MESSAGE_TABLE, it) }

        messagesPending = indexMessages(skipIndexed = true).failed > 0
        repairUnvectorizedRows()
        integrityDone.set(true)
        Log.i(TAG, "Vector index integrity check finished")
        return true
    }

    /** One repair pass. True when it finished with every row covered, so the indexes it covers are current. */
    private suspend fun runRepair(): Boolean = repairLock.withLock {
        val state = inspect()
        if (state == State.UNKNOWN) return@withLock false
        if (state == State.CURRENT && !messagesPending) return@withLock true
        // Nothing is cleared until the embedder can produce vectors, so an unloaded model keeps the old indexes.
        if (!embeddingReady()) return@withLock false

        var failed = 0
        var messageFailed = 0
        if (state == State.REBUILD) {
            val resuming = modelPreferences.getEmbeddingIndexIdentity() == REBUILDING_IDENTITY
            if (resuming) createMissingTables() else startFreshRebuild()
            messageFailed += indexMessagesUntilStable(skipFirstPass = resuming)
        }
        createMissingTables()
        failed += repairUnvectorizedRows()

        if (state == State.REBUILD) {
            deleteLegacyEmbeddingGemmaAssets()
            // Written even when some rows failed: a row that always fails must not keep the rebuild open for ever.
            // Those rows stay unvectorized and the repair retries them later.
            modelPreferences.setEmbeddingIndexIdentity(INDEX_IDENTITY)
            Log.i(TAG, "Rebuilt the Arctic cosine indexes from Room canonical content")
            // A message written after the last pass and before the identity was recorded is indexed here (#2940 B2).
            messageFailed += indexMessages(skipIndexed = true).failed
            failed += repairUnvectorizedRows()
        } else if (messagesPending) {
            // A message failed earlier and has no row: retry it now, in-process.
            messageFailed += indexMessages(skipIndexed = true).failed
        }
        messagesPending = messageFailed > 0
        failed + messageFailed == 0
    }

    private suspend fun embeddingReady(): Boolean {
        val probe = embeddingEngine.embedDocument(PROBE_TEXT)
        if (probe.size == DIMENSIONS) return true
        Log.i(TAG, "Arctic Embed unavailable; retaining indexes and deferring repair")
        return false
    }

    /**
     * Clears the indexes for a full rebuild. The steps run in this order, and the rebuilding marker is written after
     * them: a kill before the marker leaves no marker, so the next run starts this part again. A kill after it resumes.
     */
    private suspend fun startFreshRebuild() {
        modelPreferences.setEmbeddingIndexIdentity(NO_INDEX_IDENTITY)
        rowTables.forEach { it.markVectorizedAllCleared() }
        messageEmbeddingDao.deleteAll()
        TABLES.forEach(vectorStore::dropTable)
        TABLES.forEach { vectorStore.createTable(it, DIMENSIONS) }
        modelPreferences.setEmbeddingIndexIdentity(REBUILDING_IDENTITY)
    }

    private suspend fun RowAccess.markVectorizedAllCleared() {
        when (table) {
            CORE_TABLE -> coreMemoryDao.markAllUnvectorized()
            EPISODIC_TABLE -> episodicMemoryDao.markAllUnvectorized()
            KIWI_TABLE -> kiwiMemoryDao.markAllUnvectorized()
        }
    }

    /**
     * Messages are read again until a pass adds nothing, so a message sent during the pass is indexed (#2940 B2).
     * Returns the number of failures across the passes.
     */
    private suspend fun indexMessagesUntilStable(skipFirstPass: Boolean): Int {
        var skip = skipFirstPass
        var failed = 0
        do {
            val pass = indexMessages(skipIndexed = skip)
            skip = true
            failed += pass.failed
        } while (pass.added > 0)
        return failed
    }

    private class MessagePass(val added: Int, val failed: Int)

    /**
     * Embeds every message that has no index row. A message that fails is logged and skipped, so the others still
     * run; it has no row, so the next rebuild or integrity pass tries it again.
     */
    private suspend fun indexMessages(skipIndexed: Boolean): MessagePass {
        val indexed = if (skipIndexed) messageEmbeddingDao.getAllMessageIds().toSet() else emptySet()
        var added = 0
        var failed = 0
        for (message in messageDao.getAllForEmbedding()) {
            if (message.content.isBlank() || isInterruptedTurnNotice(message.role, message.content)) continue
            if (message.id in indexed) continue
            try {
                indexMessage(message)
                added++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed++
                Log.w(TAG, "Message not indexed; a later pass retries it: ${e.message}")
            }
        }
        return MessagePass(added, failed)
    }

    private suspend fun indexMessage(message: MessageEntity) {
        val vector = requireEmbedding(message.content)
        val rowId = messageEmbeddingDao.insert(
            MessageEmbeddingEntity(messageId = message.id, conversationId = message.conversationId),
        )
        check(rowId > 0L) { "Could not recreate message embedding metadata for ${message.id}" }
        try {
            vectorStore.upsert(MESSAGE_TABLE, rowId, vector)
            // The chat may have been deleted or the message forgotten while the vector was written (#2940 B5).
            if (messageEmbeddingDao.getByRowId(rowId) == null) dropVector(MESSAGE_TABLE, rowId)
        } catch (e: Throwable) {
            // Without its vector the row would be skipped by the next pass, so it goes now, even when cancelled.
            withContext(NonCancellable) { messageEmbeddingDao.deleteByMessageId(message.id) }
            throw e
        }
    }

    /** Embeds only the rows that have no vector. Returns the number of rows that failed. */
    private suspend fun repairUnvectorizedRows(): Int {
        var failed = 0
        for (access in rowTables) {
            for ((rowId, content) in access.unvectorized()) {
                try {
                    if (content.isBlank()) access.markVectorized(rowId) else embedRow(access, rowId, content)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed++
                    Log.w(TAG, "Memory row ${access.table}/$rowId not embedded; a later pass retries it: ${e.message}")
                }
            }
        }
        return failed
    }

    /**
     * Embeds one row and marks it only if its text did not change meanwhile (#2940 B3). A row that was deleted gets no
     * vector (B5); a row that was edited is embedded again. After a few edits it stays unvectorized for the next pass.
     */
    private suspend fun embedRow(access: RowAccess, rowId: Long, firstContent: String) {
        var content = firstContent
        repeat(MAX_EDIT_PASSES) {
            vectorStore.upsert(access.table, rowId, requireEmbedding(content))
            if (access.markIfContent(rowId, content) > 0) return
            val current = access.contentOf(rowId)
            if (current == null) {
                dropVector(access.table, rowId)
                return
            }
            content = current
        }
    }

    private fun createMissingTables() {
        TABLES.filterNot { vectorStore.hasTable(it) }.forEach { vectorStore.createTable(it, DIMENSIONS) }
    }

    /** Removes a vector that has no row. A failure is logged: the next integrity or rebuild pass sees it again. */
    private fun dropVector(table: String, rowId: Long) {
        try {
            vectorStore.delete(table, rowId)
        } catch (e: Exception) {
            Log.w(TAG, "Could not remove the vector of $table/$rowId: ${e.message}")
        }
    }

    private suspend fun requireEmbedding(content: String): FloatArray =
        embeddingEngine.embedDocument(content).also { vector ->
            check(vector.size == DIMENSIONS) { "Arctic Embed returned ${vector.size} dimensions; expected $DIMENSIONS" }
        }

    private suspend fun deleteLegacyEmbeddingGemmaAssets() {
        val modelDirectories = listOfNotNull(
            context.getExternalFilesDir("models"),
            File(context.filesDir, "models"),
        ).distinct()
        withContext(Dispatchers.IO) {
            LEGACY_EMBEDDING_GEMMA_FILES.forEach { fileName ->
                modelDirectories.forEach { directory ->
                    val file = File(directory, fileName)
                    check(!file.exists() || file.delete()) {
                        "Could not remove obsolete embedding asset ${file.name}"
                    }
                }
            }
        }
    }

    companion object {
        const val MESSAGE_TABLE = "message_embeddings"
        const val CORE_TABLE = "core_memories_vec"
        const val EPISODIC_TABLE = "episodic_memories_vec"
        const val KIWI_TABLE = "kiwi_memories_vec"
        const val DIMENSIONS = 768
        const val INDEX_IDENTITY =
            "arctic-embed-m-v1.5:768:" +
                "17c2211fbd759e769b3030837d8259a86a2f7603a0f64222fde14474e4c3054d:" +
                "07eced375cec144d27c900241f3e339478dec958f92fddbc551f295c992038a3:cosine-v1"

        /** Written first, before a rebuild clears anything: a rebuild that never reached the marker starts again (#2940). */
        const val NO_INDEX_IDENTITY = ""

        /** Written once a rebuild has cleared the indexes: a rebuild that stopped after it resumes (#2940). */
        const val REBUILDING_IDENTITY = "rebuilding:$INDEX_IDENTITY"

        /** How long a failed attempt waits before the next one. Attempts come from later calls, not from a loop. */
        const val RETRY_BACKOFF_MS = 60_000L

        /** Ids per SQL IN list, well below SQLite's variable limit. */
        private const val IN_LIST_CHUNK = 500

        /** Edits seen while one row is embedded before it is left for the next pass. */
        private const val MAX_EDIT_PASSES = 3

        private const val PROBE_TEXT = "semantic index migration probe"
        private val LEGACY_EMBEDDING_GEMMA_FILES = listOf(
            "embeddinggemma-300M_seq512_mixed-precision.tflite",
            "embeddinggemma-300M_seq512_mixed-precision.qualcomm.sm8550.tflite",
            "sentencepiece.model",
        )
        private const val TAG = "EmbeddingIndexMigration"
        private val TABLES = listOf(MESSAGE_TABLE, CORE_TABLE, EPISODIC_TABLE, KIWI_TABLE)
    }
}
