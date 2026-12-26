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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** #1828: where memories come from, what replaced them, and that inactive ones stay out of recall. Real Room and sqlite-vec. */
@RunWith(AndroidJUnit4::class)
class MemoryProvenanceAndroidTest {
    private lateinit var database: KernelDatabase
    private lateinit var store: SqliteVecStore
    private lateinit var memory: MemoryRepositoryImpl
    private lateinit var conversations: ConversationRepository

    @Before
    fun setUp(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, KernelDatabase::class.java).allowMainThreadQueries().build()
        store = SqliteVecStore(context)
        TABLES.forEach { store.dropTable(it) }
        TABLES.forEach { store.createTable(it, DIM) }
        val prefs = ModelPreferences(context)
        prefs.setEmbeddingIndexIdentity(EmbeddingIndexMigration.INDEX_IDENTITY)
        val noEngine = object : EmbeddingEngine {
            override val dimensions = DIM
            override suspend fun embedQuery(text: String) = FloatArray(0)
            override suspend fun embedDocument(text: String) = FloatArray(0)
            override fun close() = Unit
        }
        memory = MemoryRepositoryImpl(
            database.episodicMemoryDao(),
            database.coreMemoryDao(),
            database.kiwiMemoryDao(),
            EmbeddingIndexMigration(
                embeddingEngine = noEngine,
                vectorStore = store,
                messageDao = database.messageDao(),
                messageEmbeddingDao = database.messageEmbeddingDao(),
                coreMemoryDao = database.coreMemoryDao(),
                episodicMemoryDao = database.episodicMemoryDao(),
                kiwiMemoryDao = database.kiwiMemoryDao(),
                chatSummaryDao = database.chatSummaryDao(),
                modelPreferences = prefs,
                context = context,
            ),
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
        database.conversationDao().insert(ConversationEntity(id = "chat", title = "Shed", createdAt = 1L, updatedAt = 1L))
    }

    @After
    fun tearDown() {
        TABLES.forEach { store.dropTable(it) }
        database.close()
    }

    @Test
    fun aSavedMemoryNamesTheUserMessageItCameFrom() = runBlocking {
        val said = conversations.addMessage("chat", "user", "Remember the padlock is on the blue shed.")
        val reply = conversations.addMessage("chat", "assistant", "Saved.")

        val id = saveCore("the padlock is on the blue shed", 1, listOf(said, reply, "never-stored"))

        val source = database.memorySourceDao().getForCoreMemory(id).single()
        val sentAt = conversations.getMessagesOnce("chat").single { it.id == said }.timestamp
        assertEquals(listOf(said, "chat", sentAt), listOf(source.messageId, source.conversationId, source.saidAt))
        val row = core(id)!!
        assertEquals(sentAt, row.saidAt)
        assertEquals(MemoryOrigin.USER_STATED, row.origin)
        assertNull(row.lastConfirmedAt)
    }

    @Test
    fun deletingTheChatKeepsWhereACoreMemoryCameFromAndDropsItsSummaries() = runBlocking {
        val said = conversations.addMessage("chat", "user", "The padlock is on the blue shed.")
        val coreId = saveCore("the padlock is on the blue shed", 1, listOf(said))
        distil(listOf(said), "The padlock is on the blue shed." to vector(2))
        val summary = database.episodicMemoryDao().getAll().single()
        assertEquals(1, database.memorySourceDao().getForEpisodicMemory(summary.id).size)

        conversations.deleteConversation(database.conversationDao().getById("chat")!!)

        assertEquals(listOf("chat"), database.memorySourceDao().getForCoreMemory(coreId).map { it.conversationId })
        assertEquals(emptyList<Any>(), database.memorySourceDao().getForEpisodicMemory(summary.id))
    }

