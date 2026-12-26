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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** #2960: an undo that fails halfway changes nothing, and can be tried again. Real transactions; see ForgetUndoTest for the rest. */
@RunWith(AndroidJUnit4::class)
class ForgetUndoAndroidTest {
    private lateinit var database: KernelDatabase
    private lateinit var store: SqliteVecStore
    private lateinit var memory: MemoryRepositoryImpl
    private lateinit var conversations: ConversationRepository
    private val tables = listOf(EmbeddingIndexMigration.MESSAGE_TABLE, EmbeddingIndexMigration.CORE_TABLE, EmbeddingIndexMigration.EPISODIC_TABLE)

    @Before
    fun setUp(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, KernelDatabase::class.java).allowMainThreadQueries().build()
        store = SqliteVecStore(context)
        tables.forEach(store::dropTable)
        val prefs = ModelPreferences(context)
        prefs.setEmbeddingIndexIdentity(EmbeddingIndexMigration.INDEX_IDENTITY)
        val migration = EmbeddingIndexMigration(
            embeddingEngine = object : EmbeddingEngine {
                override val dimensions = EmbeddingIndexMigration.DIMENSIONS
                override suspend fun embedQuery(text: String) = floatArrayOf()
                override suspend fun embedDocument(text: String) = floatArrayOf()
                override fun close() = Unit
            },
            messageDao = database.messageDao(), messageEmbeddingDao = database.messageEmbeddingDao(), coreMemoryDao = database.coreMemoryDao(),
            episodicMemoryDao = database.episodicMemoryDao(), kiwiMemoryDao = database.kiwiMemoryDao(), vectorStore = store,
            chatSummaryDao = database.chatSummaryDao(), modelPreferences = prefs, context = context,
        )
        memory = MemoryRepositoryImpl(
            database.episodicMemoryDao(), database.coreMemoryDao(), database.kiwiMemoryDao(), migration, store, database,
            database.messageDao(), database.messageEmbeddingDao(),
        )
        conversations = ConversationRepository(
            database, database.conversationDao(), database.messageDao(), database.messageEmbeddingDao(), database.episodicMemoryDao(), store,
        )
        database.conversationDao().insert(ConversationEntity(id = "chat", title = "Dog", createdAt = 1L, updatedAt = 1L))
    }

    @After
    fun tearDown() {
        ForgetUndo.clear()
        tables.forEach(store::dropTable)
        database.close()
    }

    @Test
    fun anUndoThatFailsHalfwayChangesNothingAndCanBeTriedAgain() = runBlocking {
        val message = conversations.addMessage("chat", "user", "My dog is called Biscuit.")
        val core = memory.addCoreMemory("Nick's dog is called Biscuit", "user", floatArrayOf())
        memory.forgetMemoriesAndMessages(listOf(core), emptyList(), listOf(message), undo = ForgetUndoNote(setOf(core)))
        val sql = database.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER fail_unmark BEFORE UPDATE OF forget_state ON messages BEGIN SELECT RAISE(ABORT, 'no'); END")

        assertTrue(runCatching { memory.undoForget() }.isFailure)

        assertEquals(emptyList<String>(), memory.getAllCoreMemories().map { it.id })
        assertEquals("forgotten", conversations.getMessagesOnce("chat").single().forgetState)

        sql.execSQL("DROP TRIGGER fail_unmark")
        assertEquals(listOf("Nick's dog is called Biscuit"), memory.undoForget()?.memories)
        assertEquals(listOf(core), memory.getAllCoreMemories().map { it.id })
        assertNull(conversations.getMessagesOnce("chat").single().forgetState)
    }

    @Test
    fun aDeleteOfTheMessagesThatFailsHalfwayDeletesNothingAndCanBeTriedAgain() = runBlocking {
        val messages = listOf("My dog is called Biscuit.", "Biscuit is a good dog.").map { conversations.addMessage("chat", "user", it) }
        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), messages, undo = ForgetUndoNote(emptySet(), messagesToDelete = messages.toSet()))
        ForgetUndo.repliedWith("reply")
        val sql = database.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER fail_delete BEFORE DELETE ON messages WHEN OLD.id = '${messages[1]}' BEGIN SELECT RAISE(ABORT, 'no'); END")

        assertTrue(runCatching { memory.deleteHiddenMessages("reply", messages, emptyList()) }.isFailure)
        assertEquals(messages.toSet(), conversations.getMessagesOnce("chat").map { it.id }.toSet())

        sql.execSQL("DROP TRIGGER fail_delete")
        assertEquals(2, memory.deleteHiddenMessages("reply", messages, emptyList())?.count)
        assertEquals(emptyList<String>(), conversations.getMessagesOnce("chat").map { it.id })
    }

    @Test
    fun aForgetThatFailsHoldsNothing() = runBlocking {
        val message = conversations.addMessage("chat", "user", "My dog is called Biscuit.")
        val sql = database.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER fail_mark BEFORE UPDATE OF forget_state ON messages BEGIN SELECT RAISE(ABORT, 'no'); END")

        assertTrue(runCatching { memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf(message), undo = ForgetUndoNote(emptySet())) }.isFailure)

        assertNull(memory.undoForget())
    }
}
