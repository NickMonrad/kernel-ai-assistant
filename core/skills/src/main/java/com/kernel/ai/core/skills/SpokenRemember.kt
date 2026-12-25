package com.kernel.ai.core.skills

/**
 * #2986: speech gives no full stops, so "remember my gate code is 7719 i've fallen" was one memory and nobody answered "i've fallen".
 *
 * No word of the fact may be lost, and where a question ends can't be told ("… what's the time my cat is called tom"). So [asked] only
 * finds what the model answers too, and the memory keeps every word. Only [withTakeBackStop] keeps something out, and the reply says so.
 *
 * A place counts only when both sides fit: before it a whole fact (a verb, something after it, and no small word at the end), after it a
 * question by its word order, a danger, a call for help, or a take-back that ends the message. A command ("… turn on the torch") stays in
 * the memory and never runs (owner, 18 Dec 2026, PR #2719).
 *
 * Regex is Android ICU-safe: no lookbehind and no inline flags.
 */
internal object SpokenRemember {

    /** Longer speech is not read. */
    private const val MAX_CHARS = 400

    private const val AP = "['\u2019]?"
    private val HEAD_RE = Regex("^.{0,60}?\\bremember\\s+(?!to\\b)(?:that\\s+)?", RegexOption.IGNORE_CASE)
    private val WORD_RE = Regex("\\S+")

    /** The words before ([fact], with its "remember") and after the place where the question or the call for help starts. */
    data class Asked(val fact: String, val rest: String)

    fun asked(input: String): Asked? {
        val at = firstStart(input) { rest, _ -> QUESTION_RE.containsMatchIn(rest) || isHelp(rest) } ?: return null
        return Asked(input.substring(0, at).trim().trimEnd(','), input.substring(at).trim())
    }

    /** "remember my dog is called max actually don't save that", with a stop before the take-back. Null when the message ends in no such words. */
    fun withTakeBackStop(input: String): String? = firstStart(input) { rest, afterComma -> isTakeBack(rest, afterComma) }?.let { withStopAt(input, it) }

    fun isQuestion(text: String): Boolean = QUESTION_RE.containsMatchIn(text)

    private fun isHelp(rest: String): Boolean = !CONDITION_RE.containsMatchIn(rest) &&
        (HELP_RE.matches(rest) || EmergencyCall.startsWithDanger(rest) || EmergencyCall.askedIn(rest) != null || (PERSON_START_RE.containsMatchIn(rest) && EmergencyCall.mayBeDanger(rest)))

    /** The take-back names the save ("the milk is off don't save it" may be about the milk), or a lead word or a comma shows that it is no part of the fact: "mum likes the song never mind". */
    private fun isTakeBack(rest: String, afterComma: Boolean): Boolean = when {
        RememberTurn.takeBack(rest) == "" -> (RememberTurn.isExplicitTakeBack(rest) && THAT_RE.containsMatchIn(rest)) || afterComma || TAKE_BACK_LEAD_RE.containsMatchIn(rest)
        else -> RememberTurn.isClearTakeBack(rest) && !RememberTurn.isBareDont(rest) && RememberTurn.commandTakeBack(rest)?.kind == RememberTurn.BackKind.PLAIN
    }

    /** Where the first words start that [fits] (the words to the end, and whether a comma stands before them) and that follow a whole fact. */
    private fun firstStart(input: String, fits: (String, Boolean) -> Boolean): Int? {
        if (input.length > MAX_CHARS) return null
        val sentence = RememberTurn.sentences(input).singleOrNull() ?: return null
        val lead = RouterLeads.strip(sentence.text).text
        if (!RememberTurn.isRememberHead(lead) || !RouterClauses.isExplicitSave(lead)) return null
        val from = HEAD_RE.find(input)?.let { it.range.last + 1 } ?: return null
        return WORD_RE.findAll(input, from).map { it.range.first }.firstOrNull { at ->
            val fact = input.substring(from, at).trim()
            fits(input.substring(at).trim(), fact.lastOrNull()?.let { it in ",-\u2013\u2014" } == true) && isWholeFact(fact)
        }
    }

    private fun withStopAt(input: String, at: Int) = input.substring(0, at).trimEnd(' ', ',', '-', '\u2013', '\u2014') + ". " + input.substring(at)

    private val PERSON_START_RE = Regex("^(?:i|we|he|she|they|my|our)(?:['\u2019][a-z]+)?\\s", RegexOption.IGNORE_CASE)

    /** "help me please", "please help". Not one "help": "tama likes the song help". */
    private val HELP_RE = Regex("(?:oh\\s+)?(?:(?:please\\s+)+help(?:\\s+(?:me|us))?|help(?:\\s+(?:me|us))?(?:\\s+(?:please|quick|now|help))+)[.!]*", RegexOption.IGNORE_CASE)
    private val THAT_RE = Regex("\\bthat\\b", RegexOption.IGNORE_CASE)
    private val TAKE_BACK_LEAD_RE = Regex("^(?:actually|oh|no|nah|wait|sorry|on\\s+second\\s+thoughts?)\\b", RegexOption.IGNORE_CASE)