    @Test
    fun aSummaryNamesTheUserMessagesOfItsRunAndMarksThemDone() = runBlocking {
        val first = conversations.addMessage("chat", "user", "I keep bees.")
        val reply = conversations.addMessage("chat", "assistant", "Lovely.")
        val second = conversations.addMessage("chat", "user", "Two hives, both green.")
        val late = conversations.addMessage("chat", "user", "Sent while the run worked.")

        distil(listOf(first, reply, second), "The user keeps bees." to vector(1), "The hives are green." to vector(2))

        val summaries = database.episodicMemoryDao().getAll()
        assertEquals(2, summaries.size)
        summaries.forEach { summary ->
            assertEquals(MemoryOrigin.MODEL_EXTRACTED, summary.origin)
            assertEquals(setOf(first, second), database.memorySourceDao().getForEpisodicMemory(summary.id).map { it.messageId }.toSet())
        }
        val done = conversations.getMessagesOnce("chat").associate { it.id to it.distilledAt }
        assertEquals(mapOf(first to 42L, reply to 42L, second to 42L, late to null), done)
    }

    @Test
    fun aForgottenMessageIsNamedByNoMemoryThatStays() = runBlocking {
        val forgotten = conversations.addMessage("chat", "user", "My locker code is 0000.")
        val kept = conversations.addMessage("chat", "user", "I keep bees.")
        val command = conversations.addMessage("chat", "user", "Forget my locker code.")
        val id = saveCore("keeps bees", 1, listOf(forgotten, kept, command))

        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf(forgotten))
        conversations.markForgetCommand(listOf(command))

