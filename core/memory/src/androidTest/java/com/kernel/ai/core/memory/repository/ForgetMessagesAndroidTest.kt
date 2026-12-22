package com.kernel.ai.core.memory.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.prefs.ModelPreferences
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.MessageEmbeddingEntity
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

/**
 * #2939: forgetting marks messages in the same Room transaction as the memory deletes. Marked messages stay visible to the
 * chat (UI reads) but are gone from every model-facing read. Real in-memory Room and a real [SqliteVecStore].
 */
@RunWith(AndroidJUnit4::class)
class ForgetMessagesAndroidTest {
    private lateinit var database: KernelDatabase
    private lateinit var store: SqliteVecStore
    private lateinit var memory: MemoryRepositoryImpl
    private lateinit var conversations: ConversationRepository
    private val messageTable = EmbeddingIndexMigration.MESSAGE_TABLE

    @Before
    fun setUp(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, KernelDatabase::class.java).allowMainThreadQueries().build()
        store = SqliteVecStore(context)
        store.dropTable(messageTable)
        store.dropTable("core_memories_vec")
        store.dropTable("episodic_memories_vec")
        val prefs = ModelPreferences(context)
        prefs.setEmbeddingIndexIdentity(EmbeddingIndexMigration.INDEX_IDENTITY)
        val migration = EmbeddingIndexMigration(
            embeddingEngine = unusedEmbeddingEngine,
            messageDao = database.messageDao(),
            messageEmbeddingDao = database.messageEmbeddingDao(),
            coreMemoryDao = database.coreMemoryDao(),
            episodicMemoryDao = database.episodicMemoryDao(),
            kiwiMemoryDao = database.kiwiMemoryDao(),
            vectorStore = store,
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
        database.conversationDao().insert(ConversationEntity(id = "chat", title = "Dog", createdAt = 1L, updatedAt = 1L))
    }

    @After
    fun tearDown() {
        store.dropTable(messageTable)
        store.dropTable("core_memories_vec")
        store.dropTable("episodic_memories_vec")
        database.close()
    }

    @Test
    fun forgetMarksMessageDropsItsEmbeddingAndKeepsItVisible() = runBlocking {
        val id = conversations.addMessage("chat", "user", "My dog is called Biscuit.")
        database.messageEmbeddingDao().insert(MessageEmbeddingEntity(messageId = id, conversationId = "chat"))

        memory.forgetMemoriesAndMessages(coreIds = emptyList(), episodicIds = emptyList(), messageIds = listOf(id))

        // Visible to the chat, marked in the store.
        val visible = conversations.getMessagesOnce("chat").single { it.id == id }
        assertEquals("forgotten", visible.forgetState)
        // Gone from every model-facing read.
        assertNull(database.messageEmbeddingDao().getRowIdForMessage(id))
        assertEquals(emptyList<String>(), database.messageDao().getModelFacingByConversation("chat").map { it.id })
        assertEquals(emptyList<String>(), database.messageDao().getModelFacingByIds(listOf(id)).map { it.id })
        assertEquals(emptyList<String>(), database.messageDao().getAllForEmbedding().map { it.id })
    }

    @Test
    fun indexingAMarkedMessageWritesNoRow() = runBlocking {
        val id = conversations.addMessage("chat", "assistant", "Forgotten: my dog is called Biscuit.")
        conversations.markForgetCommand(listOf(id))

        val rowId = database.messageEmbeddingDao().insertIfModelFacing(MessageEmbeddingEntity(messageId = id, conversationId = "chat"))

        assertNull(rowId)
        assertNull(database.messageEmbeddingDao().getRowIdForMessage(id))
    }

    @Test
    fun indexingAnUnmarkedMessageWritesItsRow() = runBlocking {
        val id = conversations.addMessage("chat", "assistant", "Noted, you have a dog.")

        val rowId = database.messageEmbeddingDao().insertIfModelFacing(MessageEmbeddingEntity(messageId = id, conversationId = "chat"))

        assertNotNull(rowId)
    }

