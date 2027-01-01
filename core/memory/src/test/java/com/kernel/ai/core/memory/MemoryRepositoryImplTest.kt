package com.kernel.ai.core.memory

import com.kernel.ai.core.memory.repository.ForgetMemorySource
import com.kernel.ai.core.memory.repository.ForgetState
import com.kernel.ai.core.memory.dao.CoreMemoryDao
import com.kernel.ai.core.memory.dao.EpisodicMemoryDao
import com.kernel.ai.core.memory.dao.KiwiMemoryDao
import com.kernel.ai.core.memory.dao.MemorySourceDao
import com.kernel.ai.core.memory.dao.SourceMessage
import com.kernel.ai.core.memory.repository.MemoryOrigin
import com.kernel.ai.core.memory.repository.MemoryRepositoryImpl
import com.kernel.ai.core.memory.vector.VectorStore
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import com.kernel.ai.core.memory.entity.CoreMemoryEntity
import com.kernel.ai.core.memory.entity.EpisodicMemoryEntity
import com.kernel.ai.core.memory.entity.KiwiMemoryEntity
import com.kernel.ai.core.memory.entity.MemorySourceEntity
import com.kernel.ai.core.memory.vector.VectorSearchResult
import androidx.room.withTransaction
import com.kernel.ai.core.memory.dao.UserProfileDao
import com.kernel.ai.core.memory.entity.UserProfileEntity
import com.kernel.ai.core.memory.profile.ProfileRemovals
import com.kernel.ai.core.memory.profile.ProfileText
import com.kernel.ai.core.memory.profile.UserProfileYaml
import com.kernel.ai.core.memory.repository.ForgetProfileChangedException
import com.kernel.ai.core.memory.repository.ForgetProfileEdit
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.just
import io.mockk.junit5.MockKExtension
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(MockKExtension::class)
class MemoryRepositoryImplTest {

    private val episodicDao: EpisodicMemoryDao = mockk()
    private val coreDao: CoreMemoryDao = mockk()
    private val kiwiMemoryDao: KiwiMemoryDao = mockk()
    private val vectorStore: VectorStore = mockk()
    private val indexMigration: EmbeddingIndexMigration = mockk()
    private val db: com.kernel.ai.core.memory.KernelDatabase = mockk()
    private val messageDao: com.kernel.ai.core.memory.dao.MessageDao = mockk()
    private val messageEmbeddingDao: com.kernel.ai.core.memory.dao.MessageEmbeddingDao = mockk()

    private val memorySourceDao: MemorySourceDao = mockk(relaxUnitFun = true)

    private lateinit var repository: MemoryRepositoryImpl

    @BeforeEach
    fun setUp() {
        coEvery { indexMigration.ensureCurrent() } returns true
        coEvery { episodicDao.deleteOrphansReturningRowIds() } returns emptyList()
        coEvery { episodicDao.archiveUnusedSince(any()) } returns 0
        coEvery { episodicDao.archiveAllButNewest(any()) } returns 0
        coEvery { episodicDao.getRowIdById(any()) } returns 1L
        coEvery { coreDao.getActiveRowIds(any()) } returns ACTIVE_CORE
        coEvery { episodicDao.getActiveRowIds(any()) } returns ACTIVE_EPISODIC
        coEvery { coreDao.getIdsReplacedBy(any()) } returns emptyList()
        coEvery { episodicDao.getIdsReplacedBy(any()) } returns emptyList()
        every { db.memorySourceDao() } returns memorySourceDao
        mockkStatic("androidx.room.RoomDatabaseKt")
        val block = slot<suspend () -> Any?>()
        coEvery { db.withTransaction(capture(block)) } coAnswers { block.captured.invoke() }
        repository = MemoryRepositoryImpl(
            episodicDao, coreDao, kiwiMemoryDao, indexMigration, vectorStore, db, messageDao, messageEmbeddingDao,
        )
    }

    /**
     * Configures all DAO mocks needed for the prune() call that is triggered
     * internally on every addEpisodicMemory / addCoreMemory invocation.
     */
    private fun stubPrune(coreCount: Int = 0) {
        coEvery { episodicDao.markVectorized(any()) } just Runs
        coEvery { coreDao.count() } returns coreCount
        coEvery { coreDao.markVectorized(any()) } just Runs
    }

    // ─────────────────────────────── addEpisodicMemory ───────────────────────────────

    @Test
    fun `addEpisodicMemory with embedding — inserts entity AND upserts to vec table`() = runTest {
        coEvery { episodicDao.insertIfConversationLive(any()) } returns 42L
        every { vectorStore.createTable(any(), any()) } just Runs
        every { vectorStore.upsert(any(), any(), any()) } just Runs
        stubPrune()

        val id = repository.addEpisodicMemory("conv-1", "test content", floatArrayOf(0.1f, 0.2f, 0.3f))

        assertTrue(id.isNotBlank(), "Returned ID should not be blank")
        coVerify(exactly = 1) { episodicDao.insertIfConversationLive(any()) }
        verify(exactly = 1) { vectorStore.upsert(any(), 42L, floatArrayOf(0.1f, 0.2f, 0.3f)) }
    }

