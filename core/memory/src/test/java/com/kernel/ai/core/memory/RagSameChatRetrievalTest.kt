package com.kernel.ai.core.memory

import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.inference.PersonaMode
import com.kernel.ai.core.memory.dao.EpisodicMemoryDao
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.dao.MessageEmbeddingDao
import com.kernel.ai.core.memory.entity.MessageEmbeddingEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.rag.RagRepository
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.MemorySearchResult
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import com.kernel.ai.core.memory.vector.VectorSearchResult
import com.kernel.ai.core.memory.vector.VectorStore
import io.mockk.coEvery
import io.mockk.junit5.MockKExtension
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * #2875: the message-history section must find this chat's own messages even when many other chats
 * hold messages nearer the query. The fake store is a brute-force cosine index over every chat, so
 * a result that depends on the other chats' count shows up here.
 */
@ExtendWith(MockKExtension::class)
class RagSameChatRetrievalTest {

    private val embeddingEngine: EmbeddingEngine = mockk()
    private val memoryRepository: MemoryRepository = mockk()
    private val episodicMemoryDao: EpisodicMemoryDao = mockk()
    private val indexMigration: EmbeddingIndexMigration = mockk()
    private val jandalPersona: JandalPersona = mockk()
    private val messageDao: MessageDao = mockk()
    private val embeddingDao: MessageEmbeddingDao = mockk()
    private val store = FakeVectorStore()

    private val entities = mutableListOf<MessageEmbeddingEntity>()
    private val messages = mutableMapOf<String, MessageEntity>()
    private val vectorByContent = mutableMapOf<String, FloatArray>()

    private lateinit var rag: RagRepository

    /** Unit query vector along the x axis. Cosine distance from it is 1 - x for unit vectors. */
    private val query = floatArrayOf(1f, 0f, 0f)

    @BeforeEach
    fun setUp() {
        every { jandalPersona.currentPersonaMode } returns PersonaMode.HALF
        coEvery { indexMigration.ensureCurrent() } returns true
        coEvery { embeddingEngine.embedQuery(any()) } returns query
        coEvery { embeddingEngine.embedDocument(any()) } answers { vectorByContent.getValue(firstArg()) }
        coEvery { embeddingDao.getRowIdForMessage(any()) } answers {
            entities.firstOrNull { it.messageId == firstArg<String>() }?.rowId
        }
        coEvery { embeddingDao.insert(any()) } answers {
            val row = entities.size + 1L
            entities.add(firstArg<MessageEmbeddingEntity>().copy(rowId = row))
            row
        }
        coEvery { embeddingDao.getByRowIdsForConversation(any(), any()) } answers {
            val rowIds = firstArg<List<Long>>().toSet()
            val conversationId = secondArg<String>()
            entities.filter { it.rowId in rowIds && it.conversationId == conversationId }
        }
        coEvery { embeddingDao.getForConversation(any()) } answers {
            entities.filter { it.conversationId == firstArg<String>() }
        }
        coEvery { messageDao.getByIds(any()) } answers {
            firstArg<List<String>>().mapNotNull { messages[it] }
        }
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns emptyList()
        rag = RagRepository(
            embeddingEngine = embeddingEngine,
            vectorStore = store,
            messageDao = messageDao,
            embeddingDao = embeddingDao,
            memoryRepository = memoryRepository,
            episodicMemoryDao = episodicMemoryDao,
            indexMigration = indexMigration,
            jandalPersona = jandalPersona,
        )
    }

    /** Index one message. [angle] is its angle from the query: small means close, so it ranks high. */
    private suspend fun seed(messageId: String, conversationId: String, content: String, angle: Double) {
        val vector = floatArrayOf(cos(angle).toFloat(), (sin(angle) * 0.6).toFloat(), (sin(angle) * 0.8).toFloat())
        vectorByContent[content] = vector
        messages[messageId] = MessageEntity(
            id = messageId,
            conversationId = conversationId,
            role = "user",
            content = content,
            thinkingText = null,
            timestamp = messages.size.toLong(),
        )
        rag.indexMessage(messageId, conversationId, content)
    }

