package com.kernel.ai.core.memory.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.prefs.ModelPreferences
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import com.kernel.ai.core.memory.vector.SqliteVecStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #1828: old and surplus episodic memories are archived, stay out of recall, and still go with a forget or their chat.
 * Real in-memory Room and a real [SqliteVecStore]. Ages are written into the rows, so nothing waits. No model is loaded.
 */
@RunWith(AndroidJUnit4::class)
class EpisodicArchiveAndroidTest {
    private lateinit var database: KernelDatabase
    private lateinit var store: SqliteVecStore
    private lateinit var memory: MemoryRepositoryImpl
    private lateinit var conversations: ConversationRepository
    private val dao get() = database.episodicMemoryDao()

    @Before
    fun setUp(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, KernelDatabase::class.java).allowMainThreadQueries().build()
        store = SqliteVecStore(context)
        TABLES.forEach { store.dropTable(it) }
        TABLES.forEach { store.createTable(it, DIM) }
        memory = MemoryRepositoryImpl(
            dao, database.coreMemoryDao(), database.kiwiMemoryDao(), newIndex(), store, database, database.messageDao(), database.messageEmbeddingDao(),
        )
        conversations = ConversationRepository(
            database, database.conversationDao(), database.messageDao(), database.messageEmbeddingDao(), dao, store,
        )
        listOf("chat", "other").forEach {
            database.conversationDao().insert(ConversationEntity(id = it, title = it, createdAt = 1L, updatedAt = 1L))
        }
    }

    @After
    fun tearDown() {
        TABLES.forEach { store.dropTable(it) }
        database.close()
    }

    @Test
    fun savingAMemoryArchivesTheOldOnesAndKeepsTheirSourcesAndVectors() = runBlocking {
        val old = summary("chat", "The user keeps bees in the garden.", axis = 1)
        val used = summary("chat", "The user plays the cello on Sundays.", axis = 2)
        age(old, savedDaysAgo = 31)
        age(used, savedDaysAgo = 31, usedDaysAgo = 1)

        memory.addEpisodicMemory("other", "The user is painting the shed blue.", vector(3))

        assertEquals(listOf(old), archived())
        assertEquals(3, dao.count())
        assertEquals(1, database.memorySourceDao().getForEpisodicMemory(old).size)
        assertTrue(rowId(old) in store.rowIds(EPISODIC))
    }

    @Test
    fun anArchivedMemoryIsNotFoundEvenWhenItIsTheClosest() = runBlocking {
        val old = summary("chat", "The user keeps bees in the garden.", axis = 1)
        age(old, savedDaysAgo = 31)
        assertEquals(listOf(old), search(1))
        // The search counted as a use, so the memory is made old again.
        age(old, savedDaysAgo = 31)
        memory.prune()

        // No active memory at all, then exactly one.
        assertEquals(emptyList<String>(), search(1))
        val near = memory.addEpisodicMemory("chat", "The user has two green hives.", vector(1).also { it[2] = 0.3f })
        assertEquals(listOf(near), search(1))
        assertEquals(listOf(old), archived())
    }

    @Test
    fun beyondTheLimitOnlyTheMemoriesUsedLongestAgoAreArchived() = runBlocking {
        val ids = (0 until 505).map { i ->
            memory.addEpisodicMemory("chat", "The user told story number $i.", vector(i)).also { age(it, savedDaysAgo = 20, usedDaysAgo = if (i < 6) 10 else 1) }
        }

        val saved = memory.addEpisodicMemory("chat", "The user told one more story.", vector(600))

        assertEquals(ids.take(6).toSet(), archived().toSet())
        assertEquals(506, dao.count())
        assertTrue(saved !in archived())
    }

    @Test
    fun forgettingAnArchivedMemoryRemovesItsRowSourcesAndVector() = runBlocking {
        val old = summary("chat", "The user keeps bees in the garden.", axis = 1)
        val kept = summary("other", "The user plays the cello on Sundays.", axis = 2)
        listOf(old, kept).forEach { age(it, savedDaysAgo = 31) }
        memory.prune()
        val vector = rowId(old)

        memory.forgetMemoriesAndMessages(emptyList(), listOf(old), emptyList())

        assertEquals(listOf(kept), archived())
        assertEquals(1, dao.count())
        assertEquals(emptyList<Any>(), database.memorySourceDao().getForEpisodicMemory(old))
        assertTrue(vector !in store.rowIds(EPISODIC))
        assertEquals(1, store.rowIds(EPISODIC).size)
    }

    @Test
    fun deletingAChatRemovesItsArchivedMemoriesSourcesAndVectors() = runBlocking {
        val old = summary("chat", "The user keeps bees in the garden.", axis = 1)
        val kept = summary("other", "The user plays the cello on Sundays.", axis = 2)
        listOf(old, kept).forEach { age(it, savedDaysAgo = 31) }
        memory.prune()

        conversations.deleteConversation(database.conversationDao().getById("chat")!!)

        assertEquals(listOf(kept), archived())
        assertEquals(1, dao.count())
        assertEquals(emptyList<Any>(), database.memorySourceDao().getForEpisodicMemory(old))
        assertEquals(setOf(rowId(kept)), store.rowIds(EPISODIC))
    }

    @Test
    fun theVectorCheckLeavesAnArchivedMemoryAsItIs() = runBlocking {
        val old = summary("chat", "The user keeps bees in the garden.", axis = 1)
        age(old, savedDaysAgo = 31)
        memory.prune()

        // A new one, as after an app restart: the check runs once per process.
        assertTrue(newIndex().awaitIntegrity())

        assertEquals(listOf(old), archived())
        assertEquals(setOf(rowId(old)), store.rowIds(EPISODIC))
        assertEquals(emptyList<Long>(), dao.getUnvectorizedRowIds())
    }

    private suspend fun newIndex(): EmbeddingIndexMigration {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ModelPreferences(context)
        prefs.setEmbeddingIndexIdentity(EmbeddingIndexMigration.INDEX_IDENTITY)
        val noEngine = object : EmbeddingEngine {
            override val dimensions = DIM
            override suspend fun embedQuery(text: String) = FloatArray(0)
            override suspend fun embedDocument(text: String) = FloatArray(0)
            override fun close() = Unit
        }
        return EmbeddingIndexMigration(
            embeddingEngine = noEngine,
            vectorStore = store,
            messageDao = database.messageDao(),
            messageEmbeddingDao = database.messageEmbeddingDao(),
            coreMemoryDao = database.coreMemoryDao(),
            episodicMemoryDao = dao,
            kiwiMemoryDao = database.kiwiMemoryDao(),
            chatSummaryDao = database.chatSummaryDao(),
            modelPreferences = prefs,
            context = context,
        )
    }

    /** A summary saved the way a chat summary is, linked to one user message. Returns its id. */
    private suspend fun summary(chat: String, text: String, axis: Int): String {
        val said = conversations.addMessage(chat, "user", text)
        val before = dao.getAll().map { it.id }.toSet()
        assertTrue(memory.storeDistillation(chat, listOf(said), memory.forgetEpoch(), listOf(text to vector(axis)), 42L))
        return dao.getAll().single { it.id !in before }.id
    }

    private fun age(id: String, savedDaysAgo: Int, usedDaysAgo: Int? = null) = database.openHelper.writableDatabase.execSQL(
        "UPDATE episodic_memories SET createdAt = ?, lastAccessedAt = ? WHERE id = ?",
        arrayOf<Any?>(daysAgo(savedDaysAgo), usedDaysAgo?.let(::daysAgo) ?: 0L, id),
    )

    private fun daysAgo(days: Int) = System.currentTimeMillis() - days * 24L * 60 * 60 * 1000

    private suspend fun archived() = dao.getAll().filter { it.status == MemoryStatus.ARCHIVED }.map { it.id }

    private suspend fun rowId(id: String) = dao.getRowIdById(id)!!

    private suspend fun search(axis: Int) =
        memory.searchMemories(vector(axis), coreTopK = 0, episodicTopK = 3, identityTopK = 0, kiwiTopK = 0).map { it.id }

    private fun vector(axis: Int) = FloatArray(DIM).also { it[axis] = 1f }

    private companion object {
        const val DIM = EmbeddingIndexMigration.DIMENSIONS
        const val EPISODIC = EmbeddingIndexMigration.EPISODIC_TABLE
        val TABLES = listOf(
            EmbeddingIndexMigration.MESSAGE_TABLE, EmbeddingIndexMigration.CORE_TABLE, EPISODIC, EmbeddingIndexMigration.KIWI_TABLE,
        )
    }
}
