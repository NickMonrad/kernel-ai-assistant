package com.kernel.ai.core.skills.natives

import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/** A saved memory the forget intent can match: a core memory or an episodic one (#2581). */
data class ForgetMemoryCandidate(val id: String, val text: String, val isCore: Boolean)

/**
 * The memory a "forget that …" question is waiting on (#2581). Set by the forget_memory intent when it finds a match,
 * cleared when there is none or when the yes deletes it. The chat turn reads it to route a yes to confirm_forget_memory.
 */
@Singleton
class ForgetMemoryPending @Inject constructor() {
    private val awaiting = AtomicReference<ForgetMemoryCandidate?>(null)

    fun offer(candidate: ForgetMemoryCandidate?) = awaiting.set(candidate)

    fun isAwaitingConfirmation(): Boolean = awaiting.get() != null

    fun take(): ForgetMemoryCandidate? = awaiting.getAndSet(null)
}

/**
 * Text match of a forget phrase against saved memories (#2581). Words are compared after lower-casing, dropping
 * apostrophes, stop words and a plural "s". A memory matches when at least [MIN_SCORE] of the phrase's words appear in
 * it; the best score wins, and a core memory beats an episodic one on a tie. Nothing is deleted here: the caller asks first.
 */
object ForgetMemoryMatcher {
    const val MIN_SCORE = 0.5

    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val STOP_WORDS = setOf(
        "a", "about", "am", "an", "and", "are", "at", "be", "been", "by", "did", "do", "for", "from", "had", "has",
        "have", "he", "her", "his", "i", "im", "if", "in", "is", "it", "its", "just", "me", "my", "of", "on", "or",
        "our", "she", "so", "said", "that", "the", "their", "they", "this", "to", "us", "was", "we", "what", "with",
        "you", "your",
    )

    /** The meaningful words of [text], as lower-case stems with stop words removed. */
    fun tokens(text: String): List<String> =
        text.replace("'", "").replace("’", "").lowercase()
            .split(NON_WORD)
            .filter { it.isNotEmpty() && it !in STOP_WORDS }
            .map(::stem)

    private fun stem(word: String): String = if (word.length > 3 && word.endsWith("s")) word.dropLast(1) else word

    /** The candidate that best matches [query], or null when nothing reaches [MIN_SCORE]. */
    fun best(query: String, candidates: List<ForgetMemoryCandidate>): ForgetMemoryCandidate? {
        val queryWords = tokens(query).distinct()
        if (queryWords.isEmpty()) return null
        return candidates
            .map { it to queryWords.count { word -> word in tokens(it.text) }.toDouble() / queryWords.size }
            .filter { it.second >= MIN_SCORE }
            .sortedWith(compareByDescending<Pair<ForgetMemoryCandidate, Double>> { it.second }.thenByDescending { it.first.isCore })
            .firstOrNull()?.first
    }
}

/** Reply text for the forget intent. Says where to manage memories when there is no match. */
object ForgetMemoryReplies {
    const val NO_QUERY = "What should I forget? You can also delete saved memories on the Memory screen in Settings."
    const val NO_MATCH =
        "I couldn't find a saved memory about that. You can see and delete saved memories on the Memory screen in Settings."
    const val NOTHING_PENDING = "There's no memory waiting to be forgotten."

    fun question(candidate: ForgetMemoryCandidate): String =
        "I found this memory: \"${candidate.text.take(160)}\". Shall I forget it? Say yes to delete it."

    fun forgotten(candidate: ForgetMemoryCandidate): String =
        "Forgotten: \"${candidate.text.take(160)}\"."
}