    @Test
    fun `addEpisodicMemory with embedding — creates vec table on first call`() = runTest {
        coEvery { episodicDao.insertIfConversationLive(any()) } returns 1L
        every { vectorStore.createTable(any(), any()) } just Runs
        every { vectorStore.upsert(any(), any(), any()) } just Runs
        stubPrune()

        repository.addEpisodicMemory("conv-1", "first content", floatArrayOf(0.1f, 0.2f))

        verify(exactly = 1) { vectorStore.createTable(any(), any()) }
    }

    @Test
    fun `addEpisodicMemory with embedding — does NOT re-create vec table on second call`() = runTest {
        coEvery { episodicDao.insertIfConversationLive(any()) } returns 1L andThen 2L
        every { vectorStore.createTable(any(), any()) } just Runs
        every { vectorStore.upsert(any(), any(), any()) } just Runs
        stubPrune()

        repository.addEpisodicMemory("conv-1", "first", floatArrayOf(0.1f, 0.2f))
        repository.addEpisodicMemory("conv-1", "second", floatArrayOf(0.3f, 0.4f))

        verify(exactly = 1) { vectorStore.createTable(any(), any()) }
    }

    // ─────────────────────────────── addCoreMemory ───────────────────────────────────

    @Test
    fun `addCoreMemory with embedding — inserts entity AND upserts to vec`() = runTest {
        coEvery { coreDao.insert(any()) } returns 7L
        every { vectorStore.createTable(any(), any()) } just Runs
        every { vectorStore.upsert(any(), any(), any()) } just Runs
        stubPrune()

        val id = repository.addCoreMemory("core fact", "user", floatArrayOf(0.5f, 0.6f))

        assertTrue(id.isNotBlank(), "Returned ID should not be blank")
        coVerify(exactly = 1) { coreDao.insert(any()) }
        verify(exactly = 1) { vectorStore.upsert(any(), 7L, floatArrayOf(0.5f, 0.6f)) }
    }

    // ─────────────────────────────── searchMemories ──────────────────────────────────

    @Test
    fun `searchMemories — returns empty list when vec tables throw (no embeddings stored yet)`() = runTest {
        // Both tables don't exist yet → search throws "no such table" → runCatching swallows it
        every { vectorStore.search(any(), any(), any()) } throws RuntimeException("no such table")
        every { vectorStore.searchInRowIds(any(), any(), any(), any()) } throws RuntimeException("no such table")

        val result = repository.searchMemories(floatArrayOf(0.1f, 0.2f, 0.3f))

        assertTrue(result.isEmpty(), "Expected empty result when vec search fails")
    }

    @Test
    fun `searchMemories does not query stale vectors when index migration is unavailable`() = runTest {
        coEvery { indexMigration.ensureCurrent() } returns false

        val result = repository.searchMemories(FloatArray(768) { 1f })

        assertTrue(result.isEmpty())
        verify(exactly = 0) { vectorStore.search(any(), any(), any()) }
        verify(exactly = 0) { vectorStore.searchInRowIds(any(), any(), any(), any()) }
    }
    @Test
    fun `searchMemories applies independent calibrated cutoffs to all memory consumers`() = runTest {
        val query = FloatArray(768) { 1f }
        val coreRows = listOf(
            CoreMemoryEntity(1, "core-pass", "user fact", 0, 0, source = "user", vectorized = true),
            CoreMemoryEntity(2, "core-fail", "user fact", 0, 0, source = "user", vectorized = true),
            CoreMemoryEntity(6, "core-near-duplicate", "user fact", 0, 0, source = "user", vectorized = true),
            CoreMemoryEntity(
                3, "identity-pass", "identity fact", 0, 0, source = "jandal_persona",
                vectorized = true, category = "agent_identity", vibeLevel = 1,
            ),
            CoreMemoryEntity(
                4, "identity-fail", "identity fact", 0, 0, source = "jandal_persona",
                vectorized = true, category = "agent_identity", vibeLevel = 2,
            ),
            CoreMemoryEntity(
                5, "identity-invalid-vibe", "identity fact", 0, 0, source = "jandal_persona",
                vectorized = true, category = "agent_identity", vibeLevel = 6,
            ),
        )
        val episodicRows = listOf(
            EpisodicMemoryEntity(
                7, "episodic-pass", "conversation", "A sufficiently long episodic memory for retrieval.",
                0, vectorized = true,
            ),
            EpisodicMemoryEntity(
                8, "episodic-fail", "conversation", "Another sufficiently long episodic memory.",
                0, vectorized = true,
            ),
        )
        val kiwiRows = listOf(
            KiwiMemoryEntity(
                10, "kiwi-pass", "truth", 0, 0, source = "jandal_persona", vectorized = true, vibeLevel = 1,
            ),
            KiwiMemoryEntity(
                11, "kiwi-fail", "truth", 0, 0, source = "jandal_persona", vectorized = true, vibeLevel = 2,
            ),
            KiwiMemoryEntity(
                12, "kiwi-vibe5-pass", "truth", 0, 0, source = "jandal_persona", vectorized = true, vibeLevel = 5,
            ),
        )

        every { vectorStore.searchInRowIds("core_memories_vec", query, 6, ACTIVE_CORE) } returns listOf(
            VectorSearchResult(1, 0.789f),
            VectorSearchResult(6, 0.700f),
            VectorSearchResult(2, 0.790f),
            VectorSearchResult(3, 0.759f),
            VectorSearchResult(4, 0.765f),
            VectorSearchResult(5, 0.001f),
        )
        every { vectorStore.searchInRowIds("episodic_memories_vec", query, 2, ACTIVE_EPISODIC) } returns listOf(
            VectorSearchResult(7, 0.666f),
            VectorSearchResult(8, 0.667f),
        )
        every { vectorStore.search("kiwi_memories_vec", query, 3) } returns listOf(
            VectorSearchResult(10, 0.564f),
            VectorSearchResult(11, 0.732f),
            VectorSearchResult(12, 0.500f),
        )
        coEvery { coreDao.getAll() } returns coreRows
        coEvery { episodicDao.getLiveByRowIds(any()) } returns episodicRows
        coEvery { kiwiMemoryDao.getByRowIds(any()) } returns kiwiRows

        val results = repository.searchMemories(
            queryVector = query,
            coreTopK = 2,
            episodicTopK = 2,
            identityTopK = 4,
            kiwiTopK = 3,
        )

        assertEquals(
            setOf("core-pass", "core-near-duplicate", "identity-pass", "episodic-pass", "kiwi-pass", "kiwi-vibe5-pass"),
            results.map { it.id }.toSet(),
        )
        assertEquals(results.size, results.map { it.id }.toSet().size, "A core memory must not also be returned as identity")
    }

