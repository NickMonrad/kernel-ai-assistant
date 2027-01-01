package com.kernel.ai.core.memory.prefs

import android.content.ContentResolver
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3389: the record of the last exchange, its 3 minutes, and the mark that lets a locked phone carry on. */
@OptIn(ExperimentalCoroutinesApi::class)
class LastExchangeStoreTest {

    private class FakeFile(var saved: LastExchange? = null) : LastExchangeFile {
        var failRead = false
        var failWrite = false
        var holdWrites: CompletableDeferred<Unit>? = null
        override suspend fun read(): LastExchange? = if (failRead) throw IOException("unreadable") else saved
        override suspend fun write(exchange: LastExchange) {
            holdWrites?.await()
            if (failWrite) throw IOException("disk full")
            saved = exchange
        }
        override suspend fun delete() {
            saved = null
        }
    }

    private val file = FakeFile()
    private var now = 1_000_000L
    private var boot = 7

    /** A new store on the same file is the app after its process was killed. */
    private fun TestScope.store() = LastExchangeStore(file, { now }, { boot }, backgroundScope)

    private suspend fun LastExchangeStore.exchange(chatId: String, isNew: Boolean = true, personal: Boolean = true) {
        val number = turnStarted(chatId, isNew, personal)
        replySaved(chatId, personal)
        turnEnded(chatId, number, openYesNo = false, stillSpeaking = false)
    }

