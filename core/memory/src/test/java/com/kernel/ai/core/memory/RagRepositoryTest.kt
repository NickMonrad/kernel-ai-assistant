package com.kernel.ai.core.memory

import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.inference.PersonaMode
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.dao.EpisodicMemoryDao
import com.kernel.ai.core.memory.dao.MessageEmbeddingDao
import com.kernel.ai.core.memory.entity.MessageEmbeddingEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.entity.CoreMemoryEntity
import com.kernel.ai.core.memory.rag.RagRepository
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.MemorySearchResult
import com.kernel.ai.core.memory.vector.VectorSearchResult
import com.kernel.ai.core.memory.vector.VectorStore
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import android.util.Log
import io.mockk.Runs
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.junit5.MockKExtension
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(MockKExtension::class)
class RagRepositoryTest {

    private val embeddingEngine: EmbeddingEngine = mockk()
    private val vectorStore: VectorStore = mockk()
    private val messageDao: MessageDao = mockk()
    private val embeddingDao: MessageEmbeddingDao = mockk()
    private val memoryRepository: MemoryRepository = mockk()
    private val episodicMemoryDao: EpisodicMemoryDao = mockk()
    private val indexMigration: EmbeddingIndexMigration = mockk()
    private val jandalPersona: JandalPersona = mockk()

    private lateinit var ragRepository: RagRepository

    @BeforeEach
    fun setUp() {
        every { jandalPersona.currentPersonaMode } returns PersonaMode.HALF
        coEvery { indexMigration.ensureCurrent() } returns true
        coEvery { messageDao.chatMarkers(any()) } returns emptyList()
        ragRepository = RagRepository(
            embeddingEngine = embeddingEngine,
            vectorStore = vectorStore,
            messageDao = messageDao,
            embeddingDao = embeddingDao,
            memoryRepository = memoryRepository,
            episodicMemoryDao = episodicMemoryDao,
            indexMigration = indexMigration,
            jandalPersona = jandalPersona,
        )
    }

    /**
     * Primes RagRepository's internal `tableCreated` flag by running a successful
     * indexMessage call. This is required for the [Episodic Memories] section to be
     * populated in getRelevantContext.
     */
    private suspend fun primeEpisodicTable(vector: FloatArray = floatArrayOf(0.5f, 0.5f, 0.0f)) {
        coEvery { embeddingDao.getRowIdForMessage(any()) } returns null
        coEvery { embeddingEngine.embedDocument(any()) } returns vector
        every { vectorStore.createTable(any(), any()) } just Runs
        coEvery { embeddingDao.insertIfModelFacing(any()) } returns 1L
        coEvery { embeddingDao.indexBlockById(any()) } returns ""
        every { vectorStore.upsert(any(), any(), any()) } just Runs

        ragRepository.indexMessage("prime-msg", "prime-conv", "priming content")
    }

    @Test
    fun `searchCoreAndEpisodic excludes cultural and identity memories`() = runTest {
        coEvery { embeddingEngine.embedQuery(any()) } returns floatArrayOf(1.0f, 0.0f, 0.0f)
        coEvery {
            memoryRepository.searchMemories(
                queryVector = any(),
                coreTopK = any(),
                episodicTopK = any(),
                identityTopK = 0,
                kiwiTopK = 0,
            )
        } returns emptyList()

        ragRepository.searchCoreAndEpisodic("favourite coffee")

        coVerify(exactly = 1) {
            memoryRepository.searchMemories(
                queryVector = any(),
                coreTopK = 3,
                episodicTopK = 3,
                identityTopK = 0,
                kiwiTopK = 0,
            )
        }
    }

    @Test
    fun `getAllUserCoreMemories includes assistant-saved user facts but excludes identity rows`() = runTest {
        coEvery { memoryRepository.getAllCoreMemories() } returns listOf(
            CoreMemoryEntity(
                id = "agent-user",
                content = "my favourite coffee is a flat white",
                createdAt = 1L,
                lastAccessedAt = 1L,
                source = "agent",
            ),
            CoreMemoryEntity(
                id = "persona",
                content = "Jandal's NZ identity fact",
                createdAt = 2L,
                lastAccessedAt = 2L,
                source = "jandal_persona",
                category = "agent_identity",
            ),
            CoreMemoryEntity(
                id = "dreaming",
                content = "unverified inferred fact",
                createdAt = 3L,
                lastAccessedAt = 3L,
                source = "dreaming",
            ),
        )

        val memories = ragRepository.getAllUserCoreMemories()

        assertEquals(listOf("my favourite coffee is a flat white"), memories.map { it.content })
    }

