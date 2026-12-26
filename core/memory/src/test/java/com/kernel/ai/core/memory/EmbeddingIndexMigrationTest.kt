package com.kernel.ai.core.memory

import android.content.Context
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.prefs.ModelPreferences
import com.kernel.ai.core.memory.dao.ChatSummaryDao
import com.kernel.ai.core.memory.dao.CoreMemoryDao
import com.kernel.ai.core.memory.dao.EpisodicMemoryDao
import com.kernel.ai.core.memory.dao.KiwiMemoryDao
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.dao.MessageEmbeddingDao
import com.kernel.ai.core.memory.entity.CoreMemoryEntity
import com.kernel.ai.core.memory.entity.EpisodicMemoryEntity
import com.kernel.ai.core.memory.entity.KiwiMemoryEntity
import com.kernel.ai.core.memory.entity.MessageEmbeddingEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import com.kernel.ai.core.memory.vector.VectorStore
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.junit5.MockKExtension
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(MockKExtension::class)
class EmbeddingIndexMigrationTest {
    private val embeddingEngine: EmbeddingEngine = mockk()
    private val vectorStore: VectorStore = mockk()
    private val messageDao: MessageDao = mockk()
    private val messageEmbeddingDao: MessageEmbeddingDao = mockk()
    private val coreMemoryDao: CoreMemoryDao = mockk()
    private val episodicMemoryDao: EpisodicMemoryDao = mockk()
    private val kiwiMemoryDao: KiwiMemoryDao = mockk()
    private val chatSummaryDao: ChatSummaryDao = mockk()
    private val modelPreferences: ModelPreferences = mockk()

    private val context: Context = mockk()
    private lateinit var temporaryRoot: File
    private lateinit var externalModelsDirectory: File
    private lateinit var internalFilesDirectory: File
    private lateinit var migration: EmbeddingIndexMigration

    /** The stored identity pref, every value written to it in order, and one timeline of embeds and writes. */
    private var storedIdentity: String? = null
    private val identityWrites = mutableListOf<String>()
    private val events = mutableListOf<String>()

    /** Texts that make the embedder throw: an interruption, or a row that always fails. */
    private var failOnText: String? = null
    private val alwaysFail = mutableSetOf<String>()

    /** Hooks that model writes arriving during a pass. */
    private var onEmbed: (String) -> Unit = {}
    private var onUpsert: (String, Long) -> Unit = { _, _ -> }
    private var onIdentityWrite: (String) -> Unit = {}

    /** Runs when a vec table is scanned, before the rowids are returned. */
    private var onScan: (String) -> Unit = {}


    /** Stand-ins for the tables: the Room rows, the rowIds whose vectorized flag is set, and the vec tables. */
    private var coreRows = listOf(
        CoreMemoryEntity(rowId = 11L, id = "core-1", content = "canonical core", createdAt = 1L, lastAccessedAt = 1L, source = "user"),
    )
    private var episodicRows = listOf(
        EpisodicMemoryEntity(rowId = 12L, id = "episode-1", conversationId = "conversation-1", content = "canonical episode", createdAt = 1L),
    )
    private var kiwiRows = listOf(
        KiwiMemoryEntity(rowId = 13L, id = "kiwi-1", content = "canonical kiwi", createdAt = 1L, lastAccessedAt = 1L, source = "persona"),
    )
    private val coreVectorized = mutableSetOf(11L)
    private val episodicVectorized = mutableSetOf(12L)
    private val kiwiVectorized = mutableSetOf(13L)

    /** chat_summaries: row id to text (#2881). None by default, as on every phone until something writes one. */
    private val summaryRows = mutableMapOf<Long, String>()
    private val summaryVectorized = mutableSetOf<Long>()

    /** Vec tables that exist, with the rowIds that have a vector, and the first value of the last vector per row. */
    private val vectors = mutableMapOf<String, MutableSet<Long>>()
    private val vectorValues = mutableMapOf<Pair<String, Long>, Float>()
    private var rowIdScans = 0

    /** Messages forgotten (#2954): the guarded insert refuses them and their forget state says so. */
    private val forgottenMessageIds = mutableSetOf<String>()

    /** message_embeddings: messageId to rowId. */
    private val messageRowIds = mutableMapOf("message-1" to 1L, "message-2" to 2L)
    private var nextMessageRowId = 2L
    private var messages = listOf(
        MessageEntity("message-1", "conversation-1", "user", "canonical message", null, 1L),
        MessageEntity("message-blank", "conversation-1", "user", "   ", null, 2L),
        MessageEntity("message-2", "conversation-1", "user", "second message", null, 3L),
    )

    private val probeText = "semantic index migration probe"

