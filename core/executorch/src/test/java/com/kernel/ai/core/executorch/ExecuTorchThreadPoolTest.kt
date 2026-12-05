package com.kernel.ai.core.executorch

import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ExecuTorchThreadPoolTest {
    /** Starts a load that never returns until [release] is counted down. */
    private fun startStuckLoad(clock: () -> Long, lockWaitMs: Long): Pair<Thread, CountDownLatch> {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Stands in for a Kokoro initialize whose native call never returns.
        val stuck = Thread {
            ExecuTorchThreadPool.load(4, lockWaitMs, clock) {
                entered.countDown()
                release.await()
            }
            ExecuTorchThreadPool.released()
        }.apply { isDaemon = true }
        stuck.start()
        assertTrue(entered.await(5, TimeUnit.SECONDS), "the stuck load did not start")
        return stuck to release
    }

    @Test
    fun `a load queued behind a stuck native load fails with a busy error within its wait and leaves the lock usable (#2327)`() {
        val (stuck, release) = startStuckLoad(System::nanoTime, lockWaitMs = 100L)
        try {
            val startedNs = System.nanoTime()
            assertThrows(ExecuTorchLoadBusyException::class.java) {
                ExecuTorchThreadPool.load(4, 100L, System::nanoTime) { error("the stuck load must not be bypassed") }
            }
            val waitedMs = (System.nanoTime() - startedNs) / 1_000_000L
            assertTrue(waitedMs < 5_000L, "the load waited $waitedMs ms behind a stuck native load")
        } finally {
            release.countDown()
            stuck.join(5_000L)
        }

        // The stuck load returned and released the lock: a later load proceeds.
        val result = ExecuTorchThreadPool.load(4, 1_000L, System::nanoTime) { 42 }
        ExecuTorchThreadPool.released()
        assertEquals(42, result)
    }

    @Test
    fun `the wait runs from the holder's start, so a load behind a holder already past its wait fails at once (#2327)`() {
        val clockNs = AtomicLong(0L)
        val clock = { clockNs.get() }
        val (stuck, release) = startStuckLoad(clock, lockWaitMs = 20_000L)
        try {
            // The holder started at t=0 and has been stuck for 120 s. A fresh 60 s wait would block for 60 s
            // real time, so the preemptive timeout catches a deadline counted from the waiter's arrival.
            clockNs.set(TimeUnit.SECONDS.toNanos(120))
            assertTimeoutPreemptively(Duration.ofSeconds(2)) {
                assertThrows(ExecuTorchLoadBusyException::class.java) {
                    ExecuTorchThreadPool.load(4, 60_000L, clock) { error("the stuck load must not be bypassed") }
                }
            }
        } finally {
            release.countDown()
            stuck.join(5_000L)
        }
    }

    @Test
    fun `an interrupted load wait rethrows the InterruptedException and restores the interrupt flag (#2327)`() {
        val (stuck, release) = startStuckLoad(System::nanoTime, lockWaitMs = 60_000L)
        val interrupted = CountDownLatch(1)
        val flagRestored = AtomicBoolean(false)
        val waiter = Thread {
            try {
                ExecuTorchThreadPool.load(4, 60_000L, System::nanoTime) { error("the stuck load must not be bypassed") }
            } catch (_: InterruptedException) {
                flagRestored.set(Thread.currentThread().isInterrupted)
                interrupted.countDown()
            }
        }
        try {
            waiter.start()
            waiter.interrupt()
            assertTrue(interrupted.await(5, TimeUnit.SECONDS), "the waiter did not see its interrupt")
            assertTrue(flagRestored.get(), "the interrupt flag was not restored")
        } finally {
            release.countDown()
            stuck.join(5_000L)
            waiter.join(5_000L)
        }
    }
}
