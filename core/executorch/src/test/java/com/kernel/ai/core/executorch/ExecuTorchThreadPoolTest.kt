package com.kernel.ai.core.executorch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ExecuTorchThreadPoolTest {
    @Test
    fun `a load queued behind a stuck native load fails within its wait and leaves the lock usable (#2327)`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Stands in for a Kokoro initialize whose native call never returns.
        val stuck = Thread {
            ExecuTorchThreadPool.load(4) {
                entered.countDown()
                release.await()
            }
            ExecuTorchThreadPool.released()
        }.apply { isDaemon = true }
        stuck.start()
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS), "the stuck load did not start")

            val startedNs = System.nanoTime()
            val error = assertThrows(IllegalStateException::class.java) {
                ExecuTorchThreadPool.load(4, lockWaitMs = 100L) { error("the stuck load must not be bypassed") }
            }
            val waitedMs = (System.nanoTime() - startedNs) / 1_000_000L

            assertTrue(error.message!!.contains("waited 100 ms"), "unexpected message: ${error.message}")
            assertTrue(waitedMs < 5_000L, "the load waited $waitedMs ms behind a stuck native load")
        } finally {
            release.countDown()
            stuck.join(5_000L)
        }

        // The lock was released by the stuck load's return: a later load proceeds.
        val result = ExecuTorchThreadPool.load(4, lockWaitMs = 1_000L) { 42 }
        ExecuTorchThreadPool.released()
        assertEquals(42, result)
    }
}
