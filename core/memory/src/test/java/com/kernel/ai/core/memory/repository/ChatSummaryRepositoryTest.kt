package com.kernel.ai.core.memory.repository

import android.content.Context
import androidx.room.Room
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.room.withTransaction
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.inference.PersonaMode
import com.kernel.ai.core.inference.prefs.ModelPreferences
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.entity.ChatSummaryEntity
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.rag.RagRepository
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import com.kernel.ai.core.memory.vector.VectorSearchResult
import com.kernel.ai.core.memory.vector.VectorStore
import com.kernel.ai.core.memory.vector.dropStraySummaryVectors
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentHashMap

/**
 * #2881: the stored summary of a chat. The queries and the recall run on a real in-memory Room database. The vector store is
 * an exact cosine search and the embedder gives a text the angle in [angles]. Rollbacks are in ChatSummaryAndroidTest.
 */
class ChatSummaryRepositoryTest {
    private val vectors = FakeVectors()
    private lateinit var db: KernelDatabase
    private lateinit var index: EmbeddingIndexMigration
    private lateinit var memory: MemoryRepositoryImpl
    private lateinit var conversations: ConversationRepository
    private lateinit var rag: RagRepository
    private lateinit var summaries: ChatSummaryRepository

    /** Cosine of the angle between a text and the query. Every other text is close to the query. */
    private val angles = mutableMapOf<String, Float>()

    @BeforeEach
    fun setUp(): Unit = runBlocking {
        ForgetUndo.elapsedMs = { 1_000L }
        ForgetUndo.clear()
        val context = mockk<Context>(relaxed = true)
        db = Room.inMemoryDatabaseBuilder(context, KernelDatabase::class.java)
            .setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
        // withTransaction needs Android's SQLite.
        mockkStatic("androidx.room.RoomDatabaseKt")
        val block = slot<suspend () -> Any?>()
        coEvery { any<KernelDatabase>().withTransaction(capture(block)) } coAnswers { block.captured.invoke() }
        val prefs = mockk<ModelPreferences> { coEvery { getEmbeddingIndexIdentity() } returns EmbeddingIndexMigration.INDEX_IDENTITY }
        val engine = mockk<EmbeddingEngine> {
            coEvery { embedDocument(any()) } answers { vector(angles[firstArg()] ?: 0.9f) }
            coEvery { embedQuery(any()) } returns vector(1f)
        }
        index = EmbeddingIndexMigration(
            embeddingEngine = engine, messageDao = db.messageDao(), messageEmbeddingDao = db.messageEmbeddingDao(),
            coreMemoryDao = db.coreMemoryDao(), episodicMemoryDao = db.episodicMemoryDao(), kiwiMemoryDao = db.kiwiMemoryDao(),
            chatSummaryDao = db.chatSummaryDao(), vectorStore = vectors, modelPreferences = prefs, context = context,
        ).also { it.elapsedMs = { 1_000_000L } }
        memory = MemoryRepositoryImpl(
            db.episodicMemoryDao(), db.coreMemoryDao(), db.kiwiMemoryDao(), index, vectors, db, db.messageDao(), db.messageEmbeddingDao(),
        )
        conversations = ConversationRepository(
            db, db.conversationDao(), db.messageDao(), db.messageEmbeddingDao(), db.episodicMemoryDao(), vectors,
        )
        rag = RagRepository(
            engine, vectors, db.messageDao(), db.messageEmbeddingDao(), memory, db.episodicMemoryDao(), index,
            mockk<JandalPersona> { every { currentPersonaMode } returns PersonaMode.HALF }, db.chatSummaryDao(),
        )
        summaries = ChatSummaryRepository(db, memory, index, vectors)
        assertTrue(index.awaitRepair(), "makes the vector tables")
        chat("a")
        chat("b")
    }

    @AfterEach
    fun tearDown() = runBlocking {
        index.joinBackground()
        ForgetUndo.clear()
        unmockkStatic("androidx.room.RoomDatabaseKt")
        db.close()
    }

    // ── The record and its sources ────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a summary records its messages, its generation and its version`() = runBlocking {
        val first = summarise("a", through = "a4", text = " Talked about the shed. ")!!

