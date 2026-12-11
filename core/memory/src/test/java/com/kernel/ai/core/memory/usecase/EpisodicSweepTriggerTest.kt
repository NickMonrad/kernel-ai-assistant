package com.kernel.ai.core.memory.usecase

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EpisodicSweepTriggerTest {

    @Test
    fun `sweep runs only after twenty seconds of idle, and going busy re-arms the wait`() = runTest {
        val idle = MutableStateFlow(false)
        var sweeps = 0
        launchIdleSweep(backgroundScope, idle, idleMs = 20_000) { sweeps++ }

        idle.value = true
        advanceTimeBy(19_000)
        runCurrent()
        assertEquals(0, sweeps)

        // Busy again before the wait ends: the timer restarts from the next idle period.
        idle.value = false
        advanceTimeBy(5_000)
        idle.value = true
        advanceTimeBy(19_000)
        runCurrent()
        assertEquals(0, sweeps)

        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(1, sweeps)

        // No new idle period, so no further run.
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(1, sweeps)
    }
}