    // ─────────────────────────────── getRelevantContext ──────────────────────────────

    @Test
    fun `getRelevantContext — returns empty string when embedding engine returns empty array`() = runTest {
        coEvery { embeddingEngine.embedQuery(any()) } returns FloatArray(0)

        val result = ragRepository.getRelevantContext("any query", conversationId = "test-conv")

        assertEquals("", result)
    }

    @Test
    fun `getRelevantContext — returns only Core Memories section when core results exist and no episodic indexed`() = runTest {
        val queryVector = floatArrayOf(1.0f, 0.0f, 0.0f)
        coEvery { embeddingEngine.embedQuery(any()) } returns queryVector

        // Memory tier: one core result — episodic table NOT created so no [Episodic Memories]
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns listOf(
            MemorySearchResult(
                id = "core-1",
                content = "User prefers dark mode",
                source = "core",
                score = 0.95f,
            )
        )

        val result = ragRepository.getRelevantContext("user preferences", conversationId = "test-conv")

        assertTrue(result.contains("[Core Memories"), "Output must contain [Core Memories] section")
        assertTrue(result.contains("User prefers dark mode"), "Output must include the core memory content")
        assertTrue(!result.contains("[Episodic Memories"), "Output must NOT contain [Episodic Memories] when table not initialised")
        assertTrue(result.startsWith("The following context has been retrieved from memory."), "Output must start with framing instruction")

        // Verify the retrieval caps stay tight to avoid over-injecting long-term memories.
        coVerify(exactly = 1) {
            memoryRepository.searchMemories(any(), coreTopK = 6, episodicTopK = 3, kiwiTopK = 2)
        }
    }

    @Test
    fun `getRelevantContext — includes kiwi memories in long-term memory section`() = runTest {
        val queryVector = floatArrayOf(1.0f, 0.0f, 0.0f)
        coEvery { embeddingEngine.embedQuery(any()) } returns queryVector
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns listOf(
            MemorySearchResult(
                id = "kiwi-1",
                content = "Flight of the Conchords are a New Zealand comedy duo",
                source = "kiwi",
                score = 0.96f,
                term = "Flight of the Conchords",
                definition = "A New Zealand musical comedy duo consisting of Bret McKenzie and Jemaine Clement.",
            )
        )

        val result = ragRepository.getRelevantContext("who are flight of the conchords", conversationId = "test-conv")

        assertTrue(result.contains("[NZ Cultural Context"), "Kiwi memory must sit under the cultural heading")
        assertTrue(!result.contains("[Core Memories"), "Kiwi memory must not sit under the user-facts heading (#3052)")
        assertTrue(result.contains("[NZ Context: Flight of the Conchords]"), "Kiwi memory should be formatted as NZ context")
        assertTrue(result.contains("musical comedy duo"), "Kiwi definition should be injected into the prompt")
    }

    @Test
    fun `getRelevantContext — user facts only get the Core Memories heading and no cultural heading`() = runTest {
        coEvery { embeddingEngine.embedQuery(any()) } returns floatArrayOf(1.0f, 0.0f, 0.0f)
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns listOf(
            MemorySearchResult(id = "core-1", content = "User's bird is a parrot", source = "core", score = 0.95f),
        )

        val result = ragRepository.getRelevantContext("what is my bird called", conversationId = "c")

        assertTrue(result.contains("[Core Memories — permanent facts about the user]"))
        assertTrue(result.contains("User's bird is a parrot"))
        assertTrue(result.contains("[End of core memories]"))
        assertFalse(result.contains("[NZ Cultural Context"), "No culture entries means no cultural section")
    }

