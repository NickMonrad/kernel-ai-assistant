package com.kernel.ai.core.skills.natives

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.MessageEmbeddingEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.repository.ForgetUndo
import com.kernel.ai.core.memory.repository.MemoryRepositoryImpl
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import com.kernel.ai.core.skills.SkillResult
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #3278: a forget in chat hides the messages that the memory was made from, also when they say it in other words, as the Memory
 * screen does. The handler and the store are the real ones, on an in-memory Room database.
 */
class ForgetLinkedMessageTest {
    private lateinit var db: KernelDatabase
    private lateinit var memory: MemoryRepositoryImpl
    private lateinit var handler: NativeIntentHandler
    private val pending = ForgetMemoryPending()

    private val said = "We're shifting to Nelson in March because Aroha got a job at the hospital there."

    @BeforeEach
    fun setUp(): Unit = runBlocking {
        ForgetUndo.clear()
        db = Room.inMemoryDatabaseBuilder(mockk<Context>(relaxed = true), KernelDatabase::class.java)
            .setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
        // withTransaction needs Android's SQLite.
        mockkStatic("androidx.room.RoomDatabaseKt")
        val block = slot<suspend () -> Any?>()
        coEvery { any<KernelDatabase>().withTransaction(capture(block)) } coAnswers { block.captured.invoke() }
        memory = MemoryRepositoryImpl(
            db.episodicMemoryDao(), db.coreMemoryDao(), db.kiwiMemoryDao(),
            mockk<EmbeddingIndexMigration>(relaxed = true) { coEvery { ensureCurrent() } returns true },
            mockk(relaxed = true), db, db.messageDao(), db.messageEmbeddingDao(),
        )
        val profile = mockk<UserProfileRepository>(relaxed = true) {
            coEvery { getName() } returns "Tama"
            coEvery { get() } returns ""
        }
        handler = NativeIntentHandler(
            context = mockk(relaxed = true),
            clockRepository = mockk(relaxed = true),
            clockAlertController = mockk(relaxed = true),
            listItemDao = mockk(relaxed = true),
            listNameDao = mockk(relaxed = true),
            contactAliasRepository = mockk(relaxed = true),
            importantDateRepository = mockk(relaxed = true) { coEvery { getAll() } returns emptyList() },
            calendarBirthdayLookup = mockk(relaxed = true),
            calendarEventStore = mockk(relaxed = true),
            memoryRepository = memory,
            embeddingEngine = mockk(relaxed = true),
            cookingConversionService = mockk(relaxed = true),
            currencyConversionService = mockk(relaxed = true),
            userProfileRepository = profile,
            noteDao = mockk(relaxed = true),
            noteSmartTitleUseCase = mockk(relaxed = true),
            listNotificationScheduler = mockk(relaxed = true),
            forgetMemoryPending = pending,
        )
        db.conversationDao().insert(ConversationEntity(id = "chat", title = "Chat", createdAt = 1L, updatedAt = 1L))
    }

    @AfterEach
    fun tearDown() {
        ForgetUndo.clear()
        unmockkStatic("androidx.room.RoomDatabaseKt")
        db.close()
    }

    private val quoted = "We're shifting to Nelson in March"

    /** A message of the user, in the index. */
    private suspend fun message(id: String, text: String) {
        db.messageDao().insert(MessageEntity(id = id, conversationId = "chat", role = "user", content = text, thinkingText = null, timestamp = 10L))
        db.messageEmbeddingDao().insert(MessageEmbeddingEntity(messageId = id, conversationId = "chat"))
    }

    private suspend fun save(text: String, vararg sources: String) =
        memory.addCoreMemory(text, "user", floatArrayOf(), sourceMessageIds = sources.toList())

    private suspend fun run(intent: String, params: Map<String, String> = emptyMap()): String =
        (handler.handle(intent, params) as SkillResult.DirectReply).content

    private suspend fun confirm() = run("confirm_forget_memory", pending.pendingParams().orEmpty())

    /** The messages that a search can still return and the model can still see. */
    private suspend fun usedMessages(): Set<String> {
        val used = db.messageDao().getModelFacingByConversation("chat").map { it.id }
        assertEquals(used.toSet(), used.filter { db.messageEmbeddingDao().getRowIdForMessage(it) != null }.toSet())
        listOf("m1", "m2", "other").filter { it !in used }.forEach { assertEquals(null, db.messageEmbeddingDao().getRowIdForMessage(it)) }
        return used.toSet()
    }

