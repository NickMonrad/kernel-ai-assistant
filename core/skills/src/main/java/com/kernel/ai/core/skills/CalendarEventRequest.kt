package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.natives.calendarModelTime
import com.kernel.ai.core.skills.natives.resolveCalendarSchedule
import com.kernel.ai.core.skills.natives.resolveTime
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime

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

    /** The two sentences of [FALLBACK_REPLY]. The model's advice stands between them, so a "yes" is about the event (#3178). */
    const val NOT_ADDED = "I haven't added anything to your calendar."
    const val OFFER_TO_ADD = "Do you want me to?"

    /**
     * Whether the user asked for a calendar event this turn.
     *  - a create command (add, put, chuck, pop, stick, book, schedule, block off or out, set up, make, create, slot, note,
     *    reserve, whack, "need a calendar event", "keep ... free", "get ... into") in a clause, with a calendar word (calendar,
     *    diary, appointment, event, meeting) or a day or time in the turn, and the clause not negated, not reported speech,
     *    and not an information question;
     *  - or a reply that is not negated and does not decline ("maybe later") when the turn before was such a request;
     *  - or a reply that is not negated and does not decline when Jandal's last reply asked or offered something about a
     *    calendar, an event or an appointment, or asked a real date or time question ("when is it", "what day").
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
        if (NEGATION.containsMatchIn(text) || DECLINE.containsMatchIn(text) || LATER_ALONE.containsMatchIn(text)) return false
        if (previousUserText != null && createRequestTurn(normalize(previousUserText))) return true
        return calendarOfferReply(previousAssistantReply)
    }

    /**
     * #3149: the rule of [ClockRequest] for the day of an event. It runs, unless the message names exactly one day and the call has
     * another one, or the day in the message is unclear. Then the app asks, and a yes runs the held call.
     */
    internal fun decideDay(args: Map<String, String>, userText: String?, previousReply: String? = null, clock: Clock = Clock.systemDefaultZone()): ClockRequest.Decision {
        // Without a date the action itself asks for it.
        val callText = args["date"]?.ifBlank { null } ?: return ClockRequest.Decision.Run
        // The call's date can hold the time too: "tomorrow at 3pm".
        val (callDate, callTime) = resolveCalendarSchedule(callText, args["time"]?.ifBlank { null }, clock) ?: (null to null)
        // The advice between the two sentences of [FALLBACK_REPLY] ("a reminder the day before") names no day for the event.
        val offer = previousReply?.takeUnless { NOT_ADDED in it }
        val named = ClockRequest.namedDay(ClockRequest.normalize(userText.orEmpty().take(ClockRequest.MAX_READ)), offer, callDate, clock)
        val time = calendarModelTime(callTime ?: args["time"], userText)?.let { resolveTime(it) }
        val today = LocalDate.now(clock)
        val other = (named as? RequestedDay.One)?.date?.takeIf {
            it != callDate && !(it == today.plusWeeks(1) && callDate == today) && (time == null || it.atTime(time).isAfter(LocalDateTime.now(clock)))
        }
        val date = other ?: callDate?.takeIf { named == RequestedDay.Unclear } ?: return ClockRequest.Decision.Run
        val held = args + ("date" to date.toString()) + (callTime?.let { mapOf("time" to it) } ?: emptyMap())
        val timeText = time?.let { ClockRequest.timeText(it) }
        return ClockRequest.Decision.Ask(
            question = "Did you mean ${ClockRequest.dayText(date)}${timeText?.let { ", $it" }.orEmpty()}?",
            held = held,
            what = "a calendar event for ${timeText?.let { "$it on " }.orEmpty()}${ClockRequest.dayText(date)}",
        )
    }

    /**
     * True when a model reply says, in any one of its sentences, that a calendar change was made. Each sentence is checked
     * on its own: a question or an offer in a later sentence does not clear a claim before it ("I've scheduled your late
     * shift for Monday. Want a reminder?" is a claim). "Nothing on your calendar" and "I've set up your alarm" are not.
     */
    fun claimsCalendarChange(reply: String): Boolean =
        SENTENCE.findAll(normalize(reply)).map { it.value.trim() }.any { sentence ->
            !sentence.endsWith("?") && !OFFER.containsMatchIn(sentence) && !NEGATION.containsMatchIn(sentence) &&
                sentenceClaimsChange(sentence)
        }

    /** [sentence] of the model says what [FALLBACK_REPLY] says: that no event was added, or an offer to add it. */
    fun repeatsFallback(sentence: String): Boolean {
        val text = normalize(sentence)
        return (text.endsWith("?") && OFFER_LEAD.containsMatchIn(text) && (CALENDAR_WORD.containsMatchIn(text) || ADD_IT.containsMatchIn(text) || text == OFFER_TO_ADD.lowercase())) ||
            (NOT_DONE.containsMatchIn(text) && CALENDAR_WORD.containsMatchIn(text) && !text.contains(", but "))
    }

    private val OFFER_LEAD = Regex("""\b(?:want me to|shall i|should i|would you like)\b""")
    private val ADD_IT = Regex("""\badd (?:it|that|this)\b""")
    private val NOT_DONE = Regex("""\bi (?:haven't|have not|didn't|did not) (?:actually |yet )?(?:add|added|create|created|book|booked|schedule|scheduled|set|put|made)\b""")

    /** True when the reply's sentence names a change to a calendar: "I've added X to your calendar", "I've booked X". */
    private fun sentenceClaimsChange(sentence: String): Boolean =
        IN_YOUR_CALENDAR.containsMatchIn(sentence) || EVENT_MADE.containsMatchIn(sentence) ||
            (CLAIMED_CHANGE.containsMatchIn(sentence) && (CALENDAR_WORD.containsMatchIn(sentence) || CALENDAR_VERB.containsMatchIn(sentence)))

    /** True when the text speaks of a calendar, an event or an appointment (#3053: gates the calendar fallback). */
    fun mentionsCalendar(text: String?): Boolean = text != null && CALENDAR_WORD.containsMatchIn(normalize(text))

    /**
     * A statement in the model's [reply] speaks of a calendar, an event, an appointment or a booking, so a refused event is its topic (#3178).
     * An offer to add it, or the advice to add it yourself, does not count: it already says that nothing was added. It excuses only its own
     * clause: "Your appointment is set for Tuesday, and you can add a note to it" counts.
     */
    fun isTopicOf(reply: String): Boolean =
        SENTENCE.findAll(normalize(reply)).map { it.value.trim() }.any { sentence ->
            var isOffer = sentence.endsWith("?")
            val clauses = sentence.split(NEW_CLAUSE)
            clauses.withIndex().any { (at, clause) ->
                val isQuestion = sentence.endsWith("?") && at == clauses.lastIndex
                // "or add it to your calendar" goes on with the clause before it.
                isOffer = isQuestion || OFFER.containsMatchIn(clause) || ADD_IT_YOURSELF.containsMatchIn(clause) || (isOffer && !OWN_SUBJECT.containsMatchIn(clause))
                !isOffer && (CALENDAR_WORD.containsMatchIn(clause) || BOOKING.containsMatchIn(clause))
            }
        }

    /** Jandal's [previousReply] offered to add an event and [userText] agrees, so the user counts on one (#3178). */
    fun agreesToOffer(userText: String?, previousReply: String?): Boolean {
        val text = normalize(userText ?: return false).trim()
        if (NEGATION.containsMatchIn(text) || DECLINE.containsMatchIn(text) || !(AGREES.containsMatchIn(text) || ONLY_OK.matches(text))) return false
        val reply = previousReply ?: return false
        return (NOT_ADDED in reply && OFFER_TO_ADD in reply) ||
            SENTENCE.findAll(normalize(reply)).any { OFFER.containsMatchIn(it.value) && CALENDAR_WORD.containsMatchIn(it.value) && ADDS.containsMatchIn(it.value) }
    }

    private val AGREES = Regex("""^(?:yes|yeah|yep|yup|sure|please|go ahead|go on|do it|add it|do that|sounds good)\b""")
    private val ONLY_OK = Regex("""^(?:ok|okay)(?:[ ,.!]+(?:please|do it|do that|add it|go on|go ahead|then|sure|yes))*[ ,.!]*$""")
    private val ADDS = Regex("""\b(?:add|put|pop|book|schedule|save|create|make|set|block)\b""")
    private val NEW_CLAUSE = Regex("""[;,:]+|\s[-\u2013\u2014]+\s|\s(?:and|but|so)\s""")
    private val OWN_SUBJECT = Regex("""^\s*(?:(?:and|but|so|or) )?(?:you|i|i'm|i've|it|it's|your|the|that|that's|this|we|there)\b""")

    private val BOOKING = Regex("""\bbookings?\b""")
    // "You should set a reminder or add it to your calendar." "You can check your calendar" is not one.
    private val ADD_IT_YOURSELF = Regex("""\byou (?:should|could|can|might|may)\b.*\b(?:add|put|note|enter|write)\b""")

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
        """\b(?:add|put|chuck|pop|stick|book|schedule|block off|block out|set up|make|create|slot|note|pencil in|reserve|whack)\b|""" +
            """\bneed a calendar event\b|\blike to schedule\b|""" +
            """\bkeep [^.!?,;:]{0,30}?\bfree\b|\bget [^.!?,;:]{0,30}?\binto\b""",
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
        """\b(?:don't|dont|do not|never|shouldn't|should not|won't|wont|can't|cant|haven't|havent|hasn't|didn't|didnt|""" +
            """isn't|isnt|wasn't|wasnt|aren't|not|no|nope|nah|no need)\b""",
    )
    // A reply that turns the offer down or puts it off: "maybe later", "not now", "another time".
    // A bare "later" is a decline only as the whole reply (LATER_ALONE), so "later in the day about 4" is an answer.
    private val DECLINE = Regex(
        """\b(?:maybe later|maybe not|not now|another time|not sure|perhaps not|rather not|leave it|skip it)\b""",
    )
    private val LATER_ALONE = Regex("""^later(?:[ ,.!]+(?:thanks|thank you))?[ ,.!]*$""")
    // Jandal asked or offered something: a question, or an offer phrase.
    private val OFFER = Regex(
        """\?|\b(?:want me to|shall i|should i|would you like|do you want|i can (?:add|put|pop|book|schedule|save))\b""",
    )
    // What Jandal's question or offer is about: a calendar, an event or an appointment, or a real date or time question.
    private val ASSISTANT_TOPIC = Regex(
        """\b(?:calendar|diary|appointments?|events?|meetings?|schedule|scheduled|booking|bookings|reminder)\b|""" +
            """\bwhen is (?:it|that|this|the)\b|\bwhen's (?:it|that|this)\b|\bwhat day\b|\bwhich day\b|""" +
            """\bwhat date\b|\bwhat time\b|\bwhen would\b|\bwhen should\b""",
    )
    // A sentence that says a change was made: "I've added", "I booked", "it has been scheduled".
    private val CLAIMED_CHANGE = Regex(
        """\b(?:i(?:'ve| have)? (?:added|booked|scheduled|saved|created|put|popped|pencilled|blocked|slotted|stuck|reserved|""" +
            """tried to (?:add|book|schedule|save|create|put|pop|reserve))|""" +
            """(?:added|booked|scheduled|pencilled|blocked|saved|created|reserved) (?:it|that|this|your|the|a|an|for you)|""" +
            """(?:has|have) been (?:added|booked|scheduled|pencilled|blocked|saved|created))\b""",
    )
    // "I've tentatively set a calendar event for your dentist visit" (#3178). "I've set a reminder for your appointment" is not one.
    private val EVENT_MADE = Regex(
        """\bi(?:'ve| have)? (?:(?:tentatively|provisionally|just|now|already|also|gone ahead and) ){0,2}""" +
            """(?:set|made|added|booked|scheduled|created|put)(?: up| in)? (?:a|an|the|your) (?:(?:tentative|new) )?(?:calendar (?:event|entry|reminder)|event|appointment|meeting)\b""",
    )
    // Scheduling words that name the change without a calendar word: "I've scheduled your late shift".
    private val CALENDAR_VERB = Regex("""\b(?:scheduled|booked|pencilled|blocked)\b""")
    // "It's in your calendar", "it is on your diary".
    private val IN_YOUR_CALENDAR = Regex("""\bit'?s (?:in|on) your (?:calendar|diary)\b|\bit is (?:in|on) your (?:calendar|diary)\b""")
    // Sentences: text up to a sentence end, which is kept so a question is seen as one.
    private val SENTENCE = Regex("""[^.!?\n]+[.!?]?""")

    private fun normalize(text: String): String =
        text.lowercase().replace('\u2019', '\'').replace('\u2018', '\'').replace(Regex("\\s+"), " ").trim()

    private fun splitClauses(text: String): List<String> =
        text.split(CLAUSE_BREAK).map { it.trim() }.filter { it.isNotEmpty() }

    private val CLAUSE_BREAK = Regex("""[.!?;,:]+|\s(?:and then|then)\s""")
}
