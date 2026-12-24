package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.natives.resolveCalendarDate
import java.time.Clock
import java.time.LocalDate

/**
 * #3141: a model call that sets an alarm, a timer or a reminder is refused when the user asked for none, and it gets the day the
 * user named. The same gate as [CalendarEventRequest], through [KernelAIToolSet]; the router's own requests never pass here.
 *
 * Refusing a real request is worse than one alarm too many. So a message is refused only when every sentence is clearly a
 * question, a statement, a thank-you or a no, and nothing in it asks to be woken, warned or reminded. In doubt the call runs.
 *
 * ICU-safe: no JVM-only flags, no nested repeats.
 */
object ClockRequest {

    private val INTENTS = setOf("set_alarm", "set_timer", "add_reminder")

    /** The tool result the model gets when a call is refused. */
    const val REFUSAL =
        "The user did not ask for an alarm, a timer or a reminder, so none was set. Answer the user's message normally. " +
            "You may offer to set one, but do not say that one was set."

    /** Shown when a call was refused and the model wrote no reply, or claimed that something was set. */
    const val FALLBACK_REPLY = "I haven't set an alarm or a reminder. Do you want me to?"

    private const val WHICH_DAY = "Which day should that be for?"

    fun isClockIntent(intentName: String?): Boolean = intentName in INTENTS

    // ---- Did the user ask? ------------------------------------------------------------------------------------------

    /** False only when the message clearly asks for nothing. No message (no turn in progress) counts as asking. */
    internal fun mayRun(userText: String?, previousUserText: String?, previousReply: String?): Boolean {
        val text = normalize(userText.orEmpty())
        if (text.isEmpty() || !asksForNothing(text)) return true
        // A plain sentence can answer Jandal: "It's on Tuesday". A question, a thank-you or a no does not.
        val answers = sentences(text).all { s -> !isQuestion(s) && !ACKNOWLEDGEMENT.containsMatchIn(s) && !DECLINE.containsMatchIn(s) }
        return answers && jandalAsked(previousUserText, previousReply)
    }

    /** Jandal's last reply offered an alarm or a reminder, or asked something about the one the user wanted. */
    private fun jandalAsked(previousUserText: String?, previousReply: String?): Boolean {
        val reply = normalize(previousReply.orEmpty())
        if ('?' !in reply && !OFFER.containsMatchIn(reply)) return false
        return CLOCK_WORD.containsMatchIn(reply) || (previousUserText != null && !asksForNothing(normalize(previousUserText)))
    }

    private fun asksForNothing(text: String): Boolean = sentences(text).none(::asks)

    /** A sentence is a request when it holds one, or when its first clause after a "thanks" is not known to ask for nothing. */
    private fun asks(sentence: String): Boolean {
        val clauses = clauses(sentence).dropWhile(ACKNOWLEDGEMENT::containsMatchIn)
        val first = clauses.firstOrNull() ?: return false
        val question = QUESTION.containsMatchIn(first)
        if (!question && !isKnownNoRequest(first)) return true
        return clauses.withIndex().any { (i, clause) ->
            when {
                question && i == 0 -> ASKS_JANDAL_TO.containsMatchIn(clause)
                question -> asksDirectly(clause)
                else -> asksDirectly(clause) || wishes(clause, sentence) || 
                    (i > 0 && !DECLINE.containsMatchIn(clause) && (RouterClauses.hasHead(clause) || PLEASE.containsMatchIn(clause)))
            }
        }
    }

    private fun isKnownNoRequest(clause: String): Boolean =
        DECLINE.containsMatchIn(clause) || INFO_REQUEST.containsMatchIn(clause) ||
            (isStatement(clause) && !PLEASE.containsMatchIn(clause))

    private fun isStatement(clause: String): Boolean {
        val said = clause.replace(DAY_LEAD, "")
        if (!SUBJECT.containsMatchIn(said) && !RouterClauses.isStatement(said) && !RouterClauses.isStatement(clause)) return false
        // "the usual 6 am alarm" has no verb, so it is no statement.
        return !CLOCK_WORD.containsMatchIn(said) || VERB.containsMatchIn(said)
    }

