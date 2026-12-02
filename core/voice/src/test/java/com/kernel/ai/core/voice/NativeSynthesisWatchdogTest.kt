package com.kernel.ai.core.voice

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NativeSynthesisWatchdogTest {
    @Test
    fun `native synthesis that never returns times out within the budget`() {
        val neverReturns = CountDownLatch(1)
        try {
            val startedNs = System.nanoTime()
            assertThrows(TimeoutException::class.java) {
                runBlocking { withNativeSynthesisWatchdog("Test", budgetMs = 200L) { neverReturns.await(); 0 } }
            }
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNs)
            assertTrue(elapsedMs < 10_000L, "timed out after ${elapsedMs}ms")
        } finally {
            neverReturns.countDown()
        }
    }

    @Test
    fun `a timeout runs onStuck exactly once before the caller sees it`() {
        val neverReturns = CountDownLatch(1)
        val stuckCalls = AtomicInteger()
        try {
            assertThrows(TimeoutException::class.java) {
                runBlocking {
                    withNativeSynthesisWatchdog("Test", budgetMs = 100L, onStuck = { stuckCalls.incrementAndGet() }) {
                        neverReturns.await()
                        0
                    }
                }
            }
            assertEquals(1, stuckCalls.get())
        } finally {
            neverReturns.countDown()
        }
    }

    @Test
    fun `a cancelled caller waits for a native call that finishes within its budget`() = runBlocking {
        val started = CountDownLatch(1)
        val finished = AtomicBoolean(false)
        val caller = launch(Dispatchers.Default) {
            withNativeSynthesisWatchdog("Test", budgetMs = 10_000L) {
                started.countDown()
                Thread.sleep(300L)
                finished.set(true)
                0
            }
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        caller.cancelAndJoin()
        // The native call still runs under the caller's locks, so the cancelled caller must not return before it ends.
        assertTrue(finished.get())
    }

    @Test
    fun `native synthesis that returns in time yields its audio`() = runBlocking {
        assertEquals(42, withNativeSynthesisWatchdog("Test", budgetMs = 5_000L) { 42 })
    }

    @Test
    fun `a null result is returned as null and is not mistaken for a timeout`() = runBlocking {
        assertNull(withNativeSynthesisWatchdog<String?>("Test", budgetMs = 5_000L) { null })
    }

    @Test
    fun `native synthesis that throws rethrows its error`() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking { withNativeSynthesisWatchdog("Test", budgetMs = 5_000L) { error("engine failed") } }
        }
    }

    @Test
    fun `budget covers a 13 second sentence synthesised at real-time factor five`() {
        // 195 characters at about 15 characters a second is about 13 s of audio; at RTF 5 synthesis takes 65 s.
        assertTrue(nativeSynthesisBudgetMs(195) >= 65_000L)
    }

    @Test
    fun `budget keeps the base for short text and the absolute cap for long text`() {
        assertEquals(30_000L, nativeSynthesisBudgetMs(10))
        assertEquals(180_000L, nativeSynthesisBudgetMs(100_000))
    }

    @Test
    fun `a timed-out call ends its reply, and the next call on the instance runs once the first returns`() = runBlocking {
        val slot = NativeCallSlot()
        val stuckCalls = AtomicInteger()
        assertThrows(TimeoutException::class.java) {
            runBlocking {
                withNativeSynthesisWatchdog("Test", budgetMs = 100L, onStuck = { stuckCalls.incrementAndGet() }, slot = slot) {
                    Thread.sleep(400L)
                    0
                }
            }
        }
        // The first call has not returned at its timeout, so it is not stuck yet; the next call waits for it.
        assertEquals(42, withNativeSynthesisWatchdog("Test", budgetMs = 5_000L, onStuck = { stuckCalls.incrementAndGet() }, slot = slot) { 42 })
        assertEquals(0, stuckCalls.get())
    }

    @Test
    fun `a timed-out call still running at the cap is reported stuck by the next call`() {
        val neverReturns = CountDownLatch(1)
        val slot = NativeCallSlot()
        val stuckCalls = AtomicInteger()
        try {
            assertThrows(TimeoutException::class.java) {
                runBlocking { withNativeSynthesisWatchdog("Test", budgetMs = 100L, slot = slot) { neverReturns.await(); 0 } }
            }
            assertEquals(0, stuckCalls.get())
            assertThrows(TimeoutException::class.java) {
                runBlocking {
                    withNativeSynthesisWatchdog("Test", budgetMs = 5_000L, onStuck = { stuckCalls.incrementAndGet() }, capMs = 400L, slot = slot) { 0 }
                }
            }
            assertEquals(1, stuckCalls.get())
        } finally {
            neverReturns.countDown()
        }
    }
}
