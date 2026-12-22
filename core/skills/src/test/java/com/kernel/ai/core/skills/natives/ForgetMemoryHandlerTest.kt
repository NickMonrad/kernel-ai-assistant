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
import kotlin.random.Random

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
    fun theNumberChosenDeletesOnlyThatMemoryAndItsOwnMessage() {
        twoOf("Nick likes tea", "Nick likes coffee")
        chatMessages("Nick likes tea.", "Nick likes coffee.")
        val asked = forget("Nick likes") as SkillResult.DirectReply
        assertTrue(asked.content.contains("2. \"Nick likes coffee\" (1 chat message)."), asked.content)

        val result = assertInstanceOf(
            SkillResult.DirectReply::class.java,
            runBlocking { handler.handle("confirm_forget_memory", pending.pendingParams()!! + (ForgetMemoryPending.PARAM_CHOICE to "2")) },
        )

        assertTrue(result.content.startsWith("Forgotten: \"Nick likes coffee\"."), result.content)
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-4"), emptyList(), listOf("m1")) }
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

        // A profile that says nothing about the fish, and one that is empty.
        for (profile in listOf("Nick lives in Napier. He likes grilled fish.", "")) {
            coEvery { profileRepository.get() } returns profile
            forget("my fish is called Bubbles")
            val other = assertInstanceOf(SkillResult.DirectReply::class.java, confirm())
            assertTrue(other.content.startsWith("Okay, I stopped using 1 chat message"), other.content)
            assertFalse(other.content.contains("profile"), other.content)
        }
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

    // ── Review of #2954 (968209a88): one test per row of its case table. Made-up facts. The user's name is Nick; core
    // memories are c1, c2 …, messages m1, m2 … (all in chat "a"), summaries e1, e2 …; "b|text" puts a summary in chat b.

    private val zoo = "Hemi's party is at the zoo on Saturday afternoon"
    private val cake = "Hemi's party needs chocolate cake and red balloons"
    private val epiPen = "Nick is allergic to peanuts, carries an EpiPen in the blue backpack and avoids satay restaurants"

    /** What is stored, with the real effect of a forget. [calls] are the ids each forget was given. */
    private inner class Store(
        core: List<String> = emptyList(),
        messages: List<String> = emptyList(),
        summaries: List<String> = emptyList(),
        profile: String = "",
        name: String? = "Nick",
    ) {
        val core = LinkedHashMap(core.withIndex().associate { (i, t) -> "c${i + 1}" to t })
        val messages = LinkedHashMap(messages.withIndex().associate { (i, t) -> "m${i + 1}" to t })
        val summaries = LinkedHashMap(summaries.withIndex().associate { (i, t) -> "e${i + 1}" to t })
        val calls = mutableListOf<Triple<List<String>, List<String>, List<String>>>()

        init {
            coEvery { profileRepository.getName() } returns name
            coEvery { profileRepository.get() } returns profile
            coEvery { memoryRepository.getAllCoreMemories() } answers { this@Store.core.map { (id, t) -> coreMemory(id, t) } }
            coEvery { memoryRepository.messagesForForgetMatching(any()) } answers {
                this@Store.messages.map { (id, t) -> ForgetMessageSource(id, chatOf(t), "user", textOf(t)) }
            }
            every { memoryRepository.observeEpisodicMemories() } answers {
                flowOf(this@Store.summaries.map { (id, t) -> episodic(id, chatOf(t), textOf(t)) })
            }
            coEvery { memoryRepository.forgetMemoriesAndMessages(any(), any(), any()) } answers {
                calls += Triple(firstArg(), secondArg(), thirdArg())
                this@Store.core.keys.removeAll(firstArg<List<String>>().toSet())
                this@Store.summaries.keys.removeAll(secondArg<List<String>>().toSet())
                this@Store.messages.keys.removeAll(thirdArg<List<String>>().toSet())
            }
        }
    }

    private fun chatOf(entry: String) = if (entry.getOrNull(1) == '|') entry.take(1) else "a"
    private fun textOf(entry: String) = if (entry.getOrNull(1) == '|') entry.drop(2) else entry

    private fun ask(query: String): String = (forget(query) as SkillResult.DirectReply).content

    /** "yes", or a which-one answer: "1", "2", "all". */
    private fun answer(said: String): String {
        val choice = if (said == "yes") emptyMap() else mapOf(ForgetMemoryPending.PARAM_CHOICE to said)
        return runBlocking { handler.handle("confirm_forget_memory", pending.pendingParams().orEmpty() + choice) }
            .let { (it as SkillResult.DirectReply).content }
    }

    private fun ids(core: String, summaries: String, messages: String) =
        listOf(core, summaries, messages).map { l -> l.split(" ").filter { it.isNotEmpty() } }.let { Triple(it[0], it[1], it[2]) }

    private fun assertHas(text: String, vararg parts: String) = parts.forEach { assertTrue(text.contains(it), "no <$it> in: $text") }
    private fun assertLacks(text: String, vararg parts: String) = parts.forEach { assertFalse(text.contains(it), "<$it> in: $text") }

    @Test
    fun h1_aPickedMemoryLeavesTheOtherOnesMessageAlone() {
        val store = Store(core = listOf(zoo, cake), messages = listOf("$zoo.", "$cake."))
        assertHas(ask("Hemi's party"), "1. \"$zoo\" (1 chat message).", "2. \"$cake\" (1 chat message).")
        answer("2")
        assertEquals(listOf(ids("c2", "", "m2")), store.calls)
    }

    @Test
    fun h2_everyMessageAYesMarksIsInTheQuestion() {
        val store = Store(core = listOf(epiPen), messages = listOf("I'm allergic to peanuts.", "Dave is allergic to peanuts."))
        assertHas(ask("I'm allergic to peanuts"), "2 chat messages", "\"I'm allergic to peanuts\"", "\"Dave is allergic to peanuts\"")
        answer("yes")
        assertEquals(listOf(ids("c1", "", "m1 m2")), store.calls)
    }

    @Test
    fun h3_aWhichOneQuestionCountsTheSummariesOfEachMemory() {
        val store = Store(listOf(zoo, cake), listOf("$zoo.", "$cake."), listOf("b|$zoo.", "b|$cake."))
        assertHas(
            ask("Hemi's party"),
            "1. \"$zoo\" (1 chat message, 1 chat summary).",
            "2. \"$cake\" (1 chat message, 1 chat summary).",
        )
        answer("2")
        assertEquals(listOf(ids("c2", "e2", "m2")), store.calls)
    }

    @Test
    fun h3_aNewSummaryAfterAChoiceKeepsTheChoiceAndSaysWhatIsNew() {
        val store = Store(core = listOf("Hemi's birthday party is at the zoo", "Hemi's birthday party needs a cake"))
        ask("Hemi's birthday party")
        store.summaries["e1"] = "b|Hemi's birthday party is at the zoo."

        val again = answer("1")

        assertEquals(emptyList<Any>(), store.calls)
        assertHas(again, "Since I asked, I found 1 new chat summary.", "It also deletes 1 chat summary that says the same.")
        assertLacks(again, "Which one", "cake")
        answer("yes")
        assertEquals(listOf(ids("c1", "e1", "")), store.calls)
    }

    @Test
    fun h4_aOneWordRequestWithASavedMemoryAlsoTakesTheSummary() {
        val fish = Store(listOf("Nick's fish is called Bubbles"), listOf("My fish is called Bubbles."), listOf("The user has a fish named Bubbles."))
        assertHas(ask("Bubbles"), "1 chat summary", "1 chat message")
        answer("yes")
        assertEquals(listOf(ids("c1", "e1", "m1")), fish.calls)

        val diabetic = Store(listOf("Nick is diabetic"), listOf("I'm diabetic."), listOf("The user is diabetic."))
        assertHas(ask("diabetic"), "1 chat summary", "1 chat message")
        answer("yes")
        assertEquals(listOf(ids("c1", "e1", "m1")), diabetic.calls)
    }

    @Test
    fun m1_theOtherMemorysSummaryIsNeverOfferedAfterAChoice() {
        val store = Store(
            core = listOf("Nick likes tea", "Nick likes coffee"),
            messages = listOf("Nick likes tea.", "Nick likes coffee."),
            summaries = listOf("b|The user likes tea and biscuits.", "b|The user likes coffee."),
        )
        ask("Nick likes")
        val second = answer("1")
        assertHas(second, "\"The user likes tea and biscuits.\"")
        assertLacks(second, "coffee", "Since I asked")
        answer("yes")
        assertEquals(listOf(ids("c1", "e1", "m1")), store.calls)
    }

    @Test
    fun m1_choosingTheCatLeavesTheBirdsSummaryAndMessage() {
        val store = Store(
            core = listOf("Nick's cat Kiwi visits the vet in June", "Nick's bird Kiwi visits the vet in July"),
            messages = listOf("My cat Kiwi visits the vet in June.", "My bird Kiwi visits the vet in July."),
            summaries = listOf("The user has a bird named Kiwi.", "The user has a cat named Kiwi."),
        )
        ask("Kiwi visits the vet")
        assertLacks(answer("1") + answer("yes"), "bird")
        assertEquals(listOf(ids("c1", "e2", "m1")), store.calls)
    }

    private val crowd = listOf(
        "Nick's boss is called Priya", "Nick's gym is called Ironworks", "Nick's street is called Kea Lane",
        "Nick's son is called Ari and is allergic to wool",
    )

    @Test
    fun m2_aMemoryThatSaysSomethingElseIsNotOffered() {
        val notOffered = listOf(
            "I hate coriander" to "User loves coriander",
            "I live in Dunedin" to "User works in Dunedin",
            "I'm allergic to nuts" to "Nick is allergic to nuts no longer",
            "my cat's name" to "Nick is allergic to cat hair",
            "I'm not allergic to nuts" to "Nick is allergic to nuts, not shellfish",
            "I own a boat" to "User fears boats",
            "my cat is called Kiwi" to "Nick's bird is called Kiwi",
            "I'm allergic to shellfish" to "Nick is allergic to nuts, not shellfish",
            // The same patterns with other words.
            "I hate olives and capers" to "User loves olives and capers",
            "I work at the museum" to "User lives near the museum",
            "I've got a pony" to "User is scared of ponies",
            "I have a pony" to "User is scared of ponies",
            "I play the cello" to "Nick plays the cello, but not any more",
            "my name is Nick" to "Nick's brother is called Ari",
            "Nick" to "Nick plays chess",
        )
        for ((request, memory) in notOffered) {
            Store(core = listOf(memory))
            assertLacks(ask(request), memory)
            // Also with enough other memories that a shared word counts as common and no longer tells them apart.
            Store(core = listOf(memory) + crowd)
            assertLacks(ask(request), memory)
        }
    }

    @Test
    fun m2_aMemoryThatSaysTheSameIsStillOffered() {
        val offered = listOf(
            "I'm allergic to nuts" to "Nick is allergic to nuts, not shellfish",
            "I own a boat" to "User has a boat",
            "I've got a dog" to "Nick has a dog called Max",
            "my cat's name" to "Nick's cat is called Kiwi",
            "I live in Dunedin" to "User lives in Dunedin",
            "I play the cello no longer" to "Nick plays the cello, but not any more",
            "I'm allergic to peanuts" to "Nick has a peanut allergy",
            "my fish is called Bubbles, isn't it" to "Nick's fish is called Bubbles",
            "coffee isn't for me" to "Coffee isn't for Nick",
        )
        for ((request, memory) in offered) {
            Store(core = listOf(memory))
            assertHas(ask(request), "\"$memory\"")
            Store(core = listOf(memory) + crowd)
            assertHas(ask(request), "\"$memory\"")
        }
    }

    @Test
    fun theWordingOfTheQuestions() {
        val fish = "I found this memory: \"Nick's fish is called Bubbles\". Shall I forget it? Say yes to delete it."
        val message = " It also stops using 1 chat message that mentions it: \"My fish is called Bubbles\"."
        val more = "The user has a fish named Bubbles and shops on Saturdays"
        val store = Store(listOf("Nick's fish is called Bubbles"), listOf("My fish is called Bubbles."), listOf(more))
        assertEquals("$fish It also deletes 1 chat summary: \"$more\".$message", ask("my fish is called Bubbles"))

        store.summaries["e2"] = "b|The user has a fish named Bubbles."
        assertEquals(
            "Since I asked, I found 1 new chat summary. $fish It also deletes 2 chat summaries. 1 says the same. 1 says more: \"$more\".$message",
            answer("yes"),
        )
        assertEquals(
            "Forgotten: \"Nick's fish is called Bubbles\". I also deleted 2 chat summaries. " +
                "I also stopped using 1 chat message that mentions it; it stays visible in the chat.",
            answer("yes"),
        )
    }

    @Test
    fun m2m3_aRequestAboutMyNameFindsOnlyTheNameMemory() {
        for (request in listOf("my name is Nick", "my name", "I'm called Nick")) {
            val store = Store(
                core = listOf("User's name is Nick", "Nick likes tea", "Nick works nights", "Nick's fish is called Bubbles"),
                messages = listOf("My name is Nick.", "Nick likes tea."),
                summaries = listOf("The user's name is Nick.", "Nick is learning the cello."),
            )
            val asked = ask(request)
            assertHas(asked, "I found this memory: \"User's name is Nick\"")
            assertLacks(asked, "tea", "nights", "Bubbles", "cello")
            answer("yes")
            assertEquals(listOf(ids("c1", "e1", "m1")), store.calls, request)
        }
    }

    @Test
    fun m3_aNegatedSentenceFindsItselfAsASummary() {
        for (text in listOf("Coffee isn't for me", "Gluten is a no for me")) {
            val store = Store(messages = listOf("$text."), summaries = listOf("$text."))
            assertHas(ask(text), "I found this memory: \"$text.\"", "1 chat message")
            answer("yes")
            assertEquals(listOf(ids("", "e1", "m1")), store.calls)
        }
        Store(summaries = listOf("Coffee isn't for the user."))
        assertHas(ask("Coffee isn't for me"), "\"Coffee isn't for the user.\"")
    }

    @Test
    fun m3_aSentenceEndingInNoLongerFindsItsMessage() {
        val both = Store(messages = listOf("I can drive no longer."), summaries = listOf("I can drive no longer."))
        assertHas(ask("I can drive no longer"), "1 chat summary", "1 chat message")
        answer("yes")
        assertEquals(listOf(ids("", "e1", "m1")), both.calls)

        val alone = Store(messages = listOf("I can drive no longer."))
        assertHas(ask("I can drive no longer"), "\"I can drive no longer\"")
        answer("yes")
        assertEquals(listOf(ids("", "", "m1")), alone.calls)
    }

    @Test
    fun m4_havingADogIsAsVagueAsMyDog() {
        val messages = listOf("My dog is sick.", "Dog food please.", "Is the dog park open?")
        Store(messages = messages, summaries = listOf("b|The user's dog barks."))
        val asked = ask("I've got a dog")
        assertHas(asked, "\"The user's dog barks.\"")
        assertLacks(asked, "chat message", "sick", "food", "park")

        Store(messages = messages)
        assertEquals(ForgetMemoryReplies.NEEDS_WHOLE_FACT, ask("I've got a dog"))
    }

    @Test
    fun l1_theProfileLineNeedsTheWholeFactAboutTheSamePerson() {
        val cases = listOf(
            Triple("I live in Dunedin", "My mum lives in Dunedin.", false),
            Triple("my sister Ana lives in Perth", "My sister Ana lives in Napier", false),
            Triple("I hate coriander", "I love coriander", false),
            Triple("my fish is called Bubbles", "I have a fish, Bubbles", true),
            Triple("my fish is called Bubbles", "I like fish and chips.", false),
            Triple("I'm allergic to peanuts", "Not allergic to peanuts", false),
            Triple("I live in Dunedin", "Hi I'm Nick and I live in Dunedin with two cats.", true),
            Triple("I live in Dunedin", "Nick lives in Dunedin", true),
            Triple("I live in Dunedin", "Lives in Dunedin", true),
            Triple("I live in Dunedin", "Dave lives in Dunedin", false),
            Triple("I live in Dunedin", "I live in Napier and my mum lives in Dunedin", false),
            Triple("I live in Dunedin", "I love my mum, she lives in Dunedin", false),
            Triple("my fish is called Bubbles", "My pet fish is called Bubbles", true),
            Triple("my fish is called Bubbles", "Dave's fish is called Bubbles", false),
        )
        for ((fact, profile, shown) in cases) {
            val store = Store(messages = listOf("$fact."), profile = profile)
            ask(fact)
            val reply = answer("yes")
            assertEquals(listOf(ids("", "", "m1")), store.calls, fact)
            assertEquals(shown, reply.contains("Your profile still mentions it"), "$fact / $profile: $reply")
        }
    }

    @Test
    fun l2_aSummaryEditedAfterTheQuestionIsNotDeletedUnseen() {
        val row = "The user has a fish named Bubbles."
        val other = Store(messages = listOf("My fish is called Bubbles."), summaries = listOf(row))
        ask("my fish is called Bubbles")
        other.summaries["e1"] = "The user's locker code is 4821."
        assertLacks(answer("yes"), "summary")
        assertEquals(listOf(ids("", "", "m1")), other.calls)

        val same = Store(messages = listOf("My fish is called Bubbles."), summaries = listOf(row))
        ask("my fish is called Bubbles")
        same.summaries["e1"] = "The user has a fish named Bubbles and a locker."
        assertHas(answer("yes"), "Since I asked, I found 1 that changed.", "\"The user has a fish named Bubbles and a locker.\"")
        assertEquals(emptyList<Any>(), same.calls)
        answer("yes")
        assertEquals(listOf(ids("", "e1", "m1")), same.calls)
    }

    @Test
    fun aMemoryEditedOrDeletedAfterTheQuestionIsHandledTheSameWay() {
        val edited = Store(core = listOf("Nick's fish is called Bubbles"))
        ask("my fish is called Bubbles")
        edited.core["c1"] = "Nick's fish is called Bubbles and the shed key is under the mat"
        assertHas(answer("yes"), "I found 1 that changed", "under the mat")
        assertEquals(emptyList<Any>(), edited.calls)
        answer("yes")
        assertEquals(listOf(ids("c1", "", "")), edited.calls)

        val gone = Store(core = listOf("Nick's fish is called Bubbles"))
        ask("my fish is called Bubbles")
        gone.core.clear()
        assertEquals(ForgetMemoryReplies.ALREADY_GONE, answer("yes"))
        assertEquals(emptyList<Any>(), gone.calls)
        assertEquals(ForgetOutcome.NOT_ACTED, pending.lastOutcome)
        assertFalse(pending.isAwaitingConfirmation())
    }

    @Test
    fun l3_allToASingleQuestionThatQuotedTheSummaryForgetsAtOnce() {
        val store = Store(
            listOf("Nick's fish is called Bubbles"),
            listOf("My fish is called Bubbles."),
            listOf("The user has a fish named Bubbles and a cat."),
        )
        ask("my fish is called Bubbles")
        answer("all")
        assertEquals(listOf(ids("c1", "e1", "m1")), store.calls)
    }

    @Test
    fun l4_mixedSummariesWithNoMemorySayHowManyWereQuoted() {
        val store = Store(
            messages = listOf("My fish is called Bubbles."),
            summaries = listOf("The user has a fish named Bubbles.", "The user has a fish named Bubbles and a cat."),
        )
        assertHas(
            ask("my fish is called Bubbles"),
            "2 chat summaries say it: 1 says the same and 1 says more: \"The user has a fish named Bubbles and a cat.\".",
        )
        answer("yes")
        assertEquals(listOf(ids("", "e1 e2", "m1")), store.calls)
    }

    @Test
    fun pickingOneCopyOfTheSameFactKeepsTheOther() {
        val store = Store(core = listOf("Nick likes tea", "Nick likes tea a lot"), summaries = listOf("b|The user likes tea a lot."))
        assertHas(ask("Nick likes tea"), "forget them all", "1 chat summary")
        answer("1")
        assertEquals(listOf(ids("c1", "", "")), store.calls)
    }

    @Test
    fun aLongChatDoesNotMakeTheQuestionSlow() {
        // Review M5: 1,000 messages and 200 summaries in one chat took 556 ms; every row split the whole chat again.
        val store = Store(
            core = listOf("Nick's fish is called Bubbles"),
            messages = (1..1_000).map { if (it == 5) "My fish is called Bubbles." else "Message $it about dinner plans and the weather on day ${it % 31}." },
            summaries = (1..200).map { "The user talked about topic $it and dinner plans on day ${it % 31}." },
        )
        val times = (1..15).map {
            val start = System.nanoTime()
            ask("my fish is called Bubbles")
            (System.nanoTime() - start) / 1_000_000
        }
        println("forget question, 1,000 messages and 200 summaries: first ${times.first()} ms, median ${times.sorted()[7]} ms")
        assertTrue(times.min() < 150, "took $times ms")
        answer("yes")
        assertEquals(listOf(ids("c1", "", "m5")), store.calls)
    }

    /**
     * Small random sets of memories, messages, summaries and answers, with other screens adding, editing and deleting in
     * between. Judged from the question's own words, not from the planner: a forget takes only things that were stored,
     * with the same text, when the last question was asked; the counts for the answer given are exactly what goes; and
     * what is not quoted is covered by "say(s) the same". A "no" changes nothing.
     */
    @Test
    fun nothingGoesThatTheLastQuestionDidNotMention() {
        val random = Random(2939)
        var forgets = 0
        var picks = 0
        var askedAgain = 0
        repeat(4_000) { round ->
            fun <T> List<T>.some(max: Int): List<T> = shuffled(random).take(random.nextInt(max + 1))
            val who = listOf("cat", "bird", "fish").random(random)
            val name = listOf("Kiwi", "Bubbles", "Max").random(random)
            val core = listOf(
                "Nick's $who is called $name", "Nick has a $who named $name", "Nick likes tea", "Nick likes coffee",
                "Nick's $who $name visits the vet in June", "Nick's bird $name visits the vet in July", zoo, cake, "User's name is Nick",
            )
            val said = listOf(
                "My $who is called $name.", "I like tea.", "Nick likes coffee.", "$zoo.", "$cake.", "$name visits the vet in June.",
                "I shop on Saturdays.", "My bird is called $name too.", "I don't like tea.", "My name is Nick.",
            )
            val rows = listOf(
                "The user has a $who named $name.", "The user has a $who named $name and shops on Saturdays.", "$zoo.",
                "The user needs $cake.", "The user likes tea.", "The user likes coffee and cake.", "The user's $who visits the vet.",
                "The user shops on Saturdays.", "The user does not like tea.", "The user's name is Nick.",
            )
            fun List<String>.inChats() = map { listOf("a|", "b|").random(random) + it }
            val store = Store(core.some(5), said.some(6).inChats(), rows.some(6).inChats())
            val request = listOf(
                "my $who is called $name", name, "Nick likes", "Hemi's party", "$name visits the vet", "I like tea", "my $who", "my name",
            ).random(random)

            fun texts() = (store.core + store.messages + store.summaries).mapValues { textOf(it.value) }
            var question = ask(request)
            var then = texts()
            var offered = pending.pendingParams()?.get(ForgetMemoryPending.PARAM_MEMORY_COUNT)?.toInt() ?: 0
            var turn = 0
            while (pending.isAwaitingConfirmation() && turn++ < 5) {
                // Another screen changes something first, about every second time.
                when (random.nextInt(8)) {
                    0 -> store.summaries["n$turn"] = rows.inChats().random(random)
                    1 -> store.summaries.keys.randomOrNull(random)?.let { store.summaries[it] = rows.inChats().random(random) }
                    2 -> store.summaries.keys.randomOrNull(random)?.let { store.summaries.remove(it) }
                    3 -> store.core["k$turn"] = core.random(random)
                    4 -> store.core.keys.randomOrNull(random)?.let { store.core[it] = core.random(random) }
                    5 -> store.messages["o$turn"] = said.inChats().random(random)
                }
                val before = texts()
                if (random.nextInt(10) == 0) {
                    // "No" is answered by the chat, which clears the hold.
                    pending.clear()
                    assertEquals(ForgetMemoryReplies.NOTHING_PENDING, answer("yes"))
                    assertEquals(before, texts())
                    assertEquals(emptyList<Any>(), store.calls)
                    break
                }
                val given = listOf("yes", "yes", "all", "1", "2", "last").random(random)
                val reply = answer(given)
                if (store.calls.isEmpty()) {
                    assertEquals(before, texts())
                    assertFalse(reply.startsWith("Forgotten"), reply)
                    if (pending.isAwaitingConfirmation()) askedAgain++
                    question = reply
                    then = texts()
                    offered = pending.pendingParams()?.get(ForgetMemoryPending.PARAM_MEMORY_COUNT)?.toInt() ?: 0
                    continue
                }
                forgets++
                val (coreGone, rowsGone, messagesGone) = store.calls.single()
                val detail = "round $round, \"$request\", asked: $question, said: $given, gone: ${store.calls}, stored: $then"
                for (id in coreGone + rowsGone + messagesGone) {
                    assertEquals(then[id], before[id], "$id was not there, or said something else. $detail")
                    assertTrue(then[id] != null, detail)
                }
                val quoted = Regex("\"([^\"]*)\"").findAll(question).map { it.groupValues[1] }.toList()
                coreGone.forEach { assertTrue(then[it] in quoted, "$it not quoted. $detail") }
                // The part of the question this answer is about: one numbered memory, or all of it.
                val whichOne = "Which one" in question
                val entries = question.substringAfter("about that: ").substringBefore("Which one").split(Regex("(?<=\\.) (?=\\d\\. \")"))
                val part = when {
                    !whichOne || given == "all" -> question
                    given == "last" -> entries.last()
                    else -> entries.first { it.startsWith("$given. \"") }
                }
                if (whichOne) picks++
                fun counted(what: String) = Regex("(\\d+) $what").findAll(part).sumOf { it.groupValues[1].toInt() }
                val listed = if (whichOne && given != "all") 1 else offered
                val atMostRows = listed + counted("chat summar")
                assertTrue(coreGone.size + rowsGone.size <= atMostRows, "more than the $atMostRows shown. $detail")
                assertTrue(messagesGone.size <= counted("chat message"), "more messages than shown. $detail")
                // Nothing changed since the question, and the answer took all of what it showed: exactly that went.
                val tookPart = if (whichOne) given == "all" else offered > 1 && given != "yes" && given != "all"
                if (before == then && !tookPart) {
                    assertEquals(atMostRows, coreGone.size + rowsGone.size, "less than shown. $detail")
                    assertEquals(counted("chat message"), messagesGone.size, "fewer messages than shown. $detail")
                }
                // A summary that is not quoted was counted as saying the same, and none of those says more.
                val unquoted = rowsGone.filter { then[it] !in quoted }
                if (!whichOne) {
                    val same = Regex("(\\d+) (?:chat summar\\w+ )?(?:that )?says? (?:the same|it(?!:))").findAll(question).sumOf { it.groupValues[1].toInt() }
                    assertTrue(unquoted.size <= same, "$unquoted not mentioned. $detail")
                }
                unquoted.forEach { assertFalse("shops" in then.getValue(it), "$it says more and was not quoted. $detail") }
                break
            }
        }
        println("random forgets: $forgets, after a which-one question: $picks, asked again: $askedAgain")
        assertTrue(forgets > 1_000 && picks > 50 && askedAgain > 200, "$forgets, $picks, $askedAgain")
    }
}
