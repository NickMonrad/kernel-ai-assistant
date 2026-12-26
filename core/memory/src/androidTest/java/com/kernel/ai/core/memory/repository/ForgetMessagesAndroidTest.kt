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
import com.kernel.ai.core.memory.entity.UserProfileEntity
import com.kernel.ai.core.memory.profile.ProfileRemovals
import com.kernel.ai.core.memory.profile.ProfileText
import com.kernel.ai.core.memory.profile.UserProfileYaml
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import com.kernel.ai.core.memory.vector.SqliteVecStore
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
    private lateinit var migration: EmbeddingIndexMigration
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
        migration = EmbeddingIndexMigration(
            embeddingEngine = unusedEmbeddingEngine,
            messageDao = database.messageDao(),
            messageEmbeddingDao = database.messageEmbeddingDao(),
            coreMemoryDao = database.coreMemoryDao(),
            episodicMemoryDao = database.episodicMemoryDao(),
            kiwiMemoryDao = database.kiwiMemoryDao(),
            chatSummaryDao = database.chatSummaryDao(),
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

    /** #3009: the profile is written first, so a later step that fails must bring the sentence back. */
    @Test
    fun aForgetThatFailsHalfwayKeepsTheProfileTheMemoryAndTheMessage() = runBlocking {
        val text = "I have a dog called Biscuit. I like jazz."
        val before = UserProfileEntity(profileText = text, updatedAt = 1L, structuredJson = UserProfileYaml(facts = listOf("dog Biscuit", "jazz")).toJson())
        database.userProfileDao().upsert(before)
        val message = conversations.addMessage("chat", "user", "My dog is called Biscuit.")
        val core = memory.addCoreMemory("Nick's dog is called Biscuit", "user", floatArrayOf())
        val sql = database.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER fail_mark BEFORE UPDATE OF forget_state ON messages BEGIN SELECT RAISE(ABORT, 'no'); END")
        val removals = ProfileRemovals.count()
        suspend fun forget() = memory.forgetMemoriesAndMessages(
            listOf(core), emptyList(), listOf(message),
            ForgetProfileEdit(text, ProfileText.sentences(text).take(1)) { it.copy(facts = listOf("jazz")) },
        )

        assertTrue(runCatching { forget() }.isFailure)

        assertEquals(before, database.userProfileDao().get())
        assertEquals(listOf(core), memory.getAllCoreMemories().map { it.id })
        assertNull(conversations.getMessagesOnce("chat").single().forgetState)
        assertEquals(removals, ProfileRemovals.count())

        // The same forget without the failure takes all three.
        sql.execSQL("DROP TRIGGER fail_mark")
        forget()
        val after = database.userProfileDao().get()!!
        assertEquals("I like jazz.", after.profileText)
        assertEquals(listOf("jazz"), UserProfileYaml.fromJson(after.structuredJson!!)?.facts)
        assertEquals(emptyList<String>(), memory.getAllCoreMemories().map { it.id })
        assertEquals("forgotten", conversations.getMessagesOnce("chat").single().forgetState)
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
    fun aReplySavedAfterAForgetThatRanDuringItsTurnIsMarkedAndNeverIndexed() = runBlocking {
        val atTurnStart = conversations.forgetCount()
        val fact = conversations.addMessage("chat", "user", "My dog is called Biscuit.")
        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf(fact))
        val late = conversations.addMessage("chat", "assistant", "Biscuit would love a run on the beach.")

        assertEquals(true, conversations.markIfForgotSince(late, atTurnStart))
        assertNull(database.messageEmbeddingDao().insertIfModelFacing(MessageEmbeddingEntity(messageId = late, conversationId = "chat")))
        assertEquals(emptyList<String>(), database.messageDao().getAllForEmbedding().map { it.id })

        // A turn that starts after the forget keeps its reply, also when a forget command was marked meanwhile.
        val next = conversations.forgetCount()
        val reply = conversations.addMessage("chat", "assistant", "It will be sunny at noon.")
        conversations.markForgetCommand(listOf(fact))
        assertEquals(false, conversations.markIfForgotSince(reply, next))
        assertEquals(listOf(reply), database.messageDao().getAllForEmbedding().map { it.id })
    }

    @Test
    fun aReplySavedAfterTheForgetReadTheMessagesIsMarkedAndNeverIndexed() = runBlocking {
        val fact = conversations.addMessage("chat", "user", "My dog is called Biscuit.")
        val atTurnStart = conversations.forgetCount()
        val late = ForgetState.whileForgetting {
            val read = memory.messagesForForgetMatching(excludeMessageId = null).map { it.id }
            val saved = conversations.addMessage("chat", "assistant", "Biscuit would love a run on the beach.")
            assertEquals(true, conversations.markIfForgotSince(saved, atTurnStart))
            memory.forgetMemoriesAndMessages(emptyList(), emptyList(), read)
            assertEquals(listOf(fact), read)
            saved
        }

        assertNull(database.messageEmbeddingDao().insertIfModelFacing(MessageEmbeddingEntity(messageId = late, conversationId = "chat")))
        assertEquals(emptyList<String>(), database.messageDao().getAllForEmbedding().map { it.id })
    }

    @Test
    fun indexingAnUnmarkedMessageWritesItsRow() = runBlocking {
        val id = conversations.addMessage("chat", "assistant", "Noted, you have a dog.")

        val rowId = database.messageEmbeddingDao().insertIfModelFacing(MessageEmbeddingEntity(messageId = id, conversationId = "chat"))

        assertNotNull(rowId)
    }

    /** #2988: left out of every index read and its row dropped, but still seen by the model and by forget matching. */
    @Test
    fun aMessageLeftOutByChatIsNeverIndexed() = runBlocking {
        val id = conversations.addMessage("chat", "assistant", "Torch is on.")
        val keep = conversations.addMessage("chat", "user", "I like tea.")
        database.messageEmbeddingDao().insert(MessageEmbeddingEntity(messageId = id, conversationId = "chat"))

        conversations.excludeFromIndex(listOf(id))

        assertNull(database.messageEmbeddingDao().getRowIdForMessage(id))
        assertNull(database.messageEmbeddingDao().insertIfModelFacing(MessageEmbeddingEntity(messageId = id, conversationId = "chat")))
        assertEquals(listOf(keep), database.messageDao().getAllForEmbedding().map { it.id })
        assertEquals(setOf(id, keep), database.messageDao().getAllModelFacing().map { it.id }.toSet())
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
    fun aRepeatedRequestCannotMatchItsOwnId() = runBlocking {
        conversations.addMessage("chat", "user", "My dog is called Biscuit.")
        val earlier = conversations.addMessage("chat", "user", "forget my dog's name")
        val request = conversations.addMessage("chat", "user", "forget my dog's name")

        val matchable = memory.messagesForForgetMatching(excludeMessageId = request).map { it.id }

        assertFalse(request in matchable)
        assertTrue(earlier in matchable)
        assertEquals(2, matchable.size)
    }

    @Test
    fun aDistillationIsDiscardedWhenASourceMessageWasForgotten() = runBlocking {
        val source = conversations.addMessage("chat", "user", "I'm allergic to nuts.")
        val epoch = memory.forgetEpoch()
        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf(source))

        val ran = memory.storeDistillation("chat", listOf(source), epoch, listOf("Nick is allergic to nuts." to floatArrayOf(0.1f)), 1L)

        assertFalse(ran)
        assertEquals(emptyList<String>(), episodicContents())
    }

    @Test
    fun aDistillationIsDiscardedWhenAMemoryWasForgottenDuringTheRun() = runBlocking {
        val source = conversations.addMessage("chat", "user", "I like tea.")
        val epoch = memory.forgetEpoch()
        // A forget that deletes a memory but marks no message still stops the run.
        memory.forgetMemoriesAndMessages(emptyList(), emptyList(), emptyList())

        val ran = memory.storeDistillation("chat", listOf(source), epoch, listOf("Nick likes tea." to floatArrayOf(0.1f)), 1L)

        assertFalse(ran)
        assertEquals(emptyList<String>(), episodicContents())
    }

    @Test
    fun aDistillationStoresAndStampsTheChatWhenNothingWasForgotten() = runBlocking {
        val source = conversations.addMessage("chat", "user", "I like tea.")

        val ran = memory.storeDistillation("chat", listOf(source), memory.forgetEpoch(), listOf("Nick likes tea." to floatArrayOf(0.1f)), 42L)

        assertTrue(ran)
        assertEquals(listOf("Nick likes tea."), episodicContents())
        assertEquals(42L, database.conversationDao().getById("chat")?.lastDistilledAt)
    }

    @Test
    fun aStoreWithARebuildAndTheRealAddPathFinishesWithinATimeout(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = conversations.addMessage("chat", "user", "I like tea.")
        val engine = PausingEmbeddingEngine()
        val pausedMigration = EmbeddingIndexMigration(
            embeddingEngine = engine,
            vectorStore = store,
            messageDao = database.messageDao(),
            messageEmbeddingDao = database.messageEmbeddingDao(),
            coreMemoryDao = database.coreMemoryDao(),
            episodicMemoryDao = database.episodicMemoryDao(),
            kiwiMemoryDao = database.kiwiMemoryDao(),
            chatSummaryDao = database.chatSummaryDao(),
            modelPreferences = ModelPreferences(context),
            context = context,
        )
        val pausedMemory = MemoryRepositoryImpl(
            database.episodicMemoryDao(),
            database.coreMemoryDao(),
            database.kiwiMemoryDao(),
            pausedMigration,
            store,
            database,
            database.messageDao(),
            database.messageEmbeddingDao(),
        )
        // A stale identity makes the rebuild run. The engine pauses inside it, holding the index lock, so the store and
        // the real add path are called while a rebuild is in progress.
        ModelPreferences(context).setEmbeddingIndexIdentity("stale-for-test")
        withTimeout(30_000) {
            // awaitRepair runs the rebuild in the foreground and holds the index lock, as the paused case needs (#2940).
            val rebuild = async(Dispatchers.Default) { runCatching { pausedMigration.awaitRepair() } }
            engine.paused.await()
            val vector = FloatArray(EmbeddingIndexMigration.DIMENSIONS).also { it[0] = 1f }
            val storing = async(Dispatchers.Default) {
                pausedMemory.storeDistillation("chat", listOf(source), pausedMemory.forgetEpoch(), listOf("Nick likes tea." to vector), 1L)
            }
            val adding = async(Dispatchers.Default) { pausedMemory.addEpisodicMemory("chat", "Nick drinks tea daily.", vector) }
            // Released after the store and add calls have had time to start and block. On the old store code the store
            // holds the transaction while it waits for the index lock, and the paused rebuild then needs the database.
            delay(1_000)
            engine.release.complete(Unit)
            awaitAll(rebuild, storing, adding)
        }
    }

    /** #2954: a forget deletes the summary row and its vector, and keeps the chat's other summaries and lastDistilledAt. */
    @Test
    fun aForgetRemovesASummaryRowAndItsVectorAndKeepsTheChatsOtherSummaries() = runBlocking {
        val source = conversations.addMessage("chat", "user", "My fish is called Bubbles.")
        val dim = EmbeddingIndexMigration.DIMENSIONS
        val fishVector = FloatArray(dim).also { it[3] = 1f }
        val teaVector = FloatArray(dim).also { it[9] = 1f }
        memory.storeDistillation(
            "chat",
            listOf(source),
            memory.forgetEpoch(),
            listOf("The user has a fish named Bubbles." to fishVector, "The user likes tea." to teaVector),
            42L,
        )
        val rows = database.episodicMemoryDao().getAll()
        val fish = rows.single { it.content.contains("Bubbles") }
        val tea = rows.single { it.content.contains("tea") }
        assertTrue(store.search("episodic_memories_vec", fishVector, 5).any { it.rowId == fish.rowId })

        memory.forgetMemoriesAndMessages(emptyList(), listOf(fish.id), listOf(source))

        assertEquals(listOf("The user likes tea."), episodicContents())
        assertFalse(store.search("episodic_memories_vec", fishVector, 5).any { it.rowId == fish.rowId })
        assertTrue(store.search("episodic_memories_vec", teaVector, 5).any { it.rowId == tea.rowId })
        assertEquals(42L, database.conversationDao().getById("chat")?.lastDistilledAt)
    }

    private suspend fun episodicContents(): List<String> =
        database.episodicMemoryDao().getAll().map { it.content }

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

    /** Returns right-sized vectors. The second call (the first message to rebuild) pauses until [release]. */
    private class PausingEmbeddingEngine : EmbeddingEngine {
        override val dimensions: Int = EmbeddingIndexMigration.DIMENSIONS
        val paused = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        private val calls = AtomicInteger()

        override suspend fun embedQuery(text: String): FloatArray = vector()

        override suspend fun embedDocument(text: String): FloatArray {
            if (calls.incrementAndGet() == 2) {
                paused.complete(Unit)
                release.await()
            }
            return vector()
        }

        override fun close() = Unit

        private fun vector() = FloatArray(EmbeddingIndexMigration.DIMENSIONS).also { it[0] = 1f }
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