    @Test
    fun factsWithForgetInThemStayReplayableIndexedAndDistillable() = runBlocking {
        val phrases = listOf("Don't forget I'm allergic to nuts", "I always forget my keys", "never forget Mum's birthday is 5 May")
        val ids = phrases.map { conversations.addMessage("chat", "user", it) }

        val stored = conversations.getMessagesOnce("chat").filter { it.id in ids }
        assertEquals(listOf(null, null, null), stored.map { it.forgetState })
        // Replay and distillation read the model-facing query; indexing reads the guarded insert.
        assertEquals(ids.toSet(), database.messageDao().getModelFacingByConversation("chat").map { it.id }.filter { it in ids }.toSet())
        ids.forEach { id ->
            assertNotNull(database.messageEmbeddingDao().insertIfModelFacing(MessageEmbeddingEntity(messageId = id, conversationId = "chat")))
        }
    }

    @Test
    fun aHandledForgetTurnIsMarkedAndNeverModelFacing() = runBlocking {
        val request = conversations.addMessage("chat", "user", "forget that my dog is called Biscuit")
        val reply = conversations.addMessage("chat", "assistant", "Forgotten: my dog is called Biscuit.")
        val keep = conversations.addMessage("chat", "user", "I like tea")

        conversations.markForgetCommand(listOf(request, reply))

        val stored = conversations.getMessagesOnce("chat").associateBy { it.id }
        assertEquals("command", stored.getValue(request).forgetState)
        assertEquals("command", stored.getValue(reply).forgetState)
        assertNull(stored.getValue(keep).forgetState)
        val modelFacing = database.messageDao().getModelFacingByConversation("chat").map { it.id }
        assertEquals(listOf(keep), modelFacing)
        assertNull(database.messageEmbeddingDao().insertIfModelFacing(MessageEmbeddingEntity(messageId = request, conversationId = "chat")))
    }

    @Test
    fun theNewestUserMessageIsTheRequestAndNeverMatchesItself() = runBlocking {
        conversations.addMessage("chat", "user", "My dog is called Biscuit.")
        val request = conversations.addMessage("chat", "user", "forget my dog's name")

        val matchable = memory.messagesForForgetMatching().map { it.id }

        assertFalse(request in matchable)
        assertEquals(1, matchable.size)
    }

    @Test
    fun aDistillationIsDiscardedWhenASourceMessageWasForgotten() = runBlocking {
        val source = conversations.addMessage("chat", "user", "I'm allergic to nuts.")
        val epoch = memory.forgetEpoch()
        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf(source))
        // The run read the message before the forget; its store must not run.
        var stored = false

        val ran = memory.storeDistillation("chat", listOf(source), epoch) { stored = true }

        assertFalse(ran)
        assertFalse(stored)
    }

    @Test
    fun aDistillationIsDiscardedWhenAMemoryWasForgottenDuringTheRun() = runBlocking {
        val source = conversations.addMessage("chat", "user", "I like tea.")
        val epoch = memory.forgetEpoch()
        // A forget that deletes a memory but marks no message still stops the run.
        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), emptyList())
        var stored = false

        val ran = memory.storeDistillation("chat", listOf(source), epoch) { stored = true }

        assertFalse(ran)
        assertFalse(stored)
    }

    @Test
    fun aDistillationStoresWhenNothingWasForgotten() = runBlocking {
        val source = conversations.addMessage("chat", "user", "I like tea.")
        var stored = false

        val ran = memory.storeDistillation("chat", listOf(source), memory.forgetEpoch()) { stored = true }

        assertTrue(ran)
        assertTrue(stored)
    }

    @Test
    fun aMessageIndexedBeforeItIsMarkedLosesRowAndVector() = runBlocking {
        val id = conversations.addMessage("chat", "user", "forget my dog is called Biscuit")
        store.createTable(messageTable, EmbeddingIndexMigration.DIMENSIONS)
        val rowId = database.messageEmbeddingDao().insert(MessageEmbeddingEntity(messageId = id, conversationId = "chat"))
        val vector = FloatArray(EmbeddingIndexMigration.DIMENSIONS).also { it[7] = 1f }
        store.upsert(messageTable, rowId, vector)
        assertTrue(store.search(messageTable, vector, 5).any { it.rowId == rowId })

        conversations.markForgetCommand(listOf(id))

        assertNull(database.messageEmbeddingDao().getRowIdForMessage(id))
        assertFalse(store.search(messageTable, vector, 5).any { it.rowId == rowId })
    }

    private companion object {
        val unusedEmbeddingEngine = object : EmbeddingEngine {
            override val dimensions: Int = EmbeddingIndexMigration.DIMENSIONS
            override suspend fun embedQuery(text: String): FloatArray = error("not used in this test")
            override suspend fun embedDocument(text: String): FloatArray = error("not used in this test")
            override fun close() = Unit
        }
    }
}
