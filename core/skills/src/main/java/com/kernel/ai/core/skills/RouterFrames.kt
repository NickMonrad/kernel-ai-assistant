package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame

/**
 * ADR-0023 frames 2 to 4 (#2634): negation, statement and question. A clause that a frame owns is talked about, not
 * asked for, so the router never runs a command from it. The frame hands the turn to the model.
 *
 * Every check reads the lead-stripped clause. A leading adjunct (a time or a day: "tomorrow", "at 5pm", "on Friday",
 * "after lunch") may sit before the frame head, so the head is checked after it. The checks are regex only: a frame
 * never calls the classifier, and it never sees the text it frames.
 */
internal object RouterFrames {

    /** A leading time or day adjunct, with its separator. One match takes one adjunct; the caller strips in a loop. */
    private val ADJUNCT_RE = Regex(
        """^(?:tonight|today|tomorrow|this\s+(?:morning|afternoon|evening|arvo)|in\s+the\s+(?:morning|afternoon|evening|arvo)""" +
            """|on\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)""" +
            """|(?:next|this)\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|week|weekend)""" +
            """|after\s+(?:lunch|dinner|breakfast|work|school|tea|arvo)""" +
            """|at\s+(?:noon|midnight)|at\s+\d{1,2}(?::\d{2})?(?:\s*[ap]\.?m\b\.?)?|\d{1,2}(?::\d{2})?\s*[ap]\.?m\b\.?)(?:,\s*|\s+)""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Frame 2. A negated command at the head of the clause. Moved from QuickIntentRouter (#2566). The subject may come
     * before the negation; a negation after a content verb is not a head. "don't forget" and "don't let me forget" are
     * not negations, because "forget" is not a command verb here.
     */
    private val NEGATED_COMMAND_HEAD_RE = Regex(
        """^(?:(?:so|but|oh|um|well|and|no|nah|ok|okay|hey|please)[,]?\s+)?(?:(?:why|how\s+come)\s+(?:you\s+)?(?:(?:didn|won|can|haven|hasn|wouldn|couldn)['’]?t|did\s+not|will\s+not|can\s+not|could\s+not|would\s+not|have\s+not|has\s+not)\s+(?:you\s+)?|(?:(?:i|you|it|we|he|she|they|jandal)\s+)?(?:(?:still|just)\s+)?(?:can['’]?t|can\s+not|cannot|won['’]?t|didn['’]?t|did\s+not|doesn['’]?t|does\s+not|don['’]?t|do\s+not|isn['’]?t|is\s+not|aren['’]?t|are\s+not|wasn['’]?t|was\s+not|shouldn['’]?t|wouldn['’]?t|couldn['’]?t|haven['’]?t|hasn['’]?t|have\s+not|has\s+not|never|not|(?:it|you|we|they)['’]?s\s+not|(?:you|we|they)['’]?re\s+not|i['’]?m\s+not|i['’]?ve\s+not|you['’]?ve\s+not)\s+(?:(?:just|also|even|really|actually|ever|yet|be|have|been)\s+|(?:want|wanted|need|needed)\s+(?:(?:you|me|us)\s+)?to\s+)*)""" +
            """(?:set|sets|setting|create|created|creating|add|added|adding|make|made|making|start|started|starting|schedule|scheduled|scheduling|book|booked|booking|remind|reminded|reminding|reminds|cancel|cancels|cancelled|canceled|cancelling|canceling|delete|deleted|deleting|remove|removed|removing|clear|cleared|clearing|dismiss|dismissed|dismissing|stop|stopped|stopping|turn|turned|turning|switch|switched|switching|enable|enabled|enabling|disable|disabled|disabling|text|texted|texting|send|sent|sending|call|called|calling|ring|ringing|dial|dialed|dialled|dialing|dialling|play|played|playing|open|opened|opening|save|saved|saving|note|noted|noting|log|logged|logging|remember|remembered|remembering)\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Frame 3. A first-person statement that a clock command already happened ("I set an alarm for 7", "I already
     * stopped the timer") or a statement about a clock that is set ("my alarm is set for 7"). Only clock nouns count, so
     * a past-tense list or message request is left to the router.
     */
    private val PAST_CLOCK_STATEMENT_RE = Regex(
        """^(?:(?:i|we)(?:['’]ve|\s+have|\s+had)?\s+(?:(?:already|just|also|now|finally|did)\s+)*""" +
            """(?:set|cancell?ed|stopped|deleted|removed|dismissed|cleared|turned\s+off|switched\s+off|started|ended|paused|reset|silenced)""" +
            """\s+(?:\S+\s+){0,6}?(?:alarms?|timers?|countdowns?|reminders?)\b""" +
            """|my\s+(?:alarm|timer|reminder|countdown)s?\s+(?:is|are|was|were|has\s+been|have\s+been)\b)""",
        RegexOption.IGNORE_CASE,
    )

    /** Frame 3 (D7). "I need to", "I have to" and "I've got to" before a clause that the frame reads for `set_alarm` or `set_timer`. */
    private val NEED_TO_HEAD_RE = Regex(
        """^(?:i\s+(?:need|have)\s+to|i['’]ve\s+got\s+to)\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** Frame 4. A question about acting: "should I", "did I", "how do I", "what happens if I", "can I" before a command verb. */
    private val QUESTION_ABOUT_ACTING_RE = Regex(
        """^(?:should|shall|do|did|can|could|would|will|how\s+(?:do|should|can|would)|what\s+happens\s+if|what\s+if)\s+(?:i|we)\s+""" +
            """(?:(?:just|also|really|ever|now|still|even|actually)\s+)*""" +
            """(?:set|setting|cancel|cancelling|stop|stopping|delete|remove|clear|dismiss|add|create|make|start|book|schedule|remind|text|send|call|play|turn|switch|enable|disable|save|note|write|reset|pause|end|ring|dial|message|email|open|get\s+rid)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** The clause with its leading adjunct removed, for the head checks. */
    fun withoutAdjunct(clause: String): String {
        val text = clause.trim()
        val match = ADJUNCT_RE.find(text) ?: return text
        return text.substring(match.range.last + 1).trim()
    }

    /** Frame 3 (D7): the payload's own first token is a clock verb, so its set_alarm or set_timer match starts at its start. */
    private val CLOCK_PAYLOAD_HEAD_RE = Regex(
        """^(?:set|sets|setting|create|make|add|book|schedule|start|wake)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** True when [payload] (frame 3, D7) starts with a clock verb, so a clock match begins at its first token. */
    fun startsWithClockVerb(payload: String): Boolean = CLOCK_PAYLOAD_HEAD_RE.containsMatchIn(payload.trim())

    /** The frame that owns [clause], or null when no frame 2 to 4 applies. Regex only; the classifier never sees [clause]. */
    fun frameOf(clause: String, politeQuestion: Boolean): FallThroughFrame? {
        val head = withoutAdjunct(clause)
        if (!politeQuestion && NEGATED_COMMAND_HEAD_RE.containsMatchIn(head)) return FallThroughFrame.Negation
        if (PAST_CLOCK_STATEMENT_RE.containsMatchIn(head)) return FallThroughFrame.Statement
        if (QUESTION_ABOUT_ACTING_RE.containsMatchIn(head)) return FallThroughFrame.Question
        return null
    }

    /**
     * The clause after "I need to" / "I have to" / "I've got to" (frame 3, D7), or null when [clause] has no such head.
     * The caller decides whether that clause is a direct request.
     */
    fun needToRemainder(clause: String): String? = NEED_TO_HEAD_RE.matchEntire(withoutAdjunct(clause))?.groupValues?.get(1)?.trim()
}
