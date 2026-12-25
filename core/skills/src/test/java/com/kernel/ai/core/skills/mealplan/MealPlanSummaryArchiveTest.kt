package com.kernel.ai.core.skills.mealplan

import android.content.Context
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.mealplan.MealPlanSnapshot
import com.kernel.ai.core.memory.repository.MealPlanSessionRepository
import com.kernel.ai.core.memory.repository.MemoryRepositoryImpl
import com.kernel.ai.core.memory.repository.MemoryStatus
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #1828: the summary of a finished meal plan, stored through the coordinator in a real in-memory Room database. */
class MealPlanSummaryArchiveTest {
    private lateinit var db: KernelDatabase
    private lateinit var coordinator: MealPlannerCoordinator
    private val dao get() = db.episodicMemoryDao()

    @BeforeEach
    fun setUp(): Unit = runBlocking {
        db = Room.inMemoryDatabaseBuilder(mockk<Context>(relaxed = true), KernelDatabase::class.java)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
        db.conversationDao().insert(ConversationEntity(id = "conv", title = "Meals", createdAt = 1L, updatedAt = 1L))
        val finished = mockk<MealPlanSnapshot>(relaxed = true) {
            every { sessionId } returns "session-1"
            every { conversationId } returns "conv"
            every { finalSummaryWritten } returns false
        }
        val sessions = mockk<MealPlanSessionRepository>(relaxed = true) {
            coEvery { getPendingCompletedSummarySessions(any()) } returns listOf(finished)
            coEvery { buildFinalSummary("session-1") } returns SUMMARY
        }
        coordinator = MealPlannerCoordinator(
            sessionRepository = sessions,
            slotExtractor = MealPlannerSlotExtractor(),
            jsonParser = MealPlanJsonParser(),
            quantityValidator = MealPlanQuantityValidator(),
            inferenceEngine = mockk(relaxed = true),
            embeddingEngine = mockk<EmbeddingEngine> { coEvery { embedDocument(any()) } returns floatArrayOf(1f) },
            memoryRepository = MemoryRepositoryImpl(
                dao, db.coreMemoryDao(), db.kiwiMemoryDao(),
                mockk<EmbeddingIndexMigration> { coEvery { ensureCurrent() } returns true },
                mockk(relaxed = true), db, db.messageDao(), db.messageEmbeddingDao(),
            ),
        )
    }

    @AfterEach
    fun tearDown() = db.close()

    @Test
    fun `the same plan is stored once, and again after the first summary was archived`() = runBlocking {
        repeat(2) { coordinator.startOrResume("conv") }
        assertEquals(listOf(MemoryStatus.ACTIVE), stored())

        dao.archiveUnusedSince(Long.MAX_VALUE)
        repeat(2) { coordinator.startOrResume("conv") }

        assertEquals(listOf(MemoryStatus.ACTIVE, MemoryStatus.ARCHIVED), stored())
    }

    private suspend fun stored() = dao.getAll().filter { it.content == SUMMARY }.map { it.status }.sorted()

    private companion object {
        const val SUMMARY = "Created a 2-day meal plan for 4 people. Plan: Day 1: Chicken stir-fry; Day 2: Chicken curry."
    }
}