    @BeforeEach
    fun setUp() {
        temporaryRoot = File(System.getProperty("java.io.tmpdir"), "arctic-migration-${System.nanoTime()}")
        externalModelsDirectory = File(temporaryRoot, "external/models").apply { mkdirs() }
        internalFilesDirectory = File(temporaryRoot, "internal").apply { mkdirs() }
        every { context.getExternalFilesDir("models") } returns externalModelsDirectory
        every { context.filesDir } returns internalFilesDirectory
        migration = EmbeddingIndexMigration(
            embeddingEngine = embeddingEngine,
            vectorStore = vectorStore,
            messageDao = messageDao,
            messageEmbeddingDao = messageEmbeddingDao,
            coreMemoryDao = coreMemoryDao,
            episodicMemoryDao = episodicMemoryDao,
            kiwiMemoryDao = kiwiMemoryDao,
            chatSummaryDao = chatSummaryDao,
            modelPreferences = modelPreferences,
            context = context,
        )

        storedIdentity = EmbeddingIndexMigration.INDEX_IDENTITY
        vectors[EmbeddingIndexMigration.MESSAGE_TABLE] = mutableSetOf(1L, 2L)
        vectors[EmbeddingIndexMigration.CORE_TABLE] = mutableSetOf(11L)
        vectors[EmbeddingIndexMigration.EPISODIC_TABLE] = mutableSetOf(12L)
        vectors[EmbeddingIndexMigration.KIWI_TABLE] = mutableSetOf(13L)
        vectors[EmbeddingIndexMigration.CHAT_SUMMARY_TABLE] = mutableSetOf()

        coEvery { modelPreferences.getEmbeddingIndexIdentity() } answers { storedIdentity }
        coEvery { modelPreferences.setEmbeddingIndexIdentity(any()) } answers {
            val value = firstArg<String>()
            storedIdentity = value
            identityWrites += value
            events += "identity:$value"
            onIdentityWrite(value)
        }

        coEvery { embeddingEngine.embedDocument(any()) } answers {
            val text = firstArg<String>()
            onEmbed(text)
            if (text == failOnText || text in alwaysFail) throw IllegalStateException("embed failed for $text")
            // Logged only on success: a failed attempt has not embedded anything.
            events += "embed:$text"
            FloatArray(EmbeddingIndexMigration.DIMENSIONS) { index -> if (index == 0) text.length.toFloat() else 0.25f }
        }

        every { vectorStore.hasTable(any()) } answers { vectors.containsKey(firstArg<String>()) }
        every { vectorStore.createTable(any(), any()) } answers {
            vectors.getOrPut(firstArg<String>()) { mutableSetOf() }
            Unit
        }
        every { vectorStore.dropTable(any()) } answers { vectors.remove(firstArg<String>()); Unit }
        every { vectorStore.upsert(any(), any(), any()) } answers {
            val table = firstArg<String>()
            val rowId = secondArg<Long>()
            val vector = thirdArg<FloatArray>()
            val rows = vectors[table] ?: throw IllegalStateException("no such table $table")
            rows += rowId
            vectorValues[table to rowId] = vector[0]
            onUpsert(table, rowId)
            Unit
        }
        every { vectorStore.delete(any(), any()) } answers {
            vectors[firstArg<String>()]?.remove(secondArg<Long>())
            Unit
        }
        every { vectorStore.rowIds(any()) } answers {
            rowIdScans++
            val table = firstArg<String>()
            onScan(table)
            (vectors[table] ?: throw IllegalStateException("no such table $table")).toSet()
        }

        coEvery { messageDao.getAllForEmbedding() } answers { messages }
        coEvery { messageEmbeddingDao.hasAny() } answers { messageRowIds.isNotEmpty() }
        coEvery { messageEmbeddingDao.deleteAll() } answers {
            messageRowIds.clear()
            nextMessageRowId = 0L
        }
        coEvery { messageEmbeddingDao.getRowIdForMessage(any()) } answers { messageRowIds[firstArg<String>()] }
        coEvery { messageEmbeddingDao.insertIfModelFacing(any()) } answers {
            val entity = firstArg<MessageEmbeddingEntity>()
            if (entity.messageId in forgottenMessageIds) null else {
                val rowId = ++nextMessageRowId
                messageRowIds[entity.messageId] = rowId
                rowId
            }
        }
        coEvery { messageEmbeddingDao.indexBlockById(any()) } answers {
            val id = firstArg<String>()
            if (messages.none { it.id == id }) null else if (id in forgottenMessageIds) "forgotten" else if (messages.any { it.id == id && it.indexExcluded }) "excluded" else ""
        }
        coEvery { messageEmbeddingDao.insert(any()) } answers {
            val entity = firstArg<MessageEmbeddingEntity>()
            val rowId = ++nextMessageRowId
            messageRowIds[entity.messageId] = rowId
            rowId
        }
        coEvery { messageEmbeddingDao.getByRowId(any()) } answers {
            val rowId = firstArg<Long>()
            messageRowIds.entries.find { it.value == rowId }?.let { MessageEmbeddingEntity(rowId = it.value, messageId = it.key, conversationId = "conversation-1") }
        }
        coEvery { messageEmbeddingDao.getByRowIds(any()) } answers {
            val rowIds = firstArg<List<Long>>()
            messageRowIds.entries.filter { it.value in rowIds }.map { MessageEmbeddingEntity(rowId = it.value, messageId = it.key, conversationId = "conversation-1") }
        }
        coEvery { messageDao.getModelFacingByIds(any()) } answers {
            val ids = firstArg<List<String>>()
            messages.filter { it.id in ids && it.id !in forgottenMessageIds }
        }
        coEvery { messageEmbeddingDao.getAllRowIds() } answers { messageRowIds.values.toList() }
        coEvery { messageEmbeddingDao.deleteByRowIds(any()) } answers {
            val rowIds = firstArg<List<Long>>()
            messageRowIds.entries.removeAll { it.value in rowIds }
            Unit
        }

        wireCoreRowDao()
        wireEpisodicRowDao()
        wireKiwiRowDao()
        wireChatSummaryRowDao()
    }

    private fun wireChatSummaryRowDao() {
        coEvery { chatSummaryDao.getAllRowIds() } answers { summaryRows.keys.toList() }
        coEvery { chatSummaryDao.getVectorizedRowIds() } answers { summaryRows.keys.filter { it in summaryVectorized } }
        coEvery { chatSummaryDao.getUnvectorizedRowIds() } answers { summaryRows.keys.filter { it !in summaryVectorized } }
        coEvery { chatSummaryDao.getTextByRowId(any()) } answers { summaryRows[firstArg<Long>()] }
        coEvery { chatSummaryDao.markVectorized(any()) } answers { summaryVectorized += firstArg<Long>() }
        coEvery { chatSummaryDao.markVectorizedIfText(any(), any()) } answers {
            if (summaryRows[firstArg<Long>()] == secondArg<String>()) { summaryVectorized += firstArg<Long>(); 1 } else 0
        }
        coEvery { chatSummaryDao.markUnvectorizedByRowIds(any()) } answers { summaryVectorized.removeAll(firstArg<List<Long>>().toSet()); Unit }
        coEvery { chatSummaryDao.markAllUnvectorized() } answers { summaryVectorized.clear() }
    }

    private fun wireCoreRowDao() {
        coEvery { coreMemoryDao.getAll() } answers { coreRows }
        coEvery { coreMemoryDao.getUnvectorized() } answers { coreRows.filter { it.rowId !in coreVectorized } }
        coEvery { coreMemoryDao.getUnvectorizedRowIds() } answers { coreRows.filter { it.rowId !in coreVectorized }.map { it.rowId } }
        coEvery { coreMemoryDao.hasVectorized() } answers { coreVectorized.isNotEmpty() }
        coEvery { coreMemoryDao.markVectorized(any()) } answers { coreVectorized += firstArg<Long>() }
        coEvery { coreMemoryDao.markVectorizedIfContent(any(), any()) } answers {
            val row = coreRows.find { it.rowId == firstArg<Long>() }
            if (row != null && row.content == secondArg<String>()) {
                coreVectorized += row.rowId
                1
            } else {
                0
            }
        }
        coEvery { coreMemoryDao.getContentByRowId(any()) } answers { coreRows.find { it.rowId == firstArg<Long>() }?.content }
        coEvery { coreMemoryDao.getAllRowIds() } answers { coreRows.map { it.rowId } }
        coEvery { coreMemoryDao.getVectorizedRowIds() } answers { coreVectorized.filter { id -> coreRows.any { it.rowId == id } } }
        coEvery { coreMemoryDao.markUnvectorizedByRowIds(any()) } answers { coreVectorized.removeAll(firstArg<List<Long>>().toSet()); Unit }
        coEvery { coreMemoryDao.markAllUnvectorized() } answers { coreVectorized.clear() }
    }