    @Test
    fun `getRelevantContext — culture entries only get the cultural heading and no user-facts heading`() = runTest {
        coEvery { embeddingEngine.embedQuery(any()) } returns floatArrayOf(1.0f, 0.0f, 0.0f)
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns listOf(
            MemorySearchResult(
                id = "kiwi-1",
                content = "",
                source = "kiwi",
                score = 0.96f,
                term = "Kererū",
                definition = "The New Zealand wood pigeon, a native bird.",
            ),
        )

        val result = ragRepository.getRelevantContext("what is a kererū", conversationId = "c")

        assertTrue(result.contains("[NZ Cultural Context — general New Zealand knowledge, not facts about the user]"))
        assertTrue(result.contains("[NZ Context: Kererū] The New Zealand wood pigeon"))
        assertTrue(result.contains("[End of NZ cultural context]"))
        assertFalse(result.contains("[Core Memories"), "Culture entries must not be presented as user facts")
        assertFalse(result.contains("permanent facts about the user"))
    }

    @Test
    fun `getRelevantContext — user facts and culture entries each get their own section, user facts first`() = runTest {
        coEvery { embeddingEngine.embedQuery(any()) } returns floatArrayOf(1.0f, 0.0f, 0.0f)
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns listOf(
            MemorySearchResult(id = "kiwi-1", content = "", source = "kiwi", score = 0.97f,
                term = "Pavlova", definition = "A meringue dessert NZ claims."),
            MemorySearchResult(id = "core-1", content = "User likes dark mode", source = "core", score = 0.95f),
        )

        val result = ragRepository.getRelevantContext("dessert and my settings", conversationId = "c")

        val coreStart = result.indexOf("[Core Memories — permanent facts about the user]")
        val coreEnd = result.indexOf("[End of core memories]")
        val culturalStart = result.indexOf("[NZ Cultural Context")
        val culturalEnd = result.indexOf("[End of NZ cultural context]")
        assertTrue(coreStart >= 0 && culturalStart >= 0, "Both headings must be present")
        assertTrue(coreEnd < culturalStart, "User facts section must close before the cultural section opens")
        assertTrue(result.indexOf("User likes dark mode") in coreStart until coreEnd, "User fact must sit under the user-facts heading")
        assertTrue(result.indexOf("[NZ Context: Pavlova]") in culturalStart until culturalEnd, "Culture entry must sit under the cultural heading")
    }

    @Test
    fun `getRelevantContext — keepFact leaves out what it refuses and the summaries of past chats, null keeps all`() = runTest {
        coEvery { embeddingEngine.embedQuery(any()) } returns floatArrayOf(1.0f, 0.0f, 0.0f)
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns listOf(
            MemorySearchResult(id = "core-1", content = "Moe lives in Napier", source = "core", score = 0.3f),
            MemorySearchResult(id = "core-2", content = "Katie lives in Timaru", source = "core", score = 0.3f),
            MemorySearchResult(id = "kiwi-1", content = "", source = "kiwi", score = 0.3f, term = "Pavlova", definition = "A dessert"),
            MemorySearchResult(id = "sum-1", content = "The user asked about Katie", source = "episodic", score = 0.4f),
        )

        val kept = ragRepository.getRelevantContext("where does she live", "conv-1", keepFact = { "Katie" in it.content })
        assertTrue("Katie lives in Timaru" in kept, kept)
        listOf("Moe", "Pavlova", "asked about", "NZ Cultural", "Episodic").forEach { assertFalse(it in kept, kept) }
        assertEquals("", ragRepository.getRelevantContext("where does she live", "conv-1", keepFact = { false }))
        val all = ragRepository.getRelevantContext("where does she live", "conv-1")
        listOf("Moe", "Katie lives", "Pavlova", "asked about").forEach { assertTrue(it in all, all) }
    }

    @Test
    fun `getRelevantContext — no memories gives an empty string with neither heading`() = runTest {
        coEvery { embeddingEngine.embedQuery(any()) } returns floatArrayOf(1.0f, 0.0f, 0.0f)
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns emptyList()

        assertEquals("", ragRepository.getRelevantContext("hello", conversationId = "c"))
    }

    @Test
    fun `getRelevantContext — tight budget keeps user facts and drops culture entries that do not fit, headers included`() = runTest {
        coEvery { embeddingEngine.embedQuery(any()) } returns floatArrayOf(1.0f, 0.0f, 0.0f)
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns listOf(
            MemorySearchResult(id = "core-1", content = "User likes dark mode", source = "core", score = 0.95f),
            MemorySearchResult(id = "kiwi-1", content = "", source = "kiwi", score = 0.90f,
                term = "Pavlova", definition = "A".repeat(120)),
        )

        val maxTokens = 120
        val result = ragRepository.getRelevantContext("settings and dessert", conversationId = "c", maxTokens = maxTokens)

        assertTrue(result.contains("User likes dark mode"), "User fact fits and must stay")
        assertFalse(result.contains("[NZ Cultural Context"), "Culture section must be dropped when its heading does not fit")
        assertTrue(result.length <= maxTokens * 3, "Injected block must stay within the token budget (${result.length} chars)")
    }

