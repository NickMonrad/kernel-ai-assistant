package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.skills.RouterClauses

/**
 * "Save that" after a statement (#3103). A small model often writes about the request ("The user wants to save the information
 * that the green tarp is in the garage") instead of the fact. [read] finds the fact in it. When there is none, the user's own
 * words before "save that" are the fact, if [statement] can read them as one. [SavedMemoryCheck] still decides on the result.
 */
internal object SaveThat {

    /**
     * What the model's text says. [text] is what to save as it stands; empty means that Jandal must ask. With [mayUseStatement]
     * the user's statement is better, but only one about [topic] when the text names a topic.
     */
    class Reading(val text: String, val mayUseStatement: Boolean = false, private val topic: String = "") {
        /** Most of the topic's words are in [statement]. "Epsom salts" is not in "my tomato leaves are yellow". */
        fun fits(statement: String): Boolean {
            val wanted = strong(topic)
            val said = strong(statement)
            return wanted.isEmpty() || wanted.count { w -> said.any { SavedMemoryText.sameStem(it, w) } } * 3 >= wanted.size * 2
        }

        private fun strong(text: String) = SavedMemoryText.words(text).map { it.norm }
            .filter { it !in SavedMemoryText.SMALL && it !in REQUEST_WORDS }.map(SavedMemoryText::stem).distinct()
    }

    // Checked on the phone's ICU engine too: SavedMemoryGroundingDeviceTest.
    private const val REQUEST =
        "(?:'s| is| has| have)? (?:wants?|wanted|asked|asking|requested|requesting|would like|wishes)(?: (?:me|you|us|jandal|the assistant))? to " +
            "(?:remember|save|store|note|memori[sz]e|keep in mind)(?: down)?\\b"
    private val ABOUT = setOf("about", "regarding", "on", "of")

    /** What the user wants saved, when that is information and not a real thing: "the information that", "a fact about", "that". */
    private val INFORMATION = Regex(
        "^\\s+(?:(?:(?:the|this|some|a|an|following|important|personal)\\s+){0,3}(information|info|facts?|details?|note|statement)\\b)?" +
            "\\s*(?:(that|about|regarding|on|of)\\b|(:))?\\s*",
        RegexOption.IGNORE_CASE,
    )
    private val TAIL = Regex("(?: (?:to|in) (?:(?:their|the|my|your) )?(?:long-term )?memory| for (?:later|the future|future reference))?[.!\"']*$", RegexOption.IGNORE_CASE)

    /** "the previous exchange", "the last message about the tarp". Not "Current job is at the port". */
    private val POINTS_BACK = Regex(
        "^(?:(?:the|this|that|their|our)\\s+)?(?:previous|last|above|current|earlier|prior|entire|whole)\\s+" +
            "(?:exchange|conversation|chat|message|statement|sentence|information|info|fact|question|answer|reply|discussion|thing|part|text)s?" +
            "(?:\\s+(?:about|regarding|on)\\s+(.+))?$",
        RegexOption.IGNORE_CASE,
    )
    private val UNRESOLVED = Regex("^(?:this|that|it|these|those|them)\\b|\\b(?:this|that|it|these|those|them) is important\\b", RegexOption.IGNORE_CASE)
    private val HAS_VERB = Regex("\\s(?:is|are|was|were|has|have|had|isn't|aren't|can't|doesn't|don't)\\b|'s (?:in|on|at|a|an|the|not)\\b", RegexOption.IGNORE_CASE)
    private val BEING = Regex("(\\S+)\\s+being\\s+", RegexOption.IGNORE_CASE)

    /** Words about the request itself. A text of only these holds nothing to save: "User confirmed they want this saved to memory." */
    private val REQUEST_WORDS = setOf(
        "the", "a", "this", "that", "it", "these", "those", "what", "they", "them", "their", "i", "me", "you", "user", "user's", "just", "said", "says", "to", "in", "for", "is", "be",
        "want", "wants", "wanted", "asked", "requested", "confirmed", "has", "have", "been", "provided", "given", "shared", "some", "prefers", "likes", "would", "like", "save", "saved", "saving", "remember", "remembered", "store", "stored",
        "memory", "later", "important", "conversation", "exchange", "message", "chat", "information", "info", "fact", "statement", "something", "thing", "things",
    )

    /** Reads the model's [content]. A text that is not about the request is kept as it is. */
    fun read(content: String, userName: String?): Reading {
        val text = content.trim().trim('"').replace('’', '\'').trim()
        val name = userName?.trim()?.takeIf { it.isNotEmpty() }
        val user = "(?:the user|user|they${name?.let { "|" + Regex.escape(it) }.orEmpty()})"
        pointsBack(text, user)?.let { return it }
        val lead = Regex("^$user$REQUEST", RegexOption.IGNORE_CASE).find(text) ?: return Reading(content)
        val rest = text.substring(lead.range.last + 1)
        val what = INFORMATION.find(rest) ?: return Reading("", mayUseStatement = true)
        val (noun, link, colon) = what.destructured
        val body = rest.substring(what.value.length).replace(TAIL, "").trim().trim('"', '\'').trim()
        pointsBack(body, user)?.let { return it }
        val fact = when {
            link.lowercase() in ABOUT -> asSentence(body).takeIf { noun.isNotEmpty() || link.lowercase() == "about" }
            noun.isNotEmpty() && (link.isNotEmpty() || colon.isNotEmpty()) -> body
            // "to remember that the gate is open", not "to save that money for a car".
            link.isNotEmpty() -> body.takeIf(::isClause)
            else -> null
        }
        if (fact != null) return Reading(ofTheUser(fact, name).replaceFirstChar(Char::uppercase))
        // "Remember their parking spot" or "save money because the rent is going up": a topic or a thing, so Jandal asks.
        return Reading("", mayUseStatement = true, topic = body)
    }