    private fun wireEpisodicRowDao() {
        coEvery { episodicMemoryDao.getAll() } answers { episodicRows }
        coEvery { episodicMemoryDao.getUnvectorized() } answers { episodicRows.filter { it.rowId !in episodicVectorized } }
        coEvery { episodicMemoryDao.getUnvectorizedRowIds() } answers { episodicRows.filter { it.rowId !in episodicVectorized }.map { it.rowId } }
        coEvery { episodicMemoryDao.hasVectorized() } answers { episodicVectorized.isNotEmpty() }
        coEvery { episodicMemoryDao.markVectorized(any()) } answers { episodicVectorized += firstArg<Long>() }
        coEvery { episodicMemoryDao.markVectorizedIfContent(any(), any()) } answers {
            val row = episodicRows.find { it.rowId == firstArg<Long>() }
            if (row != null && row.content == secondArg<String>()) {
                episodicVectorized += row.rowId
                1
            } else {
                0
            }
        }
        coEvery { episodicMemoryDao.getContentByRowId(any()) } answers { episodicRows.find { it.rowId == firstArg<Long>() }?.content }
        coEvery { episodicMemoryDao.getAllRowIds() } answers { episodicRows.map { it.rowId } }
        coEvery { episodicMemoryDao.getVectorizedRowIds() } answers { episodicVectorized.filter { id -> episodicRows.any { it.rowId == id } } }
        coEvery { episodicMemoryDao.markUnvectorizedByRowIds(any()) } answers { episodicVectorized.removeAll(firstArg<List<Long>>().toSet()); Unit }
        coEvery { episodicMemoryDao.markAllUnvectorized() } answers { episodicVectorized.clear() }
    }

    private fun wireKiwiRowDao() {
        coEvery { kiwiMemoryDao.getAll() } answers { kiwiRows }
        coEvery { kiwiMemoryDao.getUnvectorized() } answers { kiwiRows.filter { it.rowId !in kiwiVectorized } }
        coEvery { kiwiMemoryDao.getUnvectorizedRowIds() } answers { kiwiRows.filter { it.rowId !in kiwiVectorized }.map { it.rowId } }
        coEvery { kiwiMemoryDao.hasVectorized() } answers { kiwiVectorized.isNotEmpty() }
        coEvery { kiwiMemoryDao.markVectorized(any()) } answers { kiwiVectorized += firstArg<Long>() }
        coEvery { kiwiMemoryDao.markVectorizedIfContent(any(), any()) } answers {
            val row = kiwiRows.find { it.rowId == firstArg<Long>() }
            if (row != null && row.content == secondArg<String>()) {
                kiwiVectorized += row.rowId
                1
            } else {
                0
            }
        }
        coEvery { kiwiMemoryDao.getContentByRowId(any()) } answers { kiwiRows.find { it.rowId == firstArg<Long>() }?.content }
        coEvery { kiwiMemoryDao.getAllRowIds() } answers { kiwiRows.map { it.rowId } }
        coEvery { kiwiMemoryDao.getVectorizedRowIds() } answers { kiwiVectorized.filter { id -> kiwiRows.any { it.rowId == id } } }
        coEvery { kiwiMemoryDao.markUnvectorizedByRowIds(any()) } answers { kiwiVectorized.removeAll(firstArg<List<Long>>().toSet()); Unit }
        coEvery { kiwiMemoryDao.markAllUnvectorized() } answers { kiwiVectorized.clear() }
    }

    @AfterEach
    fun tearDown() {
        temporaryRoot.deleteRecursively()
    }

    /** A new process over the same stores: the in-memory state of [migration] is gone. */
    private fun restartedMigration(): EmbeddingIndexMigration = EmbeddingIndexMigration(
        embeddingEngine = embeddingEngine,
        vectorStore = vectorStore,
        messageDao = messageDao,
        messageEmbeddingDao = messageEmbeddingDao,
        coreMemoryDao = coreMemoryDao,
        episodicMemoryDao = episodicMemoryDao,
        kiwiMemoryDao = kiwiMemoryDao,
        chatSummaryDao = chatSummaryDao,
        modelPreferences = modelPreferences,
        context = context,
    )

    /** Runs [EmbeddingIndexMigration.ensureCurrent], then settles any repair it started. */
    private suspend fun settle(): Boolean {
        migration.ensureCurrent()
        migration.joinBackground()
        return migration.awaitRepair()
    }

    private fun embeddedDocuments() = events.filter { it.startsWith("embed:") }
        .map { it.removePrefix("embed:") }
        .filter { it != probeText }

    private val identityComplete = "identity:${EmbeddingIndexMigration.INDEX_IDENTITY}"

    @Test
    fun `removes legacy model and tokenizer only after complete index rebuild`() = runTest {
        storedIdentity = null
        val legacyAssets = listOf(
            File(externalModelsDirectory, "embeddinggemma-300M_seq512_mixed-precision.tflite"),
            File(externalModelsDirectory, "embeddinggemma-300M_seq512_mixed-precision.qualcomm.sm8550.tflite"),
            File(File(internalFilesDirectory, "models"), "sentencepiece.model"),
        )
        legacyAssets.forEach { asset ->
            asset.parentFile?.mkdirs()
            asset.writeText("legacy")
        }
        onIdentityWrite = { value ->
            if (value == EmbeddingIndexMigration.INDEX_IDENTITY) assertFalse(legacyAssets.any { it.exists() })
        }

        assertTrue(settle())

        assertFalse(legacyAssets.any { it.exists() })
        assertEquals(EmbeddingIndexMigration.INDEX_IDENTITY, storedIdentity)
    }

    @Test
    fun `fresh install rebuilds all indexes and records the identity only at the end`() = runTest {
        storedIdentity = null

        assertTrue(settle())

        verify(exactly = 5) { vectorStore.dropTable(any()) }
        verify(exactly = 5) { vectorStore.createTable(any(), EmbeddingIndexMigration.DIMENSIONS) }
        coVerify(exactly = 1) { messageEmbeddingDao.deleteAll() }
        coVerify(exactly = 1) { messageEmbeddingDao.insertIfModelFacing(MessageEmbeddingEntity(messageId = "message-1", conversationId = "conversation-1")) }
        coVerify(exactly = 0) { messageEmbeddingDao.insertIfModelFacing(match { it.messageId == "message-blank" }) }
        verify(exactly = 1) { vectorStore.upsert(EmbeddingIndexMigration.MESSAGE_TABLE, 1L, any()) }
        verify(exactly = 1) { vectorStore.upsert(EmbeddingIndexMigration.MESSAGE_TABLE, 2L, any()) }
        verify(exactly = 1) { vectorStore.upsert(EmbeddingIndexMigration.CORE_TABLE, 11L, any()) }
        verify(exactly = 1) { vectorStore.upsert(EmbeddingIndexMigration.EPISODIC_TABLE, 12L, any()) }
        verify(exactly = 1) { vectorStore.upsert(EmbeddingIndexMigration.KIWI_TABLE, 13L, any()) }
        coVerify(exactly = 0) { messageEmbeddingDao.insert(match { it.messageId == "message-blank" }) }
        assertEquals(listOf(EmbeddingIndexMigration.REBUILDING_IDENTITY, EmbeddingIndexMigration.INDEX_IDENTITY), identityWrites.takeLast(2))
        assertEquals(EmbeddingIndexMigration.INDEX_IDENTITY, storedIdentity)
    }

