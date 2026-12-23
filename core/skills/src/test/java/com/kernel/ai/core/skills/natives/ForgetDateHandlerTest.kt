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
        coVerify(exactly = 0) { memoryRepository.forgetMemoriesAndMessages(any(), any(), any()) }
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
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(listOf("core-0"), listOf("ep-0"), listOf("m0", "m2")) }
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
        coVerify(exactly = 1) { memoryRepository.forgetMemoriesAndMessages(emptyList(), emptyList(), listOf("m0")) }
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
}
