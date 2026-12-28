package com.kernel.ai.core.memory.repository

import android.content.Context
import androidx.room.Room
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.room.withTransaction
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.prefs.ModelPreferences
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.CoreMemoryEntity
import com.kernel.ai.core.memory.entity.EpisodicMemoryEntity
import com.kernel.ai.core.memory.entity.MemorySourceEntity
import com.kernel.ai.core.memory.entity.MessageEmbeddingEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.entity.UserProfileEntity
import com.kernel.ai.core.memory.profile.ProfileText
import com.kernel.ai.core.memory.profile.UserProfileYaml
import com.kernel.ai.core.memory.rag.RagRepository
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import com.kernel.ai.core.memory.vector.VectorSearchResult
import com.kernel.ai.core.memory.vector.VectorStore
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #2960: an undo puts back everything that a forget removed. The queries run on a real in-memory Room database, and whole
 * tables are compared. The vector store and the embedder are fakes. A rollback is covered by ForgetUndoAndroidTest.
 */
class ForgetUndoTest {
    private val vectors = FakeVectors()
    private lateinit var db: KernelDatabase
    private lateinit var index: EmbeddingIndexMigration
    private lateinit var memory: MemoryRepositoryImpl
    private lateinit var conversations: ConversationRepository
    private var now = 1_000L
    private var isEmbedderReady = true

    @BeforeEach
    fun setUp(): Unit = runBlocking {
        ForgetUndo.elapsedMs = { now }
        ForgetUndo.clear()
        (ForgetState.javaClass.getDeclaredField("removed").apply { isAccessible = true }.get(ForgetState) as MutableSet<*>).clear()
        val context = mockk<Context>(relaxed = true)
        db = Room.inMemoryDatabaseBuilder(context, KernelDatabase::class.java)
            .setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
        // withTransaction needs Android's SQLite.
        mockkStatic("androidx.room.RoomDatabaseKt")
        val block = slot<suspend () -> Any?>()
        coEvery { any<KernelDatabase>().withTransaction(capture(block)) } coAnswers { block.captured.invoke() }
        val prefs = mockk<ModelPreferences> { coEvery { getEmbeddingIndexIdentity() } returns EmbeddingIndexMigration.INDEX_IDENTITY }
        val engine = mockk<EmbeddingEngine> {
            coEvery { embedDocument(any()) } answers { FloatArray(if (isEmbedderReady) EmbeddingIndexMigration.DIMENSIONS else 0) }
        }
        index = EmbeddingIndexMigration(
            embeddingEngine = engine, messageDao = db.messageDao(), messageEmbeddingDao = db.messageEmbeddingDao(),
            coreMemoryDao = db.coreMemoryDao(), episodicMemoryDao = db.episodicMemoryDao(), kiwiMemoryDao = db.kiwiMemoryDao(),
            vectorStore = vectors, modelPreferences = prefs, context = context,
        ).also { it.elapsedMs = { now } }
        memory = MemoryRepositoryImpl(
            db.episodicMemoryDao(), db.coreMemoryDao(), db.kiwiMemoryDao(), index, vectors, db, db.messageDao(), db.messageEmbeddingDao(),
        )
        conversations = ConversationRepository(
            db, db.conversationDao(), db.messageDao(), db.messageEmbeddingDao(), db.episodicMemoryDao(), vectors,
        )
        seed()
    }

    @AfterEach
    fun tearDown() {
        ForgetUndo.clear()
        ForgetUndo.checkMs = 5_000L
        // The index check reads the database in the background. Closing it meanwhile crashes the test process in native code.
        runBlocking { index.joinBackground() }
        unmockkStatic("androidx.room.RoomDatabaseKt")
        db.close()
    }

    // ── What the undo restores ────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a forget and its undo leave every table and every vector as it was`() = runBlocking {
        val before = tables()
        val vectorsBefore = vectors.all()

        forget()
        assertNotEquals(before, tables())
        assertEquals(listOf("other"), db.coreMemoryDao().getAll().map { it.id })
        val done = memory.undoForget()!!
        index.joinBackground()

