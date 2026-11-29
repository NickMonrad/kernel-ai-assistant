package com.kernel.ai.assistant

/**
 * The first wake arm after a service start, when Usage Access is granted (#2108). The recorder watcher's first
 * report says what is in front, so the arm waits for it. [onTimeout] arms too, so a foreground query that never
 * answers cannot keep wake listening off. Calls run under the service's mic lock.
 */
internal class WakeFirstArmGate(private val arm: () -> Unit) {
    private var pending = false

    fun expectReport() {
        pending = true
    }

    fun onReport() = fire()

    fun onTimeout() = fire()

    private fun fire() {
        if (!pending) return
        pending = false
        arm()
    }
}