    /** [chats] other chats with five messages each, all nearer the query than this chat's fact. */
    private suspend fun seedCompetingChats(chats: Int) {
        for (chat in 0 until chats) {
            for (m in 0 until 5) {
                val fraction = ((chat * 5 + m) * 0.618034) % 1.0
                seed("other-$chat-$m", "other-chat-$chat", "other chat $chat says things $m", angle = 0.02 + 0.1 * fraction)
            }
        }
    }

    private suspend fun seedThisChatFact() {
        // Cosine distance about 0.10: well inside the 0.65 cut, but farther than every competing message.
        seed("fact", "this-chat", "I told you my dog is called Biscuit", angle = 0.45)
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 40, 200])
    fun `this chat's fact is injected whatever the number of other chats`(chats: Int) = runTest {
        seedCompetingChats(chats)
        seedThisChatFact()

        val result = rag.getRelevantContext("what is my dog called", conversationId = "this-chat", maxTokens = 1000)

        assertTrue(result.contains("I told you my dog is called Biscuit"), "fact missing with $chats other chats:\n$result")
        assertFalse(result.contains("other chat"), "another chat's message leaked into the history section")
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 40, 200])
    fun `messages still in the live window are left out and the next same-chat message is used`(chats: Int) = runTest {
        seedCompetingChats(chats)
        seedThisChatFact()
        // A second same-chat message, farther than the fact, so it is the next candidate.
        seed("vet", "this-chat", "Biscuit's vet is Dr Smith in Otahuhu", angle = 0.6)

        val result = rag.getRelevantContext(
            "what is my dog called",
            conversationId = "this-chat",
            maxTokens = 1000,
            excludeMessageIds = setOf("fact"),
        )

        assertFalse(result.contains("I told you my dog is called Biscuit"), "live-window message was injected again")
        assertTrue(result.contains("Dr Smith"), "next same-chat message missing with $chats other chats:\n$result")
    }

    @Test
    fun `this chat's history keeps a share of the budget when core memories fill the rest`() = runTest {
        seedThisChatFact()
        val longCore = List(6) { i ->
            MemorySearchResult(id = "core-$i", content = "core fact $i ".repeat(25), source = "core", score = 0.9f)
        }
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns longCore

        val result = rag.getRelevantContext("what is my dog called", conversationId = "this-chat", maxTokens = 400)

        assertTrue(result.contains("[Core Memories"), "core memories should still be injected:\n$result")
        assertTrue(result.contains("[Message History"), "history got no budget share:\n$result")
        assertTrue(result.contains("I told you my dog is called Biscuit"))
    }
}

/** Brute-force cosine index over every chat, like the sqlite-vec table. Vectors are unit length. */
private class FakeVectorStore : VectorStore {
    private val vectors = mutableMapOf<Long, FloatArray>()

    override fun createTable(tableName: String, dimensions: Int) = Unit

    override fun upsert(tableName: String, rowId: Long, embedding: FloatArray) {
        vectors[rowId] = embedding
    }

    override fun delete(tableName: String, rowId: Long) {
        vectors.remove(rowId)
    }

    override fun search(tableName: String, query: FloatArray, k: Int): List<VectorSearchResult> =
        vectors.map { (rowId, v) -> VectorSearchResult(rowId, distance(query, v)) }
            .sortedBy { it.distance }
            .take(k)

    override fun searchInRowIds(tableName: String, query: FloatArray, k: Int, rowIds: List<Long>): List<VectorSearchResult> =
        vectors.filterKeys { it in rowIds.toSet() }
            .map { (rowId, v) -> VectorSearchResult(rowId, distance(query, v)) }
            .sortedBy { it.distance }
            .take(k)

    override fun dropTable(tableName: String) {
        vectors.clear()
    }

    private fun distance(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return 1f - dot
    }
}