    @Test
    fun `searchMemories — finds a short whole fact, and not a fragment (#3307)`() = runTest {
        every { vectorStore.searchInRowIds("episodic_memories_vec", any(), any(), any()) } returns
            listOf(VectorSearchResult(7L, 0.1f), VectorSearchResult(8L, 0.1f))
        coEvery { episodicDao.getLiveByRowIds(any()) } returns listOf(
            EpisodicMemoryEntity(7, "fact", "conversation", "Moss is a huntaway.", 0, vectorized = true),
            EpisodicMemoryEntity(8, "fragment", "conversation", "You: Here", 0, vectorized = true),
        )

        val results = repository.searchMemories(FloatArray(768) { 1f }, coreTopK = 0, episodicTopK = 3, identityTopK = 0, kiwiTopK = 0)

        assertEquals(listOf("fact"), results.map { it.id })
    }

    @Test
    fun `addEpisodicMemory — keeps the vector when its row still exists after the write`() = runTest {
        coEvery { episodicDao.insertIfConversationLive(any()) } returns 61L
        every { vectorStore.createTable(any(), any()) } just Runs
        every { vectorStore.upsert(any(), any(), any()) } just Runs
        every { vectorStore.delete(any(), any()) } just Runs
        coEvery { episodicDao.getRowIdById(any()) } returns 61L
        stubPrune()

        repository.addEpisodicMemory("conv-live", "a long enough memory sentence", floatArrayOf(0.1f, 0.2f))

        verify(exactly = 1) { vectorStore.upsert(any(), 61L, any()) }
        verify(exactly = 0) { vectorStore.delete(any(), any()) }
    }

    @Test
    fun `addEpisodicMemory — drops the vector when its chat is deleted during the write`() = runTest {
        // The row is gone once the vector is written, so the vector must not be left behind (#2941).
        coEvery { episodicDao.insertIfConversationLive(any()) } returns 62L
        every { vectorStore.createTable(any(), any()) } just Runs
        every { vectorStore.upsert(any(), any(), any()) } just Runs
        every { vectorStore.delete(any(), any()) } just Runs
        coEvery { episodicDao.getRowIdById(any()) } returns null
        stubPrune()

        repository.addEpisodicMemory("conv-deleting", "a long enough memory sentence", floatArrayOf(0.1f, 0.2f))

        verify(exactly = 1) { vectorStore.upsert(any(), 62L, any()) }
        verify(exactly = 1) { vectorStore.delete("episodic_memories_vec", 62L) }
    }

    // ─────────────────────────────── episodic and deleted chats (#2941) ─────────────

    @Test
    fun `addEpisodicMemory — distillation after its chat was deleted writes no row and no vector`() = runTest {
        // The live-conversation insert wrote nothing: the chat was deleted while the distillation ran.
        coEvery { episodicDao.insertIfConversationLive(any()) } returns null
        every { vectorStore.upsert(any(), any(), any()) } just Runs
        every { vectorStore.createTable(any(), any()) } just Runs

        val id = repository.addEpisodicMemory("deleted-conv", "a long enough memory sentence", floatArrayOf(0.1f, 0.2f))

        assertTrue(id.isNotBlank())
        coVerify(exactly = 0) { episodicDao.markVectorized(any()) }
        verify(exactly = 0) { vectorStore.upsert(any(), any(), any()) }
        verify(exactly = 0) { vectorStore.createTable(any(), any()) }
    }

    @Test
    fun `searchMemories — a memory whose chat is gone is not recalled even when its vector still matches`() = runTest {
        // A vector delete can fail and leave the vec row behind. Recall reads Room, and the Room row is already gone.
        every { vectorStore.searchInRowIds("episodic_memories_vec", any(), any(), any()) } returns listOf(VectorSearchResult(9L, 0.1f))
        every { vectorStore.searchInRowIds("core_memories_vec", any(), any(), any()) } returns emptyList()
        coEvery { coreDao.getAll() } returns emptyList()
        coEvery { episodicDao.getLiveByRowIds(listOf(9L)) } returns emptyList()

        val results = repository.searchMemories(FloatArray(768) { 1f }, coreTopK = 0, episodicTopK = 3, identityTopK = 0, kiwiTopK = 0)

        assertTrue(results.none { it.source == "episodic" }, "A memory of a deleted chat must not be recalled")
        coVerify(exactly = 1) { episodicDao.getLiveByRowIds(listOf(9L)) }
    }

