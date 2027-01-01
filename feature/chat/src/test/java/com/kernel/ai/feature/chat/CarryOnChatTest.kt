package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.prefs.LastExchange
import com.kernel.ai.core.memory.prefs.LastExchangeFile
import com.kernel.ai.core.memory.prefs.LastExchangeStore
import com.kernel.ai.core.memory.repository.ConversationRepository
import com.kernel.ai.core.memory.repository.MealPlanSessionRepository
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.feature.chat.CarryOnChat.Choice
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** The record of [LastExchangeStore] in memory. A second store on the same file is the app after a restart. */
internal class MemoryExchangeFile(var saved: LastExchange? = null) : LastExchangeFile {
    override suspend fun read(): LastExchange? = saved
    override suspend fun write(exchange: LastExchange) {
        saved = exchange
    }
    override suspend fun delete() {
        saved = null
    }
}

internal class TestClock(var nowMs: Long = 10_000_000L)

internal fun exchangeStore(
    scope: CoroutineScope,
    clock: TestClock,
    file: LastExchangeFile = MemoryExchangeFile(),
) = LastExchangeStore(file, { clock.nowMs }, { 1 }, scope)

/** #3389: which chat spoken words go to. Every row of the locked-phone table, and the cases with no usable chat. */
class CarryOnChatTest {

    private val conversations: ConversationRepository = mockk()
    private val mealPlans: MealPlanSessionRepository = mockk()
    private val clock = TestClock()
    private var locked = false
    private var optIn = false

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any<String>(), any<String>()) } returns 0
        LockedActionGate.install(locked = { locked }, optIn = { optIn })
        coEvery { conversations.getConversation(any()) } answers { chat(firstArg()) }
        coEvery { mealPlans.hasActiveSessionForConversation(any()) } returns false
    }

    @AfterEach
    fun tearDown() {
        LockedActionGate.install(locked = { false }, optIn = { false })
        unmockkStatic(Log::class)
    }

    private fun chat(id: String, archivedAt: Long? = null) =
        ConversationEntity(id = id, title = null, createdAt = 1L, updatedAt = 1L, archivedAt = archivedAt)

    /** A [CarryOnChat] whose last exchange, in chat "a", ended [agoMs] ago. */
    private suspend fun TestScope.after(agoMs: Long = 60_000L, personal: Boolean = true): CarryOnChat {
        val store = exchangeStore(backgroundScope, clock)
        val turn = store.turnStarted("a", isNewChat = true, personalAllowed = personal)
        store.turnEnded("a", turn, openYesNo = false, stillSpeaking = false)
        clock.nowMs += agoMs
        return CarryOnChat(store, conversations, mealPlans)
    }

    @Test
    fun `unlocked, a follow-up inside 3 minutes goes on and a later one starts a new chat`() = runTest {
        assertEquals(Choice.Same("a"), after(179_000).forSpokenWords(null))
        assertEquals(Choice.New, after(181_000).forSpokenWords(null))
    }

    @Test
    fun `unlocked, the chat on the screen goes on at any age and wins over the last one`() = runTest {
        assertEquals(Choice.Same("a"), after(3_600_000).forSpokenWords("a"))
        assertEquals(Choice.Same("b"), after().forSpokenWords("b"))
    }

    @Test
    fun `locked with the setting on, the last chat goes on but the chat behind the lock does not count`() = runTest {
        val carryOn = after()
        locked = true
        optIn = true
        assertEquals(Choice.Same("a"), carryOn.forSpokenWords("b"))
        clock.nowMs += 180_000
        assertEquals(Choice.New, carryOn.forSpokenWords("a"))
    }

    @Test
    fun `locked with the setting off, a chat said only while locked goes on`() = runTest {
        locked = true
        assertEquals(Choice.Same("a"), after(personal = false).forSpokenWords(null))
        assertEquals(Choice.New, after(181_000, personal = false).forSpokenWords(null))
    }

    @Test
    fun `locked with the setting off, a chat with an unlocked turn ends and the user is told`() = runTest {
        val carryOn = after(personal = true)
        locked = true
        assertEquals(Choice.NewWhileLocked, carryOn.forSpokenWords(null))
        assertEquals(Choice.NewWhileLocked, carryOn.forSpokenWords("a"))
        clock.nowMs += 180_000
        assertEquals(Choice.New, carryOn.forSpokenWords(null), "too old anyway, so nothing is said")
    }

    @Test
    fun `a deleted, archived or unknown last chat is a new chat`() = runTest {
        val carryOn = after()
        coEvery { conversations.getConversation("a") } returns null
        assertEquals(Choice.New, carryOn.forSpokenWords(null))
        assertFalse(carryOn.mayOpen("a"))
        coEvery { conversations.getConversation("a") } returns chat("a", archivedAt = 5L)
        assertEquals(Choice.New, carryOn.forSpokenWords("a"))
        assertFalse(carryOn.mayOpen("a"))
        assertEquals(Choice.New, CarryOnChat(exchangeStore(backgroundScope, clock), conversations, mealPlans).forSpokenWords(null))
    }

    @Test
    fun `a chat on the screen with an unfinished meal plan is left, and words go to a new chat`() = runTest {
        coEvery { mealPlans.hasActiveSessionForConversation("plan") } returns true
        assertEquals(Choice.New, after().forSpokenWords("plan"), "also when another chat is recent")
    }

    @Test
    fun `a last chat with an unfinished meal plan is a new chat, locked or not`() = runTest {
        val carryOn = after()
        coEvery { mealPlans.hasActiveSessionForConversation("a") } returns true
        assertEquals(Choice.New, carryOn.forSpokenWords(null))
        assertFalse(carryOn.mayOpen("a"))
        locked = true
        assertEquals(Choice.New, carryOn.forSpokenWords(null), "the lock is not the reason, so nothing is said")
    }

    @Test
    fun `a database that fails is a new chat, not a crash`() = runTest {
        val carryOn = after()
        coEvery { conversations.getConversation(any()) } throws IllegalStateException("closed")
        assertEquals(Choice.New, carryOn.forSpokenWords(null))
        assertFalse(carryOn.mayOpen("a"))
    }

    @Test
    fun `the chat is checked again when it opens`() = runTest {
        val carryOn = after(personal = true)
        assertTrue(carryOn.mayOpen("a"))
        locked = true
        assertFalse(carryOn.mayOpen("a"), "the phone locked in between")
        assertTrue(after(personal = false).mayOpen("a"))
    }
}
