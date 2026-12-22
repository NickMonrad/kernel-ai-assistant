package com.kernel.ai.core.skills.natives

import android.content.Context
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.memory.ContactAliasRepository
import com.kernel.ai.core.memory.ImportantDateRepository
import com.kernel.ai.core.memory.clock.ClockRepository
import com.kernel.ai.core.memory.dao.ListItemDao
import com.kernel.ai.core.memory.dao.ListNameDao
import com.kernel.ai.core.memory.dao.NoteDao
import com.kernel.ai.core.memory.entity.CoreMemoryEntity
import com.kernel.ai.core.memory.entity.EpisodicMemoryEntity
import com.kernel.ai.core.memory.notification.ListNotificationScheduler
import com.kernel.ai.core.memory.repository.ForgetMessageSource
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.memory.usecase.NoteSmartTitleUseCase
import com.kernel.ai.core.skills.SkillResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #2581 — forget_memory finds the memory and asks; only confirm_forget_memory deletes it. The repository is mocked.
 */
class ForgetMemoryHandlerTest {

    private val memoryRepository = mockk<MemoryRepository>(relaxed = true)
    private val profileRepository = mockk<UserProfileRepository>(relaxed = true)
    private val embeddingEngine = mockk<EmbeddingEngine>(relaxed = true)
    private val pending = ForgetMemoryPending()
    private lateinit var handler: NativeIntentHandler

    private val allergy = coreMemory("core-1", "Nick is allergic to peanuts and tree nuts")
    private val tea = coreMemory("core-2", "Nick prefers tea over coffee")
    private val nzTruth = coreMemory("seed-1", "Nuts are a common NZ snack", category = "agent")

    @BeforeEach
    fun setUp() {
        // No chat message states a fact in these memory-only cases (#2939).
        coEvery { memoryRepository.messagesForForgetMatching(any()) } returns emptyList()
        handler = NativeIntentHandler(
            context = mockk<Context>(relaxed = true),
            clockRepository = mockk<ClockRepository>(relaxed = true),
            clockAlertController = mockk<ClockAlertController>(relaxed = true),
            listItemDao = mockk<ListItemDao>(relaxed = true),
            listNameDao = mockk<ListNameDao>(relaxed = true),
            contactAliasRepository = mockk<ContactAliasRepository>(relaxed = true),
            importantDateRepository = mockk<ImportantDateRepository>(relaxed = true),
            calendarBirthdayLookup = mockk<CalendarBirthdayLookup>(relaxed = true),
            calendarEventStore = mockk<CalendarEventStore>(relaxed = true),
            memoryRepository = memoryRepository,
            embeddingEngine = embeddingEngine,
            cookingConversionService = mockk<CookingConversionService>(relaxed = true),
            currencyConversionService = mockk<CurrencyConversionService>(relaxed = true),
            userProfileRepository = profileRepository,
            noteDao = mockk<NoteDao>(relaxed = true),
            noteSmartTitleUseCase = mockk<NoteSmartTitleUseCase>(relaxed = true),
            listNotificationScheduler = mockk<ListNotificationScheduler>(relaxed = true),
            forgetMemoryPending = pending,
        )
        coEvery { memoryRepository.getAllCoreMemories() } returns listOf(allergy, tea, nzTruth)
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(emptyList())
    }

    private fun forget(query: String): SkillResult = runBlocking {
        handler.handle("forget_memory", mapOf("query" to query))
    }

    private fun confirm(): SkillResult = runBlocking {
        handler.handle("confirm_forget_memory", pending.pendingParams() ?: emptyMap())
    }

