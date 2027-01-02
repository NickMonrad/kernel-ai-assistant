package com.kernel.ai.core.memory.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.turn.INTERRUPTED_TURN_NOTICE
import com.kernel.ai.core.memory.turn.LiveTurnRegistry
import com.kernel.ai.core.memory.vector.VectorSearchResult
import com.kernel.ai.core.memory.vector.VectorStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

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
            episodicDao = database.episodicMemoryDao(),
            vectorStore = NoOpVectorStore,
        )
    }

    @After
    fun tearDown() {
        startedTurns.forEach { LiveTurnRegistry.turnEnded(it) }
        database.close()
    }

    /** Turns this test started, unregistered in teardown so the process-wide registry does not leak between tests. */
    private val startedTurns = mutableListOf<String>()

    /** Starts a turn in this process: its user message and marker are saved, and the turn is live. */
    private suspend fun startTurn(convId: String, text: String): String {
        val userMsgId = UUID.randomUUID().toString()
        repository.addUserMessageMarkingPending(convId, userMsgId, text, PROCESS_ONE)
        startedTurns += userMsgId
        return userMsgId
    }

    /** Stands for process death: the turn is no longer running, so its marker is a cut-off turn. */
    private fun processDied(userMsgId: String) = LiveTurnRegistry.turnEnded(userMsgId)

    @Test
    fun `turn killed mid-reply restores one notice in a later process`() = runBlocking {
        val convId = repository.createConversation()
        val userMsgId = startTurn(convId, "What is the capital?")
        processDied(userMsgId)

        assertEquals(RecoveredTurn(sameProcess = false), repository.recoverInterruptedTurn(convId, PROCESS_TWO))

        val messages = repository.getMessagesOnce(convId)
        assertEquals(listOf("user", "assistant"), messages.map { it.role })
        assertEquals(INTERRUPTED_TURN_NOTICE, messages.last().content)
        assertNull(database.conversationDao().getById(convId)!!.pendingReplyUserMsgId)
    }

    @Test
    fun `a second restore does not add another notice`() = runBlocking {
        val convId = repository.createConversation()
        val userMsgId = startTurn(convId, "What is the capital?")
        processDied(userMsgId)
        repository.recoverInterruptedTurn(convId, PROCESS_ONE)

        assertNull(repository.recoverInterruptedTurn(convId, PROCESS_ONE))

        assertEquals(2, repository.getMessagesOnce(convId).size)
    }

    @Test
    fun `marker from a turn still running in this process is left alone`() = runBlocking {
        val convId = repository.createConversation()
        val userMsgId = startTurn(convId, "What is the capital?")
        try {
            assertNull(repository.recoverInterruptedTurn(convId, PROCESS_ONE))

            assertEquals(1, repository.getMessagesOnce(convId).size)
            assertEquals(userMsgId, database.conversationDao().getById(convId)!!.pendingReplyUserMsgId)
        } finally {
            LiveTurnRegistry.turnEnded(userMsgId)
        }
    }

    @Test
    fun `marker from a turn this process has stopped running is reported`() = runBlocking {
        val convId = repository.createConversation()
        val userMsgId = startTurn(convId, "What is the capital?")
        LiveTurnRegistry.turnEnded(userMsgId)

        assertEquals(RecoveredTurn(sameProcess = true), repository.recoverInterruptedTurn(convId, PROCESS_ONE))

        assertEquals(INTERRUPTED_TURN_NOTICE, repository.getMessagesOnce(convId).last().content)
        assertNull(database.conversationDao().getById(convId)!!.pendingReplyUserMsgId)
    }

    @Test
    fun `marker written by another process is reported as not from this process`() = runBlocking {
        val convId = repository.createConversation()
        val userMsgId = startTurn(convId, "What is the capital?")
        processDied(userMsgId)

        assertEquals(RecoveredTurn(sameProcess = false), repository.recoverInterruptedTurn(convId, PROCESS_TWO))
    }

    @Test
    fun `interrupted turn is found last when an earlier reply shares its timestamp`() = runBlocking {
        val convId = repository.createConversation()
        val timestamp = 1_000L
        database.messageDao().insert(
            MessageEntity(id = "reply", conversationId = convId, role = "assistant", content = "Wellington.", thinkingText = null, timestamp = timestamp),
        )
        database.messageDao().insert(
            MessageEntity(id = "question", conversationId = convId, role = "user", content = "And the next?", thinkingText = null, timestamp = timestamp),
        )
        database.conversationDao().setPendingReply(convId, "question", PROCESS_ONE)

        assertEquals(RecoveredTurn(sameProcess = true), repository.recoverInterruptedTurn(convId, PROCESS_ONE))
        assertEquals(INTERRUPTED_TURN_NOTICE, repository.getMessagesOnce(convId).last().content)
    }

    @Test
    fun `completed turn clears its marker so a later process shows no notice`() = runBlocking {
        val convId = repository.createConversation()
        val userMsgId = startTurn(convId, "What is the capital?")
        repository.addMessage(convId, "assistant", "Wellington.")
        repository.clearPendingReply(convId, userMsgId)

        assertNull(repository.recoverInterruptedTurn(convId, PROCESS_ONE))

        assertEquals("Wellington.", repository.getMessagesOnce(convId).last().content)
    }

    @Test
    fun `failed or cancelled turn clears its marker so a later process shows no notice`() = runBlocking {
        val convId = repository.createConversation()
        val userMsgId = startTurn(convId, "What is the capital?")
        repository.clearPendingReply(convId, userMsgId)

        assertNull(repository.recoverInterruptedTurn(convId, PROCESS_ONE))

        assertEquals(1, repository.getMessagesOnce(convId).size)
    }

    @Test
    fun `clearing an older turn does not clear a newer marker`() = runBlocking {
        val convId = repository.createConversation()
        val olderMsgId = startTurn(convId, "First")
        val newerMsgId = startTurn(convId, "Second")

        repository.clearPendingReply(convId, olderMsgId)

        assertEquals(newerMsgId, database.conversationDao().getById(convId)!!.pendingReplyUserMsgId)
    }

    /** #3384: "a pancake recipe and wake me at 7:45": the alarm is set and shown, and the recipe never came. */
    @Test
    fun `a turn cut off after its first part is reported, and a finished one is not`() = runBlocking {
        for (answered in listOf(false, true)) {
            val convId = repository.createConversation()
            val userMsgId = startTurn(convId, "A pancake recipe and wake me at 7:45")
            repository.addMessage(convId, "assistant", "Alarm set for 7:45.")
            repository.markAnswerStillToCome(convId, userMsgId, PROCESS_ONE)
            if (answered) repository.addMessage(convId, "assistant", "Mix flour, milk and eggs.")
            processDied(userMsgId)

            assertEquals(if (answered) null else RecoveredTurn(sameProcess = true), repository.recoverInterruptedTurn(convId, PROCESS_ONE))
            assertEquals(!answered, repository.getMessagesOnce(convId).last().content == INTERRUPTED_TURN_NOTICE)
        }
    }

    @Test
    fun `marker whose user message is no longer last is not reported as interrupted`() = runBlocking {
        val convId = repository.createConversation()
        startTurn(convId, "What is the capital?")
        repository.addMessage(convId, "assistant", "Wellington.")

        assertNull(repository.recoverInterruptedTurn(convId, PROCESS_ONE))

        assertEquals(2, repository.getMessagesOnce(convId).size)
    }

    /** Messages here are never embedded, so the vector index is not touched. */
    private object NoOpVectorStore : VectorStore {
        override fun createTable(tableName: String, dimensions: Int) = Unit
        override fun hasTable(tableName: String): Boolean = true
        override fun upsert(tableName: String, rowId: Long, embedding: FloatArray) = Unit
        override fun delete(tableName: String, rowId: Long) = Unit
        override fun search(tableName: String, query: FloatArray, k: Int): List<VectorSearchResult> = emptyList()
        override fun searchInRowIds(tableName: String, query: FloatArray, k: Int, rowIds: List<Long>): List<VectorSearchResult> = emptyList()
        override fun dropTable(tableName: String) = Unit
        override fun rowIds(tableName: String): Set<Long> = emptySet()
    }

    private companion object {
        const val PROCESS_ONE = "process-one"
        const val PROCESS_TWO = "process-two"
    }
}
