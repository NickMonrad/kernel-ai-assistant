package com.kernel.ai.core.memory.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.turn.INTERRUPTED_TURN_NOTICE
import com.kernel.ai.core.memory.turn.LiveTurnRegistry
import com.kernel.ai.core.memory.vector.VectorSearchResult
import com.kernel.ai.core.memory.vector.VectorStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real Room, in-memory. A turn is live only while [LiveTurnRegistry] holds it, so a marker whose turn is not
 * registered stands for a turn cut off by process death (#2389).
 */
@RunWith(AndroidJUnit4::class)
class ConversationPendingReplyAndroidTest {
    private lateinit var database: KernelDatabase
    private lateinit var repository: ConversationRepository

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), KernelDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = ConversationRepository(
            db = database,
            conversationDao = database.conversationDao(),
            messageDao = database.messageDao(),
            embeddingDao = database.messageEmbeddingDao(),
            vectorStore = NoOpVectorStore,
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `turn killed mid-reply restores one notice in a later process`() = runBlocking {
        val convId = repository.createConversation()
        repository.addUserMessageMarkingPending(convId, "What is the capital?", PROCESS_ONE)

        assertTrue(repository.recoverInterruptedTurn(convId))

        val messages = repository.getMessagesOnce(convId)
        assertEquals(listOf("user", "assistant"), messages.map { it.role })
        assertEquals(INTERRUPTED_TURN_NOTICE, messages.last().content)
        assertNull(database.conversationDao().getById(convId)!!.pendingReplyUserMsgId)
    }

    @Test
    fun `a second restore does not add another notice`() = runBlocking {
        val convId = repository.createConversation()
        repository.addUserMessageMarkingPending(convId, "What is the capital?", PROCESS_ONE)
        repository.recoverInterruptedTurn(convId)

        assertFalse(repository.recoverInterruptedTurn(convId))

        assertEquals(2, repository.getMessagesOnce(convId).size)
    }

    @Test
    fun `marker from a turn still running in this process is left alone`() = runBlocking {
        val convId = repository.createConversation()
        val userMsgId = repository.addUserMessageMarkingPending(convId, "What is the capital?", PROCESS_ONE)
        LiveTurnRegistry.turnStarted(userMsgId)
        try {
            assertFalse(repository.recoverInterruptedTurn(convId))

            assertEquals(1, repository.getMessagesOnce(convId).size)
            assertEquals(userMsgId, database.conversationDao().getById(convId)!!.pendingReplyUserMsgId)
        } finally {
            LiveTurnRegistry.turnEnded(userMsgId)
        }
    }

    @Test
    fun `marker from a turn this process has stopped running is reported`() = runBlocking {
        val convId = repository.createConversation()
        val userMsgId = repository.addUserMessageMarkingPending(convId, "What is the capital?", PROCESS_ONE)
        LiveTurnRegistry.turnStarted(userMsgId)
        LiveTurnRegistry.turnEnded(userMsgId)

        assertTrue(repository.recoverInterruptedTurn(convId))

        assertEquals(INTERRUPTED_TURN_NOTICE, repository.getMessagesOnce(convId).last().content)
        assertNull(database.conversationDao().getById(convId)!!.pendingReplyUserMsgId)
    }

    @Test
    fun `completed turn clears its marker so a later process shows no notice`() = runBlocking {
        val convId = repository.createConversation()
        val userMsgId = repository.addUserMessageMarkingPending(convId, "What is the capital?", PROCESS_ONE)
        repository.addMessage(convId, "assistant", "Wellington.")
        repository.clearPendingReply(convId, userMsgId)

        assertFalse(repository.recoverInterruptedTurn(convId))

        assertEquals("Wellington.", repository.getMessagesOnce(convId).last().content)
    }

    @Test
    fun `failed or cancelled turn clears its marker so a later process shows no notice`() = runBlocking {
        val convId = repository.createConversation()
        val userMsgId = repository.addUserMessageMarkingPending(convId, "What is the capital?", PROCESS_ONE)
        repository.clearPendingReply(convId, userMsgId)

        assertFalse(repository.recoverInterruptedTurn(convId))

        assertEquals(1, repository.getMessagesOnce(convId).size)
    }

    @Test
    fun `clearing an older turn does not clear a newer marker`() = runBlocking {
        val convId = repository.createConversation()
        val olderMsgId = repository.addUserMessageMarkingPending(convId, "First", PROCESS_ONE)
        val newerMsgId = repository.addUserMessageMarkingPending(convId, "Second", PROCESS_ONE)

        repository.clearPendingReply(convId, olderMsgId)

        assertEquals(newerMsgId, database.conversationDao().getById(convId)!!.pendingReplyUserMsgId)
    }

    @Test
    fun `marker whose user message is no longer last is not reported as interrupted`() = runBlocking {
        val convId = repository.createConversation()
        repository.addUserMessageMarkingPending(convId, "What is the capital?", PROCESS_ONE)
        repository.addMessage(convId, "assistant", "Wellington.")

        assertFalse(repository.recoverInterruptedTurn(convId))

        assertEquals(2, repository.getMessagesOnce(convId).size)
    }

    /** Messages here are never embedded, so the vector index is not touched. */
    private object NoOpVectorStore : VectorStore {
        override fun createTable(tableName: String, dimensions: Int) = Unit
        override fun upsert(tableName: String, rowId: Long, embedding: FloatArray) = Unit
        override fun delete(tableName: String, rowId: Long) = Unit
        override fun search(tableName: String, query: FloatArray, k: Int): List<VectorSearchResult> = emptyList()
        override fun dropTable(tableName: String) = Unit
    }

    private companion object {
        const val PROCESS_ONE = "process-one"
    }
}
