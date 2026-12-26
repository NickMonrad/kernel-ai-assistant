package com.kernel.ai.feature.settings

import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.memory.dao.MessageEmbeddingDao
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.CoreMemoryEntity
import com.kernel.ai.core.memory.entity.EpisodicMemoryEntity
import com.kernel.ai.core.memory.entity.KiwiMemoryEntity
import com.kernel.ai.core.memory.repository.ConversationRepository
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.skills.natives.DeleteMemoriesUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.junit5.MockKExtension
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MockKExtension::class)
class MemoryViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    private val memoryRepository: MemoryRepository = mockk()
    private val conversationRepository: ConversationRepository = mockk()
    private val embeddingDao: MessageEmbeddingDao = mockk()
    private val embeddingEngine: EmbeddingEngine = mockk()
    private val deleteMemories: DeleteMemoriesUseCase = mockk(relaxed = true)

    private val coreMemoriesFlow = MutableStateFlow<List<CoreMemoryEntity>>(emptyList())
    private val episodicCountFlow = MutableStateFlow(0)
    private val episodicMemoriesFlow = MutableStateFlow<List<EpisodicMemoryEntity>>(emptyList())
    private val kiwiMemoriesFlow = MutableStateFlow<List<KiwiMemoryEntity>>(emptyList())
    private val conversationsFlow = MutableStateFlow<List<ConversationEntity>>(emptyList())

    private lateinit var viewModel: MemoryViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        every { memoryRepository.observeCoreMemories() } returns coreMemoriesFlow
        every { memoryRepository.observeEpisodicCount() } returns episodicCountFlow
        every { memoryRepository.observeEpisodicMemories() } returns episodicMemoriesFlow
        every { memoryRepository.observeAllKiwiMemories() } returns kiwiMemoriesFlow
        every { conversationRepository.observeConversations() } returns conversationsFlow
        every { embeddingDao.observeCount() } returns MutableStateFlow(0)
        every { embeddingDao.observeDistinctConversationCount() } returns MutableStateFlow(0)
        viewModel = MemoryViewModel(memoryRepository, conversationRepository, embeddingDao, embeddingEngine, deleteMemories)
        viewModel.embeddingDispatcher = testDispatcher
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Suppress("unused")
    private fun coreMemory(id: String, content: String) = CoreMemoryEntity(
        id = id,
        content = content,
        createdAt = 0L,
        lastAccessedAt = 0L,
        source = "user",
    )

    private fun episodicMemory(id: String, content: String, conversationId: String = "conv-1") =
        EpisodicMemoryEntity(
            rowId = 0L,
            id = id,
            conversationId = conversationId,
            content = content,
            createdAt = System.currentTimeMillis(),
        )

    @Test
    fun `addCoreMemory calls repository with trimmed text`() = runTest {
        coEvery { embeddingEngine.embedDocument(any()) } returns floatArrayOf(0.1f, 0.2f)
        coEvery { memoryRepository.addCoreMemory(any(), any(), any(), origin = any()) } returns "id-1"

        viewModel.openAddDialog()
        viewModel.onAddDialogTextChange("  remember this  ")
        viewModel.addCoreMemory()

        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) {
            embeddingEngine.embedDocument("remember this")
        }

        coVerify(exactly = 1) {
            memoryRepository.addCoreMemory(
                content = "remember this",
                source = "user",
                embeddingVector = match { it.isNotEmpty() },
                origin = "user_stated",
            )
        }
        coVerify(exactly = 0) {
            memoryRepository.addCoreMemory(
                content = "  remember this  ",
                source = "user",
                embeddingVector = any<FloatArray>(),
                origin = any(),
            )
        }
    }

    @Test
    fun `addCoreMemory does not call repository when text is blank`() = runTest {
        viewModel.openAddDialog()
        viewModel.onAddDialogTextChange("   ")
        viewModel.addCoreMemory()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { memoryRepository.addCoreMemory(any(), any(), any(), origin = any()) }
    }

    @Test
    fun `addCoreMemory does not call repository when embedding engine returns empty`() = runTest {
        coEvery { embeddingEngine.embedDocument(any()) } returns floatArrayOf()

        viewModel.openAddDialog()
        viewModel.onAddDialogTextChange("some text")
        viewModel.addCoreMemory()

        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) {
            embeddingEngine.embedDocument("some text")
        }

        coVerify(exactly = 0) { memoryRepository.addCoreMemory(any(), any(), any(), origin = any()) }
    }

    @Test
    fun `deleting a core memory takes its chat messages with it`() = runTest {
        viewModel.deleteCoreMemory("test-id")
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { deleteMemories.delete(coreIds = listOf("test-id")) }
    }

    @Test
    fun `clearing the episodic memories takes their chat messages with them and dismisses the confirmation`() = runTest {
        // Subscribe to uiState so WhileSubscribed upstream starts emitting
        val states = mutableListOf<MemoryViewModel.MemoryUiState>()
        val collectJob = launch { viewModel.uiState.collect { states.add(it) } }
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.showClearEpisodicConfirmation()
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(states.last().showClearConfirmation)

        viewModel.clearEpisodicMemories()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { deleteMemories.deleteAllEpisodic() }
        assertFalse(states.last().showClearConfirmation)

        collectJob.cancel()
    }

    @Test
    fun `dismissAddDialog clears dialog text`() = runTest {
        // Subscribe to uiState so WhileSubscribed upstream starts emitting
        val states = mutableListOf<MemoryViewModel.MemoryUiState>()
        val collectJob = launch { viewModel.uiState.collect { states.add(it) } }
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.openAddDialog()
        viewModel.onAddDialogTextChange("some text")
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.dismissAddDialog()
        testDispatcher.scheduler.advanceUntilIdle()

        val state = states.last()
        assertFalse(state.isAddDialogOpen)
        assertEquals("", state.addDialogText)

        collectJob.cancel()
    }

    @Test
    fun `episodicMemories state reflects repository flow`() = runTest {
        val states = mutableListOf<MemoryViewModel.MemoryUiState>()
        val collectJob = launch { viewModel.uiState.collect { states.add(it) } }
        testDispatcher.scheduler.advanceUntilIdle()

        val memories = listOf(episodicMemory("ep-1", "content one"))
        episodicMemoriesFlow.value = memories
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, states.last().episodicMemories.size)
        assertEquals("ep-1", states.last().episodicMemories.first().id)

        collectJob.cancel()
    }

    @Test
    fun `requestDeleteEpisodicMemory sets pendingDeleteEpisodicId`() = runTest {
        val states = mutableListOf<MemoryViewModel.MemoryUiState>()
        val collectJob = launch { viewModel.uiState.collect { states.add(it) } }
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.requestDeleteEpisodicMemory("ep-42")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("ep-42", states.last().pendingDeleteEpisodicId)

        collectJob.cancel()
    }

    @Test
    fun `dismissDeleteEpisodicConfirmation clears pendingDeleteEpisodicId`() = runTest {
        val states = mutableListOf<MemoryViewModel.MemoryUiState>()
        val collectJob = launch { viewModel.uiState.collect { states.add(it) } }
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.requestDeleteEpisodicMemory("ep-42")
        testDispatcher.scheduler.advanceUntilIdle()
        assertNotNull(states.last().pendingDeleteEpisodicId)

        viewModel.dismissDeleteEpisodicConfirmation()
        testDispatcher.scheduler.advanceUntilIdle()
        assertNull(states.last().pendingDeleteEpisodicId)

        collectJob.cancel()
    }

    @Test
    fun `deleting an episodic memory takes its chat messages with it and clears the pending id`() = runTest {
        val states = mutableListOf<MemoryViewModel.MemoryUiState>()
        val collectJob = launch { viewModel.uiState.collect { states.add(it) } }
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.requestDeleteEpisodicMemory("ep-99")
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.deleteEpisodicMemory("ep-99")
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { deleteMemories.delete(episodicIds = listOf("ep-99")) }
        assertNull(states.last().pendingDeleteEpisodicId)

        collectJob.cancel()
    }

    @Test
    fun `conversationTitles map reflects conversations flow`() = runTest {
        val states = mutableListOf<MemoryViewModel.MemoryUiState>()
        val collectJob = launch { viewModel.uiState.collect { states.add(it) } }
        testDispatcher.scheduler.advanceUntilIdle()

        conversationsFlow.value = listOf(
            ConversationEntity(id = "conv-1", title = "My Chat", createdAt = 0L, updatedAt = 0L),
        )
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("My Chat", states.last().conversationTitles["conv-1"])

        collectJob.cancel()
    }

    @Test
    fun `a bulk delete is one delete of all the selected memories and ends the selection`() = runTest {
        val states = mutableListOf<MemoryViewModel.MemoryUiState>()
        val collectJob = launch { viewModel.uiState.collect { states.add(it) } }
        viewModel.enterSelectionMode("a")
        viewModel.toggleSelection("b")
        viewModel.requestBulkDelete()
        viewModel.deleteSelected()
        viewModel.enterEpisodicSelectionMode("c")
        viewModel.toggleEpisodicSelection("d")
        viewModel.requestEpisodicBulkDelete()
        viewModel.deleteSelectedEpisodic()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { deleteMemories.delete(coreIds = listOf("a", "b")) }
        coVerify(exactly = 1) { deleteMemories.delete(episodicIds = listOf("c", "d")) }
        assertFalse(states.last().isInSelectionMode || states.last().isInEpisodicSelectionMode)
        assertFalse(states.last().showBulkDeleteConfirmation || states.last().showEpisodicBulkDeleteConfirmation)
        collectJob.cancel()
    }

    @Test
    fun `every delete question drops a chat summary that is being written`() = runTest {
        viewModel.requestDeleteCoreMemory("a")
        viewModel.requestDeleteEpisodicMemory("b")
        viewModel.showClearEpisodicConfirmation()
        viewModel.enterSelectionMode("a")
        viewModel.requestBulkDelete()
        viewModel.enterEpisodicSelectionMode("b")
        viewModel.requestEpisodicBulkDelete()

        verify(exactly = 5) { deleteMemories.asked() }
    }

    @Test
    fun `the delete text says what happens to the chat messages and that it is final`() {
        assertEquals(
            "This memory will be permanently removed. Jandal also stops using the chat messages linked to this, " +
                "along with anything else they say. Those messages stay visible in the chat. This cannot be undone.",
            deleteMemoryText("This memory"),
        )
    }

    @Test
    fun `archived memories are listed, counted and marked`() {
        val active = episodicMemory("a", "content one")
        val archived = episodicMemory("b", "content two").copy(status = "archived")

        assertEquals("2 memories, 1 archived · Oldest: 4 Nov", episodicSummary(listOf(active, archived), "4 Nov"))
        assertEquals("1 memories · Oldest: 4 Nov", episodicSummary(listOf(active), "4 Nov"))
        assertEquals(listOf("", " · Archived"), listOf(archivedMark(active), archivedMark(archived)))
    }

    @Test
    fun `the episodic text says memories are archived and kept, not deleted by age`() {
        assertTrue("archives a memory after 30 days without use" in EPISODIC_SECTION_TEXT)
        assertTrue("stay until you delete them or their conversation is deleted" in EPISODIC_SECTION_TEXT)
    }
}
