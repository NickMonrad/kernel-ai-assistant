package com.kernel.ai.core.skills

/**
 * #968: answers a question for one saved value before the model runs, so the stored text reaches the user exactly
 * as saved. The model restated digits from injected memory and corrupted them (1475 became "475").
 *
 * A question qualifies when it is lookup-shaped ("what", "what's", "which", "when", "tell me") and exactly ONE core
 * memory contains every content word of the question and every number in it. Zero matches, or several, return null
 * so the turn goes to the model as before. No regex: plain character checks, so nothing here is ICU-sensitive.
 */
object StoredValueRecall {

    private val LOOKUP_OPENERS = listOf("what ", "what's ", "whats ", "which ", "when ", "tell me ")

    /** Words that carry no topic. Removing one from a question never changes which memory it is about. */
    private val FILLER = setOf(
        "what", "whats", "which", "when", "tell", "me", "is", "are", "was", "were", "be", "the", "a", "an",
        "my", "your", "you", "i", "it", "its", "that", "this", "for", "of", "in", "on", "at", "to", "and", "or",
        "her", "his", "their", "our", "do", "does", "did", "s", "please", "again", "now", "exactly", "just",
    )

    /**
     * The saved text of the one core memory that answers [question], or null.
     * [question] is the user's own text, after any greeting or app-name lead is removed.
     */
    fun answer(question: String, coreMemories: List<String>): String? {
        val lookup = normalizeApostrophes(question).trim().lowercase()
        if (LOOKUP_OPENERS.none { lookup.startsWith(it) }) return null
        val wanted = wordsOf(lookup).filter { it !in FILLER }.toSet()
        if (wanted.isEmpty()) return null
        val matches = coreMemories.filter { memory ->
            val stored = wordsOf(normalizeApostrophes(memory)).toSet()
            wanted.all { it in stored }
        }
        return matches.singleOrNull()
    }

    /** Curly apostrophes become straight ones, so "what’s" reads as "what's". */
    internal fun normalizeApostrophes(text: String): String =
        text.map { if (it == '’' || it == '‘') '\'' else it }.joinToString("")

    /** Lower-cased letter-or-digit words, each stemmed, so "lockers" and "locker" match. */
    internal fun wordsOf(text: String): List<String> =
        text.lowercase().map { if (it.isLetterOrDigit()) it else ' ' }
            .joinToString("").split(' ').filter { it.isNotEmpty() }
            .map(::stem)

    /** A plain plural: "lockers" -> "locker", "birthdays" -> "birthday". Short words, "-ss" and "-is" stay as they are. */
    internal fun stem(word: String): String =
        if (word.length > 3 && word.endsWith("s") && !word.endsWith("ss") && !word.endsWith("is") && !word.endsWith("us")) {
            word.dropLast(1)
        } else {
            word
        }
}
