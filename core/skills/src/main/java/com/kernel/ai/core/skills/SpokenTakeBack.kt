package com.kernel.ai.core.skills

/**
 * #2956: speech gives no full stops, so "remember my dog is called max actually don't save that" was one memory with the take-back inside.
 *
 * A take-back is read here only when it ends the message, follows a whole fact (a verb, something after it, and no small word at the end),
 * and can be no part of that fact:
 * - "don't save that" with a lead ("actually", "no", "wait"), after a comma, or after a number. "The kids don't remember that" is a fact.
 * - after a comma also "actually, never mind" and "wait, scrap that", and after a number and a comma any take-back. A bare "never mind" may
 *   be the name of a song.
 *
 * Never in a text that quotes, names a title or tells what someone said. All other speech is saved whole, as before.
 *
 * Regex is Android ICU-safe: no lookbehind and no inline flags.
 */
internal object SpokenTakeBack {

    /** Longer speech is not read. */
    private const val MAX_CHARS = 400

    private const val AP = "['\u2019]?"
    private val HEAD_RE = Regex("^.{0,60}?\\bremember\\s+(?!to\\b)(?:that\\s+)?", RegexOption.IGNORE_CASE)
    private val WORD_RE = Regex("\\S+")

    /** [input] with a stop before the take-back that ends it. Null when it ends in none. */
    fun withStop(input: String): String? {
        if (input.length > MAX_CHARS) return null
        val sentence = RememberTurn.sentences(input).singleOrNull() ?: return null
        val lead = RouterLeads.strip(sentence.text).text
        if (!RememberTurn.isRememberHead(lead) || !RouterClauses.isExplicitSave(lead) || mayQuote(input)) return null
        val from = HEAD_RE.find(input)?.let { it.range.last + 1 } ?: return null
        val at = WORD_RE.findAll(input, from).map { it.range.first }.firstOrNull { at ->
            val fact = input.substring(from, at).trim()
            isTakeBack(input.substring(at).trim(), fact) && isWholeFact(fact)
        } ?: return null
        return input.substring(0, at).trimEnd(' ', ',', '-', '\u2013', '\u2014') + ". " + input.substring(at)
    }

    /**
     * #2990: the call that ends "remember my gate code is 7719, never mind, call 111". Null unless a take-back and nothing else stands
     * between it and one whole plain fact. "The message was, never mind, call 111" and the steps of a procedure stay a note.
     */
    fun callAfter(input: String): String? {
        if (input.length > MAX_CHARS || !EmergencyCall.mentions(input) || mayQuote(input)) return null
        val lead = RouterLeads.strip(RememberTurn.sentences(input).singleOrNull()?.text ?: return null).text
        if (!RememberTurn.isRememberHead(lead) || !RouterClauses.isExplicitSave(lead)) return null
        val from = HEAD_RE.find(input)?.let { it.range.last + 1 } ?: return null
        val starts = WORD_RE.findAll(input, from).map { it.range.first }.toList()
        val call = starts.firstOrNull { at -> input.substring(at).let { EmergencyCall.mayCall(it) && EmergencyCall.isWholeCall(it) } } ?: return null
        val isTakenBack = starts.any { at ->
            val fact = input.substring(from, maxOf(from, minOf(at, call))).trim(' ', ',')
            at < call && RememberTurn.takeBack(input.substring(at, call)) == "" && isWholeFact(fact) && !NOT_PLAIN_RE.containsMatchIn(fact)
        }
        return if (isTakenBack) input.substring(call) else null
    }