    @Test
    fun `getRelevantContext — a higher-scoring culture entry does not push a long user fact out of the 4K budget`() = runTest {
        coEvery { embeddingEngine.embedQuery(any()) } returns floatArrayOf(1.0f, 0.0f, 0.0f)
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns listOf(
            MemorySearchResult(id = "kiwi-1", content = "", source = "kiwi", score = 0.99f,
                term = "Kererū", definition = "A native New Zealand wood pigeon."),
            MemorySearchResult(id = "core-1", content = "U".repeat(300), source = "core", score = 0.90f),
        )

        // 204 tokens is the 4K-window episodic budget. The long user fact costs ~101 tokens and fits once its heading is charged.
        val result = ragRepository.getRelevantContext("what is my bird called", conversationId = "c", maxTokens = 204)

        assertTrue(result.contains("U".repeat(300)), "Long user fact must stay in the budget")
        assertFalse(result.contains("[NZ Cultural Context"), "The culture section no longer fits once the user fact is charged first")
    }

    @Test
    fun `getRelevantContext — core memories appear before episodic memories in output`() = runTest {
        val sharedVector = floatArrayOf(0.5f, 0.5f, 0.0f)

        // Prime tableCreated so the episodic retrieval path is active
        primeEpisodicTable(sharedVector)

        // Subsequent calls to embed (for getRelevantContext) reuse the same vector
        coEvery { embeddingEngine.embedQuery(any()) } returns sharedVector

        // Memory tier: core only (episodic from searchMemories is NOT rendered)
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns listOf(
            MemorySearchResult(id = "core-1", content = "Core preference fact", source = "core", score = 0.9f),
        )

        // Message history — comes from vector store search
        val embeddingEntity = MessageEmbeddingEntity(rowId = 1L, messageId = "msg-1", conversationId = "conv-1")
        val messageEntity = MessageEntity(
            id = "msg-1",
            conversationId = "conv-1",
            role = "user",
            content = "Hello from message history",
            thinkingText = null,
            timestamp = System.currentTimeMillis(),
        )
        every { vectorStore.searchInRowIds(any(), any(), any(), any()) } returns listOf(VectorSearchResult(rowId = 1L, distance = 0.1f))
        coEvery { embeddingDao.getForConversation(any()) } returns listOf(embeddingEntity)
        coEvery { embeddingDao.getByRowIdsForConversation(any(), any()) } returns listOf(embeddingEntity)
        coEvery { messageDao.getModelFacingByIds(any()) } returns listOf(messageEntity)

        val result = ragRepository.getRelevantContext("tell me about preferences", conversationId = "conv-1")

        assertTrue(result.startsWith("The following context has been retrieved from memory."), "Output must start with framing instruction")
        assertTrue(result.contains("[Core Memories"), "Output must contain [Core Memories]")
        assertTrue(result.contains("[Message History"), "Output must contain [Message History]")
        assertTrue(result.contains("conversation"), "Message history header must clarify source as conversation")

        val framingIndex = result.indexOf("The following context")
        val coreIndex = result.indexOf("[Core Memories")
        val historyIndex = result.indexOf("[Message History")
        assertTrue(framingIndex < coreIndex, "Framing must appear before [Core Memories]")
        assertTrue(coreIndex < historyIndex, "[Core Memories] must appear before [Message History]")
    }

    @Test
    fun `getRelevantContext — returns empty string when both memory tiers return no results`() = runTest {
        val queryVector = floatArrayOf(0.1f, 0.2f, 0.3f)
        coEvery { embeddingEngine.embedQuery(any()) } returns queryVector

        // No memory results from either tier
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns emptyList()

        // Note: tableCreated is false so vectorStore.search is NOT called;
        // both sections are empty → result is ""

        val result = ragRepository.getRelevantContext("unknown topic", conversationId = "test-conv")

        assertEquals("", result, "Should return empty string when both tiers are empty")
    }

