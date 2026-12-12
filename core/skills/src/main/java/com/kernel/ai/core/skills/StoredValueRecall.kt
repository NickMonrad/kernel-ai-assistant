package com.kernel.ai.core.skills

/**
 * #968: answers a question for one saved value before the model runs, so the stored text reaches the user exactly
 * as saved. The model restated digits from injected memory and corrupted them (1475 became "475").
 *
 * A question qualifies when all of these hold:
 * - it is lookup-shaped ("what", "what's", "which", "when", "tell me");
 * - it does not mention "you", "your" or "yourself" (those are questions about the assistant);
 * - it names a number, or it is about the user ("my", "I", or the user's own name) and has a content word;
 * - exactly ONE core memory contains every content word and every number in it, and, where the question says
 *   "my X", that memory does not give X to someone else ("Mum's name", "Nick's wife's PIN").
 *
 * Zero matches, or several, return null so the turn goes to the model as before. No regex: plain character checks,
 * so nothing here is ICU-sensitive.
 */
object StoredValueRecall {

    private val LOOKUP_OPENERS = listOf("what ", "what's ", "whats ", "which ", "when ", "tell me ")

    /** Questions about the assistant, not the user's saved facts. */
    private val SECOND_PERSON = setOf("you", "your", "yours", "yourself")

    /** Words that carry no topic. Removing one from a question never changes which memory it is about. */
    private val FILLER = setOf(
        "what", "whats", "which", "when", "tell", "me", "is", "are", "was", "were", "be", "the", "a", "an",
        "my", "i", "it", "its", "that", "this", "for", "of", "in", "on", "at", "to", "and", "or",
        "her", "his", "their", "our", "do", "does", "did", "s", "please", "again", "now", "exactly", "just",
    )

    /**
     * The saved text of the one core memory that answers [question], or null.
     * [question] is the user's own text, after any greeting or app-name lead is removed. [userName] is the user's
     * profile name, or null when unknown; a possessive for an unknown name counts as someone else's.
     */
    fun answer(question: String, coreMemories: List<String>, userName: String? = null): String? {
        val lookup = normalizeApostrophes(question).trim().lowercase()
        if (LOOKUP_OPENERS.none { lookup.startsWith(it) }) return null
        val questionWords = wordsOf(lookup)
        if (questionWords.any { it in SECOND_PERSON }) return null
        val me = userName?.let { wordsOf(it).firstOrNull() }
        val wanted = questionWords.filter { it !in FILLER }.toSet()
        if (wanted.isEmpty()) return null
        val hasNumber = questionWords.any { word -> word.any { it.isDigit() } }
        val isAboutUser = questionWords.any { it == "my" || it == "i" || (me != null && it == me) }
        if (!hasNumber && !isAboutUser) return null
        val owned = ownedWords(questionWords)
        val matches = coreMemories.filter { memory ->
            val stored = wordsOf(memory)  // wordsOf splits on any apostrophe, curly or straight
            val storedSet = stored.toSet()
            wanted.all { it in storedSet } && owned.none { ownedByAnother(stored, it, me) }
        }
        return matches.singleOrNull()
    }

    /** The word after each "my" in the question, the X in "my X". */
    private fun ownedWords(questionWords: List<String>): List<String> =
        questionWords.indices.filter { questionWords[it] == "my" && it + 1 < questionWords.size }
            .map { questionWords[it + 1] }
            .filter { it !in FILLER }

    /**
     * True when the memory gives [owned] to someone other than the user: "<name>'s <owned>" where the name is not
     * "my" and not the user's name. Memories are saved in the third person ("Nick's wife's PIN is 4821"), so this is
     * how an "X" in "my X" is told apart from another person's X.
     */
    private fun ownedByAnother(stored: List<String>, owned: String, me: String?): Boolean {
        for (i in stored.indices) {
            if (stored[i] != owned || i < 2 || stored[i - 1] != "s") continue
            val possessor = stored[i - 2]
            if (possessor != "my" && possessor != me) return true
        }
        return false
    }

    /** Curly apostrophes become straight ones, so "what’s" reads as "what's". */
    internal fun normalizeApostrophes(text: String): String =
        text.map { if (it == '’' || it == '‘') '\'' else it }.joinToString("")

    /** Lower-cased letter-or-digit words, each stemmed, so "lockers" and "locker" match. */
    internal fun wordsOf(text: String): List<String> =
        text.lowercase().map { if (it.isLetterOrDigit()) it else ' ' }
            .joinToString("").split(' ').filter { it.isNotEmpty() }
            .map(::stem)

    /**
     * A conservative plural stem: "lockers" -> "locker", "codes" -> "code". Words of four letters or fewer ("news",
     * "bus", "dogs") stay as they are, and so do words ending in "ss", "is" or "us" ("boss", "this", "bonus").
     */
    internal fun stem(word: String): String =
        if (word.length > 4 && word.endsWith("s") && !word.endsWith("ss") && !word.endsWith("is") && !word.endsWith("us")) {
            word.dropLast(1)
        } else {
            word
        }
}