    private suspend fun LastExchangeStore.lastIsRecent() = last()?.let(::isRecent) == true

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any<String>(), any<String>()) } returns 0
    }

    @AfterEach
    fun tearDown() = unmockkStatic(Log::class)

    @Test
    fun `the exchange is recent for 3 minutes after its end`() = runTest {
        val store = store()
        store.exchange("a")
        now += 2 * 60_000 + 59_000
        assertTrue(store.lastIsRecent())
        now += 2_000
        assertFalse(store.lastIsRecent())
        assertEquals("a", store.last()?.chatId, "the chat itself is still known")
    }

    @Test
    fun `the 3 minutes start when the speech ends, and a long answer stays recent while it speaks`() = runTest {
        val store = store()
        val number = store.turnStarted("a", isNewChat = true, personalAllowed = true)
        store.replySaved("a", personalAllowed = true)
        store.turnEnded("a", number, openYesNo = false, stillSpeaking = true)
        now += 5 * 60_000
        assertTrue(store.lastIsRecent(), "a bedtime story is still being read")
        store.turnEnded("a", number, openYesNo = false, stillSpeaking = false)
        now += 2 * 60_000
        assertTrue(store.lastIsRecent())
        now += 2 * 60_000
        assertFalse(store.lastIsRecent())
    }

    @Test
    fun `an answer that never ends does not stay recent for ever`() = runTest {
        val store = store()
        store.turnStarted("a", isNewChat = true, personalAllowed = true)
        now += LastExchangeStore.LONGEST_ANSWER_MS + 1
        assertFalse(store.lastIsRecent())
    }

    @Test
    fun `a killed process keeps the record, also when it was killed while answering`() = runTest {
        val first = store()
        first.turnStarted("a", isNewChat = true, personalAllowed = true)
        testScheduler.runCurrent()
        now += 60_000
        assertTrue(store().lastIsRecent())
        now += 3 * 60_000
        assertFalse(store().lastIsRecent(), "nothing is running in the new process")
    }

    @Test
    fun `a restart of the phone ends the 3 minutes`() = runTest {
        store().exchange("a")
        testScheduler.runCurrent()
        boot++
        now += 1_000
        assertFalse(store().lastIsRecent())
        boot--
        now = 5_000
        assertFalse(store().lastIsRecent(), "a time before the exchange is not recent")
    }

    @Test
    fun `no boot count means not recent`() = runTest {
        boot = LastExchangeStore.NO_BOOT_COUNT
        val store = store()
        store.exchange("a")
        assertFalse(store.lastIsRecent())
    }

    @Test
    fun `a chat held only while locked is safe, and one unlocked turn ends that for good`() = runTest {
        val store = store()
        store.exchange("a", personal = false)
        store.exchange("a", isNew = false, personal = false)
        assertTrue(store.isAllLocked("a"))
        store.exchange("a", isNew = false, personal = true)
        assertFalse(store.isAllLocked("a"))
        store.exchange("a", isNew = false, personal = false)
        assertFalse(store.isAllLocked("a"), "it never goes back")
    }

    @Test
    fun `a reply saved after the phone was unlocked makes the chat unsafe`() = runTest {
        val store = store()
        store.turnStarted("a", isNewChat = true, personalAllowed = false)
        store.replySaved("a", personalAllowed = true)
        assertFalse(store.isAllLocked("a"))
    }

    @Test
    fun `a chat with earlier messages that is not in the record is not safe`() = runTest {
        val store = store()
        store.exchange("a", personal = false)
        store.exchange("old", isNew = false, personal = false)
        assertFalse(store.isAllLocked("old"))
        assertFalse(store.isAllLocked("a"), "only the last chat can be safe")
    }

    @Test
    fun `an unlocked turn waits until the safe mark is gone from the file`() = runTest {
        val store = store()
        store.exchange("a", personal = false)
        testScheduler.runCurrent()
        assertEquals(true, file.saved?.allLocked)

        val disk = CompletableDeferred<Unit>()
        file.holdWrites = disk
        var goesOn = false
        backgroundScope.launch {
            store.turnStarted("a", isNewChat = false, personalAllowed = true)
            goesOn = true
        }
        testScheduler.runCurrent()
        assertFalse(goesOn)
        disk.complete(Unit)
        testScheduler.runCurrent()
        assertTrue(goesOn)
        assertEquals(false, file.saved?.allLocked)
    }

    @Test
    fun `a record that cannot be read is no record, and the next exchange still works`() = runTest {
        file.failRead = true
        val store = store()
        assertNull(store.last())
        store.exchange("a")
        assertTrue(store.lastIsRecent())
    }

    @Test
    fun `a failed write does not fail the turn`() = runTest {
        file.failWrite = true
        val store = store()
        store.exchange("a", personal = false)
        store.exchange("a", isNew = false, personal = true)
        assertFalse(store.isAllLocked("a"))
    }

    @Test
    fun `a failed write never leaves the old safe mark on disk`() = runTest {
        val store = store()
        store.exchange("a", personal = false)
        testScheduler.runCurrent()
        assertEquals(true, file.saved?.allLocked)

        file.failWrite = true
        store.turnStarted("a", isNewChat = false, personalAllowed = true)
        assertNull(file.saved, "the turn goes on only after the old record is gone")
        assertFalse(store().isAllLocked("a"))
        file.failWrite = false
        store.replySaved("a", personalAllowed = true)
        testScheduler.runCurrent()
        assertEquals(false, file.saved?.allLocked)
    }

    @Test
    fun `an open yes or no is kept until the next turn`() = runTest {
        val store = store()
        val number = store.turnStarted("a", isNewChat = true, personalAllowed = true)
        store.turnEnded("a", number, openYesNo = true, stillSpeaking = false)
        assertTrue(store.hasOpenYesNo("a"))
        assertFalse(store.hasOpenYesNo("b"))
        store.turnStarted("a", isNewChat = false, personalAllowed = true)
        assertFalse(store.hasOpenYesNo("a"))
    }

    @Test
    fun `the end of an older turn does not touch a newer one`() = runTest {
        val store = store()
        val old = store.turnStarted("a", isNewChat = true, personalAllowed = true)
        store.turnStarted("a", isNewChat = false, personalAllowed = true)
        store.turnEnded("a", old, openYesNo = true, stillSpeaking = false)
        assertFalse(store.hasOpenYesNo("a"))
        now += 4 * 60_000
        assertTrue(store.lastIsRecent(), "the newer turn is still being answered")
    }

    @Test
    fun `a late reply in another chat does not take the place of the running one`() = runTest {
        val store = store()
        store.turnStarted("b", isNewChat = true, personalAllowed = true)
        store.replySaved("a", personalAllowed = true)
        assertEquals("b", store.last()?.chatId)
    }

    @Test
    fun `the chat on the screen is given to one spoken command`() = runTest {
        val store = store()
        store.chatShown("a", shown = true)
        store.noteChatAtRequest(spoken = true)
        store.chatShown("a", shown = false)
        assertEquals("a", store.takeChatAtRequest())
        assertNull(store.takeChatAtRequest())

        store.noteChatAtRequest(spoken = true)
        assertNull(store.takeChatAtRequest(), "the chat left the screen before this command")
        store.chatShown("a", shown = true)
        store.noteChatAtRequest(spoken = false)
        assertNull(store.takeChatAtRequest(), "typed commands start a new chat")
    }

    @Test
    fun `the record survives on disk`() = runBlocking {
        val dir = Files.createTempDirectory("last-exchange").toFile()
        File(dir, "datastore").mkdirs()
        val context = mockk<Context>()
        every { context.applicationContext } returns context
        every { context.filesDir } returns dir
        every { context.contentResolver } returns mockk<ContentResolver>()
        mockkStatic(SystemClock::class, Settings.Global::class)
        try {
            every { SystemClock.elapsedRealtime() } answers { now }
            every { Settings.Global.getInt(any(), Settings.Global.BOOT_COUNT, any()) } returns 7
            val store = LastExchangeStore(context)
            val number = store.turnStarted("a", isNewChat = true, personalAllowed = false)
            store.turnEnded("a", number, openYesNo = true, stillSpeaking = false)
            val expected = LastExchange("a", now, 7, allLocked = true, openYesNo = true)
            withTimeout(5_000) { while (LastExchangeStore(context).last() != expected) delay(10) }
            val onDisk = File(dir, "datastore/last_exchange.preferences_pb")
            assertTrue(onDisk.exists())
            PreferencesExchangeFile(context).delete()
            assertFalse(onDisk.exists())
        } finally {
            unmockkStatic(SystemClock::class, Settings.Global::class)
        }
    }
}
