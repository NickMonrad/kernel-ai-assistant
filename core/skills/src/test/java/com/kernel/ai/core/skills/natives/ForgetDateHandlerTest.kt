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
import com.kernel.ai.core.memory.entity.ImportantDateEntity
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #2958: one question for a birthday or anniversary, and one yes for the saved date, the memories, the summary and the messages. */
class ForgetDateHandlerTest {

    private val memoryRepository = mockk<MemoryRepository>(relaxed = true)
    private val profileRepository = mockk<UserProfileRepository>(relaxed = true)
    private val dates = mockk<ImportantDateRepository>(relaxed = true)
    private val pending = ForgetMemoryPending()
    private val embeddingEngine = mockk<EmbeddingEngine>(relaxed = true)
    private lateinit var handler: NativeIntentHandler

    @BeforeEach
    fun setUp() {
        JvmDatePatterns.install()
        handler = NativeIntentHandler(
            context = mockk<Context>(relaxed = true),
            clockRepository = mockk<ClockRepository>(relaxed = true),
            clockAlertController = mockk<ClockAlertController>(relaxed = true),
            listItemDao = mockk<ListItemDao>(relaxed = true),
            listNameDao = mockk<ListNameDao>(relaxed = true),
            contactAliasRepository = mockk<ContactAliasRepository>(relaxed = true),
            importantDateRepository = dates,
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
        coEvery { profileRepository.getName() } returns "Nick"
        memories()
        messages()
        summaries()
        saved()
    }

    @AfterEach
    fun restoreDatePatterns() = JvmDatePatterns.restore()

    private fun saved(vararg rows: Triple<String, Int, Int>) {
        coEvery { dates.getAll() } returns rows.mapIndexed { i, (label, day, month) ->
            ImportantDateEntity(id = i + 1L, label = label, normalizedLabel = label.lowercase(), month = month, day = day)
        }
    }

    private fun memories(vararg texts: String) {
        coEvery { memoryRepository.getAllCoreMemories() } returns texts.mapIndexed { i, t ->
            CoreMemoryEntity(id = "core-$i", content = t, createdAt = 0L, lastAccessedAt = 0L, source = "user", category = "user")
        }
    }

    private fun messages(vararg texts: String, role: String = "user") {
        coEvery { memoryRepository.messagesForForgetMatching(any()) } returns
            texts.mapIndexed { i, t -> ForgetMessageSource(id = "m$i", conversationId = "chat", role = role, content = t) }
    }

    private fun summaries(vararg texts: String) {
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(
            texts.mapIndexed { i, t -> EpisodicMemoryEntity(id = "ep-$i", conversationId = "chat", content = t, createdAt = 0L, lastAccessedAt = 0L) },
        )
    }

    private fun forget(query: String) = say("forget_memory", mapOf("query" to query))

    private fun yes(vararg extra: Pair<String, String>) = say("confirm_forget_memory", pending.pendingParams().orEmpty() + extra)

    private fun say(intent: String, params: Map<String, String>): String {
        val result = runBlocking { handler.handle(intent, params) }
        return (result as? SkillResult.DirectReply ?: error("$result")).content
    }

    private fun nothingDeleted() {
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), undo = any()) }
        coVerify(exactly = 0) { dates.deleteByLabel(any()) }
    }

    @Test
    fun `one yes takes the saved date, the memory, the summary and the messages, and the question names them`() {
        saved(Triple("my birthday", 5, 5), Triple("Mum's birthday", 3, 6))
        memories("Nick's birthday is 5 May", "Mum's birthday is 3 June", "Nick likes tea")
        messages("My birthday is 5 May", "Mum's birthday is 3 June", "I was born on 5 May 1990", "When is my birthday?")
        summaries("The user's birthday is 5 May.", "The user's mum has a birthday in June.")

        val question = forget("my birthday")

        listOf("Nick's birthday is 5 May", "my birthday, ", "Say yes").forEach { assertTrue(question.contains(it), question) }
        assertFalse(question.contains("3 June"), question)
        nothingDeleted()

        val done = yes()

        assertTrue(done.contains("I also deleted the saved date my birthday"), done)
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-0"), listOf("ep-0"), listOf("m0", "m2"), undo = any()) }
        coVerify(exactly = 1) { dates.deleteByLabel(any()) }
        coVerify(exactly = 1) { dates.deleteByLabel("my birthday") }
    }

    @Test
    fun `a date that is only in the list is offered and deleted`() {
        saved(Triple("Mum's birthday", 3, 6))

        val question = forget("Mum's birthday is 3 June")
        assertTrue(question.contains("I found the saved date Mum's birthday"), question)
        assertTrue(yes().startsWith("Forgotten: the saved date Mum's birthday"))
        coVerify(exactly = 1) { dates.deleteByLabel("Mum's birthday") }
    }

    @Test
    fun `a birthday that is only in the chat is offered and marked`() {
        messages("My birthday is 5 May")
        val question = forget("my birthday")
        assertTrue(question.contains("My birthday is 5 May"), question)
        yes()
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf("m0"), undo = any()) }
    }

    @Test
    fun `another person's day, a party and a question stay`() {
        memories("Sam's mum's birthday is 3 June", "Sam's birthday party is at the pool", "Sam's wedding anniversary is 1 May")
        messages("When is Sam's birthday?", "My birthday is 5 May", "Sam's birthday cake was lovely")
        assertEquals(ForgetMemoryReplies.NO_DATE, forget("Sam's birthday"))
        assertFalse(pending.isAwaitingConfirmation())
        nothingDeleted()
    }

    @Test
    fun `Jandal's own reply that repeats the day is found by your`() {
        messages("Your birthday is 5 May.", role = "assistant")
        assertTrue(forget("my birthday").contains("Your birthday is 5 May"))
    }

    @Test
    fun `a similar saved date is suggested and never deleted`() {
        saved(Triple("Mum's birthday", 3, 6))
        val reply = forget("Mums big birthday lunch birthday")
        assertFalse(pending.isAwaitingConfirmation(), reply)
        nothingDeleted()
    }

    @Test
    fun `a date saved after the question is asked about again`() {
        messages("My birthday is 5 May")
        forget("my birthday")
        saved(Triple("my birthday", 5, 5))
        val again = yes()
        assertTrue(again.contains("saved date"), again)
        assertTrue(pending.isAwaitingConfirmation())
        nothingDeleted()
    }

    @Test
    fun `a date that could not be deleted is said`() {
        saved(Triple("my birthday", 5, 5))
        coEvery { dates.deleteByLabel(any()) } throws IllegalStateException("db")
        forget("my birthday")
        val reply = yes()
        assertTrue(reply.contains("couldn't delete the saved date"), reply)
        assertFalse(reply.contains("Forgotten"), reply)
    }

    @Test
    fun `an ordinary fact leaves the saved dates alone`() {
        saved(Triple("my birthday", 5, 5))
        memories("Nick is allergic to nuts")
        forget("I'm allergic to nuts")
        yes()
        coVerify(exactly = 0) { dates.deleteByLabel(any()) }
    }

    // ── Blind review of PR #3107 ──

    @Test
    fun `a relative's birthday saved with the user's name is found, with and without my`() {
        listOf("mum's birthday", "my mum's birthday", "mums birthday", "Mum's birthday is 3 June").forEach { query ->
            memories("Nick's mum's birthday is 3 June", "Nick's birthday is 5 May", "Nick's mother-in-law's birthday is 7 July")
            messages("My mum's birthday is 3 June", "My birthday is 5 May")
            summaries("The user's mother has her birthday soon.", "The user's mum's birthday is 3 June.")
            val question = forget(query)
            assertTrue(question.contains("Nick's mum's birthday is 3 June"), "$query: $question")
            assertFalse(question.contains("5 May") || question.contains("7 July"), "$query: $question")
            yes()
        }
        coVerify(exactly = 4) { memoryRepository.forgetMemoriesAndMessages(listOf("core-0"), listOf("ep-1"), listOf("m0"), undo = any()) }
    }

    @Test
    fun `the whole owner has to match`() {
        val texts = arrayOf("Dave Smith's birthday is 3 June", "Sarah Smith's birthday is 9 August")
        memories(*texts); messages(*texts); summaries(*texts)
        assertFalse(forget("Dave Smith's birthday").contains("Sarah"))
        yes()
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-0"), listOf("ep-0"), listOf("m0"), undo = any()) }
        assertFalse(forget("dave smith's birthday").contains("Sarah"))
    }

    @Test
    fun `an in-law is one relative`() {
        memories("Nick's mother-in-law's birthday is 3 June", "Nick's father-in-law's birthday is 9 August", "Nick's mum's birthday is 1 May")
        listOf("my mother-in-law's birthday", "my mother in law's birthday").forEach {
            val question = forget(it)
            assertTrue(question.contains("3 June") && !question.contains("9 August") && !question.contains("1 May"), question)
        }
    }

    @Test
    fun `without an owner it asks whose, and finds nothing of the user's`() {
        saved(Triple("my birthday", 5, 5))
        messages("My birthday is 5 May")
        listOf("her birthday", "his birthday", "birthdays", "the anniversary", "her mum's birthday").forEach {
            assertEquals(ForgetMemoryReplies.WHOSE_DAY, forget(it), it)
            assertFalse(pending.isAwaitingConfirmation())
        }
        nothingDeleted()
    }

    @Test
    fun `two people with one name are picked from, and one yes deletes neither`() {
        memories("Dave's birthday is 3 June", "Dave's birthday is 9 August")
        messages("Dave's birthday is 3 June", "Dave's birthday is 9 August")
        val question = forget("Dave's birthday")
        assertTrue(question.contains("1. \"Dave's birthday, 3 June\" (1 memory, 1 chat message: "), question)
        assertTrue(yes().contains("Which one should I forget?"))
        nothingDeleted()
        yes(ForgetMemoryPending.PARAM_CHOICE to "2")
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-1"), emptyList(), listOf("m1"), undo = any()) }
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), undo = any()) }
    }

    @Test
    fun `a first name that two people share is picked from by surname, and a date picks too`() {
        memories("Dave Smith's birthday is 3 June", "Dave Jones's birthday is 9 August")
        saved(Triple("Dave Smith's birthday", 3, 6))
        messages("Dave Jones's birthday is 9 August")
        assertTrue(forget("Dave's birthday").contains("2. \"Dave Jones's birthday, 9 August\""))
        yes(ForgetMemoryPending.PARAM_CHOICE to "1")
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-0"), emptyList(), emptyList(), undo = any()) }
        coVerify(exactly = 1) { dates.deleteByLabel("Dave Smith's birthday") }
        val question = forget("Dave's birthday is 9 August")
        assertTrue(question.contains("Dave Jones") && !question.contains("Dave Smith"), question)
    }

    @Test
    fun `all of them deletes every day that was listed`() {
        memories("Dave's birthday is 3 June", "Dave's birthday is 9 August")
        forget("Dave's birthday")
        yes(ForgetMemoryPending.PARAM_CHOICE to "all")
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-0", "core-1"), any(), any(), undo = any()) }
    }

    @Test
    fun `two birthdays in one request are both taken`() {
        listOf("Sam's birthday and Kate's birthday", "Sam's birthday and Kate's", "Sam and Kate's birthdays", "sam's and kate's birthdays").forEach { query ->
            memories("Sam's birthday is 3 June", "Kate's birthday is 9 August", "Rex's birthday is 1 May")
            saved(Triple("Kate's birthday", 9, 8))
            val question = forget(query)
            assertTrue(question.contains("3 June") && question.contains("9 August") && !question.contains("Rex"), "$query: $question")
            yes()
        }
        coVerify(exactly = 4) { memoryRepository.forgetMemoriesAndMessages(listOf("core-0", "core-1"), any(), any(), undo = any()) }
        coVerify(exactly = 4) { dates.deleteByLabel("Kate's birthday") }
    }

    @Test
    fun `a birthday beside another thing is asked for one at a time`() {
        saved(Triple("my birthday", 5, 5))
        listOf("my birthday and my address", "my address and my birthday").forEach { assertEquals(ForgetMemoryReplies.ONE_AT_A_TIME, forget(it), it) }
        nothingDeleted()
    }

    @Test
    fun `my sister and my sister Kate can be one person`() {
        memories("Nick's sister Kate's birthday is 3 June")
        listOf("my sister's birthday", "Kate's birthday", "my sister Kate's birthday").forEach { assertTrue(forget(it).contains("3 June"), it) }
    }

    @Test
    fun `a shared anniversary belongs to both`() {
        memories("Nick's mum and dad's anniversary is 3 June", "Nick's dad's anniversary is 9 August")
        val question = forget("my mum and dad's anniversary")
        assertTrue(question.contains("3 June") && !question.contains("9 August"), question)
    }

    @Test
    fun `everything has a fixed answer and deletes nothing`() {
        memories("Nick's birthday is 5 May")
        assertEquals(ForgetMemoryReplies.EVERYTHING, forget("everything"))
        assertFalse(pending.isAwaitingConfirmation())
        nothingDeleted()
    }

    // ── Second blind review of PR #3107, and Jandal's replies (#3050) ──

    @Test
    fun `an anniversary is the same in any order`() {
        listOf("Dad and Mum's anniversary", "my dad and mum's anniversary", "Mum and Dad's anniversary", "dad's and mum's anniversary").forEach {
            memories("Nick's mum and dad's anniversary is 3 June", "Nick's dad's anniversary is 9 August")
            saved(Triple("Mum and Dad's anniversary", 3, 6))
            val question = forget(it)
            assertTrue(question.contains("3 June") && question.contains("the saved date Mum and Dad's anniversary") && !question.contains("9 August"), "$it: $question")
        }
    }

    private fun chat(vararg texts: Pair<String, String>) {
        coEvery { memoryRepository.messagesForForgetMatching(any()) } returns
            texts.mapIndexed { i, (role, t) -> ForgetMessageSource(id = "m$i", conversationId = "chat", role = role, content = t) }
    }

    @Test
    fun `Jandal's replies about a relative's birthday are marked too, in other words as well`() {
        memories("Nick's mum's birthday is 3 June")
        chat(
            "user" to "My mum's birthday is 3 June",
            "assistant" to "Got it. Your mum's birthday is on June 3rd.",
            "assistant" to "Your mum turns 60 on 3 June, so book a table early.",
            "assistant" to "A cake for your mum on 3 June sounds lovely.",
            "user" to "Mum turns 60 on 3 June",
            // Not about her day.
            "assistant" to "A cake for your dad on 3 June sounds lovely.",
            "assistant" to "Sam's mum turns 60 on 3 June.",
            "assistant" to "3 June is a public holiday.",
            "assistant" to "Your mum might like a book.",
            "assistant" to "Your mum's flight is on 9 August.",
            "assistant" to "How do I bake a cake for mum on 3 June?",
        )
        val question = forget("my mum's birthday")
        assertTrue(question.contains("5 chat messages"), question)
        yes()
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-0"), emptyList(), listOf("m0", "m1", "m2", "m3", "m4"), undo = any()) }
    }

    @Test
    fun `a reply about one of two people with one name goes only with that one`() {
        memories("Dave Smith's birthday is 3 June", "Dave Jones's birthday is 9 August")
        chat(
            "assistant" to "Dave Smith turns 40 on 3 June.",
            "assistant" to "A card for Dave Jones on 9 August is a nice idea.",
            "assistant" to "A present for Dave on 3 June is a nice idea.",
            "assistant" to "Sarah Smith turns 40 on 3 June.",
        )
        val question = forget("Dave's birthday")
        assertTrue(question.contains("1. \"Dave Smith's birthday, 3 June\" (1 memory, 2 chat messages: "), question)
        assertTrue(question.contains("2. \"Dave Jones's birthday, 9 August\" (1 memory, 1 chat message: "), question)
        yes(ForgetMemoryPending.PARAM_CHOICE to "1")
        yes()
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-0"), emptyList(), listOf("m0", "m2"), undo = any()) }
    }

    @Test
    fun `a reply about two Daves on different days goes with its own date`() {
        memories("Dave's birthday is 3 June", "Dave's birthday is 9 August")
        chat("assistant" to "Dave turns 40 on 9 August.", "assistant" to "A present for Dave on 3 June is a nice idea.")
        forget("Dave's birthday")
        // The reply says more than the date, so it is quoted before it goes (#2954).
        val quoted = yes(ForgetMemoryPending.PARAM_CHOICE to "2")
        assertTrue(quoted.contains("Dave turns 40 on 9 August"), quoted)
        nothingDeleted()
        yes()
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-1"), emptyList(), listOf("m0"), undo = any()) }
    }

    @Test
    fun `the user's own birthday finds the replies that give it, not a relative's`() {
        memories("Nick's birthday is 5 May")
        chat(
            "user" to "I turn 40 on 5 May",
            "assistant" to "Your birthday is on May 5th.",
            "assistant" to "Your mum turns 60 on 5 May.",
            "assistant" to "5 May looks sunny.",
        )
        forget("my birthday")
        yes()
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-0"), emptyList(), listOf("m0", "m1"), undo = any()) }
    }

    // ── #2960: undo ───────────────────────────────────────────────────────────────────────────────────────────────────

    private fun undone(dates: List<ImportantDateEntity>) =
        com.kernel.ai.core.memory.repository.ForgetUndone(listOf("Dave's birthday is 3 June"), 0, 0, 1, 0, emptyList(), false, dates, null)

    @Test
    fun `the forget hands over the saved date and the names of the memories, and the reply offers the undo once`() {
        saved(Triple("Dave's birthday", 3, 6))
        memories("Dave's birthday is 3 June")
        val row = ImportantDateEntity(id = 1L, label = "Dave's birthday", normalizedLabel = "dave's birthday", month = 6, day = 3)
        coEvery { dates.findByLabel("Dave's birthday") } returns row
        val note = io.mockk.slot<com.kernel.ai.core.memory.repository.ForgetUndoNote>()
        coEvery { memoryRepository.forgetMemoriesAndMessages(any(), any(), any(), any(), capture(note)) } returns Unit

        val question = say("forget_memory", mapOf("query" to "Dave's birthday"))
        assertFalse("undo" in question, question)
        val reply = yes()

        assertTrue(reply.endsWith(" Say \"undo the forget\" soon if you want it back."), reply)
        assertEquals(listOf(row), note.captured.dates)
        assertEquals(setOf("core-0"), note.captured.memoryIds)
    }

    @Test
    fun `an undo saves the date again, and says so when it cannot`() {
        val row = ImportantDateEntity(id = 1L, label = "Dave's birthday", normalizedLabel = "dave's birthday", month = 6, day = 3)
        coEvery { memoryRepository.undoForget("reply") } returns undone(listOf(row))
        coEvery { dates.restore(row) } returns true
        val ok = say("undo_forget", mapOf(ForgetMemoryPending.PARAM_REPLY_ID to "reply"))
        assertTrue(ok.startsWith("Okay, I've brought back the memory \"Dave's birthday is 3 June\" and "), ok)
        assertFalse("couldn't" in ok, ok)
        assertEquals(ForgetOutcome.UNDONE, pending.lastOutcome)

        coEvery { dates.restore(row) } throws IllegalStateException("Dave")
        val lost = say("undo_forget", mapOf(ForgetMemoryPending.PARAM_REPLY_ID to "reply"))
        assertTrue("I couldn't bring back" in lost && "Important dates" in lost, lost)
    }

    @Test
    fun `leaving the chat in the middle of an undo still saves the date again`() = runBlocking {
        val row = ImportantDateEntity(id = 1L, label = "Dave's birthday", normalizedLabel = "dave's birthday", month = 6, day = 3)
        val undoing = kotlinx.coroutines.CompletableDeferred<Unit>()
        val left = kotlinx.coroutines.CompletableDeferred<Unit>()
        var isSaved = false
        coEvery { memoryRepository.undoForget(any()) } coAnswers {
            undoing.complete(Unit)
            left.await()
            undone(listOf(row))
        }
        coEvery { dates.restore(row) } coAnswers {
            kotlinx.coroutines.delay(1)
            isSaved = true
            true
        }

        val turn = launch { handler.handle("undo_forget", emptyMap()) }
        undoing.await()
        turn.cancel()
        left.complete(Unit)
        turn.join()

        assertTrue(isSaved)
    }

    @Test
    fun `an undo with nothing held says so, and a failed one asks to try again`() {
        coEvery { memoryRepository.undoForget(null) } returns null
        assertEquals(ForgetMemoryReplies.NOTHING_TO_UNDO, say("undo_forget", emptyMap()))
        assertEquals(ForgetOutcome.NOT_ACTED, pending.lastOutcome)
        coEvery { memoryRepository.undoForget(null) } throws IllegalStateException("disk")
        assertEquals(ForgetMemoryReplies.UNDO_FAILED, say("undo_forget", emptyMap()))
        assertEquals(ForgetOutcome.NOT_ACTED, pending.lastOutcome)
    }
}
