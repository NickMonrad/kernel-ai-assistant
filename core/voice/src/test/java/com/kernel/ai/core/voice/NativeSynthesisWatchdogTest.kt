package com.kernel.ai.core.voice

import com.kernel.ai.core.inference.NATIVE_SYNTHESIS_MAX_BUDGET_MS
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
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
    fun `budget never drops below the 2307 floor for any length below the cap`() {
        for (textLength in 0..2_000) {
            val floor = minOf(30_000L + 200L * textLength, NATIVE_SYNTHESIS_MAX_BUDGET_MS)
            assertTrue(nativeSynthesisBudgetMs(textLength) >= floor, "chars=$textLength budget=${nativeSynthesisBudgetMs(textLength)} floor=$floor")
        }
    }

    @Test
    fun `budget covers the 144 character chunk that stopped responding at 58_8 seconds`() {
        assertTrue(nativeSynthesisBudgetMs(144) > 58_800L, "budget=${nativeSynthesisBudgetMs(144)}")
    }

    @Test
    fun `a slower playback speed gets a longer budget for the same text`() {
        assertTrue(nativeSynthesisBudgetMs(144, 0.5f) > nativeSynthesisBudgetMs(144, 1f))
        assertTrue(nativeSynthesisBudgetMs(144, 1.5f) <= nativeSynthesisBudgetMs(144, 1f))
    }

    @Test
    fun `budget keeps the floor for short text and the absolute cap for long text`() {
        assertEquals(32_000L, nativeSynthesisBudgetMs(10))
        assertEquals(180_000L, nativeSynthesisBudgetMs(100_000))
    }

    @Test
    fun `a call that outlives its budget is not stuck before twice the budget`() {
        val release = CountDownLatch(1)
        val slot = NativeCallSlot()
        val stuckCalls = AtomicInteger()
        // A fake clock for the stuck deadline: a loaded runner cannot push the check past it (#2490).
        val nowNs = AtomicLong(0L)
        try {
            assertThrows(TimeoutException::class.java) {
                runBlocking {
                    withNativeSynthesisWatchdog("Test", budgetMs = 300L, capMs = 300L, slot = slot, nanoTime = nowNs::get) {
                        release.await()
                        0
                    }
                }
            }
            // 450 ms from the call's start: past its cap of 300 ms, short of its stuck deadline of 600 ms.
            nowNs.set(TimeUnit.MILLISECONDS.toNanos(450L))
            runCatching {
                runBlocking {
                    withNativeSynthesisWatchdog(
                        "Test",
                        budgetMs = 5_000L,
                        onStuck = { stuckCalls.incrementAndGet() },
                        capMs = 300L,
                        slot = slot,
                        nanoTime = nowNs::get,
                    ) { 0 }
                }
            }
            assertEquals(0, stuckCalls.get())
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `a timed-out call ends its reply, and the next call on the instance runs once the first returns`() {
        val slot = NativeCallSlot()
        val stuckCalls = AtomicInteger()
        // The first call runs until the test releases it, on a fake clock that stays inside its stuck deadline, so a
        // loaded runner cannot let it return or turn stuck before the busy check (#2490).
        val release = CountDownLatch(1)
        val nowNs = AtomicLong(0L)
        assertThrows(TimeoutException::class.java) {
            runBlocking {
                withNativeSynthesisWatchdog(
                    "Test",
                    budgetMs = 100L,
                    onStuck = { stuckCalls.incrementAndGet() },
                    slot = slot,
                    nanoTime = nowNs::get,
                ) {
                    release.await()
                    0
                }
            }
        }
        // The first call is still running and inside its stuck deadline: the next call is refused, not run beside it.
        assertThrows(NativeCallBusyException::class.java) {
            runBlocking {
                withNativeSynthesisWatchdog("Test", budgetMs = 5_000L, onStuck = { stuckCalls.incrementAndGet() }, slot = slot, nanoTime = nowNs::get) { 42 }
            }
        }
        // Once the first call returns, the next call runs. The slot clears on the native thread just after it returns.
        release.countDown()
        val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L)
        while (slot.current() != null && System.nanoTime() < deadlineNs) Thread.sleep(10L)
        assertEquals(
            42,
            runBlocking {
                withNativeSynthesisWatchdog("Test", budgetMs = 5_000L, onStuck = { stuckCalls.incrementAndGet() }, slot = slot, nanoTime = nowNs::get) { 42 }
            },
        )
        assertEquals(0, stuckCalls.get())
    }

    @Test
    fun `a timed-out call still running past its stuck deadline is reported stuck by the next call`() {
        val neverReturns = CountDownLatch(1)
        val slot = NativeCallSlot()
        val stuckCalls = AtomicInteger()
        val nowNs = AtomicLong(0L)
        try {
            assertThrows(TimeoutException::class.java) {
                runBlocking {
                    withNativeSynthesisWatchdog("Test", budgetMs = 100L, capMs = 100L, slot = slot, nanoTime = nowNs::get) {
                        neverReturns.await()
                        0
                    }
                }
            }
            // Stuck deadline = max(cap, 2 × budget) = 200 ms from the call's start.
            nowNs.set(TimeUnit.MILLISECONDS.toNanos(300L))
            assertThrows(TimeoutException::class.java) {
                runBlocking {
                    withNativeSynthesisWatchdog(
                        "Test",
                        budgetMs = 5_000L,
                        onStuck = { stuckCalls.incrementAndGet() },
                        slot = slot,
                        nanoTime = nowNs::get,
                    ) { 0 }
                }
            }
            assertEquals(1, stuckCalls.get())
        } finally {
            neverReturns.countDown()
        }
    }

    @Test
    fun `a call that returns after its budget is handed to onLateResult`() {
        val release = CountDownLatch(1)
        val late = java.util.concurrent.LinkedBlockingQueue<Result<Int>>()
        assertThrows(TimeoutException::class.java) {
            runBlocking {
                withNativeSynthesisWatchdog<Int>("Test", budgetMs = 100L, onLateResult = { late.add(it) }) {
                    release.await()
                    7
                }
            }
        }
        release.countDown()
        assertEquals(7, late.poll(5, TimeUnit.SECONDS)?.getOrNull())
    }
}