    private fun isQuestion(sentence: String): Boolean = clauses(sentence).firstOrNull()?.let(QUESTION::containsMatchIn) == true

    private fun asksDirectly(clause: String): Boolean =
        !DECLINE.containsMatchIn(clause) && DIRECT.findAll(clause).any { !NOT_ASKED.containsMatchIn(clause.substring(0, it.range.first)) }

    /** [sentence] around the clause holds the time in "I have a pill at 9 and I must take it". */
    private fun wishes(clause: String, sentence: String = clause): Boolean {
        if (DECLINE.containsMatchIn(clause)) return false
        if (WISH.containsMatchIn(clause) || LONE_DURATION.containsMatchIn(clause) || ON_FOR.containsMatchIn(clause)) return true
        val hasTime = CLOCK_TIME.containsMatchIn(sentence) || DURATION.containsMatchIn(sentence)
        return hasTime && (MUST.containsMatchIn(clause) || TELL_ME.containsMatchIn(clause))
    }

    private const val NUMBER =
        "(?:\\d+|an?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|thirty|forty|fifty|sixty|half an|a couple of|a few)"
    private const val DURATION_TEXT = "\\b$NUMBER[ -]?(?:more )?(?:secs?|seconds?|mins?|minutes?|hrs?|hours?)\\b"
    private val DURATION = Regex(DURATION_TEXT)
    private val CLOCK_TIME = Regex(
        "\\b(?:at|by|before|till|until|around|about) (?:half past |quarter past |quarter to )?$NUMBER\\b|\\b(?:at|by|before) (?:noon|midday|midnight)\\b|" +
            "\\b\\d{1,2}(?:[:.]\\d{2})? ?(?:am|pm|o'clock)\\b|\\b\\d{1,2}:\\d{2}\\b",
    )
    private const val CLOCK_NOUN = "(?:alarms?|timers?|reminders?|countdowns?|wake-?up(?: call)?s?|nudges?|alerts?)"
    private val CLOCK_WORD = Regex("\\b(?:$CLOCK_NOUN|remind|wake|nudge|alert|notify)\\b")

    /** Words to Jandal that ask to be woken, warned or reminded. */
    private const val CUE =
        "\\b(?:(?:wake|nudge|alert|notify|warn|ping|buzz|poke|prod|prompt|bug|hassle|rouse) (?:me|us)|" +
            "remind (?:me|us)(?! (?:what|who|whose|how|why|which|where)\\b)|" +
            "(?:let (?:me|us) know|tell (?:me|us)) (?:when|at|in|once|before|by)\\b|(?:call|ring|get) (?:me|us) (?:up|at|in)\\b|" +
            "give (?:me|us) (?:an? )?(?:\\w+ )?(?:nudge|shout|buzz|heads|reminder|call|ring|yell|poke|prod|hoy|bell|holler|warning|alert)|" +
            "let (?:me|us) sleep (?:until|till)|help (?:me|us) (?:remember|wake|get up|not forget)|time me)\\b"
    private val DIRECT = Regex(
        "$CUE|\\b(?:don't|do not) let (?:me|us)\\b|\\b(?:make sure|ensure|see that) (?:that )?(?:i|we|i'm|we're)\\b|" +
            "\\byou (?:can |could |should |to |please )*(?:set|start|put|add|make|create)\\b.*\\b$CLOCK_NOUN\\b|" +
            "\\bif you (?:could |would |can )?(?:woke|wake|reminded|remind|nudged|nudge) (?:me|us)\\b|" +
            "^you (?:didn't|did not|forgot|never)\\b.*\\b$CLOCK_NOUN\\b|\\b(?:fix|change|redo|correct) (?:it|that)\\b|\\btry again\\b|" +
            "^i (?:guess|think|suppose|reckon) (?:just )?(?:set|make|start|do)\\b|" +
            "^(?:please |just )?(?:set|start|put|add|make|create|pop|chuck|stick|schedule|give me)\\b.*\\b$CLOCK_NOUN\\b",
    )

