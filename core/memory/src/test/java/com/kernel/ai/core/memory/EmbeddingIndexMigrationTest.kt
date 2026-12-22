package com.kernel.ai.core.memory

import android.content.Context
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.prefs.ModelPreferences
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
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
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
    private val modelPreferences: ModelPreferences = mockk()

    private val context: Context = mockk()
    private lateinit var temporaryRoot: File
    private lateinit var externalModelsDirectory: File
    private lateinit var internalFilesDirectory: File
    private lateinit var migration: EmbeddingIndexMigration

    /** The stored identity pref, and every value written to it, in order. */
    private var storedIdentity: String? = null
    private val identityWrites = mutableListOf<String>()

    /** Texts sent to the embedder, and the text whose embed call throws (an interruption). */
    private val embedded = mutableListOf<String>()
    private var failOnText: String? = null

    /** Stand-ins for the tables: the Room rows, and the rowIds whose vectorized flag is set. */
    private var coreRows = listOf(
        CoreMemoryEntity(rowId = 11L, id = "core-1", content = "canonical core", createdAt = 1L, lastAccessedAt = 1L, source = "user"),
    )
    private var episodicRows = listOf(
        EpisodicMemoryEntity(rowId = 12L, id = "episode-1", conversationId = "conversation-1", content = "canonical episode", createdAt = 1L),
    )
    private var kiwiRows = listOf(
        KiwiMemoryEntity(rowId = 13L, id = "kiwi-1", content = "canonical kiwi", createdAt = 1L, lastAccessedAt = 1L, source = "persona"),
    )
    private val coreVectorized = mutableSetOf<Long>()
    private val episodicVectorized = mutableSetOf<Long>()
    private val kiwiVectorized = mutableSetOf<Long>()

    /** Message ids that have a message_embeddings row, as the real table would hold them. */
    private val indexedMessageIds = mutableSetOf<String>()
    private var nextMessageRowId = 0L

    /** The vec tables that exist, as the native store would hold them. */
    private val tables = mutableSetOf(
        EmbeddingIndexMigration.MESSAGE_TABLE,
        EmbeddingIndexMigration.CORE_TABLE,
        EmbeddingIndexMigration.EPISODIC_TABLE,
        EmbeddingIndexMigration.KIWI_TABLE,
    )

    private val probeText = "semantic index migration probe"
    private val messages = listOf(
        MessageEntity("message-1", "conversation-1", "user", "canonical message", null, 1L),
        MessageEntity("message-blank", "conversation-1", "user", "   ", null, 2L),
        MessageEntity("message-2", "conversation-1", "user", "second message", null, 3L),
    )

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
            modelPreferences = modelPreferences,
            context = context,
        )

        coEvery { modelPreferences.getEmbeddingIndexIdentity() } answers { storedIdentity }
        coEvery { modelPreferences.setEmbeddingIndexIdentity(any()) } answers {
            storedIdentity = firstArg()
            identityWrites += firstArg<String>()
        }

        coEvery { embeddingEngine.embedDocument(any()) } answers {
            val text = firstArg<String>()
            if (text == failOnText) throw IllegalStateException("interrupted while embedding")
            embedded += text
            FloatArray(EmbeddingIndexMigration.DIMENSIONS) { 0.25f }
        }

        // Healthy defaults: every index table exists and every Room row is vectorized.
        storedIdentity = EmbeddingIndexMigration.INDEX_IDENTITY
        coreVectorized += coreRows.map { it.rowId }
        episodicVectorized += episodicRows.map { it.rowId }
        kiwiVectorized += kiwiRows.map { it.rowId }
        every { vectorStore.hasTable(any()) } answers { firstArg<String>() in tables }
        every { vectorStore.dropTable(any()) } answers { tables.remove(firstArg<String>()); Unit }
        every { vectorStore.createTable(any(), any()) } answers { tables.add(firstArg<String>()); Unit }
        every { vectorStore.upsert(any(), any(), any()) } just Runs

        coEvery { messageDao.getAllForEmbedding() } returns messages
        coEvery { messageEmbeddingDao.hasAny() } answers { indexedMessageIds.isNotEmpty() }
        coEvery { messageEmbeddingDao.deleteAll() } answers { indexedMessageIds.clear() }
        coEvery { messageEmbeddingDao.getRowIdForMessage(any()) } answers {
            if (firstArg<String>() in indexedMessageIds) 1L else null
        }
        coEvery { messageEmbeddingDao.insert(any()) } answers {
            indexedMessageIds += firstArg<MessageEmbeddingEntity>().messageId
            ++nextMessageRowId
        }

        coEvery { coreMemoryDao.getAll() } answers { coreRows }
        coEvery { coreMemoryDao.getUnvectorized() } answers { coreRows.filter { it.rowId !in coreVectorized } }
        coEvery { coreMemoryDao.hasVectorized() } answers { coreVectorized.isNotEmpty() }
        coEvery { coreMemoryDao.markVectorized(any()) } answers { coreVectorized += firstArg<Long>() }
        coEvery { coreMemoryDao.markAllUnvectorized() } answers { coreVectorized.clear() }

        coEvery { episodicMemoryDao.getAll() } answers { episodicRows }
        coEvery { episodicMemoryDao.getUnvectorized() } answers { episodicRows.filter { it.rowId !in episodicVectorized } }
        coEvery { episodicMemoryDao.hasVectorized() } answers { episodicVectorized.isNotEmpty() }
        coEvery { episodicMemoryDao.markVectorized(any()) } answers { episodicVectorized += firstArg<Long>() }
        coEvery { episodicMemoryDao.markAllUnvectorized() } answers { episodicVectorized.clear() }

        coEvery { kiwiMemoryDao.getAll() } answers { kiwiRows }
        coEvery { kiwiMemoryDao.getUnvectorized() } answers { kiwiRows.filter { it.rowId !in kiwiVectorized } }
        coEvery { kiwiMemoryDao.hasVectorized() } answers { kiwiVectorized.isNotEmpty() }
        coEvery { kiwiMemoryDao.markVectorized(any()) } answers { kiwiVectorized += firstArg<Long>() }
        coEvery { kiwiMemoryDao.markAllUnvectorized() } answers { kiwiVectorized.clear() }
    }

    @AfterEach
    fun tearDown() {
        temporaryRoot.deleteRecursively()
    }

    /** Runs [EmbeddingIndexMigration.ensureCurrent], then settles any repair it started. */
    private suspend fun settle(): Boolean {
        migration.ensureCurrent()
        return migration.awaitRepair()
    }

    private fun embeddedDocuments() = embedded.filter { it != probeText }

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
        coEvery { modelPreferences.setEmbeddingIndexIdentity(any()) } answers {
            storedIdentity = firstArg()
            identityWrites += firstArg<String>()
            if (firstArg<String>() == EmbeddingIndexMigration.INDEX_IDENTITY) {
                assertFalse(legacyAssets.any { it.exists() })
            }
        }

        assertTrue(settle())

        assertFalse(legacyAssets.any { it.exists() })
        assertEquals(EmbeddingIndexMigration.INDEX_IDENTITY, storedIdentity)
    }

    @Test
    fun `fresh install rebuilds all indexes and records the identity only at the end`() = runTest {
        storedIdentity = null

        assertTrue(settle())

        verify(exactly = 4) { vectorStore.dropTable(any()) }
        verify(exactly = 4) { vectorStore.createTable(any(), EmbeddingIndexMigration.DIMENSIONS) }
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
        assertTrue(migration.awaitRepair())

        coVerify(exactly = 0) { embeddingEngine.embedDocument(any()) }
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

        assertTrue(settle())

        verify(exactly = 0) { vectorStore.dropTable(any()) }
        verify(exactly = 0) { vectorStore.createTable(any(), any()) }
        coVerify(exactly = 0) { messageEmbeddingDao.deleteAll() }
        coVerify(exactly = 0) { messageDao.getAllForEmbedding() }
        coVerify(exactly = 0) { coreMemoryDao.getAll() }
        assertEquals(listOf("core 42"), embeddedDocuments())
        verify(exactly = 1) { vectorStore.upsert(EmbeddingIndexMigration.CORE_TABLE, 42L, any()) }
        assertTrue(identityWrites.isEmpty())
    }

    @Test
    fun `a vec table lost while rows still claim vectors is rebuilt`() = runTest {
        tables.remove(EmbeddingIndexMigration.CORE_TABLE)

        assertFalse(migration.ensureCurrent())
        assertTrue(migration.awaitRepair())

        verify(exactly = 4) { vectorStore.dropTable(any()) }
        assertEquals(EmbeddingIndexMigration.INDEX_IDENTITY, storedIdentity)
    }

    @Test
    fun `a vec table whose check fails is treated as damaged and rebuilt`() = runTest {
        // The store cannot answer until the rebuild has dropped it, as a damaged database would behave.
        var damaged = true
        every { vectorStore.hasTable(any()) } answers {
            if (damaged) throw IllegalStateException("sqlite error")
            firstArg<String>() in tables
        }
        every { vectorStore.dropTable(any()) } answers {
            damaged = false
            tables.remove(firstArg<String>())
            Unit
        }

        assertFalse(migration.ensureCurrent())
        assertTrue(migration.awaitRepair())

        verify(exactly = 4) { vectorStore.dropTable(any()) }
        assertEquals(EmbeddingIndexMigration.INDEX_IDENTITY, storedIdentity)
    }

    @Test
    fun `a missing vec table with no claimed vectors is created without re-embedding`() = runTest {
        tables.remove(EmbeddingIndexMigration.CORE_TABLE)
        coreVectorized.clear()

        assertTrue(settle())

        verify(exactly = 0) { vectorStore.dropTable(any()) }
        verify(exactly = 1) { vectorStore.createTable(EmbeddingIndexMigration.CORE_TABLE, EmbeddingIndexMigration.DIMENSIONS) }
        assertTrue(EmbeddingIndexMigration.CORE_TABLE in tables)
        assertEquals(listOf("canonical core"), embeddedDocuments())
    }

    @Test
    fun `an embedding model that is not loaded keeps search usable and destroys nothing`() = runTest {
        kiwiVectorized.clear()
        coEvery { embeddingEngine.embedDocument(probeText) } returns FloatArray(0)

        assertTrue(migration.ensureCurrent())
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
        assertFalse(migration.awaitRepair())

        verify(exactly = 0) { vectorStore.dropTable(any()) }
        coVerify(exactly = 0) { messageEmbeddingDao.deleteAll() }
        assertTrue(identityWrites.isEmpty())
    }

    @Test
    fun `an interrupted rebuild resumes without embedding finished messages again`() = runTest {
        // Regression for #2940: an interrupted rebuild used to start again from the first message.
        storedIdentity = null
        failOnText = "second message"

        assertFalse(settle())
        assertEquals(EmbeddingIndexMigration.REBUILDING_IDENTITY, storedIdentity)
        assertEquals(listOf("canonical message"), embeddedDocuments())

        failOnText = null
        assertTrue(settle())

        assertEquals(
            listOf("canonical message", "second message", "canonical core", "canonical episode", "canonical kiwi"),
            embeddedDocuments(),
        )
        verify(exactly = 4) { vectorStore.dropTable(any()) }
        assertEquals(EmbeddingIndexMigration.INDEX_IDENTITY, storedIdentity)
    }

    @Test
    fun `an interruption before the rebuild marker restarts only the cheap reset`() = runTest {
        // Clearing happens before the marker, so a kill there leaves no marker and the next run starts fresh.
        storedIdentity = null
        coEvery { messageEmbeddingDao.deleteAll() } throws IllegalStateException("killed")

        assertFalse(settle())
        assertEquals(EmbeddingIndexMigration.NO_INDEX_IDENTITY, storedIdentity)
        assertEquals(emptyList<String>(), embeddedDocuments())

        coEvery { messageEmbeddingDao.deleteAll() } answers { indexedMessageIds.clear() }
        assertTrue(settle())
        assertEquals(EmbeddingIndexMigration.INDEX_IDENTITY, storedIdentity)
    }

    @Test
    fun `a failed repair leaves the row unvectorized so the next attempt finds it`() = runTest {
        kiwiVectorized.clear()
        failOnText = "canonical kiwi"

        assertTrue(migration.ensureCurrent())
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

        every { vectorStore.createTable(any(), any()) } answers { tables.add(firstArg<String>()); Unit }
        assertTrue(settle())
        assertEquals(EmbeddingIndexMigration.INDEX_IDENTITY, storedIdentity)
    }
}
