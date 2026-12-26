package com.kernel.ai.core.memory

import com.kernel.ai.core.memory.dao.ConversationDao
import com.kernel.ai.core.memory.dao.EpisodicMemoryDao
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.dao.MessageEmbeddingDao
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.repository.ConversationRepository
import com.kernel.ai.core.memory.vector.VectorStore
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.junit5.MockKExtension
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

/** Chat deletes and archive clean-up also remove the chat's episodic memories and their vectors (#2941). */
@ExtendWith(MockKExtension::class)
class ConversationRepositoryEpisodicDeleteTest {

    private val conversationDao: ConversationDao = mockk()
    private val messageDao: MessageDao = mockk()
    private val embeddingDao: MessageEmbeddingDao = mockk()
    private val episodicDao: EpisodicMemoryDao = mockk()
    private val vectorStore: VectorStore = mockk()

    private lateinit var repository: ConversationRepository

    private val conversation = ConversationEntity(id = "chat-1", title = "Test", createdAt = 1L, updatedAt = 2L)
    private val episodicTable = "episodic_memories_vec"

    @BeforeEach
    fun setUp() {
        // The chat delete uses DAO transactions; db gives it only the chat summaries (#2881, see ChatSummaryRepositoryTest).
        val db = mockk<KernelDatabase> { every { chatSummaryDao() } returns mockk(relaxed = true) }
        every { vectorStore.hasTable(any()) } returns false
        repository = ConversationRepository(db, conversationDao, messageDao, embeddingDao, episodicDao, vectorStore)
        coEvery { embeddingDao.getRowIdsForConversation(any()) } returns emptyList()
        every { vectorStore.delete(any(), any()) } just Runs
    }

    @Test
    fun `deleteConversation — drops the vector entries of the episodic rows removed with the chat`() = runTest {
        coEvery { conversationDao.deleteConversationWithEpisodic(conversation) } returns listOf(101L, 102L)

        repository.deleteConversation(conversation)

        coVerify(exactly = 1) { conversationDao.deleteConversationWithEpisodic(conversation) }
        verify(exactly = 1) { vectorStore.delete(episodicTable, 101L) }
        verify(exactly = 1) { vectorStore.delete(episodicTable, 102L) }
    }

    @Test
    fun `deleteConversation — a failed chat delete throws and drops no episodic vectors`() = runTest {
        // The Room transaction rolls back, so the chat and its memories both stay.
        coEvery { conversationDao.deleteConversationWithEpisodic(conversation) } throws RuntimeException("disk full")

        val thrown = runCatching { repository.deleteConversation(conversation) }.exceptionOrNull()
        assertNotNull(thrown, "The failed chat delete must surface")

        verify(exactly = 0) { vectorStore.delete(episodicTable, any()) }
    }

    @Test
    fun `deleteConversation — a failed vector delete does not throw, because the Room rows are already gone`() = runTest {
        coEvery { conversationDao.deleteConversationWithEpisodic(conversation) } returns listOf(201L)
        every { vectorStore.delete(episodicTable, 201L) } throws RuntimeException("vec gone")

        repository.deleteConversation(conversation)

        verify(exactly = 1) { vectorStore.delete(episodicTable, 201L) }
    }

    @Test
    fun `deleteConversation — a chat with no episodic memories makes no episodic vector calls`() = runTest {
        coEvery { conversationDao.deleteConversationWithEpisodic(conversation) } returns emptyList()

        repository.deleteConversation(conversation)

        verify(exactly = 0) { vectorStore.delete(episodicTable, any()) }
    }

    @Test
    fun `deleteArchivedOlderThan — drops episodic vectors of the expired archived chats`() = runTest {
        val cutoff = 5_000L
        coEvery { conversationDao.getArchivedIdsBefore(cutoff) } returns listOf("old-1")
        coEvery { conversationDao.deleteArchivedOlderThanWithEpisodic(cutoff) } returns listOf(301L, 302L)

        repository.deleteArchivedOlderThan(cutoff)

        coVerify(exactly = 1) { conversationDao.deleteArchivedOlderThanWithEpisodic(cutoff) }
        verify(exactly = 1) { vectorStore.delete(episodicTable, 301L) }
        verify(exactly = 1) { vectorStore.delete(episodicTable, 302L) }
    }