    @Test
    fun `rag trace counts every path - beyond the distance cut, budget drop, distilled and kiwi`() = runTest {
        mockkStatic(Log::class)
        try {
            every { Log.d(any<String>(), any<String>()) } returns 0
            every { Log.w(any<String>(), any<String>()) } returns 0
            every { Log.i(any<String>(), any<String>()) } returns 0
            every { Log.e(any<String>(), any<String>()) } returns 0
            every { Log.e(any<String>(), any<String>(), any()) } returns 0
            val queryVector = floatArrayOf(0.7f, 0.3f, 0.0f)
            primeEpisodicTable(queryVector)
            coEvery { embeddingEngine.embedQuery(any()) } returns queryVector
            coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns listOf(
                MemorySearchResult(id = "core-1", content = "User prefers tea", source = "core", score = 0.9f),
                MemorySearchResult(id = "kiwi-1", content = "Kiwi cultural fact", source = "kiwi", score = 0.8f, term = "kumara", definition = "sweet potato"),
                MemorySearchResult(id = "ep-1", content = "Summary from another chat", source = "episodic", score = 0.7f, conversationId = "conv-9"),
            )
            // This chat's rows are the only candidates (#2875). Three hits: within the cut (10), beyond it (30), within it but
            // over budget (40).
            val thisChat = listOf(
                MessageEmbeddingEntity(rowId = 10L, messageId = "msg-a", conversationId = "conv-1"),
                MessageEmbeddingEntity(rowId = 30L, messageId = "msg-b", conversationId = "conv-1"),
                MessageEmbeddingEntity(rowId = 40L, messageId = "msg-c", conversationId = "conv-1"),
            )
            coEvery { embeddingDao.getForConversation(any()) } returns thisChat
            every { vectorStore.searchInRowIds(any(), any(), any(), any()) } returns listOf(
                VectorSearchResult(rowId = 10L, distance = 0.05f),
                VectorSearchResult(rowId = 30L, distance = 0.90f),
                VectorSearchResult(rowId = 40L, distance = 0.20f),
            )
            coEvery { embeddingDao.getByRowIdsForConversation(any(), any()) } returns listOf(thisChat[0], thisChat[2])
            coEvery { messageDao.getModelFacingByIds(any()) } returns listOf(
                MessageEntity(id = "msg-a", conversationId = "conv-1", role = "user", content = "Short note about the shed.",
                    thinkingText = null, timestamp = 1L),
                MessageEntity(id = "msg-c", conversationId = "conv-1", role = "assistant", content = "Long SECRETBODY " + "x".repeat(400),
                    thinkingText = null, timestamp = 2L),
            )
            // Budget: this chat keeps its share of what is left after framing (#2875). The long hit is shortened to fit
            // what is left of it, so both hits are injected (B4). 236 was 200 before the cultural heading (#3052).
            ragRepository.getRelevantContext("shed", conversationId = "conv-1", maxTokens = 236)

            val logged = mutableListOf<String>()
            verify { Log.d("RagRepository", capture(logged)) }
            val traces = logged.last { it.startsWith("rag_trace ") }
            assertEquals(
                "rag_trace status=ok core=1 cultural=1 distilled=1 distilled_other_chats=1 messages=2 within_distance=2 " +
                    "raw_message_hits=3 after_chat_filter=2 budget_dropped=0 injected_message_ids=msg-a,msg-c",
                traces,
            )
            assertFalse(traces.contains("SECRETBODY"))
            assertFalse(traces.contains("Short note"))
            assertFalse(traces.contains("tea"))
        } finally {
            unmockkStatic(Log::class)
        }
    }

    @Test
    fun `rag trace reports index_not_ready and no_query_vector as their own status`() = runTest {
        mockkStatic(Log::class)
        try {
            every { Log.d(any<String>(), any<String>()) } returns 0
            every { Log.w(any<String>(), any<String>()) } returns 0
            coEvery { indexMigration.ensureCurrent() } returns false
            ragRepository.getRelevantContext("anything", conversationId = "conv-1")
            val first = mutableListOf<String>()
            verify { Log.d("RagRepository", capture(first)) }
            assertEquals("rag_trace status=index_not_ready", first.last().substringBefore(" core="))

            coEvery { indexMigration.ensureCurrent() } returns true
            coEvery { embeddingEngine.embedQuery(any()) } returns floatArrayOf()
            ragRepository.getRelevantContext("anything", conversationId = "conv-1")
            val second = mutableListOf<String>()
            verify { Log.d("RagRepository", capture(second)) }
            assertEquals("rag_trace status=no_query_vector", second.last().substringBefore(" core="))
        } finally {
            unmockkStatic(Log::class)
        }
    }

