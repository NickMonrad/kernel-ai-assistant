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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
        conversations.markForgetCommand(id)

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
    fun forgetRequestIsSavedAsCommandAndNeverModelFacing() = runBlocking {
        val id = conversations.addMessage("chat", "user", "forget that my dog is called Biscuit")
        val other = conversations.addMessage("chat", "user", "I always forget my keys")

        val modelFacing = database.messageDao().getModelFacingByConversation("chat").map { it.id }
        assertEquals("command", conversations.getMessagesOnce("chat").single { it.id == id }.forgetState)
        assertEquals(true, modelFacing.contains(other))
        assertEquals(false, modelFacing.contains(id))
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
