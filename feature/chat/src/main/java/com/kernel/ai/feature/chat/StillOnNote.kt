package com.kernel.ai.feature.chat

/**
 * #3421: "I haven't cancelled your 6:00 am alarm, so it's still on.", for a quick action that hands the words that ended the question to chat.
 * The chat says it before its reply. Only the newest is kept, for the same words and not for long.
 */
internal object StillOnNote {
    private const val KEPT_NANOS = 60_000_000_000L
    private var kept: Triple<String, String, Long>? = null

    @Synchronized
    fun put(query: String, note: String) {
        kept = Triple(query.trim(), note, System.nanoTime())
    }

    /** The note for [query], once. */
    @Synchronized
    fun take(query: String): String? {
        val (words, note, at) = kept ?: return null
        if (words != query.trim()) return null
        kept = null
        return note.takeIf { System.nanoTime() - at < KEPT_NANOS }
    }
}
