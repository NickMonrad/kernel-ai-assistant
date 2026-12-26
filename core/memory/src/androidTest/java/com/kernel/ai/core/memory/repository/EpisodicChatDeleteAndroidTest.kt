package com.kernel.ai.core.memory.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.prefs.ModelPreferences
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.EpisodicMemoryEntity
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import com.kernel.ai.core.memory.vector.SqliteVecStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * #2941: chat deletes, archive clean-up, the guarded episodic insert, the orphan pass and the recall filter, against a
 * real in-memory Room database and a real [SqliteVecStore]. No embedding model is loaded.
 */
@RunWith(AndroidJUnit4::class)
class EpisodicChatDeleteAndroidTest {

    private lateinit var database: KernelDatabase
    private lateinit var store: SqliteVecStore
    private lateinit var memory: MemoryRepositoryImpl
    private lateinit var conversations: ConversationRepository

    private val episodicTable = "episodic_memories_vec"
    private val coreTable = "core_memories_vec"

    @Before
    fun setUp(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, KernelDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = SqliteVecStore(context)
        store.dropTable(episodicTable)
        store.dropTable(coreTable)

        val prefs = ModelPreferences(context)
        prefs.setEmbeddingIndexIdentity(EmbeddingIndexMigration.INDEX_IDENTITY)
        val migration = EmbeddingIndexMigration(
            embeddingEngine = unusedEmbeddingEngine,
            vectorStore = store,
            messageDao = database.messageDao(),
            messageEmbeddingDao = database.messageEmbeddingDao(),
            coreMemoryDao = database.coreMemoryDao(),
            episodicMemoryDao = database.episodicMemoryDao(),
            kiwiMemoryDao = database.kiwiMemoryDao(),
            chatSummaryDao = database.chatSummaryDao(),
            modelPreferences = prefs,
            context = context,
        )
        memory = MemoryRepositoryImpl(
            database.episodicMemoryDao(),
            database.coreMemoryDao(),
            database.kiwiMemoryDao(),
            migration,
            store,
            database,
            database.messageDao(),
            database.messageEmbeddingDao(),
        )
        conversations = ConversationRepository(
            database,
            database.conversationDao(),
            database.messageDao(),
            database.messageEmbeddingDao(),
            database.episodicMemoryDao(),
            store,
        )
    }

    @After
    fun tearDown() {
        store.dropTable(episodicTable)
        store.dropTable(coreTable)
        database.close()
    }

    // ── deleteConversation ─────────────────────────────────────────────────

    @Test
    fun deleteConversation_removesOnlyThatChatsEpisodicRowsVectorsAndMessages() = runBlocking {
        insertChat("A")
        insertChat("B")
        insertChat("C", archivedAt = System.currentTimeMillis())
        insertChat("D", pinned = true)
        val a1 = remember("A", "chat A fact one", 10)
        val a2 = remember("A", "chat A fact two", 11)
        val b1 = remember("B", "chat B fact", 12)
        val c1 = remember("C", "archived chat fact", 13)
        val d1 = remember("D", "pinned chat fact", 14)
        val coreId = memory.addCoreMemory(content = "core fact", embeddingVector = unitVector(40))
        val coreRowId = database.coreMemoryDao().getRowIdById(coreId)!!
        conversations.addMessage("A", "user", "a message in chat A")

        conversations.deleteConversation(database.conversationDao().getById("A")!!)

        // Chat A: episodic rows, messages and the chat itself are gone.
        assertFalse(database.episodicMemoryDao().getAll().any { it.conversationId == "A" })
        assertTrue(database.messageDao().getByConversation("A").isEmpty())
        assertNull(database.conversationDao().getById("A"))
        // Its vectors are gone; every other episodic row keeps its vector.
        val vectorRowIds = store.search(episodicTable, unitVector(10), k = 50).map { it.rowId }.toSet()
        assertFalse(vectorRowIds.contains(a1))
        assertFalse(vectorRowIds.contains(a2))
        assertEquals(setOf(b1, c1, d1), vectorRowIds)
        assertEquals(
            setOf(b1, c1, d1),
            database.episodicMemoryDao().getAll().map { it.rowId }.toSet(),
        )
        // Other chats, the archived chat and the pinned chat stay.
        assertNotNull(database.conversationDao().getById("B"))
        assertNotNull(database.conversationDao().getById("C"))
        assertNotNull(database.conversationDao().getById("D"))
        // Core memories are never touched.
        assertEquals(1, database.coreMemoryDao().getAll().size)
        assertTrue(store.search(coreTable, unitVector(40), k = 5).any { it.rowId == coreRowId })
    }