    /** "They didn't wake me", "you forgot to remind me": no request. */
    private val NOT_ASKED = Regex("(?:\\b(?:not|never|without|forgot to|need to|stop|to)|(?<!do)n't)(?: \\w+)? $|\\bused to $|\\b(?:kids?|dogs?|cats?|neighbours?|birds?|they|people)(?: always)? $")

    /** A question that is a request all the same: "are you able to wake me at 6?". */
    private val ASKS_JANDAL_TO = Regex(
        "\\b(?:are you able to|do you mind|(?:think|reckon) you(?: can| could|'d)?|why don't you|what if you|shall we (?:say|make|set)|chance (?:of|that|you)|(?:ok|okay|alright) if you|up for|possible (?:for you )?to)\\b.*(?:$CUE|\\b(?:waking|reminding) (?:me|us)\\b|\\b$CLOCK_NOUN\\b)",
    )
    private val WISH = Regex(
        "(?:\\b(?:need|want|use|hope to|hoping to|wanna|gotta|must|have to|got to|better|should|meant to|supposed to)|(?:'d|would) (?:like|love))\\b(?: \\w+){0,3} (?:up|awake|woken|waking|reminded|reminding|$CLOCK_NOUN)\\b|" +
            "\\bi'm (?:getting|waking) up\\b|\\bi'?ll be up\\b|" +
            "\\bimportant\\b.*\\b(?:up|awake)\\b|\\b(?:can't|cannot|mustn't|must not|don't want to|don't|better not|not) (?:be late|miss|forget|oversleep|sleep in)\\b",
    )
    private val TELL_ME = Regex("^(?:please )?(?:let (?:me|us) know|tell (?:me|us))$")
    private val MUST = Regex("\\b(?:needs|need(?! (?:\\w+ ){0,3}(?:advice|help|tips|ideas|info|information|suggestions)\\b)|have to|has to|got to|gotta|must|'d better|had better)\\b")

    /** "the cake's in, 10 minutes". */
    private val LONE_DURATION = Regex("^(?:for |about |maybe |say )?$DURATION_TEXT$")

    /** "the eggs are on for 6 minutes". */
    private val ON_FOR = Regex("(?:\\b(?:is|are|has|have)|'s|'re|'ve)\\b(?! been\\b).*\\b(?:on|in|for)\\b.*$DURATION_TEXT")

    private val QUESTION = Regex(
        "^(?:(?:what|how)(?! about\\b)|which|who|whose|why|where)\\b|^what's|^how's|^who's|^where's|^when(?:'s| (?:is|are|was|were|do|does|did|should|will|would|can)\\b)|" +
            "^(?:have you )?(?:got )?any (?:other )?(?:tips|advice|ideas|suggestions|thoughts|recommendations)\\b|^(?!(?:would|will) you\\b|do (?:an?|the same)\\b)(?:is|are|am|was|were|do|does|did|has|have|had|should|shall|might|will|would|isn't|aren't|don't|doesn't|didn't|shouldn't) " +
            "(?:i|we|he|she|it|they|there|that|this|these|those|you(?! mind)|the|my|your|our|an?|any|people|most|\\d+|\\w+s)\\b(?! possible)|" +
            "^(?:can|could|may) (?:i|we)\\b(?! (?:please |just )?(?:get|have|do|set|be|start|put|add|make|try|say)\\b)|^(?:can|could) (?:he|she|it|they|the|an?|\\w+s)\\b",
    )

