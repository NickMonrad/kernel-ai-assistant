package com.kernel.ai.core.skills.mealplan

import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.memory.mealplan.FavouriteRecipeMode
import com.kernel.ai.core.memory.mealplan.MealPlanDayStatus
import com.kernel.ai.core.memory.mealplan.MealPlanDraftDay
import com.kernel.ai.core.memory.mealplan.MealPlanSessionStatus
import com.kernel.ai.core.memory.mealplan.MealPlanSnapshot
import com.kernel.ai.core.memory.mealplan.MealPlanSnapshotDay
import com.kernel.ai.core.memory.mealplan.PendingGenerationKind
import com.kernel.ai.core.memory.mealplan.RecentMealHistoryEntry
import com.kernel.ai.core.memory.repository.MealPlanSessionRepository
import com.kernel.ai.core.memory.repository.MemoryRepository
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class MealPlannerCoordinatorTest {
    private val sessionRepository = mockk<MealPlanSessionRepository>(relaxed = true) {
        coEvery { getRecentMealHistory(any()) } returns emptyList()
        coEvery { getPendingCompletedSummarySessions(any()) } returns emptyList()
        coEvery { getFavouriteRecipes(any()) } returns emptyList()
    }
    private val slotExtractor = MealPlannerSlotExtractor()
    private val jsonParser = MealPlanJsonParser()
    private val quantityValidator = MealPlanQuantityValidator()
    private val inferenceEngine = mockk<InferenceEngine>().also {
        every { it.beginEngineHold() } just Runs // #2692: each meal-plan job holds the engine
        every { it.endEngineHold() } just Runs
    }
    private val embeddingEngine = mockk<EmbeddingEngine>()
    private val memoryRepository = mockk<MemoryRepository>(relaxed = true) {
        coEvery { hasEpisodicMemory(any(), any()) } returns false
    }

    private val coordinator = MealPlannerCoordinator(
        sessionRepository = sessionRepository,
        slotExtractor = slotExtractor,
        jsonParser = jsonParser,
        quantityValidator = quantityValidator,
        inferenceEngine = inferenceEngine,
        embeddingEngine = embeddingEngine,
        memoryRepository = memoryRepository,
    )

    @Test
    fun `activeSessionReply suppresses duplicate resume prompt for unchanged session state`() = runTest {
        val active = readyForFinalizeSnapshot(finalSummaryWritten = false).copy(
            status = MealPlanSessionStatus.RECIPES_IN_PROGRESS,
            activeDayIndex = 1,
            days = listOf(
                draftDay(dayIndex = 0, title = "Chicken stir-fry", status = MealPlanDayStatus.PERSISTED),
                draftDay(dayIndex = 1, title = "Chicken curry", status = MealPlanDayStatus.DRAFTED),
            ),
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns active

        val first = coordinator.activeSessionReply("conv")
        val second = coordinator.activeSessionReply("conv")

        assertTrue(first?.content?.contains("generate recipes", ignoreCase = true) == true)
        assertEquals(null, second)
    }

    @Test
    fun `startOrResume prompts for missing slots`() = runTest {
        coEvery { sessionRepository.startOrResume("conv") } returns collectingSnapshot()

        val reply = coordinator.startOrResume("conv")

        assertTrue(reply.content.contains("How many people"))
        assertTrue(reply.content.contains("How many days"))
    }

    @Test
    fun `startOrResume backfills unfinished completed summaries before starting planner`() = runTest {
        val completedWithoutSummary = readyForFinalizeSnapshot(finalSummaryWritten = false).copy(
            status = MealPlanSessionStatus.COMPLETED,
            completedAt = 1234L,
        )
        coEvery { sessionRepository.getPendingCompletedSummarySessions(any()) } returns listOf(completedWithoutSummary)
        coEvery { sessionRepository.startOrResume("conv") } returns collectingSnapshot()
        coEvery { sessionRepository.buildFinalSummary("session-1") } returns "Created a 2-day meal plan."
        coEvery { embeddingEngine.embedDocument("Created a 2-day meal plan.") } returns floatArrayOf(1f, 2f)
        coEvery { sessionRepository.markFinalSummaryWritten("session-1") } returns Unit

        coordinator.startOrResume("conv")

        coVerify { sessionRepository.buildFinalSummary("session-1") }
        coVerify { sessionRepository.markFinalSummaryWritten("session-1") }
        coVerify(exactly = 1) { memoryRepository.addEpisodicMemory("conv", "Created a 2-day meal plan.", any(), "app_generated") }
        coVerify { sessionRepository.startOrResume("conv") }
    }

    @Test
    fun `startOrResume marks existing completed summary as written without duplicating memory`() = runTest {
        val completedWithoutSummary = readyForFinalizeSnapshot(finalSummaryWritten = false).copy(
            status = MealPlanSessionStatus.COMPLETED,
            completedAt = 1234L,
        )
        coEvery { sessionRepository.getPendingCompletedSummarySessions(any()) } returns listOf(completedWithoutSummary)
        coEvery { sessionRepository.startOrResume("conv") } returns collectingSnapshot()
        coEvery { sessionRepository.buildFinalSummary("session-1") } returns "Created a 2-day meal plan."
        coEvery { memoryRepository.hasEpisodicMemory("conv", "Created a 2-day meal plan.") } returns true
        coEvery { sessionRepository.markFinalSummaryWritten("session-1") } returns Unit

        coordinator.startOrResume("conv")

        coVerify(exactly = 0) { embeddingEngine.embedDocument(any()) }
        coVerify(exactly = 0) { memoryRepository.addEpisodicMemory(any(), any(), any(), any()) }
        coVerify { sessionRepository.markFinalSummaryWritten("session-1") }
    }

    @Test
    fun `collecting final slots returns plan review instead of auto generating recipes`() = runTest {
        val ready = collectingSnapshot().copy(
            peopleCount = 4,
            daysCount = 2,
            dietaryRestrictions = listOf("low lactose"),
            proteinPreferences = listOf("chicken"),
        )
        val reviewed = planReviewSnapshot()
        coEvery { sessionRepository.getActiveSession("conv") } returns collectingSnapshot().copy(peopleCount = 4, daysCount = 2)
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("low lactose"),
                proteinPreferences = listOf("chicken"),
            )
        } returns ready
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns planJson()
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } returns reviewed

        val reply = coordinator.ingestUserMessage("conv", "low lactose, chicken")

        assertTrue(reply.content.contains("generate recipes", ignoreCase = true))
        assertTrue(reply.content.contains("change preferences", ignoreCase = true))
        assertTrue(reply.content.contains("help", ignoreCase = true))
        coVerify(exactly = 1) { sessionRepository.markPendingGeneration("session-1", PendingGenerationKind.PLAN) }
        coVerify(exactly = 0) { sessionRepository.markPendingGeneration("session-1", PendingGenerationKind.RECIPE, any()) }
    }

    @Test
    fun `collecting final slots repairs recent exact repeat before plan review`() = runTest {
        val ready = collectingSnapshot().copy(
            peopleCount = 4,
            daysCount = 2,
            dietaryRestrictions = listOf("low lactose"),
            proteinPreferences = listOf("chicken"),
        )
        var savedDays = emptyList<MealPlanDraftDay>()
        coEvery { sessionRepository.getActiveSession("conv") } returns collectingSnapshot().copy(peopleCount = 4, daysCount = 2)
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("low lactose"),
                proteinPreferences = listOf("chicken"),
            )
        } returns ready
        coEvery { sessionRepository.getRecentMealHistory(any()) } returns listOf(
            RecentMealHistoryEntry(
                title = "Lemon chicken",
                summary = "Quick dinner",
                proteinTags = listOf("chicken"),
            ),
        )
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returnsMany listOf(
            planJson(),
            "{}",
            replacementJson(dayIndex = 0, title = "Chicken schnitzel", proteinTag = "chicken"),
        )
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } answers {
            savedDays = secondArg<List<MealPlanDraftDay>>()
            planReviewSnapshotFor(savedDays)
        }

        val reply = coordinator.ingestUserMessage("conv", "low lactose, chicken")

        assertEquals(listOf("Chicken schnitzel", "Beef bowls"), savedDays.map { it.title })
        assertTrue(reply.content.contains("Chicken schnitzel", ignoreCase = true))
        coVerify(exactly = 3) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
        coVerify {
            inferenceEngine.generateOnce(
                match {
                    it.contains("Recent meals to avoid repeating", ignoreCase = true) &&
                        it.contains("Lemon chicken", ignoreCase = true)
                },
                any(),
                any(),
                any(),
            )
        }
    }

    @Test
    fun `collecting final slots repairs recent protein and style duplicate before plan review`() = runTest {
        val ready = collectingSnapshot().copy(
            peopleCount = 4,
            daysCount = 2,
            dietaryRestrictions = listOf("low lactose"),
            proteinPreferences = listOf("chicken", "beef"),
        )
        var savedDays = emptyList<MealPlanDraftDay>()
        coEvery { sessionRepository.getActiveSession("conv") } returns collectingSnapshot().copy(peopleCount = 4, daysCount = 2)
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("low lactose"),
                proteinPreferences = listOf("chicken", "beef"),
            )
        } returns ready
        coEvery { sessionRepository.getRecentMealHistory(any()) } returns listOf(
            RecentMealHistoryEntry(
                title = "Chicken stir fry",
                summary = "Quick dinner",
                proteinTags = listOf("chicken"),
            ),
        )
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returnsMany listOf(
            planJson(
                day0Title = "Garlic chicken stir fry",
                day0Summary = "Fast skillet dinner",
                day0Protein = "chicken",
            ),
            replacementJson(dayIndex = 0, title = "Chicken tray bake", proteinTag = "chicken"),
        )
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } answers {
            savedDays = secondArg<List<MealPlanDraftDay>>()
            planReviewSnapshotFor(savedDays)
        }

        coordinator.ingestUserMessage("conv", "low lactose, chicken or beef")

        assertEquals(listOf("Chicken tray bake", "Beef bowls"), savedDays.map { it.title })
    }

    @Test
    fun `collecting final slots allows recent protein and style overlap when protein preference is constrained`() = runTest {
        val ready = collectingSnapshot().copy(
            peopleCount = 3,
            daysCount = 2,
            dietaryRestrictions = listOf("no dietary requirements"),
            proteinPreferences = listOf("chicken"),
        )
        var savedDays = emptyList<MealPlanDraftDay>()
        coEvery { sessionRepository.getActiveSession("conv") } returns collectingSnapshot().copy(peopleCount = 3, daysCount = 2)
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("no dietary requirements"),
                proteinPreferences = listOf("chicken"),
            )
        } returns ready
        coEvery { sessionRepository.getRecentMealHistory(any()) } returns listOf(
            RecentMealHistoryEntry(
                title = "Chicken stir fry",
                summary = "Quick dinner",
                proteinTags = listOf("chicken"),
            ),
        )
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns planJson(
            day0Title = "Garlic chicken stir fry",
            day0Summary = "Fast skillet dinner",
            day0Protein = "chicken",
            day1Title = "Lemon chicken tray bake",
            day1Summary = "Oven roasted chicken dinner",
            day1Protein = "chicken",
        )
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } answers {
            savedDays = secondArg<List<MealPlanDraftDay>>()
            planReviewSnapshotFor(savedDays)
        }

        val reply = coordinator.ingestUserMessage("conv", "none, chicken")

        assertEquals(listOf("Garlic chicken stir fry", "Lemon chicken tray bake"), savedDays.take(2).map { it.title })
        assertTrue(reply.content.contains("generate recipes", ignoreCase = true))
        coVerify(exactly = 1) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
    }

    @Test
    fun `collecting final slots keeps plan when only recent history protein and style overlaps remain`() = runTest {
        val ready = collectingSnapshot().copy(
            peopleCount = 3,
            daysCount = 2,
            dietaryRestrictions = listOf("low lactose"),
            proteinPreferences = listOf("chicken", "beef"),
        )
        var savedDays = emptyList<MealPlanDraftDay>()
        coEvery { sessionRepository.getActiveSession("conv") } returns collectingSnapshot().copy(
            peopleCount = 3,
            daysCount = 2,
            dietaryRestrictions = listOf("low lactose"),
        )
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = null,
                proteinPreferences = listOf("chicken", "beef"),
            )
        } returns ready
        coEvery { sessionRepository.getRecentMealHistory(any()) } returns listOf(
            RecentMealHistoryEntry(
                title = "Creamy chicken skillet",
                summary = "Quick stovetop dinner",
                proteinTags = listOf("chicken"),
            ),
            RecentMealHistoryEntry(
                title = "Beef rice bowl",
                summary = "Weeknight bowl dinner",
                proteinTags = listOf("beef"),
            ),
        )
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returnsMany listOf(
            planJson(
                day0Title = "Garlic chicken skillet",
                day0Summary = "Fast stovetop dinner",
                day0Protein = "chicken",
                day1Title = "Ginger beef bowl",
                day1Summary = "Weeknight bowl dinner",
                day1Protein = "beef",
            ),
            replacementJson(dayIndex = 0, title = "Garlic chicken skillet", proteinTag = "chicken"),
            replacementJson(dayIndex = 1, title = "Ginger beef bowl", proteinTag = "beef"),
        )
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } answers {
            savedDays = secondArg<List<MealPlanDraftDay>>()
            planReviewSnapshotFor(savedDays)
        }

        val reply = coordinator.ingestUserMessage("conv", "chicken and beef")

        assertEquals(listOf("Garlic chicken skillet", "Ginger beef bowl"), savedDays.map { it.title })
        assertTrue(reply.content.contains("generate recipes", ignoreCase = true))
    }

    @Test
    fun `collecting final slots repairs duplicate protein and style within one plan`() = runTest {
        val ready = collectingSnapshot().copy(
            peopleCount = 4,
            daysCount = 2,
            dietaryRestrictions = listOf("low lactose"),
            proteinPreferences = listOf("chicken", "beef"),
        )
        var savedDays = emptyList<MealPlanDraftDay>()
        coEvery { sessionRepository.getActiveSession("conv") } returns collectingSnapshot().copy(peopleCount = 4, daysCount = 2)
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("low lactose"),
                proteinPreferences = listOf("chicken", "beef"),
            )
        } returns ready
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returnsMany listOf(
            planJson(
                day0Title = "Chicken stir fry",
                day0Summary = "Quick dinner",
                day0Protein = "chicken",
                day1Title = "Honey chicken stir fry",
                day1Summary = "Sweet weeknight stir fry",
                day1Protein = "chicken",
            ),
            replacementJson(dayIndex = 1, title = "Beef tacos", proteinTag = "beef"),
        )
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } answers {
            savedDays = secondArg<List<MealPlanDraftDay>>()
            planReviewSnapshotFor(savedDays)
        }

        coordinator.ingestUserMessage("conv", "low lactose, chicken or beef")

        assertEquals(listOf("Chicken stir fry", "Beef tacos"), savedDays.map { it.title })
    }

    @Test
    fun `collecting no dietary requirements completes slot collection`() = runTest {
        val ready = collectingSnapshot().copy(
            peopleCount = 5,
            daysCount = 2,
            dietaryRestrictions = listOf("no dietary requirements"),
            proteinPreferences = listOf("chicken", "beef"),
        )
        val reviewed = planReviewSnapshot().copy(
            peopleCount = 5,
            daysCount = 2,
            dietaryRestrictions = listOf("no dietary requirements"),
            proteinPreferences = listOf("chicken", "beef"),
        )
        coEvery {
            sessionRepository.getActiveSession("conv")
        } returns collectingSnapshot().copy(
            peopleCount = 5,
            daysCount = 2,
            proteinPreferences = listOf("chicken", "beef"),
        )
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("no dietary requirements"),
                proteinPreferences = null,
            )
        } returns ready
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns planJson()
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } returns reviewed

        val reply = coordinator.ingestUserMessage("conv", "No dietary requirements")

        assertTrue(reply.content.contains("generate recipes", ignoreCase = true))
        coVerify(exactly = 1) { sessionRepository.markPendingGeneration("session-1", PendingGenerationKind.PLAN) }
    }

    @Test
    fun `collecting no restrictions completes slot collection`() = runTest {
        val ready = collectingSnapshot().copy(
            peopleCount = 2,
            daysCount = 2,
            dietaryRestrictions = listOf("no dietary requirements"),
            proteinPreferences = listOf("chicken"),
        )
        val reviewed = planReviewSnapshot().copy(
            peopleCount = 2,
            daysCount = 2,
            dietaryRestrictions = listOf("no dietary requirements"),
            proteinPreferences = listOf("chicken"),
        )
        coEvery {
            sessionRepository.getActiveSession("conv")
        } returns collectingSnapshot().copy(
            peopleCount = 2,
            daysCount = 2,
            proteinPreferences = listOf("chicken"),
        )
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("no dietary requirements"),
                proteinPreferences = null,
            )
        } returns ready
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns planJson()
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } returns reviewed

        val reply = coordinator.ingestUserMessage("conv", "No restrictions")

        assertTrue(reply.content.contains("generate recipes", ignoreCase = true))
        coVerify(exactly = 1) { sessionRepository.markPendingGeneration("session-1", PendingGenerationKind.PLAN) }
    }

    @Test
    fun `collecting no requirements completes slot collection`() = runTest {
        val ready = collectingSnapshot().copy(
            peopleCount = 3,
            daysCount = 2,
            dietaryRestrictions = listOf("no dietary requirements"),
            proteinPreferences = listOf("chicken"),
        )
        val reviewed = planReviewSnapshot().copy(
            peopleCount = 3,
            daysCount = 2,
            dietaryRestrictions = listOf("no dietary requirements"),
            proteinPreferences = listOf("chicken"),
        )
        coEvery {
            sessionRepository.getActiveSession("conv")
        } returns collectingSnapshot().copy(
            peopleCount = 3,
            daysCount = 2,
            proteinPreferences = listOf("chicken"),
        )
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("no dietary requirements"),
                proteinPreferences = null,
            )
        } returns ready
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns planJson()
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } returns reviewed

        val reply = coordinator.ingestUserMessage("conv", "No requirements")

        assertTrue(reply.content.contains("generate recipes", ignoreCase = true))
        coVerify(exactly = 1) { sessionRepository.markPendingGeneration("session-1", PendingGenerationKind.PLAN) }
    }

    @Test
    fun `collecting bare any as final protein answer completes slot collection`() = runTest {
        val ready = collectingSnapshot().copy(
            peopleCount = 2,
            daysCount = 2,
            dietaryRestrictions = listOf("no dietary requirements"),
            proteinPreferences = listOf("no protein preference"),
        )
        val reviewed = planReviewSnapshot().copy(
            peopleCount = 2,
            daysCount = 2,
            dietaryRestrictions = listOf("no dietary requirements"),
            proteinPreferences = listOf("no protein preference"),
        )
        coEvery {
            sessionRepository.getActiveSession("conv")
        } returns collectingSnapshot().copy(
            peopleCount = 2,
            daysCount = 2,
            dietaryRestrictions = listOf("no dietary requirements"),
        )
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = null,
                proteinPreferences = listOf("no protein preference"),
            )
        } returns ready
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns planJson()
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } returns reviewed

        val reply = coordinator.ingestUserMessage("conv", "Any")

        assertTrue(reply.content.contains("generate recipes", ignoreCase = true))
        coVerify(exactly = 1) { sessionRepository.markPendingGeneration("session-1", PendingGenerationKind.PLAN) }
    }

    @Test
    fun `collecting incompatible dietary and protein combination clears protein slot`() = runTest {
        val updated = collectingSnapshot().copy(
            peopleCount = 4,
            daysCount = 2,
            dietaryRestrictions = listOf("vegetarian"),
            proteinPreferences = emptyList(),
        )
        coEvery {
            sessionRepository.getActiveSession("conv")
        } returns collectingSnapshot().copy(
            peopleCount = 4,
            daysCount = 2,
            proteinPreferences = listOf("chicken"),
        )
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("vegetarian"),
                proteinPreferences = emptyList(),
            )
        } returns updated

        val reply = coordinator.ingestUserMessage("conv", "vegetarian")

        assertTrue(reply.content.contains("don't fit vegetarian", ignoreCase = true))
        assertTrue(reply.content.contains("no protein preference", ignoreCase = true))
        coVerify(exactly = 0) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
    }

    @Test
    fun `collecting allergen restriction does not invent conflicting protein`() = runTest {
        val updated = collectingSnapshot().copy(
            peopleCount = 4,
            daysCount = 4,
            dietaryRestrictions = listOf("egg free"),
            proteinPreferences = emptyList(),
        )
        coEvery {
            sessionRepository.getActiveSession("conv")
        } returns collectingSnapshot().copy(
            peopleCount = 4,
            daysCount = 4,
        )
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("egg free"),
                proteinPreferences = null,
            )
        } returns updated

        val reply = coordinator.ingestUserMessage("conv", "No egg")

        assertTrue(reply.content.contains("egg free", ignoreCase = true))
        assertTrue(reply.content.contains("What protein preferences should I use?", ignoreCase = true))
        assertFalse(reply.content.contains("don't fit egg free", ignoreCase = true))
        coVerify(exactly = 0) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
    }

    @Test
    fun `collecting mixed allergen and dietary phrasing does not invent negated restrictions`() = runTest {
        val updated = collectingSnapshot().copy(
            peopleCount = 3,
            daysCount = 5,
            dietaryRestrictions = listOf("gluten free", "egg free"),
            proteinPreferences = emptyList(),
        )
        coEvery {
            sessionRepository.getActiveSession("conv")
        } returns collectingSnapshot().copy(
            peopleCount = 3,
            daysCount = 5,
        )
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("gluten free", "egg free"),
                proteinPreferences = null,
            )
        } returns updated

        val reply = coordinator.ingestUserMessage("conv", "No eggs and gluten free")

        assertTrue(reply.content.contains("gluten free", ignoreCase = true))
        assertTrue(reply.content.contains("egg free", ignoreCase = true))
        assertFalse(reply.content.contains("no gluten free", ignoreCase = true))
        coVerify(exactly = 0) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
    }

    @Test
    fun `plan review generate recipes emits progress and recipes sequentially`() = runTest {
        val planReview = planReviewSnapshot()
        val afterDay1 = planReview.copy(
            status = MealPlanSessionStatus.RECIPES_IN_PROGRESS,
            activeDayIndex = 1,
            pendingGenerationKind = PendingGenerationKind.RECIPE,
            pendingGenerationDayIndex = 1,
            days = listOf(
                draftDay(dayIndex = 0, title = "Lemon chicken", status = MealPlanDayStatus.PERSISTED),
                draftDay(dayIndex = 1, title = "Beef bowls", status = MealPlanDayStatus.DRAFTED),
            ),
        )
        val completed = readyForFinalizeSnapshot(finalSummaryWritten = false)
        val emitted = mutableListOf<String>()

        coEvery { sessionRepository.getActiveSession("conv") } returns planReview
        coEvery { sessionRepository.getSession("session-1") } returns planReview
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returnsMany listOf(recipeJson("Lemon chicken"), recipeJson("Beef bowls"))
        coEvery { sessionRepository.persistRecipeDraft("session-1", 0, any(), any(), any()) } returns afterDay1
        coEvery { sessionRepository.persistRecipeDraft("session-1", 1, any(), any(), any()) } returns completed

        val reply = coordinator.ingestUserMessage("conv", "generate recipes", onPlannerMessage = { emitted += it })

        assertEquals(
            listOf(
                "Generating recipe 1 of 2…",
                expectedRecipeSection(0, "Lemon chicken"),
                "Generating recipe 2 of 2…",
                expectedRecipeSection(1, "Beef bowls"),
            ),
            emitted,
        )
        assertTrue(reply.content.contains("done meal planning", ignoreCase = true))
    }

    @Test
    fun `plan review generate recipes stops cleanly when session is cancelled mid run`() = runTest {
        val planReview = planReviewSnapshot()
        val cancelled = planReview.copy(status = MealPlanSessionStatus.CANCELLED)
        val emitted = mutableListOf<String>()

        coEvery { sessionRepository.getActiveSession("conv") } returns planReview
        coEvery { sessionRepository.getSession("session-1") } returns planReview
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns recipeJson("Lemon chicken")
        coEvery { sessionRepository.persistRecipeDraft("session-1", 0, any(), any(), any()) } returns cancelled

        val reply = coordinator.ingestUserMessage("conv", "generate recipes", onPlannerMessage = { emitted += it })

        assertTrue(reply.content.contains("cancelled this meal plan session", ignoreCase = true))
        assertEquals(listOf("Generating recipe 1 of 2…"), emitted)
    }

    @Test
    fun `plan review bare generate emits progress and recipes sequentially`() = runTest {
        val planReview = planReviewSnapshot()
        val afterDay1 = planReview.copy(
            status = MealPlanSessionStatus.RECIPES_IN_PROGRESS,
            activeDayIndex = 1,
            pendingGenerationKind = PendingGenerationKind.RECIPE,
            pendingGenerationDayIndex = 1,
            days = listOf(
                draftDay(dayIndex = 0, title = "Lemon chicken", status = MealPlanDayStatus.PERSISTED),
                draftDay(dayIndex = 1, title = "Beef bowls", status = MealPlanDayStatus.DRAFTED),
            ),
        )
        val completed = readyForFinalizeSnapshot(finalSummaryWritten = false)
        val emitted = mutableListOf<String>()

        coEvery { sessionRepository.getActiveSession("conv") } returns planReview
        coEvery { sessionRepository.getSession("session-1") } returns planReview
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returnsMany listOf(recipeJson("Lemon chicken"), recipeJson("Beef bowls"))
        coEvery { sessionRepository.persistRecipeDraft("session-1", 0, any(), any(), any()) } returns afterDay1
        coEvery { sessionRepository.persistRecipeDraft("session-1", 1, any(), any(), any()) } returns completed

        val reply = coordinator.ingestUserMessage("conv", "generate", onPlannerMessage = { emitted += it })

        assertEquals(
            listOf(
                "Generating recipe 1 of 2…",
                expectedRecipeSection(0, "Lemon chicken"),
                "Generating recipe 2 of 2…",
                expectedRecipeSection(1, "Beef bowls"),
            ),
            emitted,
        )
        assertTrue(reply.content.contains("done meal planning", ignoreCase = true))
    }

    @Test
    fun `plan review show current plan returns latest snapshot without generation`() = runTest {
        val planReview = planReviewSnapshot().copy(
            days = listOf(
                draftDay(dayIndex = 0, title = "Lemon chicken", status = MealPlanDayStatus.DRAFTED),
                draftDay(dayIndex = 1, title = "Turkey bowls", status = MealPlanDayStatus.DRAFTED),
            ),
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns planReview

        val reply = coordinator.ingestUserMessage("conv", "what's my current plan")

        assertTrue(reply.content.contains("Day 1: Lemon chicken", ignoreCase = true))
        assertTrue(reply.content.contains("Day 2: Turkey bowls", ignoreCase = true))
        assertTrue(reply.content.contains("generate recipes", ignoreCase = true))
        coVerify(exactly = 0) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
    }
    @Test
    fun `plan review change preferences returns to editable slot collection`() = runTest {
        val planReview = planReviewSnapshot()
        val editable = planReview.copy(status = MealPlanSessionStatus.COLLECTING_REQUIRED_SLOTS)
        coEvery { sessionRepository.getActiveSession("conv") } returns planReview
        coEvery { sessionRepository.returnToSlotCollection("session-1") } returns editable

        val reply = coordinator.ingestUserMessage("conv", "change preferences")

        assertTrue(reply.content.contains("Current plan details", ignoreCase = true))
        assertTrue(reply.content.contains("updated", ignoreCase = true))
        coVerify { sessionRepository.returnToSlotCollection("session-1") }
    }

    @Test
    fun `plan review prefer favourites returns to editable preference flow`() = runTest {
        val planReview = planReviewSnapshot()
        val editable = planReview.copy(
            status = MealPlanSessionStatus.COLLECTING_REQUIRED_SLOTS,
            favouriteRecipeMode = FavouriteRecipeMode.PREFER,
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns planReview
        coEvery { sessionRepository.returnToSlotCollection("session-1") } returns editable
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = null,
                proteinPreferences = null,
                favouriteRecipeMode = FavouriteRecipeMode.PREFER,
            )
        } returns editable

        val reply = coordinator.ingestUserMessage("conv", "prefer favourites")

        assertTrue(reply.content.contains("Current plan details", ignoreCase = true))
        assertFalse(reply.content.contains("saved favourites preferred", ignoreCase = true))
        coVerify { sessionRepository.returnToSlotCollection("session-1") }
        coVerify {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = null,
                proteinPreferences = null,
                favouriteRecipeMode = FavouriteRecipeMode.PREFER,
            )
        }
        coVerify(exactly = 0) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
    }

    @Test
    fun `ready plan favourite day redirects to future dedicated UI`() = runTest {
        val ready = readyForFinalizeSnapshot(finalSummaryWritten = false)
        coEvery { sessionRepository.getActiveSession("conv") } returns ready

        val reply = coordinator.ingestUserMessage("conv", "favourite day 1")

        assertTrue(reply.content.contains("dedicated favourites and recent meal plans screen", ignoreCase = true))
        assertTrue(reply.content.contains("Day 1: Chicken stir-fry", ignoreCase = true))
        coVerify(exactly = 0) { sessionRepository.setRecipeFavourite(any(), any(), any()) }
    }

    @Test
    fun `plan review favourite day redirects to future dedicated UI`() = runTest {
        val planReview = planReviewSnapshot()
        coEvery { sessionRepository.getActiveSession("conv") } returns planReview

        val reply = coordinator.ingestUserMessage("conv", "favourite day 2")

        assertTrue(reply.content.contains("dedicated favourites and recent meal plans screen", ignoreCase = true))
        assertTrue(reply.content.contains("Day 2: Beef bowls", ignoreCase = true))
        coVerify(exactly = 0) { sessionRepository.setRecipeFavourite(any(), any(), any()) }
    }

    @Test
    fun `plan review replacement emits working activity before draft update`() = runTest {
        val planReview = planReviewSnapshot()
        val replaced = planReview.copy(
            days = listOf(
                draftDay(dayIndex = 0, title = "Turkey skillet", status = MealPlanDayStatus.DRAFTED),
                draftDay(dayIndex = 1, title = "Beef bowls", status = MealPlanDayStatus.DRAFTED),
            ),
        )
        val activities = mutableListOf<MealPlannerActivity>()
        coEvery { sessionRepository.getActiveSession("conv") } returns planReview
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns replacementJson(dayIndex = 0, title = "Turkey skillet")
        coEvery { sessionRepository.replaceDayDraft("session-1", 0, "Turkey skillet", any(), any(), false) } returns replaced

        coordinator.ingestUserMessage(
            "conv",
            "replace day 1",
            onPlannerActivityChanged = { activities += it },
        )

        assertEquals(MealPlannerActivityState.WORKING, activities.single().state)
        assertTrue(activities.single().subtitle.contains("Replacing Lemon chicken in your plan", ignoreCase = true))
    }

    @Test
    fun `collecting help lists dietary options when dietary slot is missing`() = runTest {
        coEvery { sessionRepository.getActiveSession("conv") } returns collectingSnapshot().copy(
            peopleCount = 3,
            daysCount = 4,
            proteinPreferences = listOf("chicken"),
        )

        val reply = coordinator.ingestUserMessage("conv", "help")

        assertTrue(reply.content.contains("kid friendly", ignoreCase = true))
        assertTrue(reply.content.contains("gluten free", ignoreCase = true))
        assertTrue(reply.content.contains("no coriander", ignoreCase = true))
    }


    @Test
    fun `collecting no-op removal does not regenerate plan`() = runTest {
        val collecting = planReviewSnapshot().copy(
            status = MealPlanSessionStatus.COLLECTING_REQUIRED_SLOTS,
            dietaryRestrictions = listOf("kid friendly"),
            proteinPreferences = listOf("beef"),
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns collecting
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = null,
                proteinPreferences = null,
            )
        } returns collecting

        val reply = coordinator.ingestUserMessage("conv", "remove gluten free")

        assertTrue(reply.content.contains("current plan details", ignoreCase = true))
        coVerify(exactly = 0) { sessionRepository.markPendingGeneration("session-1", PendingGenerationKind.PLAN) }
        coVerify(exactly = 0) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
    }
    @Test
    fun `collecting state can remove a single dietary restriction while preserving others`() = runTest {
        val collecting = planReviewSnapshot().copy(
            status = MealPlanSessionStatus.COLLECTING_REQUIRED_SLOTS,
            dietaryRestrictions = listOf("kid friendly", "gluten free"),
            proteinPreferences = listOf("beef", "pork"),
        )
        val reviewed = planReviewSnapshot().copy(
            dietaryRestrictions = listOf("kid friendly"),
            proteinPreferences = listOf("beef", "pork"),
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns collecting
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("kid friendly"),
                proteinPreferences = null,
            )
        } returns reviewed
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns planJson()
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } returns reviewed

        val reply = coordinator.ingestUserMessage("conv", "Remove gluten free")

        assertTrue(reply.content.contains("kid friendly", ignoreCase = true))
        assertFalse(reply.content.contains("(kid friendly, gluten free)", ignoreCase = true))
        coVerify(exactly = 1) { sessionRepository.markPendingGeneration("session-1", PendingGenerationKind.PLAN) }
    }

    @Test
    fun `collecting state can remove synthetic no free restriction without dropping canonical restriction`() = runTest {
        val collecting = planReviewSnapshot().copy(
            status = MealPlanSessionStatus.COLLECTING_REQUIRED_SLOTS,
            dietaryRestrictions = listOf("gluten free", "egg free", "no gluten free"),
            proteinPreferences = listOf("beef", "chicken"),
        )
        val reviewed = planReviewSnapshot().copy(
            dietaryRestrictions = listOf("gluten free", "egg free"),
            proteinPreferences = listOf("beef", "chicken"),
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns collecting
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("gluten free", "egg free"),
                proteinPreferences = null,
            )
        } returns reviewed
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns planJson()
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } returns reviewed

        val reply = coordinator.ingestUserMessage("conv", "Remove no gluten free")

        assertTrue(reply.content.contains("gluten free", ignoreCase = true))
        assertTrue(reply.content.contains("egg free", ignoreCase = true))
        assertFalse(reply.content.contains("no gluten free", ignoreCase = true))
        coVerify(exactly = 1) { sessionRepository.markPendingGeneration("session-1", PendingGenerationKind.PLAN) }
    }

    @Test
    fun `collecting state can remove stored raw ingredient exclusions`() = runTest {
        val collecting = planReviewSnapshot().copy(
            status = MealPlanSessionStatus.COLLECTING_REQUIRED_SLOTS,
            dietaryRestrictions = listOf("egg free", "no chicken"),
            proteinPreferences = listOf("beef"),
        )
        val reviewed = planReviewSnapshot().copy(
            dietaryRestrictions = listOf("egg free"),
            proteinPreferences = listOf("beef"),
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns collecting
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("egg free"),
                proteinPreferences = null,
            )
        } returns reviewed
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns planJson()
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } returns reviewed

        coordinator.ingestUserMessage("conv", "Remove no chicken")

        coVerify(exactly = 1) {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("egg free"),
                proteinPreferences = null,
            )
        }
        coVerify(exactly = 1) { sessionRepository.markPendingGeneration("session-1", PendingGenerationKind.PLAN) }
    }

    @Test
    fun `collecting state keeps protein preferences when removing raw exclusion with matching protein name`() = runTest {
        val collecting = planReviewSnapshot().copy(
            status = MealPlanSessionStatus.COLLECTING_REQUIRED_SLOTS,
            dietaryRestrictions = listOf("no chicken"),
            proteinPreferences = listOf("chicken"),
        )
        val reviewed = planReviewSnapshot().copy(
            dietaryRestrictions = emptyList(),
            proteinPreferences = listOf("chicken"),
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns collecting
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = emptyList(),
                proteinPreferences = null,
            )
        } returns reviewed
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns planJson()
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } returns reviewed

        coordinator.ingestUserMessage("conv", "Remove no chicken")

        coVerify(exactly = 1) {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = emptyList(),
                proteinPreferences = null,
            )
        }
    }

    @Test
    fun `collecting state can remove no dietary requirements marker`() = runTest {
        val collecting = collectingSnapshot().copy(
            peopleCount = 3,
            daysCount = 5,
            dietaryRestrictions = listOf("no dietary requirements"),
            proteinPreferences = listOf("chicken"),
        )
        val updated = collecting.copy(dietaryRestrictions = emptyList())
        coEvery { sessionRepository.getActiveSession("conv") } returns collecting
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = emptyList(),
                proteinPreferences = null,
            )
        } returns updated

        val reply = coordinator.ingestUserMessage("conv", "Remove no dietary requirements")

        assertTrue(reply.content.contains("dietary requirements", ignoreCase = true))
        assertFalse(reply.content.contains("no dietary requirements", ignoreCase = true))
        coVerify(exactly = 0) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
    }

    @Test
    fun `collecting state prefer favourites stays in editable flow until generate`() = runTest {
        val collecting = planReviewSnapshot().copy(status = MealPlanSessionStatus.COLLECTING_REQUIRED_SLOTS)
        val updated = collecting.copy(favouriteRecipeMode = FavouriteRecipeMode.PREFER)
        coEvery { sessionRepository.getActiveSession("conv") } returns collecting
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = null,
                proteinPreferences = null,
                favouriteRecipeMode = FavouriteRecipeMode.PREFER,
            )
        } returns updated

        val reply = coordinator.ingestUserMessage("conv", "prefer favourites")

        assertTrue(reply.content.contains("Current plan details", ignoreCase = true))
        assertFalse(reply.content.contains("saved favourites preferred", ignoreCase = true))
        coVerify(exactly = 0) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
    }

    @Test
    fun `collecting state can replace a protein in one message`() = runTest {
        val collecting = planReviewSnapshot().copy(
            status = MealPlanSessionStatus.COLLECTING_REQUIRED_SLOTS,
            dietaryRestrictions = listOf("egg free"),
            proteinPreferences = listOf("beef"),
        )
        val reviewed = planReviewSnapshot().copy(
            dietaryRestrictions = listOf("egg free"),
            proteinPreferences = listOf("salmon"),
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns collecting
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = null,
                proteinPreferences = listOf("salmon"),
            )
        } returns reviewed
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns planJson()
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } returns reviewed

        coordinator.ingestUserMessage("conv", "remove beef and add salmon")

        coVerify(exactly = 1) {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = null,
                proteinPreferences = listOf("salmon"),
            )
        }
    }

    @Test
    fun `collecting state show current plan keeps saved draft visible`() = runTest {
        val collecting = planReviewSnapshot().copy(status = MealPlanSessionStatus.COLLECTING_REQUIRED_SLOTS)
        coEvery { sessionRepository.getActiveSession("conv") } returns collecting

        val reply = coordinator.ingestUserMessage("conv", "show current plan")

        assertTrue(reply.content.contains("Day 1: Lemon chicken", ignoreCase = true))
        assertTrue(reply.content.contains("Day 2: Beef bowls", ignoreCase = true))
        assertTrue(reply.content.contains("Reply with any updated people count", ignoreCase = true))
        coVerify(exactly = 0) { sessionRepository.updateRequiredSlots(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `collecting state favourite commands redirect to future dedicated UI`() = runTest {
        val collecting = readyForFinalizeSnapshot(finalSummaryWritten = false).copy(
            status = MealPlanSessionStatus.COLLECTING_REQUIRED_SLOTS,
            favouriteRecipeMode = FavouriteRecipeMode.AVOID,
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns collecting

        val reply = coordinator.ingestUserMessage("conv", "unfavourite day 2")

        assertTrue(reply.content.contains("dedicated favourites and recent meal plans screen", ignoreCase = true))
        assertFalse(reply.content.contains("saved favourites avoided", ignoreCase = true))
        coVerify(exactly = 0) { sessionRepository.setRecipeFavourite(any(), any(), any()) }
        coVerify(exactly = 0) { sessionRepository.updateRequiredSlots(any(), any(), any(), any(), any()) }
    }
    @Test
    fun `collecting state generate rebuilds plan instead of looping edit prompt`() = runTest {
        val collecting = planReviewSnapshot().copy(status = MealPlanSessionStatus.COLLECTING_REQUIRED_SLOTS)
        val reviewed = planReviewSnapshot().copy(
            days = listOf(
                draftDay(dayIndex = 0, title = "Lemon chicken", status = MealPlanDayStatus.DRAFTED),
                draftDay(dayIndex = 1, title = "Beef bowls", status = MealPlanDayStatus.DRAFTED),
            ),
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns collecting
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = null,
                proteinPreferences = null,
            )
        } returns collecting
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns planJson()
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } returns reviewed

        val reply = coordinator.ingestUserMessage("conv", "generate")

        assertTrue(reply.content.contains("Day 1: Lemon chicken", ignoreCase = true))
        assertTrue(reply.content.contains("generate recipes", ignoreCase = true))
        coVerify(exactly = 1) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
    }
    @Test
    fun `interrupted recipe generation requires explicit resume`() = runTest {
        val inProgress = planReviewSnapshot().copy(
            status = MealPlanSessionStatus.RECIPES_IN_PROGRESS,
            activeDayIndex = 1,
            pendingGenerationKind = PendingGenerationKind.RECIPE,
            pendingGenerationDayIndex = 1,
            days = listOf(
                draftDay(dayIndex = 0, title = "Lemon chicken", status = MealPlanDayStatus.PERSISTED),
                draftDay(dayIndex = 1, title = "Beef bowls", status = MealPlanDayStatus.DRAFTED),
            ),
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns inProgress

        val reply = coordinator.ingestUserMessage("conv", "hello")

        assertTrue(reply.content.contains("generate recipes", ignoreCase = true))
        assertTrue(reply.content.contains("Day 2 of 2", ignoreCase = true))
    }

    @Test
    fun `interrupted replacement generation prompts for retry`() = runTest {
        val interrupted = readyForFinalizeSnapshot(finalSummaryWritten = false).copy(
            status = MealPlanSessionStatus.RECIPES_IN_PROGRESS,
            activeDayIndex = 0,
            pendingGenerationKind = PendingGenerationKind.REPLACEMENT,
            pendingGenerationDayIndex = 0,
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns interrupted

        val reply = coordinator.ingestUserMessage("conv", "hello")

        assertTrue(reply.content.contains("retry", ignoreCase = true))
        assertTrue(reply.content.contains("replace day 1", ignoreCase = true))
    }

    @Test
    fun `retry resumes interrupted plan review replacement without generating recipes`() = runTest {
        val interrupted = planReviewSnapshot().copy(
            status = MealPlanSessionStatus.RECIPES_IN_PROGRESS,
            pendingGenerationKind = PendingGenerationKind.REPLACEMENT,
            pendingGenerationDayIndex = 0,
            activeDayIndex = 0,
        )
        val replaced = interrupted.copy(
            status = MealPlanSessionStatus.PLAN_REVIEW,
            pendingGenerationKind = null,
            pendingGenerationDayIndex = null,
            activeDayIndex = null,
            days = listOf(
                draftDay(dayIndex = 0, title = "Pan-Seared Chicken", status = MealPlanDayStatus.DRAFTED),
                draftDay(dayIndex = 1, title = "Beef bowls", status = MealPlanDayStatus.DRAFTED),
            ),
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns interrupted
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns replacementJson(dayIndex = 1, title = "Pan-Seared Chicken")
        coEvery { sessionRepository.replaceDayDraft("session-1", 0, "Pan-Seared Chicken", any(), any(), false) } returns replaced

        val reply = coordinator.ingestUserMessage("conv", "retry")

        assertTrue(reply.content.contains("Updated plan: Day 1 changed from Lemon chicken to Pan-Seared Chicken.", ignoreCase = true))
        coVerify(exactly = 0) { sessionRepository.persistRecipeDraft(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `retry resumes interrupted replacement generation`() = runTest {
        val interrupted = readyForFinalizeSnapshot(finalSummaryWritten = false).copy(
            status = MealPlanSessionStatus.RECIPES_IN_PROGRESS,
            activeDayIndex = 0,
            pendingGenerationKind = PendingGenerationKind.REPLACEMENT,
            pendingGenerationDayIndex = 0,
        )
        val replaced = interrupted.copy(
            status = MealPlanSessionStatus.PLAN_REVIEW,
            pendingGenerationKind = null,
            pendingGenerationDayIndex = null,
            activeDayIndex = null,
            days = listOf(
                draftDay(dayIndex = 0, title = "Pan-Seared Chicken", status = MealPlanDayStatus.DRAFTED),
                draftDay(dayIndex = 1, title = "Chicken curry", status = MealPlanDayStatus.PERSISTED),
            ),
        )
        val completed = readyForFinalizeSnapshot(finalSummaryWritten = false).copy(
            days = listOf(
                draftDay(dayIndex = 0, title = "Pan-Seared Chicken", status = MealPlanDayStatus.PERSISTED),
                draftDay(dayIndex = 1, title = "Chicken curry", status = MealPlanDayStatus.PERSISTED),
            ),
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns interrupted
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returnsMany listOf(
            replacementJson(dayIndex = 1, title = "Pan-Seared Chicken"),
            recipeJson("Pan-Seared Chicken"),
        )
        coEvery { sessionRepository.replaceDayDraft("session-1", 0, "Pan-Seared Chicken", any(), any(), true) } returns replaced
        coEvery { sessionRepository.persistRecipeDraft("session-1", 0, any(), any(), any()) } returns completed

        val reply = coordinator.ingestUserMessage("conv", "Retry")

        assertTrue(reply.content.contains("I replaced Day 1", ignoreCase = true))
        assertTrue(reply.content.contains("Pan-Seared Chicken", ignoreCase = true))
        coVerify { sessionRepository.markPendingGeneration("session-1", PendingGenerationKind.REPLACEMENT, 0) }
    }

    @Test
    fun `plan review activity exposes planner smart replies`() = runTest {
        coEvery { sessionRepository.getActiveSession("conv") } returns planReviewSnapshot()

        val activity = coordinator.activeSessionActivity("conv")

        assertEquals(
            listOf("generate recipes", "show current plan", "replace day 1", "change preferences", "help"),
            activity?.suggestions?.map { it.command },
        )
    }

    @Test
    fun `plan review help omits favourite bias affordances`() = runTest {
        coEvery { sessionRepository.getActiveSession("conv") } returns planReviewSnapshot()

        val reply = coordinator.ingestUserMessage("conv", "help")

        assertTrue(reply.content.contains("replace day 1", ignoreCase = true))
        assertFalse(reply.content.contains("prefer favourites", ignoreCase = true))
        assertFalse(reply.content.contains("include favourites", ignoreCase = true))
        assertFalse(reply.content.contains("avoid favourites", ignoreCase = true))
    }

    @Test
    fun `ready help omits favourite bias affordances`() = runTest {
        coEvery { sessionRepository.getActiveSession("conv") } returns readyForFinalizeSnapshot(finalSummaryWritten = false)

        val reply = coordinator.ingestUserMessage("conv", "help")

        assertTrue(reply.content.contains("done meal planning", ignoreCase = true))
        assertFalse(reply.content.contains("prefer favourites", ignoreCase = true))
        assertFalse(reply.content.contains("include favourites", ignoreCase = true))
        assertFalse(reply.content.contains("avoid favourites", ignoreCase = true))
    }

    @Test
    fun `collecting activity exposes starter preference smart replies`() = runTest {
        coEvery { sessionRepository.getActiveSession("conv") } returns collectingSnapshot()

        val activity = coordinator.activeSessionActivity("conv")

        assertEquals(
            listOf(
                "2 people", "3 people", "4 people", "6 people", "8 people",
                "4 days", "7 days",
                "no dietary requirements", "kid friendly", "gluten free",
                "no protein preference", "chicken", "beef mince",
                "help", "cancel plan",
            ),
            activity?.suggestions?.map { it.command },
        )
    }

    @Test
    fun `ready activity exposes finalize smart replies`() = runTest {
        coEvery { sessionRepository.getActiveSession("conv") } returns readyForFinalizeSnapshot(finalSummaryWritten = false)

        val activity = coordinator.activeSessionActivity("conv")

        assertEquals(
            listOf("show current plan", "done meal planning", "regenerate day 1", "replace day 1", "help"),
            activity?.suggestions?.map { it.command },
        )
    }

    @Test
    fun `collecting activity exposes protein examples when only protein is missing`() = runTest {
        coEvery { sessionRepository.getActiveSession("conv") } returns collectingSnapshot().copy(
            peopleCount = 3,
            daysCount = 4,
            dietaryRestrictions = listOf("low lactose"),
        )

        val activity = coordinator.activeSessionActivity("conv")

        assertEquals(
            listOf(
                "no protein preference", "chicken", "beef mince", "beef", "lamb", "pork",
                "help", "cancel plan",
            ),
            activity?.suggestions?.map { it.command },
        )
    }

    @Test
    fun `collecting activity exposes expanded dietary smart replies`() = runTest {
        coEvery { sessionRepository.getActiveSession("conv") } returns collectingSnapshot().copy(
            peopleCount = 3,
            daysCount = 4,
            proteinPreferences = listOf("chicken"),
        )

        val activity = coordinator.activeSessionActivity("conv")

        assertEquals(
            listOf(
                "no dietary requirements", "kid friendly", "gluten free", "nut free", "vegetarian", "vegan",
                "help", "cancel plan",
            ),
            activity?.suggestions?.map { it.command },
        )
    }

    @Test
    fun `collecting activity filters protein smart replies for vegetarian plans`() = runTest {
        coEvery { sessionRepository.getActiveSession("conv") } returns collectingSnapshot().copy(
            peopleCount = 3,
            daysCount = 4,
            dietaryRestrictions = listOf("vegetarian"),
        )

        val activity = coordinator.activeSessionActivity("conv")

        assertEquals(
            listOf(
                "no protein preference", "tofu", "eggs", "chickpeas",
                "help", "cancel plan",
            ),
            activity?.suggestions?.map { it.command },
        )
    }

    @Test
    fun `interrupted replacement activity exposes retry smart replies`() = runTest {
        val interrupted = readyForFinalizeSnapshot(finalSummaryWritten = false).copy(
            status = MealPlanSessionStatus.RECIPES_IN_PROGRESS,
            pendingGenerationKind = PendingGenerationKind.REPLACEMENT,
            pendingGenerationDayIndex = 1,
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns interrupted

        val activity = coordinator.activeSessionActivity("conv")

        assertEquals(
            listOf("retry", "replace day 2", "show current plan", "help", "cancel plan"),
            activity?.suggestions?.map { it.command },
        )
    }

    @Test
    fun `active session show current plan returns latest persisted snapshot`() = runTest {
        val active = readyForFinalizeSnapshot(finalSummaryWritten = false)
        coEvery { sessionRepository.getActiveSession("conv") } returns active

        val reply = coordinator.ingestUserMessage("conv", "show current plan")

        assertTrue(reply.content.contains("Day 1: Chicken stir-fry", ignoreCase = true))
        assertTrue(reply.content.contains("Day 2: Chicken curry", ignoreCase = true))
        assertTrue(reply.content.contains("done meal planning", ignoreCase = true))
        coVerify(exactly = 0) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
    }
    @Test
    fun `interrupted regenerate day prompts for retry`() = runTest {
        val interrupted = readyForFinalizeSnapshot(finalSummaryWritten = false).copy(
            status = MealPlanSessionStatus.RECIPES_IN_PROGRESS,
            activeDayIndex = 0,
            pendingGenerationKind = PendingGenerationKind.RECIPE,
            pendingGenerationDayIndex = 0,
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns interrupted

        val reply = coordinator.ingestUserMessage("conv", "hello")

        assertTrue(reply.content.contains("retry", ignoreCase = true))
        assertTrue(reply.content.contains("regenerate day 1", ignoreCase = true))
    }

    @Test
    fun `replace day after recipe generation accepts one based replacement JSON`() = runTest {
        val active = readyForFinalizeSnapshot(finalSummaryWritten = false)
        val replaced = active.copy(
            days = listOf(
                draftDay(dayIndex = 0, title = "Chicken stir-fry", status = MealPlanDayStatus.PERSISTED),
                draftDay(dayIndex = 1, title = "Turkey skillet", status = MealPlanDayStatus.DRAFTED),
            ),
        )
        val persisted = active.copy(
            days = listOf(
                draftDay(dayIndex = 0, title = "Chicken stir-fry", status = MealPlanDayStatus.PERSISTED),
                draftDay(dayIndex = 1, title = "Turkey skillet", status = MealPlanDayStatus.PERSISTED),
            ),
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns active
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returnsMany listOf(
            replacementJson(dayIndex = 2, title = "Turkey skillet"),
            recipeJson("Turkey skillet"),
        )
        coEvery { sessionRepository.replaceDayDraft("session-1", 1, "Turkey skillet", any(), any(), true) } returns replaced
        coEvery { sessionRepository.persistRecipeDraft("session-1", 1, any(), any(), any()) } returns persisted

        val reply = coordinator.ingestUserMessage("conv", "replace day 2")
        assertTrue(reply.content.contains("Updated plan: Day 2 changed from Chicken curry to Turkey skillet.", ignoreCase = true))
        assertTrue(reply.content.contains("Day 1: Chicken stir-fry", ignoreCase = true))
        assertTrue(reply.content.contains("Day 2: Turkey skillet", ignoreCase = true))

        assertTrue(reply.content.contains("I replaced Day 2", ignoreCase = true))
        assertTrue(reply.content.contains("Turkey skillet", ignoreCase = true))
        coVerify { sessionRepository.replaceDayDraft("session-1", 1, "Turkey skillet", any(), any(), true) }
    }

    @Test
    fun `replace day beyond current plan range returns friendly guidance`() = runTest {
        val active = readyForFinalizeSnapshot(finalSummaryWritten = false)
        coEvery { sessionRepository.getActiveSession("conv") } returns active

        val reply = coordinator.ingestUserMessage("conv", "replace day 6")

        assertTrue(reply.content.contains("can only replace", ignoreCase = true))
        assertTrue(reply.content.contains("6", ignoreCase = true))
        assertFalse(reply.content.contains("Invalid day index", ignoreCase = true))
        coVerify(exactly = 0) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
    }

    @Test
    fun `regenerate day repeats meal title and shows current plan snapshot`() = runTest {
        val active = readyForFinalizeSnapshot(finalSummaryWritten = false)
        val persisted = active.copy(
            days = listOf(
                draftDay(dayIndex = 0, title = "Chicken stir-fry", status = MealPlanDayStatus.PERSISTED),
                draftDay(dayIndex = 1, title = "Chicken curry", status = MealPlanDayStatus.PERSISTED),
            ),
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns active
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns recipeJson("Chicken curry")
        coEvery { sessionRepository.persistRecipeDraft("session-1", 1, any(), any(), any()) } returns persisted

        val reply = coordinator.ingestUserMessage("conv", "regenerate day 2")

        assertTrue(reply.content.contains("I regenerated Day 2", ignoreCase = true))
        assertTrue(reply.content.contains("Day 2 recipe regenerated; the meal choice stayed the same: Chicken curry.", ignoreCase = true))
        assertTrue(reply.content.contains("Day 1: Chicken stir-fry", ignoreCase = true))
        assertTrue(reply.content.contains("Day 2: Chicken curry", ignoreCase = true))
    }
    @Test
    fun `ingestUserMessage waits while generation is already running`() = runTest {
        val ready = collectingSnapshot().copy(
            peopleCount = 4,
            daysCount = 2,
            dietaryRestrictions = listOf("low lactose"),
            proteinPreferences = listOf("chicken"),
        )
        val collecting = collectingSnapshot().copy(peopleCount = 4, daysCount = 2)
        val inFlight = ready.copy(pendingGenerationKind = PendingGenerationKind.PLAN)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        coEvery { sessionRepository.getActiveSession("conv") } returnsMany listOf(collecting, inFlight)
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("low lactose"),
                proteinPreferences = listOf("chicken"),
            )
        } returns ready
        coEvery { sessionRepository.markGenerationFailure("session-1", null, "PLAN_NO_OUTPUT", "The model did not return a plan.") } returns ready
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } coAnswers {
            started.complete(Unit)
            release.await()
            ""
        }

        val first = backgroundScope.async { coordinator.ingestUserMessage("conv", "low lactose, chicken") }
        started.await()

        val second = coordinator.ingestUserMessage("conv", "hello")

        assertTrue(second.content.contains("still building", ignoreCase = true))
        release.complete(Unit)
        first.await()
    }

    @Test
    fun `regenerate day recipe uses non-thinking structured generation`() = runTest {
        val failed = readyForFinalizeSnapshot(finalSummaryWritten = false).copy(
            days = readyForFinalizeSnapshot(finalSummaryWritten = false).days.map { day ->
                if (day.dayIndex == 0) {
                    day.copy(
                        status = MealPlanDayStatus.FAILED,
                        lastErrorCode = "RECIPE_NO_OUTPUT",
                        lastErrorMessage = "The model did not return a recipe.",
                    )
                } else {
                    day
                }
            },
            pendingGenerationKind = PendingGenerationKind.RECIPE,
            pendingGenerationDayIndex = 0,
            activeDayIndex = 0,
        )

        coEvery { sessionRepository.getActiveSession("conv") } returns failed
        coEvery { sessionRepository.markGenerationFailure("session-1", 0, "RECIPE_NO_OUTPUT", "The model did not return a recipe.") } returns failed
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns ""

        val reply = coordinator.ingestUserMessage("conv", "regenerate day 1")

        assertTrue(reply.content.contains("didn't return a recipe", ignoreCase = true))
        coVerify(exactly = 1) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
    }

    @Test
    fun `plan generation failure with empty draft shows recovery message and cannot finalize`() = runTest {
        val collecting = collectingSnapshot().copy(peopleCount = 4, daysCount = 2)
        val ready = collecting.copy(
            dietaryRestrictions = listOf("low lactose"),
            proteinPreferences = listOf("chicken"),
        )
        val failedPlan = planReviewSnapshot().copy(
            days = emptyList(),
            pendingGenerationKind = null,
            pendingGenerationDayIndex = null,
        )
        coEvery { sessionRepository.getActiveSession("conv") } returnsMany listOf(collecting, failedPlan, failedPlan)
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("low lactose"),
                proteinPreferences = listOf("chicken"),
            )
        } returns ready
        // After all retry attempts exhausted, markGenerationFailure is called
        coEvery { sessionRepository.markGenerationFailure("session-1", null, "PLAN_NO_OUTPUT", "The model did not return a plan.") } returns failedPlan
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns ""

        val first = coordinator.ingestUserMessage("conv", "low lactose, chicken")
        val second = coordinator.ingestUserMessage("conv", "help")
        val third = coordinator.ingestUserMessage("conv", "show current plan")

        assertTrue(first.content.contains("couldn't build the meal plan", ignoreCase = true))
        assertTrue(second.content.contains("couldn't build the meal plan yet", ignoreCase = true))
        assertTrue(third.content.contains("couldn't build the meal plan", ignoreCase = true))
        coVerify(exactly = 0) { sessionRepository.completeSession(any()) }
        coVerify(exactly = 5) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
    }

    @Test
    fun `ingestUserMessage finalizes completed meal plan and writes summary memory`() = runTest {
        val active = readyForFinalizeSnapshot(finalSummaryWritten = false)
        val completed = active.copy(status = MealPlanSessionStatus.COMPLETED, completedAt = 1234L)
        coEvery { sessionRepository.getActiveSession("conv") } returns active
        coEvery { sessionRepository.completeSession("session-1") } returns completed
        coEvery { sessionRepository.buildFinalSummary("session-1") } returns "Created a 2-day meal plan."
        coEvery { embeddingEngine.embedDocument("Created a 2-day meal plan.") } returns floatArrayOf(1f, 2f)
        coEvery { sessionRepository.markFinalSummaryWritten("session-1") } returns Unit

        val reply = coordinator.ingestUserMessage("conv", "done meal planning")

        assertTrue(reply.content.contains("finalized", ignoreCase = true))
        coVerify { sessionRepository.completeSession("session-1") }
        coVerify { sessionRepository.buildFinalSummary("session-1") }
        coVerify { sessionRepository.markFinalSummaryWritten("session-1") }
        coVerify(exactly = 1) { memoryRepository.addEpisodicMemory("conv", "Created a 2-day meal plan.", any(), "app_generated") }
    }

    @Test
    fun `ingestUserMessage finalise finalizes completed meal plan`() = runTest {
        val active = readyForFinalizeSnapshot(finalSummaryWritten = false)
        val completed = active.copy(status = MealPlanSessionStatus.COMPLETED, completedAt = 1234L)
        coEvery { sessionRepository.getActiveSession("conv") } returns active
        coEvery { sessionRepository.completeSession("session-1") } returns completed
        coEvery { sessionRepository.buildFinalSummary("session-1") } returns "Created a 2-day meal plan."
        coEvery { embeddingEngine.embedDocument("Created a 2-day meal plan.") } returns floatArrayOf(1f, 2f)
        coEvery { sessionRepository.markFinalSummaryWritten("session-1") } returns Unit

        val reply = coordinator.ingestUserMessage("conv", "finalise")

        assertTrue(reply.content.contains("finalized", ignoreCase = true))
        coVerify { sessionRepository.completeSession("session-1") }
        coVerify { sessionRepository.buildFinalSummary("session-1") }
        coVerify { sessionRepository.markFinalSummaryWritten("session-1") }
    }

    @Test
    fun `blank plan output retries and succeeds on second attempt`() = runTest {
        val collecting = collectingSnapshot().copy(peopleCount = 4, daysCount = 2)
        val ready = collecting.copy(
            dietaryRestrictions = listOf("low lactose"),
            proteinPreferences = listOf("chicken"),
        )
        val reviewed = planReviewSnapshot()
        coEvery { sessionRepository.getActiveSession("conv") } returns collecting
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("low lactose"),
                proteinPreferences = listOf("chicken"),
            )
        } returns ready
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returnsMany listOf("", planJson())
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } returns reviewed

        val reply = coordinator.ingestUserMessage("conv", "low lactose, chicken")

        assertTrue(reply.content.contains("Chicken", ignoreCase = true))
        coVerify(exactly = 2) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
        coVerify(exactly = 1) { sessionRepository.savePlanDraft("session-1", any()) }
        coVerify(exactly = 0) { sessionRepository.markGenerationFailure(any(), any(), any(), any()) }
    }

    @Test
    fun `invalid plan JSON retries and succeeds on second attempt`() = runTest {
        val collecting = collectingSnapshot().copy(peopleCount = 4, daysCount = 2)
        val ready = collecting.copy(
            dietaryRestrictions = listOf("low lactose"),
            proteinPreferences = listOf("chicken"),
        )
        val reviewed = planReviewSnapshot()
        coEvery { sessionRepository.getActiveSession("conv") } returns collecting
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("low lactose"),
                proteinPreferences = listOf("chicken"),
            )
        } returns ready
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returnsMany listOf("not valid json at all", planJson())
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } returns reviewed

        val reply = coordinator.ingestUserMessage("conv", "low lactose, chicken")

        assertTrue(reply.content.contains("Chicken", ignoreCase = true))
        coVerify(exactly = 2) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
        coVerify(exactly = 1) { sessionRepository.savePlanDraft("session-1", any()) }
        coVerify(exactly = 0) { sessionRepository.markGenerationFailure(any(), any(), any(), any()) }
    }

    @Test
    fun `all plan generation attempts exhausted with blank output shows terminal recovery`() = runTest {
        val collecting = collectingSnapshot().copy(peopleCount = 4, daysCount = 2)
        val ready = collecting.copy(
            dietaryRestrictions = listOf("low lactose"),
            proteinPreferences = listOf("chicken"),
        )
        val failedPlan = planReviewSnapshot().copy(
            days = emptyList(),
            pendingGenerationKind = null,
            pendingGenerationDayIndex = null,
        )
        coEvery { sessionRepository.getActiveSession("conv") } returnsMany listOf(collecting, failedPlan)
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("low lactose"),
                proteinPreferences = listOf("chicken"),
            )
        } returns ready
        coEvery { sessionRepository.markGenerationFailure("session-1", null, "PLAN_NO_OUTPUT", "The model did not return a plan.") } returns failedPlan
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns ""

        val reply = coordinator.ingestUserMessage("conv", "low lactose, chicken")

        assertTrue(reply.content.contains("couldn't build the meal plan", ignoreCase = true))
        coVerify(exactly = 5) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
        coVerify(exactly = 1) { sessionRepository.markGenerationFailure("session-1", null, "PLAN_NO_OUTPUT", "The model did not return a plan.") }
        coVerify(exactly = 0) { sessionRepository.savePlanDraft(any(), any()) }
    }

    @Test
    fun `a Stop during plan generation reports cancellation and is not retried`() = runTest {
        // #2504: a Stop makes generateOnce throw CancellationException. The planner must read that as a cancel:
        // one attempt, PLAN_CANCELLED, and no fresh inference run after the Stop.
        val collecting = collectingSnapshot().copy(peopleCount = 4, daysCount = 2)
        val ready = collecting.copy(
            dietaryRestrictions = listOf("low lactose"),
            proteinPreferences = listOf("chicken"),
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns collecting andThen ready
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("low lactose"),
                proteinPreferences = listOf("chicken"),
            )
        } returns ready
        coEvery { sessionRepository.markGenerationFailure("session-1", null, "PLAN_CANCELLED", "Generation job was cancelled") } returns ready
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } throws
            kotlinx.coroutines.CancellationException("one-shot stopped")

        val reply = coordinator.ingestUserMessage("conv", "low lactose, chicken")

        assertTrue(reply.content.contains("interrupted", ignoreCase = true))
        coVerify(exactly = 1) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
        coVerify(exactly = 1) { sessionRepository.markGenerationFailure("session-1", null, "PLAN_CANCELLED", "Generation job was cancelled") }
        coVerify(exactly = 0) { sessionRepository.markGenerationFailure(any(), any(), "PLAN_NO_OUTPUT", any()) }
        coVerify(exactly = 0) { sessionRepository.savePlanDraft(any(), any()) }
    }

    @Test
    fun `all plan generation attempts exhausted with invalid JSON shows terminal recovery`() = runTest {
        val collecting = collectingSnapshot().copy(peopleCount = 4, daysCount = 2)
        val ready = collecting.copy(
            dietaryRestrictions = listOf("low lactose"),
            proteinPreferences = listOf("chicken"),
        )
        val failedPlan = planReviewSnapshot().copy(
            days = emptyList(),
            pendingGenerationKind = null,
            pendingGenerationDayIndex = null,
        )
        coEvery { sessionRepository.getActiveSession("conv") } returnsMany listOf(collecting, failedPlan)
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("low lactose"),
                proteinPreferences = listOf("chicken"),
            )
        } returns ready
        coEvery { sessionRepository.markGenerationFailure("session-1", null, "PLAN_JSON_INVALID", any()) } returns failedPlan
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns "invalid json"

        val reply = coordinator.ingestUserMessage("conv", "low lactose, chicken")

        assertTrue(reply.content.contains("couldn't build the meal plan", ignoreCase = true))
        coVerify(exactly = 5) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
        coVerify(exactly = 1) { sessionRepository.markGenerationFailure("session-1", null, "PLAN_JSON_INVALID", any()) }
        coVerify(exactly = 0) { sessionRepository.savePlanDraft(any(), any()) }
    }

    @Test
    fun `variety repair failure does not trigger outer retry`() = runTest {
        val emptyPlanReview = planReviewSnapshot().copy(days = emptyList())
        coEvery { sessionRepository.getActiveSession("conv") } returns emptyPlanReview
        coEvery { sessionRepository.getRecentMealHistory(any()) } returns listOf(
            RecentMealHistoryEntry(title = "Lemon chicken", summary = "Quick dinner", proteinTags = listOf("chicken")),
            RecentMealHistoryEntry(title = "Beef bowls", summary = "Weeknight bowl", proteinTags = listOf("beef")),
        )
        // Plan JSON parses to 2 days, but both match recent history exactly.
        // Replacement attempts return planJson() (2 days, not 1), so parseSinglePlanDay rejects them.
        // This exhausts replacement retries and throws PLAN_VARIETY_REPAIR_FAILED.
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns planJson()
        coEvery { sessionRepository.markGenerationFailure("session-1", null, "PLAN_VARIETY_REPAIR_FAILED", any()) } returns emptyPlanReview

        val reply = coordinator.ingestUserMessage("conv", "generate recipes")

        assertTrue(reply.content.contains("varied enough"), "Expected 'varied enough' but got: ${reply.content}")
        coVerify(exactly = 0) { sessionRepository.savePlanDraft(any(), any()) }
        coVerify(exactly = 1) { sessionRepository.markGenerationFailure("session-1", null, "PLAN_VARIETY_REPAIR_FAILED", any()) }
    }

    @Test
    fun `cancellation during retry loop returns cancellation message`() = runTest {
        val emptyPlanReview = planReviewSnapshot().copy(days = emptyList())
        coEvery { sessionRepository.getActiveSession("conv") } returns emptyPlanReview
        coEvery { sessionRepository.getSession("session-1") } returns emptyPlanReview.copy(
            status = MealPlanSessionStatus.CANCELLED,
        )

        val reply = coordinator.ingestUserMessage("conv", "generate recipes")

        assertTrue(reply.content.contains("cancelled", ignoreCase = true))
        coVerify(exactly = 0) { sessionRepository.savePlanDraft(any(), any()) }
        coVerify(exactly = 0) { sessionRepository.markGenerationFailure(any(), any(), any(), any()) }
    }

    @Test
    fun `empty plan activity shows recovery subtitle and suggestions`() = runTest {
        val failedPlan = planReviewSnapshot().copy(
            days = emptyList(),
            pendingGenerationKind = null,
            pendingGenerationDayIndex = null,
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns failedPlan
        val activity = coordinator.activeSessionActivity("conv")

        assertNotNull(activity)
        assertEquals("Meal Plan", activity!!.title)
        assertTrue(activity.subtitle.contains("couldn't be built", ignoreCase = true))
        assertTrue(activity.suggestions.any { it.command == "generate recipes" })
        assertTrue(activity.suggestions.any { it.command == "change preferences" })
        assertTrue(activity.suggestions.any { it.command == "help" })
        assertTrue(activity.suggestions.any { it.command == "cancel plan" })
        assertFalse(activity.suggestions.any { it.command == "show current plan" })
    }

    @Test
    fun `empty plan suggestions show recovery options not show current plan`() = runTest {
        val collecting = collectingSnapshot().copy(peopleCount = 4, daysCount = 2)
        val ready = collecting.copy(
            dietaryRestrictions = listOf("low lactose"),
            proteinPreferences = listOf("chicken"),
        )
        val failedPlan = planReviewSnapshot().copy(
            days = emptyList(),
            pendingGenerationKind = null,
            pendingGenerationDayIndex = null,
        )
        coEvery { sessionRepository.getActiveSession("conv") } returnsMany listOf(collecting, failedPlan)
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("low lactose"),
                proteinPreferences = listOf("chicken"),
            )
        } returns ready
        coEvery { sessionRepository.markGenerationFailure("session-1", null, "PLAN_NO_OUTPUT", "The model did not return a plan.") } returns failedPlan
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns ""

        // After failure, ingest another message to reach plan review handler
        coordinator.ingestUserMessage("conv", "low lactose, chicken")

        // Now check the activity reflects recovery state
        coEvery { sessionRepository.getActiveSession("conv") } returns failedPlan
        val activity = coordinator.activeSessionActivity("conv")

        assertNotNull(activity)
        assertTrue(activity!!.suggestions.any { it.command == "generate recipes" })
        assertTrue(activity.suggestions.any { it.command == "change preferences" })
        assertFalse(activity.suggestions.any { it.command == "show current plan" })
    }

    @Test
    fun `old draft remains visible after rebuild failure with preference edit`() = runTest {
        val snapshotWithDays = planReviewSnapshot()
        // Simulate returning to slot collection with old days preserved
        val collecting = collectingSnapshot().copy(
            peopleCount = 4,
            daysCount = 2,
            days = snapshotWithDays.days,
        )
        val updated = collecting.copy(
            dietaryRestrictions = listOf("low lactose"),
            proteinPreferences = listOf("chicken"),
        )
        coEvery { sessionRepository.getActiveSession("conv") } returnsMany listOf(collecting, snapshotWithDays)
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("low lactose"),
                proteinPreferences = listOf("chicken"),
            )
        } returns updated
        coEvery { sessionRepository.markGenerationFailure("session-1", null, "PLAN_NO_OUTPUT", "The model did not return a plan.") } returns snapshotWithDays
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns ""

        val reply = coordinator.ingestUserMessage("conv", "low lactose, chicken")

        // When days is not empty, failure message mentions previous draft
        assertTrue(reply.content.contains("previous draft", ignoreCase = true))
        coVerify(exactly = 5) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
        coVerify(exactly = 1) { sessionRepository.markGenerationFailure("session-1", null, "PLAN_NO_OUTPUT", "The model did not return a plan.") }
    }

    // ── Engine hold across a meal-plan job (#2692) ────────────────────────────

    /** A collecting session whose last slot completes the plan, so the next turn generates the plan. */
    private fun stubPlanFromCollecting(generate: suspend () -> String) {
        val ready = collectingSnapshot().copy(
            peopleCount = 4,
            daysCount = 2,
            dietaryRestrictions = listOf("low lactose"),
            proteinPreferences = listOf("chicken"),
        )
        coEvery { sessionRepository.getActiveSession("conv") } returns collectingSnapshot().copy(peopleCount = 4, daysCount = 2)
        coEvery {
            sessionRepository.updateRequiredSlots(
                sessionId = "session-1",
                peopleCount = null,
                daysCount = null,
                dietaryRestrictions = listOf("low lactose"),
                proteinPreferences = listOf("chicken"),
            )
        } returns ready
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } coAnswers { generate() }
        coEvery { sessionRepository.savePlanDraft("session-1", any()) } returns planReviewSnapshot()
    }

    @Test
    fun `meal plan job holds the engine from its first model call to its last`() = runTest {
        val events = mutableListOf<String>()
        every { inferenceEngine.beginEngineHold() } answers { events += "begin" }
        every { inferenceEngine.endEngineHold() } answers { events += "end" }
        stubPlanFromCollecting { events += "generate"; planJson() }

        coordinator.ingestUserMessage("conv", "low lactose, chicken")

        assertEquals("begin", events.first())
        assertEquals("end", events.last())
        assertTrue(events.contains("generate"))
    }

    @Test
    fun `a cancelled meal plan job releases its hold`() = runTest {
        // The job suspends inside the hold, before its first model call. generateOnce's own CancellationException
        // handler would swallow a cancel there and return normally, so it cannot show the finally. This read is not
        // guarded, so the cancellation propagates out of the job's block.
        val started = CompletableDeferred<Unit>()
        val neverFinishes = CompletableDeferred<List<RecentMealHistoryEntry>>()
        stubPlanFromCollecting { "" }
        coEvery { sessionRepository.getRecentMealHistory(any()) } coAnswers {
            started.complete(Unit)
            neverFinishes.await()
        }
        val job = backgroundScope.launch { coordinator.ingestUserMessage("conv", "low lactose, chicken") }
        started.await()
        verify(exactly = 1) { inferenceEngine.beginEngineHold() }
        verify(exactly = 0) { inferenceEngine.endEngineHold() }

        job.cancelAndJoin()

        verify(exactly = 1) { inferenceEngine.endEngineHold() }
    }

    @Test
    fun `a failing meal plan job still releases its hold on exception`() = runTest {
        stubPlanFromCollecting { throw IllegalStateException("engine failed") }

        assertThrows<IllegalStateException> { coordinator.ingestUserMessage("conv", "low lactose, chicken") }

        verify(exactly = 1) { inferenceEngine.beginEngineHold() }
        verify(exactly = 1) { inferenceEngine.endEngineHold() }
    }

    @Test
    fun `an ordinary turn that makes no model call does not hold the engine`() = runTest {
        coEvery { sessionRepository.getActiveSession("conv") } returns collectingSnapshot()

        coordinator.ingestUserMessage("conv", "hi")

        verify(exactly = 0) { inferenceEngine.beginEngineHold() }
        verify(exactly = 0) { inferenceEngine.endEngineHold() }
    }

    private fun collectingSnapshot(): MealPlanSnapshot = MealPlanSnapshot(
        sessionId = "session-1",
        conversationId = "conv",
        displayName = "Meal Plan 2026-05-17 (MP-001)",
        status = MealPlanSessionStatus.COLLECTING_REQUIRED_SLOTS,
        peopleCount = null,
        daysCount = null,
        dietaryRestrictions = emptyList(),
        proteinPreferences = emptyList(),
        cuisinePreferences = listOf("no cuisine preference"),
        favouriteRecipeMode = FavouriteRecipeMode.NONE,
        activeDayIndex = null,
        pendingGenerationKind = null,
        pendingGenerationDayIndex = null,
        planVersion = 0,
        finalSummaryWritten = false,
        createdAt = 1L,
        updatedAt = 1L,
        completedAt = null,
        cancelledAt = null,
        days = emptyList(),
    )

    private fun planReviewSnapshot(): MealPlanSnapshot = MealPlanSnapshot(
        sessionId = "session-1",
        conversationId = "conv",
        displayName = "Meal Plan 2026-05-17 (MP-001)",
        status = MealPlanSessionStatus.PLAN_REVIEW,
        peopleCount = 4,
        daysCount = 2,
        dietaryRestrictions = listOf("low lactose"),
        proteinPreferences = listOf("chicken"),
        cuisinePreferences = listOf("italian"),
        favouriteRecipeMode = FavouriteRecipeMode.NONE,
        activeDayIndex = null,
        pendingGenerationKind = null,
        pendingGenerationDayIndex = null,
        planVersion = 1,
        finalSummaryWritten = false,
        createdAt = 1L,
        updatedAt = 1L,
        completedAt = null,
        cancelledAt = null,
        days = listOf(
            draftDay(dayIndex = 0, title = "Lemon chicken", status = MealPlanDayStatus.DRAFTED),
            draftDay(dayIndex = 1, title = "Beef bowls", status = MealPlanDayStatus.DRAFTED),
        ),
    )

    private fun planReviewSnapshotFor(days: List<MealPlanDraftDay>): MealPlanSnapshot =
        planReviewSnapshot().copy(
            days = days.map { day ->
                MealPlanSnapshotDay(
                    id = "day-${day.dayIndex + 1}",
                    dayIndex = day.dayIndex,
                    title = day.title,
                    summary = day.summary,
                    proteinTags = day.proteinTags,
                    status = MealPlanDayStatus.DRAFTED,
                    currentRecipeVersion = null,
                    attemptCount = 0,
                    lastErrorCode = null,
                    lastErrorMessage = null,
                    currentRecipe = null,
                    recipeKey = null,
                    isFavouriteRecipe = false,
                )
            },
        )

    private fun readyForFinalizeSnapshot(finalSummaryWritten: Boolean): MealPlanSnapshot = MealPlanSnapshot(
        sessionId = "session-1",
        conversationId = "conv",
        displayName = "Meal Plan 2026-05-17 (MP-001)",
        status = MealPlanSessionStatus.AWAITING_USER_EDIT_OR_RECOVERY,
        peopleCount = 4,
        daysCount = 2,
        dietaryRestrictions = listOf("low lactose"),
        proteinPreferences = listOf("chicken"),
        cuisinePreferences = listOf("italian"),
        favouriteRecipeMode = FavouriteRecipeMode.NONE,
        activeDayIndex = null,
        pendingGenerationKind = null,
        pendingGenerationDayIndex = null,
        planVersion = 1,
        finalSummaryWritten = finalSummaryWritten,
        createdAt = 1L,
        updatedAt = 1L,
        completedAt = null,
        cancelledAt = null,
        days = listOf(
            draftDay(dayIndex = 0, title = "Chicken stir-fry", status = MealPlanDayStatus.PERSISTED),
            draftDay(dayIndex = 1, title = "Chicken curry", status = MealPlanDayStatus.PERSISTED),
        ),
    )

    private fun draftDay(dayIndex: Int, title: String, status: MealPlanDayStatus): MealPlanSnapshotDay = MealPlanSnapshotDay(
        id = "day-${dayIndex + 1}",
        dayIndex = dayIndex,
        title = title,
        summary = "Quick dinner",
        proteinTags = listOf("chicken"),
        status = status,
        currentRecipeVersion = if (status == MealPlanDayStatus.PERSISTED) 1 else null,
        attemptCount = if (status == MealPlanDayStatus.PERSISTED) 1 else 0,
        lastErrorCode = null,
        lastErrorMessage = null,
        currentRecipe = null,
        recipeKey = if (status == MealPlanDayStatus.PERSISTED) title.lowercase() else null,
        isFavouriteRecipe = false,
    )

    private fun planJson(
        day0Title: String = "Lemon chicken",
        day0Summary: String = "Quick dinner",
        day0Protein: String = "chicken",
        day1Title: String = "Beef bowls",
        day1Summary: String = "Weeknight bowl",
        day1Protein: String = "beef",
    ): String = """
        {
          "days": [
            {"day_index": 0, "title": "$day0Title", "summary": "$day0Summary", "protein_tags": ["$day0Protein"]},
            {"day_index": 1, "title": "$day1Title", "summary": "$day1Summary", "protein_tags": ["$day1Protein"]}
          ]
        }
    """.trimIndent()

    private fun replacementJson(
        dayIndex: Int,
        title: String,
        proteinTag: String = "turkey",
    ): String = """
        {
          "days": [
            {"day_index": $dayIndex, "title": "$title", "summary": "Quick dinner", "protein_tags": ["$proteinTag"]}
          ]
        }
    """.trimIndent()

    private fun recipeJson(title: String): String = """
        {
          "title": "$title",
          "servings": 4,
          "ingredients": [
            "500 g chicken thigh",
            "1 tbsp olive oil"
          ],
          "method_steps": [
            "Heat the pan.",
            "Cook until done."
          ]
        }
    """.trimIndent()

    private fun expectedRecipeSection(dayIndex: Int, title: String): String = """
        Day ${dayIndex + 1}: $title
        Serves 4

        Ingredients:
        - 500 g chicken thigh
        - 1 tbsp olive oil

        Method:
        1. Heat the pan.
        2. Cook until done.
    """.trimIndent()
}