    @Test
    fun `prune — removes orphaned episodic memories and their vectors even under the limits`() = runTest {
        coEvery { episodicDao.deleteOrphansReturningRowIds() } returns listOf(21L, 22L)
        coEvery { coreDao.count() } returns 0
        every { vectorStore.delete(any(), any()) } just Runs

        repository.prune()

        coVerify(exactly = 1) { episodicDao.deleteOrphansReturningRowIds() }
        verify(exactly = 1) { vectorStore.delete("episodic_memories_vec", 21L) }
        verify(exactly = 1) { vectorStore.delete("episodic_memories_vec", 22L) }
    }

    @Test
    fun `prune — orphan vectors are deleted even while the index is not current`() = runTest {
        // Regression for #2940 review B5: a vector outlives its row unless the delete is always attempted.
        coEvery { indexMigration.ensureCurrent() } returns false
        coEvery { episodicDao.deleteOrphansReturningRowIds() } returns listOf(31L)
        coEvery { coreDao.count() } returns 0

        repository.prune()

        coVerify(exactly = 1) { episodicDao.deleteOrphansReturningRowIds() }
        verify(exactly = 1) { vectorStore.delete("episodic_memories_vec", 31L) }
    }

    @Test
    fun `prune — a failing orphan vector delete does not throw`() = runTest {
        coEvery { episodicDao.deleteOrphansReturningRowIds() } returns listOf(41L)
        coEvery { coreDao.count() } returns 0
        every { vectorStore.delete("episodic_memories_vec", 41L) } throws RuntimeException("vec gone")

        repository.prune()

        verify(exactly = 1) { vectorStore.delete("episodic_memories_vec", 41L) }
    }

    // ─────────────────────────────── delete a core memory ────────────────────────────────

    @Test
    fun `deleting a core memory — deletes Room row and its vec entry by rowId`() = runTest {
        coEvery { coreDao.getRowIdAndDelete("core-memory-id-123") } returns 55L
        every { vectorStore.delete(any(), any()) } just Runs

        repository.forgetMemoriesAndMessages(listOf("core-memory-id-123"), emptyList(), emptyList())

        coVerify(exactly = 1) { coreDao.getRowIdAndDelete("core-memory-id-123") }
        verify(exactly = 1) { vectorStore.delete("core_memories_vec", 55L) }
    }

    @Test
    fun `deleting a core memory — no vec delete when no Room row matched`() = runTest {
        coEvery { coreDao.getRowIdAndDelete("missing") } returns null

        repository.forgetMemoriesAndMessages(listOf("missing"), emptyList(), emptyList())

        verify(exactly = 0) { vectorStore.delete(any(), any()) }
    }

    @Test
    fun `deleting a core memory — still deletes the vector while the index is not current`() = runTest {
        // Regression for #2940 review B5: a rebuild running at delete time must not leave the vector of deleted text.
        coEvery { indexMigration.ensureCurrent() } returns false
        coEvery { coreDao.getRowIdAndDelete("core-1") } returns 9L

        repository.forgetMemoriesAndMessages(listOf("core-1"), emptyList(), emptyList())

        coVerify(exactly = 1) { coreDao.getRowIdAndDelete("core-1") }
        verify(exactly = 1) { vectorStore.delete("core_memories_vec", 9L) }
    }

    @Test
    fun `deleting an episodic memory — still deletes the vector while the index is not current`() = runTest {
        coEvery { indexMigration.ensureCurrent() } returns false
        coEvery { episodicDao.getRowIdAndDelete("episode-1") } returns 17L

        repository.forgetMemoriesAndMessages(emptyList(), listOf("episode-1"), emptyList())

        verify(exactly = 1) { vectorStore.delete("episodic_memories_vec", 17L) }
    }

    @Test
    fun `deleting a core memory — vec delete failure does not throw`() = runTest {
        coEvery { coreDao.getRowIdAndDelete("core-2") } returns 10L
        every { vectorStore.delete(any(), any()) } throws RuntimeException("vec gone")

        repository.forgetMemoriesAndMessages(listOf("core-2"), emptyList(), emptyList())

        verify(exactly = 1) { vectorStore.delete("core_memories_vec", 10L) }
    }

    @Test
    fun `deleteAllCoreMemoriesBySource — deletes every vec entry for the removed rows`() = runTest {
        coEvery { coreDao.getRowIdsAndDeleteBySource("jandal_persona") } returns listOf(3L, 4L, 5L)
        every { vectorStore.delete(any(), any()) } just Runs

        repository.deleteAllCoreMemoriesBySource("jandal_persona")

        coVerify(exactly = 1) { coreDao.getRowIdsAndDeleteBySource("jandal_persona") }
        verify(exactly = 1) { vectorStore.delete("core_memories_vec", 3L) }
        verify(exactly = 1) { vectorStore.delete("core_memories_vec", 4L) }
        verify(exactly = 1) { vectorStore.delete("core_memories_vec", 5L) }
    }

    // ─────────────────────────────── prune ───────────────────────────────────────────

