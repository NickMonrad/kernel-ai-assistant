package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent

/**
 * #2990: what a quick action saved before it handed the same words to chat. The chat routes them again, so it takes the replies from
 * here and does not save twice. When an entry is lost with the process, the chat saves again: a note is never lost.
 */
internal object SavedInPlace {
    /** Longer than the wait for a screen and the start of the chat turn. */
    const val KEPT_MS = 60_000L
    const val MAX_ENTRIES = 8

    private class Entry(val replies: Map<MatchedIntent, String>, val expiresAt: Long)

    private val saved = LinkedHashMap<String, Entry>()

    @Synchronized
    fun put(query: String, replies: Map<MatchedIntent, String>, now: Long = nowMs()) {
        dropExpired(now)
        // Removed first, so that the entry counts as the newest.
        saved.remove(query.trim())
        if (replies.isEmpty()) return
        if (saved.size >= MAX_ENTRIES) saved.remove(saved.keys.first())
        saved[query.trim()] = Entry(replies, now + KEPT_MS)
    }

    /** The replies for [query], once. Entries of other words stay. */
    @Synchronized
    fun take(query: String, now: Long = nowMs()): Map<MatchedIntent, String> {
        dropExpired(now)
        return saved.remove(query.trim())?.replies.orEmpty()
    }

    private fun dropExpired(now: Long) {
        saved.values.removeAll { it.expiresAt <= now }
    }

    private fun nowMs() = System.nanoTime() / 1_000_000
}