    private fun pointsBack(text: String, user: String): Reading? {
        val said = text.replace(Regex("^$user (?:just )?said:?\\s+", RegexOption.IGNORE_CASE), "").trimEnd('.', '!').trim()
        POINTS_BACK.find(said)?.let { return Reading("", mayUseStatement = true, topic = it.groupValues[1]) }
        val words = said.replace(Regex("^$user\\b", RegexOption.IGNORE_CASE), "").lowercase().split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotEmpty() }
        val isEmpty = UNRESOLVED.containsMatchIn(said) || SaveRequest.isSaveThat(said) || words.all { it in REQUEST_WORDS }
        return if (isEmpty) Reading("", mayUseStatement = true) else null
    }

    /** Has a verb after its subject. */
    private fun isClause(text: String): Boolean {
        if (HAS_VERB.containsMatchIn(text)) return true
        val words = SavedMemoryText.words(text).map { it.norm }
        return listOf(1, 2).any { it < words.size - 1 && words[it - 1] !in SavedMemoryText.SMALL && SavedMemoryText.looksLikeVerb(words[it]) }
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

    internal val GREETING = setOf("hi", "hey", "hello", "yo", "howdy", "gidday", "g'day", "kia", "ora", "good", "morning", "afternoon", "evening", "jandal", "there", "mate")

    fun isGreeting(message: String): Boolean =
        message.lowercase().replace('’', '\'').split(Regex("[^\\p{L}']+")).filter { it.isNotEmpty() }.all { it in GREETING }

    /**
     * [reply] only asks: "What should the text say?", also after "Sure!". False when it says something first: "Lima. Anything
     * else?" or "Nice, do you garden much?".
     */
    fun isShortQuestion(reply: String): Boolean {
        val question = reply.trim().replace(AGREEMENT, "")
        return question.endsWith("?") && question.split(SENTENCE).size == 1 && !REMARK_FIRST.containsMatchIn(question) &&
            question.split(Regex("\\s+")).size <= SHORT_QUESTION
    }

    private const val SHORT_QUESTION = 12
    private val AGREEMENT = Regex("^(?:sure|ok|okay|alright|all right|got it|no problem|of course|certainly)(?: thing)?[,.!]+\\s+", RegexOption.IGNORE_CASE)
    private val REMARK_FIRST = Regex("^[^,?]+, (?:do|did|are|were|have) you\\b", RegexOption.IGNORE_CASE)

    /** [message] when every sentence of it is a clear statement: no question, command or remark. Null when in doubt. */
    fun statement(message: String): String? {
        val text = message.replace('’', '\'').trim().replace(OPENER, "")
        if ('?' in text) return null
        val sentences = text.split(SENTENCE).filter { it.isNotBlank() }
        return text.takeIf { sentences.isNotEmpty() && sentences.all(::isFact) }
    }

    // Few forms on purpose: a message they do not cover goes to the model, which may find a fact in it (#3143).
    private const val POLITE_LEAD = "^(?:(?:hey jandal|jandal|please|ok|okay|so),? ){0,2}"
    private val QUESTION = Regex(
        "$POLITE_LEAD(?:(?:who|what|where|when|why)(?:'s| (?:is|are|was|were|do|does|did|can|could|should|would|will))" +
            "|how(?: (?!i |he |she |it |we |they |you )[a-z]+){0,2} (?:is|are|was|were|do|does|did|can|could|should|would|will))(?: (?:i|we))? ",
    )
    private val COMMAND = Regex(
        "$POLITE_LEAD(?:(?:can|could|would) you (?:please )?)?(?:(?:give|tell|show|read|find|get) me |set (?:a|an|the|my) (?:[a-z]+ )?(?:timer|alarm)\\b|turn (?:on|off) |(?:write|sing) (?:a|an) |(?:translate|explain|describe|define|summari[sz]e) )",
    )

    /** What can carry a fact beside the question or command: "what can I cook, I'm vegan", "give me a recipe that my son can eat". */
    private val MAY_STATE = Regex(
        "[,;:.!?\\n\u2013\u2014]|'(?:s|m|ve|re|d)\\b|\\b(?:i|we|my|our|mine|ours|that|who|which|because|cos|since|as|if|when|while|and|but|so|know|told|is|are|was|were|has|have|had|always|never|allergic|vegan|vegetarian)\\b| - ",
    )

    /** [message] has a word or a break that can go with a fact: "set a timer, I'm vegan". */
    fun mayState(message: String): Boolean = MAY_STATE.containsMatchIn(message.lowercase().replace('\u2019', '\'').trim().trimEnd('?', '.', '!', ' '))

    /** [message] is only a question or a command, so there is nothing in it to save. False when in doubt. */
    fun holdsNoFact(message: String): Boolean {
        val text = message.lowercase().replace('\u2019', '\'').trim().trimEnd('?', '.', '!', ' ')
        val head = QUESTION.find("$text ") ?: COMMAND.find("$text ") ?: return false
        return !MAY_STATE.containsMatchIn(text.drop(head.value.length))
    }

    private fun isFact(sentence: String): Boolean {
        val clause = sentence.trim().trimEnd('.', '!').replace(THERES, "there is")
        if (UNCLEAR_SUBJECT.containsMatchIn(clause)) return false
        return RouterClauses.isStatement(clause) || (HABIT.containsMatchIn(clause) && !ASKS_JANDAL.containsMatchIn(clause))
    }
}