    @Test
    fun `getRelevantContext excludes messages from other conversations`() = runTest {
        val sharedVector = floatArrayOf(0.7f, 0.3f, 0.0f)

        // Prime tableCreated so the episodic retrieval path is active
        primeEpisodicTable(sharedVector)

        coEvery { embeddingEngine.embedQuery(any()) } returns sharedVector
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns emptyList()

        // Only conv-1's rows are candidates (#2875), so the filtered search returns only row 10.
        val conv1Entity = MessageEmbeddingEntity(rowId = 10L, messageId = "msg-conv1", conversationId = "conv-1")
        every { vectorStore.searchInRowIds(any(), any(), any(), any()) } returns listOf(
            VectorSearchResult(rowId = 10L, distance = 0.05f),
        )
        coEvery { embeddingDao.getForConversation(any()) } returns listOf(conv1Entity)

        // SQL-level filter: only conv-1 entity is returned when queried for conv-1
        coEvery { embeddingDao.getByRowIdsForConversation(any(), any()) } returns listOf(conv1Entity)

        val conv1Message = MessageEntity(
            id = "msg-conv1",
            conversationId = "conv-1",
            role = "user",
            content = "This message belongs to conv-1",
            thinkingText = null,
            timestamp = System.currentTimeMillis(),
        )
        coEvery { messageDao.getModelFacingByIds(any()) } returns listOf(conv1Message)

        val result = ragRepository.getRelevantContext("some query", conversationId = "conv-1")

        assertTrue(result.contains("This message belongs to conv-1"), "conv-1 content must appear in results")
        assertTrue(!result.contains("conv-2"), "conv-2 content must be absent from results scoped to conv-1")
    }

    @Test
    fun `getRelevantContext — core memory failure is swallowed gracefully and returns episodic only`() = runTest {
        val sharedVector = floatArrayOf(0.8f, 0.2f, 0.0f)

        // Prime tableCreated
        primeEpisodicTable(sharedVector)

        coEvery { embeddingEngine.embedQuery(any()) } returns sharedVector

        // Memory tier throws — should be caught, not propagated
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } throws RuntimeException("Memory DB failure")

        // Message history is still available
        val embeddingEntity = MessageEmbeddingEntity(rowId = 2L, messageId = "msg-2", conversationId = "conv-2")
        val messageEntity = MessageEntity(
            id = "msg-2",
            conversationId = "conv-2",
            role = "user",
            content = "A message from episodic history",
            thinkingText = null,
            timestamp = System.currentTimeMillis(),
        )
        every { vectorStore.searchInRowIds(any(), any(), any(), any()) } returns listOf(VectorSearchResult(rowId = 2L, distance = 0.15f))
        coEvery { embeddingDao.getForConversation(any()) } returns listOf(embeddingEntity)
        coEvery { embeddingDao.getByRowIdsForConversation(any(), any()) } returns listOf(embeddingEntity)
        coEvery { messageDao.getModelFacingByIds(any()) } returns listOf(messageEntity)

        // Must not throw
        val result = ragRepository.getRelevantContext("what did the user say earlier", conversationId = "conv-2")

