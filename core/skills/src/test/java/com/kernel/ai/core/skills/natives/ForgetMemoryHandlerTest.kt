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
import com.kernel.ai.core.memory.repository.ForgetMemorySource
import com.kernel.ai.core.memory.repository.ForgetMessageSource
import com.kernel.ai.core.memory.repository.ForgetProfileChangedException
import com.kernel.ai.core.memory.repository.ForgetProfileEdit
import com.kernel.ai.core.memory.repository.ForgetState
import com.kernel.ai.core.memory.repository.ForgetUndoNote
import com.kernel.ai.core.memory.profile.UserProfileParser
import com.kernel.ai.core.memory.profile.UserProfileYaml
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.memory.usecase.NoteSmartTitleUseCase
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.intent.LockedActionGate
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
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
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), undo = any()) }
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
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), undo = any()) }
    }

    @Test
    fun theNumberChosenDeletesOnlyThatMemoryAndItsOwnMessage() {
        twoOf("Nick likes tea", "Nick likes coffee")
        chatMessages("Nick likes tea.", "Nick likes coffee.")
        val asked = forget("Nick likes") as SkillResult.DirectReply
        assertTrue(asked.content.contains("2. \"Nick likes coffee\" (1 chat message: \"Nick likes coffee\")."), asked.content)

        val result = assertInstanceOf(
            SkillResult.DirectReply::class.java,
            runBlocking { handler.handle("confirm_forget_memory", pending.pendingParams()!! + (ForgetMemoryPending.PARAM_CHOICE to "2")) },
        )

        assertTrue(result.content.startsWith("Forgotten: \"Nick likes coffee\"."), result.content)
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-4"), emptyList(), listOf("m1"), undo = any()) }
        assertFalse(pending.isAwaitingConfirmation())
    }

    @Test
    fun saidAllOfThemDeletesEveryMatch() {
        twoOf("Nick likes tea", "Nick likes coffee")
        forget("Nick likes")

        runBlocking { handler.handle("confirm_forget_memory", pending.pendingParams()!! + (ForgetMemoryPending.PARAM_CHOICE to "all")) }

        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-3", "core-4"), emptyList(), emptyList(), undo = any()) }
    }

    @Test
    fun aPlainYesDeletesNearDuplicatesTogether() {
        twoOf("Nick likes tea", "Nick likes tea a lot")
        forget("Nick likes tea")

        val result = assertInstanceOf(SkillResult.DirectReply::class.java, confirm())

        assertEquals("Forgotten 2 memories.$UNDO", result.content)
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-3", "core-4"), emptyList(), emptyList(), undo = any()) }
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
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), undo = any()) }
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
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), undo = any()) }
        assertFalse(pending.isAwaitingConfirmation())
    }

    @Test
    fun forgetAsksAboutTheMatchedMemoryAndDeletesNothing() {
        val result = assertInstanceOf(SkillResult.DirectReply::class.java, forget("I'm allergic to nuts"))

        assertTrue(result.content.contains("Nick is allergic to peanuts and tree nuts"))
        assertTrue(result.content.contains("Say yes to delete it"))
        assertTrue(pending.isAwaitingConfirmation())
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), undo = any()) }
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), undo = any()) }
    }

    @Test
    fun yesDeletesTheHeldCoreMemory() {
        forget("I'm allergic to nuts")

        val result = assertInstanceOf(SkillResult.DirectReply::class.java, confirm())

        assertTrue(result.content.startsWith("Forgotten:"))
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-1"), emptyList(), emptyList(), undo = any()) }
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

        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(emptyList(), listOf("episodic-1"), emptyList(), undo = any()) }
    }

    /** #1828: an archived memory is no longer recalled, but "forget X" still finds it and removes it. */
    @Test
    fun yesDeletesAnArchivedMemoryToo() {
        val archived = EpisodicMemoryEntity(
            id = "archived-1",
            conversationId = "conv",
            content = "Nick mentioned a dentist visit on Friday",
            createdAt = 0L,
            status = "archived",
        )
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(listOf(archived))

        forget("dentist visit Friday")
        confirm()

        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(emptyList(), listOf("archived-1"), emptyList(), undo = any()) }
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
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), undo = any()) }
    }

    @Test
    fun blankQueryAsksWhatToForgetAndDeletesNothing() {
        val result = assertInstanceOf(SkillResult.DirectReply::class.java, forget("the"))

        assertEquals(ForgetMemoryReplies.NO_QUERY, result.content)
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), undo = any()) }
    }

    @Test
    fun confirmWithNothingPendingDeletesNothing() {
        val result = assertInstanceOf(SkillResult.DirectReply::class.java, confirm())

        assertEquals(ForgetMemoryReplies.NOTHING_PENDING, result.content)
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), undo = any()) }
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
        // The new fact is saved (#3051), and it is not among what would be forgotten.
        assertFalse(asked.content.substringAfter("I found").contains("Kea"), "the new fact must not be matched or quoted: ${asked.content}")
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
    fun aQuestionSetsTheOutcomeFlag() {
        coEvery { memoryRepository.getAllCoreMemories() } returns emptyList()
        chatMessages("Biscuit is my dog and he likes cheese.")

        forget("my dog Biscuit")

        assertEquals(ForgetOutcome.QUESTION, pending.lastOutcome)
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
    fun aQuestionShowsEveryMessageThatGoesAndSaysThreeOfThem() {
        coEvery { memoryRepository.getAllCoreMemories() } returns emptyList()
        chatMessages("My dog is Biscuit.", "Biscuit is my dog.", "My dog, Biscuit.", "Biscuit the dog.")

        val asked = assertInstanceOf(SkillResult.DirectReply::class.java, forget("my dog Biscuit"))

        assertTrue(asked.content.contains("\"My dog is Biscuit\", \"Biscuit is my dog\", \"My dog, Biscuit\" and \"Biscuit the dog\"."), asked.content)
        // #2960: the user can see all of them before the yes; aloud it stays short.
        val spoken = asked.spokenSummary.orEmpty()
        assertTrue(spoken.contains("\"My dog is Biscuit\", \"Biscuit is my dog\", \"My dog, Biscuit\" and 1 more on the screen."), spoken)
        assertTrue(asked.content.contains("mention it"), asked.content)
        assertFalse(asked.content.contains("(0 chat messages)"), asked.content)
    }

    /** The words of phone row U2 (#2960). */
    @Test
    fun theRequestOfThePhoneRowQuotesAllFourMessages() {
        coEvery { memoryRepository.getAllCoreMemories() } returns emptyList()
        chatMessages("My ferret is Biscuit.", "Biscuit is my ferret.", "My ferret, Biscuit.", "Biscuit the ferret.")
        val route = com.kernel.ai.core.skills.QuickIntentRouter().route("Forget my ferret Biscuit")
        val intent = (route as com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("forget_memory", intent.intentName)

        val asked = assertInstanceOf(SkillResult.DirectReply::class.java, forget(intent.params.getValue("query")))

        for (quote in listOf("My ferret is Biscuit", "Biscuit is my ferret", "My ferret, Biscuit", "Biscuit the ferret")) {
            assertTrue(asked.content.contains("\"$quote\""), asked.content)
        }
    }

    @Test
    fun messagesThatSayMoreAreAllQuotedHoweverMany() {
        // Changed on purpose (#2954 round 2, M3): "and 1 more" hid a message that says more than the request.
        coEvery { memoryRepository.getAllCoreMemories() } returns emptyList()
        val texts = listOf(
            "Biscuit is my dog and he likes cheese", "Biscuit is a good dog for walks",
            "Biscuit the dog sleeps on the sofa most days", "Biscuit the dog barks at the postie every morning",
        )
        chatMessages(*texts.toTypedArray())

        val asked = assertInstanceOf(SkillResult.DirectReply::class.java, forget("my dog Biscuit"))

        texts.forEach { assertTrue(asked.content.contains("\"$it\""), asked.content) }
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

    /** #2939: the offer to delete the messages is not made on a locked phone, nor when no message was found. */
    @Test
    fun theOfferToDeleteTheMessagesNeedsAMessageAndAnUnlockedPhone() {
        var isLocked = false
        LockedActionGate.install(locked = { isLocked }, optIn = { true })
        try {
            fishChat()
            forget("my fish is called Bubbles")
            assertTrue(assertInstanceOf(SkillResult.DirectReply::class.java, confirm()).content.endsWith(UNDO + DELETE))
            forget("my fish is called Bubbles")
            isLocked = true
            assertTrue(assertInstanceOf(SkillResult.DirectReply::class.java, confirm()).content.endsWith(UNDO))
        } finally {
            LockedActionGate.install(locked = { false }, optIn = { false })
        }
    }

    /** Forgets [query] with these [messages] (ids m0, m1, ...; true: Jandal's) and returns the texts it may delete, and the reply. */
    private fun offered(query: String, memory: String?, messages: List<Pair<Boolean, String>>, links: List<String> = emptyList()): Pair<List<String>, String> {
        coEvery { memoryRepository.getAllCoreMemories() } returns listOfNotNull(memory?.let { coreMemory("core-x", it) })
        coEvery { memoryRepository.memoriesToForget(any(), any()) } returns listOf(ForgetMemorySource("core-x", memory.orEmpty(), true, true, links))
        coEvery { memoryRepository.messagesForForgetMatching(any()) } returns
            messages.mapIndexed { i, (isJandal, text) -> ForgetMessageSource("m$i", "chat", if (isJandal) "assistant" else "user", text) }
        val note = slot<ForgetUndoNote>()
        coEvery { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), any(), capture(note)) } returns Unit
        forget(query)
        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, confirm()).content
        return messages.filterIndexed { i, _ -> "m$i" in note.captured.messagesToDelete }.map { it.second } to reply
    }

    /** Row D4 on the S21, 26 Dec: 13 old messages that only share "paint" or "shed" were offered for deleting. */
    @Test
    fun onlyMessagesThatStateTheForgottenFactAreOfferedForDeleting() {
        val fact = "My ferret is called Biscuit and I should paint the shed on Friday."
        val stating = listOf(false to fact, true to "✓ Saved: \"$fact\".")
        val sharing = listOf(
            false to "Good, that helped. How should I dispose of old paint tins in New Zealand?",
            false to "This is for the club newsletter. Should I insulate a shed roof or just vent it?",
            true to "Morena, I can certainly help you with that.\n\nWhat time on Tuesday morning should I block out for your painting?",
            false to "I should paint the fence and the shed roof.",
            false to "Is a ferret called Biscuit a good idea?",
        )

        val (texts, reply) = offered("my ferret is called Biscuit", fact, sharing + stating)

        assertEquals(stating.map { it.second }, texts)
        assertTrue(" 2 of the messages say it outright." in reply && ForgetMemoryReplies.offersDelete(reply), reply)
    }

    @Test
    fun theSourceOfTheMemoryIsOfferedAlsoWhenItSaysItInOtherWords() {
        val messages = listOf(false to "Since the vet's visit Biscuit, that's our ferret, is fine.", false to "Biscuit the ferret needs food.")
        assertEquals(messages.take(1).map { it.second }, offered("my ferret is called Biscuit", "User's ferret is called Biscuit", messages, links = listOf("m0", "gone")).first)
    }

    @Test
    fun theSameShortFactIsOfferedAndALongerSentenceWithItsWordsIsNot() {
        val says = listOf(false to "Remember my test canoe is purple", true to "✓ Saved: \"my test canoe is purple\".", false to "My test canoe is purple.")
        val shares = listOf(false to "Which purple paint suits my test canoe?", false to "My brother's test canoe is purple.")
        assertEquals(says.map { it.second }, offered("my test canoe is purple", "my test canoe is purple", says + shares).first)
        // No memory: the request itself is the fact.
        assertEquals(listOf(says[0].second, says[2].second), offered("my test canoe is purple", null, listOf(says[0], says[2]) + shares).first)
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

        assertEquals("Okay, I deleted 1 chat summary and stopped using the chat message I found that mentions it; it stays visible in the chat.$UNDO$DELETE", reply.content)
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(emptyList(), listOf("ep-fish"), listOf("m1"), undo = any()) }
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
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(emptyList(), listOf("ep-shoe"), emptyList(), undo = any()) }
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
            memoryRepository.forgetMemoriesAndMessages(listOf("core-f"), listOf("ep-fish"), listOf("m1"), undo = any())
        }
    }

    @Test
    fun theProfileLineAppearsOnlyWhenTheProfileStatesTheFact() {
        fishChat()
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(emptyList())
        coEvery { profileRepository.getName() } returns "Nick"
        coEvery { profileRepository.get() } returns "Nick's fish is named Bubbles, the orange one."

        forget("my fish is called Bubbles")
        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, confirm())

        assertTrue(reply.content.contains("Your profile still mentions it"), reply.content)

        // A profile that says nothing about the fish, and one that is empty.
        for (profile in listOf("Nick lives in Napier. He likes grilled fish.", "")) {
            coEvery { profileRepository.get() } returns profile
            forget("my fish is called Bubbles")
            val other = assertInstanceOf(SkillResult.DirectReply::class.java, confirm())
            assertTrue(other.content.startsWith("Okay, I stopped using the chat message I found"), other.content)
            assertFalse(other.content.contains("profile"), other.content)
        }
    }

    private fun row(id: String, conversationId: String, content: String) = episodic(id, conversationId, content)

    private fun deleted(core: List<String>, episodic: List<String>, messages: List<String>) =
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(core, episodic, messages, undo = any()) }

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
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(listOf("core-3"), any(), any(), undo = any()) }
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
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), undo = any()) }

        confirm()

        deleted(listOf("core-4"), listOf("row-coffee"), emptyList())
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(listOf("core-3"), any(), any(), undo = any()) }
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
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), undo = any()) }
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
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), undo = any()) }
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
        /** The profile text and structure, as the repository changes them. [profileFails]: the profile was edited meanwhile. */
        var profile = profile
        var structure: UserProfileYaml? = UserProfileParser.parse(profile)
        var profileFails = false
        val core = LinkedHashMap(core.withIndex().associate { (i, t) -> "c${i + 1}" to t })
        val messages = LinkedHashMap(messages.withIndex().associate { (i, t) -> "m${i + 1}" to t })
        val summaries = LinkedHashMap(summaries.withIndex().associate { (i, t) -> "e${i + 1}" to t })
        val calls = mutableListOf<Triple<List<String>, List<String>, List<String>>>()
        /** Messages that Jandal wrote. */
        val replies = mutableSetOf<String>()
        private var turns = 0

        /** As the chat does before it handles a message: the message is stored, and its id is the pending one. */
        fun turn(said: String) {
            val id = "t${++turns}"
            messages[id] = said
            pending.requestMessageId = id
        }

        init {
            pending.requestMessageId = null
            coEvery { profileRepository.getName() } returns name
            coEvery { profileRepository.get() } answers { this@Store.profile }
            coEvery { memoryRepository.getAllCoreMemories() } answers { this@Store.core.map { (id, t) -> coreMemory(id, t) } }
            coEvery { memoryRepository.messagesForForgetMatching(any()) } answers {
                val excluded = firstArg<String?>()
                this@Store.messages.filterKeys { it != excluded }.map { (id, t) ->
                    ForgetMessageSource(id, chatOf(t), if (id in replies) "assistant" else "user", textOf(t))
                }
            }
            every { memoryRepository.observeEpisodicMemories() } answers {
                flowOf(this@Store.summaries.map { (id, t) -> episodic(id, chatOf(t), textOf(t)) })
            }
            coEvery { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), any(), undo = any()) } answers {
                arg<ForgetProfileEdit?>(3)?.let { edit ->
                    if (profileFails) throw ForgetProfileChangedException()
                    assertEquals(this@Store.profile, edit.expectedText)
                    structure = structure?.let(edit.structure)
                    this@Store.profile = edit.newText
                }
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
        assertHas(ask("Hemi's party"), "1. \"$zoo\" (1 chat message: \"$zoo\").", "2. \"$cake\" (1 chat message: \"$cake\").")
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
            "1. \"$zoo\" (1 chat message: \"$zoo\", 1 chat summary).",
            "2. \"$cake\" (1 chat message: \"$cake\", 1 chat summary).",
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
                "I also stopped using the chat message I found that mentions it; it stays visible in the chat.$UNDO$DELETE",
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
            // An extra word before the fact: rather no line than a false one (round 2, M4).
            Triple("my fish is called Bubbles", "My pet fish is called Bubbles", false),
            Triple("my fish is called Bubbles", "Dave's fish is called Bubbles", false),
        )
        for ((fact, profile, shown) in cases) {
            val store = Store(messages = listOf("$fact."), profile = profile)
            ask(fact)
            val reply = answer("yes")
            assertEquals(listOf(ids("", "", "m1")), store.calls, fact)
            // Said just so, it is removed; else the reply says that it is still there (#3009).
            assertEquals(shown, isSaidInProfile(reply), "$fact / $profile: $reply")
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

    // ── Review round 2 of #2954 (a4db80a7a)

    private val longPeanuts = listOf(epiPen, "Nick told the school that peanuts make Nick allergic and asked for a nut free table at camp")

    @Test
    fun r2h1_aShortMessageNextToLongMemoriesIsCountedAndGoes() {
        fun store() = Store(
            core = longPeanuts,
            messages = listOf("I'm allergic to peanuts."),
            summaries = listOf("The user is allergic to peanuts.", "b|The user is allergic to peanuts."),
        )
        val all = store()
        assertHas(ask("I'm allergic to peanuts"), "1 chat message", "2 chat summaries")
        answer("all")
        assertEquals(listOf(ids("c1 c2", "e1 e2", "m1")), all.calls)
        assertEquals(ForgetMemoryReplies.NO_MATCH, ask("I'm allergic to peanuts"))

        // The item goes to the memory it matches best; the other one keeps nothing that states the fact.
        val one = store()
        ask("I'm allergic to peanuts")
        answer("1")
        val two = store()
        ask("I'm allergic to peanuts")
        answer("2")
        val gone = one.calls.single().third + two.calls.single().third
        assertEquals(listOf("m1"), gone.distinct())
    }

    @Test
    fun r2h2_aRequestWithASecondStatementIsNeverFoundByItsOwnYes() {
        val cases = listOf(
            Triple("Nick's old address is 1 Old Road", "My old address is 1 Old Road.", "my old address. My new one is 5 Kea Street."),
            Triple("Nick's dog is called Biscuit", "My dog is called Biscuit.", "that my dog is called Biscuit, he's called Max"),
        )
        for ((memory, message, request) in cases) {
            val store = Store(core = listOf(memory), messages = listOf(message))
            store.turn("Forget $request")
            assertLacks(ask(request), "Forget")
            store.turn("yes")
            assertHas(answer("yes"), "Forgotten")
            assertEquals(listOf(ids("c1", "", "m1")), store.calls)
            assertTrue("t1" in store.messages)
        }
    }

    @Test
    fun r2h2_theRequestStaysOutAfterSeveralAnswers() {
        val store = Store(core = listOf("Nick's old address is 1 Old Road"), messages = listOf("My old address is 1 Old Road."))
        store.turn("Forget my old address. My new one is 5 Kea Street.")
        ask("my old address. My new one is 5 Kea Street.")
        repeat(2) {
            store.summaries["n$it"] = "The user's old address was 1 Old Road, number $it."
            store.turn("yes")
            assertLacks(answer("yes"), "Forget my", "Kea")
        }
        store.turn("yes")
        answer("yes")
        assertEquals(listOf(ids("c1", "n0 n1", "m1")), store.calls)
    }

    @Test
    fun r2m1_aMessageThatOnlyUsesTheNameStays() {
        val store = Store(
            messages = listOf(
                "I'm Hana.", "Thanks, Hana! Your dentist visit is on Friday at 3.", "Okay Hana. I've added milk to the list.",
                "Call Hana", "Hi, this is Hana.", "Call me Hana.", "I am Hana.", "My name is Hana.", "I'm Hana.", "Hana",
            ),
            name = "Hana",
        )
        store.replies += listOf("m2", "m3", "m9")
        assertLacks(ask("my name is Hana"), "Thanks", "Okay")
        answer("yes")
        assertEquals(listOf(ids("", "", "m1 m5 m6 m7 m8")), store.calls)
    }

    @Test
    fun r2m2_withNoStrictMatchALooserOneIsOffered() {
        val offered = listOf(
            "I have asthma" to "User suffers from asthma",
            "I have asthma" to "Nick uses an inhaler for asthma",
            "I have arthritis" to "User takes tablets for arthritis",
            "I have a boat" to "User bought a boat in May",
            "I want a new red bike" to "User needs a new red bike",
            "I play golf on Sundays with Tama" to "User enjoys golf on Sundays with Tama",
        )
        for ((request, memory) in offered) {
            Store(core = listOf(memory))
            assertHas(ask(request), "\"$memory\"")
            Store(core = listOf(memory) + crowd)
            assertHas(ask(request), "\"$memory\"")
        }
        Store(core = listOf("User has a boat", "User fears boats"))
        assertLacks(ask("I have a boat"), "fears")
        for ((request, memory) in listOf(
            "I love golf on Sundays with Tama" to "User hates golf on Sundays with Tama",
            "I have asthma" to "User does not have asthma",
            "I hate coriander" to "User enjoys coriander",
        )) {
            Store(core = listOf(memory))
            assertLacks(ask(request), memory)
        }
    }

    @Test
    fun r2m3_aMessageAboutSomeoneElseIsQuotedBeforeItGoes() {
        val store = Store(
            core = listOf("Nick is allergic to peanuts and penicillin", "Nick keeps peanuts for the allergic neighbour's birds"),
            messages = listOf("Dave is allergic to peanuts."),
        )
        ask("allergic to peanuts")
        assertHas(answer("1"), "\"Dave is allergic to peanuts\"")
        assertEquals(emptyList<Any>(), store.calls)
        answer("yes")
        assertEquals(listOf(ids("c1", "", "m1")), store.calls)

        // Behind four messages that say the same, it is still quoted, and first.
        val many = Store(messages = List(4) { "I'm allergic to peanuts." } + "She's allergic to peanuts." + "Dave is allergic to peanuts.")
        assertHas(ask("I'm allergic to peanuts"), ": \"She's allergic to peanuts\", \"Dave is allergic to peanuts\", \"I'm allergic to peanuts\", \"I'm allergic to peanuts\"")
        answer("yes")
        assertEquals(6, many.calls.single().third.size)
    }

    @Test
    fun r2m4_theProfileLineAllowsNothingBetweenTheSubjectAndTheFact() {
        val cases = listOf(
            Triple("I'm diabetic", "I care for a diabetic child", false),
            Triple("I'm allergic to peanuts", "I cook for a friend allergic to peanuts", false),
            Triple("I'm a vegetarian", "I married a vegetarian", false),
            Triple("I like tea", "I like people who hate tea", false),
            Triple("I live in Dunedin", "I hate Dunedin but live in Napier", false),
            Triple("I live in Dunedin", "I used to live in Dunedin", false),
            Triple("I live in Dunedin", "My ex and his mum live in Dunedin", false),
            Triple("I'm a vegetarian", "I was a vegetarian", false),
            Triple("I like tea", "I like tea towels", false),
            Triple("I'm diabetic", "I'm diabetic", true),
            Triple("I'm a vegetarian", "Nick is a vegetarian, and lives in Napier.", true),
            Triple("I'm allergic to peanuts", "Allergic to peanuts", true),
        )
        for ((fact, profile, shown) in cases) {
            Store(messages = listOf("$fact."), profile = profile)
            ask(fact)
            assertEquals(shown, isSaidInProfile(answer("yes")), "$fact / $profile")
        }
        Store(messages = listOf("My fish is called Bubbles."), profile = "Dave's fish is called Bubbles", name = null)
        ask("my fish is called Bubbles")
        assertFalse(isSaidInProfile(answer("yes")))
    }

    @Test
    fun r2l1_aMemoryChangedIntoSomethingElseIsKeptAndSaidSo() {
        val store = Store(core = listOf("Hemi likes tea"))
        ask("Hemi likes tea")
        store.core["c1"] = "Hemi plays golf on Mondays"
        assertEquals("One memory changed since I asked, so I kept it.", answer("yes"))
        assertEquals(emptyList<Any>(), store.calls)
        assertTrue("c1" in store.core)
    }

    @Test
    fun r2l2_aSummaryThatNegatesTheOtherWordIsNotCountedAsTheSame() {
        val row = "The user is allergic to shellfish, not nuts."
        Store(messages = listOf("I'm allergic to nuts, not shellfish."), summaries = listOf(row))
        val asked = ask("I'm allergic to nuts, not shellfish")
        assertTrue("\"$row\"" in asked || "chat summar" !in asked, asked)
    }

    @Test
    fun r2l3_moreThanFiveMemoriesSaysThereAreMore() {
        val store = Store(core = List(7) { "Nick likes tea" })
        assertHas(ask("I like tea"), "I found 5 memories", "There are 2 more. Shall I forget these 5?")
        assertHas(answer("yes"), "Forgotten 5 memories.", "There are 2 more memories that mention it. Ask again to forget them.")
        assertEquals(2, store.core.size)
    }

    @Test
    fun aReplySavedBetweenTheReadAndTheForgetIsMarked() {
        val store = Store(messages = listOf("My dog is called Biscuit."))
        ask("my dog is called Biscuit")
        val turnBegan = ForgetState.forgets()
        // Saved after the messages were read and before the transaction, which is when the count goes up (#3050).
        var isMarkedInTheGap: Boolean? = null
        coEvery { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), undo = any()) } answers {
            store.messages["late"] = "How's Biscuit today?"
            isMarkedInTheGap = ForgetState.forgotSince(turnBegan)
        }

        answer("yes")

        assertEquals(true, isMarkedInTheGap)
    }

    @Test
    fun aYesThatOnlyAsksAgainMarksNoReply() {
        val store = Store(messages = listOf("My dog is called Biscuit."))
        ask("my dog is called Biscuit")
        val turnBegan = ForgetState.forgets()
        store.messages["new"] = "My dog is called Biscuit, and he is brown."

        assertHas(answer("yes"), "Since I asked, I found 1 new chat message.")

        assertFalse(ForgetState.forgotSince(turnBegan))
        assertEquals(0, store.calls.size)
    }

    @Test
    fun r2_theWordingOfAWhichOneQuestionAndTheOneAfterIt() {
        val store = Store(
            core = longPeanuts,
            messages = listOf("I'm allergic to peanuts.", "Dave is allergic to peanuts."),
            summaries = listOf("The user is allergic to peanuts."),
        )
        val (one, two) = longPeanuts
        assertEquals(
            "I found 2 memories about that: 1. \"$one\" (2 chat messages: \"Dave is allergic to peanuts\" and \"I'm allergic to peanuts\", 1 chat summary). 2. \"$two\". " +
                "Which one should I forget? Say the number, or say all of them.",
            ask("I'm allergic to peanuts"),
        )
        assertEquals(
            "I found this memory: \"$one\". Shall I forget it? Say yes to delete it. It also deletes 1 chat summary that says the same. " +
                "It also stops using 2 chat messages that mention it: \"Dave is allergic to peanuts\" and \"I'm allergic to peanuts\".",
            answer("1"),
        )
        answer("yes")
        assertEquals(listOf(ids("c1", "e1", "m1 m2")), store.calls)
    }

    @Test
    fun r2l4_aSurnameThatIsAWordStillCounts() {
        Store(core = listOf("Nick Bird's cat is called Kiwi"), name = "Nick Bird")
        assertLacks(ask("my bird is called Kiwi"), "cat")
        Store(core = listOf("Nick Bird's bird is called Kiwi", "Nick Bird's cat is called Kiwi"), name = "Nick Bird")
        val asked = ask("my bird is called Kiwi")
        assertHas(asked, "\"Nick Bird's bird is called Kiwi\"")
        assertLacks(asked, "cat")
    }

    @Test
    fun r2q4_aSummaryThatSaysTheOppositeIsNotOffered() {
        Store(summaries = listOf("The user loves coriander."))
        assertLacks(ask("I hate coriander"), "loves")
    }

    // ── Review round 3 of #2954 (c54498298)

    @Test
    fun r3m1_theReplySaysThatAnotherMemoryMentionsItAndAskingAgainFindsIt() {
        val store = Store(core = listOf("User has asthma", "User suffers from asthma"))
        assertLacks(ask("I have asthma"), "suffers", "more")
        assertEquals("Forgotten: \"User has asthma\". There is 1 more memory that mentions it. Ask again to forget it.$UNDO", answer("yes"))
        assertHas(ask("I have asthma"), "\"User suffers from asthma\"")
        assertEquals("Forgotten: \"User suffers from asthma\".$UNDO", answer("yes"))
        assertEquals(emptyMap<String, String>(), store.core)

        Store(core = listOf("User has asthma", "User suffers from asthma", "Nick uses an inhaler for asthma"))
        ask("I have asthma")
        assertHas(answer("yes"), "There are 2 more memories that mention it. Ask again to forget them.")
    }

    @Test
    fun r3m1_anOppositeOrAnotherThingIsNotCounted() {
        for ((request, forgotten, kept) in listOf(
            Triple("I hate coriander", "User hates coriander", "User loves coriander"),
            Triple("I'm allergic to nuts", "Nick is allergic to nuts", "Nick is allergic to nuts no longer"),
            Triple("my cat is called Kiwi", "Nick's cat is called Kiwi", "Nick's bird is called Kiwi"),
        )) {
            val store = Store(core = listOf(forgotten, kept))
            ask(request)
            assertEquals("Forgotten: \"$forgotten\".$UNDO", answer("yes"))
            assertEquals(listOf(kept), store.core.values.toList())
        }
    }

    @Test
    fun r3m1_aPetsNameIsNotTheUsersName() {
        Store(core = listOf("Nick's cat's name is Kiwi"))
        assertLacks(ask("my name is Nick"), "Kiwi")

        val store = Store(core = listOf("User's name is Nick", "Nick's cat's name is Kiwi"))
        assertLacks(ask("my name is Nick"), "Kiwi")
        assertEquals("Forgotten: \"User's name is Nick\".$UNDO", answer("yes"))
        assertEquals(listOf("Nick's cat's name is Kiwi"), store.core.values.toList())
    }

    @Test
    fun r3l2_likingOneThingAndHatingAnotherIsNoOpposite() {
        for ((request, memory) in listOf(
            "I love my brown labrador Biscuit" to "Nick's brown labrador Biscuit hates the postie",
            "my dog Biscuit likes cheese" to "Nick's dog Biscuit eats cheese and hates baths",
            "my wife Ana likes the red car" to "Nick's wife Ana drives the red car and hates parking",
        )) {
            Store(core = listOf(memory))
            assertHas(ask(request), "\"$memory\"")
        }
    }

    /**
     * The random test below seldom has two long memories, a short message and "all" at once, so it missed round 2's H1 for
     * a which-one question. Here every round has them: after "all", nothing that states the request is left.
     */
    @Test
    fun r3l3_allAfterAWhichOneQuestionLeavesNothingThatStatesTheRequest() {
        val random = Random(2954)
        val states = setOf("I'm allergic to peanuts.", "The user is allergic to peanuts.")
        val messages = listOf("I'm allergic to peanuts.", "I shop on Saturdays.", "I like tea.", "Thanks, Nick!")
        val rows = listOf("The user is allergic to peanuts.", "The user shops on Saturdays.", "The user likes tea.")
        val others = listOf("Nick likes tea", "User's name is Nick", cake, zoo)
        var checked = 0
        repeat(300) { round ->
            fun List<String>.some() = List(random.nextInt(5)) { listOf("a|", "b|").random(random) + random(random) }
            val store = Store(longPeanuts + others.shuffled(random).take(random.nextInt(4)), messages.some(), rows.some())
            val stating = (store.messages + store.summaries).filterValues { textOf(it) in states }.keys
            val question = ask("I'm allergic to peanuts")
            assertHas(question, "Which one")
            var turns = 0
            answer("all")
            while (pending.isAwaitingConfirmation() && turns++ < 3) answer("yes")
            val detail = "round $round, asked: $question, gone: ${store.calls}"
            val (coreGone, rowsGone, messagesGone) = store.calls.single()
            assertEquals(setOf("c1", "c2"), coreGone.toSet(), detail)
            assertEquals(stating, (rowsGone + messagesGone).toSet(), detail)
            if (stating.isNotEmpty()) checked++
        }
        println("random which-one forgets with something to leave behind: $checked")
        assertTrue(checked > 100, "$checked")
    }

    @Test
    fun everyMessageThatGivesTheNameIsMarkedWhateverWordComesBeforeIt() {
        // S21 phone test: "Remember", "Saved" and "Hi" were taken as the owner of the name, so these messages stayed.
        val giving = listOf(
            "Remember that my name is Wren.", "✓ Saved: \"my name is Wren\".", "Hi, my name is Wren.",
            "Got it, your name is Wren.", "Remember that I'm called Wren.",
        )
        val other = listOf("Thanks for the help, Wren!", "My friend's name is Wren.", "Remember my dog's name is Wren.")
        for (name in listOf("Wren", null)) {
            val store = Store(core = listOf("my name is Wren"), messages = giving + other, name = name)
            store.replies += listOf("m2", "m4")
            ask("my name is Wren")
            answer("yes")
            assertEquals(listOf(ids("c1", "", "m1 m2 m3 m4 m5")), store.calls, "user name: $name")
            assertEquals(other, store.messages.values.toList())
        }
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
        var leftoversChecked = 0
        repeat(4_000) { round ->
            fun <T> List<T>.some(max: Int): List<T> = shuffled(random).take(random.nextInt(max + 1))
            val who = listOf("cat", "bird", "fish").random(random)
            val name = listOf("Kiwi", "Bubbles", "Max").random(random)
            val core = listOf(
                "Nick's $who is called $name", "Nick has a $who named $name", "Nick likes tea", "Nick likes coffee",
                "Nick's $who $name visits the vet in June", "Nick's bird $name visits the vet in July", zoo, cake, "User's name is Nick",
                epiPen, longPeanuts[1],
            )
            val said = listOf(
                "My $who is called $name.", "I like tea.", "Nick likes coffee.", "$zoo.", "$cake.", "$name visits the vet in June.",
                "I shop on Saturdays.", "My bird is called $name too.", "I don't like tea.", "My name is Nick.",
                "I'm allergic to peanuts.", "Dave is allergic to peanuts.", "She's allergic to peanuts.", "Thanks, Nick!",
            )
            val rows = listOf(
                "The user has a $who named $name.", "The user has a $who named $name and shops on Saturdays.", "$zoo.",
                "The user needs $cake.", "The user likes tea.", "The user likes coffee and cake.", "The user's $who visits the vet.",
                "The user shops on Saturdays.", "The user does not like tea.", "The user's name is Nick.",
                "The user is allergic to peanuts.",
            )
            fun List<String>.inChats() = map { listOf("a|", "b|").random(random) + it }
            val store = Store(core.some(5), said.some(6).inChats(), rows.some(6).inChats())
            val request = listOf(
                "my $who is called $name", name, "Nick likes", "Hemi's party", "$name visits the vet", "I like tea", "my $who", "my name",
                "I'm allergic to peanuts", "I'm allergic to peanuts. My new doctor is Priya",
            ).random(random)

            // The user's own turns in this exchange (t1, t2 …) are left out: they may never go.
            fun texts() = (store.core + store.messages.filterKeys { !it.startsWith("t") } + store.summaries).mapValues { textOf(it.value) }
            store.turn("Forget $request")
            var question = ask(request)
            var then = texts()
            var offered = pending.pendingParams()?.get(ForgetMemoryPending.PARAM_MEMORY_COUNT)?.toInt() ?: 0
            var turn = 0
            var pickedBefore = false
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
                store.turn(given)
                val reply = answer(given)
                if (store.calls.isEmpty()) {
                    if (given in listOf("1", "2", "last")) pickedBefore = true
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
                // Nor is a message about someone else, whatever the kind of question.
                messagesGone.map { then.getValue(it) }.filter { "Dave" in it || "She" in it }.forEach {
                    assertTrue(it.removeSuffix(".") in quoted, "<$it> only counted. $detail")
                }
                assertFalse("t1" in messagesGone, "the request itself went. $detail")
                assertFalse(messagesGone.any { "Thanks" in then.getValue(it) }, "a message that only uses the name went. $detail")
                // "Forgotten" means that nothing is left which states the request in the same words,
                // unless the user picked one memory and kept the others.
                if (request.startsWith("I'm allergic to peanuts") && (!whichOne || given == "all") && !tookPart && !pickedBefore && before == then) {
                    leftoversChecked++
                    val left = (store.core + store.messages - "t1" + store.summaries).values.map(::textOf)
                    val states = setOf("I'm allergic to peanuts.", "The user is allergic to peanuts.") + longPeanuts
                    assertEquals(emptyList<String>(), left.filter { it in states }, "left behind. $detail")
                }
                unquoted.forEach { assertFalse("shops" in then.getValue(it), "$it says more and was not quoted. $detail") }
                break
            }
        }
        println("random forgets: $forgets, after a which-one question: $picks, asked again: $askedAgain, checked for leftovers: $leftoversChecked")
        assertTrue(leftoversChecked > 50 && forgets > 1_000 && picks > 50 && askedAgain > 200, "$forgets, $picks, $askedAgain")
    }

    /** The profile states the fact, so it is removed or named. "May still mention it" is only for its words (#3009). */
    private fun isSaidInProfile(reply: String) = "our profile" in reply && "may still mention" !in reply

    // ── #3009: the same yes takes the fact out of the user profile ──────────────────────────────────────────────────

    private val biscuitProfile = "I'm Nick.\nI have a dog called Biscuit. I like jazz."

    @Test
    fun p1_theQuestionQuotesTheProfileSentenceAndTheSameYesRemovesIt() {
        val store = Store(listOf("Nick's dog is called Biscuit"), listOf("My dog is called Biscuit."), profile = biscuitProfile)
        assertHas(ask("my dog is called Biscuit"), "Shall I forget it?", "It also removes \"I have a dog called Biscuit\" from your profile.")
        val reply = answer("yes")
        assertHas(reply, "Forgotten:", "I also removed \"I have a dog called Biscuit\" from your profile.")
        assertLacks(reply, "still mentions")
        assertEquals("I'm Nick.\nI like jazz.", store.profile)
        val left = store.structure!!.toYaml()
        assertFalse(left.contains("Biscuit"), left)
        assertHas(left, "name: Nick", "jazz")
    }

    @Test
    fun p2_aSentenceThatSaysMoreStaysAndNothingIsCalledForgotten() {
        val more = "I'm Nick, I live in Dunedin and have a dog called Biscuit."
        val store = Store(listOf("Nick's dog is called Biscuit"), profile = more)
        assertLacks(ask("my dog is called Biscuit"), "profile")
        val reply = answer("yes")
        assertHas(reply, "I deleted the memory", ForgetMemoryReplies.IN_PROFILE)
        assertLacks(reply, "Forgotten")
        assertEquals(more, store.profile)
        assertTrue(store.structure == UserProfileParser.parse(more))
    }

    @Test
    fun p3_nothingChangesWithoutAYesOrWithoutTheFact() {
        val kept = Store(listOf("Nick's dog is called Biscuit"), profile = biscuitProfile)
        ask("my dog is called Biscuit")
        assertEquals(biscuitProfile, kept.profile)
        assertEquals(emptyList<Any>(), kept.calls)

        val other = Store(listOf("Nick's dog is called Biscuit"), profile = "I'm Nick. I like jazz.")
        assertLacks(ask("my dog is called Biscuit"), "profile")
        assertLacks(answer("yes"), "profile")
        assertEquals("I'm Nick. I like jazz.", other.profile)
    }

    @Test
    fun p4_aFactThatIsOnlyInTheProfile() {
        val store = Store(profile = biscuitProfile)
        assertEquals(
            "I found no saved memory about that, but your profile says \"I have a dog called Biscuit\". Shall I remove it from your profile? Say yes.",
            ask("my dog is called Biscuit"),
        )
        assertEquals("Okay, I removed \"I have a dog called Biscuit\" from your profile.$UNDO", answer("yes"))
        // The chat rebuilds its prompt on this outcome.
        assertEquals(ForgetOutcome.FORGOTTEN, pending.lastOutcome)
        assertEquals("I'm Nick.\nI like jazz.", store.profile)

        Store(profile = "I'm Nick, I live in Dunedin and have a dog called Biscuit.")
        assertEquals(ForgetMemoryReplies.NO_MATCH + ForgetMemoryReplies.IN_PROFILE, ask("my dog is called Biscuit"))
    }

    @Test
    fun p5_aWhichOneQuestionShowsTheProfileSentenceOfEachChoice() {
        val store = Store(listOf("Nick likes tea", "Nick likes coffee"), profile = "I like tea. I like coffee.")
        assertHas(ask("Nick likes"), "1. \"Nick likes tea\" (your profile: \"I like tea\").", "2. \"Nick likes coffee\" (your profile: \"I like coffee\").")
        assertHas(answer("2"), "Forgotten: \"Nick likes coffee\".", "I also removed \"I like coffee\" from your profile.")
        assertEquals("I like tea.", store.profile)
        assertEquals(listOf("I like tea"), store.structure?.rules)
    }

    @Test
    fun p5b_aPickTakesOnlyTheSentenceOfThePickedMemory() {
        val store = Store(listOf("Nick lives in Dunedin with Ana", "Nick lives in Dunedin near the beach"), profile = "I live in Dunedin.")
        assertHas(ask("I live in Dunedin"), "Which one")
        assertLacks(answer("2"), "I also removed")
        assertEquals("I live in Dunedin.", store.profile)
    }

    @Test
    fun p5c_theWhichOneQuestionSaysWhatOnlyAllOfThemRemoves() {
        val store = Store(listOf("Nick lives in Dunedin with Ana", "Nick lives in Dunedin near the beach"), profile = "I live in Dunedin.")
        assertHas(ask("I live in Dunedin"), "Which one", "All of them also removes \"I live in Dunedin\" from your profile.")
        assertHas(answer("all"), "I also removed \"I live in Dunedin\" from your profile.")
        assertEquals("", store.profile)
    }

    @Test
    fun p5d_wordsLeftInTheProfileAreNeverCalledForgotten() {
        for (profile in listOf("Drinks: tea/coffee.", "I like tea & biscuits.", "I like tea I like jazz")) {
            val store = Store(listOf("Nick likes tea"), profile = profile)
            ask("I like tea")
            val reply = answer("yes")
            assertHas(reply, "I deleted the memory", "our profile")
            assertLacks(reply, "Forgotten")
            assertEquals(profile, store.profile)
        }
    }

    @Test
    fun p5e_aSentenceEditedToSayMoreBeforeTheYesIsNotCalledGone() {
        val store = Store(profile = "I live in Dunedin.")
        ask("I live in Dunedin")
        store.profile = "I live in Dunedin with my brother."
        assertEquals(ForgetMemoryReplies.PROFILE_CHANGED, answer("yes"))
        assertEquals("I live in Dunedin with my brother.", store.profile)
        assertEquals(emptyList<Any>(), store.calls)

        ask("I live in Dunedin")
        val gone = Store(profile = "I live in Dunedin.")
        ask("I live in Dunedin")
        gone.profile = "I like jazz."
        assertEquals(ForgetMemoryReplies.ALREADY_GONE, answer("yes"))
    }

    @Test
    fun p6_aSentenceWrittenSinceTheQuestionIsAskedAboutFirst() {
        val store = Store(listOf("Nick likes tea"), profile = "I'm Nick.")
        ask("I like tea")
        store.profile = "I'm Nick. I like tea."
        assertHas(answer("yes"), "Since I asked, I found 1 new sentence in your profile.", "It also removes \"I like tea\"")
        assertEquals(emptyList<Any>(), store.calls)
        answer("yes")
        assertEquals("I'm Nick.", store.profile)
    }

    @Test
    fun p7_aFailedForgetNeverSaysForgotten() {
        val store = Store(listOf("Nick likes tea"), profile = "I like tea.")
        ask("I like tea")
        store.profileFails = true
        assertEquals(ForgetMemoryReplies.PROFILE_CHANGED, answer("yes"))
        assertEquals(ForgetOutcome.NOT_ACTED, pending.lastOutcome)
        assertEquals(1, store.core.size)
        assertEquals("I like tea.", store.profile)

        ask("I like tea")
        coEvery { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), any(), undo = any()) } throws IllegalStateException("disk full")
        assertInstanceOf(SkillResult.Failure::class.java, confirm())
        assertEquals(ForgetOutcome.NOT_ACTED, pending.lastOutcome)
    }

    private val notSaved = " I haven't saved the rest: \"he's called Max\". Say it again if you want me to remember it."

    @Test
    fun afterTheYesTheReplySaysThatTheNewStatementWasNotSaved() {
        for (request in listOf("my dog is called Biscuit, he's called Max", "my dog is called biscuit he's called Max")) {
            val store = Store(core = listOf("Nick's dog is called Biscuit"))
            store.turn("forget that $request")
            val question = ask(request)
            assertHas(question, "Shall I forget it?")
            assertLacks(question, "haven't saved")
            assertEquals("Forgotten: \"Nick's dog is called Biscuit\"." + notSaved + UNDO, answer("yes"))
        }
        coVerify(exactly = 0) { memoryRepository.addCoreMemory(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun aRequestWithNothingNewGetsNoExtraLine() {
        Store(core = listOf("Nick's dog is called Biscuit"))
        ask("my dog is called Biscuit, that's wrong")
        assertEquals("Forgotten: \"Nick's dog is called Biscuit\".$UNDO", answer("yes"))
    }

    @Test
    fun aReasonNeverLeadsToAnotherFact() {
        Store(core = listOf("Nick is allergic to peanuts", "Nick was late because of the ferry"))
        for (request in listOf("I'm allergic to cos lettuce", "I was late because of the rain")) {
            assertEquals(ForgetMemoryReplies.NO_MATCH, ask(request))
        }
    }

    @Test
    fun onlyOneShortStatementIsQuoted() {
        val whole = " I haven't saved the rest of your message. Say it again if you want me to remember it."
        assertEquals(notSaved, ForgetMemoryReplies.notSaved(listOf("he's called Max")))
        assertEquals(whole, ForgetMemoryReplies.notSaved(listOf("he's called Max", "he's three")))
        assertEquals(whole, ForgetMemoryReplies.notSaved(listOf("he's " + "very ".repeat(20) + "big")))
        assertEquals("", ForgetMemoryReplies.notSaved(emptyList()))
    }

    @Test
    fun theNewStatementIsStillNamedAfterAWhichOneQuestion() {
        Store(core = listOf("Nick likes tea", "Nick likes coffee"))
        assertHas(ask("Nick likes. He's into cocoa now"), "Which one should I forget?")
        assertHas(answer("yes"), "Which one should I forget?")
        assertHas(answer("2"), "Forgotten: \"Nick likes coffee\".", "I haven't saved the rest: \"He's into cocoa now\".")
    }

    @Test
    fun aForgetThatFindsNothingNamesTheNewStatementToo() {
        Store()
        assertEquals(ForgetMemoryReplies.NO_MATCH + notSaved, ask("my dog is called Biscuit, he's called Max"))
    }

    // ── "Forget my old address. My new one is …" (#3051) ──────────────────────────────────────────────────────────────

    /** Stores what is saved in [this], as the repository does, and returns the saved texts. */
    private fun Store.recordSaves(): MutableList<String> {
        val saved = mutableListOf<String>()
        coEvery { embeddingEngine.embedDocument(any()) } returns floatArrayOf()
        coEvery { memoryRepository.addCoreMemory(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            saved += firstArg<String>()
            "new${saved.size}".also { core[it] = firstArg() }
        }
        return saved
    }

    @Test
    fun aTakeBackAtTheEndSavesAndForgetsNothing() {
        for (request in listOf(
            "my old address. My new one is 5 Kea Street. Never mind", "my old address. My new one is 5 Kea Street, actually no",
            "my old address my new one is 5 kea street never mind", "my old address, my new address is 5 Kea Street. Actually, don't save that",
            "Mum's old phone number. Her new one is 021 555 0188 no don't",
            "my old address. My new one is 5 Kea Street. No stop", "my old address. My new one is 5 Kea Street, don't save that, I mean it",
            "my old address. My new one is 5 Kea Street. Stop. I mean it", "Mum's old surname. Her new one is Kemp. Never mind, thanks",
        )) {
            val store = Store(core = listOf("Nick's address is 1 Old Road"))
            val saved = store.recordSaves()
            store.turn("Forget $request.")
            assertEquals(ForgetMemoryReplies.TAKEN_BACK, ask(request), request)
            assertEquals(emptyList<String>(), saved, request)
            assertFalse(pending.isAwaitingConfirmation(), request)
        }
    }

    /** What is no number and no address, or goes on after it, can't be told from talk. The old one is offered, and the reply says what isn't saved. */
    @Test
    fun wordsThatAreNoClearValueAreNotSaved() {
        for (new in listOf("a secret", "easier to find", "at the library", "5 Kea Street call Mum", "5 Kea Street is it raining", "5 times better", "not ready")) {
            val store = Store(core = listOf("Nick's address is 1 Old Road"))
            val saved = store.recordSaves()
            store.turn("Forget my old address. My new one is $new.")
            val reply = ask("my old address. My new one is $new")
            assertEquals(emptyList<String>(), saved, new)
            assertFalse(reply.contains("I've saved"), reply)
        }
    }

    @Test
    fun theNewOneIsSavedAndTheOldOneIsOffered() {
        val rows = listOf(
            Triple("my old address. My new one is 5 Kea Street", "Nick's address is 1 Old Road", "Nick's new address is 5 Kea Street"),
            Triple("my old address my new one is 5 kea street", "Nick's address is 1 Old Road", "Nick's new address is 5 kea street"),
            Triple("my old address, my new address is 5 Kea Street", "Nick's old address is 1 Old Road", "Nick's new address is 5 Kea Street"),
            Triple("my old address. My new one is 5 Kea Street, Nelson", "Nick's address is 1 Old Road", "Nick's new address is 5 Kea Street, Nelson"),
            Triple("Mum's old phone number. Her new one is 021 555 0188", "Mum's phone number is 021 555 0123", "Mum's new phone number is 021 555 0188"),
        )
        for ((request, old, new) in rows) {
            val store = Store(core = listOf(old))
            val saved = store.recordSaves()
            store.turn("Forget $request.")
            val question = ask(request)
            assertEquals(listOf(new), saved, request)
            assertTrue(question.startsWith("I've saved: \"$new\". I found this memory: \"$old\". Shall I forget it?"), question)
            store.turn("yes")
            assertEquals("Forgotten: \"$old\".$UNDO", answer("yes"), request)
            assertEquals(listOf(new), store.core.values.toList(), request)
        }
    }

    @Test
    fun theNewOneIsSavedWhenThereIsNothingToForget() {
        val store = Store()
        val saved = store.recordSaves()
        assertEquals("I've saved: \"Nick's new address is 5 Kea Street\". " + ForgetMemoryReplies.NO_MATCH, ask("my old address. My new one is 5 Kea Street"))
        assertEquals(1, saved.size)
        // Said twice, it is saved once, and it is never offered as the old one.
        assertLacks(ask("my old address. My new one is 5 Kea Street"), "Shall I forget")
        assertEquals(1, saved.size)
    }

    /** Only words with an old thing and a new one before them can be a take-back. The title may be the thing to forget, or the new one. */
    @Test
    fun wordsThatMayBelongToTheRequestAreNoTakeBack() {
        for (request in listOf(
            "my old address. Just forget it", "my old address. Never mind the new one", "my old song. My new one is called Never Mind", "my old motto. My new motto is no stop",
            "my old address. My new one is 5 Kea Street. Forget it", "my old address. My new one is 5 Kea Street. Don't save that, just forget the old one",
            "my old address. My new one is 5 Kea Street. No wait, 7 Kea Street", "my dog Max. Never mind",
        )) {
            val store = Store(core = listOf("Nick's address is 1 Old Road"))
            val saved = store.recordSaves()
            assertFalse(ask(request) == ForgetMemoryReplies.TAKEN_BACK, request)
            assertEquals(emptyList<String>(), saved, request)
        }
    }

    /** The old one is looked for under another name only beside a new one that is really saved. */
    @Test
    fun withoutASavedNewOneNothingElseIsOffered() {
        val core = listOf("Nick's gate code is 7719", "Nick's address is 1 Rimu Road", "Nick's surname is Kemp", "Nick's phone number is 021 555 0123")
        val requests = listOf(
            "my old gate code. The new one is 5521", "my old address. My new one is a secret", "my old address my new one is 5 kea street nelson", "my old surname. My new one is Rata",
            "my old phone number. My new one is oh two one five five five", "my old address", "my old address. I moved",
        )
        for (request in requests) {
            val store = Store(core = core)
            val saved = store.recordSaves()
            val reply = ask(request)
            assertTrue(reply.startsWith(ForgetMemoryReplies.NO_MATCH), "$request: $reply")
            assertEquals(emptyList<String>(), saved, request)
            assertFalse(pending.isAwaitingConfirmation(), request)
        }
        Store(core = core)
        coEvery { embeddingEngine.embedDocument(any()) } returns floatArrayOf()
        coEvery { memoryRepository.addCoreMemory(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } throws IllegalStateException("disk full")
        assertEquals(ForgetMemoryReplies.NO_MATCH + " I haven't saved the rest: \"My new one is 5 Kea Street\". Say it again if you want me to remember it.", ask("my old address. My new one is 5 Kea Street"))
    }

    /** "Nick's address is 5 Kea Street" is no old address when that is the new one. */
    @Test
    fun aMemoryOfTheNewValueIsNotOffered() {
        val store = Store(core = listOf("Nick's address is 5 Kea Street"))
        store.recordSaves()
        assertLacks(ask("my old address. My new one is 5 Kea Street"), "Shall I forget")
    }

    @Test
    fun aStatementThatIsNoReplacementIsNotSaved() {
        val store = Store(core = listOf("Nick's address is 1 Old Road"))
        val saved = store.recordSaves()
        for (request in listOf(
            "my old address. I live at 5 Kea Street now", "my old address. My new car is red", "my old address. Her new one is 5 Kea Street",
            "my old address. My new one is nice but my new number is 12", "my old address. Is my new one 5 Kea Street?", "my old address", "my new address",
        )) {
            assertLacks(ask(request), "I've saved")
        }
        assertEquals(emptyList<String>(), saved)
    }

    private companion object {
        /** Ends every reply after a forget that ran (#2960). */
        const val DELETE = " To remove it from the chat too, say \"delete that message\" next."
        const val UNDO = " Say \"undo the forget\" soon if you want it back."
    }
}
