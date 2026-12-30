package com.kernel.ai.core.memory.repository

import android.content.Context
import androidx.room.Room
import androidx.room.useWriterConnection
import androidx.room.withTransaction
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.MemorySourceEntity
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import com.kernel.ai.core.memory.vector.VectorSearchResult
import com.kernel.ai.core.memory.vector.VectorStore
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #1828: old and surplus episodic memories are archived, not deleted. The DAO queries run on a real in-memory Room database.
 * Only the vector store is a fake: a map, whose search returns every row it may return.
 */
class EpisodicArchiveTest {
    private val vectors = FakeVectorStore()
    private val now = System.currentTimeMillis()
    private lateinit var db: KernelDatabase
    private lateinit var memory: MemoryRepositoryImpl
    private lateinit var conversations: ConversationRepository
    private val dao get() = db.episodicMemoryDao()

    @BeforeEach
    fun setUp(): Unit = runBlocking {
        val context = mockk<Context>(relaxed = true)
        db = Room.inMemoryDatabaseBuilder(context, KernelDatabase::class.java)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
        // withTransaction needs Android's SQLite. The transaction itself is covered on a phone by the androidTest.
        mockkStatic("androidx.room.RoomDatabaseKt")
        val block = slot<suspend () -> Any?>()
        coEvery { any<KernelDatabase>().withTransaction(capture(block)) } coAnswers { block.captured.invoke() }
        val index = mockk<EmbeddingIndexMigration> { coEvery { ensureCurrent() } returns true }
        memory = MemoryRepositoryImpl(
            dao, db.coreMemoryDao(), db.kiwiMemoryDao(), index, vectors, db, db.messageDao(), db.messageEmbeddingDao(),
        )
        conversations = ConversationRepository(db, db.conversationDao(), db.messageDao(), db.messageEmbeddingDao(), dao, vectors)
        chat("chat")
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic("androidx.room.RoomDatabaseKt")
        db.close()
    }

    @Test
    fun `a memory saved and last used more than 30 days ago is archived and keeps everything`() = runBlocking {
        val old = store("old", savedDaysAgo = 31)
        val before = dao.getAll().single()

        memory.prune()

        assertEquals(before.copy(status = MemoryStatus.ARCHIVED), dao.getAll().single())
        assertEquals(setOf(old), vectors.rowIds(EPISODIC))
        assertEquals(1, db.memorySourceDao().getForEpisodicMemory("old").size)
    }

    @Test
    fun `a memory saved or used within 30 days stays active`() = runBlocking {
        store("new", savedDaysAgo = 29)
        store("used", savedDaysAgo = 90, usedDaysAgo = 29)
        store("unused", savedDaysAgo = 90, usedDaysAgo = 31)

        memory.prune()

        assertEquals(listOf("unused"), archived())
    }

    @Test
    fun `beyond 500 the ones used longest ago are archived, and the memory just saved is not`() = runBlocking {
        // 500 have been recalled. The oldest two and the one saved last have not, so their lastAccessedAt is 0.
        store("oldest", savedDaysAgo = 20)
        store("older", savedDaysAgo = 19)
        repeat(500) { store("used-$it", savedDaysAgo = 25, usedDaysAgo = 1) }

        val saved = memory.addEpisodicMemory("chat", "The user keeps bees in the garden.", floatArrayOf(1f))

        assertEquals(setOf("oldest", "older", "used-0"), archived().toSet())
        assertEquals(503, dao.count())
        assertEquals(MemoryStatus.ACTIVE, dao.getAll().single { it.id == saved }.status)
    }

    @Test
    fun `archived memories do not count towards the 500`() = runBlocking {
        repeat(20) { store("old-$it", savedDaysAgo = 40) }
        repeat(500) { store("new-$it", savedDaysAgo = 2) }

        repeat(2) { memory.prune() }

        assertEquals(20, archived().size)
        assertTrue(archived().all { it.startsWith("old-") })
    }