    /** The fact lists steps, sets a condition or tells what someone said, so the call may be part of it. */
    private val NOT_PLAIN_RE = Regex(
        "[,:;\u2013\u2014]|^(?:in|on|at|for|with|during|after|before|once|you)\\b|\\b(?:if|when|whenever|unless|until|case|emergency|fire|drill|first|then|next|steps?|rules?|plan|press|push|hold|tap" +
            "|(?:shout|yell|explain|scream|whisper|answer|warn|mention|insist|remind|text|announc|advis|repli|think)(?:s|e?d|es)?|replies|thought)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** [text] holds words that are not the user's own: a quote, a title, or what someone said. "Never mind" in it may be one of them. */
    fun mayQuote(text: String): Boolean = QUOTE_RE.containsMatchIn(text)

    private fun isTakeBack(rest: String, fact: String): Boolean {
        if (RememberTurn.takeBack(rest) != "") return false
        val afterComma = fact.lastOrNull()?.let { it in ",-\u2013\u2014" } == true
        val endsInNumber = fact.trimEnd(' ', ',', '-', '\u2013', '\u2014').lastOrNull()?.isDigit() == true
        if (!RememberTurn.isExplicitTakeBack(rest)) return afterComma && (CLEAR_LEAD_RE.containsMatchIn(rest) || endsInNumber)
        val hasLead = LEAD_RE.containsMatchIn(rest)
        // "The milk is off, don't save it" may be about the milk.
        if (afterComma && (hasLead || endsInNumber)) return true
        if (!THAT_RE.containsMatchIn(rest)) return false
        if (afterComma) return true
        // "The kids actually don't remember that."
        val isOwnWords = if (REMEMBER_RE.containsMatchIn(rest)) !rest.startsWith("actually", ignoreCase = true) else true
        return (hasLead && isOwnWords) || endsInNumber
    }

    private const val REPORTS = "says?|said|tells?|told|asks?|asked|reckons?|reckoned|wrote|writes"
    private val QUOTE_RE = Regex(
        "[\"\u201C\u201D\u2018]|(?:^|\\s)'|\\b(?:$REPORTS|songs?|albums?|bands?|books?|movies?|films?|shows?|poems?|lines?|lyrics?|chorus|titles?|signs?|mottos?|quotes?)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val THAT_RE = Regex("\\bthat\\b", RegexOption.IGNORE_CASE)
    private val REMEMBER_RE = Regex("\\bremember\\b", RegexOption.IGNORE_CASE)
    private val LEAD_RE = Regex("^(?:actually|no|nah|wait|sorry|on\\s+second\\s+thoughts?)\\b", RegexOption.IGNORE_CASE)
    private val CLEAR_LEAD_RE = Regex("^(?:actually|wait|sorry|on\\s+second\\s+thoughts?)\\b", RegexOption.IGNORE_CASE)

    private const val VERBS =
        "is|are|am|was|were|has|have|had|isn${AP}t|aren${AP}t|wasn${AP}t|weren${AP}t|hasn${AP}t|haven${AP}t|im|ive|can|cant|can${AP}t|cannot|don${AP}t|doesn${AP}t|won${AP}t|will" +
            "|lives?|works?|likes?|loves?|hates?|prefers?|goes|go|needs?|wants?|eats?|drinks?|drives?|takes?|keeps?|speaks?|plays?|uses?|costs?|starts?|opens?|closes?|finishes|left|put|got|went|came|parked|moved|married"
    private val VERB_RE = Regex("^(?:$VERBS|(?:i|you|he|she|it|we|they|there)['\u2019](?:m|ve|s|re|d|ll))$", RegexOption.IGNORE_CASE)

    /** Words that need more after them. A sentence never ends on one, so the next word still belongs to the fact. */
    private val OPEN_END_RE = Regex(
        "^(?:$VERBS|[a-z]+['\u2019](?:m|ve|re|d|ll)|(?:he|she|it|that|there|what|where|who|how)['\u2019]s|called|named|the|a|an|my|our|your|his|her|their|its|this|these|those|and|or|but|so|then|than|as|if|when|while|where|because|cos|since|until|unless" +
            "|before|after|that|which|who|whose|what|why|how|to|for|from|with|without|of|in|at|by|about|into|like|not|no|very|really|too|also|just|always|never|only|one|every|each|some|any|please|else|actually|sorry|wait|oh|ok|okay|well|jandal" +
            "|i|you|we|they|he|she|people)$",
        RegexOption.IGNORE_CASE,
    )

    /** "my gate code is 7719", "i can't eat satay". Not "my dog is called". */
    private fun isWholeFact(text: String): Boolean {
        val words = text.split(' ', ',', '\n').filter { it.isNotEmpty() }
        val verb = words.indexOfFirst { VERB_RE.matches(it) }
        if (verb < 0 || verb == words.lastIndex || (verb == 0 && words[0].none { it == '\'' || it == '\u2019' } && !words[0].startsWith("i", ignoreCase = true))) return false
        return !OPEN_END_RE.matches(words.last())
    }
}
