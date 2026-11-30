package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** #2221: the recorder watcher reads the foreground once when the screen turns off, then waits for the screen. */
class ScreenOffPollGateTest {

    @Test
    fun `the screen on polls on every tick`() {
        val gate = ScreenOffPollGate()
        assertEquals(listOf(true, true, true), List(3) { gate.shouldPoll(interactive = true) })
    }

    @Test
    fun `the screen turning off gets exactly one foreground read, then none until it is on`() {
        val gate = ScreenOffPollGate()
        gate.shouldPoll(interactive = true)
        val offTicks = List(4) { gate.shouldPoll(interactive = false) }
        assertEquals(listOf(true, false, false, false), offTicks)
    }

    @Test
    fun `each screen-off period gets its own read`() {
        val gate = ScreenOffPollGate()
        gate.shouldPoll(interactive = false)
        gate.shouldPoll(interactive = true)
        assertEquals(listOf(true, false), List(2) { gate.shouldPoll(interactive = false) })
    }
}