    @Test
    fun `a yes hides the message behind a reworded memory, and an undo brings both back`() = runBlocking {
        message("m1", said)
        message("other", "I like tea.")
        save("Tama is moving to Nelson in March", "m1")

        val question = run("forget_memory", mapOf("query" to "I'm moving to Nelson"))
        assertTrue("Tama is moving to Nelson in March" in question, question)
        assertTrue("It also stops using 1 chat message that mentions it: \"$quoted" in question, question)
        assertEquals(setOf("m1", "other"), usedMessages())
        val reply = confirm()

        assertTrue(reply.startsWith("Forgotten: \"Tama is moving to Nelson in March\". I also stopped using the chat message I found that mentions it;"), reply)
        // The message was not found by its words, so it is not offered for deleting.
        assertFalse(ForgetMemoryReplies.offersDelete(reply), reply)
        assertEquals(emptyList<String>(), memory.getAllCoreMemories().map { it.content })
        assertEquals(setOf("other"), usedMessages())

        val undone = run("undo_forget")
        assertTrue("I'll also use the chat message again" in undone, undone)
        assertEquals(listOf("Tama is moving to Nelson in March"), memory.getAllCoreMemories().map { it.content })
        assertEquals(setOf("m1", "other"), usedMessages())
    }

    /** What the question, the reply and the undo say of the chat messages, and the reply. */
    private suspend fun countsOf(query: String, count: String): String {
        val before = usedMessages()
        val question = run("forget_memory", mapOf("query" to query))
        val reply = confirm()
        val hidden = before - usedMessages()
        val undone = run("undo_forget")
        val n = if (count == "1 chat message") "the chat message" else "the $count"
        assertTrue("It also stops using $count that " in question, question)
        assertTrue("I also stopped using $n I found that " in reply, reply)
        assertTrue("I'll also use $n again" in undone, undone)
        assertEquals(count.substringBefore(' ').toInt(), hidden.size)
        assertEquals(before, usedMessages())
        return reply
    }

    @Test
    fun `the question, the reply and the undo count the messages that are hidden, each once`() = runBlocking {
        message("m1", "I'm moving to Nelson in March.")
        message("other", "I like tea.")
        val first = save("Tama is moving to Nelson in March")
        val byWords = countsOf("I'm moving to Nelson", "1 chat message")
        assertTrue(ForgetMemoryReplies.offersDelete(byWords), byWords)

        // The same message, found by its words and by its link.
        memory.forgetMemoriesAndMessages(listOf(first), emptyList(), emptyList())
        val second = save("Tama is moving to Nelson in March", "m1")
        assertEquals(byWords, countsOf("I'm moving to Nelson", "1 chat message"))

        // One more, found only by its link. The offer to delete stays the same.
        memory.forgetMemoriesAndMessages(listOf(second), emptyList(), emptyList())
        message("m2", "The truck comes on the 9th, then it's the South Island for us.")
        save("Tama is moving to Nelson in March", "m1", "m2")
        val both = countsOf("I'm moving to Nelson", "2 chat messages")
        assertEquals(byWords.substringAfter("visible in the chat."), both.substringAfter("visible in the chat."))
    }

    @Test
    fun `picking one of two memories takes only its own source, and the question shows it first`() = runBlocking {
        message("m1", said)
        message("m2", "The truck comes on the 9th, then it's the South Island for us.")
        save("Tama likes tea", "m1")
        save("Tama likes coffee", "m2")

        val question = run("forget_memory", mapOf("query" to "Tama likes"))
        assertTrue("\"Tama likes coffee\" (1 chat message: " in question, question)
        val pick = pending.pendingParams().orEmpty() + (ForgetMemoryPending.PARAM_CHOICE to "2")
        var reply = run("confirm_forget_memory", pick)
        // A message that says more than the fact is quoted on its own first (#2954).
        if (pending.isAwaitingConfirmation()) {
            assertTrue("It also stops using 1 chat message" in reply, reply)
            reply = confirm()
        }

        assertTrue("I also stopped using the chat message I found" in reply, reply)
        assertEquals(setOf("m1"), usedMessages())
    }

    @Test
    fun `every source message of the memory goes, also one that a kept memory was made from, as on the Memory screen`() = runBlocking {
        message("m1", said)
        message("m2", "The truck comes on the 9th, then it's the South Island for us.")
        message("other", "I like tea.")
        val moving = save("Tama is moving to Nelson in March", "m1", "m2")
        val job = save("Aroha works at a hospital.", "m1")

        run("forget_memory", mapOf("query" to "I'm moving to Nelson"))
        confirm()

        assertEquals(setOf("other"), usedMessages())
        assertEquals(listOf(job), memory.getAllCoreMemories().map { it.id })
        assertEquals(emptyList<String>(), db.memorySourceDao().getForCoreMemory(job).map { it.messageId })

        run("undo_forget")
        assertEquals(setOf("m1", "m2", "other"), usedMessages())
        assertEquals(setOf("m1", "m2"), db.memorySourceDao().getForCoreMemory(moving).map { it.messageId }.toSet())
        assertEquals(listOf("m1"), db.memorySourceDao().getForCoreMemory(job).map { it.messageId })
    }
}