    @Test
    fun `current identity with every row vectorized does no work`() = runTest {
        assertTrue(migration.ensureCurrent())
        migration.joinBackground()
        assertTrue(migration.awaitRepair())

        coVerify(exactly = 0) { embeddingEngine.embedDocument(match { it != probeText }) }
        verify(exactly = 0) { vectorStore.dropTable(any()) }
        assertTrue(identityWrites.isEmpty())
    }

    @Test
    fun `one unvectorized memory among many is embedded alone, with no rebuild`() = runTest {
        // Regression for #2940: one row without a vector used to drop all four indexes and re-embed everything.
        coreRows = (1L..201L).map { rowId ->
            CoreMemoryEntity(rowId = rowId, id = "core-$rowId", content = "core $rowId", createdAt = 1L, lastAccessedAt = 1L, source = "user")
        }
        coreVectorized.clear()
        coreVectorized += (1L..201L).filter { it != 42L }
        vectors[EmbeddingIndexMigration.CORE_TABLE] = coreVectorized.toMutableSet()

        assertTrue(settle())

        verify(exactly = 0) { vectorStore.dropTable(any()) }
        verify(exactly = 0) { vectorStore.createTable(any(), any()) }
        coVerify(exactly = 0) { messageEmbeddingDao.deleteAll() }
        assertEquals(listOf("core 42"), embeddedDocuments())
        verify(exactly = 1) { vectorStore.upsert(EmbeddingIndexMigration.CORE_TABLE, 42L, any()) }
        assertTrue(identityWrites.isEmpty())
    }

    @Test
    fun `a vec table lost while rows still claim vectors is rebuilt`() = runTest {
        vectors.remove(EmbeddingIndexMigration.CORE_TABLE)

        assertFalse(migration.ensureCurrent())
        migration.joinBackground()
        assertTrue(migration.awaitRepair())

        verify(exactly = 5) { vectorStore.dropTable(any()) }
        assertEquals(EmbeddingIndexMigration.INDEX_IDENTITY, storedIdentity)
    }

    @Test
    fun `an inspection error changes nothing and answers false`() = runTest {
        // Regression for #2940 review B1: a store that cannot answer must not be read as damaged.
        every { vectorStore.hasTable(any()) } throws IllegalStateException("sqlite error")

        assertFalse(migration.ensureCurrent())
        migration.joinBackground()
        assertFalse(migration.awaitRepair())

        verify(exactly = 0) { vectorStore.dropTable(any()) }
        verify(exactly = 0) { vectorStore.createTable(any(), any()) }
        assertTrue(identityWrites.isEmpty())
        assertEquals(EmbeddingIndexMigration.INDEX_IDENTITY, storedIdentity)
        assertTrue(11L in coreVectorized)
    }

    @Test
    fun `a database error during inspection changes nothing and answers false`() = runTest {
        // Regression for #2940 review B1: "database is locked" must not blank the identity or drop the indexes.
        coEvery { coreMemoryDao.getUnvectorizedRowIds() } throws IllegalStateException("database is locked")

        assertFalse(migration.ensureCurrent())
        migration.joinBackground()
        assertFalse(migration.awaitRepair())

        verify(exactly = 0) { vectorStore.dropTable(any()) }
        assertTrue(identityWrites.isEmpty())
        assertEquals(EmbeddingIndexMigration.INDEX_IDENTITY, storedIdentity)
        assertEquals(setOf(1L, 2L), vectors[EmbeddingIndexMigration.MESSAGE_TABLE])
    }

    @Test
    fun `cancellation during inspection is rethrown`() = runTest {
        // Regression for #2940 review B1: a cancelled chat turn must not be read as a damaged index.
        coEvery { modelPreferences.getEmbeddingIndexIdentity() } throws CancellationException("cancelled")

        try {
            migration.ensureCurrent()
            fail("the cancellation must propagate")
        } catch (expected: CancellationException) {
            assertTrue(identityWrites.isEmpty())
        }
    }

    @Test
    fun `a failed repair backs off on the elapsed clock, not the wall clock`() = runTest {
        // Regression for #2940 review: back-off must use elapsed time, and a failed attempt must wait out the window.
        var now = 0L
        migration.elapsedMs = { now }
        storedIdentity = null
        var probes = 0
        coEvery { embeddingEngine.embedDocument(probeText) } answers { probes++; FloatArray(0) }

        assertFalse(migration.ensureCurrent())
        migration.joinBackground()
        assertEquals(1, probes)

        now = 10_000L
        assertFalse(migration.ensureCurrent())
        migration.joinBackground()
        assertEquals(1, probes)

        now = EmbeddingIndexMigration.RETRY_BACKOFF_MS + 1
        assertFalse(migration.ensureCurrent())
        migration.joinBackground()
        assertEquals(2, probes)
    }

    @Test
    fun `an embedding model that is not loaded keeps search usable and destroys nothing`() = runTest {
        kiwiVectorized.clear()
        coEvery { embeddingEngine.embedDocument(probeText) } returns FloatArray(0)

        assertTrue(migration.ensureCurrent())
        migration.joinBackground()
        assertFalse(migration.awaitRepair())

        verify(exactly = 0) { vectorStore.dropTable(any()) }
        assertTrue(kiwiVectorized.isEmpty())
        coVerify(exactly = 0) { modelPreferences.setEmbeddingIndexIdentity(any()) }
    }

    @Test
    fun `a model that is not loaded does not start a rebuild that drops the old indexes`() = runTest {
        storedIdentity = null
        coEvery { embeddingEngine.embedDocument(probeText) } returns FloatArray(0)

        assertFalse(migration.ensureCurrent())
        migration.joinBackground()
        assertFalse(migration.awaitRepair())

        verify(exactly = 0) { vectorStore.dropTable(any()) }
        coVerify(exactly = 0) { messageEmbeddingDao.deleteAll() }
        assertTrue(identityWrites.isEmpty())
    }

