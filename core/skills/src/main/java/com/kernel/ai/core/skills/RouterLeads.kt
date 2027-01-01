package com.kernel.ai.core.skills

/**
 * ADR-0023 step 1 (#2632): the lead step. It strips the app-name lead, greetings, fillers and polite words from the
 * front of the input, and trailing filler and sign-offs from its end (#2652, `pattern:signoff`). Shared by the
 * router's `route()` and by feature/chat, so every caller strips the same words.
 */
object RouterLeads {

    /**
     * The one politeness word list (#2788). The lead, the trailing step and the anaphoric per-item tails all derive from
     * it, so they cannot drift. AnaphoricListAddResolver strips these per item.
     */
    val POLITE_TAIL_WORDS: List<String> = listOf("please", "pls", "thanks", "thank you")

    /** Sign-offs that are politeness too: stripped at the end of a command's valued copy, not per list item. */
    private val POLITE_SIGN_OFF_WORDS: List<String> = listOf("cheers", "ta")

    /** A regex alternation of [words]; a space in a word matches any run of whitespace. Longest first. */
    private fun politeAlternation(words: List<String>): String =
        words.sortedByDescending { it.length }.joinToString("|") { it.replace(" ", """\s+""") }

    /** [text] with its leads removed. [politeQuestion] is true when a "can / could / would you" or "can't you" lead was removed. */
    data class Result(val text: String, val politeQuestion: Boolean)

