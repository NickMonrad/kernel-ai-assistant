package com.kernel.ai.core.memory.vector

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.prefs.ModelPreferences
import com.kernel.ai.core.memory.dao.ChatSummaryDao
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Keeps the semantic vector indexes in step with Room (#2940).
 *
 * [ensureCurrent] answers one of four states:
 * - CURRENT: the identity matches, every table exists and every row has a vector.
 * - REPAIR: a row has no vector, or a table is missing but no row claims one. Only those rows are embedded.
 * - REBUILD: a definite answer that the indexes are for another model (identity differs), or a table is gone while
 *   rows still claim vectors. Every table is cleared and everything is embedded again.
 * - UNKNOWN: the store could not answer. Nothing changes, the answer is false, and the next attempt waits out a back-off.
 *
 * Callers never wait for a repair: work starts in the background and the chat path answers at once.
 *
 * Messages chat chose not to index (for example "Torch is on", #614) have no row and are never indexed by the integrity
 * check or a repair. The integrity check re-indexes only messages whose row it removed because its vector was missing.
 * A full rebuild and every repair skip them too, by the decision chat stored on the message (#2988). Messages saved before
 * that column carry no decision, so a full rebuild still indexes those.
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
    private val chatSummaryDao: ChatSummaryDao,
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
        val unvectorizedRowIds: suspend () -> List<Long>,
        val contentOf: suspend (Long) -> String?,
        val markIfContent: suspend (Long, String) -> Int,
        val markVectorized: suspend (Long) -> Unit,
        val markAllUnvectorized: suspend () -> Unit,
    )

    private val rowTables: List<RowAccess> by lazy {
        listOf(
            RowAccess(
                table = CORE_TABLE,
                allRowIds = { coreMemoryDao.getAllRowIds() },
                vectorizedRowIds = { coreMemoryDao.getVectorizedRowIds() },
                markUnvectorized = { coreMemoryDao.markUnvectorizedByRowIds(it) },
                unvectorizedRowIds = { coreMemoryDao.getUnvectorizedRowIds() },
                contentOf = { coreMemoryDao.getContentByRowId(it) },
                markIfContent = { rowId, content -> coreMemoryDao.markVectorizedIfContent(rowId, content) },
                markVectorized = { coreMemoryDao.markVectorized(it) },
                markAllUnvectorized = { coreMemoryDao.markAllUnvectorized() },
            ),
            RowAccess(
                table = EPISODIC_TABLE,
                allRowIds = { episodicMemoryDao.getAllRowIds() },
                vectorizedRowIds = { episodicMemoryDao.getVectorizedRowIds() },
                markUnvectorized = { episodicMemoryDao.markUnvectorizedByRowIds(it) },
                unvectorizedRowIds = { episodicMemoryDao.getUnvectorizedRowIds() },
                contentOf = { episodicMemoryDao.getContentByRowId(it) },
                markIfContent = { rowId, content -> episodicMemoryDao.markVectorizedIfContent(rowId, content) },
                markVectorized = { episodicMemoryDao.markVectorized(it) },
                markAllUnvectorized = { episodicMemoryDao.markAllUnvectorized() },
            ),
            RowAccess(
                table = KIWI_TABLE,
                allRowIds = { kiwiMemoryDao.getAllRowIds() },
                vectorizedRowIds = { kiwiMemoryDao.getVectorizedRowIds() },
                markUnvectorized = { kiwiMemoryDao.markUnvectorizedByRowIds(it) },
                unvectorizedRowIds = { kiwiMemoryDao.getUnvectorizedRowIds() },
                contentOf = { kiwiMemoryDao.getContentByRowId(it) },
                markIfContent = { rowId, content -> kiwiMemoryDao.markVectorizedIfContent(rowId, content) },
                markVectorized = { kiwiMemoryDao.markVectorized(it) },
                markAllUnvectorized = { kiwiMemoryDao.markAllUnvectorized() },
            ),
            RowAccess(
                table = CHAT_SUMMARY_TABLE,
                allRowIds = { chatSummaryDao.getAllRowIds() },
                vectorizedRowIds = { chatSummaryDao.getVectorizedRowIds() },
                markUnvectorized = { chatSummaryDao.markUnvectorizedByRowIds(it) },
                unvectorizedRowIds = { chatSummaryDao.getUnvectorizedRowIds() },
                contentOf = { chatSummaryDao.getTextByRowId(it) },
                markIfContent = { rowId, text -> chatSummaryDao.markVectorizedIfText(rowId, text) },
                markVectorized = { chatSummaryDao.markVectorized(it) },
                markAllUnvectorized = { chatSummaryDao.markAllUnvectorized() },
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

    /**
     * Messages whose vector could not be written in this process. Their row stays, without a vector, and a retry
     * repairs that row in place. After a restart the integrity check finds the same rows, so nothing is kept only in
     * memory. A message chat left out has no row and is never listed here.
     */
    @Volatile private var failedMessageIds: Set<String> = emptySet()
    /** Messages whose index row is back without a vector (#2960). After a restart the integrity check finds those rows. */
    private val indexAgainIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile private var retryNotBeforeMs = 0L
    @Volatile private var integrityRetryNotBeforeMs = 0L

    /**
     * True when vector search and vector writes may run now. Never waits: a repair or integrity pass starts in the
     * background, and a rebuild or an unknown store answers false.
     */
    suspend fun ensureCurrent(): Boolean = when (inspect()) {
        State.CURRENT -> {
            if (hasMessagesToIndex()) startRepair()
            startIntegrityOnce()
            true
        }
        State.REPAIR -> {
            startRepair()
            startIntegrityOnce()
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

    private fun hasMessagesToIndex(): Boolean = failedMessageIds.isNotEmpty() || indexAgainIds.isNotEmpty()

    /**
     * Makes the vectors of what an undo brought back (#2960), in the background: the memory rows that are marked unvectorized,
     * and [messageIds], whose index rows are back.
     */
    suspend fun indexAgain(messageIds: Collection<String>) {
        indexAgainIds += messageIds
        ensureCurrent()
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
        ensureSummaryTable()
        val missing = TABLES.filterNot { vectorStore.hasTable(it) }
        if (missing.isNotEmpty()) {
            // A table gone while its rows still claim vectors lost them: only a rebuild restores those.
            val lost = missing.any { claimsVectors(it) }
            return if (lost) State.REBUILD else State.REPAIR
        }
        return if (hasUnvectorizedRows()) State.REPAIR else State.CURRENT
    }

    /**
     * Makes the chat summary table (#2881) when it is missing, as it is once on every phone that updates. An empty table needs
     * no embedder, so an update starts no repair. A lost table costs only its own vectors, never a rebuild of the others.
     */
    private suspend fun ensureSummaryTable() {
        if (vectorStore.hasTable(CHAT_SUMMARY_TABLE)) return
        chatSummaryDao.markAllUnvectorized()
        try {
            vectorStore.createTable(CHAT_SUMMARY_TABLE, DIMENSIONS)
        } catch (e: Exception) {
            Log.w(TAG, "Could not make the chat summary table; a repair tries again: ${e.message}")
        }
    }

    private suspend fun claimsVectors(table: String): Boolean = when (table) {
        CORE_TABLE -> coreMemoryDao.hasVectorized()
        EPISODIC_TABLE -> episodicMemoryDao.hasVectorized()
        KIWI_TABLE -> kiwiMemoryDao.hasVectorized()
        CHAT_SUMMARY_TABLE -> false // see ensureSummaryTable
        else -> messageEmbeddingDao.hasAny()
    }

    private suspend fun hasUnvectorizedRows(): Boolean =
        rowTables.any { it.unvectorizedRowIds().isNotEmpty() }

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

    /** Drift between one memory vec table and Room: rows whose vector is missing, and vectors whose row is gone. */
    private class TableDrift(val lost: List<Long>, val strays: List<Long>)

    /** Message rows whose vector is missing, and vectors whose row is gone. */
    private class MessageDrift(val lostRows: List<MessageEmbeddingEntity>, val strays: List<Long>)

    /**
     * One pass of the once-per-process check (#2940 B4). It works in three steps (#2940 round 5):
     * 1. Read only: compare each vec table's rowids with Room's ids. Nothing is written.
     * 2. The model is probed only when some row needs an embedding. If the probe fails, nothing is written and the
     *    check stays not done. A healthy start loads no model and reads no message text.
     * 3. Write: mark the lost memory rows unvectorized, remove stray vectors, repair lost message rows in place, and
     *    embed the unvectorized memory rows.
     */
    private suspend fun runIntegrity(): Boolean {
        val state = inspect()
        if (state == State.REBUILD || state == State.UNKNOWN) return false

        val memoryDrift = rowTables.map { it to memoryDrift(it) }
        val messageDrift = messageDrift()
        val needsEmbedding = memoryDrift.any { it.second.lost.isNotEmpty() } ||
            messageDrift.lostRows.isNotEmpty() ||
            rowTables.any { it.unvectorizedRowIds().isNotEmpty() }
        if (needsEmbedding && !embeddingReady()) return false

        // A stray is removed only if its row is still absent now: the probe and the repairs can take minutes, and a row
        // may have appeared at that id meanwhile (#2940 round 6).
        for ((access, drift) in memoryDrift) {
            if (drift.lost.isNotEmpty()) drift.lost.chunked(IN_LIST_CHUNK).forEach { access.markUnvectorized(it) }
            drift.strays.forEach { if (access.contentOf(it) == null) dropVector(access.table, it) }
        }
        messageDrift.strays.forEach { if (messageEmbeddingDao.getByRowId(it) == null) dropVector(MESSAGE_TABLE, it) }
        failedMessageIds = repairMessageRows(messageDrift)
        repairUnvectorizedRows()
        integrityDone.set(true)
        Log.i(TAG, "Vector index integrity check finished")
        return true
    }

    /** Read only: the memory table's lost rows and stray vectors. Text is read only for a candidate, one row at a time. */
    private suspend fun memoryDrift(access: RowAccess): TableDrift {
        val vectorizedBefore = access.vectorizedRowIds()
        val rowsBefore = access.allRowIds().toSet()
        val present = vectorStore.rowIds(access.table)
        val lost = vectorizedBefore.filter { it !in present && access.contentOf(it) != null }
        val strays = present.filter { it !in rowsBefore && access.contentOf(it) == null }
        return TableDrift(lost, strays)
    }

    /** Read only: the message rows whose vector is missing, and the vectors whose row is gone. */
    private suspend fun messageDrift(): MessageDrift {
        val rowIdsBefore = messageEmbeddingDao.getAllRowIds()
        val present = vectorStore.rowIds(MESSAGE_TABLE)
        val lostRowIds = rowIdsBefore.filter { it !in present }
        val lostRows = lostRowIds.chunked(IN_LIST_CHUNK).flatMap { messageEmbeddingDao.getByRowIds(it) }
        val rowsBefore = rowIdsBefore.toSet()
        val strays = present.filter { it !in rowsBefore && messageEmbeddingDao.getByRowId(it) == null }
        return MessageDrift(lostRows, strays)
    }

    /**
     * Repairs the lost message rows (#2940 round 4). Text is read only for the lost rows' messages, by id, in chunks.
     * A row whose message is gone, forgotten, left out by chat, blank or an interrupted notice is
     * deleted. Returns the messages whose vector could not be written.
     */
    private suspend fun repairMessageRows(drift: MessageDrift): Set<String> {
        val failed = mutableSetOf<String>()
        if (drift.lostRows.isEmpty()) return failed
        val messages = modelFacingMessages(drift.lostRows.map { it.messageId }).associateBy { it.id }
        for (row in drift.lostRows) {
            val message = messages[row.messageId]
            if (message == null || !mayIndex(message)) {
                messageEmbeddingDao.deleteByRowIds(listOf(row.rowId))
                continue
            }
            try {
                embedMessageRow(message, row.rowId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += row.messageId
                Log.w(TAG, "Message vector not repaired; the next start retries it: ${e.message}")
            }
        }
        return failed
    }

    /** The model-facing messages for [ids], read by id in chunks: a forgotten or missing message is not returned. */
    private suspend fun modelFacingMessages(ids: Collection<String>): List<MessageEntity> =
        ids.toList().chunked(IN_LIST_CHUNK).flatMap { messageDao.getModelFacingByIds(it) }

    /** One repair pass. True when it finished with every row covered, so the indexes it covers are current. */
    private suspend fun runRepair(): Boolean = repairLock.withLock {
        val state = inspect()
        if (state == State.UNKNOWN) return@withLock false
        if (state == State.CURRENT && !hasMessagesToIndex()) return@withLock true
        // Nothing is cleared until the embedder can produce vectors, so an unloaded model keeps the old indexes.
        if (!embeddingReady()) return@withLock false

        var failed = 0
        var failedMessages: Set<String> = emptySet()
        // Only these leave the set: an undo during this pass can add more.
        val again = indexAgainIds.toSet()
        if (state == State.REBUILD) {
            val resuming = modelPreferences.getEmbeddingIndexIdentity() == REBUILDING_IDENTITY
            if (resuming) createMissingTables() else startFreshRebuild()
            failedMessages = indexMessagesUntilStable(skipFirstPass = resuming)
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
            failedMessages = failedMessages + indexMessages(skipIndexed = true).failed
            failed += repairUnvectorizedRows()
        } else if (failedMessageIds.isNotEmpty() || again.isNotEmpty()) {
            // Only the messages whose row failed to write are retried; a message chat left out is not.
            failedMessages = indexMessages(skipIndexed = true, only = failedMessageIds + again).failed
        }
        failedMessageIds = failedMessages
        indexAgainIds -= again
        failed + failedMessages.size == 0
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
        rowTables.forEach { it.markAllUnvectorized() }
        messageEmbeddingDao.deleteAll()
        TABLES.forEach(vectorStore::dropTable)
        TABLES.forEach { vectorStore.createTable(it, DIMENSIONS) }
        modelPreferences.setEmbeddingIndexIdentity(REBUILDING_IDENTITY)
    }

    /**
     * Messages are read again until a pass adds nothing, so a message sent during the pass is indexed (#2940 B2).
     * Returns the ids that failed across the passes.
     */
    private suspend fun indexMessagesUntilStable(skipFirstPass: Boolean): Set<String> {
        var skip = skipFirstPass
        var failed = emptySet<String>()
        do {
            val pass = indexMessages(skipIndexed = skip)
            skip = true
            failed = failed + pass.failed
        } while (pass.added > 0)
        return failed
    }

    private class MessagePass(val added: Int, val failed: Set<String>)

    /**
     * Embeds messages that have no index row, optionally only the ids in [only] (read by id). A message that fails is logged and
     * skipped, so the others still run, and its id is returned so that only it is retried.
     */
    private suspend fun indexMessages(skipIndexed: Boolean, only: Set<String>? = null): MessagePass {
        val vectorized = if (skipIndexed) vectorizedMessageIds() else emptySet()
        var added = 0
        val failed = mutableSetOf<String>()
        // A retry reads only its own messages by id; a full pass reads the model-facing table once.
        val candidates = if (only != null) modelFacingMessages(only) else messageDao.getAllForEmbedding()
        for (message in candidates) {
            if (!mayIndex(message)) continue
            if (message.id in vectorized) continue
            try {
                indexMessage(message)
                added++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += message.id
                Log.w(TAG, "Message not indexed; a later pass retries it: ${e.message}")
            }
        }
        return MessagePass(added, failed)
    }

    /**
     * Indexes one message. The row is created before the embedder runs and is kept if the embedder fails, so the retry
     * finds that row and does not insert a second one for the same message (messageId is unique). The insert is the
     * guarded one: a message that is forgotten or gone gets no row (#2939).
     */
    private suspend fun indexMessage(message: MessageEntity) {
        val rowId = messageEmbeddingDao.getRowIdForMessage(message.id)
            ?: messageEmbeddingDao.insertIfModelFacing(
                MessageEmbeddingEntity(messageId = message.id, conversationId = message.conversationId),
            )
            ?: return
        embedMessageRow(message, rowId)
    }

    /**
     * Writes one message's vector at its row. Afterwards the row and the vector are removed if the message was forgotten
     * or deleted, or the row was removed, while the vector was written (#2939, #2940 B5).
     */
    private suspend fun embedMessageRow(message: MessageEntity, rowId: Long) {
        vectorStore.upsert(MESSAGE_TABLE, rowId, requireEmbedding(message.content))
        if (messageEmbeddingDao.getByRowId(rowId) == null || !isIndexable(message.id)) {
            dropVector(MESSAGE_TABLE, rowId)
            messageEmbeddingDao.deleteByRowIds(listOf(rowId))
        }
    }

    /** True when chat did not leave the message out (#2988) and it is not blank or an interrupted-turn notice. */
    private fun mayIndex(message: MessageEntity): Boolean =
        !message.indexExcluded && message.content.isNotBlank() && !isInterruptedTurnNotice(message.role, message.content)

    /** True while the message exists and is neither forgotten (#2939) nor left out by chat (#2988). A missing message reads as not indexable. */
    private suspend fun isIndexable(messageId: String): Boolean =
        messageEmbeddingDao.indexBlockById(messageId) == ""

    /** Message ids whose vector is really in the index, so a pass skips only messages that are done. */
    private suspend fun vectorizedMessageIds(): Set<String> =
        vectorStore.rowIds(MESSAGE_TABLE).toList().chunked(IN_LIST_CHUNK)
            .flatMap { messageEmbeddingDao.getByRowIds(it) }
            .map { it.messageId }
            .toSet()

    /**
     * Embeds only the rows that have no vector. The ids are read first, then each row's text is read one at a time.
     * Returns the number of rows that failed.
     */
    private suspend fun repairUnvectorizedRows(): Int {
        var failed = 0
        for (access in rowTables) {
            for (rowId in access.unvectorizedRowIds()) {
                try {
                    val content = access.contentOf(rowId) ?: continue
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
        const val CHAT_SUMMARY_TABLE = "chat_summaries_vec"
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
        private val TABLES = listOf(MESSAGE_TABLE, CORE_TABLE, EPISODIC_TABLE, KIWI_TABLE, CHAT_SUMMARY_TABLE)
    }
}
