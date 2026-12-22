package com.kernel.ai.core.memory.vector

import android.content.Context
import android.util.Log
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.prefs.ModelPreferences
import com.kernel.ai.core.memory.dao.CoreMemoryDao
import com.kernel.ai.core.memory.dao.EpisodicMemoryDao
import com.kernel.ai.core.memory.dao.KiwiMemoryDao
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.dao.MessageEmbeddingDao
import com.kernel.ai.core.memory.entity.MessageEmbeddingEntity
import com.kernel.ai.core.memory.turn.isInterruptedTurnNotice
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Keeps the semantic vector indexes in step with Room.
 *
 * Three states decide what runs (#2940):
 * - CURRENT: the identity matches, every index table exists and every Room row has a vector. Nothing runs.
 * - REPAIR: a row has no vector, or a table is missing but no row claims one. Only those rows are embedded.
 * - REBUILD: the identity differs (model, dimension or distance change, a first run, or a rebuild that did not finish),
 *   or a table is missing while rows still claim vectors. The four tables are cleared and every row is embedded again.
 *
 * Callers never wait for a repair. [ensureCurrent] starts one in the background and answers at once; search is
 * skipped only while a rebuild runs. A failed repair waits [RETRY_BACKOFF_MS] before the next attempt, and a
 * rebuild that stops part-way resumes from the rows it already embedded.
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
    private enum class State { CURRENT, REPAIR, REBUILD }

    /** Serialises repair passes: the background one and [awaitRepair] never run at the same time. */
    private val repairLock = Mutex()
    private val repairScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val repairRunning = AtomicBoolean(false)
    @Volatile private var integrityJob: Job? = null
    @Volatile private var repairJob: Job? = null
    @Volatile private var retryNotBeforeMs = 0L

    /**
     * True when vector search and vector writes may run now. Never waits for a repair: a missing vector is embedded in
     * the background, and a rebuild is started in the background and answered false until it finishes.
     */
    suspend fun ensureCurrent(): Boolean = when (inspect()) {
        State.CURRENT -> true
        State.REPAIR -> {
            startRepair()
            true
        }
        State.REBUILD -> {
            startRepair()
            false
        }
    }

    /**
     * Runs any needed repair now, waiting for one already in flight. Returns true when every index is current
     * afterwards. Used by the startup worker and by tests.
     */
    suspend fun awaitRepair(): Boolean {
        repairJob?.join()
        val finished = try {
            runRepair()
        } catch (e: Exception) {
            Log.e(TAG, "Vector index repair failed; a later attempt retries it", e)
            false
        }
        return finished && inspect() == State.CURRENT
    }

    /** Waits for background work to finish. Tests and the startup worker use it; the chat path never does. */
    internal suspend fun joinBackground() {
        repairJob?.join()
        integrityJob?.join()
    }

    /** Clock for the back-off, in elapsed-realtime milliseconds. Replaced in tests. */
    internal var elapsedMs: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    /** Placeholder for the once-per-process index integrity check (#2940). */
    suspend fun awaitIntegrity(): Boolean = true

    private suspend fun inspect(): State = try {
        if (modelPreferences.getEmbeddingIndexIdentity() != INDEX_IDENTITY) return State.REBUILD
        val missing = TABLES.filterNot { vectorStore.hasTable(it) }.toSet()
        if (missing.isNotEmpty()) {
            // A table that is gone while its rows still claim vectors lost those vectors: a rebuild restores them.
            val lost = (CORE_TABLE in missing && coreMemoryDao.hasVectorized()) ||
                (EPISODIC_TABLE in missing && episodicMemoryDao.hasVectorized()) ||
                (KIWI_TABLE in missing && kiwiMemoryDao.hasVectorized()) ||
                (MESSAGE_TABLE in missing && messageEmbeddingDao.hasAny())
            return if (lost) State.REBUILD else State.REPAIR
        }
        if (hasUnvectorizedRows()) State.REPAIR else State.CURRENT
    } catch (e: Exception) {
        // A store that cannot answer is treated as damaged: a rebuild either fixes it or fails and backs off.
        Log.e(TAG, "Could not inspect the vector indexes; treating them as damaged", e)
        State.REBUILD
    }

    private suspend fun hasUnvectorizedRows(): Boolean =
        coreMemoryDao.getUnvectorized().isNotEmpty() ||
            episodicMemoryDao.getUnvectorized().isNotEmpty() ||
            kiwiMemoryDao.getUnvectorized().isNotEmpty()

    private fun startRepair() {
        if (System.currentTimeMillis() < retryNotBeforeMs) return
        if (!repairRunning.compareAndSet(false, true)) return
        repairJob = repairScope.launch {
            try {
                val finished = runRepair()
                retryNotBeforeMs = if (finished) 0L else System.currentTimeMillis() + RETRY_BACKOFF_MS
            } catch (e: Exception) {
                Log.e(TAG, "Vector index repair failed; retrying after a back-off", e)
                retryNotBeforeMs = System.currentTimeMillis() + RETRY_BACKOFF_MS
            } finally {
                repairRunning.set(false)
            }
        }
    }

    /** One repair pass. True when it finished, so the indexes it covers are current. */
    private suspend fun runRepair(): Boolean = repairLock.withLock {
        val state = inspect()
        if (state == State.CURRENT) return@withLock true
        // Nothing is cleared until the embedder can produce vectors, so an unloaded model keeps the old indexes.
        if (!embeddingReady()) return@withLock false

        if (state == State.REBUILD) {
            val resuming = modelPreferences.getEmbeddingIndexIdentity() == REBUILDING_IDENTITY
            if (resuming) {
                createMissingTables()
            } else {
                startFreshRebuild()
            }
            rebuildMessageIndex(fresh = !resuming)
        }
        createMissingTables()
        repairUnvectorizedRows()

        if (state == State.REBUILD) {
            deleteLegacyEmbeddingGemmaAssets()
            modelPreferences.setEmbeddingIndexIdentity(INDEX_IDENTITY)
            Log.i(TAG, "Rebuilt all Arctic cosine indexes from Room canonical content")
        } else {
            Log.i(TAG, "Embedded unvectorized memories without rebuilding the indexes")
        }
        true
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
        coreMemoryDao.markAllUnvectorized()
        episodicMemoryDao.markAllUnvectorized()
        kiwiMemoryDao.markAllUnvectorized()
        messageEmbeddingDao.deleteAll()
        TABLES.forEach(vectorStore::dropTable)
        TABLES.forEach { vectorStore.createTable(it, DIMENSIONS) }
        modelPreferences.setEmbeddingIndexIdentity(REBUILDING_IDENTITY)
    }

    private suspend fun rebuildMessageIndex(fresh: Boolean) {
        for (message in messageDao.getAllForEmbedding()) {
            if (message.content.isBlank() || isInterruptedTurnNotice(message.role, message.content)) continue
            // A resumed rebuild skips the messages it indexed before the interruption.
            if (!fresh && messageEmbeddingDao.getRowIdForMessage(message.id) != null) continue
            val vector = requireEmbedding(message.content)
            val rowId = messageEmbeddingDao.insert(
                MessageEmbeddingEntity(messageId = message.id, conversationId = message.conversationId),
            )
            check(rowId > 0L) { "Could not recreate message embedding metadata for ${message.id}" }
            try {
                vectorStore.upsert(MESSAGE_TABLE, rowId, vector)
            } catch (e: Exception) {
                // Without its vector the row would be skipped by a resumed rebuild, so it goes now.
                messageEmbeddingDao.deleteByMessageId(message.id)
                throw e
            }
        }
    }

    /** Embeds only the rows that have no vector. Rows embedded before an interruption are not embedded again. */
    private suspend fun repairUnvectorizedRows() {
        for (memory in coreMemoryDao.getUnvectorized()) {
            if (memory.content.isNotBlank()) {
                vectorStore.upsert(CORE_TABLE, memory.rowId, requireEmbedding(memory.content))
            }
            coreMemoryDao.markVectorized(memory.rowId)
        }
        for (memory in episodicMemoryDao.getUnvectorized()) {
            if (memory.content.isNotBlank()) {
                vectorStore.upsert(EPISODIC_TABLE, memory.rowId, requireEmbedding(memory.content))
            }
            episodicMemoryDao.markVectorized(memory.rowId)
        }
        for (memory in kiwiMemoryDao.getUnvectorized()) {
            if (memory.content.isNotBlank()) {
                vectorStore.upsert(KIWI_TABLE, memory.rowId, requireEmbedding(memory.content))
            }
            kiwiMemoryDao.markVectorized(memory.rowId)
        }
    }

    private fun createMissingTables() {
        TABLES.filterNot { vectorStore.hasTable(it) }.forEach { vectorStore.createTable(it, DIMENSIONS) }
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

        /** How long a failed repair waits before the next attempt. Attempts come from later calls, not from a loop. */
        const val RETRY_BACKOFF_MS = 60_000L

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