    @Test
    fun `an interrupted rebuild resumes from its marker without embedding finished messages again`() = runTest {
        // Regression for #2940: a rebuild killed mid-pass used to start again from the first message.
        storedIdentity = null
        var interrupted = false
        onEmbed = { text ->
            if (text == "second message" && !interrupted) {
                interrupted = true
                throw CancellationException("process killed mid-rebuild")
            }
        }

        try {
            migration.ensureCurrent()
            migration.joinBackground()
        } catch (expected: CancellationException) {
            // The background pass was cancelled, as a killed process would be.
        }
        assertEquals(EmbeddingIndexMigration.REBUILDING_IDENTITY, storedIdentity)
        assertEquals(listOf("canonical message"), embeddedDocuments())

        assertTrue(settle())

        assertEquals(
            listOf("canonical message", "second message", "canonical core", "canonical episode", "canonical kiwi"),
            embeddedDocuments(),
        )
        assertEquals(EmbeddingIndexMigration.INDEX_IDENTITY, storedIdentity)
    }

    @Test
    fun `a message that fails is retried in the same process without re-embedding finished rows`() = runTest {
        var now = 0L
        migration.elapsedMs = { now }
        storedIdentity = null
        failOnText = "second message"

        assertFalse(settle())
        assertEquals(EmbeddingIndexMigration.INDEX_IDENTITY, storedIdentity)
        assertEquals(1, embeddedDocuments().count { it == "canonical core" })

        failOnText = null
        now = EmbeddingIndexMigration.RETRY_BACKOFF_MS + 1
        assertTrue(settle())

        assertEquals(1, embeddedDocuments().count { it == "canonical message" })
        assertEquals(1, embeddedDocuments().count { it == "second message" })
        assertEquals(1, embeddedDocuments().count { it == "canonical core" })
        assertNotNull(messageRowIds["message-2"])
    }

    @Test
    fun `an interruption before the rebuild marker restarts only the cheap reset`() = runTest {
        // Clearing happens before the marker, so a kill there leaves no marker and the next run starts fresh.
        storedIdentity = null
        coEvery { messageEmbeddingDao.deleteAll() } throws IllegalStateException("killed")

        assertFalse(settle())
        assertEquals(EmbeddingIndexMigration.NO_INDEX_IDENTITY, storedIdentity)
        assertEquals(emptyList<String>(), embeddedDocuments())

        coEvery { messageEmbeddingDao.deleteAll() } answers { messageRowIds.clear(); nextMessageRowId = 0L }
        assertTrue(settle())
        assertEquals(EmbeddingIndexMigration.INDEX_IDENTITY, storedIdentity)
    }

    @Test
    fun `a failed repair leaves the row unvectorized so the next attempt finds it`() = runTest {
        kiwiVectorized.clear()
        failOnText = "canonical kiwi"

        assertTrue(migration.ensureCurrent())
        migration.joinBackground()
        assertFalse(migration.awaitRepair())
        assertTrue(kiwiVectorized.isEmpty())

        failOnText = null
        assertTrue(settle())
        assertEquals(setOf(13L), kiwiVectorized)
    }

    @Test
    fun `a rebuild that fails before it completes is not recorded as complete`() = runTest {
        storedIdentity = null
        every { vectorStore.createTable(any(), any()) } throws IllegalStateException("simulated table creation failure")

        assertFalse(settle())
        assertFalse(storedIdentity == EmbeddingIndexMigration.INDEX_IDENTITY)

        every { vectorStore.createTable(any(), any()) } answers {
            vectors.getOrPut(firstArg<String>()) { mutableSetOf() }
            Unit
        }
        assertTrue(settle())
        assertEquals(EmbeddingIndexMigration.INDEX_IDENTITY, storedIdentity)
    }

    @Test
    fun `a row that always fails is skipped and the rest of the pass still runs`() = runTest {
        // Regression for #2940 review: one bad row must not stop the others from being repaired.
        coreVectorized.clear()
        episodicVectorized.clear()
        alwaysFail += "canonical core"

        assertFalse(migration.awaitRepair())

        assertFalse(11L in coreVectorized)
        assertTrue(12L in episodicVectorized)
    }

    @Test
    fun `a rebuild with a row that always fails still records the identity and leaves that row for later`() = runTest {
        storedIdentity = null
        alwaysFail += "canonical core"

        assertFalse(migration.awaitRepair())

        assertEquals(EmbeddingIndexMigration.INDEX_IDENTITY, storedIdentity)
        assertFalse(11L in coreVectorized)
        assertTrue(12L in episodicVectorized)
    }

    @Test
    fun `a message sent during the rebuild is indexed before the identity is written`() = runTest {
        // Regression for #2940 review B2: the rebuild used to read one snapshot of messages and never see later ones.
        storedIdentity = null
        onEmbed = { text ->
            if (text == "canonical message") {
                messages = messages + MessageEntity("message-late", "conversation-1", "user", "late message", null, 4L)
            }
        }

        assertTrue(settle())

        val lateEmbed = events.indexOf("embed:late message")
        assertTrue(lateEmbed >= 0, "the message sent during the rebuild was never embedded")
        assertTrue(lateEmbed < events.indexOf(identityComplete))
        assertNotNull(messageRowIds["message-late"])
    }

    @Test
    fun `a message written as the identity is recorded is still indexed`() = runTest {
        // Regression for #2940 review B2: a write that lands after the last pass must be caught by the pass after it.
        storedIdentity = null
        var raced = false
        onIdentityWrite = { value ->
            if (value == EmbeddingIndexMigration.INDEX_IDENTITY && !raced) {
                raced = true
                messages = messages + MessageEntity("message-race", "conversation-1", "user", "race message", null, 5L)
            }
        }

        assertTrue(settle())

        assertTrue(events.indexOf("embed:race message") > events.indexOf(identityComplete))
        assertNotNull(messageRowIds["message-race"])
    }

    @Test
    fun `an edit during a pass gets a vector for the new text`() = runTest {
        // Regression for #2940 review B3: a row edited while its vector was written kept the old text's vector.
        coreVectorized.clear()
        onEmbed = { text ->
            if (text == "canonical core") {
                coreRows = listOf(
                    CoreMemoryEntity(rowId = 11L, id = "core-1", content = "edited core", createdAt = 1L, lastAccessedAt = 1L, source = "user"),
                )
            }
        }

        assertTrue(settle())

        assertTrue("edited core" in embeddedDocuments())
        assertEquals("edited core".length.toFloat(), vectorValues[EmbeddingIndexMigration.CORE_TABLE to 11L])
        assertTrue(11L in coreVectorized)
    }