    /** #2551 — the app-name lead ("Jandal, ", "Hey Jandal, ", "Hey, Jandal, ", "jandal "). A bare "list" after the name is not a lead. */
    private val WAKE_LEAD_RE = Regex(
        """^(?:hey[,\s]++)?jandal(?:,\s*+|\s++(?!list\b))""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * #3359: a greeting ends with a comma, a full stop or an exclamation mark ("Good morning. Set an alarm", "Kia ora! Remind me")
     * or with a space. Without the stop the greeting was read as a clause of its own. A greeting on its own keeps its stop (see [strip]).
     * "Good night" is a greeting only before a comma, a stop, a bang or "Jandal": "Good night mode on" is a device, not a greeting.
     */
    private val GREETING_RE = Regex(
        """^(?:kia\s+ora|m[oō]+rena|t[eē]n[aā]\s+koe|good\s+(?:morning|afternoon|evening)|good\s+night(?=[,.!]|\s+jandal\b)|hello|hi|g['’]?day|gidday)(?:,\s*|[.!]+\s+|\s+)""",
        RegexOption.IGNORE_CASE,
    )

    /** "By the way, call me Nick" tells a name. Without the lead it would be a phone call, so the lead stays and the model answers. */
    private val FILLER_RE = Regex(
        """^(?:um|ok|so|right|oh|by\s+the\s+way(?!,?\s+(?:(?:please|just|(?:can|could|would)\s+you)\s+)*call\s+me\b))(?:,\s*|\s+)""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * "I want to" and "I'd like to" are politeness. "I need to", "I have to" and "I've got to" are not leads: they go to
     * frame 3 (ADR-0023, D7), where the payload runs unless it is a cancel or stop of an alarm or timer, or a HIGH intent.
     */
    private val POLITE_RE = Regex(
        """^(?:please|hey(?:\s+jandal)?|(?:i\s+)?want\s+to|i\s+would\s+like\s+to|i['’]d\s+like\s+to|(?:can|could|would)\s+you|(?:can['’]?t|couldn['’]?t|won['’]?t)\s+you(?:\s+just)?)(?:,\s*|\s+)""",
        RegexOption.IGNORE_CASE,
    )

    private val POLITE_QUESTION_LEAD_RE = Regex(
        """^(?:can|could|would|can['’]?t|couldn['’]?t|won['’]?t)\s+you""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Trailing true sign-offs only: cheers, ta, thanks, thank you, eh, mate (#2652, round 2). Not "sorry", "all good", "cuz",
     * "bro" or the fillers, which can be content ("note I'm so sorry"). At the end of the text, followed only by punctuation.
     * The multi-word forms come first so the leftmost match takes the whole phrase ("cheers mate").
     */
    private val TRAILING_SIGN_OFF_RE = Regex(
        """(?:^|[\s,])(?:thanks\s+heaps|cheers\s+mate|ta\s+mate|thank\s+you|cheers|ta|eh|mate|thanks|chur|ka\s+pai|or\s+what|then|um|please)[\s,.!?;]*$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Trailing politeness only: "please", "pls", "thanks", "thank you", "cheers", "ta". The valued copy of a route
     * strips these (see [stripTrailingPolite]); other sign-offs ("sorry", "mate") stay, as they can be content.
     */
    private val TRAILING_POLITE_RE = Regex(
        """(?:^|[\s,])(?:${politeAlternation(POLITE_TAIL_WORDS + POLITE_SIGN_OFF_WORDS)})[\s,.!?;]*$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Leading thanks with a comma or "and" after it: "thanks, now set an alarm for 7", "thank you, and add eggs too".
     * "thanks Jandal" and a bare "thank you" are not leads: they fall through as typed.
     */
    private val THANKS_LEAD_RE = Regex(
        """^(?:${politeAlternation(POLITE_TAIL_WORDS.filter { it.startsWith("thank") })})(?:,\s*(?:and\s+)?|\s+and\s+)""",
        RegexOption.IGNORE_CASE,
    )

    private val WHITESPACE_RE = Regex("""\s+""")

    /**
     * A sign-off word that follows one of these is content, not a sign-off: "for my mate", "my dog is called Mate",
     * "play thanks", "turn on Mate", "I said sorry". The guard keeps the word in the matching copy as well.
     */
    private val BINDING_WORDS = setOf(
        "my", "for", "the", "nah", "is", "was", "are", "am", "be", "called", "named", "album", "song", "track", "single", "playlist", "say", "says", "said", "saying",
        "call", "ring", "phone", "text", "play", "to", "a", "an", "of", "with", "and", "your", "his", "her", "our",
        "by", "from", "in", "open",
        "their", "i'm", "i’m",
    )

    /** "turn on Mate" and "turn off Mate": the word after on/off is bound when a turn verb precedes it. */
    private val TURN_TOGGLE_WORDS = setOf("on", "off")

    /** Inside a message body, nothing trailing is a sign-off: "send a message saying thanks", "tell Sam sorry". */
    private val MESSAGE_BODY_RE = Regex("""\b(?:saying|says|say|message|tell)\b""", RegexOption.IGNORE_CASE)

    /** The app-name lead only. Public for feature/chat and the golden harness (#2551, #2574). */
    fun stripWake(input: String): String = WAKE_LEAD_RE.replace(input.trim(), "")

    /**
     * Bounded so a long run of lead words ("ok ok ok ...") cannot turn into a command: 16 steps is far more than real
     * speech needs.
     */
    private const val MAX_LEAD_STEPS = 16

    /** The lead step: wake lead, then greetings, fillers and polite words, looping until nothing more is removed. */
    fun strip(input: String): Result {
        var current = stripWake(input)
        var polite = false
        for (step in 0 until MAX_LEAD_STEPS) {
            val match = listOf(GREETING_RE, FILLER_RE, POLITE_RE, THANKS_LEAD_RE)
                .firstNotNullOfOrNull { regex -> regex.find(current) }
                ?: break
            val rest = current.substring(match.value.length).trim()
            // A lead on its own is not stripped to nothing: the text falls through to the model as typed.
            if (rest.isEmpty()) break
            if (POLITE_QUESTION_LEAD_RE.containsMatchIn(match.value)) polite = true
            current = stripWake(rest)
        }
        return Result(text = current, politeQuestion = polite)
    }

    /**
     * Removes trailing sign-offs and fillers, repeatedly ("ta, cheers" takes two passes). A word bound by one of
     * [BINDING_WORDS], or inside a message body, is content and is kept. Text with no sign-off is returned unchanged,
     * punctuation included ("p.m." and a closing "?" stay). If stripping would leave nothing, [text] is returned
     * unchanged, so a bare "ta" still reaches the router.
     */
    fun stripTrailingSignOffs(text: String): String = stripTrailing(text, TRAILING_SIGN_OFF_RE)

    /**
     * The full catalogue list for a slot value that is not dictation: a device, a location and an alarm or timer label
     * (pattern:slot_boundary, #2652 round 3). "turn on the garage lights yeah" is "garage lights". Dictated items and
     * note or memory content use [stripTrailingSignOffs] or nothing, never this list.
     */
    private val SLOT_BOUNDARY_SIGN_OFF_RE = Regex(
        """(?:^|[\s,])(?:thanks\s+heaps|cheers\s+mate|ta\s+mate|sweet\s+as|no\s+worries|all\s+good|ka\s+pai|or\s+what|chur|thank\s+you|cheers|ta|eh|yeah|mate|thanks|sorry|bro|cuz|aye|kapai|please|um|then)[\s,.!?;]*$""",
        RegexOption.IGNORE_CASE,
    )

    fun stripSlotBoundarySignOffs(text: String): String = stripTrailing(text, SLOT_BOUNDARY_SIGN_OFF_RE)

    /**
     * Removes trailing politeness only ([TRAILING_POLITE_RE]), with the same binding and message-body guards as
     * [stripTrailingSignOffs]. The router's valued copy uses it, so "add milk to shopping list thanks" keeps its list
     * add and "what's the weather, thank you" its weather route.
     */
    fun stripTrailingPolite(text: String): String = stripTrailing(text, TRAILING_POLITE_RE)

    /**
     * #2831: whitespace directly before the final sentence punctuation is not part of the words. "add milk to my shopping list ."
     * is "add milk to my shopping list.". Applied once, at the router's entry, so no pattern needs its own space rule. Only the
     * space goes: the words and any inner punctuation stay ("7 p.m. ." becomes "7 p.m.").
     */
    fun stripSpaceBeforeFinalPunctuation(text: String): String {
        // A linear scan, not a regex: a run of spaces before a non-punctuation end must not backtrack (#1968 style input).
        var words = text.length
        while (words > 0 && text[words - 1].isWhitespace()) words--
        var stops = words
        while (stops > 0 && text[stops - 1] in SENTENCE_PUNCTUATION) stops--
        if (stops == words) return text
        var gap = stops
        while (gap > 0 && text[gap - 1].isWhitespace()) gap--
        return text.substring(0, gap) + text.substring(stops)
    }

    private const val SENTENCE_PUNCTUATION = ".!?"

    /** With the ellipsis character, which phones type for three dots. */
    private const val CLOSING_PUNCTUATION = "$SENTENCE_PUNCTUATION\u2026"

    /**
     * #3295: [text] without its closing punctuation, or null when there is none to take off. A question mark after one word
     * ("Email?") asks about the word, so it stays, unless the request had a polite start ("can you skip?").
     */
    fun withoutClosingPunctuation(text: String, politeQuestion: Boolean): String? {
        val words = text.trimEnd { it in CLOSING_PUNCTUATION || it.isWhitespace() }
        val end = text.substring(words.length)
        if (words.isEmpty() || end.isBlank()) return null
        return words.takeUnless { '?' in end && !politeQuestion && words.none(Char::isWhitespace) }
    }

    /** An "a.m." or "p.m." keeps its full stop: that stop is part of the time. */
    private val TIME_ABBREVIATION_END_RE = Regex("""\b[ap]\.m\.$""", RegexOption.IGNORE_CASE)

    /**
     * #2831: a slot value is not a sentence, so trailing sentence punctuation is not part of it ("Christmas?" is "Christmas").
     * A value that is only punctuation is kept. A dictated payload ([PAYLOAD_SLOTS]) keeps its own punctuation.
     */
    fun stripSlotPunctuation(value: String): String {
        if (TIME_ABBREVIATION_END_RE.containsMatchIn(value.trim())) return value
        val words = value.trimEnd()
        var stops = words.length
        while (stops > 0 && words[stops - 1] in SENTENCE_PUNCTUATION) stops--
        if (stops == words.length) return value
        return words.substring(0, stops).trimEnd().ifEmpty { value }
    }

    /** Slots that hold dictated text (a message body, note or memory). Their punctuation is the user's words. */
    val PAYLOAD_SLOTS: Set<String> = setOf("content", "message", "body", "note", "subject")

    /** More than a sign-off has ("thanks heaps"), and more than the two words before it. */
    private const val SIGN_OFF_CHARS = 80

    private fun stripTrailing(text: String, signOffRe: Regex): String {
        var current = text
        // As for the leads: more sign-offs than anyone says are left in. Each step reads only the end of the text.
        repeat(MAX_LEAD_STEPS) { step ->
            val end = current.indexOfLast { !it.isWhitespace() && it !in ",.!?;" } + 1
            val match = signOffRe.find(current, maxOf(0, end - SIGN_OFF_CHARS)) ?: return current
            val before = current.substring(0, match.range.first)
            // Later steps read a part of the same words.
            if (step == 0 && MESSAGE_BODY_RE.containsMatchIn(before)) return current
            val words = before.trimEnd().takeLast(SIGN_OFF_CHARS).trim().split(WHITESPACE_RE).filter { it.isNotEmpty() }.map { it.trimEnd(',', ';').lowercase() }
            val previous = words.lastOrNull().orEmpty()
            if (previous in BINDING_WORDS) return current
            if (previous in TURN_TOGGLE_WORDS && words.getOrNull(words.size - 2) == "turn") return current
            val next = before.trimEnd(' ', '\t', ',', ';')
            if (next.isBlank()) return current
            current = next
        }
        return current
    }
}