    // ── A whole fact ─────────────────────────────────────────────────────────────────────────────────────────────────

    private const val REPORTS = "say|says|said|tell|tells|told|ask|asks|asked|think|thinks|thought|reckon|reckons|reckoned|know|knows|knew|wonder|wonders|hope|hopes|guess|mean|means|meant|see|sees"
    private const val VERBS =
        "is|are|am|was|were|has|have|had|isn${AP}t|aren${AP}t|wasn${AP}t|weren${AP}t|hasn${AP}t|haven${AP}t|im|ive|can|cant|can${AP}t|cannot|don${AP}t|doesn${AP}t|won${AP}t|will" +
            "|lives?|works?|likes?|loves?|hates?|prefers?|goes|go|needs?|wants?|eats?|drinks?|drives?|takes?|keeps?|speaks?|plays?|uses?|costs?|starts?|opens?|closes?|finishes|left|put|got|went|came|parked|moved|married"
    private val VERB_RE = Regex("^(?:$VERBS|(?:i|you|he|she|it|we|they|there)['\u2019](?:m|ve|s|re|d|ll))$", RegexOption.IGNORE_CASE)

    /** Words that need more after them. A sentence never ends on one, so the next word still belongs to the fact. */
    private val OPEN_END_RE = Regex(
        "^(?:$VERBS|$REPORTS|[a-z]+['\u2019](?:m|ve|re|d|ll)|(?:he|she|it|that|there|what|where|who|how)['\u2019]s|called|named|the|a|an|my|our|your|his|her|their|its|this|these|those|and|or|but|so|then|than|as|if|when|while|where|because|cos|since|until|unless" +
            "|before|after|that|which|who|whose|what|why|how|to|for|from|with|without|of|in|at|by|about|into|like|not|no|very|really|too|also|just|always|never|only|one|every|each|some|any|please|else|actually|sorry|wait|oh|ok|okay|well|jandal)$",
        RegexOption.IGNORE_CASE,
    )
    private val REPORT_END_RE = Regex("\\b(?:$REPORTS|wants?|lets?|makes?)\\s+(?:me|us|him|her|them|you|\\S+)$", RegexOption.IGNORE_CASE)

    /** "… what size shoes" | "do i need": the question started earlier. */
    private val OPEN_QUESTION_RE = Regex("\\b(?:what|which|who|whose|how|why|where)(?:\\s+\\S+){0,3}$", RegexOption.IGNORE_CASE)
    private val CONDITION_RE = Regex("(?:^|\\s)(?:if|when|whenever|unless)\\s", RegexOption.IGNORE_CASE)

    /** "my gate code is 7719", "i can't eat satay". Not "my dog is called", "mum told me" or "if the alarm is on". */
    private fun isWholeFact(text: String): Boolean {
        val words = text.split(' ', ',', '\n').filter { it.isNotEmpty() }
        val verb = words.indexOfFirst { VERB_RE.matches(it) }
        if (verb < 0 || verb == words.lastIndex || (verb == 0 && words[0].none { it == '\'' || it == '\u2019' } && !words[0].startsWith("i", ignoreCase = true))) return false
        return !OPEN_END_RE.matches(words.last()) && !REPORT_END_RE.containsMatchIn(words.joinToString(" ")) && !CONDITION_RE.containsMatchIn(text) && !OPEN_QUESTION_RE.containsMatchIn(text)
    }

    // ── The next sentence ────────────────────────────────────────────────────────────────────────────────────────────

    private const val LEAD = "(?:(?:oh|ow|hey|jandal|ok|okay|also|sorry|actually|please|help|wait)[, ]\\s*){0,3}"
    private const val SUBJECT = "(?:i|we|you|he|she|it|they|there|the|my|our|your|his|her|their|this|that)"
    private const val AUX = "(?:is|are|was|were|do|does|did|can|could|should|would|will|am)"

    /** A question by its word order: "what should i cook", "how far is it", "can you …". Not "where the key is" or "who is my cousin". */
    private val QUESTION_RE = Regex(
        "^(?:and\\s+|so\\s+)?$LEAD(?:(?:what|where|when|how|why)['\u2019]s\\s+(?:the|my|our|your|a|that|this|it|on|up|for|happening|going)\\b|whats\\s+(?:the|my|our|your|on|up|for|happening|going)\\b" +
            "|(?:what|where|when|how|why)(?:\\s+else)?\\s+$AUX\\s+$SUBJECT\\b" +
            "|what\\s+(?:time|day|date|month|year|kind\\s+of\\s+\\S+|sort\\s+of\\s+\\S+)\\s+$AUX\\s+$SUBJECT\\b" +
            "|how\\s+(?:far|long|old|big|hot|cold|late|often|tall|heavy|(?:much|many)(?:\\s+\\S+)?)\\s+$AUX\\s+$SUBJECT\\b" +
            "|(?:can|could|would|will|do|did)\\s+you\\b|(?:can|could|should|do|did)\\s+i\\b|(?:is|are)\\s+there\\b|any\\s+(?:ideas|tips|suggestions)\\b)",
        RegexOption.IGNORE_CASE,
    )
}