    @Test
    fun deleteConversation_failedChatDelete_keepsEpisodicRowsAndVectors() = runBlocking {
        insertChat("F")
        val f1 = remember("F", "chat F fact that must survive", 20)
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_chat_delete BEFORE DELETE ON conversations " +
                "BEGIN SELECT RAISE(ABORT, 'forced failure'); END",
        )
        try {
            val result = runCatching { conversations.deleteConversation(database.conversationDao().getById("F")!!) }
            assertTrue("the failed chat delete must surface", result.isFailure)
        } finally {
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_chat_delete")
        }

        assertNotNull(database.conversationDao().getById("F"))
        assertTrue(database.episodicMemoryDao().getAll().any { it.rowId == f1 })
        assertTrue(store.search(episodicTable, unitVector(20), k = 5).any { it.rowId == f1 })
    }

    // ── deleteArchivedOlderThan ────────────────────────────────────────────

    @Test
    fun deleteArchivedOlderThan_removesOnlyArchivedChatsPastCutoff() = runBlocking {
        val cutoff = System.currentTimeMillis() - 86_400_000L
        insertChat("old-archived", archivedAt = cutoff - 1_000L)
        insertChat("recent-archived", archivedAt = cutoff + 1_000L)
        insertChat("restored", archivedAt = cutoff - 1_000L)
        conversations.restoreConversation("restored")
        insertChat("active")
        val oldRow = remember("old-archived", "old archived fact", 30)
        val recentRow = remember("recent-archived", "recent archived fact", 31)
        val restoredRow = remember("restored", "restored fact", 32)
        val activeRow = remember("active", "active fact", 33)

        conversations.deleteArchivedOlderThan(cutoff)

        assertNull(database.conversationDao().getById("old-archived"))
        assertFalse(database.episodicMemoryDao().getAll().any { it.rowId == oldRow })
        assertFalse(store.search(episodicTable, unitVector(30), k = 5).any { it.rowId == oldRow })
        assertNotNull(database.conversationDao().getById("recent-archived"))
        assertNotNull(database.conversationDao().getById("restored"))
        assertNotNull(database.conversationDao().getById("active"))
        assertEquals(
            setOf(recentRow, restoredRow, activeRow),
            database.episodicMemoryDao().getAll().map { it.rowId }.toSet(),
        )
    }

    // ── guarded insert ─────────────────────────────────────────────────────

    @Test
    fun insertIfConversationLive_missingChat_returnsNullAndWritesNothing() = runBlocking {
        val entity = episodic(conversationId = "ghost", content = "written after delete", createdAt = 1_000L)

        val rowId = database.episodicMemoryDao().insertIfConversationLive(entity)

        assertNull(rowId)
        assertEquals(0, database.episodicMemoryDao().count())
    }

    @Test
    fun insertIfConversationLive_liveChat_returnsTheWrittenRowId() = runBlocking {
        insertChat("L")
        val entity = episodic(conversationId = "L", content = "written for a live chat", createdAt = 1_000L)

        val rowId = database.episodicMemoryDao().insertIfConversationLive(entity)

        assertNotNull(rowId)
        assertTrue(rowId!! > 0)
        assertEquals(rowId, database.episodicMemoryDao().getRowIdById(entity.id))
    }

    // ── orphan pass ────────────────────────────────────────────────────────

    @Test
    fun deleteOrphanEpisodicMemories_removesOnlyOrphans() = runBlocking {
        insertChat("live")
        val liveRow = remember("live", "live chat fact", 40)
        // Orphans are seeded with raw SQL: their chat was deleted before chat deletes removed their rows.
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO episodic_memories (id, conversationId, content, createdAt, accessCount, lastAccessedAt, vectorized) " +
                "VALUES ('orphan-1', 'gone-1', 'orphan one', 1, 0, 0, 0), ('orphan-2', 'gone-2', 'orphan two', 2, 0, 0, 0)",
        )
        val orphanRowIds = listOf("orphan-1", "orphan-2").map { database.episodicMemoryDao().getRowIdById(it)!! }
        // Give each orphan a vector, as a crash between chat delete and vector clean-up would leave behind.
        orphanRowIds.forEachIndexed { i, rowId -> store.upsert(episodicTable, rowId, unitVector(41 + i)) }

        conversations.deleteOrphanEpisodicMemories()

        val remaining = database.episodicMemoryDao().getAll()
        assertEquals(listOf(liveRow), remaining.map { it.rowId })
        // The orphans' vectors are gone; the live chat's vector is kept.
        val vectorRowIds = store.search(episodicTable, unitVector(40), k = 50).map { it.rowId }.toSet() +
            store.search(episodicTable, unitVector(41), k = 50).map { it.rowId }.toSet() +
            store.search(episodicTable, unitVector(42), k = 50).map { it.rowId }.toSet()
        orphanRowIds.forEach { assertFalse(vectorRowIds.contains(it)) }
        assertTrue(vectorRowIds.contains(liveRow))
    }

    // ── recall filter ──────────────────────────────────────────────────────

    @Test
    fun getLiveByRowIds_filtersOrphansAndOrdersNewestFirst() = runBlocking {
        insertChat("X")
        val older = database.episodicMemoryDao().insertIfConversationLive(
            episodic("X", "older fact for chat X", createdAt = 1_000L),
        )!!
        val newer = database.episodicMemoryDao().insertIfConversationLive(
            episodic("X", "newer fact for chat X", createdAt = 2_000L),
        )!!
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO episodic_memories (id, conversationId, content, createdAt, accessCount, lastAccessedAt, vectorized) " +
                "VALUES ('orphan-x', 'gone-x', 'orphan fact', 1500, 0, 0, 0)",
        )
        val orphan = database.episodicMemoryDao().getRowIdById("orphan-x")!!

        val result = database.episodicMemoryDao().getLiveByRowIds(listOf(older, newer, orphan))

        assertEquals(listOf(newer, older), result.map { it.rowId })
    }

    // ── helpers ────────────────────────────────────────────────────────────

    private suspend fun insertChat(id: String, archivedAt: Long? = null, pinned: Boolean = false) {
        database.conversationDao().insert(
            ConversationEntity(
                id = id,
                title = id,
                createdAt = 1L,
                updatedAt = 1L,
                archivedAt = archivedAt,
                pinned = pinned,
            ),
        )
    }

    /** Stores an episodic memory with a vector and returns its Room row id. */
    private suspend fun remember(conversationId: String, content: String, vectorIndex: Int): Long {
        val id = memory.addEpisodicMemory(conversationId, content, unitVector(vectorIndex))
        return database.episodicMemoryDao().getRowIdById(id)!!
    }

    private fun episodic(conversationId: String, content: String, createdAt: Long) = EpisodicMemoryEntity(
        id = UUID.randomUUID().toString(),
        conversationId = conversationId,
        content = content,
        createdAt = createdAt,
    )

    /** A 768-dim vector with one non-zero component, so each index gives a distinct direction. */
    private fun unitVector(index: Int): FloatArray =
        FloatArray(EmbeddingIndexMigration.DIMENSIONS).also { it[index] = 1f }

    private val unusedEmbeddingEngine = object : EmbeddingEngine {
        override val dimensions: Int = EmbeddingIndexMigration.DIMENSIONS
        override suspend fun embedQuery(text: String): FloatArray = error("not used in this test")
        override suspend fun embedDocument(text: String): FloatArray = error("not used in this test")
        override fun close() = Unit
    }
}