    @Test
    fun aHoldExpiresAfterTheTimeoutAndDeletesNothing() {
        var now = 1_000L
        pending.nowMs = { now }
        forget("I'm allergic to nuts")
        val ids = pending.pendingParams()!!
        now += ForgetMemoryPending.TIMEOUT_MS + 1

        val result = assertInstanceOf(
            SkillResult.DirectReply::class.java,
            runBlocking { handler.handle("confirm_forget_memory", ids) },
        )
        assertEquals(ForgetMemoryReplies.EXPIRED, result.content)
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any()) }
    }

    private fun twoOf(a: String, b: String) {
        coEvery { memoryRepository.getAllCoreMemories() } returns listOf(
            coreMemory("core-3", a),
            coreMemory("core-4", b),
        )
    }

    @Test
    fun severalSimilarMatchesAskWhichAndAPlainYesKeepsTheHold() {
        twoOf("Nick likes tea", "Nick likes coffee")
        val asked = assertInstanceOf(SkillResult.DirectReply::class.java, forget("Nick likes"))
        assertTrue(asked.content.contains("1. \"Nick likes tea\"."))
        assertTrue(asked.content.contains("Which one should I forget?"))

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, confirm())

        assertTrue(reply.content.contains("Which one should I forget?"))
        assertTrue(pending.isAwaitingConfirmation())
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any()) }
    }

    @Test
    fun theNumberChosenDeletesOnlyThatMemory() {
        twoOf("Nick likes tea", "Nick likes coffee")
        forget("Nick likes")

        val result = assertInstanceOf(
            SkillResult.DirectReply::class.java,
            runBlocking { handler.handle("confirm_forget_memory", pending.pendingParams()!! + (ForgetMemoryPending.PARAM_CHOICE to "2")) },
        )

        assertEquals("Forgotten: \"Nick likes coffee\".", result.content)
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-4"), emptyList(), emptyList()) }
        assertFalse(pending.isAwaitingConfirmation())
    }

    @Test
    fun saidAllOfThemDeletesEveryMatch() {
        twoOf("Nick likes tea", "Nick likes coffee")
        forget("Nick likes")

        runBlocking { handler.handle("confirm_forget_memory", pending.pendingParams()!! + (ForgetMemoryPending.PARAM_CHOICE to "all")) }

        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-3", "core-4"), emptyList(), emptyList()) }
    }

    @Test
    fun aPlainYesDeletesNearDuplicatesTogether() {
        twoOf("Nick likes tea", "Nick likes tea a lot")
        forget("Nick likes tea")

        val result = assertInstanceOf(SkillResult.DirectReply::class.java, confirm())

        assertEquals("Forgotten 2 memories.", result.content)
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-3", "core-4"), emptyList(), emptyList()) }
    }

    @Test
    fun aChoiceOutOfRangeAsksAgainAndDeletesNothing() {
        twoOf("Nick likes tea", "Nick likes coffee")
        forget("Nick likes")

        val result = assertInstanceOf(
            SkillResult.DirectReply::class.java,
            runBlocking { handler.handle("confirm_forget_memory", pending.pendingParams()!! + (ForgetMemoryPending.PARAM_CHOICE to "9")) },
        )

        assertTrue(result.content.contains("Which one should I forget?"))
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any()) }
    }

    @Test
    fun aNoMatchReplacesAnEarlierHold() {
        forget("I'm allergic to nuts")
        forget("my bank account number")

        assertFalse(pending.isAwaitingConfirmation())
        assertEquals(ForgetMemoryReplies.NOTHING_PENDING, confirm().let { (it as SkillResult.DirectReply).content })
    }

    @Test
    fun confirmWithIdsThatAreNotTheHeldOnesDeletesNothingAndReleasesTheHold() {
        forget("I'm allergic to nuts")

        val result = assertInstanceOf(
            SkillResult.DirectReply::class.java,
            runBlocking { handler.handle("confirm_forget_memory", mapOf(ForgetMemoryPending.PARAM_IDS to "core-2")) },
        )

        assertEquals(ForgetMemoryReplies.NOTHING_PENDING, result.content)
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any()) }
        assertFalse(pending.isAwaitingConfirmation())
    }

    @Test
    fun forgetAsksAboutTheMatchedMemoryAndDeletesNothing() {
        val result = assertInstanceOf(SkillResult.DirectReply::class.java, forget("I'm allergic to nuts"))

        assertTrue(result.content.contains("Nick is allergic to peanuts and tree nuts"))
        assertTrue(result.content.contains("Say yes to delete it"))
        assertTrue(pending.isAwaitingConfirmation())
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any()) }
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any()) }
    }

    @Test
    fun yesDeletesTheHeldCoreMemory() {
        forget("I'm allergic to nuts")

        val result = assertInstanceOf(SkillResult.DirectReply::class.java, confirm())

        assertTrue(result.content.startsWith("Forgotten:"))
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-1"), emptyList(), emptyList()) }
        assertFalse(pending.isAwaitingConfirmation())
    }

    @Test
    fun yesDeletesAnEpisodicMemoryThroughTheEpisodicDelete() {
        val episodic = EpisodicMemoryEntity(
            id = "episodic-1",
            conversationId = "conv",
            content = "Nick mentioned a dentist visit on Friday",
            createdAt = 0L,
        )
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(listOf(episodic))

        forget("dentist visit Friday")
        confirm()

        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(emptyList(), listOf("episodic-1"), emptyList()) }
    }

    @Test
    fun noMatchSaysSoAndPointsToTheMemoryScreen() {
        val result = assertInstanceOf(SkillResult.DirectReply::class.java, forget("my bank account number"))

        assertEquals(ForgetMemoryReplies.NO_MATCH, result.content)
        assertTrue(result.content.contains("Memory screen"))
        assertFalse(pending.isAwaitingConfirmation())
    }

    @Test
    fun seededAgentMemoriesAreNeverMatched() {
        val result = assertInstanceOf(SkillResult.DirectReply::class.java, forget("NZ snack"))

        assertEquals(ForgetMemoryReplies.NO_MATCH, result.content)
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any()) }
    }

    @Test
    fun blankQueryAsksWhatToForgetAndDeletesNothing() {
        val result = assertInstanceOf(SkillResult.DirectReply::class.java, forget("the"))

        assertEquals(ForgetMemoryReplies.NO_QUERY, result.content)
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any()) }
    }

    @Test
    fun confirmWithNothingPendingDeletesNothing() {
        val result = assertInstanceOf(SkillResult.DirectReply::class.java, confirm())

        assertEquals(ForgetMemoryReplies.NOTHING_PENDING, result.content)
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any()) }
    }

    private fun coreMemory(id: String, content: String, category: String = "user") = CoreMemoryEntity(
        id = id,
        content = content,
        createdAt = 0L,
        lastAccessedAt = 0L,
        source = "user",
        category = category,
    )

    private fun chatMessages(vararg texts: String) {
        coEvery { memoryRepository.messagesForForgetMatching(any()) } returns texts.mapIndexed { i, t ->
            ForgetMessageSource(id = "m$i", conversationId = "chat", role = "user", content = t)
        }
    }

    @Test
    fun aForgetThatStatesANewFactMatchesOnlyTheForgetClause() {
        coEvery { memoryRepository.getAllCoreMemories() } returns listOf(
            coreMemory("addr", "User's old address is 1 Old Road"),
        )
        chatMessages("My old address was 1 Old Road.", "My new one is 5 Kea Street.")

        val asked = assertInstanceOf(
            SkillResult.DirectReply::class.java,
            forget("Forget my old address. My new one is 5 Kea Street."),
        )

        assertTrue(asked.content.contains("\"My old address was 1 Old Road\""), asked.content)
        assertFalse(asked.content.contains("Kea"), "the new fact must not be matched or quoted: ${asked.content}")
    }

    @Test
    fun aOneWordForgetWithNoMemoryChecksNoMessagesAndAsksForTheWholeFact() {
        chatMessages("My car is red.", "I bought a car in May.")

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, forget("forget my car"))

        assertEquals(ForgetMemoryReplies.NEEDS_WHOLE_FACT, reply.content)
        assertTrue(reply.content.contains("Tell me the whole thing"))
        assertFalse(pending.isAwaitingConfirmation())
        assertEquals(ForgetOutcome.NOT_ACTED, pending.lastOutcome)
    }

    @Test
    fun aQuestionSetsTheOutcomeFlagAndTheRouterQuery() {
        coEvery { memoryRepository.getAllCoreMemories() } returns emptyList()
        chatMessages("Biscuit is my dog and he likes cheese.")

        forget("my dog Biscuit")

        assertEquals(ForgetOutcome.QUESTION, pending.lastOutcome)
        assertEquals("my dog Biscuit", pending.lastQuery)
    }

    @Test
    fun aRequestForAOneWordMemoryStillChecksMessages() {
        coEvery { memoryRepository.getAllCoreMemories() } returns listOf(coreMemory("diab", "User is diabetic"))
        chatMessages("I'm diabetic.")

        val asked = assertInstanceOf(SkillResult.DirectReply::class.java, forget("diabetic"))

        assertTrue(asked.content.contains("\"I'm diabetic\""), asked.content)
    }

    @Test
    fun aStatementWithNoMemoryStillChecksTheMessages() {
        coEvery { memoryRepository.getAllCoreMemories() } returns emptyList()
        chatMessages("I'm diabetic.")

        val asked = assertInstanceOf(SkillResult.DirectReply::class.java, forget("I'm diabetic"))

        assertTrue(asked.content.contains("I'm diabetic"), asked.content)
        assertFalse(asked.content.contains("Tell me the whole thing"), asked.content)
        assertEquals(ForgetOutcome.QUESTION, pending.lastOutcome)
    }

    @Test
    fun aQuestionMarksTheEpochSoADistillationCannotStoreTheFactWhileTheUserDecides() {
        coEvery { memoryRepository.getAllCoreMemories() } returns listOf(coreMemory("diab", "User is diabetic"))
        chatMessages()

        forget("I'm diabetic")

        io.mockk.verify(atLeast = 1) { memoryRepository.forgetAsked() }
    }

    @Test
    fun aQuestionQuotesUpToThreeMessagesAndCountsTheRest() {
        coEvery { memoryRepository.getAllCoreMemories() } returns emptyList()
        chatMessages(
            "Biscuit is my dog and he likes cheese.",
            "Biscuit is a good dog for walks.",
            "Biscuit the dog sleeps on the sofa most days.",
            "Biscuit the dog barks at the postie every morning.",
        )

        val asked = assertInstanceOf(SkillResult.DirectReply::class.java, forget("my dog Biscuit"))

        assertTrue(asked.content.contains(" and 1 more"), asked.content)
        assertTrue(asked.content.contains("mention it"), asked.content)
        assertFalse(asked.content.contains("(0 chat messages)"), asked.content)
    }

    @Test
    fun aSingleMessageQuestionReadsAsOneMessage() {
        coEvery { memoryRepository.getAllCoreMemories() } returns emptyList()
        chatMessages("Biscuit is my dog and he likes cheese.")

        val asked = assertInstanceOf(SkillResult.DirectReply::class.java, forget("my dog Biscuit"))

        assertTrue(asked.content.contains("1 chat message mentions it: \"Biscuit is my dog and he likes cheese\""), asked.content)
    }

    // ── #2954 summary fault: summaries (episodic rows) are found, shown and deleted with the message (design sections 3.3-3.5, 6)

    private fun episodic(id: String, conversationId: String, content: String) = EpisodicMemoryEntity(
        id = id,
        conversationId = conversationId,
        content = content,
        createdAt = 0L,
    )

    private fun fishChat() {
        coEvery { memoryRepository.getAllCoreMemories() } returns emptyList()
        coEvery { memoryRepository.messagesForForgetMatching(any()) } returns listOf(
            ForgetMessageSource(id = "m1", conversationId = "chatA", role = "user", content = "My fish is called Bubbles."),
            ForgetMessageSource(id = "m2", conversationId = "chatA", role = "user", content = "I shop on Saturdays."),
            ForgetMessageSource(id = "m3", conversationId = "chatA", role = "user", content = "The tank needs a clean every week."),
        )
    }

    @Test
    fun theBubblesSummaryIsOfferedWithItsChatMessageAndOneYesDeletesBoth() {
        // The fault in #2954 run 3: the summary "The user has a fish named Bubbles." survived a forget of the fish.
        fishChat()
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(
            listOf(episodic("ep-fish", "chatA", "The user has a fish named Bubbles.")),
        )

        val asked = assertInstanceOf(SkillResult.DirectReply::class.java, forget("my fish is called Bubbles"))

        // The row says the same as the fact, so it is counted, not quoted (design section 4).
        assertTrue(asked.content.contains("1 chat summary says it"), asked.content)
        assertTrue(asked.content.contains("My fish is called Bubbles"), asked.content)

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, confirm())

        assertEquals("Okay, I deleted 1 chat summary and stopped using 1 chat message that mentions it; it stays visible in the chat.", reply.content)
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(emptyList(), listOf("ep-fish"), listOf("m1")) }
    }

    @Test
    fun aCombinedSummaryIsQuotedInFullEvenWhenLong() {
        fishChat()
        val row = "The user has a fish named Bubbles and shops on Saturdays at the market near the harbour every week."
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(listOf(episodic("ep-long", "chatA", row)))

        val asked = assertInstanceOf(SkillResult.DirectReply::class.java, forget("my fish is called Bubbles"))

        assertTrue(asked.content.contains("\"$row\""), asked.content)
    }

    @Test
    fun aSummaryWithNoCoreMemoryAndNoMessageIsAskedAboutAndDeletedByYes() {
        coEvery { memoryRepository.getAllCoreMemories() } returns emptyList()
        coEvery { memoryRepository.messagesForForgetMatching(any()) } returns emptyList()
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(
            listOf(episodic("ep-shoe", "chatB", "The user's shoe size is nine.")),
        )

        val asked = assertInstanceOf(SkillResult.DirectReply::class.java, forget("my shoe size is nine"))

        assertTrue(asked.content.contains("1 chat summary"), asked.content)
        assertTrue(asked.content.contains("Shall I"), asked.content)
        confirm()
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(emptyList(), listOf("ep-shoe"), emptyList()) }
    }

    @Test
    fun aCoreMemoryMatchAndItsMessageAndRewordedSummaryAreDeletedInOneCall() {
        coEvery { memoryRepository.getAllCoreMemories() } returns listOf(coreMemory("core-f", "Nick has a fish, Bubbles"))
        coEvery { memoryRepository.messagesForForgetMatching(any()) } returns listOf(
            ForgetMessageSource(id = "m1", conversationId = "chatA", role = "user", content = "My fish is called Bubbles."),
        )
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(
            listOf(episodic("ep-fish", "chatA", "The user has a fish named Bubbles.")),
        )

        forget("my fish is called Bubbles")
        confirm()

        coVerify(exactly = 1) {
            memoryRepository.forgetMemoriesAndMessages(listOf("core-f"), listOf("ep-fish"), listOf("m1"))
        }
    }

    @Test
    fun theProfileLineAppearsOnlyWhenTheProfileStatesTheFact() {
        fishChat()
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(emptyList())
        coEvery { profileRepository.get() } returns "Nick's fish is named Bubbles."

        forget("my fish is called Bubbles")
        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, confirm())

        assertTrue(reply.content.contains("Your profile still mentions it"), reply.content)
    }

    private fun row(id: String, conversationId: String, content: String) = episodic(id, conversationId, content)

    private fun deleted(core: List<String>, episodic: List<String>, messages: List<String>) =
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(core, episodic, messages) }

    @Test
    fun fourRowsThatSayMoreAreAllQuotedInFull() {
        fishChat()
        val rows = listOf(
            "The user has a fish named Bubbles and shops on Saturdays.",
            "The user has a fish named Bubbles and cleans the tank weekly.",
            "The user has a fish named Bubbles and lives in Dunedin.",
            "The user has a fish named Bubbles and likes grilled fish.",
        )
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(
            rows.mapIndexed { i, t -> row("ep-$i", "chatA", t) },
        )

        val asked = assertInstanceOf(SkillResult.DirectReply::class.java, forget("my fish is called Bubbles"))

        rows.forEach { assertTrue(asked.content.contains("\"$it\""), asked.content) }
    }

    @Test
    fun sevenMatchingRowsAreAllDeleted() {
        fishChat()
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(
            (0 until 7).map { row("ep-$it", "chatA", "The user has a fish named Bubbles and item $it.") },
        )

        forget("my fish is called Bubbles")
        confirm()

        deleted(emptyList(), (0 until 7).map { "ep-$it" }, listOf("m1"))
    }

    private fun twoTeaAndCoffeeSummaries(rowB: String) {
        twoOf("Nick likes tea", "Nick likes coffee")
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(
            listOf(
                row("row-tea", "chatA", "Nick likes tea and meets friends on Tuesdays."),
                row("row-coffee", "chatB", rowB),
            ),
        )
    }

    @Test
    fun numberTwoDeletesOnlyMemoryTwoAndItsSummaryWhenTheSummarySaysTheSame() {
        twoTeaAndCoffeeSummaries("Nick likes coffee.")
        forget("Nick likes")

        runBlocking { handler.handle("confirm_forget_memory", pending.pendingParams()!! + (ForgetMemoryPending.PARAM_CHOICE to "2")) }

        deleted(listOf("core-4"), listOf("row-coffee"), emptyList())
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(listOf("core-3"), any(), any()) }
    }

    @Test
    fun numberTwoAsksOnceMoreWhenItsSummarySaysMoreAndThenAPlainYesDeletesOnlyThat() {
        twoTeaAndCoffeeSummaries("Nick likes coffee at breakfast with friends.")
        forget("Nick likes")

        val again = assertInstanceOf(
            SkillResult.DirectReply::class.java,
            runBlocking { handler.handle("confirm_forget_memory", pending.pendingParams()!! + (ForgetMemoryPending.PARAM_CHOICE to "2")) },
        )
        assertTrue(again.content.contains("\"Nick likes coffee at breakfast with friends.\""), again.content)
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any()) }

        confirm()

        deleted(listOf("core-4"), listOf("row-coffee"), emptyList())
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(listOf("core-3"), any(), any()) }
    }

    @Test
    fun allThenAPlainYesEndsWithoutLoopingAndDeletesBothMemoriesAndTheirSummaries() {
        twoOf("Nick likes tea", "Nick likes coffee")
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(
            listOf(
                row("row-tea", "chatA", "Nick likes tea and meets friends on Tuesdays."),
                row("row-coffee", "chatB", "Nick likes coffee at breakfast with friends."),
            ),
        )
        forget("Nick likes")

        val again = assertInstanceOf(
            SkillResult.DirectReply::class.java,
            runBlocking { handler.handle("confirm_forget_memory", pending.pendingParams()!! + (ForgetMemoryPending.PARAM_CHOICE to "all")) },
        )
        assertTrue(again.content.contains("Say yes"), again.content)
        assertFalse(again.content.contains("Which one"), again.content)

        val done = assertInstanceOf(SkillResult.DirectReply::class.java, confirm())

        assertEquals(ForgetOutcome.FORGOTTEN, pending.lastOutcome)
        assertTrue(done.content.startsWith("Forgotten 2 memories."), done.content)
        deleted(listOf("core-3", "core-4"), listOf("row-tea", "row-coffee"), emptyList())
        assertFalse(pending.isAwaitingConfirmation())
    }

    @Test
    fun aSummaryThatAppearsBetweenTheQuestionAndYesIsAskedAboutAndDeletedOnlyByTheNextYes() {
        fishChat()
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(
            listOf(row("ep-1", "chatA", "The user has a fish named Bubbles.")),
        )
        forget("my fish is called Bubbles")

        every { memoryRepository.observeEpisodicMemories() } returns flowOf(
            listOf(
                row("ep-1", "chatA", "The user has a fish named Bubbles."),
                row("ep-2", "chatA", "The user has a fish named Bubbles and shops on Saturdays."),
            ),
        )
        val asked = assertInstanceOf(SkillResult.DirectReply::class.java, confirm())

        assertTrue(asked.content.contains("\"The user has a fish named Bubbles and shops on Saturdays.\""), asked.content)
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any()) }
        assertTrue(pending.isAwaitingConfirmation())

        confirm()

        deleted(emptyList(), listOf("ep-1", "ep-2"), listOf("m1"))
    }

    @Test
    fun noDeletesNothingAndAYesWhoseIdsMissASummaryDeletesNothing() {
        fishChat()
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(
            listOf(row("ep-1", "chatA", "The user has a fish named Bubbles.")),
        )
        forget("my fish is called Bubbles")
        val withoutSummary = pending.pendingParams()!!.let { p ->
            p + (ForgetMemoryPending.PARAM_IDS to p[ForgetMemoryPending.PARAM_IDS]!!.split(",").filterNot { it == "ep-1" }.joinToString(","))
        }

        val reply = assertInstanceOf(
            SkillResult.DirectReply::class.java,
            runBlocking { handler.handle("confirm_forget_memory", withoutSummary) },
        )

        assertEquals(ForgetMemoryReplies.NOTHING_PENDING, reply.content)
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any()) }
    }

    @Test
    fun aLongCoreMemoryStillMarksItsMessage() {
        coEvery { memoryRepository.getAllCoreMemories() } returns listOf(
            coreMemory(
                "core-long",
                "Nick has a fish named Bubbles and a long list of other pets and hobbies including gardening, cycling, " +
                    "baking, reading and knitting.",
            ),
        )
        coEvery { memoryRepository.messagesForForgetMatching(any()) } returns listOf(
            ForgetMessageSource(id = "m1", conversationId = "chatA", role = "user", content = "My fish is called Bubbles."),
        )
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(emptyList())

        forget("my fish is called Bubbles")
        confirm()

        deleted(listOf("core-long"), emptyList(), listOf("m1"))
    }

    @Test
    fun theEmbeddingEngineIsNeverCalledByAForget() {
        fishChat()
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(
            listOf(row("ep-1", "chatA", "The user has a fish named Bubbles and shops on Saturdays.")),
        )

        forget("my fish is called Bubbles")
        confirm()

        coVerify(exactly = 0) { embeddingEngine.embedQuery(any()) }
        coVerify(exactly = 0) { embeddingEngine.embedDocument(any()) }
    }
}