        assertEquals(before, tables())
        assertEquals(vectorsBefore, vectors.all())
        assertEquals(listOf("My dog is called Biscuit"), done.memories)
        assertEquals(listOf(1, 0, 2, 0), listOf(done.summaries, done.lostSummaries, done.messages, done.lostMessages))
        assertEquals(listOf("I have a dog called Biscuit."), done.profile)
        assertFalse(done.isProfileLost)
    }

    /** A new column or table must be thought of here: is it put back, and does the seed fill it? */
    @Test
    fun `the tables that a forget changes have only the columns that the undo test fills`() = runBlocking {
        val tables = tables()
        val filled = COLUMNS.keys.associateWith { table ->
            val rows = tables.getValue(table)
            rows.first().keys.filter { column -> rows.any { it[column] !in UNFILLED } }.sorted()
        }
        assertEquals(COLUMNS.mapValues { (_, columns) -> columns.sorted() }, filled)
        assertEquals(COLUMNS.mapValues { (_, columns) -> columns.sorted() }, COLUMNS.keys.associateWith { tables.getValue(it).first().keys.sorted() })
        assertEquals(setOf("memory_sources", "message_embeddings"), tablesThatGoWith("core_memories", "episodic_memories", "messages"))
    }

    @Test
    fun `the memory that stays keeps its text and gets its link back, but not when it was edited meanwhile`() = runBlocking {
        forget()
        assertEquals(emptyList<String>(), linksOf("other"))
        memory.undoForget()
        assertEquals(listOf("m1"), linksOf("other"))

        forget()
        memory.updateCoreMemory("other", "I like jazz")
        memory.undoForget()
        assertEquals(emptyList<String>(), linksOf("other"))
    }

    @Test
    fun `a fact told again since the forget stays one memory, and forgetting it takes the replaced one along`() = runBlocking {
        forget()
        val again = memory.addCoreMemory("my dog is called biscuit", "user", floatArrayOf())
        assertEquals(listOf("My dog is called Biscuit"), memory.undoForget()!!.memories)

        assertEquals(setOf(again, "old", "other"), db.coreMemoryDao().getAll().map { it.id }.toSet())
        assertEquals(again, db.coreMemoryDao().getAll().single { it.id == "old" }.supersededBy)
        assertEquals(listOf("m1"), linksOf(again))
        assertEquals(setOf(again, "old"), memory.memoriesToForget(listOf(again), emptyList()).map { it.id }.toSet())
    }

    @Test
    fun `a chat that is gone gets nothing back, and the result says what is missing`() = runBlocking {
        forget()
        // As when the delete lands between the two steps: a delete on its own ends the undo.
        db.conversationDao().delete(db.conversationDao().getById("chat")!!)

        val done = memory.undoForget()!!

        assertEquals(listOf("My dog is called Biscuit"), done.memories)
        assertEquals(listOf(0, 1, 0, 2), listOf(done.summaries, done.lostSummaries, done.messages, done.lostMessages))
        assertEquals(emptyList<Any>(), db.episodicMemoryDao().getAll())
        assertEquals(emptyList<Any>(), db.messageEmbeddingDao().getAllRowIds())
    }

    @Test
    fun `a profile changed since the forget is left as it is`() = runBlocking {
        forget()
        val changed = UserProfileEntity(profileText = "I like tea.", updatedAt = 9L)
        db.userProfileDao().upsert(changed)

        assertTrue(memory.undoForget()!!.isProfileLost)
        assertEquals(changed, db.userProfileDao().get())
    }

    @Test
    fun `a message that an earlier forget or a forget command marked stays marked`() = runBlocking {
        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf("m2"), undo = note())
        conversations.markForgetCommand(listOf("m3"))
        memory.forgetMemoriesAndMessages(listOf("dog"), emptyList(), listOf("m1", "m2", "m3"), undo = note())

        assertEquals(1, memory.undoForget()!!.messages)

        assertEquals(mapOf("m1" to null, "m2" to "forgotten", "m3" to "command"), states())
    }

    @Test
    fun `without an embedder the rows are back, and the vectors follow when it is ready`() = runBlocking {
        val vectorsBefore = vectors.all()
        forget()
        isEmbedderReady = false
        memory.undoForget()
        index.joinBackground()
        assertNotEquals(vectorsBefore, vectors.all())
        assertEquals(mapOf("m1" to null, "m2" to null, "m3" to null), states())

        isEmbedderReady = true
        now += 60 * 60_000L
        index.ensureCurrent()
        index.joinBackground()

        assertEquals(vectorsBefore, vectors.all())
    }

    @Test
    fun `a chat summary that was being written is not stored over an undo`() = runBlocking {
        forget()
        val atRead = memory.forgetEpoch()
        memory.undoForget()

        assertFalse(memory.storeDistillation("chat", listOf("m3"), atRead, listOf("The user likes tea." to floatArrayOf()), 5L))
    }

    /** #3278: chat now indexes the message of a turn that saved a memory. The memory is only a part of what the message says. */
    @Test
    fun `the message behind a partly saved memory is searched until a forget, and again after its undo`() = runBlocking {
        val engine = mockk<EmbeddingEngine> {
            coEvery { embedDocument(any()) } returns FloatArray(EmbeddingIndexMigration.DIMENSIONS)
            coEvery { embedQuery(any()) } returns FloatArray(EmbeddingIndexMigration.DIMENSIONS)
        }
        val rag = RagRepository(
            embeddingEngine = engine, vectorStore = vectors, messageDao = db.messageDao(), embeddingDao = db.messageEmbeddingDao(),
            memoryRepository = memory, episodicMemoryDao = db.episodicMemoryDao(), indexMigration = index, jandalPersona = mockk(relaxed = true),
        )
        val said = "The spare key cabinet at the depot uses the code 4821. The handover is next month."
        db.conversationDao().insert(ConversationEntity(id = "depot", title = "Depot", createdAt = 1L, updatedAt = 1L))
        val id = conversations.addMessage("depot", "user", said)
        rag.indexMessage(id, "depot", said)
        val part = memory.addCoreMemory("The handover is next month", "user", floatArrayOf(), sourceMessageIds = listOf(id))
        suspend fun isFound() = "4821" in rag.getRelevantContext("the code for the spare key cabinet", "depot", maxTokens = 1000)
        assertTrue(isFound())

        // The forget is offered the message, and takes it with the memory that names it as its source.
        assertTrue(id in memory.messagesForForgetMatching(excludeMessageId = null).map { it.id })
        val sources = memory.memoriesToForget(listOf(part), emptyList()).flatMap { it.messageIds }
        assertEquals(listOf(id), sources)
        memory.forgetMemoriesAndMessages(listOf(part), emptyList(), sources, undo = note())

        assertFalse(isFound())
        rag.indexMessage(id, "depot", said)
        assertFalse(isFound())
        assertNull(db.messageEmbeddingDao().getRowIdForMessage(id))

        assertEquals(1, memory.undoForget()!!.messages)
        index.joinBackground()
        assertTrue(isFound())
    }

    // ── What ends the undo ────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `an undo works once`() = runBlocking {
        forget()
        assertNotNull(memory.undoForget())
        index.joinBackground()
        val after = tables()

        assertNull(memory.undoForget())
        assertEquals(after, tables())
    }

    @Test
    fun `nothing is held after the time is over, whether or not anyone asks`() = runBlocking {
        forget()
        now += ForgetUndo.KEEP_MS - 1
        assertTrue(isHeld())
        now += 1
        assertNull(memory.undoForget())
        assertFalse(isHeld())

        // The timer alone: at its second look the phone has slept for most of the time.
        val times = listOf(0L, 0L).iterator()
        ForgetUndo.checkMs = 20
        ForgetUndo.elapsedMs = { if (times.hasNext()) times.next() else ForgetUndo.KEEP_MS }
        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf("m3"), undo = note())
        repeat(100) { if (isHeld()) Thread.sleep(20) }
        assertFalse(isHeld())
    }

    @Test
    fun `the button is there only while the undo works, and one tap takes it away`() = runBlocking {
        val shown = ForgetUndo.undoableReply
        forget()
        assertNull(shown.value)
        ForgetUndo.repliedWith("reply")
        assertEquals("reply", shown.value)
        assertFalse(ForgetUndo.tapped("another"))
        assertTrue(ForgetUndo.tapped("reply"))
        assertFalse(ForgetUndo.tapped("reply"))
        assertNull(shown.value)
        assertNotNull(memory.undoForget("reply"))

        // After an undo by voice or text, after another forget, and after the time.
        forget()
        ForgetUndo.repliedWith("two")
        memory.undoForget("two")
        assertNull(shown.value)
        forget()
        ForgetUndo.repliedWith("three")
        memory.forgetMemoriesAndMessages(listOf("other"), emptyList(), emptyList())
        assertNull(shown.value)
        ForgetUndo.checkMs = 20
        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf("m3"), undo = note())
        ForgetUndo.repliedWith("four")
        now += ForgetUndo.KEEP_MS
        repeat(100) { if (shown.value != null) Thread.sleep(20) }
        assertNull(shown.value)
    }

    @Test
    fun `a forget that lands between the undo's two steps wins, and the copy is gone`() = runBlocking {
        forget()
        val between = tables()
        val block = slot<suspend () -> Any?>()
        coEvery { any<KernelDatabase>().withTransaction(capture(block)) } coAnswers {
            ForgetState.forgetRan()
            block.captured.invoke()
        }

        assertNull(memory.undoForget())

        assertEquals(between, tables())
        assertFalse(isHeld())
    }

    @Test
    fun `a later forget ends the undo of the one before, also one from the Memory screen`() = runBlocking {
        forget()
        memory.forgetMemoriesAndMessages(listOf("other"), emptyList(), emptyList())
        assertFalse(isHeld())
        assertNull(memory.undoForget())

        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf("m3"), undo = note())
        assertEquals(1, memory.undoForget()!!.messages)
        assertEquals(mapOf("m1" to "forgotten", "m2" to "forgotten", "m3" to null), states())
    }

    @Test
    fun `a chat delete and the clean-up of archived chats end the undo, and a clean-up that deletes nothing does not`() = runBlocking {
        db.conversationDao().insert(ConversationEntity(id = "b", title = "b", createdAt = 1L, updatedAt = 1L))
        forget()
        conversations.deleteArchivedOlderThan(100L)
        assertTrue(isHeld())
        conversations.deleteConversation(db.conversationDao().getById("b")!!)
        assertFalse(isHeld())

        db.conversationDao().insert(ConversationEntity(id = "c", title = "c", createdAt = 1L, updatedAt = 1L, archivedAt = 5L))
        memory.forgetMemoriesAndMessages(listOf("other"), emptyList(), emptyList(), undo = note())
        conversations.deleteArchivedOlderThan(100L)
        assertFalse(isHeld())
    }

    @Test
    fun `the undo of one reply does not answer for another`() = runBlocking {
        forget()
        ForgetUndo.repliedWith("reply")
        assertNull(memory.undoForget("an older reply"))
        assertTrue(isHeld())
        assertNotNull(memory.undoForget("reply"))
    }

    @Test
    fun `an undo that failed can be tried again, but not after something ended it`() = runBlocking {
        forget()
        coEvery { any<KernelDatabase>().withTransaction(any<suspend () -> Any?>()) } throws IllegalStateException("disk")
        assertTrue(runCatching { memory.undoForget() }.isFailure)
        assertTrue(isHeld())

        val taken = ForgetUndo.take(null)!!
        ForgetUndo.clear()
        ForgetUndo.putBack(taken)
        assertFalse(isHeld())
    }

    // ── Deleting the messages too (#2939) ─────────────────────────────────────────────────────────────────────────────

    private suspend fun forgetWithReply(vararg talk: String) {
        talk.forEach { id ->
            db.messageDao().insert(
                MessageEntity(id = id, conversationId = "chat", role = "assistant", content = "Forgotten: \"My dog is called Biscuit\".", thinkingText = null, timestamp = 50L),
            )
        }
        forget()
        conversations.markForgetCommand(talk.toList())
        ForgetUndo.repliedWith("reply")
    }

    @Test
    fun `deleting takes the rows, index rows and vectors of those messages and of the talk, and nothing else`() = runBlocking {
        forgetWithReply("reply", "question")
        // A vector that the forget failed to drop.
        val leftOver = 1L
        vectors.upsert(EmbeddingIndexMigration.MESSAGE_TABLE, leftOver, floatArrayOf())
        val before = tables()
        assertEquals(listOf("m1", "m2"), memory.messagesToDelete("reply").map { it.id })

        // m3 was never hidden and is no talk, so it stays also when it is asked for.
        val done = memory.deleteHiddenMessages("reply", listOf("m1", "m2", "m3"), listOf("reply", "question", "m3"))!!

        assertEquals(2, done.count)
        assertTrue(done.canUndo && done.hasTitleLeft)
        val after = tables()
        assertEquals(before.getValue("messages").filter { it["id"] in setOf("m3", "x") }, after.getValue("messages"))
        assertEquals(before - "messages", after - "messages")
        assertFalse(leftOver in vectors.all().getValue(EmbeddingIndexMigration.MESSAGE_TABLE))
        assertEquals(listOf(true, true, true, true, false), listOf("m1", "m2", "reply", "question", "m3").map(ForgetState::isRemoved))
        // What is held for the undo has no part of them either.
        assertEquals(emptyList<String>(), ForgetUndo.take("reply")!!.held.let { held -> held.messageIds + held.indexRows.map { it.messageId } })
    }

    @Test
    fun `a hidden message that does not state the fact is not offered, and is not deleted when it is asked for`() = runBlocking {
        memory.forgetMemoriesAndMessages(listOf("dog"), emptyList(), listOf("m1", "m2"), undo = note(toDelete = setOf("m1", "m3")))
        ForgetUndo.repliedWith("reply")
        assertEquals(listOf("m1"), memory.messagesToDelete("reply").map { it.id })

        assertEquals(1, memory.deleteHiddenMessages("reply", listOf("m1", "m2", "m3"), emptyList())!!.count)

        assertEquals(mapOf("m2" to ForgetState.FORGOTTEN, "m3" to null), states())
        // An undo still brings it back, and it is not offered then either.
        assertEquals(emptyList<Any>(), memory.messagesToDelete("reply"))
        assertEquals(1, memory.undoForget("reply")!!.messages)
    }

    @Test
    fun `an undo after the delete brings back the memory and promises nothing about the messages`() = runBlocking {
        forgetWithReply("reply")
        memory.deleteHiddenMessages("reply", listOf("m1", "m2"), listOf("reply"))
        ForgetUndo.repliedWith("deleted")
        assertNull(memory.undoForget("reply"))

        val done = memory.undoForget("deleted")!!

        assertEquals(listOf("My dog is called Biscuit"), done.memories)
        assertEquals(listOf(1, 0, 0, 0), listOf(done.summaries, done.lostSummaries, done.messages, done.lostMessages))
        assertEquals(mapOf<String, String?>("m3" to null), states())
        assertEquals(1, db.messageEmbeddingDao().getAllRowIds().size)
    }

    @Test
    fun `the time of the undo does not start again, and a forget of messages alone has nothing left to undo`() = runBlocking {
        forgetWithReply("reply")
        now += ForgetUndo.KEEP_MS - 1
        memory.deleteHiddenMessages("reply", listOf("m1"), emptyList())
        assertTrue(isHeld())
        now += 1
        assertNull(memory.undoForget())

        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf("m3"), undo = note())
        ForgetUndo.repliedWith("two")
        assertFalse(memory.deleteHiddenMessages("two", listOf("m3"), emptyList())!!.canUndo)
        assertFalse(isHeld())
    }

    @Test
    fun `nothing is deleted after an undo, after the time, for another reply, or after a later forget`() = runBlocking {
        suspend fun deletesNothing(replyId: String = "reply") {
            val before = tables()
            assertNull(memory.deleteHiddenMessages(replyId, listOf("m1", "m2", "m3"), emptyList()))
            assertEquals(before, tables())
        }
        forgetWithReply()
        deletesNothing("an older reply")
        memory.undoForget("reply")
        index.joinBackground()
        deletesNothing()
        assertEquals(emptyList<Any>(), memory.messagesToDelete("reply"))

        forgetWithReply()
        now += ForgetUndo.KEEP_MS
        assertEquals(emptyList<Any>(), memory.messagesToDelete("reply"))
        deletesNothing()

        forgetWithReply()
        memory.forgetMemoriesAndMessages(listOf("other"), emptyList(), emptyList())
        assertEquals(emptyList<Any>(), memory.messagesToDelete("reply"))
        deletesNothing()
    }

    @Test
    fun `a forget that lands between the two steps of the delete wins`() = runBlocking {
        forgetWithReply()
        val block = slot<suspend () -> Any?>()
        coEvery { any<KernelDatabase>().withTransaction(capture(block)) } coAnswers {
            ForgetState.forgetRan()
            block.captured.invoke()
        }
        val before = tables()

        assertNull(memory.deleteHiddenMessages("reply", listOf("m1", "m2"), emptyList()))

        assertEquals(before, tables())
        assertFalse(isHeld())
    }

    @Test
    fun `a delete that failed leaves the undo as it was`() = runBlocking {
        forgetWithReply()
        coEvery { any<KernelDatabase>().withTransaction(any<suspend () -> Any?>()) } throws IllegalStateException("disk")

        assertTrue(runCatching { memory.deleteHiddenMessages("reply", listOf("m1", "m2"), emptyList()) }.isFailure)

        assertEquals(listOf("m1", "m2"), memory.messagesToDelete("reply").map { it.id })
        assertFalse(ForgetState.isRemoved("m1"))
    }

    @Test
    fun `a chat named after a deleted message loses that name, and any other name stays`() = runBlocking {
        db.conversationDao().updateTitle("chat", "My dog is called Biscuit.…", 1L)
        forgetWithReply()
        var done = memory.deleteHiddenMessages("reply", listOf("m1", "m2"), emptyList())!!
        assertEquals(setOf("chat"), done.untitledChats)
        assertFalse(done.hasTitleLeft)
        assertNull(db.conversationDao().getById("chat")!!.title)

        // Any title that stays is reported: a short name such as Max or Leo has to be, too.
        db.conversationDao().updateTitle("chat", "Leo", 1L)
        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf("m3"), undo = note())
        ForgetUndo.repliedWith("reply")
        done = memory.deleteHiddenMessages("reply", listOf("m3"), emptyList())!!
        assertEquals("Leo", db.conversationDao().getById("chat")!!.title)
        assertTrue(done.hasTitleLeft)
    }

    @Test
    fun `a request that the question showed counts as one of the messages`() = runBlocking {
        forgetWithReply("request", "reply")
        assertEquals(3, memory.deleteHiddenMessages("reply", listOf("m1", "m2", "request"), listOf("reply"))!!.count)
        assertEquals(mapOf<String, String?>("m3" to null), states())
    }

    // ── Helpers ───────────────────────────────────────────────────────────────────────────────────────────────────────

    private fun note(toDelete: Set<String> = setOf("m1", "m2", "m3")) =
        ForgetUndoNote(memoryIds = setOf("dog"), summaryIds = setOf("summary"), messagesToDelete = toDelete)

    /** Forgets the dog: a memory that replaced another, a chat summary, two messages and a sentence of the profile. */
    private suspend fun forget(core: String = "dog") = memory.forgetMemoriesAndMessages(
        listOf(core), listOf("summary"), listOf("m1", "m2"),
        db.userProfileDao().get()!!.profileText.let { text ->
            ForgetProfileEdit(text, ProfileText.sentences(text).filter { "dog" in it.text }) { UserProfileYaml(facts = listOf("jazz")) }
        },
        note(),
    )

    /** Looks without taking: a slot that is taken is put back. */
    private fun isHeld(): Boolean = ForgetUndo.javaClass.getDeclaredField("slot").apply { isAccessible = true }.get(ForgetUndo) != null

    private suspend fun states() = db.messageDao().getByConversation("chat").associate { it.id to it.forgetState }

    private suspend fun linksOf(id: String) = db.memorySourceDao().getForCoreMemory(id).map { it.messageId }

    /** Every table, every row, every column, by the names in the database itself. */
    private suspend fun tables(): Map<String, List<Map<String, String?>>> = db.useReaderConnection { connection ->
        val names = connection.usePrepared(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'room_%'",
        ) { buildList { while (it.step()) add(it.getText(0)) } }
        names.associateWith { name ->
            connection.usePrepared("SELECT * FROM `$name` ORDER BY rowid") { row ->
                buildList {
                    while (row.step()) {
                        add((0 until row.getColumnCount()).associate { i ->
                            row.getColumnName(i) to if (row.getColumnType(i) == SQLITE_DATA_NULL) null else row.getText(i)
                        })
                    }
                }
            }
        }
    }

    private suspend fun tablesThatGoWith(vararg parents: String): Set<String> = db.useReaderConnection { connection ->
        tables().keys.filterTo(HashSet()) { name ->
            connection.usePrepared("PRAGMA foreign_key_list(`$name`)") { row ->
                buildList { while (row.step()) add(row.getText(2)) }.any { it in parents }
            }
        }
    }

    /** Every column of [COLUMNS] has a value in some row that is not null, 0 or empty. */
    private suspend fun seed() {
        db.conversationDao().insert(ConversationEntity(id = "chat", title = "Dog", createdAt = 1L, updatedAt = 1L))
        listOf("m1" to "My dog is called Biscuit.", "m2" to "Biscuit is a good name for a dog!", "m3" to "I like tea.").forEachIndexed { i, (id, text) ->
            db.messageDao().insert(
                MessageEntity(
                    id = id, conversationId = "chat", role = if (i == 1) "assistant" else "user", content = text, thinkingText = "thought $i",
                    timestamp = 10L + i, toolCallJson = "{\"a\":$i}", engineContent = "engine $i", exchangeTokens = 40 + i, distilledAt = 70L + i,
                ),
            )
            val row = db.messageEmbeddingDao().insert(MessageEmbeddingEntity(messageId = id, conversationId = "chat"))
            vectors.upsert(EmbeddingIndexMigration.MESSAGE_TABLE, row, floatArrayOf())
        }
        // Another chat, so that a column that no forget touches still has a value.
        db.conversationDao().insert(ConversationEntity(id = "a", title = "a", createdAt = 1L, updatedAt = 1L))
        db.messageDao().insert(
            MessageEntity(id = "x", conversationId = "a", role = "user", content = "x", thinkingText = null, timestamp = 1L, forgetState = "command", indexExcluded = true),
        )
        fun core(id: String, text: String, n: Int, status: String, by: String?) = CoreMemoryEntity(
            id = id, content = text, createdAt = 100L + n, lastAccessedAt = 200L + n, accessCount = 3 + n, source = "user", vectorized = true,
            term = "term $n", definition = "definition $n", triggerContext = "trigger $n", vibeLevel = 2 + n, metadataJson = "{\"n\":$n}",
            status = status, supersededBy = by, saidAt = 300L + n, validTo = 400L + n, origin = "user_stated", lastConfirmedAt = 500L + n,
        )
        listOf(
            core("old", "My dog is called Rusk", 0, "superseded", "dog"), core("dog", "My dog is called Biscuit", 1, "active", null),
            core("other", "I like jazz and dogs", 2, "active", null),
        ).forEach { vectors.upsert(EmbeddingIndexMigration.CORE_TABLE, db.coreMemoryDao().insert(it), floatArrayOf()) }
        db.useWriterConnection { connection ->
            connection.usePrepared(
                "INSERT INTO episodic_memories (rowId, id, conversationId, content, createdAt, accessCount, lastAccessedAt, vectorized, status, " +
                    "superseded_by, said_at, valid_to, origin, last_confirmed_at) VALUES " +
                    "(7, 'summary', 'chat', 'The user has a dog, Biscuit', 11, 2, 12, 1, 'archived', NULL, 13, 14, 'model_extracted', 15), " +
                    "(8, 'before', 'chat', 'The user has a dog, Rusk', 21, 4, 22, 1, 'superseded', 'summary', 23, 24, 'model_extracted', 25)",
            ) { it.step() }
        }
        listOf(7L, 8L).forEach { vectors.upsert(EmbeddingIndexMigration.EPISODIC_TABLE, it, floatArrayOf()) }
        vectors.createTable(EmbeddingIndexMigration.KIWI_TABLE, 1)
        db.memorySourceDao().insertAll(
            listOf("dog" to "m1", "old" to "m0", "other" to "m1").map { (id, message) ->
                MemorySourceEntity(coreMemoryId = id, messageId = message, conversationId = "chat", saidAt = 10L)
            } + listOf("m1", "m3").map { MemorySourceEntity(episodicMemoryId = "summary", messageId = it, conversationId = "chat", saidAt = 11L) },
        )
        db.userProfileDao().upsert(
            UserProfileEntity(profileText = "I have a dog called Biscuit. I like jazz.", updatedAt = 3L, structuredJson = UserProfileYaml(facts = listOf("dog", "jazz")).toJson()),
        )
    }

    private class FakeVectors : VectorStore {
        private val tables = java.util.concurrent.ConcurrentHashMap<String, MutableSet<Long>>()
        private fun table(name: String) = tables.getOrPut(name) { java.util.concurrent.ConcurrentHashMap.newKeySet() }
        fun all(): Map<String, Set<Long>> = tables.mapValues { it.value.toSortedSet() }
        override fun createTable(tableName: String, dimensions: Int) { table(tableName) }
        override fun upsert(tableName: String, rowId: Long, embedding: FloatArray) { table(tableName) += rowId }
        override fun delete(tableName: String, rowId: Long) { table(tableName) -= rowId }
        override fun search(tableName: String, query: FloatArray, k: Int) = emptyList<VectorSearchResult>()
        override fun searchInRowIds(tableName: String, query: FloatArray, k: Int, rowIds: List<Long>) =
            rowIds.filter { it in table(tableName) }.take(k).map { VectorSearchResult(it, 0.1f) }
        override fun dropTable(tableName: String) { tables.remove(tableName) }
        override fun hasTable(tableName: String) = tables.containsKey(tableName)
        override fun rowIds(tableName: String): Set<Long> = table(tableName).toSet()
    }

    private companion object {
        val UNFILLED = setOf(null, "", "0", "{}")

        /** The tables that a forget changes in its Room transaction. */
        val COLUMNS = mapOf(
            "core_memories" to listOf(
                "rowId", "id", "content", "createdAt", "lastAccessedAt", "accessCount", "source", "vectorized", "category", "term", "definition",
                "triggerContext", "vibeLevel", "metadataJson", "status", "superseded_by", "said_at", "valid_to", "origin", "last_confirmed_at",
            ),
            "episodic_memories" to listOf(
                "rowId", "id", "conversationId", "content", "createdAt", "accessCount", "lastAccessedAt", "vectorized", "status", "superseded_by",
                "said_at", "valid_to", "origin", "last_confirmed_at",
            ),
            "memory_sources" to listOf("row_id", "core_memory_id", "episodic_memory_id", "message_id", "conversation_id", "said_at"),
            "message_embeddings" to listOf("rowId", "messageId", "conversationId"),
            "messages" to listOf(
                "id", "conversationId", "role", "content", "thinkingText", "timestamp", "toolCallJson", "engine_content", "forget_state",
                "exchange_tokens", "index_excluded", "distilled_at",
            ),
            "user_profile" to listOf("id", "profileText", "updatedAt", "structuredJson"),
        )
    }
}