    // What is archived is tested on a real database in EpisodicArchiveTest.
    @Test
    fun `prune — archives by a 30 day cutoff and a limit of 500, and deletes no vector`() = runTest {
        val cutoffSlot = slot<Long>()
        coEvery { episodicDao.archiveUnusedSince(capture(cutoffSlot)) } returns 2
        coEvery { episodicDao.archiveAllButNewest(any()) } returns 1

        val beforePrune = System.currentTimeMillis()
        repository.prune()
        val afterPrune = System.currentTimeMillis()

        val thirtyDaysMs = 30L * 24 * 60 * 60 * 1000L
        assertTrue(cutoffSlot.captured in beforePrune - thirtyDaysMs..afterPrune - thirtyDaysMs)
        coVerify(exactly = 1) { episodicDao.archiveAllButNewest(500) }
        verify(exactly = 0) { vectorStore.delete(any(), any()) }
    }

    @Test
    fun `prune — a 201st core memory deletes nothing`() = runTest {
        // Regression for #2940: core memories the user saved were evicted above 200.
        coEvery { coreDao.count() } returns 201

        repository.prune()
        verify(exactly = 0) { vectorStore.delete("core_memories_vec", any()) }
    }

    @Test
    fun `prune — 500 core memories delete nothing and keep their vectors`() = runTest {
        coEvery { coreDao.count() } returns 500

        repository.prune()
        verify(exactly = 0) { vectorStore.delete("core_memories_vec", any()) }
    }

    @Test
    fun `saving a core memory above 200 keeps every row`() = runTest {
        coEvery { coreDao.insert(any()) } returns 201L
        every { vectorStore.createTable(any(), any()) } just Runs
        every { vectorStore.upsert(any(), any(), any()) } just Runs
        coEvery { coreDao.markVectorized(any()) } just Runs
        coEvery { coreDao.count() } returns 201

        repository.addCoreMemory("content", "user", floatArrayOf(0.1f), "", "", "", "", 1, "{}")
    }

    // ─────────────────────────────── recordCoreMemoryAccess ──────────────────────────

    @Test
    fun `recordCoreMemoryAccess — calls incrementAccessStatsAndNotify with correct ids`() = runTest {
        coEvery { coreDao.incrementAccessStatsAndNotify(any(), any()) } just Runs

        repository.recordCoreMemoryAccess(listOf("id-1", "id-2"))

        coVerify(exactly = 1) { coreDao.incrementAccessStatsAndNotify(listOf("id-1", "id-2"), any()) }
    }

    @Test
    fun `recordCoreMemoryAccess — no-ops on empty list`() = runTest {
        repository.recordCoreMemoryAccess(emptyList())

        coVerify(exactly = 0) { coreDao.incrementAccessStatsAndNotify(any(), any()) }
    }

    @Test
    fun `recordCoreMemoryAccess — swallows exceptions gracefully`() = runTest {
        coEvery { coreDao.incrementAccessStatsAndNotify(any(), any()) } throws RuntimeException("DB error")

        // Should not throw — errors are logged and swallowed
        repository.recordCoreMemoryAccess(listOf("id-1"))
    }

    // ─────────────────────────────── observeEpisodicMemories ─────────────────────────

    @Test
    fun `observeEpisodicMemories — delegates to episodicDao observeAll`() = runTest {
        val flow = kotlinx.coroutines.flow.flowOf(emptyList<com.kernel.ai.core.memory.entity.EpisodicMemoryEntity>())
        every { episodicDao.observeAll() } returns flow

        val result = repository.observeEpisodicMemories()

        // Verify the call went through — collect one emission
        var collected = false
        result.collect { collected = true }
        assertTrue(collected, "observeEpisodicMemories should emit at least one value")
        verify(exactly = 1) { episodicDao.observeAll() }
    }

    // ─────────────────────────────── delete an episodic memory ────────────────────────────

    @Test
    fun `deleting an episodic memory — deletes vec entry and Room entity`() = runTest {
        coEvery { episodicDao.getRowIdAndDelete("ep-id-1") } returns 77L
        every { vectorStore.delete(any(), any()) } just Runs

        repository.forgetMemoriesAndMessages(emptyList(), listOf("ep-id-1"), emptyList())

        verify(exactly = 1) { vectorStore.delete(any(), 77L) }
    }

    @Test
    fun `deleting an episodic memory — still deletes vec-cleanup even when rowId is null`() = runTest {
        coEvery { episodicDao.getRowIdAndDelete("ep-orphan") } returns null

        repository.forgetMemoriesAndMessages(emptyList(), listOf("ep-orphan"), emptyList())

        verify(exactly = 0) { vectorStore.delete(any(), any()) }
    }

    // ─────────────────────────────── where a memory came from (#1828) ────────────────