    /** Asks for words, not for an alarm. */
    private val INFO_REQUEST = Regex(
        "^(?:please )?(?:(?:can|could|would|will) you (?:please )?)?(?:recommend|suggest|explain|describe|compare|translate|summari[sz]e|write|draft|" +
            "help (?:me|us) (?:plan|think|with|choose|decide|write|understand|prepare)|tell (?:me|us) (?:how|what|about|why|which|who|where|if|more|an?|the|something)|" +
            "remind (?:me|us) (?:what|who|whose|how|why|which|where)|let (?:me|us) know (?:what|how|if|your|which|why|about)|give (?:me|us) (?:some |a few |any )?(?:advice|tips|ideas))\\b",
    )
    private val ACKNOWLEDGEMENT = Regex(
        "^(?:(?:thanks|thank you|cheers)\\b.*|(?:ok|okay|no|nah|nope|hi|hello|kia ora|good (?:morning|afternoon|evening|night)|cool|great|nice|sweet|awesome|" +
            "perfect|got it|no worries|(?:nice|great|good|cool) \\w+)(?: (?:thanks|thank you|jandal|mate))?)$",
    )
    private val DECLINE = Regex(
        "^(?:please )?(?:(?:don't|do not|never)(?! (?:let|forget|miss|want|be late)\\b)|no need|no (?:more )?$CLOCK_NOUN|(?:stop|cancel|delete|remove|dismiss|turn off)\\b|never ?mind|maybe later|not now|" +
            "another time|leave it|skip it|i don't (?:need|want)(?! to (?:be late|miss|forget|oversleep|sleep in)\\b)|i'm (?:good|fine|all good))",
    )
    private val SUBJECT = Regex("^(?:(?:i|we|he|she|it|they|there|that|this|these|those|my|our|his|her|their|the|some|everyone|nobody|someone)\\b|you(?! (?:can|could|should|might|may)\\b)\\b|\\w+'s \\w+ (?:is|are|was|were|has|had)\\b)")
    private val VERB = Regex("(?:'s|'re|'ve|'m)\\b|\\b(?:is|are|was|were|has|have|had|went|goes|go|(?:i|we)(?: \\w+)? wake|rang|rings|woke|wakes|sounds?|works?|keeps?|(?:wake|remind|alert|notify) (?:me|us)|didn't|doesn't|don't|never|always|set|use|like|love|hate|got|(?!need)\\w+ed)\\b")
    private val PLEASE = Regex("\\bplease\\b")
    private val OFFER = Regex("\\b(?:want me to|shall i|should i|would you like|do you want|i can|i could|let me know|just say)\\b")

    // ---- Which day? --------------------------------------------------------------------------------------------------

    /**
     * [args] of a call that runs, with the day the user named when the call has none (or has today). When the day is not clear, the
     * call carries a question instead ([DAY_CONFLICT_PARAM]), which the handler asks, and nothing is set.
     */
    internal fun withNamedDay(
        intentName: String,
        args: Map<String, String>,
        userText: String?,
        previousUserText: String?,
        previousReply: String?,
        clock: Clock = Clock.systemDefaultZone(),
    ): Map<String, String> {
        if (intentName == "set_timer" || userText == null) return args
        val call = args["day"]?.takeIf { it.isNotBlank() } ?: args["date"]?.takeIf { it.isNotBlank() }
        val today = LocalDate.now(clock)
        val callDay = call?.let { resolveCalendarDate(it, clock) }
        val given = if (call != null) args + ("day" to call) else args
        if (call != null && callDay != today) return given
        val named = namedDay(userText, previousUserText, previousReply, clock) ?: return given
        return when {
            named.date != null -> args + ("day" to named.date.toString())
            // The model chose today itself, and the user's words are not clear: leave it.
            call != null -> given
            else -> args + (DAY_CONFLICT_PARAM to named.question)
        }
    }

    /** The day to use, or the question to ask when it is not clear. */
    private class NamedDay(val date: LocalDate?, val question: String = WHICH_DAY)

    private fun namedDay(userText: String, previousUserText: String?, previousReply: String?, clock: Clock): NamedDay? {
        val text = normalize(userText)
        inMessage(text, clock)?.let { return it }
        val isAnswer = (YES.containsMatchIn(text) || sentences(text).none { s -> clauses(s).any(::asksDirectly) }) && jandalAsked(previousUserText, previousReply)
        if (!isAnswer || TODAY.containsMatchIn(text) || IN_A_WHILE.containsMatchIn(text)) return null
        // "Yes" to "Want me to set an alarm for Tuesday?", or to an offer after "I have a dentist visit on Tuesday".
        val earlier = days(normalize(previousReply.orEmpty()), clock).ifEmpty { days(normalize(previousUserText.orEmpty()), clock) }
        return if (earlier.isEmpty()) null else NamedDay(earlier.map { it.date }.distinct().singleOrNull())
    }

