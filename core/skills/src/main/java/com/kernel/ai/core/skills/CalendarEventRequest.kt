package com.kernel.ai.core.skills

/**
 * Issue #3053: a model call to create a calendar event runs only when the user asked for one.
 *
 * A plain statement with a day or time ("I start a late shift on Mondays") must not make the model save an event with
 * invented times. The rule reads the user's own turn (and, for a yes, Jandal's offer in the turn before). It is applied
 * to model tool calls only, in [KernelAIToolSet.runIntent]; the router's own calendar intents never pass through it.
 *
 * All patterns are ICU-safe: no lookbehind, no JVM-only flags, no nested repeats.
 */
object CalendarEventRequest {

    /** The tool result the model gets when a create is refused. Nothing is created. Never claims success. */
    const val REFUSAL =
        "The user did not ask for a calendar event, so nothing was added. Answer the user's message normally. " +
            "You may offer to add it to their calendar, but do not say that it was added."

    /** The user's turn asks for a calendar event. Null user text (no turn in progress) never asks. */
    internal fun userAsksForCalendarEvent(userText: String?, previousAssistantReply: String?): Boolean {
        val text = normalize(userText ?: return false)
        if (text.isBlank()) return false
        if (isAffirmativeToCalendarOffer(text, previousAssistantReply)) return true
        if (splitClauses(text).any { isCreateRequestClause(it) }) return true
        return isCalendarRequestSentence(text)
    }

    // A request prefix before the verb: fillers, "please", "can you", "I need you to", "let's", an optional adverb.
    private const val REQUEST_PREFIX =
        "(?:(?:ok|okay|so|and|then|also|hey|jandal|right)[ ,]+)*" +
            "(?:(?:please|pls|plz)[ ,]+)?" +
            "(?:(?:can|could|would|will) you (?:please )?|i need you to |i want you to |i'd like you to |" +
            "i would like you to |let's |lets |go ahead and )?" +
            "(?:(?:just|quickly|possibly) )?"

    private const val CREATE_VERB = "(?:put|add|create|make|set up|setup|pop|stick|slot)"
    private const val BOOKING_VERB = "(?:book|schedule|pencil in|block out)"

    private val CREATE_CLAUSE = Regex("""^$REQUEST_PREFIX$CREATE_VERB\b""")
    private val BOOKING_CLAUSE = Regex("""^$REQUEST_PREFIX$BOOKING_VERB\b""")

    private val CALENDAR_NOUN = Regex("""\b(?:calendar|diary|appointments?|events?|meetings?)\b""")
    private val LIST_NOUN = Regex("""\b(?:list|lists|shopping|grocery|groceries|todo|to-do|notes?|reminders?|alarms?|timers?|tasks?)\b""")
    private val TIME_CUE = Regex(
        """\b(?:today|tonight|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday|next week|this week|""" +
            """noon|midnight|o'clock)\b|\b\d{1,2}(?::\d{2})?\s?(?:am|pm)\b|\b(?:at|on) \d{1,2}\b|\b\d{1,2}:\d{2}\b""",
    )

    // Words that make a clause a request to Jandal, for a sentence that names a calendar but has no create verb.
    private val REQUEST_WORD = Regex(
        """\b(?:please|pls|plz|can you|could you|would you|will you|i need you to|i want you to|i'd like you to|""" +
            """i would like you to|jandal)\b""",
    )
    private val CREATE_ANYWHERE = Regex("""\b(?:put|add|book|schedule|create|make|set up|pencil in|block out|pop|stick|slot)\b""")
    // A read, not a create: "show my calendar", "what's on my diary". A create verb in the same sentence overrides it.
    private val READ_CUE = Regex("""\b(?:show|tell|read|list|check|what|what's|whats|when|which|anything|how|remind|""" +
        """do i have|have i got|is there|are there)\b""")
    private val NEGATION = Regex("""\b(?:don't|dont|do not|never|shouldn't|should not|not|no need|no)\b""")

    // Jandal asked or offered to add a calendar event in the turn before.
    private val OFFER_IN_REPLY = Regex(
        """\?|\b(?:want me to|shall i|should i|would you like|do you want|i can (?:add|put|pop|book|schedule|save))\b""",
    )
    private val AFFIRMATIVE = Regex(
        """(?:yes|yeah|yep|yup|sure|ok|okay|please|go on|go ahead|do it|absolutely|definitely)""" +
            """(?:[ ,.!]+(?:please|do it|go on|go ahead|thanks|thank you|now|pls))*[ ,.!]*""",
    )

    private val CLAUSE_BREAK = Regex("""[.!?;,:]+|\s(?:and then|then)\s""")

    private fun normalize(text: String): String =
        text.lowercase().replace('\u2019', '\'').replace('\u2018', '\'').replace(Regex("\\s+"), " ").trim()

    private fun splitClauses(text: String): List<String> =
        text.split(CLAUSE_BREAK).map { it.trim() }.filter { it.isNotEmpty() }

    /** A clause that starts with a create or booking verb, and names a calendar, a time, and no list. */
    private fun isCreateRequestClause(clause: String): Boolean {
        val booking = BOOKING_CLAUSE.containsMatchIn(clause)
        if (!booking && !CREATE_CLAUSE.containsMatchIn(clause)) return false
        if (CALENDAR_NOUN.containsMatchIn(clause)) return true
        if (LIST_NOUN.containsMatchIn(clause)) return false
        return booking || TIME_CUE.containsMatchIn(clause)
    }

    /** A sentence that names a calendar and asks Jandal for it ("can you ..."), with no negation and no read request. */
    private fun isCalendarRequestSentence(text: String): Boolean {
        if (!CALENDAR_NOUN.containsMatchIn(text)) return false
        val asksForIt = REQUEST_WORD.containsMatchIn(text) ||
            CREATE_CLAUSE.containsMatchIn(text) || BOOKING_CLAUSE.containsMatchIn(text)
        if (!asksForIt || NEGATION.containsMatchIn(text)) return false
        return !READ_CUE.containsMatchIn(text) || CREATE_ANYWHERE.containsMatchIn(text)
    }

    /** A yes, sure or go on, after Jandal asked or offered to add something to a calendar in the turn before. */
    private fun isAffirmativeToCalendarOffer(text: String, previousAssistantReply: String?): Boolean {
        val previous = previousAssistantReply?.let { normalize(it) } ?: return false
        if (!CALENDAR_NOUN.containsMatchIn(previous) || !OFFER_IN_REPLY.containsMatchIn(previous)) return false
        return AFFIRMATIVE.matchEntire(text) != null
    }
}