    @Test
    fun `deleteArchivedOlderThan — a failed delete throws and drops no episodic vectors`() = runTest {
        coEvery { conversationDao.getArchivedIdsBefore(any()) } returns listOf("old-2")
        coEvery { conversationDao.deleteArchivedOlderThanWithEpisodic(any()) } throws RuntimeException("io")

        val thrown = runCatching { repository.deleteArchivedOlderThan(5_000L) }.exceptionOrNull()
        assertNotNull(thrown, "The failed clean-up must surface")

        verify(exactly = 0) { vectorStore.delete(episodicTable, any()) }
    }

    @Test
    fun `archive and restore delete nothing — no episodic or chat delete, no vector calls`() = runTest {
        coEvery { conversationDao.archiveConversation(any(), any()) } just Runs
        coEvery { conversationDao.restoreConversation(any()) } just Runs
        coEvery { conversationDao.archiveConversations(any(), any()) } just Runs
        coEvery { conversationDao.restoreConversations(any()) } just Runs

        repository.archiveConversation("chat-1")
        repository.restoreConversation("chat-1")
        repository.archiveSelected(setOf("chat-1", "chat-2"))
        repository.restoreSelected(setOf("chat-1", "chat-2"))

        coVerify(exactly = 0) { conversationDao.deleteConversationWithEpisodic(any()) }
        coVerify(exactly = 0) { conversationDao.deleteArchivedOlderThanWithEpisodic(any()) }
        verify(exactly = 0) { vectorStore.delete(any(), any()) }
    }

    @Test
    fun `deleteConversation — vector cleanup still runs when the caller is cancelled after the Room commit`() = runTest {
        // NonCancellable: once the chat's Room rows are committed, their vectors must still be dropped (#2941).
        lateinit var caller: Job
        coEvery { conversationDao.deleteConversationWithEpisodic(conversation) } coAnswers {
            caller.cancel()
            listOf(501L)
        }

        caller = launch { repository.deleteConversation(conversation) }
        caller.join()

        verify(exactly = 1) { vectorStore.delete(episodicTable, 501L) }
    }

    @Test
    fun `deleteArchivedOlderThan — vector cleanup still runs when the caller is cancelled after the Room commit`() = runTest {
        lateinit var caller: Job
        coEvery { conversationDao.getArchivedIdsBefore(any()) } returns emptyList()
        coEvery { conversationDao.deleteArchivedOlderThanWithEpisodic(any()) } coAnswers {
            caller.cancel()
            listOf(502L)
        }

        caller = launch { repository.deleteArchivedOlderThan(5_000L) }
        caller.join()

        verify(exactly = 1) { vectorStore.delete(episodicTable, 502L) }
    }

    @Test
    fun `deleteOrphanEpisodicMemories — removes orphan rows and their vectors, and touches no chat`() = runTest {
        coEvery { episodicDao.deleteOrphansReturningRowIds() } returns listOf(601L, 602L)

        repository.deleteOrphanEpisodicMemories()

        coVerify(exactly = 1) { episodicDao.deleteOrphansReturningRowIds() }
        verify(exactly = 1) { vectorStore.delete(episodicTable, 601L) }
        verify(exactly = 1) { vectorStore.delete(episodicTable, 602L) }
        coVerify(exactly = 0) { conversationDao.deleteConversationWithEpisodic(any()) }
        coVerify(exactly = 0) { conversationDao.deleteArchivedOlderThanWithEpisodic(any()) }
    }

    @Test
    fun `deleteOrphanEpisodicMemories — with no orphans makes no vector calls`() = runTest {
        coEvery { episodicDao.deleteOrphansReturningRowIds() } returns emptyList()

        repository.deleteOrphanEpisodicMemories()

        verify(exactly = 0) { vectorStore.delete(any(), any()) }
    }
}