    @Test
    fun `a replaced memory keeps its own status`() = runBlocking {
        store("replaced", savedDaysAgo = 40, status = MemoryStatus.SUPERSEDED)

        memory.prune()

        assertEquals(MemoryStatus.SUPERSEDED, dao.getAll().single().status)
    }

    @Test
    fun `an archived memory is not recalled, not even when it is the only one, and is not marked as used`() = runBlocking {
        val old = store("old", savedDaysAgo = 31)
        memory.prune()
        val archivedRow = dao.getAll().single()
        assertEquals(emptyList<String>(), recalled())
        store("new", savedDaysAgo = 1)

        assertEquals(listOf("new"), recalled())

        // Read back by row id, as when it was archived while the search ran, and as another memory of a chat that was found.
        assertEquals(emptyList<Any>(), dao.getLiveByRowIds(listOf(old)))
        assertEquals(listOf("new"), dao.getByConversationIds(listOf("chat")).map { it.id })
        assertEquals(archivedRow, dao.getAll().single { it.id == "old" })
    }

    @Test
    fun `an archived memory is listed for the Memory screen and for a forget, and its text can be saved again`() = runBlocking {
        store("old", savedDaysAgo = 31)
        memory.prune()

        assertEquals(listOf(MemoryStatus.ARCHIVED), memory.observeEpisodicMemories().first().map { it.status })
        assertEquals(listOf("old"), memory.memoriesToForget(emptyList(), listOf("old")).map { it.id })
        assertFalse(memory.hasEpisodicMemory("chat", textOf("old")))
        store("again", savedDaysAgo = 0)
        assertTrue(memory.hasEpisodicMemory("chat", textOf("again")))
    }

    @Test
    fun `a memory archived while a search was returning it is active again, and a replaced one stays replaced`() = runBlocking {
        store("old", savedDaysAgo = 31)
        store("replaced", savedDaysAgo = 31, status = MemoryStatus.SUPERSEDED)
        memory.prune()

        listOf("old", "replaced").forEach { dao.updateLastAccessedAt(it, now) }
        memory.prune()

        assertEquals(
            mapOf("old" to MemoryStatus.ACTIVE, "replaced" to MemoryStatus.SUPERSEDED),
            dao.getAll().associate { it.id to it.status },
        )
    }

    @Test
    fun `forgetting an archived memory removes its row, its sources and its vector`() = runBlocking {
        store("old", savedDaysAgo = 31)
        val other = store("other", savedDaysAgo = 31)
        memory.prune()

        memory.forgetMemoriesAndMessages(emptyList(), listOf("old"), emptyList())

        assertEquals(listOf("other"), dao.getAll().map { it.id })
        assertEquals(emptyList<Any>(), db.memorySourceDao().getForEpisodicMemory("old"))
        assertEquals(1, db.memorySourceDao().getForEpisodicMemory("other").size)
        assertEquals(setOf(other), vectors.rowIds(EPISODIC))
    }

    @Test
    fun `forgetting a memory also removes the archived memory it replaced`() = runBlocking {
        store("old", savedDaysAgo = 31, supersededBy = "new")
        store("new", savedDaysAgo = 1)
        memory.prune()
        assertEquals(listOf("old"), archived())

        memory.forgetMemoriesAndMessages(emptyList(), listOf("new"), emptyList())

        assertEquals(emptyList<Any>(), dao.getAll())
        assertEquals(emptySet<Long>(), vectors.rowIds(EPISODIC))
    }

    @Test
    fun `deleting a chat removes its archived memories with their sources and vectors, and no other chat's`() = runBlocking {
        chat("other")
        store("old", savedDaysAgo = 31)
        val kept = store("kept", savedDaysAgo = 31, chat = "other")
        memory.prune()

        conversations.deleteConversation(db.conversationDao().getById("chat")!!)

        assertEquals(listOf("kept"), archived())
        assertEquals(1, dao.count())
        assertEquals(emptyList<Any>(), db.memorySourceDao().getForEpisodicMemory("old"))
        assertEquals(setOf(kept), vectors.rowIds(EPISODIC))
    }