        assertEquals(listOf(kept), database.memorySourceDao().getForCoreMemory(id).map { it.messageId })
        // And a later save cannot link it again.
        val later = saveCore("has a locker", 2, listOf(forgotten))
        assertEquals(emptyList<Any>(), database.memorySourceDao().getForCoreMemory(later))
    }

    @Test
    fun deletingAMemoryDeletesWhatItReplacedInBothTablesButNotWhatReplacedIt() = runBlocking {
        val said = conversations.addMessage("chat", "user", "I live in Nelson.")
        val newest = saveCore("lives in Nelson", 1, listOf(said))
        val current = saveCore("lives in Napier", 2, listOf(said))
        val older = saveCore("lives in Timaru", 3, listOf(said))
        val oldest = memory.addEpisodicMemory("chat", "The user lives in Gore, Southland.", vector(4))
        val unrelated = saveCore("keeps bees", 5, listOf(said))
        replaced("core_memories", current, by = newest)
        replaced("core_memories", older, by = current)
        replaced("episodic_memories", oldest, by = older)

        memory.forgetMemoriesAndMessages(listOf(current), emptyList(), emptyList())

        assertEquals(setOf(newest, unrelated), database.coreMemoryDao().getAll().map { it.id }.toSet())
        assertEquals(emptyList<Any>(), database.episodicMemoryDao().getAll())
        listOf(current, older).forEach { assertEquals(emptyList<Any>(), database.memorySourceDao().getForCoreMemory(it)) }
        assertEquals(1, database.memorySourceDao().getForCoreMemory(newest).size)
        assertEquals(setOf(core(newest)!!.rowId, core(unrelated)!!.rowId), store.rowIds(CORE))
        assertEquals(emptySet<Long>(), store.rowIds(EPISODIC))
    }

    @Test
    fun aForgetTakesTheReplacedMemoriesTooAndEndsOnALoop() = runBlocking {
        val now = saveCore("lives in Nelson", 1)
        val before = saveCore("lives in Napier", 2)
        replaced("core_memories", before, by = now)
        replaced("core_memories", now, by = before)

        memory.forgetMemoriesAndMessages(listOf(now), emptyList(), emptyList())

        assertEquals(emptyList<Any>(), database.coreMemoryDao().getAll())
        assertEquals(emptySet<Long>(), store.rowIds(CORE))
    }

    /** #3116: what the Memory screen does. The fact is gone from the next summary, the index and recall; the chat keeps it. */
    @Test
    fun aMemoryDeletedWithTheMessagesItNamesLeavesNothingToBringItBack() = runBlocking {
        val said = conversations.addMessage("chat", "user", "I keep bees.")
        val other = conversations.addMessage("chat", "user", "I live in Napier.")
        val before = saveCore("keeps two hives", 1, listOf(said))
        val now = saveCore("keeps bees", 2)
        replaced("core_memories", before, by = now)

        val going = memory.memoriesToForget(listOf(now), emptyList())
        memory.forgetMemoriesAndMessages(listOf(now), emptyList(), going.flatMap { it.messageIds })

        assertEquals(setOf(now, before), going.map { it.id }.toSet())
        assertEquals(emptyList<Any>(), database.coreMemoryDao().getAll())
        assertEquals(listOf(other), database.messageDao().getModelFacingByConversation("chat").map { it.id })
        assertEquals(listOf(other), database.messageDao().getAllForEmbedding().map { it.id })
        assertEquals(listOf(said, other), conversations.getMessagesOnce("chat").map { it.id })
    }

    /** #3116: a summary that fits none of its messages is deleted alone. Its run is not read again, and a run under way is dropped. */
    @Test
    fun aSummaryDeletedAloneIsNotWrittenAgainFromTheSameRun() = runBlocking {
        val said = conversations.addMessage("chat", "user", "I keep bees.")
        val stamp = conversations.getMessagesOnce("chat").single().timestamp
        memory.storeDistillation("chat", listOf(said), memory.forgetEpoch(), listOf("The user likes insects." to vector(1)), stamp)
        val epochOfOtherRun = memory.forgetEpoch()

        memory.forgetMemoriesAndMessages(emptyList(), database.episodicMemoryDao().getAll().map { it.id }, emptyList())

        val since = database.conversationDao().getById("chat")!!.lastDistilledAt!!
        assertEquals(emptyList<Any>(), database.messageDao().getModelFacingByConversationSince("chat", since))
        assertFalse(memory.storeDistillation("chat", listOf(said), epochOfOtherRun, listOf("The user likes insects." to vector(1)), stamp))
        assertEquals(emptyList<Any>(), database.episodicMemoryDao().getAll())
    }

    /** The acceptance test of #1828: 100 closer, inactive near-duplicates take no place from the active memories. */
    @Test
    fun inactiveNearDuplicatesTakeNoTopPlaces() = runBlocking {
        val query = vector(0)
        val activeCore = (1..3).map { saveCore("active fact number $it", near = 0.05f * it) }
        val activeEpisodic = (1..3).map { addSummary("An active summary, number $it.", near = 0.05f * it) }
        repeat(100) { i ->
            val core = saveCore("old fact $i", near = 0.0001f * i)
            replaced("core_memories", core, by = activeCore[0], status = if (i % 2 == 0) "superseded" else "archived")
            val episodic = addSummary("An old summary, number $i.", near = 0.0001f * i)
            replaced("episodic_memories", episodic, by = activeEpisodic[0], status = if (i % 2 == 0) "superseded" else "archived")
        }

        val hits = memory.searchMemories(query, coreTopK = 3, episodicTopK = 3, identityTopK = 0, kiwiTopK = 0)

        assertEquals(activeCore, hits.filter { it.source == "core" }.sortedByDescending { it.score }.map { it.id })
        assertEquals(activeEpisodic, hits.filter { it.source == "episodic" }.sortedByDescending { it.score }.map { it.id })
        assertFalse(database.episodicMemoryDao().getByConversationIds(listOf("chat")).any { it.status != "active" })
    }

    @Test
    fun aModelSaveNamesOnlyTheMessageThatStatesTheFact() = runBlocking {
        val said = conversations.addMessage("chat", "user", "I live in Napier.")
        val request = conversations.addMessage("chat", "user", "Remember that.")
        suspend fun save(word: String, axis: Int) = memory.addCoreMemory(
            "lives in $word", "agent", vector(axis), origin = MemoryOrigin.MODEL_EXTRACTED,
            sourceMessageIds = listOf(said, request), statesFact = { word in it },
        )

        val stated = save("Napier", 1)
        val notStated = save("Nelson", 2)

        assertEquals(listOf(said), database.memorySourceDao().getForCoreMemory(stated).map { it.messageId })
        assertEquals(emptyList<Any>(), database.memorySourceDao().getForCoreMemory(notStated))
        assertNull(core(notStated)!!.saidAt)
    }

    @Test
    fun anEditDropsWhereTheOldTextCameFrom() = runBlocking {
        val said = conversations.addMessage("chat", "user", "I live in Napier.")
        distil(listOf(said), "The user lives in Napier." to vector(1))
        val summary = database.episodicMemoryDao().getAll().single().id
        val coreId = saveCore("lives in Napier", 2, listOf(said))

        memory.updateEpisodicMemory(summary, "The user lives in Nelson.", vector(1))
        memory.updateCoreMemory(coreId, "lives in Nelson")

        val episodic = database.episodicMemoryDao().getAll().single()
        val core = core(coreId)!!
        assertEquals(listOf(MemoryOrigin.USER_EDITED, MemoryOrigin.USER_EDITED), listOf(episodic.origin, core.origin))
        assertEquals(listOf(null, null), listOf(episodic.saidAt, core.saidAt))
        assertNotNull(episodic.lastConfirmedAt)
        assertNotNull(core.lastConfirmedAt)
        assertEquals(emptyList<Any>(), database.memorySourceDao().getForEpisodicMemory(summary))
        assertEquals(emptyList<Any>(), database.memorySourceDao().getForCoreMemory(coreId))
    }

    @Test
    fun savingTheSameTextAgainOnlyConfirmsIt() = runBlocking {
        val said = conversations.addMessage("chat", "user", "I live in Napier.")
        distil(listOf(said), "The user lives in Napier." to vector(1))
        val before = database.episodicMemoryDao().getAll().single()

        memory.updateEpisodicMemory(before.id, before.content, vector(1))

        val after = database.episodicMemoryDao().getAll().single()
        assertEquals(MemoryOrigin.USER_CONFIRMED, after.origin)
        assertEquals(before.saidAt, after.saidAt)
        assertEquals(listOf(said), database.memorySourceDao().getForEpisodicMemory(before.id).map { it.messageId })
    }

    private suspend fun core(id: String) = database.coreMemoryDao().getAll().singleOrNull { it.id == id }

    private suspend fun saveCore(text: String, axis: Int, sources: List<String> = emptyList()): String =
        memory.addCoreMemory(text, "agent", vector(axis), origin = MemoryOrigin.USER_STATED, sourceMessageIds = sources)

    private suspend fun saveCore(text: String, near: Float): String = memory.addCoreMemory(text, "agent", nearQuery(near))

    private suspend fun addSummary(text: String, near: Float): String = memory.addEpisodicMemory("chat", text, nearQuery(near))

    private suspend fun distil(messageIds: List<String>, vararg memories: Pair<String, FloatArray>) =
        memory.storeDistillation("chat", messageIds, memory.forgetEpoch(), memories.toList(), 42L)

    /** No writer sets these yet, so the test writes them as #1829 will. */
    private fun replaced(table: String, id: String, by: String, status: String = "superseded") =
        database.openHelper.writableDatabase.execSQL(
            "UPDATE $table SET status = ?, superseded_by = ? WHERE id = ?",
            arrayOf<Any?>(status, by, id),
        )

    private fun vector(axis: Int) = FloatArray(DIM).also { it[axis] = 1f }

    /** A vector whose distance from `vector(0)` grows with [offset]. */
    private fun nearQuery(offset: Float) = FloatArray(DIM).also { it[0] = 1f; it[1] = offset }

    private companion object {
        const val DIM = EmbeddingIndexMigration.DIMENSIONS
        const val CORE = EmbeddingIndexMigration.CORE_TABLE
        const val EPISODIC = EmbeddingIndexMigration.EPISODIC_TABLE
        val TABLES = listOf(EmbeddingIndexMigration.MESSAGE_TABLE, CORE, EPISODIC, EmbeddingIndexMigration.KIWI_TABLE)
    }
}
