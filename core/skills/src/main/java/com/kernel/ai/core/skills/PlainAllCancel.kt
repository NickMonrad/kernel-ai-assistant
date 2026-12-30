package com.kernel.ai.core.skills

/**
 * #3157 — the one check for a plain "all / every / both" cancel of alarms or timers. The router's veto and the model's
 * `all` both use it, so they cannot drift apart.
 *
 * A plain cancel is a command for every alarm or timer, with nothing limiting it: "cancel all my alarms", "turn off every
 * timer", "delete all my alarms. Yes.". After the quantifier, only "single / of / my / the / our / these / those", then the
 * noun, an optional "off", then a closer ("please", "now", "thanks") or a reason ("I'm awake", "it's a holiday").
 * Anything else falls through to the model: a limit ("except the gym alarm"), a day, a label, a count, a second noun.
 * A question, a negation, a how-to or a past-tense question never counts.
 */
internal object PlainAllCancel {
    /** The intents whose all, every or both form is checked. */
    val INTENTS: Set<String> = setOf("cancel_alarm", "cancel_timer", "cancel_timer_named")

    /** A cancel verb directly followed by all, every or both (group 1 is the quantifier). */
    private val VERB_QUANTIFIER_RE = Regex(
        """\b(?:cancel|delete|remove|dismiss|clear|turn|switch|stop|end|get\s+rid\s+of)\s+(?:off\s+)?(all|every|both)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val QUANTIFIER_RE = Regex("""\b(all|every|both)\b""", RegexOption.IGNORE_CASE)

    /** The whole noun phrase, from the quantifier to the end of its sentence. */
    private val SHAPE_RE = Regex(
        """(?:all|every|both)\s+(?:single\s+)?(?:of\s+)?(?:(?:my|the|our|these|those)\s+)?(?:alarms?|timers?|countdowns?)(?:\s+off)?""" +
            """(?:\s*,?\s*(?:please|now|right\s+now|thanks|thank\s+you|for\s+me|jandal)\b)*""" +
            """(?:\s*,?\s*(?:i['’]?m|it['’]?s|i\s+don['’]?t|i\s+have|i\s+need|i\s+am|we['’]?re|i['’]?ve|i\s+got|i\s+won['’]?t|i\s+still|i['’]?d)\b.*)?""" +
            """\s*[.!?]*\s*""",
        RegexOption.IGNORE_CASE,
    )

    private val SENTENCE_END_RE = Regex("""[.!?](?=\s|$)""")

    /** "and call Mum" after the noun is a second command, not part of the noun phrase: the all ends before it. */
    private val SEPARATE_COMMAND_RE = Regex(
        """[\s,]+(?:and|then|also|plus)\s+(?:please\s+)?(?:call|text|message|email|set|add|remind|play|open|turn|start|stop|""" +
            """cancel|create|send|navigate|tell|show|check|delete|remove|dismiss|clear|book|schedule|find|search|make|take|put|""" +
            """save|remember|note|read|skip|pause|resume|mute|enable|disable|switch|toggle|list|go|lower|raise|dim)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Before the verb in the same clause: how-to, a way to, a hypothetical, or someone else's request. */
    private val LEAD_REJECT_RE = Regex(
        """\b(?:how\s+to|a\s+way\s+to|does\s+(?:that|it|this|silent)|will\s+(?:that|it|this)|are\s+you\s+going\s+to|""" +
            """asked\s+you\s+to|told\s+you\s+to|didn['’]t\s+(?:ask|say|mean|want)\b|did\s+you\s+say|were\s+you|""" +
            """you\s+were\s+supposed|supposed\s+to|are\s+you\s+able|is\s+there|is\s+it\s+possible)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Before the verb in the same clause: a negation or a question ("don't", "how do I", "can I"). */
    private val NEGATION_OR_QUESTION_LEAD_RE = Regex(
        """\b(?:no\b(?!-)|not|never|without|don'?t|doesn'?t|do\s+not|does\s+not|can'?t|cannot|won'?t|will\s+not|why|what|""" +
            """how\s+(?:do|can|should|would)\s+i|(?:should|can|could|would|do)\s+i)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** At the start of the input: "did you cancel …", with optional hey / ok / so and just / already / actually. */
    private val PAST_QUESTION_RE = Regex(
        """^\s*(?:(?:hey|ok|so|and|jandal)[\s,]+)*(?:did|didn['’]t)\s+you\s+(?:(?:just|already|actually|remember\s+to)\s+)*""" +
            """(?:cancel|delete|remove|dismiss|clear|turn|switch|stop|end|get\s+rid\s+of)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** After the sentence: a correction that takes back the all ("Actually just the next one"). */
    private val CORRECTION_RE = Regex(
        """\b(?:actually,?\s+(?:just|only)|instead|rather\s+than|just\s+the\s+(?:next|first|last|one)|only\s+the|no,?\s+just|except)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** True when the quantifier at [quantifierStart] in [input] starts a plain all, every or both cancel. */
    fun acceptsAt(input: String, quantifierStart: Int): Boolean {
        val clauseBefore = input.substring(0, quantifierStart).takeLastWhile { it !in ".!?,;:" }
        if (LEAD_REJECT_RE.containsMatchIn(clauseBefore) || NEGATION_OR_QUESTION_LEAD_RE.containsMatchIn(clauseBefore)) {
            return false
        }
        if (PAST_QUESTION_RE.containsMatchIn(input)) return false
        val rest = input.substring(quantifierStart)
        val sentenceEnd = SENTENCE_END_RE.find(rest)?.range?.first ?: rest.length
        val commandEnd = SEPARATE_COMMAND_RE.find(rest)?.range?.first ?: rest.length
        val end = minOf(sentenceEnd, commandEnd)
        if (!SHAPE_RE.matches(rest.substring(0, end).trim())) return false
        return !CORRECTION_RE.containsMatchIn(rest.substring(sentenceEnd))
    }

    /**
     * The router's veto for an alarm or timer cancel whose match spans [matchStart] until [matchEnd]. True means the
     * whole route falls through. A cancel with no quantifier is vetoed only by a past-tense question.
     */
    fun vetoes(input: String, matchStart: Int, matchEnd: Int): Boolean {
        if (PAST_QUESTION_RE.containsMatchIn(input)) return true
        val quantifier = QUANTIFIER_RE.find(input, matchStart)?.takeIf { it.range.first < matchEnd } ?: return false
        return !acceptsAt(input, quantifier.range.first)
    }

    /** True when a correction follows a plain all in [input]: the whole request then falls through. */
    fun correctedAfterAll(input: String): Boolean {
        val verb = VERB_QUANTIFIER_RE.find(input) ?: return false
        val rest = input.substring(verb.groups[1]!!.range.first)
        val end = SENTENCE_END_RE.find(rest)?.range?.first ?: return false
        return CORRECTION_RE.containsMatchIn(rest.substring(end))
    }

    /**
     * The model's `all` is honoured only when the user's own message is a plain all cancel: a cancel verb, then all, every
     * or both, then the noun, with nothing that limits it.
     */
    fun plainAllRequest(userMessage: String?): Boolean {
        val message = userMessage ?: return false
        val verb = VERB_QUANTIFIER_RE.find(message) ?: return false
        return acceptsAt(message, verb.groups[1]!!.range.first) && !correctedAfterAll(message)
    }
}