    @Test
    fun `a row deleted during its pass leaves no vector behind`() = runTest {
        // Regression for #2940 review B5: a vector written after its row was deleted must be removed.
        coreVectorized.clear()
        onEmbed = { text -> if (text == "canonical core") coreRows = emptyList() }

        assertTrue(settle())

        verify(exactly = 1) { vectorStore.delete(EmbeddingIndexMigration.CORE_TABLE, 11L) }
        assertFalse(11L in vectors[EmbeddingIndexMigration.CORE_TABLE].orEmpty())
    }

    @Test
    fun `a message deleted during its vector write leaves no vector behind`() = runTest {
        // Regression for #2940 review B5: messages get the same check as memories.
        storedIdentity = null
        onUpsert = { table, rowId ->
            if (table == EmbeddingIndexMigration.MESSAGE_TABLE && rowId == 2L) {
                messageRowIds.remove("message-2")
                messages = messages.filter { it.id != "message-2" }
            }
        }

        assertTrue(settle())

        verify(exactly = 1) { vectorStore.delete(EmbeddingIndexMigration.MESSAGE_TABLE, 2L) }
        assertFalse(messageRowIds.containsKey("message-2"))
    }

    @Test
    fun `integrity check re-embeds a row that Room says is vectorized but has no vector`() = runTest {
        // Regression for #2940 review B4: a half-built index from an earlier build never healed.
        vectors[EmbeddingIndexMigration.CORE_TABLE]!!.remove(11L)

        assertTrue(migration.ensureCurrent())
        assertTrue(migration.awaitIntegrity())
        migration.joinBackground()
        assertTrue(migration.awaitRepair())

        assertTrue("canonical core" in embeddedDocuments())
        assertTrue(11L in vectors[EmbeddingIndexMigration.CORE_TABLE]!!)
    }

    @Test
    fun `integrity check removes a vector whose row is gone`() = runTest {
        vectors[EmbeddingIndexMigration.CORE_TABLE]!!.add(99L)

        assertTrue(migration.awaitIntegrity())

        verify(exactly = 1) { vectorStore.delete(EmbeddingIndexMigration.CORE_TABLE, 99L) }
    }

