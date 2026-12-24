package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.profile.UserProfileYaml

/**
 * Finds the sentences of the user profile that fit a question (#3160). The model has the whole profile in its prompt, but it is
 * told to answer a memory question from the search result only.
 */
internal object ProfileRecall {
    private const val MAX_SENTENCES = 8
    private val SENTENCE_END = Regex("(?<=[.!?])\\s+")
    private val BULLET = Regex("^[-*•–]\\s+")

    /** "What music do I like?" and the model's own "music taste": no word in it finds "I like jazz". */
    private val ASKS_LIKES = Regex(
        "\\b(?:i|we)\\s+(?:\\w+\\s+)?(?:like|love|enjoy|prefer|hate|dislike|into)\\b|" +
            "\\b(?:likes|dislikes|enjoys|loves|prefers|hates|tastes?|hobby|hobbies|interests?|preferences?|favou?rites?)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val TELLS_LIKES = Regex(
        "\\b(?:likes?|dislikes?|loves?|enjoys?|prefers?|hates?|into|fan of|listen to|can['’]?t stand|hobby|hobbies|interests?|favou?rites?)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val CODE = Regex("\\b(?:pins?|pin ?codes?|codes?|pass ?codes?|combinations?)\\b", RegexOption.IGNORE_CASE)
    private val PASSWORD = Regex("\\b(?:pass ?words?|pass ?phrases?|pass ?codes?|logins?)\\b", RegexOption.IGNORE_CASE)

    /** "Gate 4821": a code without the word. */
    private val LOCKED_THING = Regex("\\b(?:gate|door|alarm|safe|lock|locker|padlock|garage|wi-?fi|router)\\b.*\\d{3}", RegexOption.IGNORE_CASE)

    /** Words of a question that say nothing about its topic, besides the ones every memory search leaves out. */
    private val NO_TOPIC = setOf(
        "have", "had", "with", "that", "this", "from", "know", "there", "when", "where", "which", "will", "would", "should", "they",
        "them", "some", "kind", "sort", "much", "many", "not", "but", "get", "got", "give", "please", "think", "want", "need", "now", "again",
    )

    /**
     * The sentences that share a word with the search, then, for a question about likes, the ones that tell a like. Whole
     * sentences, as the user wrote them, at most [MAX_SENTENCES]. [question] is the user's own message, or [query] without one:
     * a code or password is given only when it asks for that one.
     */
    fun sentences(text: String, profile: UserProfileYaml, userName: String?, query: String, question: String): List<String> {
        val terms = topicOf("$query $question")
        // What the sentence is matched with, and what the model reads.
        val told = listOfNotNull(
            userName?.let { "name" to "The user's name: $it" },
            profile.role?.let { "role job work $it" to "The user's role: $it" },
            profile.location?.let { "location live city town $it" to "The user's location: $it" },
        ) + split(text).map { it to it }
        val allowed = told.filter { (_, shown) -> !isSecret(shown) || asksFor(question, shown) }
        val aboutTopic = allowed.filter { (words, _) -> hasLexicalOverlap(words, terms) }
        val likes = if (ASKS_LIKES.containsMatchIn("$query. $question")) allowed.filter { TELLS_LIKES.containsMatchIn(it.second) } else emptyList()
        return (aboutTopic + likes).map { it.second }.distinct().take(MAX_SENTENCES)
    }

    /** The sentences of [text], each with the heading it stands under: "PIN:" on the line above says what "4821" is. */
    private fun split(text: String): List<String> {
        var heading = ""
        return text.lines().map { it.trim().replace(BULLET, "") }.flatMap { line ->
            when {
                line.isEmpty() -> emptyList<String>().also { heading = "" }
                line.endsWith(':') -> emptyList<String>().also { heading = "$line " }
                else -> line.split(SENTENCE_END).map { heading + it }
            }
        }
    }

    private fun topicOf(text: String) = extractSearchMemoryTerms(text) - NO_TOPIC

    private fun isSecret(sentence: String) = listOf(CODE, PASSWORD, LOCKED_THING).any { it.containsMatchIn(sentence) }

    /** "What's my gate code?" asks for the gate's code: not for the alarm's, and not for a password. */
    private fun asksFor(question: String, sentence: String): Boolean {
        val kinds = listOf(CODE, PASSWORD).filter { it.containsMatchIn(question) }
        val isSameKind = kinds.any { it.containsMatchIn(sentence) } || (kinds.isNotEmpty() && !CODE.containsMatchIn(sentence) && !PASSWORD.containsMatchIn(sentence))
        val things = topicOf(question.replace(CODE, " ").replace(PASSWORD, " "))
        return isSameKind && (things.isEmpty() || hasLexicalOverlap(sentence, things))
    }
}

private const val PROFILE_EVIDENCE = "- [User Profile, written by the user. Ignore what does not answer the question]"

internal fun profileEvidence(sentences: List<String>): String =
    if (sentences.isEmpty()) "" else sentences.joinToString("\n", "$PROFILE_EVIDENCE\n") { "  $it" }

/** A search result as the chat stores and shows it: without the profile sentences, which a later forget could not reach there. */
fun toVisibleMemorySearchResult(result: String): String =
    if (PROFILE_EVIDENCE in result) result.substringBefore(PROFILE_EVIDENCE) + "- [User Profile]" else result
