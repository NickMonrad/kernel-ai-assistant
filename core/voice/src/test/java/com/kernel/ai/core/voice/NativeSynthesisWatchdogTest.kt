package com.kernel.ai.core.voice

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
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
                runBlocking { withNativeSynthesisWatchdog(budgetMs = 200L) { neverReturns.await(); 0 } }
            }
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNs)
            assertTrue(elapsedMs < 10_000L, "timed out after ${elapsedMs}ms")
        } finally {
            neverReturns.countDown()
        }
    }

    @Test
    fun `native synthesis that returns in time yields its audio`() = runBlocking {
        assertEquals(42, withNativeSynthesisWatchdog(budgetMs = 5_000L) { 42 })
    }

    @Test
    fun `native synthesis that throws rethrows its error`() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking { withNativeSynthesisWatchdog(budgetMs = 5_000L) { error("engine failed") } }
        }
    }
}
