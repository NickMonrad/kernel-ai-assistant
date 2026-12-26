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
    private val HEAD_RE = Regex(
        "^.{0,60}?\\b(?:remember|don['\u2019]?t\\s+forget|note|save|store|memori[sz]e|make\\s+a\\s+note|keep\\s+in\\s+mind)\\s+(?:that\\s+)?",
        RegexOption.IGNORE_CASE,
    )
    private val TO_DO_RE = Regex("^to\\s+", RegexOption.IGNORE_CASE)
    private val WORD_RE = Regex("\\S+")

    /** The one sentence [input] with a stop before the take-back that ends it. Null when it ends in none. */
    fun withStop(input: String): String? {
        if (input.length > MAX_CHARS) return null
        val sentence = RememberTurn.sentences(input).singleOrNull() ?: return null
        val lead = RouterLeads.strip(sentence.text).text
        val asksToSave = if (RememberTurn.isRememberHead(lead)) RouterClauses.isExplicitSave(lead) else RememberTurn.isOtherSaveHead(lead)
        if (!asksToSave || mayQuote(input)) return null
        val from = HEAD_RE.find(input)?.let { it.range.last + 1 } ?: return null
        val at = WORD_RE.findAll(input, from).map { it.range.first }.firstOrNull { at ->
            val fact = input.substring(from, at).trim()
            isTakeBack(input.substring(at).trim(), fact) && (isWholeFact(fact) || isWholeToDo(fact))
        } ?: return null
        return input.substring(0, at).trimEnd(' ', ',', '-', '\u2013', '\u2014') + ". " + input.substring(at)
    }

    /**
     * True when [saved], the words of a save, still holds a take-back of its own: "my gate code is 7719, actually don't save that and set an
     * alarm". It is read as in [withStop], but it names the save, and it may also end at a comma, a stop or an "and".
     * Without [readsCode] only words that name the save count: "don't save the code" is no word about a reminder.
     */
    fun isIn(saved: String, isToDo: Boolean, readsCode: Boolean): Boolean {
        if (saved.length > MAX_CHARS || mayQuote(saved)) return false
        return WORD_RE.findAll(saved).drop(1).any { word ->
            val at = word.range.first
            val fact = saved.substring(0, at).trim()
            CUT_RE.findAll(saved, at).takeWhile { it.range.first - at <= PHRASE_CHARS }.any { cut -> saved.substring(at, cut.range.first).let { (readsCode || RememberTurn.isExplicitTakeBack(it)) && RememberTurn.isSaveTakeBack(it, fact) && isTakeBack(it, fact) } } &&
                (isWholeFact(fact) || (isToDo && isWholeToDo("to $fact")))
        }
    }

    private val CUT_RE = Regex("[,.!?;]|\\s+(?:and|then|but)\\b|$", RegexOption.IGNORE_CASE)
    private const val PHRASE_CHARS = 80

    /** [text] holds words that are not the user's own: a quote, a title, or what someone said. "Never mind" in it may be one of them. */
    fun mayQuote(text: String): Boolean = QUOTE_RE.containsMatchIn(text)

    private fun isTakeBack(rest: String, fact: String): Boolean {
        if (RememberTurn.takeBack(rest) != "" && !RememberTurn.isSaveTakeBack(rest, fact)) return false
        val afterComma = fact.lastOrNull()?.let { it in ",-\u2013\u2014" } == true
        val endsInNumber = fact.trimEnd(' ', ',', '-', '\u2013', '\u2014').lastOrNull()?.isDigit() == true
        if (!RememberTurn.isSaveTakeBack(rest, fact)) return afterComma && (CLEAR_LEAD_RE.containsMatchIn(rest) || endsInNumber)
        // "Because the kids don't remember the code" is a reason: a code after "remember" needs a lead, a comma or a number like the rest.
        val namesCode = !RememberTurn.isExplicitTakeBack(rest)
        if (namesCode && !REMEMBER_RE.containsMatchIn(rest)) return true
        val hasLead = LEAD_RE.containsMatchIn(rest)
        // "The milk is off, don't save it" may be about the milk.
        if (afterComma && (hasLead || endsInNumber)) return true
        if (!namesCode && !THAT_RE.containsMatchIn(rest)) return false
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

    /** "to buy milk". Not "to actually" or "to tell mum that". */
    private fun isWholeToDo(text: String): Boolean {
        val words = TO_DO_RE.replaceFirst(text, "").takeIf { it != text }?.split(' ', ',', '\n')?.filter { it.isNotEmpty() } ?: return false
        return words.size >= 2 && !OPEN_END_RE.matches(words.last())
    }

    /** "my gate code is 7719", "i can't eat satay". Not "my dog is called". */
    private fun isWholeFact(text: String): Boolean {
        val words = text.split(' ', ',', '\n').filter { it.isNotEmpty() }
        val verb = words.indexOfFirst { VERB_RE.matches(it) }
        if (verb < 0 || verb == words.lastIndex || (verb == 0 && words[0].none { it == '\'' || it == '\u2019' } && !words[0].startsWith("i", ignoreCase = true))) return false
        return !OPEN_END_RE.matches(words.last())
    }
}
