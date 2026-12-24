package com.kernel.ai.core.skills

/**
 * #2986: speech gives no full stops, so "remember my gate code is 7719 i've fallen" was one memory and nobody answered "i've fallen".
 * [withStops] puts a full stop where the next sentence starts, and the message then routes as the typed one does ([RememberTurn]).
 *
 * A stop is added only when both sides fit:
 * - before it stands a whole fact: a verb, something after it, and no small word at the end ("my gate code is", "mum said");
 * - after it starts a take-back, a question, a call for help, or a sentence with its own subject and verb.
 * After a comma only the first three count: "I can't eat satay, I'm allergic to nuts" is one fact.
 *
 * A command ("… turn on the torch") gets no stop. Words inside a memory never run as a command (owner, 18 Dec 2026, PR #2719), and
 * only punctuation, "and" or "can you" says that they are a request of their own.
 *
 * Regex is Android ICU-safe: no lookbehind and no inline flags.
 */
internal object SpokenRemember {

    /** Longer speech is not read. */
    private const val MAX_CHARS = 400
    private const val MAX_STOPS = 3

    private const val AP = "['\u2019]?"
    private val HEAD_RE = Regex("^.{0,60}?\\bremember\\s+(?!to\\b)(?:that\\s+)?", RegexOption.IGNORE_CASE)
    private val WORD_RE = Regex("\\S+")

    /** [input] with the missing full stops, or null when there are none to add. */
    fun withStops(input: String): String? {
        if (input.length > MAX_CHARS) return null
        val first = RememberTurn.sentences(input).firstOrNull() ?: return null
        val sentence = input.substring(first.range.first, first.range.last + 1)
        val lead = RouterLeads.strip(first.text).text
        if (!RememberTurn.isRememberHead(lead) || !RouterClauses.isExplicitSave(lead)) return null
        val head = HEAD_RE.find(sentence) ?: return null
        val starts = WORD_RE.findAll(sentence, head.range.last + 1).map { it.range.first }.toList()

        fun stopAt(until: Int, from: Int = head.range.last + 1, startsSentence: (String, Boolean) -> Boolean): Int? = starts.firstOrNull { at ->
            if (at <= from || at >= until) return@firstOrNull false
            val fact = sentence.substring(from, at).trim()
            startsSentence(sentence.substring(at, until).trim(), fact.endsWith(",")) && isWholeFact(fact)
        }
        fun startsNew(rest: String, afterComma: Boolean) = QUESTION_RE.containsMatchIn(rest) || HELP_RE.matches(rest) || EmergencyCall.startsWithDanger(rest) ||
            EmergencyCall.askedIn(rest) != null || (!afterComma && OWN_SENTENCE_RE.containsMatchIn(rest) && staysKept(rest))

        // "… don't save that i've fallen": the take-back, and then something else.
        val afterBack = starts.firstOrNull { at ->
            val said = sentence.substring(0, at)
            startsNew(sentence.substring(at), afterComma = false) && EXPLICIT_BACK_END_RE.containsMatchIn(said)
        }
        val back = stopAt(afterBack ?: sentence.length) { rest, _ -> RememberTurn.takeBack(rest) == "" || isCommandBack(rest) }
        // "… is 1234 i've fallen can you help": each sentence that ends here can be followed by one more.
        val next = generateSequence(stopAt(back ?: sentence.length, startsSentence = ::startsNew)) { stopAt(back ?: sentence.length, it, ::startsNew) }.take(MAX_STOPS)
        val stops = next.toList() + listOfNotNull(back, afterBack?.takeIf { back != null })
        if (stops.isEmpty()) return null
        return stops.foldRight(input) { at, text ->
            val end = first.range.first + at
            text.substring(0, end).trimEnd(' ', ',', '-', '\u2013', '\u2014') + ". " + text.substring(end)
        }
    }

    /** Cut off, "i need to call her then" would be no part of the memory any more. So only what stays in it, or tells of a danger, is cut. */
    private fun staysKept(rest: String): Boolean = RouterClauses.isStatementBesideSave(rest) || EmergencyCall.mayBeDanger(rest)

    /** "actually no", "no don't": a take-back with no verb of saving. */
    private fun isCommandBack(rest: String): Boolean =
        RememberTurn.isClearTakeBack(rest) && !RememberTurn.isBareDont(rest) && RememberTurn.commandTakeBack(rest)?.kind == RememberTurn.BackKind.PLAIN

    private val HELP_RE = Regex("(?:(?:oh|please|jandal)\\s+)*help(?:\\s+(?:me|us|please|quick|now)){0,3}[.!]*", RegexOption.IGNORE_CASE)
    private val EXPLICIT_BACK_END_RE = Regex("\\b(?:don['\u2019]?t|do not) (?:save|remember) (?:that|it|this),?\\s+$", RegexOption.IGNORE_CASE)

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

    /** A subject and a verb of its own: "i've fallen", "it's freezing", "my chest hurts". Not "that's …", which goes on about the thing. */
    private val OWN_SENTENCE_RE = Regex(
        "^$LEAD(?:(?:i|we|he|she|they|it|there)['\u2019](?:m|ve|s|re)|im|ive|hes|shes|theyre|theres" +
            "|(?:i|we|he|she|they|it|there)\\s+(?:am|is|are|was|were|has|have|had|can|can${AP}t|cannot|needs?|feels?|think|lives?|works?|likes?|loves?|hates?|prefers?|fell|just|got)" +
            "|(?:my|our)\\s+(?:[^\\s,]+\\s+){1,3}?(?:is|are|has|have|hurts?|won${AP}t))\\s+\\S|^$LEAD(?:my|our)\\s+(?:[^\\s,]+\\s+){1,3}?hurts?\\b",
        RegexOption.IGNORE_CASE,
    )
}