    @Test
    fun `the clean-up of archived chats removes their archived memories`() = runBlocking {
        chat("shelved", archivedAt = 1L)
        store("old", savedDaysAgo = 31, chat = "shelved")
        memory.prune()

        conversations.deleteArchivedOlderThan(now)

        assertEquals(0, dao.count())
        assertEquals(emptySet<Long>(), vectors.rowIds(EPISODIC))
    }

    @Test
    fun `an archived memory whose chat is gone is still removed`() = runBlocking {
        store("orphan", savedDaysAgo = 31, chat = "gone")

        memory.prune()

        assertEquals(0, dao.count())
        assertEquals(emptySet<Long>(), vectors.rowIds(EPISODIC))
    }

    private suspend fun archived(): List<String> = dao.getAll().filter { it.status == MemoryStatus.ARCHIVED }.map { it.id }

    private suspend fun recalled(): List<String> =
        memory.searchMemories(floatArrayOf(1f), coreTopK = 0, episodicTopK = 600, identityTopK = 0, kiwiTopK = 0).map { it.id }

    private suspend fun chat(id: String, archivedAt: Long? = null) =
        db.conversationDao().insert(ConversationEntity(id = id, title = id, createdAt = 1L, updatedAt = 1L, archivedAt = archivedAt))

    private fun textOf(id: String) = "The user once said the thing called $id."

    /** Stores a memory with a source and a vector, as if it was saved that long ago. Returns its row id. */
    private suspend fun store(
        id: String,
        savedDaysAgo: Int,
        usedDaysAgo: Int? = null,
        chat: String = "chat",
        status: String = MemoryStatus.ACTIVE,
        supersededBy: String? = null,
    ): Long {
        val savedAt = daysAgo(savedDaysAgo)
        // Raw SQL, because the app has no way to save a memory in the past.
        db.useWriterConnection { connection ->
            connection.usePrepared(
                "INSERT INTO episodic_memories (id, conversationId, content, createdAt, accessCount, lastAccessedAt, vectorized, " +
                    "status, superseded_by) VALUES (?, ?, ?, ?, 0, ?, 1, ?, ?)",
            ) { row ->
                listOf(id, chat, textOf(id)).forEachIndexed { i, text -> row.bindText(i + 1, text) }
                row.bindLong(4, savedAt)
                row.bindLong(5, usedDaysAgo?.let(::daysAgo) ?: 0L)
                row.bindText(6, status)
                if (supersededBy != null) row.bindText(7, supersededBy)
                row.step()
            }
        }
        db.memorySourceDao().insertAll(
            listOf(MemorySourceEntity(episodicMemoryId = id, messageId = "message-$id", conversationId = chat, saidAt = savedAt)),
        )
        return dao.getRowIdById(id)!!.also { vectors.upsert(EPISODIC, it, floatArrayOf(1f)) }
    }

    private fun daysAgo(days: Int) = now - days * 24L * 60 * 60 * 1000

    private class FakeVectorStore : VectorStore {
        private val tables = mutableMapOf<String, MutableSet<Long>>()
        private fun table(name: String) = tables.getOrPut(name) { mutableSetOf() }
        override fun createTable(tableName: String, dimensions: Int) { table(tableName) }
        override fun upsert(tableName: String, rowId: Long, embedding: FloatArray) { table(tableName) += rowId }
        override fun delete(tableName: String, rowId: Long) { table(tableName) -= rowId }
        override fun search(tableName: String, query: FloatArray, k: Int) = searchInRowIds(tableName, query, k, table(tableName).toList())
        override fun searchInRowIds(tableName: String, query: FloatArray, k: Int, rowIds: List<Long>) =
            table(tableName).filter { it in rowIds }.take(k).map { VectorSearchResult(rowId = it, distance = 0.1f) }
        override fun dropTable(tableName: String) { tables.remove(tableName) }
        override fun hasTable(tableName: String) = tableName in tables
        override fun rowIds(tableName: String): Set<Long> = table(tableName).toSet()
    }

    private companion object {
        const val EPISODIC = EmbeddingIndexMigration.EPISODIC_TABLE
    }
}