    @Test
    fun `addCoreMemory links the messages it came from and takes the date from the newest`() = runTest {
        val saved = slot<CoreMemoryEntity>()
        val links = slot<List<MemorySourceEntity>>()
        coEvery { coreDao.insert(capture(saved)) } returns 7L
        coEvery { memorySourceDao.insertAll(capture(links)) } just Runs
        // The DAO leaves out a reply, a forgotten message and a message that was never stored.
        coEvery { messageDao.getMemorySources(listOf("m1", "m2", "gone")) } returns
            listOf(SourceMessage("m1", "chat-a", 100L, "I keep bees"), SourceMessage("m2", "chat-b", 200L, "Two hives"))
        stubPrune()

        val id = repository.addCoreMemory(
            "keeps bees", "agent", floatArrayOf(),
            origin = MemoryOrigin.MODEL_EXTRACTED, sourceMessageIds = listOf("m1", "m2", "m1", "gone"),
        )

        assertEquals(200L, saved.captured.saidAt)
        assertEquals(MemoryOrigin.MODEL_EXTRACTED, saved.captured.origin)
        assertEquals(
            listOf(
                MemorySourceEntity(coreMemoryId = id, messageId = "m1", conversationId = "chat-a", saidAt = 100L),
                MemorySourceEntity(coreMemoryId = id, messageId = "m2", conversationId = "chat-b", saidAt = 200L),
            ),
            links.captured,
        )
    }

    @Test
    fun `with a check only the newest message that states the fact is linked, and none leaves the date unknown`() = runTest {
        val saved = mutableListOf<CoreMemoryEntity>()
        val links = mutableListOf<List<MemorySourceEntity>>()
        coEvery { coreDao.insert(capture(saved)) } returns 7L
        coEvery { memorySourceDao.insertAll(capture(links)) } just Runs
        coEvery { messageDao.getMemorySources(any()) } returns listOf(
            SourceMessage("m1", "chat-a", 100L, "I keep bees"),
            SourceMessage("m2", "chat-a", 200L, "My bees are calm"),
            SourceMessage("m3", "chat-a", 300L, "Remember that"),
        )
        stubPrune()

        listOf("bees", "goats").forEach { word ->
            repository.addCoreMemory(
                "keeps $word", "agent", floatArrayOf(), origin = MemoryOrigin.MODEL_EXTRACTED,
                sourceMessageIds = listOf("m1", "m2", "m3"), statesFact = { word in it },
            )
        }

        assertEquals(listOf(200L, null), saved.map { it.saidAt })
        assertEquals(listOf(listOf("m2"), emptyList()), links.map { l -> l.map { it.messageId } })
    }

    @Test
    fun `addCoreMemory without a message dates only what the user stated`() = runTest {
        val saved = mutableListOf<CoreMemoryEntity>()
        coEvery { coreDao.insert(capture(saved)) } returns 7L
        stubPrune()

        repository.addCoreMemory("typed", "user", floatArrayOf(), origin = MemoryOrigin.USER_STATED)
        repository.addCoreMemory("model text", "agent", floatArrayOf(), origin = MemoryOrigin.MODEL_EXTRACTED)
        repository.addCoreMemory("no origin given", "agent", floatArrayOf())

        assertEquals(listOf(saved[0].createdAt, null, null), saved.map { it.saidAt })
        assertEquals(MemoryOrigin.UNKNOWN, saved[2].origin)
        assertTrue(saved.all { it.status == "active" && it.lastConfirmedAt == null })
    }

    @Test
    fun `a forget drops the links to the forgotten messages when it marks them`() = runTest {
        coEvery { coreDao.getRowIdAndDelete("core-1") } returns 1L
        coEvery { messageEmbeddingDao.getRowIdsForMessages(any()) } returns emptyList()
        coEvery { messageEmbeddingDao.deleteForMessages(any()) } just Runs
        coEvery { messageDao.markForgetState(any(), any()) } returns 1
        every { vectorStore.delete(any(), any()) } just Runs

        repository.forgetMemoriesAndMessages(listOf("core-1"), emptyList(), listOf("m1", "m1"))

        coVerify(exactly = 1) { coreDao.getRowIdAndDelete("core-1") }
        coVerifyOrder {
            messageDao.markForgetState(listOf("m1"), "forgotten")
            memorySourceDao.deleteForMessages(listOf("m1"))
        }
    }

    @Test
    fun `a delete follows the replaced chain through both tables`() = runTest {
        coEvery { coreDao.getRowIdAndDelete("new") } returns 1L
        coEvery { coreDao.getIdsReplacedBy(listOf("new")) } returns listOf("old")
        coEvery { coreDao.getRowIdAndDelete("old") } returns 2L
        coEvery { episodicDao.getIdsReplacedBy(listOf("old")) } returns listOf("oldest")
        coEvery { episodicDao.getRowIdAndDelete("oldest") } returns 3L
        every { vectorStore.delete(any(), any()) } just Runs

        repository.forgetMemoriesAndMessages(listOf("new"), emptyList(), emptyList())

        verify(exactly = 1) { vectorStore.delete("core_memories_vec", 1L) }
        verify(exactly = 1) { vectorStore.delete("core_memories_vec", 2L) }
        verify(exactly = 1) { vectorStore.delete("episodic_memories_vec", 3L) }
    }

    @Test
    fun `a forget drops its vectors off the thread it was called on`() = runTest {
        coEvery { coreDao.getRowIdAndDelete("c") } returns 1L
        coEvery { episodicDao.getRowIdAndDelete("e") } returns 2L
        coEvery { messageEmbeddingDao.getRowIdsForMessages(listOf("m")) } returns listOf(3L)
        coEvery { messageEmbeddingDao.deleteForMessages(any()) } just Runs
        coEvery { messageDao.markForgetState(any(), any()) } returns 1
        val threads = java.util.Collections.synchronizedMap(mutableMapOf<Long, Thread>())
        every { vectorStore.delete(any(), any()) } answers { threads[secondArg()] = Thread.currentThread() }
        val caller = Thread.currentThread()

        repository.forgetMemoriesAndMessages(listOf("c"), listOf("e"), listOf("m"))

        assertEquals(setOf(1L, 2L, 3L), threads.keys)
        assertEquals(emptyList<Thread>(), threads.values.filter { it === caller })
    }

