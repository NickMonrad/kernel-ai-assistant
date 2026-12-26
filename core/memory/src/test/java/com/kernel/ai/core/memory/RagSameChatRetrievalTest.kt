package com.kernel.ai.core.memory

import com.kernel.ai.core.inference.ContextWindowManager
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.inference.PersonaMode
import com.kernel.ai.core.memory.dao.EpisodicMemoryDao
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.dao.MessageEmbeddingDao
import com.kernel.ai.core.memory.dao.MessageMarker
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
import org.junit.jupiter.api.Assertions.assertEquals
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
        // The guarded insert (#2939): a message marked as forgotten gets no row.
        coEvery { embeddingDao.insertIfModelFacing(any()) } answers {
            val entity = firstArg<MessageEmbeddingEntity>()
            if (messages[entity.messageId]?.forgetState != null) {
                null
            } else {
                val row = entities.size + 1L
                entities.add(entity.copy(rowId = row))
                row
            }
        }
        coEvery { embeddingDao.getByRowIdsForConversation(any(), any()) } answers {
            val rowIds = firstArg<List<Long>>().toSet()
            val conversationId = secondArg<String>()
            entities.filter { it.rowId in rowIds && it.conversationId == conversationId }
        }
        coEvery { embeddingDao.getForConversation(any()) } answers {
            entities.filter { it.conversationId == firstArg<String>() }
        }
        coEvery { embeddingDao.indexBlockById(any()) } answers {
            messages[firstArg<String>()]?.forgetState ?: ""
        }
        coEvery { messageDao.getModelFacingByIds(any()) } answers {
            firstArg<List<String>>().mapNotNull { messages[it] }.filter { it.forgetState == null }
        }
        coEvery { messageDao.chatMarkers(any()) } answers {
            messages.values.filter { it.conversationId == firstArg<String>() }
                .sortedBy { it.timestamp }
                .map { MessageMarker(it.id, it.role, it.forgetState) }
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
            chatSummaryDao = mockk { coEvery { latest(any()) } returns null },
        )
    }

    /** Index one message. [angle] is its angle from the query: small means close, so it ranks high. */
    private suspend fun seed(
        messageId: String,
        conversationId: String,
        content: String,
        angle: Double,
        forgetState: String? = null,
        timestamp: Long = messages.size.toLong(),
        role: String = "user",
    ) {
        val vector = floatArrayOf(cos(angle).toFloat(), (sin(angle) * 0.6).toFloat(), (sin(angle) * 0.8).toFloat())
        vectorByContent[content] = vector
        messages[messageId] = MessageEntity(
            id = messageId,
            conversationId = conversationId,
            role = role,
            content = content,
            thinkingText = null,
            timestamp = timestamp,
            forgetState = forgetState,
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

    @ParameterizedTest
    @ValueSource(ints = [0, 40, 200])
    fun `a chat with one indexed message is found, the single candidate case (B1)`(chats: Int) = runTest {
        seedCompetingChats(chats)
        seedThisChatFact()

        val result = rag.getRelevantContext("what is my dog called", conversationId = "this-chat", maxTokens = 1000)

        assertTrue(result.contains("I told you my dog is called Biscuit"), "single candidate lost with $chats other chats:\n$result")
    }

    @Test
    fun `the unmarked reply of a forgotten exchange does not return the fact (#2939)`() = runTest {
        seedCompetingChats(40)
        val forgottenAt = messages.size.toLong()
        seed("q-forgotten", "this-chat", "Where do I live?", angle = 0.5, forgetState = "forgotten", timestamp = forgottenAt)
        seed("a-reply", "this-chat", "You live in Otahuhu in Auckland", angle = 0.3, role = "assistant", timestamp = forgottenAt + 1)

        val result = rag.getRelevantContext("where do I live", conversationId = "this-chat", maxTokens = 1000)

        assertFalse(result.contains("Otahuhu"), "the reply of a forgotten exchange came back:\n$result")
    }

    @Test
    fun `a forgotten reply alone does not hide the message before it (#3050)`() = runTest {
        coEvery { embeddingDao.getByRowIds(any()) } answers {
            val rowIds = firstArg<List<Long>>().toSet()
            entities.filter { it.rowId in rowIds }
        }
        seed("a-user", "chat-a", "My daughter Mia plays netball on Saturdays.", angle = 0.1)
        seed("a-reply", "chat-a", "Mia and your dog Biscuit will both need a big lunch then.", angle = 0.2, role = "assistant", forgetState = "forgotten")

        val found = rag.searchMessages("netball").map { it.content }

        assertEquals(listOf("My daughter Mia plays netball on Saturdays."), found)
    }

    @Test
    fun `a search over all chats leaves out the reply to a forgotten message (#2939)`() = runTest {
        coEvery { embeddingDao.getByRowIds(any()) } answers {
            val rowIds = firstArg<List<Long>>().toSet()
            entities.filter { it.rowId in rowIds }
        }
        seed("a-user", "chat-a", "My sister lives in Nelson.", angle = 0.1, forgetState = "forgotten")
        seed("a-reply", "chat-a", "I see you have a sister in Nelson. Do you visit often?", angle = 0.2, role = "assistant")
        seed("b-user", "chat-b", "The bus to town leaves at nine.", angle = 0.4)

        // The reply is the nearest hit, so with one result it must not use up the place of the next one.
        for (topK in listOf(5, 1)) {
            val found = rag.searchMessages("where does my sister live", topK = topK).map { it.content }
            assertEquals(listOf("The bus to town leaves at nine."), found, "topK $topK")
        }
    }

    @Test
    fun `a marked message that still has an embedding row is not injected (#2939)`() = runTest {
        seedThisChatFact()
        // Indexed before it was marked, so its row is still there.
        messages["fact"] = messages.getValue("fact").copy(forgetState = "command")

        val result = rag.getRelevantContext("what is my dog called", conversationId = "this-chat", maxTokens = 1000)

        assertFalse(result.contains("Biscuit"), "a marked message was injected:\n$result")
    }

    @Test
    fun `a long hit is shortened to fit a 350 budget instead of dropped (B4)`() = runTest {
        val long = "I told you my dog is called Biscuit and " + "she likes long walks by the sea. ".repeat(9)
        seed("fact", "this-chat", long, angle = 0.45)

        val result = rag.getRelevantContext("what is my dog called", conversationId = "this-chat", maxTokens = 350)

        assertTrue(result.contains("[Message History"), "history share was lost at 350:\n$result")
        assertTrue(result.contains("I told you my dog is called Biscuit"), "shortened hit missing:\n$result")
    }

    @Test
    fun `a 300-character hit is kept whole at the 4,096 window (B4)`() = runTest {
        val long = "I told you my dog is called Biscuit and " + "she likes long walks by the sea. ".repeat(7)
        val kept = long.take(300)
        seed("fact", "this-chat", long, angle = 0.45)

        val result = rag.getRelevantContext(
            "what is my dog called",
            conversationId = "this-chat",
            maxTokens = ContextWindowManager.episodicBudget(4096),
        )

        assertTrue(result.contains("User: $kept"), "full hit missing at 4,096:\n$result")
    }

    @Test
    fun `unused history share goes to core memories (B4)`() = runTest {
        seed("fact", "this-chat", "I told you my dog is called Biscuit", angle = 0.45)
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns List(6) { i ->
            MemorySearchResult(id = "core-$i", content = "core fact $i ".repeat(25), source = "core", score = 0.9f)
        }

        val result = rag.getRelevantContext("what is my dog called", conversationId = "this-chat", maxTokens = 350)

        val coreCount = Regex("core fact \\d").findAll(result).count()
        assertTrue(coreCount >= 2, "a short history hit should leave core two lines, got $coreCount:\n$result")
    }

    @Test
    fun `history lines are injected in time order, so a correction follows the old statement (B4)`() = runTest {
        seed("old", "this-chat", "Note: my dog is called Rex", angle = 0.3, timestamp = 1L)
        seed("fix", "this-chat", "Correction: my dog is called Biscuit", angle = 0.4, timestamp = 2L)

        val result = rag.getRelevantContext("what is my dog called", conversationId = "this-chat", maxTokens = 1000)

        assertTrue(result.indexOf("Rex") in 0 until result.indexOf("Biscuit"), "correction must come after the old statement:\n$result")
    }

    @Test
    fun `REVIEW fact stated right after a forget flow is still found`() = runTest {
        seed("cmd", "this-chat", "Forget my door code", angle = 1.4, forgetState = "command")
        seed("cmd-r", "this-chat", "Done, forgotten", angle = 1.4, forgetState = "command", role = "assistant")
        seedThisChatFact()
        val r = rag.getRelevantContext("what is my dog called", conversationId = "this-chat", maxTokens = 1000)
        assertTrue(r.contains("Biscuit"), "lost: $r")
    }

    @Test
    fun `REVIEW second reply of a forgotten exchange stays hidden`() = runTest {
        seed("q", "this-chat", "I live in Otahuhu", angle = 0.5, forgetState = "forgotten")
        seed("a1", "this-chat", "Noted", angle = 1.4, role = "assistant")
        seed("a2", "this-chat", "So your home is Otahuhu", angle = 0.3, role = "assistant")
        val r = rag.getRelevantContext("where do I live", conversationId = "this-chat", maxTokens = 1000)
        assertFalse(r.contains("Otahuhu"), "leak: $r")
    }

    @Test
    fun `REVIEW a value is not cut in the middle`() = runTest {
        for (pad in 60..200) {
            entities.clear(); messages.clear(); store.dropTable("")
            seed("fact", "this-chat", "x".repeat(pad) + " code 48213977 thanks " + "y".repeat(200), angle = 0.45)
            coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns List(6) { i ->
                MemorySearchResult(id = "core-$i", content = "core fact $i ".repeat(3), source = "core", score = 0.9f)
            }
            val r = rag.getRelevantContext("code", conversationId = "this-chat", maxTokens = 204)
            val m = Regex("code (\\d+)").find(r)
            if (m != null) assertTrue(m.groupValues[1] == "48213977", "cut at pad=$pad: ${m.value}\n$r")
        }
    }

    @Test
    fun `a phone number with spaces is not cut inside its groups`() = runTest {
        for (pad in 60..200) {
            entities.clear(); messages.clear()
            seed("phone", "this-chat", "x".repeat(pad) + " call 021 555 1234 thanks " + "y".repeat(200), angle = 0.45)
            coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns emptyList()
            val r = rag.getRelevantContext("call", conversationId = "this-chat", maxTokens = 204)
            if ("021" in r) assertTrue("021 555 1234" in r, "number split at pad=$pad:\n$r")
            if ("555" in r) assertTrue("1234" in r, "last group lost at pad=$pad:\n$r")
        }
    }
}

/** Brute-force cosine index over every chat, like the sqlite-vec table. Vectors are unit length. */
private class FakeVectorStore : VectorStore {
    private val vectors = mutableMapOf<Long, FloatArray>()

    override fun createTable(tableName: String, dimensions: Int) = Unit

    override fun hasTable(tableName: String): Boolean = true

    override fun rowIds(tableName: String): Set<Long> = vectors.keys.toSet()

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

    // The trap (#2875): SQLite plans `rowid IN (?)` as `rowid = ?`, which vec0 ignores in a KNN query, so it searches every
    // chat and the filter is applied afterwards. The fake returns nothing for one id, so a lost workaround shows up here.
    override fun searchInRowIds(tableName: String, query: FloatArray, k: Int, rowIds: List<Long>): List<VectorSearchResult> =
        if (rowIds.size == 1) emptyList() else vectors.filterKeys { it in rowIds.toSet() }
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