    /** A day in the request itself counts. A day in a statement beside it ("I fly on Friday, wake me at 7") is asked about. */
    private fun inMessage(text: String, clock: Clock): NamedDay? {
        val clauses = sentences(text).flatMap(::clauses)
        if (clauses.any { IN_A_WHILE.containsMatchIn(it) }) return null
        val (beside, request) = clauses.partition { isStatement(it) && !asksDirectly(it) && !wishes(it) }
        val asked = request.flatMap { days(it, clock) }
        if (asked.isNotEmpty()) return NamedDay(asked.map { it.date }.distinct().singleOrNull())
        if (request.any(TODAY::containsMatchIn)) return null
        val others = beside.filterNot { PAST.containsMatchIn(it) && !NOW.containsMatchIn(it) }.flatMap { days(it, clock) }.filterNot { it.isHabit }
        val other = others.map { it.date }.distinct()
        return when {
            other.isEmpty() -> null
            other.size == 1 && other.single() != null -> NamedDay(null, "Should that be for ${others.first().words.replaceFirstChar(Char::uppercase)}?")
            else -> NamedDay(null)
        }
    }

    /** A day in the user's words. [date] is null when they do not name one day: "next week", "the day before Friday". */
    private class Day(val words: String, val date: LocalDate?, val isHabit: Boolean)

    private fun days(text: String, clock: Clock): List<Day> = DAY.findAll(text).map { match ->
        val words = match.value.trim()
        val today = LocalDate.now(clock)
        val isRelative = DAY_BEFORE.containsMatchIn(text.substring(0, match.range.first))
        val date = when {
            isRelative -> null
            words == "day after tomorrow" -> today.plusDays(2)
            words.startsWith("in ") -> DAYS_AHEAD.find(words)?.let { m -> COUNT.indexOf(m.groupValues[1]).takeIf { it > 0 } ?: m.groupValues[1].toIntOrNull() }?.let { today.plusDays(it.toLong()) }
            words in TOMORROW -> today.plusDays(1)
            "weekend" in words || "week" in words -> null
            else -> resolveCalendarDate(titled(words.removePrefix("on ").removePrefix("every ").replace(PLURAL_DAY, "$1").replace(" of ", " ")), clock)
        }
        Day(words, date, isHabit = words.startsWith("every ") || PLURAL_DAY.containsMatchIn(words))
    }.toList()

    /** The date formats want "3 January", not "3 january". */
    private fun titled(words: String): String = if (words.any(Char::isDigit) && '/' !in words && !words.startsWith("the ")) words.split(" ").joinToString(" ") { it.replaceFirstChar(Char::uppercase) } else words

    private const val MONTH = "(?:january|february|march|april|may|june|july|august|september|october|november|december|jan|feb|mar|apr|jun|jul|aug|sep|oct|nov|dec)"
    private val DAY = Regex(
        "\\bday after tomorrow\\b|\\b(?:tomorrow|tmrw|tomoz)\\b|" +
            "\\b(?:every |next |this )?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)s?\\b|\\b(?:next |this )?(?:tues|weds|thurs|thur|thu|fri)\\b|" +
            "\\b(?:on|next|this) (?:mon|tue|wed|sat|sun)\\b|" +
            "\\b\\d{1,2}(?:st|nd|rd|th)?(?: of)? $MONTH\\b(?: \\d{4}\\b)?|\\b$MONTH \\d{1,2}(?:st|nd|rd|th)?\\b(?![:.]\\d| ?[ap]m\\b)|\\bthe \\d{1,2}(?:st|nd|rd|th)\\b|\\b\\d{1,2}/\\d{1,2}\\b|" +
            "\\b(?:christmas eve|christmas day|christmas|boxing day|new year's eve|new year's day|waitangi day|anzac day)\\b|" +
            "\\bin (?:\\d+|two|three|four|five|six|seven) days\\b|\\b(?:next|this) (?:weekend|week)\\b|\\b(?:at|on|over) the weekend\\b",
    )
    private val COUNT = listOf("", "one", "two", "three", "four", "five", "six", "seven")
    private val DAYS_AHEAD = Regex("in (\\w+) days")
    private val TOMORROW = setOf("tomorrow", "tmrw", "tomoz")
    private val PLURAL_DAY = Regex("(\\w+day)s\\b")
    private val DAY_BEFORE = Regex("\\b(?:day|night|evening|morning|days|week|weeks) (?:before|after|from) (?:\\w+ ){0,3}$")
    private val TODAY = Regex("\\b(?:today|tonight|this (?:morning|arvo|afternoon|evening))\\b")
    private val IN_A_WHILE = Regex("\\bin $NUMBER[ -]?(?:more )?(?:secs?|seconds?|mins?|minutes?|hrs?|hours?)\\b")
    private val PAST = Regex("\\b(?:was|were|had|last|yesterday|ago|did|went|(?!need)\\w+ed)\\b")
    private val NOW = Regex("\\b(?:is|are|have|has|am)\\b|'(?:m|ve|re)\\b")
    private val YES = Regex("^(?:yes|yeah|yep|yup|sure|ok|okay|please|go on|go ahead|do it)\\b")

