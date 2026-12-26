package com.kernel.ai.core.memory.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.prefs.ModelPreferences
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.entity.ChatSummaryEntity
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import com.kernel.ai.core.memory.vector.SqliteVecStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** #2881: chat summaries with real transactions and the real vector store. ChatSummaryRepositoryTest has the rest. No model is loaded. */
@RunWith(AndroidJUnit4::class)
class ChatSummaryAndroidTest {
    private lateinit var database: KernelDatabase
    private lateinit var store: SqliteVecStore
    private lateinit var index: EmbeddingIndexMigration
    private lateinit var memory: MemoryRepositoryImpl
    private lateinit var conversations: ConversationRepository
    private lateinit var summaries: ChatSummaryRepository
    private val summaryTable = EmbeddingIndexMigration.CHAT_SUMMARY_TABLE
    private val tables = listOf(EmbeddingIndexMigration.MESSAGE_TABLE, EmbeddingIndexMigration.CORE_TABLE, EmbeddingIndexMigration.EPISODIC_TABLE, summaryTable)

    @Before
    fun setUp(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, KernelDatabase::class.java).allowMainThreadQueries().build()
        store = SqliteVecStore(context)
        tables.forEach(store::dropTable)
        val prefs = ModelPreferences(context)
        prefs.setEmbeddingIndexIdentity(EmbeddingIndexMigration.INDEX_IDENTITY)
        index = EmbeddingIndexMigration(
            embeddingEngine = object : EmbeddingEngine {
                override val dimensions = EmbeddingIndexMigration.DIMENSIONS
                override suspend fun embedQuery(text: String) = vector(0)
                override suspend fun embedDocument(text: String) = vector(text.length)
                override fun close() = Unit
            },
            messageDao = database.messageDao(), messageEmbeddingDao = database.messageEmbeddingDao(), coreMemoryDao = database.coreMemoryDao(),
            episodicMemoryDao = database.episodicMemoryDao(), kiwiMemoryDao = database.kiwiMemoryDao(), chatSummaryDao = database.chatSummaryDao(),
            vectorStore = store, modelPreferences = prefs, context = context,
        )
        memory = MemoryRepositoryImpl(
            database.episodicMemoryDao(), database.coreMemoryDao(), database.kiwiMemoryDao(), index, store, database,
            database.messageDao(), database.messageEmbeddingDao(),
        )
        conversations = ConversationRepository(
            database, database.conversationDao(), database.messageDao(), database.messageEmbeddingDao(), database.episodicMemoryDao(), store,
        )
        summaries = ChatSummaryRepository(database, memory, index, store)
        for (chat in listOf("a", "b")) {
            database.conversationDao().insert(ConversationEntity(id = chat, title = chat, createdAt = 1L, updatedAt = 1L))
            for (i in 1..2) {
                database.messageDao().insert(
                    MessageEntity(id = "$chat$i", conversationId = chat, role = if (i == 1) "user" else "assistant", content = "text", thinkingText = null, timestamp = i.toLong()),
                )
            }
        }
    }

    @After
    fun tearDown() = runBlocking {
        index.awaitRepair()
        ForgetUndo.clear()
        tables.forEach(store::dropTable)
        database.close()
    }

    @Test
    fun aSummaryIsStoredWithItsVectorAndReplacedByTheNext() = runBlocking {
        val first = summarise("a", "a1", "one")
        val second = summarise("a", "a2", "second")

        assertEquals(listOf(second.rowId), database.chatSummaryDao().getAllRowIds())
        assertEquals(setOf(second.rowId), store.rowIds(summaryTable))
        assertTrue(second.rowId > first.rowId)
        assertEquals(listOf(second.rowId), store.searchInRowIds(summaryTable, vector(6), 1, listOf(second.rowId, second.rowId)).map { it.rowId })
    }

    @Test
    fun aForgetRemovesEverySummaryAndAChatDeleteOnlyItsOwn() = runBlocking {
        summarise("a", "a2", "about a")
        val b = summarise("b", "b2", "about b")
        conversations.deleteConversation(database.conversationDao().getById("a")!!)
        assertEquals(setOf(b.rowId), store.rowIds(summaryTable))
        assertNotNull(summaries.current("b"))

        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf("b1"), undo = ForgetUndoNote(emptySet()))
        assertNotNull(memory.undoForget())
        assertNull(summaries.current("b"))
        assertEquals(emptySet<Long>(), store.rowIds(summaryTable))
    }

    @Test
    fun aForgetOrASaveThatFailsHalfwayKeepsTheSummaryInUse() = runBlocking {
        val kept = summarise("a", "a1", "one")
        val sql = database.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER fail_mark BEFORE UPDATE OF forget_state ON messages BEGIN SELECT RAISE(ABORT, 'no'); END")
        sql.execSQL("CREATE TRIGGER fail_save BEFORE INSERT ON chat_summaries BEGIN SELECT RAISE(ABORT, 'no'); END")

        assertTrue(runCatching { memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf("a1")) }.isFailure)
        assertTrue(runCatching { summaries.store(summaries.readSource("a", "a2")!!, "two", 1) }.isFailure)

        assertEquals(kept.rowId, summaries.current("a")?.rowId)
        assertEquals(setOf(kept.rowId), store.rowIds(summaryTable))
    }

    private suspend fun summarise(chat: String, through: String, text: String): ChatSummaryEntity =
        summaries.store(summaries.readSource(chat, through)!!, text, 1)!!.also { assertTrue(index.awaitRepair()) }

    private fun vector(at: Int) = FloatArray(EmbeddingIndexMigration.DIMENSIONS).also { it[at] = 1f }
}
