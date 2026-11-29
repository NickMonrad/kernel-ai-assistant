package com.kernel.ai.core.voice

/**
 * Decides whether [ForegroundAppMonitor] queries the foreground on a tick (#2108, #2221). Queries run while the screen
 * is on. When the screen turns off, exactly one query runs, so a recorder that left the foreground around the
 * screen-off is seen then rather than on the next screen-on. Nothing else is queried until the screen is on again.
 */
class ScreenOffPollGate {
    private var offReadDone = false

    /** Called once per tick with the screen state. Returns true when this tick should query. */
    fun shouldPoll(interactive: Boolean): Boolean {
        if (interactive) {
            offReadDone = false
            return true
        }
        if (offReadDone) return false
        offReadDone = true
        return true
    }
}
