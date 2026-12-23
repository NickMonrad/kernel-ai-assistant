package com.kernel.ai.core.skills

/**
 * Issue #3053: a model call to create a calendar event runs only when the user asked for one.
 *
 * A plain statement with a day or time ("I start a late shift on Mondays") must not make the model save an event with
 * invented times. The rule reads the user's turn, the turn before it, and Jandal's reply before that. It is applied to
 * every model create (tool call or text tool call) through [KernelAIToolSet]; the router's own calendar intents never
 * pass through it.
 *
 * All patterns are ICU-safe: no lookbehind, no JVM-only flags, no nested repeats.
 */
object CalendarEventRequest {

    /** The tool result the model gets when a create is refused. Nothing is created. Never claims success. */
    const val REFUSAL =
        "The user did not ask for a calendar event, so nothing was added. Answer the user's message normally. " +
            "You may offer to add it to their calendar, but do not say that it was added."

    /** Shown when a create was refused and the model wrote no reply, or claimed the change was made. */
    const val FALLBACK_REPLY = "I haven't added anything to your calendar. Do you want me to?"

    /**
     * Whether the user asked for a calendar event this turn.
     *  - a create command (add, put, chuck, pop, stick, book, schedule, block off or out, set up, make, create, slot, note,
     *    "need a calendar event") in a clause, with a calendar word or a day or time in the turn, and the clause not negated,
     *    not reported speech and not an information question;
     *  - or a non-negated reply when the turn before was such a request;
     *  - or a non-negated reply when Jandal's last reply asked or offered something about a calendar, event, appointment,
     *    schedule, or a date and time.
     * A null user text (no turn in progress) never asks.
     */
    internal fun userAsksForCalendarEvent(
        userText: String?,
        previousUserText: String?,
        previousAssistantReply: String?,
    ): Boolean {
        val text = normalize(userText ?: return false)
        if (text.isBlank()) return false
        if (createRequestTurn(text)) return true
        if (NEGATION.containsMatchIn(text)) return false
        if (previousUserText != null && createRequestTurn(normalize(previousUserText))) return true
        return calendarOfferReply(previousAssistantReply)
    }

    /** True when a model reply says a calendar change was made. Such a reply is replaced after a refusal (#3053). */
    fun claimsCalendarChange(reply: String): Boolean {
        val text = normalize(reply)
        if (OFFER.containsMatchIn(text)) return false
        return CHANGE_CLAIM.containsMatchIn(text)
    }

    private fun createRequestTurn(text: String): Boolean {
        if (!CALENDAR_WORD.containsMatchIn(text) && !TIME_CUE.containsMatchIn(text)) return false
        return splitClauses(text).any { clause ->
            COMMAND.containsMatchIn(clause) &&
                !NEGATION.containsMatchIn(clause) &&
                !REPORTED_SPEECH.containsMatchIn(clause) &&
                !INFO_QUESTION.containsMatchIn(clause)
        }
    }

    private fun calendarOfferReply(previousAssistantReply: String?): Boolean {
        val previous = previousAssistantReply?.let { normalize(it) } ?: return false
        return OFFER.containsMatchIn(previous) && ASSISTANT_TOPIC.containsMatchIn(previous)
    }

    private val COMMAND = Regex(
        """\b(?:add|put|chuck|pop|stick|book|schedule|block off|block out|set up|make|create|slot|note|pencil in)\b|""" +
            """\bneed a calendar event\b|\blike to schedule\b""",
    )
    private val CALENDAR_WORD = Regex("""\b(?:calendar|diary|appointments?|events?|meetings?)\b""")
    private val TIME_CUE = Regex(
        """\b(?:today|tonight|tomorrow|yesterday|monday|tuesday|wednesday|thursday|friday|saturday|sunday|""" +
            """next week|this week|weekend|morning|afternoon|evening|arvo|noon|midnight|o'clock)\b|""" +
            """\b\d{1,2}(?::\d{2})?\s?(?:am|pm)\b|\b(?:at|on) \d{1,2}\b|\b\d{1,2}:\d{2}\b|""" +
            """\b\d{1,2}(?:st|nd|rd|th)\b|""" +
            """\b(?:january|february|march|april|june|july|august|september|october|november|december|""" +
            """jan|feb|mar|apr|jun|jul|aug|sep|sept|oct|nov|dec)\b""",
    )
    private val REPORTED_SPEECH = Regex(
        """\b(?:said|says|say|told|tells|tell|asked|asks|ask|reckon|reckons|thinks|suggested|suggests|mentioned|mentions)\b""",
    )
    private val INFO_QUESTION = Regex(
        """^(?:what|when|where|which|who|how|is there|are there|do i have|have i got|is it|""" +
            """can you (?:see|tell|show|check|read)|could you (?:see|tell|show|check|read)|can i see|could i see)\b""",
    )
    private val NEGATION = Regex(
        """\b(?:don't|dont|do not|never|shouldn't|should not|won't|wont|can't|cant|not|no|nope|nah|no need)\b""",
    )
    // Jandal asked or offered something: a question, or an offer phrase.
    private val OFFER = Regex(
        """\?|\b(?:want me to|shall i|should i|would you like|do you want|i can (?:add|put|pop|book|schedule|save))\b""",
    )
    // What Jandal's question or offer is about: a calendar, or the date and time that an event needs.
    private val ASSISTANT_TOPIC = Regex(
        """\b(?:calendar|diary|appointments?|events?|meetings?|schedule|scheduled|booking|bookings|reminder)\b|""" +
            """\b(?:when|what time|what day|which day|what date)\b""",
    )
    // A reply that says a calendar change was made: "added to your calendar", "I've booked it", "it's in your diary".
    private val CHANGE_CLAIM = Regex(
        """\b(?:i(?:'ve| have)? (?:added|booked|scheduled|saved|created|put it|popped it|set up)|""" +
            """(?:added|booked|scheduled|saved) (?:it|that|this|to your|to my|in your|in my)|""" +
            """(?:in|to|on) (?:your|my) (?:calendar|diary)|it's (?:in|on) your (?:calendar|diary))\b""",
    )

    private fun normalize(text: String): String =
        text.lowercase().replace('\u2019', '\'').replace('\u2018', '\'').replace(Regex("\\s+"), " ").trim()

    private fun splitClauses(text: String): List<String> =
        text.split(CLAUSE_BREAK).map { it.trim() }.filter { it.isNotEmpty() }

    private val CLAUSE_BREAK = Regex("""[.!?;,:]+|\s(?:and then|then)\s""")
}