        assertTrue(!result.contains("[Core Memories"), "Failed core search must not produce a [Core Memories] section")
        assertTrue(result.contains("[Message History"), "Message history must still appear despite core failure")
    }

    @Test
    fun `getRelevantContext — lastAccessedAt tiebreaker orders memories with equal score by recency`() = runTest {
        val queryVector = floatArrayOf(1.0f, 0.0f, 0.0f)
        coEvery { embeddingEngine.embedQuery(any()) } returns queryVector

        // Two memories with identical score — stale predates recent by access time.
        // Budget is deliberately tight (≈30 tokens) so only one fits.
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns listOf(
            MemorySearchResult(id = "stale",  content = "Stale fact",  source = "core", score = 0.9f, lastAccessedAt = 1_000L),
            MemorySearchResult(id = "recent", content = "Recent fact", source = "core", score = 0.9f, lastAccessedAt = 9_000L),
        )

        val result = ragRepository.getRelevantContext("query", conversationId = "c", maxTokens = 75)

        assertTrue(result.contains("Recent fact"), "Higher lastAccessedAt must win the tiebreak and appear in output")
        assertFalse(result.contains("Stale fact"), "Lower lastAccessedAt must be truncated when budget is tight")
    }

    @Test
    fun `getRelevantContext — caps long-term memory lines across core and kiwi`() = runTest {
        val queryVector = floatArrayOf(1.0f, 0.0f, 0.0f)
        coEvery { embeddingEngine.embedQuery(any()) } returns queryVector
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns (1..8).map { index ->
            MemorySearchResult(
                id = "memory-$index",
                content = "Memory $index",
                source = if (index <= 4) "core" else "kiwi",
                score = 1.0f - (index * 0.01f),
                lastAccessedAt = (10_000 - index).toLong(),
                term = if (index > 4) "Kiwi $index" else "",
                definition = if (index > 4) "Definition $index" else "",
            )
        }

        val result = ragRepository.getRelevantContext("query", conversationId = "c", maxTokens = 500)

        assertTrue(result.contains("Memory 1"), "Top-ranked core memories should still be included")
        assertTrue(result.contains("[NZ Context: Kiwi 5]"), "Top-ranked kiwi memories should be eligible for inclusion")
        assertFalse(result.contains("Definition 8"), "Long-term memory injection must be capped to protect context budget")
    }

    @Test
    fun `getRelevantContext — boring mode excludes kiwi memories entirely`() = runTest {
        every { jandalPersona.currentPersonaMode } returns PersonaMode.BORING
        val queryVector = floatArrayOf(1.0f, 0.0f, 0.0f)
        coEvery { embeddingEngine.embedQuery(any()) } returns queryVector
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns listOf(
            MemorySearchResult(
                id = "core-1",
                content = "User prefers concise answers",
                source = "core",
                score = 0.95f,
            ),
            MemorySearchResult(
                id = "kiwi-1",
                content = "Nek Minnit",
                source = "kiwi",
                score = 0.99f,
                term = "Nek Minnit",
                definition = "A classic Kiwi meme phrase.",
            ),
        )

        val result = ragRepository.getRelevantContext("be concise", conversationId = "test-conv")

        assertTrue(result.contains("User prefers concise answers"))
        assertFalse(result.contains("[NZ Context: Nek Minnit]"))
        coVerify(exactly = 1) {
            memoryRepository.searchMemories(any(), coreTopK = 6, episodicTopK = 3, kiwiTopK = 0)
        }
    }

    // ─────────────────────────────── getCulturalContext (#kumara) ──────────────────────────────

    @Test
    fun `getCulturalContext returns kiwi-only block for cultural query`() = runTest {
        coEvery { embeddingEngine.embedQuery(any()) } returns floatArrayOf(0.1f, 0.2f, 0.3f)
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns listOf(
            MemorySearchResult(
                id = "nz_140", content = "Kumara. Sweet potato.", source = "kiwi", score = 0.8f,
                term = "Kumara", definition = "The New Zealand name for sweet potato.",
            ),
            MemorySearchResult(id = "core-1", content = "should be filtered out", source = "core", score = 0.95f),
        )

        val result = ragRepository.getCulturalContext("Sweet potato what are they called in New Zealand")

        assertTrue(result.contains("[NZ Context: Kumara]"), result)
        assertTrue(result.contains("sweet potato"), result)
        assertFalse(result.contains("should be filtered out"), "core memories must not leak in")
    }

    @Test
    fun `getCulturalContext returns empty in BORING persona`() = runTest {
        every { jandalPersona.currentPersonaMode } returns PersonaMode.BORING

        val result = ragRepository.getCulturalContext("what are they called in New Zealand")

        assertEquals("", result)
        coVerify(exactly = 0) { memoryRepository.searchMemories(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `getCulturalContext returns empty when no kiwi results`() = runTest {
        coEvery { embeddingEngine.embedQuery(any()) } returns floatArrayOf(0.1f, 0.2f, 0.3f)
        coEvery { memoryRepository.searchMemories(any(), any(), any(), any(), any()) } returns emptyList()

        val result = ragRepository.getCulturalContext("what are they called in New Zealand")

        assertEquals("", result)
    }
}
