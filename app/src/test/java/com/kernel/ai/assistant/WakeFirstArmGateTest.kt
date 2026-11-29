package com.kernel.ai.assistant

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** #2108: after a service start with Usage Access granted, the first wake arm waits for the recorder watcher's first report. */
class WakeFirstArmGateTest {

    private var arms = 0
    private val gate = WakeFirstArmGate { arms += 1 }

    @Test
    fun `nothing arms before the recorder watcher reports`() {
        gate.expectReport()
        assertEquals(0, arms)
    }

    @Test
    fun `the first report arms once, and later reports do not`() {
        gate.expectReport()
        gate.onReport()
        gate.onReport()
        assertEquals(1, arms)
    }

    @Test
    fun `a report that was not expected does not arm`() {
        gate.onReport()
        assertEquals(0, arms)
    }

    @Test
    fun `the timeout arms when the watcher never reports, and a late report does not arm again`() {
        gate.expectReport()
        gate.onTimeout()
        gate.onReport()
        assertEquals(1, arms)
    }

    @Test
    fun `a timeout after the first report does not arm again`() {
        gate.expectReport()
        gate.onReport()
        gate.onTimeout()
        assertEquals(1, arms)
    }
}