    // ---- Is the reply honest? ----------------------------------------------------------------------------------------

    /** True when a reply says, in any sentence, that an alarm, a timer or a reminder was set. Read as in [CalendarEventRequest]. */
    fun claimsSet(reply: String): Boolean = REPLY_SENTENCE.findAll(normalize(reply)).map { it.value.trim() }.any { sentence ->
        !sentence.endsWith("?") && CLAIM.findAll(sentence).any { claim -> !NO_CLAIM.containsMatchIn(sentence.substring(0, claim.range.first)) }
    }

    private val REPLY_SENTENCE = Regex("[^.!?\\n]+[.!?]?")

    /** Before the claim: a condition ("if you like, I'll remind you"), or advice in the same part ("you should check that your alarm is set"). */
    private val NO_CLAIM = Regex("\\b(?:if|once|when|unless|until)\\b|\\b(?:no|you (?:can|could|should)|make sure|check)\\b[^,]*$")
    private val CLAIM = Regex(
        "\\bi(?:'ve| have)?(?: just| now| also)? (?:set|added|created|scheduled|made|put|started|saved)\\b.*\\b$CLOCK_NOUN\\b|" +
            "\\b$CLOCK_NOUN (?:is |are |has been |have been )?(?:now )?(?:set|added|created|scheduled|started)\\b|\\bi(?:'ll| will) (?:remind|wake|alert|notify|nudge) you\\b",
    )

    // ---- Text --------------------------------------------------------------------------------------------------------

    private val OPENER = Regex("^(?:(?:hey jandal|jandal|hey|btw|by the way|fyi|oh|um|ok|okay|so|well|and|but|also|yeah|right|hi|hello|sorry|just)\\b[, ]+)+(?=\\S)")
    private val DAY_LEAD = Regex("^(?:on |this |next |every )?(?:day|weekday|morning|night|week|monday|tuesday|wednesday|thursday|friday|saturday|sunday|today|tonight|tomorrow|yesterday|last night)s?(?: (?:morning|arvo|afternoon|evening|night))?(?:'s\\b|,?) ?")
    private val SENTENCE_BREAK = Regex("[.!?]+(?=\\s|$)|\\n+")
    private val CLAUSE_BREAK = Regex("[,;:]+(?=\\s|$)|\\s[-\u2013\u2014]+\\s|\\s(?:and|then|but|plus|so|because|cos)(?=\\s)")

    private fun normalize(text: String): String = text.lowercase().replace('\u2019', '\'').replace('\u2018', '\'')
        .replace(Regex("\\b([ap])\\.m\\b\\.?"), "$1m").replace(Regex("\\bdont\\b"), "don't").replace(Regex("\\bcant\\b"), "can't")
        .replace(Regex("[ \\t]+"), " ").trim()

    private fun sentences(text: String): List<String> =
        text.split(SENTENCE_BREAK).map { it.trim().replace(OPENER, "") }.filter { it.isNotEmpty() }

    private fun clauses(sentence: String): List<String> =
        sentence.split(CLAUSE_BREAK).map { it.trim().replace(OPENER, "") }.filter { it.isNotEmpty() }
}
