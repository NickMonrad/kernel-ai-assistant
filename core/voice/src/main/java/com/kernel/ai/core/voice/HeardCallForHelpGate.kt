package com.kernel.ai.core.voice

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tells whether the words of a failed capture are a call for help ("call 111"), so that the capture is not handed to the offline
 * recogniser and the words are not lost (#2877). The error then goes to whoever started the capture, who opens the dialler.
 *
 * The router decides what a call for help is, and this module cannot call it. Each screen, and the wake word service, registers a
 * check that answers only for the capture it started. Without a check nothing is a call for help, and the hand-off goes on.
 */
@Singleton
class HeardCallForHelpGate @Inject constructor() {

    private val checks = ConcurrentHashMap<Any, (String, Long) -> Boolean>()

    /** Registers [isCallForHelp] for [owner]. It gets the words and the id of the capture they were heard in. */
    fun register(owner: Any, isCallForHelp: (heard: String, captureSessionId: Long) -> Boolean) {
        checks[owner] = isCallForHelp
    }

    fun unregister(owner: Any) {
        checks.remove(owner)
    }

    fun isCallForHelp(heard: String, captureSessionId: Long): Boolean = checks.values.any { it(heard, captureSessionId) }
}
