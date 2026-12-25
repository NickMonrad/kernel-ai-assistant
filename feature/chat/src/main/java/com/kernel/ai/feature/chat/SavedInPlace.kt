package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent

/**
 * #2990: what a quick action saved before it handed the same words to chat. The chat routes them again, so it takes the replies from
 * here and does not save twice. When this is lost with the process, the chat saves again: a note is never lost.
 */
internal object SavedInPlace {
    private var saved: Pair<String, Map<MatchedIntent, String>>? = null

    @Synchronized
    fun put(query: String, replies: Map<MatchedIntent, String>) {
        saved = query.trim() to replies
    }

    /** The replies for [query], once. */
    @Synchronized
    fun take(query: String): Map<MatchedIntent, String> {
        val replies = saved?.takeIf { it.first == query.trim() }?.second.orEmpty()
        saved = null
        return replies
    }
}
