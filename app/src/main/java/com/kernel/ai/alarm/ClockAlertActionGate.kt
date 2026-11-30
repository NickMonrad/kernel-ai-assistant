package com.kernel.ai.alarm

/**
 * Tracks which alerts have an action (+1 min, Snooze, Stop) in flight.
 *
 * [tryBegin] returns false while an action for the same alert id is still running, so repeat taps
 * are ignored until [finish] runs. Without this, a double-tap on +1 min scheduled two timers.
 */
internal class ClockAlertActionGate {
    private val inFlight = mutableSetOf<String>()

    @Synchronized
    fun tryBegin(alertId: String): Boolean = inFlight.add(alertId)

    @Synchronized
    fun finish(alertId: String) {
        inFlight.remove(alertId)
    }
}
