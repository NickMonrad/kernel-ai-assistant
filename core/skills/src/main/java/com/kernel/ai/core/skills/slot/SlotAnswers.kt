package com.kernel.ai.core.skills.slot

import java.util.concurrent.ConcurrentHashMap

/**
 * The user messages that answered a slot question ("What should the text say?" → "I'm running late"). Such a message is no
 * statement, so "save that" does not save it (#3103). Kept while the process lives. [knows] is false for older messages.
 */
object SlotAnswers {
    private val since = System.currentTimeMillis()
    private val ids: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun note(messageId: String) {
        ids += messageId
    }

    operator fun contains(messageId: String): Boolean = messageId in ids

    /** True when a message of [timestamp] was sent in this process, so that a missing note means that it answered no slot. */
    fun knows(timestamp: Long): Boolean = timestamp >= since
}