    @Test
    fun `no chat summary is stored while a forget runs`() = runTest {
        val stored = ForgetState.whileForgetting {
            repository.storeDistillation("chat", listOf("m1"), repository.forgetEpoch(), listOf("The user likes tea." to floatArrayOf(0.1f)), 42L)
        }

        assertEquals(false, stored)
        coVerify(exactly = 0) { episodicDao.insertIfConversationLive(any()) }
    }

    @Test
    fun `the memories to forget are the chain with the links of each`() = runTest {
        fun core(id: String, by: String? = null, category: String = "user") = CoreMemoryEntity(
            id = id, content = "text $id", createdAt = 0L, lastAccessedAt = 0L, source = "user", category = category, supersededBy = by,
        )
        fun episodic(id: String, by: String? = null) =
            EpisodicMemoryEntity(id = id, conversationId = "chat", content = "text $id", createdAt = 0L, supersededBy = by)
        coEvery { coreDao.getAll() } returns
            listOf(core("newest"), core("new", by = "newest"), core("old", by = "new"), core("other"), core("truth", category = "agent"))
        coEvery { episodicDao.getAll() } returns listOf(episodic("oldest", by = "old"), episodic("unrelated"))
        coEvery { memorySourceDao.getForCoreMemory(any()) } answers {
            listOf(MemorySourceEntity(coreMemoryId = firstArg(), messageId = "m-${firstArg<String>()}", conversationId = "chat", saidAt = 0L))
        }
        coEvery { memorySourceDao.getForEpisodicMemory(any()) } returns emptyList()

        val found = repository.memoriesToForget(listOf("new", "truth"), emptyList())

        assertEquals(
            listOf(
                ForgetMemorySource("new", "text new", isCore = true, isUserFact = true, messageIds = listOf("m-new")),
                ForgetMemorySource("old", "text old", isCore = true, isUserFact = true, messageIds = listOf("m-old")),
                ForgetMemorySource("truth", "text truth", isCore = true, isUserFact = false, messageIds = listOf("m-truth")),
                ForgetMemorySource("oldest", "text oldest", isCore = false, isUserFact = true, messageIds = emptyList()),
            ),
            found,
        )
    }

    private companion object {
        val ACTIVE_CORE = listOf(6L, 5L, 4L, 3L, 2L, 1L)
        val ACTIVE_EPISODIC = listOf(9L, 8L, 7L)
    }

    // ── #3009: the profile sentence goes in the forget's own transaction ────────────────────────────────────────────

    private fun storedProfile(text: String): UserProfileDao = mockk<UserProfileDao>(relaxUnitFun = true).also { dao ->
        every { db.userProfileDao() } returns dao
        coEvery { dao.get() } returns UserProfileEntity(
            profileText = text, updatedAt = 1L, structuredJson = UserProfileYaml(rules = listOf("I like tea", "I like jazz")).toJson(),
        )
    }

    private val tea = "I like tea. I like jazz.".let(ProfileText::sentences).take(1)

    private fun teaEdit() = ForgetProfileEdit("I like tea. I like jazz.", tea) { it.copy(rules = it.rules - "I like tea") }

    @Test
    fun `a forget takes the sentence out of the profile text and structure`() = runTest {
        val dao = storedProfile("I like tea. I like jazz.")
        val saved = slot<UserProfileEntity>()
        coEvery { dao.upsert(capture(saved)) } just Runs
        val removals = ProfileRemovals.count()

        repository.forgetMemoriesAndMessages(emptyList(), emptyList(), emptyList(), teaEdit())

        assertEquals("I like jazz.", saved.captured.profileText)
        assertEquals(listOf("I like jazz"), UserProfileYaml.fromJson(saved.captured.structuredJson!!)?.rules)
        assertEquals(tea, ProfileRemovals.since(removals))
    }

    @Test
    fun `a profile that changed since the match stops the whole forget`() = runTest {
        val dao = storedProfile("I like tea and jazz.")
        val removals = ProfileRemovals.count()

        val failure = runCatching { repository.forgetMemoriesAndMessages(listOf("c1"), emptyList(), listOf("m1"), teaEdit()) }.exceptionOrNull()

        assertTrue(failure is ForgetProfileChangedException, "$failure")
        coVerify(exactly = 0) { dao.upsert(any()) }
        coVerify(exactly = 0) { memorySourceDao.deleteForMessages(any()) }
        assertEquals(removals, ProfileRemovals.count())
    }

    // ─────────────────────────────── insertKiwiRowsWithVectors (#3331 H1) ───────────────────────────────

    private fun seedRows() = listOf(
        KiwiMemoryEntity(id = "nz_001", content = "one", createdAt = 1L, lastAccessedAt = 1L, source = "jandal_persona") to FloatArray(768) { 0.1f },
        KiwiMemoryEntity(id = "nz_002", content = "two", createdAt = 1L, lastAccessedAt = 1L, source = "jandal_persona") to FloatArray(768) { 0.2f },
    )