        assertEquals(first.copy(vectorized = true), summaries.current("a"))
        assertEquals(
            ChatSummaryEntity(
                rowId = first.rowId, conversationId = "a", firstMessageId = "a1", lastMessageId = "a4", generation = 1, schemaVersion = 7,
                text = "Talked about the shed.", createdAt = first.createdAt,
            ),
            first,
        )
        assertTrue(first.createdAt > 0)
        assertEquals(setOf("a1", "a2", "a3", "a4"), db.chatSummaryDao().coveredMessageIds(first))
    }

    @Test
    fun `the next generation reads only the new messages, covers all, and replaces the one before with its vector`() = runBlocking {
        val first = summarise("a", through = "a2")!!
        val source = summaries.readSource("a", "a4")!!
        assertEquals(first.copy(vectorized = true), source.previous)
        assertEquals(listOf("a3", "a4"), source.messages.map { it.id })

        val second = summaries.store(source, "All four.", 8)!!
        index.joinBackground()

        assertEquals(listOf("a1", "a4", 2, 8), listOf(second.firstMessageId, second.lastMessageId, second.generation, second.schemaVersion))
        assertTrue(second.rowId > first.rowId)
        assertEquals(listOf(second.rowId), db.chatSummaryDao().getAllRowIds())
        assertEquals(setOf(second.rowId), vectors.rowIds(TABLE))
    }

    @Test
    fun `there is nothing to read when nothing is new, unknown or usable`() = runBlocking {
        summarise("a", through = "a4")
        assertNull(summaries.readSource("a", "a4"))
        assertNull(summaries.readSource("a", "a2"))
        assertNull(summaries.readSource("a", "b1"))
        assertNull(summaries.readSource("no chat", "a1"))
        conversations.markForgetCommand(listOf("b1", "b2"))
        assertNull(summaries.readSource("b", "b2"))
    }

    @Test
    fun `a forgotten exchange is never read, its unmarked reply too`() = runBlocking {
        conversations.markForgetCommand(listOf("a1"))
        assertEquals(listOf("a3", "a4"), summaries.readSource("a", "a4")!!.messages.map { it.id })
    }

    @Test
    fun `the messages and every other table stay as they were`() = runBlocking {
        val before = tables() - "chat_summaries"
        summarise("a", through = "a2")
        summarise("a", through = "a4")
        assertEquals(before, tables() - "chat_summaries")
    }

    @Test
    fun `a blank text is not saved`() = runBlocking {
        assertNull(summaries.store(summaries.readSource("a", "a4")!!, " \n", 1))
        assertNull(summaries.current("a"))
    }

    // ── A summary that was being written while something changed ─────────────────────────────────────────────────────

    @Test
    fun `a summary is not saved when its messages changed since they were read`() = runBlocking {
        val changes = mapOf<String, suspend () -> Unit>(
            "forget of a memory only" to { memory.forgetMemoriesAndMessages(listOf("core"), emptyList(), emptyList()) },
            "forget of its message" to { memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf("a1"), undo = note()) },
            "undo" to { assertNotNull(memory.undoForget()) },
            "forget question" to { memory.forgetAsked() },
            "forget command" to { conversations.markForgetCommand(listOf("a3")) },
            "message deleted" to { sql("DELETE FROM messages WHERE id = 'a2'") },
            "chat deleted" to { conversations.deleteConversation(db.conversationDao().getById("a")!!) },
        )
        for ((name, change) in changes) {
            val source = summaries.readSource("a", db.messageDao().getByConversation("a").last().id)!!
            change()
            assertNull(summaries.store(source, "Stale.", 1), name)
            assertEquals(emptyList<Long>(), db.chatSummaryDao().getAllRowIds(), name)
        }
    }

    @Test
    fun `a summary is not saved while a forget runs, or over a newer summary`() = runBlocking {
        val source = summaries.readSource("a", "a2")!!
        ForgetState.whileForgetting { assertNull(summaries.store(source, "Stale.", 1)) }

        val newer = summarise("a", through = "a4")!!
        assertNull(summaries.store(source, "Older.", 1))
        assertEquals(newer.rowId, summaries.current("a")!!.rowId)
    }

    // ── Forget, undo and delete ───────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a confirmed forget removes the text and the vector of every summary, and the undo brings none back`() = runBlocking {
        summarise("a", through = "a4", text = "The locker code is 4417.")
        summarise("b", through = "b2", text = "The code came up again.")

        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf("a1"), undo = note())
        assertGone("4417")

        assertEquals(1, memory.undoForget()!!.messages)
        index.joinBackground()
        assertGone("4417")
        assertEquals(listOf("a1", "a2", "a3", "a4"), summaries.readSource("a", "a4")!!.messages.map { it.id })
    }

    @Test
    fun `a forget that finds only a memory removes the summaries too`() = runBlocking {
        val core = memory.addCoreMemory("My locker code is 4417", "user", vector(0.9f))
        summarise("a", through = "a4", text = "The locker code is 4417.")
        memory.forgetMemoriesAndMessages(listOf(core), emptyList(), emptyList(), undo = note())
        assertGone("4417")
    }

    @Test
    fun `a summary made between a forget and its undo goes, as it was made without the messages that come back`() = runBlocking {
        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf("a3"), undo = note())
        summarise("a", through = "a2")
        summarise("b", through = "b2")
        memory.undoForget()
        assertNotNull(summaries.current("a"), "it does not reach the message that came back")

        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf("a1"), undo = note())
        val made = summarise("a", through = "a4")!!
        assertEquals("a3", made.firstMessageId)
        memory.undoForget()
        assertNotNull(summaries.current("a"), "it starts after the message that came back")

        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf("a3"), undo = note())
        summarise("a", through = "a4", text = "Without the third.")
        // a4 is the reply of the forgotten exchange, so the summary ends before it.
        assertEquals("a2", summaries.current("a")!!.lastMessageId)
    }

    @Test
    fun `a restored message in the middle of a newer summary removes that summary`() = runBlocking {
        chat("c", messages = 6)
        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf("c3"), undo = note())
        val made = summarise("c", through = "c6")!!
        assertTrue("c3" in db.chatSummaryDao().coveredMessageIds(made))
        val other = summarise("b", through = "b2")!!

        memory.undoForget()

        assertNull(summaries.current("c"))
        assertEquals(setOf(other.rowId), vectors.rowIds(TABLE))
    }

    @Test
    fun `deleting the messages after a forget removes a summary around them, and no other`() = runBlocking {
        chat("c", messages = 6)
        val note = ForgetUndoNote(emptySet(), messagesToDelete = setOf("c3"))
        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf("c3"), undo = note)
        ForgetUndo.repliedWith("reply")
        summarise("c", through = "c6")!!
        val other = summarise("b", through = "b2")!!

        assertEquals(1, memory.deleteHiddenMessages("reply", listOf("c3"), emptyList())!!.count)

        assertEquals(listOf(other.rowId), db.chatSummaryDao().getAllRowIds())
        assertEquals(setOf(other.rowId), vectors.rowIds(TABLE))
    }

    @Test
    fun `a message hidden after the summary was made removes it, and a message after it does not`() = runBlocking {
        val kept = summarise("b", through = "b2")!!
        summarise("a", through = "a2")

        conversations.markForgetCommand(listOf("a3", "a4"))
        assertNotNull(summaries.current("a"))

        conversations.markForgetCommand(listOf("a2"))
        assertNull(summaries.current("a"))
        assertEquals(setOf(kept.rowId), vectors.rowIds(TABLE))
    }

    @Test
    fun `a reply that a forget missed is marked, and a summary with it goes`() = runBlocking {
        val before = conversations.forgetCount()
        memory.forgetMemoriesAndMessages(listOf("core"), emptyList(), emptyList())
        summarise("a", through = "a4")
        assertTrue(conversations.markIfForgotSince("a4", before))
        assertGone("a")
    }

    /** What a delete of single messages must do (#2939). */
    @Test
    fun `deleting a covered message removes the summary, the text and the vector`() = runBlocking {
        summarise("a", through = "a4", text = "The locker code is 4417.")
        db.withTransaction {
            db.chatSummaryDao().deleteCovering(listOf("a2"))
            sql("DELETE FROM messages WHERE id = 'a2'")
        }
        vectors.dropStraySummaryVectors(db.chatSummaryDao())
        assertGone("4417")
    }

    @Test
    fun `a summary whose first or last message is gone is not used`() = runBlocking {
        for (id in listOf("a1", "b2")) {
            summarise(id.take(1), through = if (id == "a1") "a4" else "b2")
            sql("DELETE FROM messages WHERE id = '$id'")
            assertNull(summaries.current(id.take(1)))
            assertFalse("Summary of" in recall(id.take(1)))
            db.chatSummaryDao().deleteCovering(listOf(if (id == "a1") "a3" else "b1"))
        }
        assertEquals(emptyList<Long>(), db.chatSummaryDao().getAllRowIds())
    }

    @Test
    fun `a chat delete and the clean-up of archived chats remove only their own summaries`() = runBlocking {
        db.conversationDao().insert(ConversationEntity(id = "old", title = "old", createdAt = 1L, updatedAt = 1L, archivedAt = 5L))
        message("old1", "old", "user", 1L)
        listOf("a" to "a4", "b" to "b2", "old" to "old1").forEach { (chat, last) -> summarise(chat, last) }
        val b = summaries.current("b")!!.rowId

        conversations.deleteConversation(db.conversationDao().getById("a")!!)
        assertNull(summaries.current("a"))
        assertEquals(2, vectors.rowIds(TABLE).size)

        conversations.deleteArchivedOlderThan(100L)
        assertEquals(listOf(b), db.chatSummaryDao().getAllRowIds())
        assertEquals(setOf(b), vectors.rowIds(TABLE))
    }

    @Test
    fun `a failed vector delete leaves no text, and the next one removes the vector`() = runBlocking {
        summarise("a", through = "a4", text = "The locker code is 4417.")
        vectors.isBroken = true
        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf("a1"))
        vectors.isBroken = false
        assertFalse("4417" in tables().toString())
        assertFalse("Summary of" in recall("a"))

        memory.forgetMemoriesAndMessages(listOf("core"), emptyList(), emptyList())
        assertGone("4417")
    }

    // ── Recall ────────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a summary is found in its own chat only`() = runBlocking {
        summarise("a", through = "a4", text = "The trip is in March.")
        assertTrue("Summary of earlier messages: The trip is in March." in recall("a"))
        assertFalse("March" in recall("b"))
    }

    @Test
    fun `a summary far from the question is left out`() = runBlocking {
        angles["The trip is in March."] = 0.1f
        summarise("a", through = "a4", text = "The trip is in March.")
        assertFalse("March" in recall("a"))
    }

    @Test
    fun `messages that the summary in the prompt covers are dropped, and the later ones stay`() = runBlocking {
        indexMessages("a")
        val injected = summarise("a", through = "a2")!!
        assertTrue("text of a1" in recall("a"))

        val found = recall("a", injected)
        assertFalse("text of a1" in found, found)
        assertFalse("text of a2" in found, found)
        assertTrue("text of a3" in found, found)
        assertTrue("text of a4" in found, found)
    }

    @Test
    fun `the stored summary is dropped when it is the one in the prompt, or covers nothing more`() = runBlocking {
        val injected = summarise("a", through = "a2", text = "The trip is in March.")!!
        assertFalse("March" in recall("a", injected))

        summarise("a", through = "a4", text = "The trip is in April.")
        assertTrue("April" in recall("a", injected))
        assertFalse("April" in recall("a", injected, live = setOf("a3", "a4")))
        assertFalse("April" in recall("a", live = setOf("a1", "a2", "a3", "a4")))
    }

    @Test
    fun `the summary of another chat hides nothing`() = runBlocking {
        indexMessages("a")
        assertTrue("text of a1" in recall("a", summarise("b", through = "b2")))
    }

    @Test
    fun `no search of memories or messages returns a summary`() = runBlocking {
        summarise("a", through = "a4", text = "The trip is in March.")
        assertEquals(emptyList<Any>(), rag.searchCoreAndEpisodic("trip", topK = 10, includeSiblingContext = true))
        assertEquals(emptyList<Any>(), rag.searchMessages("trip", topK = 10))
        assertEquals(emptyList<Any>(), memory.searchMemories(vector(1f), coreTopK = 10, episodicTopK = 10))
        assertEquals(emptyList<Any>(), db.episodicMemoryDao().getAll() + memory.getAllCoreMemories())
    }

    // ── Helpers ───────────────────────────────────────────────────────────────────────────────────────────────────────

    private fun note() = ForgetUndoNote(emptySet())

    private suspend fun chat(id: String, messages: Int = if (id == "b") 2 else 4) {
        db.conversationDao().insert(ConversationEntity(id = id, title = id, createdAt = 1L, updatedAt = 1L))
        for (i in 1..messages) message("$id$i", id, if (i % 2 == 1) "user" else "assistant", i.toLong())
    }

    private suspend fun message(id: String, chat: String, role: String, at: Long) = db.messageDao().insert(
        MessageEntity(id = id, conversationId = chat, role = role, content = "text of $id", thinkingText = null, timestamp = at),
    )

    private suspend fun indexMessages(chat: String) =
        db.messageDao().getByConversation(chat).forEach { rag.indexMessage(it.id, chat, it.content) }

    private suspend fun summarise(chat: String, through: String, text: String = "summary of $chat"): ChatSummaryEntity? =
        summaries.store(summaries.readSource(chat, through)!!, text, 7).also { index.joinBackground() }

    private suspend fun recall(chat: String, injected: ChatSummaryEntity? = null, live: Set<String> = emptySet()) =
        rag.getRelevantContext("question", chat, topK = 5, excludeMessageIds = live, maxTokens = 1_000, injectedSummary = injected)

    /** No summary row or vector is left, and [text] is nowhere in the database outside the messages. */
    private suspend fun assertGone(text: String) {
        assertEquals(emptyList<Long>(), db.chatSummaryDao().getAllRowIds())
        assertEquals(emptySet<Long>(), vectors.rowIds(TABLE))
        if (text.length > 1) assertFalse(text in (tables() - "messages").toString())
    }

    private suspend fun sql(statement: String): Unit = db.useWriterConnection { c -> c.usePrepared(statement) { it.step() } }

    private suspend fun tables(): Map<String, List<String>> = db.useReaderConnection { connection ->
        val names = connection.usePrepared(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'room_%'",
        ) { buildList { while (it.step()) add(it.getText(0)) } }
        names.associateWith { name ->
            connection.usePrepared("SELECT * FROM `$name` ORDER BY rowid") { row ->
                buildList {
                    while (row.step()) add((0 until row.getColumnCount()).joinToString("|") { if (row.isNull(it)) "null" else row.getText(it) })
                }
            }
        }
    }

    private class FakeVectors : VectorStore {
        private val tables = ConcurrentHashMap<String, ConcurrentHashMap<Long, FloatArray>>()
        var isBroken = false
        private fun table(name: String) = tables.getValue(name)
        override fun createTable(tableName: String, dimensions: Int) { tables.putIfAbsent(tableName, ConcurrentHashMap()) }
        override fun upsert(tableName: String, rowId: Long, embedding: FloatArray) { table(tableName)[rowId] = embedding }
        override fun delete(tableName: String, rowId: Long) {
            check(!isBroken) { "broken" }
            table(tableName).remove(rowId)
        }
        override fun search(tableName: String, query: FloatArray, k: Int) = searchInRowIds(tableName, query, k, table(tableName).keys + -1L + -2L)

        // As in the native store, one id alone is not a filter (#2875): the fake finds nothing, so a missing workaround shows.
        override fun searchInRowIds(tableName: String, query: FloatArray, k: Int, rowIds: List<Long>) =
            if (rowIds.size == 1) emptyList() else searchInRowIds(tableName, query, k, rowIds.toSet())

        private fun searchInRowIds(tableName: String, query: FloatArray, k: Int, rowIds: Set<Long>) =
            table(tableName).filterKeys { it in rowIds }
                .map { (rowId, v) -> VectorSearchResult(rowId, 1f - v.indices.sumOf { (v[it] * query[it]).toDouble() }.toFloat()) }
                .sortedBy { it.distance }.take(k)

        override fun dropTable(tableName: String) { tables.remove(tableName) }
        override fun hasTable(tableName: String) = tables.containsKey(tableName)
        override fun rowIds(tableName: String): Set<Long> = table(tableName).keys.toSet()
    }

    private companion object {
        const val TABLE = EmbeddingIndexMigration.CHAT_SUMMARY_TABLE

        /** A unit vector whose cosine with the query is [cos]. */
        fun vector(cos: Float) = FloatArray(EmbeddingIndexMigration.DIMENSIONS).also {
            it[0] = cos
            it[1] = kotlin.math.sqrt(1f - cos * cos)
        }
    }
}
