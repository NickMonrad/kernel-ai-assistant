package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.profile.ProfileText
import com.kernel.ai.core.memory.profile.UserProfileYaml

/**
 * Finds the sentences of the user profile that fit a question (#3160). The model has the whole profile in its prompt, but it is
 * told to answer a memory question from the search result only. A sentence with a code, PIN, password or card number is never given.
 */
internal object ProfileRecall {
    private const val MAX_SENTENCES = 8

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

    /** "WiFi: Kowhai77" and "Gate 4821": a code that [SecretText] does not see, because nothing calls it one. */
    private val LOCKED_THING = Regex(
        "\\b(?:wi-?fi|router)\\s*[:=]|\\b(?:gate|door|alarm|safe|lock|locker|padlock|garage|wi-?fi|router)\\b(?:\\s+is\\b)?\\W*\\d(?:\\W?\\d){2}",
        RegexOption.IGNORE_CASE,
    )

    /** Stricter than [SecretText], which knows a list of things: "the caravan code is 4821". A sentence too many left out does no harm. */
    private val CODE_WORD = Regex("\\b(?:codes?|pins?|pincodes?|passcodes?|passwords?|passphrases?|combinations?|combos?|logins?)\\b", RegexOption.IGNORE_CASE)
    private val NUMBER = Regex(
        "\\d|\\b(?:zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|double|triple|" +
            "(?:thir|four|fif|six|seven|eigh|nine)teen|(?:twen|thir|for|fif|six|seven|eigh|nine)ty)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val PASSWORD_VALUE = Regex("\\b(?:passcode|password|passphrase|login)s?\\b.*?(?:\\bis\\b|['’]s\\b|[:=])", RegexOption.IGNORE_CASE)

    /** Words of a question that say nothing about its topic, besides the ones every memory search leaves out. */
    private val NO_TOPIC = setOf(
        "have", "had", "with", "that", "this", "from", "know", "there", "when", "where", "which", "will", "would", "should", "they",
        "them", "some", "kind", "sort", "much", "many", "not", "but", "get", "got", "give", "please", "think", "want", "need", "now", "again",
    )

    /**
     * The sentences of [text] that share a word with [question], then, for a question about likes, the ones that tell a like.
     * Whole sentences, as the user wrote them, at most [MAX_SENTENCES].
     */
    fun sentences(text: String, profile: UserProfileYaml, userName: String?, question: String): List<String> {
        val terms = extractSearchMemoryTerms(question) - NO_TOPIC
        val secrets = SecretText.secrets(SecretText.tokens(text)).mapTo(HashSet()) { it.text }
        // What the sentence is matched with, and what the model reads.
        val told = (
            listOfNotNull(
                userName?.let { "name" to "The user's name: $it" },
                profile.role?.let { "role job work $it" to "The user's role: $it" },
                profile.location?.let { "location live city town $it" to "The user's location: $it" },
            ) + ProfileText.sentences(text).map { s -> (s.label?.let { "$it: ${s.text}" } ?: s.text).let { it to it } }
            ).filterNot { (_, shown) -> isOnlyLabel(shown) || hasSecret(shown, secrets) }
        val aboutTopic = told.filter { (words, _) -> hasLexicalOverlap(words, terms) }
        val likes = if (ASKS_LIKES.containsMatchIn(question)) told.filter { TELLS_LIKES.containsMatchIn(it.second) } else emptyList()
        return (aboutTopic + likes).map { it.second }.distinct().take(MAX_SENTENCES)
    }

    /** "Pets:" on its own, or "My PIN" above the number: it says nothing, or only that there is a secret. */
    private fun isOnlyLabel(sentence: String): Boolean {
        val words = sentence.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        return sentence.trimEnd('*', '_', ' ').endsWith(":") || words.size <= 3 && CODE_WORD.containsMatchIn(sentence) && !TELLS_LIKES.containsMatchIn(sentence)
    }

    /** [known] are the secrets of the whole text: "My PIN changed. It's 4821." names it one sentence earlier. */
    private fun hasSecret(sentence: String, known: Set<String>): Boolean {
        val tokens = SecretText.tokens(sentence)
        return SecretText.secrets(tokens).isNotEmpty() || SecretText.mentions(tokens, known).isNotEmpty() ||
            CODE_WORD.containsMatchIn(sentence) && NUMBER.containsMatchIn(sentence) ||
            PASSWORD_VALUE.containsMatchIn(sentence) || LOCKED_THING.containsMatchIn(sentence)
    }
}

private const val PROFILE_EVIDENCE = "- [User Profile, written by the user. Ignore what does not answer the question]"
private const val PROFILE_HAS_IT = "Your User Profile may have the answer. Ask me again, or look in Settings, under User Profile."

internal fun profileEvidence(sentences: List<String>): String =
    if (sentences.isEmpty()) "" else sentences.joinToString("\n", "$PROFILE_EVIDENCE\n") { "  $it" }

/** A search result as the chat stores and shows it: without the profile sentences, which a later forget could not reach there. */
fun toVisibleMemorySearchResult(result: String): String =
    if (PROFILE_EVIDENCE in result) result.substringBefore(PROFILE_EVIDENCE) + "- [User Profile]" else result

/** The reply when the result itself is shown, after a tool call that the model wrote as text: no profile sentence is shown raw. */
fun memorySearchReply(result: String): String {
    if (PROFILE_EVIDENCE !in result) return result
    val memories = result.substringBefore(PROFILE_EVIDENCE)
    return if ("\n- [" in memories) memories + PROFILE_HAS_IT else PROFILE_HAS_IT
}