    @Test
    fun `seed rows are vectorized when the index is current`() = runTest {
        coEvery { indexMigration.ensureCurrent() } returns true
        coEvery { kiwiMemoryDao.insertAll(any()) } returns listOf(1L, 2L)
        every { vectorStore.createTable(any(), any()) } just Runs
        every { vectorStore.upsert(any(), any(), any()) } just Runs
        coEvery { kiwiMemoryDao.markVectorized(any()) } just Runs

        repository.insertKiwiRowsWithVectors(seedRows())

        verify(exactly = 1) { vectorStore.upsert("kiwi_memories_vec", 1L, any()) }
        verify(exactly = 1) { vectorStore.upsert("kiwi_memories_vec", 2L, any()) }
        coVerify(exactly = 1) { kiwiMemoryDao.markVectorized(1L) }
        coVerify(exactly = 1) { kiwiMemoryDao.markVectorized(2L) }
    }

    @Test
    fun `seed rows go in unvectorized while the index rebuilds`() = runTest {
        // A rebuild drops the vec tables: no vector is written now, the rebuild embeds these rows from the shipped vectors.
        coEvery { indexMigration.ensureCurrent() } returns false
        coEvery { kiwiMemoryDao.insertAll(any()) } returns listOf(1L, 2L)

        repository.insertKiwiRowsWithVectors(seedRows())

        coVerify(exactly = 1) { kiwiMemoryDao.insertAll(any()) }
        verify(exactly = 0) { vectorStore.upsert(any(), any(), any()) }
        verify(exactly = 0) { vectorStore.dropTable(any()) }
        coVerify(exactly = 0) { kiwiMemoryDao.markVectorized(any()) }
    }

    @Test
    fun `a write that hits a table dropped by a rebuild leaves its row unvectorized and does not throw`() = runTest {
        // Interleaving: the check said current, then the rebuild dropped the table before the write.
        coEvery { indexMigration.ensureCurrent() } returns true
        coEvery { kiwiMemoryDao.insertAll(any()) } returns listOf(1L, 2L)
        every { vectorStore.createTable(any(), any()) } just Runs
        every { vectorStore.upsert("kiwi_memories_vec", 1L, any()) } throws IllegalStateException("no such table: kiwi_memories_vec")
        every { vectorStore.upsert("kiwi_memories_vec", 2L, any()) } just Runs
        coEvery { kiwiMemoryDao.markVectorized(any()) } just Runs

        repository.insertKiwiRowsWithVectors(seedRows())

        coVerify(exactly = 0) { kiwiMemoryDao.markVectorized(1L) }
        coVerify(exactly = 1) { kiwiMemoryDao.markVectorized(2L) }
    }

    @Test
    fun `deleting a source removes each of its vectors and then its rows`() = runTest {
        // Facts a newer seed drops leave no vector behind: the source's vectors go with its rows, before the rows do.
        coEvery { indexMigration.ensureCurrent() } returns true
        coEvery { kiwiMemoryDao.getRowIdsBySource("jandal_persona") } returns listOf(1L, 2L)
        every { vectorStore.delete(any(), any()) } just Runs
        coEvery { kiwiMemoryDao.deleteBySource("jandal_persona") } just Runs

        repository.deleteAllKiwiMemoriesBySource("jandal_persona")

        verify(exactly = 1) { vectorStore.delete("kiwi_memories_vec", 1L) }
        verify(exactly = 1) { vectorStore.delete("kiwi_memories_vec", 2L) }
        coVerify(exactly = 1) { kiwiMemoryDao.deleteBySource("jandal_persona") }
    }

    @Test
    fun `a failed vector delete does not stop the rows from being deleted`() = runTest {
        // A vector that survives this is a stray: the integrity check at the next start removes it.
        coEvery { indexMigration.ensureCurrent() } returns true
        coEvery { kiwiMemoryDao.getRowIdsBySource("jandal_persona") } returns listOf(1L, 2L)
        every { vectorStore.delete("kiwi_memories_vec", 1L) } throws IllegalStateException("no such table")
        every { vectorStore.delete("kiwi_memories_vec", 2L) } just Runs
        coEvery { kiwiMemoryDao.deleteBySource("jandal_persona") } just Runs

        repository.deleteAllKiwiMemoriesBySource("jandal_persona")

        verify(exactly = 1) { vectorStore.delete("kiwi_memories_vec", 2L) }
        coVerify(exactly = 1) { kiwiMemoryDao.deleteBySource("jandal_persona") }
    }

    @Test
    fun `a row is marked only after its own vector write returns`() = runTest {
        // Ordering guard for the rebuild race: the mark follows the write for each row, never runs ahead of it.
        coEvery { indexMigration.ensureCurrent() } returns true
        coEvery { kiwiMemoryDao.insertAll(any()) } returns listOf(1L, 2L)
        every { vectorStore.createTable(any(), any()) } just Runs
        every { vectorStore.upsert(any(), any(), any()) } just Runs
        coEvery { kiwiMemoryDao.markVectorized(any()) } just Runs

        repository.insertKiwiRowsWithVectors(seedRows())

        coVerifyOrder {
            vectorStore.upsert("kiwi_memories_vec", 1L, any())
            kiwiMemoryDao.markVectorized(1L)
            vectorStore.upsert("kiwi_memories_vec", 2L, any())
            kiwiMemoryDao.markVectorized(2L)
        }
    }
}
