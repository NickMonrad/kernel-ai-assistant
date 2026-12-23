package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.skills.RouterClauses

/**
 * "Save that" after a statement (#3103). A small model often writes about the request ("The user wants to save the information
 * that the green tarp is in the garage") instead of the fact. [factIn] finds the fact in it. When there is none, the
 * user's own words before "save that" are the fact, if [statement] can read them as one. [SavedMemoryCheck] still decides on the result.
 */
internal object SaveThat {

    // Checked on the phone's ICU engine too: SavedMemoryGroundingDeviceTest.
    private const val REQUEST =
        "(?:'s| is| has| have)? (?:wants?|wanted|asked|asking|requested|requesting|would like|wishes)(?: (?:me|you|us|jandal|the assistant))? to " +
            "(?:remember|save|store|record|note|memori[sz]e|keep in mind)(?: down)?\\b"
    private val ABOUT = setOf("about", "regarding", "on", "of")
    private val OBJECT = Regex(
        "^\\s*(?:(?:(?:the|this|some|a|an|following|important|personal)\\s+){0,3}(?:information|info|facts?|details?|note|statement|memory|preference)\\b)?" +
            "\\s*(?:(that|about|regarding|on|of)\\b)?\\s*:?\\s*",
        RegexOption.IGNORE_CASE,
    )
    private val TAIL = Regex("(?: (?:to|in) (?:(?:their|the|my|your) )?(?:long-term )?memory| for (?:later|the future|future reference))?[.!\"']*$", RegexOption.IGNORE_CASE)
    private val POINTS_BACK = Regex(
        "^(?:(?:the|this|that|their|our)\\s+)?(?:previous|last|above|current|earlier|prior|entire|whole)\\b" +
            "|^(?:this|that|it|these|those|them)\\b|\\b(?:this|that|it|these|those|them) is important\\b",
        RegexOption.IGNORE_CASE,
    )
    private val HAS_VERB = Regex("\\s(?:is|are|was|were|has|have|had|isn't|aren't|can't|doesn't|don't)\\b|'s (?:in|on|at|a|an|the|not)\\b", RegexOption.IGNORE_CASE)
    private val RELATIVE = Regex("\\s(?:that|who|which)\\b", RegexOption.IGNORE_CASE)
    private val BEING = Regex("(\\S+)\\s+being\\s+", RegexOption.IGNORE_CASE)
    private val LABEL_WORDS =
        setOf("the", "a", "this", "that", "it", "what", "they", "i", "user", "user's", "just", "said", "conversation", "exchange", "message", "chat", "information", "info", "fact", "statement", "something")

    /** The fact in the model's [content] without words about the request, or null when it names none. */
    fun factIn(content: String, userName: String?): String? {
        val text = content.trim().trim('"').replace('’', '\'').trim()
        val names = listOfNotNull("the user", "user", "they", userName?.trim()?.takeIf { it.isNotEmpty() }?.let(Regex::escape))
        val lead = Regex("^(?:${names.joinToString("|")})$REQUEST", RegexOption.IGNORE_CASE).find(text)
            ?: return content.takeUnless { namesNothing(text) }
        val rest = text.substring(lead.range.last + 1)
        val start = OBJECT.find(rest)
        val link = start?.groupValues?.get(1)?.lowercase().orEmpty()
        val fact = rest.substring(start?.value?.length ?: 0).replace(TAIL, "").trim().trim('"', '\'').trim()
        if (namesNothing(fact)) return null
        val sentence = when {
            link in ABOUT -> asSentence(fact)
            link == "that" || HAS_VERB.containsMatchIn(fact.substring(0, RELATIVE.find(fact)?.range?.first ?: fact.length)) -> fact
            else -> null
        }
        return sentence?.let { ofTheUser(it, userName) }?.replaceFirstChar(Char::uppercase)
    }

    private fun namesNothing(text: String): Boolean {
        if (text.isBlank() || POINTS_BACK.containsMatchIn(text)) return true
        return text.lowercase().split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotEmpty() }.all { it in LABEL_WORDS }
    }

    /** "the spare key being in the blue box" is "the spare key is in the blue box". Without a verb it is only a label. */
    private fun asSentence(fact: String): String? {
        val being = BEING.find(fact) ?: return fact.takeIf { HAS_VERB.containsMatchIn(it) }
        val noun = being.groupValues[1]
        val verb = if (noun.endsWith("s") && !noun.endsWith("ss")) "are" else "is"
        return fact.replaceRange(being.range, "$noun $verb ")
    }

    /** After "the user wants to save", "their" and "they" are the user. [normaliseSaveContent] then writes the name. */
    private fun ofTheUser(fact: String, userName: String?): String {
        if (userName.isNullOrBlank()) return fact
        return fact.replaceFirst(Regex("^their\\b", RegexOption.IGNORE_CASE), "my")
            .replaceFirst(Regex("^they(?: are|'re)\\b", RegexOption.IGNORE_CASE), "I am")
            .replaceFirst(Regex("^they\\b", RegexOption.IGNORE_CASE), "I")
    }

    private val OPENER = Regex("^(?:(?:hey jandal|jandal|btw|by the way|fyi|just so you know|oh|ok|okay|so|well)\\s*,?\\s+)+", RegexOption.IGNORE_CASE)
    private val SENTENCE = Regex("(?<=[.!])\\s+|\\n+")

    /** "He's in Nelson" does not say who, and "that's great" is no fact. */
    private val UNCLEAR_SUBJECT = Regex("^(?:he|she|it|they|that|this|these|those)\\b", RegexOption.IGNORE_CASE)

    /** "I park on level 3". [RouterClauses.isStatement] reads only forms of be and have, and the past. */
    private val HABIT = Regex(
        "^(?:i|we)\\s+(?:(?:don't|always|usually|never|only|really|also)\\s+){0,2}" +
            "(?:like|love|hate|prefer|enjoy|eat|drink|live|work|play|own|drive|park|take|use|keep|store|sleep|study|run|speak|wear|collect|grow|volunteer|coach|teach)\\s+\\S",
        RegexOption.IGNORE_CASE,
    )
    private val THERES = Regex("^there's\\b", RegexOption.IGNORE_CASE)
    private val ASKS_JANDAL = Regex("\\b(?:you|please|should|could)\\b", RegexOption.IGNORE_CASE)

    /** [message] when every sentence of it is a clear statement: no question, command or remark. Null when in doubt. */
    fun statement(message: String): String? {
        val text = message.replace('’', '\'').trim().replace(OPENER, "")
        if ('?' in text) return null
        val sentences = text.split(SENTENCE).filter { it.isNotBlank() }
        return text.takeIf { sentences.isNotEmpty() && sentences.all(::isFact) }
    }

    private fun isFact(sentence: String): Boolean {
        val clause = sentence.trim().trimEnd('.', '!').replace(THERES, "there is")
        if (UNCLEAR_SUBJECT.containsMatchIn(clause)) return false
        return RouterClauses.isStatement(clause) || (HABIT.containsMatchIn(clause) && !ASKS_JANDAL.containsMatchIn(clause))
    }
}