    @Test
    fun `integrity check repairs a message row whose vector is missing, in place`() = runTest {
        vectors[EmbeddingIndexMigration.MESSAGE_TABLE]!!.remove(1L)

        assertTrue(migration.awaitIntegrity())

        assertTrue("canonical message" in embeddedDocuments())
        assertEquals(1L, messageRowIds["message-1"])
        assertTrue(1L in vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE))
    }

    @Test
    fun `integrity removes a lost message row whose message is gone`() = runTest {
        // Regression for #2940 round 4: a row is cleaned up only when it is among the lost ones.
        messageRowIds["message-gone"] = 77L

        assertTrue(migration.awaitIntegrity())

        assertFalse(messageRowIds.containsKey("message-gone"))
        verify(exactly = 0) { vectorStore.delete(EmbeddingIndexMigration.MESSAGE_TABLE, 77L) }
    }

    @Test
    fun `a kill halfway through repairing lost message vectors keeps every row, and a new start gives each a vector`() = runTest {
        // Regression for #2940 round 4: rows are repaired in place, so a kill leaves a row without a vector, not no row.
        messages = listOf(
            MessageEntity("message-1", "conversation-1", "user", "canonical message", null, 1L),
            MessageEntity("message-2", "conversation-1", "user", "second message", null, 2L),
            MessageEntity("message-3", "conversation-1", "user", "third message", null, 3L),
        )
        messageRowIds.clear()
        messageRowIds += mapOf("message-1" to 1L, "message-2" to 2L, "message-3" to 3L)
        vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE).clear()
        var killed = false
        onEmbed = { text ->
            if (text == "second message" && !killed) {
                killed = true
                throw CancellationException("killed halfway")
            }
        }

        try {
            migration.awaitIntegrity()
            fail("the kill must propagate")
        } catch (expected: CancellationException) {
            // The process was killed here.
        }
        assertEquals(setOf(1L, 2L, 3L), messageRowIds.values.toSet())
        assertEquals(setOf(1L), vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE))

        assertTrue(restartedMigration().awaitIntegrity())

        assertEquals(setOf(1L, 2L, 3L), messageRowIds.values.toSet())
        assertEquals(setOf(1L, 2L, 3L), vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE))
    }

    /** What the forget path does (#2954) at its commit: the message is marked, its row goes, and it leaves the reads. */
    private fun forgetMessageNow(messageId: String) {
        forgottenMessageIds += messageId
        messages = messages.filter { it.id != messageId }
        messageRowIds.remove(messageId)
    }

    @Test
    fun `a failed model probe changes nothing and leaves the integrity check not done`() = runTest {
        // Regression for #2940 round 5: the probe is needed before a write, and a failed probe writes nothing.
        vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE).remove(2L)
        coEvery { embeddingEngine.embedDocument(probeText) } returns FloatArray(0)

        assertFalse(migration.awaitIntegrity())

        assertTrue(messageRowIds.containsKey("message-2"))
        assertFalse(2L in vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE))
        assertTrue(11L in coreVectorized)
        verify(exactly = 0) { vectorStore.delete(any(), any()) }

        coEvery { embeddingEngine.embedDocument(probeText) } returns FloatArray(EmbeddingIndexMigration.DIMENSIONS)
        assertTrue(migration.awaitIntegrity())
        assertTrue(2L in vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE))
    }

    @Test
    fun `a row that appears during the probe at a stray's id keeps its vector`() = runTest {
        // Regression for #2940 round 6: strays are re-checked just before removal, after a slow probe.
        vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE).remove(2L)
        vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE).add(88L)
        vectors.getValue(EmbeddingIndexMigration.CORE_TABLE).add(77L)
        onEmbed = { text ->
            if (text == probeText) {
                messageRowIds["message-88"] = 88L
                coreRows = coreRows + CoreMemoryEntity(rowId = 77L, id = "core-77", content = "appeared", createdAt = 1L, lastAccessedAt = 1L, source = "user")
            }
        }

        assertTrue(migration.awaitIntegrity())

        assertTrue(88L in vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE))
        assertTrue(77L in vectors.getValue(EmbeddingIndexMigration.CORE_TABLE))
        verify(exactly = 0) { vectorStore.delete(EmbeddingIndexMigration.MESSAGE_TABLE, 88L) }
        verify(exactly = 0) { vectorStore.delete(EmbeddingIndexMigration.CORE_TABLE, 77L) }
    }

    @Test
    fun `a stray vector is removed without loading the model`() = runTest {
        // Regression for #2940 round 5: removing a stray needs no model, so no probe runs for it.
        vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE).add(88L)

        assertTrue(migration.awaitIntegrity())

        verify(exactly = 1) { vectorStore.delete(EmbeddingIndexMigration.MESSAGE_TABLE, 88L) }
        coVerify(exactly = 0) { embeddingEngine.embedDocument(probeText) }
    }

    @Test
    fun `a message that keeps failing makes the retry read only its own messages`() = runTest {
        // Regression for #2940 round 5: a retry reads its messages by id, not the whole message table.
        var now = 0L
        migration.elapsedMs = { now }
        vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE).remove(2L)
        failOnText = "second message"

        assertTrue(migration.awaitIntegrity())
        assertFalse(settle())
        now = EmbeddingIndexMigration.RETRY_BACKOFF_MS + 1
        assertFalse(settle())

        coVerify(exactly = 0) { messageDao.getAllForEmbedding() }
    }

    @Test
    fun `a healthy start reads no message text`() = runTest {
        // Regression for #2940 round 4: the integrity pass reads message text only for a lost row.
        assertTrue(migration.awaitIntegrity())

        coVerify(exactly = 0) { messageDao.getAllForEmbedding() }
        coVerify(exactly = 0) { embeddingEngine.embedDocument(any()) }
    }

    @Test
    fun `a message forgotten while the rebuild embeds it ends with no row and no vector`() = runTest {
        // Regression for #2939 round 4: the forget lands after the row is written and before the vector is.
        storedIdentity = null
        var forgotten = false
        onEmbed = { text ->
            if (text == "canonical message" && !forgotten) {
                forgotten = true
                forgetMessageNow("message-1")
            }
        }

        assertTrue(settle())

        assertFalse(messageRowIds.containsKey("message-1"))
        assertFalse(1L in vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE))
    }

    @Test
    fun `a message forgotten while its lost row is repaired ends with no row and no vector`() = runTest {
        // Regression for #2939 round 4: the forget lands during the in-place repair of a lost row.
        vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE).remove(2L)
        var forgotten = false
        onEmbed = { text ->
            if (text == "second message" && !forgotten) {
                forgotten = true
                forgetMessageNow("message-2")
            }
        }

        assertTrue(migration.awaitIntegrity())

        assertFalse(messageRowIds.containsKey("message-2"))
        assertFalse(2L in vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE))
    }

    @Test
    fun `a full rebuild with a forgotten exchange gives it no row and no vector`() = runTest {
        // Regression for #2939 round 4: a forgotten exchange is left out of the full rebuild, as the forget path leaves it.
        storedIdentity = null
        forgetMessageNow("message-2")

        assertTrue(settle())

        assertFalse(messageRowIds.containsKey("message-2"))
        assertFalse(2L in vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE))
        assertFalse("second message" in embeddedDocuments())
    }

    private fun leaveOut(messageId: String) {
        messages = messages.map { if (it.id == messageId) it.copy(indexExcluded = true) else it }
    }

    @Test
    fun `a full rebuild gives a message chat left out no row and no vector`() = runTest {
        // Regression for #2988: a rebuild used to index "Torch is on" and other messages chat leaves out.
        storedIdentity = null
        leaveOut("message-2")

        assertTrue(settle())

        assertEquals(setOf("message-1"), messageRowIds.keys)
        assertEquals(setOf(1L), vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE))
        assertFalse("second message" in embeddedDocuments())
    }

    @Test
    fun `the row repair deletes the row of a message chat left out`() = runTest {
        // Regression for #2988.
        vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE).remove(2L)
        leaveOut("message-2")

        assertTrue(migration.awaitIntegrity())

        assertFalse(messageRowIds.containsKey("message-2"))
        assertFalse(2L in vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE))
        assertFalse("second message" in embeddedDocuments())
    }

    @Test
    fun `a message left out while the rebuild embeds it ends with no row and no vector`() = runTest {
        // Regression for #2988: chat decides at the end of the turn, which can be during a rebuild.
        storedIdentity = null
        onEmbed = { text -> if (text == "canonical message") leaveOut("message-1") }

        assertTrue(settle())

        assertFalse(messageRowIds.containsKey("message-1"))
        assertFalse(1L in vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE))
    }

    @Test
    fun `a message whose embedding fails during a rebuild keeps its row and gets its vector after a restart`() = runTest {
        // Regression for #2940 round 4: a failed message used to lose its row, and a restart never found it again.
        storedIdentity = null
        failOnText = "second message"

        assertFalse(settle())
        val row = messageRowIds.getValue("message-2")
        assertFalse(row in vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE))

        failOnText = null
        assertTrue(restartedMigration().awaitIntegrity())

        assertEquals(row, messageRowIds.getValue("message-2"))
        assertTrue(row in vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE))
    }

    @Test
    fun `integrity check removes a message vector whose row is gone and does not index that message again`() = runTest {
        messageRowIds.remove("message-2")

        assertTrue(migration.awaitIntegrity())

        verify(exactly = 1) { vectorStore.delete(EmbeddingIndexMigration.MESSAGE_TABLE, 2L) }
        assertFalse("second message" in embeddedDocuments())
        assertFalse(messageRowIds.containsKey("message-2"))
    }

    @Test
    fun `a message chat left out has no row and stays out after a normal process start`() = runTest {
        // Regression for #2940 review R1: "Torch is on" is never indexed by design (#614), and an integrity pass must not index it.
        messages = messages + MessageEntity("message-torch", "conversation-1", "user", "Torch is on", null, 9L)

        assertTrue(migration.awaitIntegrity())

        assertFalse("Torch is on" in embeddedDocuments())
        assertFalse(messageRowIds.containsKey("message-torch"))
        coVerify(exactly = 0) { messageEmbeddingDao.insert(match { it.messageId == "message-torch" }) }
    }

    @Test
    fun `an upgraded install keeps a message chat left out unindexed and gives a core memory without a vector one`() = runTest {
        // Regression for #2940 review R1 (round 3): after an upgrade, "Torch is on" has no row and must stay out, and a
        // core memory that has no vector must get one on the first start.
        messages = messages + MessageEntity("message-torch", "conversation-1", "user", "Torch is on", null, 9L)
        coreRows = coreRows + CoreMemoryEntity(rowId = 60L, id = "core-60", content = "upgraded memory", createdAt = 1L, lastAccessedAt = 1L, source = "user")

        assertTrue(migration.ensureCurrent())
        migration.joinBackground()
        assertTrue(migration.awaitIntegrity())
        assertTrue(migration.awaitRepair())

        assertFalse("Torch is on" in embeddedDocuments())
        assertFalse(messageRowIds.containsKey("message-torch"))
        assertTrue("upgraded memory" in embeddedDocuments())
        assertTrue(60L in coreVectorized)
        assertTrue(60L in vectors.getValue(EmbeddingIndexMigration.CORE_TABLE))
    }

    @Test
    fun `a message that chat left out is not retried by an in-process repair`() = runTest {
        // Regression for #2940 review R1: only the message whose row failed is retried, never every message without a row.
        // "Torch is on" has no row by design; the failed message is message-2, whose vector the integrity check drops.
        var now = 0L
        migration.elapsedMs = { now }
        messages = messages + MessageEntity("message-torch", "conversation-1", "user", "Torch is on", null, 9L)
        vectors[EmbeddingIndexMigration.MESSAGE_TABLE]!!.remove(2L)
        failOnText = "second message"

        assertTrue(migration.awaitIntegrity())
        assertTrue(messageRowIds.containsKey("message-2"))
        assertFalse(settle())

        failOnText = null
        now = EmbeddingIndexMigration.RETRY_BACKOFF_MS + 1
        assertTrue(settle())

        assertFalse("Torch is on" in embeddedDocuments())
        assertEquals(1, embeddedDocuments().count { it == "second message" })
        assertTrue(messageRowIds.containsKey("message-2"))
        assertFalse(messageRowIds.containsKey("message-torch"))
    }

    @Test
    fun `a repair in the REPAIR state also starts the integrity check`() = runTest {
        // Regression for #2940 review: a row that keeps failing leaves the state at REPAIR, and the check must still run.
        coreVectorized.clear()

        assertTrue(migration.ensureCurrent())
        migration.joinBackground()

        verify(atLeast = 1) { vectorStore.rowIds(EmbeddingIndexMigration.MESSAGE_TABLE) }
    }

    @Test
    fun `integrity waits for the embedder and stays not done until it is ready`() = runTest {
        // A lost row makes the probe necessary (round 5: a healthy start loads no model).
        vectors.getValue(EmbeddingIndexMigration.MESSAGE_TABLE).remove(2L)
        coEvery { embeddingEngine.embedDocument(probeText) } returns FloatArray(0)

        assertFalse(migration.awaitIntegrity())
        assertTrue(messageRowIds.containsKey("message-2"))

        coEvery { embeddingEngine.embedDocument(probeText) } returns FloatArray(EmbeddingIndexMigration.DIMENSIONS)
        assertTrue(migration.awaitIntegrity())
        verify(atLeast = 1) { vectorStore.rowIds(EmbeddingIndexMigration.CORE_TABLE) }
    }

    @Test
    fun `a row added during the vector scan keeps its vector`() = runTest {
        // Regression for #2940 review: a row inserted between Room's snapshot and the scan is not an orphan.
        var raced = false
        onScan = { table ->
            if (table == EmbeddingIndexMigration.CORE_TABLE && !raced) {
                raced = true
                coreRows = coreRows + CoreMemoryEntity(rowId = 50L, id = "core-50", content = "added during scan", createdAt = 1L, lastAccessedAt = 1L, source = "user")
                coreVectorized += 50L
                vectors.getValue(EmbeddingIndexMigration.CORE_TABLE).add(50L)
            }
        }

        assertTrue(migration.awaitIntegrity())

        verify(exactly = 0) { vectorStore.delete(EmbeddingIndexMigration.CORE_TABLE, 50L) }
        assertTrue(50L in vectors.getValue(EmbeddingIndexMigration.CORE_TABLE))
    }

    @Test
    fun `integrity check runs once per process`() = runTest {
        assertTrue(migration.awaitIntegrity())
        assertTrue(migration.awaitIntegrity())

        verify(exactly = 1) { vectorStore.rowIds(EmbeddingIndexMigration.MESSAGE_TABLE) }
        verify(exactly = 1) { vectorStore.rowIds(EmbeddingIndexMigration.CORE_TABLE) }
    }

    @Test
    fun `awaitRepair never waits for the integrity scan`() = runTest {
        // The startup path must not carry the scan: only the once-per-process integrity check reads every rowid.
        vectors[EmbeddingIndexMigration.CORE_TABLE]!!.remove(11L)

        assertTrue(migration.awaitRepair())

        assertEquals(0, rowIdScans)
    }

    // ── Chat summaries (#2881) ────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `an update makes the empty summary table without the embedder and without touching the other indexes`() = runTest {
        vectors.remove(EmbeddingIndexMigration.CHAT_SUMMARY_TABLE)

        assertTrue(migration.ensureCurrent())
        migration.joinBackground()

        assertEquals(emptySet<Long>(), vectors[EmbeddingIndexMigration.CHAT_SUMMARY_TABLE])
        assertEquals(emptyList<String>(), events)
        verify(exactly = 0) { vectorStore.dropTable(any()) }
        verify(exactly = 1) { vectorStore.createTable(any(), any()) }
    }

    @Test
    fun `a summary table that cannot be made leaves search as it was`() = runTest {
        vectors.remove(EmbeddingIndexMigration.CHAT_SUMMARY_TABLE)
        every { vectorStore.createTable(any(), any()) } throws IllegalStateException("disk full")

        assertTrue(migration.ensureCurrent())
        migration.joinBackground()

        verify(exactly = 0) { vectorStore.dropTable(any()) }
        assertTrue(identityWrites.isEmpty())
    }

    @Test
    fun `a lost summary table costs only the vectors of the summaries`() = runTest {
        summaryRows[21L] = "canonical summary"
        summaryVectorized += 21L
        vectors.remove(EmbeddingIndexMigration.CHAT_SUMMARY_TABLE)

        assertTrue(settle())

        verify(exactly = 0) { vectorStore.dropTable(any()) }
        assertEquals(listOf("canonical summary"), embeddedDocuments())
        assertEquals(setOf(21L), vectors[EmbeddingIndexMigration.CHAT_SUMMARY_TABLE])
    }

    @Test
    fun `a rebuild embeds the summaries again, and the integrity check removes a vector without a row`() = runTest {
        summaryRows[21L] = "canonical summary"
        summaryVectorized += 21L
        storedIdentity = null
        assertTrue(settle())
        assertEquals(setOf(21L), vectors[EmbeddingIndexMigration.CHAT_SUMMARY_TABLE])

        vectors.getValue(EmbeddingIndexMigration.CHAT_SUMMARY_TABLE) += 20L
        assertTrue(migration.awaitIntegrity())
        assertEquals(setOf(21L), vectors[EmbeddingIndexMigration.CHAT_SUMMARY_TABLE])
    }

    @Test
    fun `a summary that a forget deletes while it is embedded gets no vector`() = runTest {
        summaryRows[21L] = "canonical summary"
        onEmbed = { if (it == "canonical summary") summaryRows.clear() }

        assertTrue(settle())

        assertEquals(emptySet<Long>(), vectors[EmbeddingIndexMigration.CHAT_SUMMARY_TABLE])
    }
}
