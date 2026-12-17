package com.kernel.ai.core.voice

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Decides whether the te reo greeting matcher ([TeReoSoundMatcher], #2285) may run on a final transcript.
 *
 * It stays off while any screen has a slot question or a did-you-mean question pending. Then a reply
 * such as a contact name ("Tina Correa") is never rewritten into a greeting. Each ViewModel registers a
 * check that reads its live question state. The check runs when a transcript arrives, so nothing has to
 * be tracked at every point where a question opens or closes.
 */
@Singleton
class GreetingMatchGate @Inject constructor() {

    private val questionChecks = ConcurrentHashMap<Any, () -> Boolean>()

    /** Registers [questionPending] for [owner]; it is read each time a final transcript is corrected. */
    fun register(owner: Any, questionPending: () -> Boolean) {
        questionChecks[owner] = questionPending
    }

    fun unregister(owner: Any) {
        questionChecks.remove(owner)
    }

    /** True when no registered screen has a question pending. */
    fun allowsGreetingMatch(): Boolean = questionChecks.values.none { it() }
}
