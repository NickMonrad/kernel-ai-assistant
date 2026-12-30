package com.kernel.ai.core.skills.slot

import java.util.concurrent.ConcurrentHashMap

/**
 * The user messages that answered a slot question ("What should the text say?" → "I'm running late"). Such a message is no
 * statement, so "save that" does not save it (#3103). Kept while the process lives.
 */
object SlotAnswers {
    private val ids: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun note(messageId: String) {
        ids += messageId
    }

    operator fun contains(messageId: String): Boolean = messageId in ids
}
