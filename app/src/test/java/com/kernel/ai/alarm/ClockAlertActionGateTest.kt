package com.kernel.ai.alarm

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Guards repeated notification or full-screen taps (+1 min, Snooze, Stop) on one alert.
 * A second tap for the same alert while its first action is in flight must be rejected,
 * so a double-tap on +1 min cannot schedule two timers.
 */
class ClockAlertActionGateTest {

    @Test
    fun `second begin for the same alert is rejected while the first is in flight`() {
        val gate = ClockAlertActionGate()
        assertTrue(gate.tryBegin("alert-1"))
        assertFalse(gate.tryBegin("alert-1"))
    }

    @Test
    fun `alert is accepted again after its action finishes`() {
        val gate = ClockAlertActionGate()
        assertTrue(gate.tryBegin("alert-1"))
        gate.finish("alert-1")
        assertTrue(gate.tryBegin("alert-1"))
    }

    @Test
    fun `different alerts do not block each other`() {
        val gate = ClockAlertActionGate()
        assertTrue(gate.tryBegin("alert-1"))
        assertTrue(gate.tryBegin("alert-2"))
    }

    @Test
    fun `finishing an alert that is not in flight is a no-op`() {
        val gate = ClockAlertActionGate()
        gate.finish("alert-1")
        assertTrue(gate.tryBegin("alert-1"))
    }
}
