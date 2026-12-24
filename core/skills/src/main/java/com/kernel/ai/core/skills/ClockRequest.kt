package com.kernel.ai.core.skills

import com.kernel.ai.core.datetime.DateTimeDisplaySettings
import com.kernel.ai.core.datetime.JandalDateTimeFormat
import com.kernel.ai.core.skills.natives.defaultReminderDate
import com.kernel.ai.core.skills.natives.resolveCalendarDate
import com.kernel.ai.core.skills.natives.resolveTime
import java.text.Normalizer
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/**
 * #3141: what happens to an alarm, a timer or a reminder that the model wants to set. A clear request runs. A clear no does not.
 * Everything else is asked by the app with the exact time and day, and a yes runs that call. So the patterns here need not know
 * every way to ask: a request they miss costs one question.
 *
 * ICU-safe, and only the first [MAX_READ] characters of a message are read, so a long paste costs nothing.
 */
object ClockRequest {

    private val INTENTS = setOf("set_alarm", "set_timer", "add_reminder")
    private const val MAX_READ = 1_000

    fun isClockIntent(intentName: String?): Boolean = intentName in INTENTS

    internal sealed interface Decision {
        data class Run(val args: Map<String, String>) : Decision

        /** Nothing is set, and the user sees [reply]. A yes to it runs [held], when there is one. */
        data class Stop(val reply: String, val held: Map<String, String>? = null) : Decision
    }

    internal const val NOTHING_SET = "No worries. I haven't set anything new."
    private const val WHICH_DAY = "Which day should that be for?"

    internal fun decide(
        intentName: String,
        args: Map<String, String>,
        userText: String?,
        previousUserText: String?,
        previousReply: String?,
        clock: Clock = Clock.systemDefaultZone(),
    ): Decision {
        // No message: no turn is in progress.
        if (userText.isNullOrBlank()) return Decision.Run(args)
        val isLong = userText.length > MAX_READ
        val text = if (isLong) "" else normalize(userText)
        val reply = normalize(previousReply.orEmpty().takeLast(MAX_READ))
        val before = normalize(previousUserText.orEmpty().takeLast(MAX_READ))
        val isAnswer = !isLong && isAnswer(text, before, reply)
        if (!isLong && !isAnswer && isNo(text)) return Decision.Stop(NOTHING_SET)
        val isClear = isAnswer || clauses(text).any(::asks) || isNote(text)
        if (intentName == "set_timer") return if (isClear) Decision.Run(args) else askTimer(args)

        val time = args["time"]?.let { resolveTime(it) }
        if (time == null) return if (isClear) Decision.Run(args) else Decision.Stop("What time should I set it for?")
        val now = LocalDateTime.now(clock)
        val next = defaultReminderDate(time, now)
        val callText = args["day"]?.ifBlank { null } ?: args["date"]?.ifBlank { null }
        val callDate = callText?.let { resolveCalendarDate(it, clock) ?: (RequestedDay.find(normalize(it), clock) as? RequestedDay.Clear)?.date }
        val named = if (isLong) RequestedDay.Unclear(null) else day(text, before.takeIf { isAnswer }, reply.takeIf { isAnswer }, clock)

        fun ask(date: LocalDate?): Decision {
            if (date == null) return Decision.Stop(WHICH_DAY)
            if (!date.atTime(time).isAfter(now)) return Decision.Stop("That time has already passed. What time should I set it for?")
            return Decision.Stop(question(intentName, args, date.atTime(time), now), args - "date" + ("day" to date.toString()))
        }
        return when {
            !isClear -> ask(
                when (named) {
                    is RequestedDay.Clear -> named.date
                    is RequestedDay.Unclear -> named.guess ?: callDate ?: next.takeIf { isLong }
                    RequestedDay.None -> callDate?.takeIf { it.atTime(time).isAfter(now) } ?: next
                },
            )
            named is RequestedDay.Clear -> when {
                named.date == callDate -> Decision.Run(args - "date" + ("day" to callText.orEmpty()))
                named.date.atTime(time).isAfter(now) -> Decision.Run(args - "date" + ("day" to named.date.toString()))
                else -> ask(named.date)
            }
            // "Thursday", said on a Thursday, and the call says today.
            named is RequestedDay.Unclear && named.guess == now.toLocalDate().plusWeeks(1) && callDate == now.toLocalDate() -> Decision.Run(args)
            named is RequestedDay.Unclear -> ask(callDate ?: named.guess)
            callText == null || callDate == next -> Decision.Run(args)
            // The model said today for a time that has passed: the next one is meant.
            callDate == now.toLocalDate() -> Decision.Run(args - "date" - "day")
            else -> ask(callDate)
        }
    }

    private fun askTimer(args: Map<String, String>): Decision {
        val seconds = args["duration_seconds"]?.trim()?.toLongOrNull()?.takeIf { it > 0 } ?: return Decision.Stop("How long should the timer be?")
        val parts = listOf(seconds / 3600 to "hour", seconds % 3600 / 60 to "minute", seconds % 60 to "second").filter { it.first > 0 }
        return Decision.Stop("Want me to set a timer for ${parts.joinToString(" ") { (n, unit) -> if (n == 1L) "1 $unit" else "$n ${unit}s" }}?", args)
    }

    private fun question(intentName: String, args: Map<String, String>, at: LocalDateTime, now: LocalDateTime): String {
        val style = DateTimeDisplaySettings.current()
        val day = when (ChronoUnit.DAYS.between(now.toLocalDate(), at.toLocalDate())) {
            0L -> "today"
            1L -> "tomorrow"
            in 2L..6L -> "on ${JandalDateTimeFormat.formatWeekdayName(at.toLocalDate(), style)}"
            else -> "on ${JandalDateTimeFormat.formatWeekdayDayMonth(at.toLocalDate(), style)}"
        }
        val whenText = "${JandalDateTimeFormat.formatTime(at.toLocalTime(), style).replace(":00 ", " ")} $day"
        val item = args["item"]?.trim().orEmpty()
        return if (intentName == "add_reminder" && item.isNotEmpty()) "Want me to set a reminder for $whenText: $item?"
        else "Want me to set ${if (intentName == "set_alarm") "an alarm" else "a reminder"} for $whenText?"
    }

    // ---- Is it a request? -------------------------------------------------------------------------------------------

    private const val NOUN = "(?:alarms?|timers?|reminders?|countdowns?|wake-?up(?: call)?s?)"
    private const val HOUR = "(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)"
    private const val TIME =
        "(?:\\b(?:(?:half|quarter) (?:past|to) )?(?:\\d{1,2}(?:[:.]\\d{2})?(?: ?[ap]m)?|$HOUR)\\b(?! ?(?:%|percent|people|times|km))|\\b(?:noon|midday|midnight)\\b)"

    /** Words to Jandal that ask to be woken, warned or reminded, or to set something. */
    private val COMMAND = Regex(
        "\\b(?:(?:wak(?:e|ing)|nudg(?:e|ing)|alert|notify|warn|ping|buzz|poke|prod|rouse|remind(?:ing)?) (?:me|us)\\b(?! (?:what|who|whose|how|why|which|where)\\b)|" +
            "(?:get|call|ring) (?:me|us) (?:up|at|in|out of bed)\\b|(?:let (?:me|us) know|tell (?:me|us)) (?:when|at|in)\\b|" +
            "give (?:me|us) an? (?:\\w+ )?(?:nudge|shout|buzz|call|ring|yell|poke|hoy|bell|warning)\\b|(?:don't|do not) let (?:me|us)\\b|make sure (?:i|we|i'm|we're)\\b|" +
            "help (?:me|us) (?:remember|wake|get up)\\b|time me\\b|(?:set|setting|start|put|make|add|create|do|pop|chuck|stick|schedule|have|get|give me|need|want|could use|(?:what|how) about|(?:i|we)(?:'d| would) (?:like|love)) [^,]{0,40}?\\b$NOUN\\b)",
    )

    /** What may stand directly before [COMMAND] in a request. "The kids wake me" and "I told him to wake me" have something else there. */
    private val BEFORE_COMMAND = Regex(
        "(?:^|\\b(?:please|just|you|you to|you can|you could|jandal|also|then|now|so|later|today|tonight|tomorrow|\\w+day|morning|afternoon|evening|night|am|pm|o'clock|minutes?|hours?|\\d+|" +
            "(?:i|we|i'd|we'd|i'll|can|could|may|might) (?:please |just |really |also |still )?|(?:i|we|i'd|i'll|gonna) (?:need|want|like|love|have|got) to|don't forget to|remember to|able to|possible to|mind|if you|chance of)) ?$",
    )
    private val NEGATED = Regex("\\b(?:didn't|doesn't|won't|haven't|hasn't|never|not|don't (?:need|want|have)|stop|used to|already|forgot|always|usually)\\b")

    /** A question for advice or information, unless it asks Jandal to act ("are you able to wake me"). */
    private val QUESTION = Regex(
        "^(?:what|how|why|which|who|where|when (?:is|are|do|does|did|should|will|would|can)|should|shall|do|does|did|is|are|am|was|were|has|had|will|would|can|could|may)\\b(?! (?:a|an) \\d)",
    )
    private val TO_JANDAL = Regex("^(?:(?:can|could|will|would) (?:you|i|we)|(?:what|how) about|why don't you|are you able|do you (?:mind|think you)|would it be|is (?:it|there) (?:ok|possible|any chance))\\b")
    private val HAVE = Regex("^(?:i|we|he|she|they|there)(?:'ve| have| has| had| use| set)\\b")
    private val WISH = Regex(
        "^(?:i|we|i'd|we'd|i'll|i'm|i've)\\b[^,]*?\\b(?:need|want|have to|got to|gotta|must|(?<='d |would )(?:like|love)|should|better|meant to|supposed to|hoping)\\b[^,]{0,30} (?:up|awake|woken|out of bed|reminded|waking)\\b",
    )

    private fun asks(clause: String): Boolean {
        if (QUESTION.containsMatchIn(clause) && !TO_JANDAL.containsMatchIn(clause)) return false
        if (WISH.containsMatchIn(clause)) return !NEGATED.containsMatchIn(clause)
        val command = COMMAND.find(clause) ?: return false
        val before = clause.substring(0, command.range.first)
        return BEFORE_COMMAND.containsMatchIn(before) && !NEGATED.containsMatchIn(before) && !HAVE.containsMatchIn(clause)
    }

    /** "Egg timer, 6 minutes", "alarm 7am tomorrow": a note with no verb. */
    private val VERB = Regex("\\b(?:is|are|was|were|went|goes|rang|have|has|had|set|woke|do|does|did|should|cancel|stop|delete|how|what|why|when)\\b|n't\\b|'(?:s|ve|re)\\b")
    private fun isNote(text: String): Boolean =
        text.length <= 60 && NOUN_WORD.containsMatchIn(text) && HAS_TIME.containsMatchIn(text) && !VERB.containsMatchIn(text)

    private val NOUN_WORD = Regex("\\b$NOUN\\b")
    private val HAS_TIME = Regex(TIME)

    // ---- Is it an answer? -------------------------------------------------------------------------------------------

    private const val YES = "(?:yes|yeah|yep|yup|ya|aye|ae|ka pai|sure(?: thing)?|ok|okay|great|cool|awesome|sweet(?: as)?|choice|perfect|lovely|nice|alright|all right|" +
        "good idea|great idea|good call|sounds (?:good|great)|that works|that(?:'d| would) be (?:good|great|lovely|nice|perfect)|please(?: do)?|do it|do that|set it|go (?:ahead|for it|on)|" +
        "absolutely|definitely|of course|why not|correct|that's right|exactly)"
    private const val POLITE = "(?:thanks|thank you|cheers|ta|jandal|mate|then|heaps|so much|a lot)"
    private val ONLY_YES = Regex("^$YES(?:[ ,.!]+(?:$YES|$POLITE))*[ ,.!]*$")
    private val STARTS_YES = Regex("^$YES\\b")
    private val NO = Regex(
        "^(?:(?:oh |um )?(?:no|nah|nope|yeah nah|never ?mind|maybe later|later|not now|not yet|another time|leave it|skip it|forget it|don't bother|all good|i'm (?:good|fine|all good))(?: $POLITE| need| now| it| all good| not now)*|" +
            "(?:no need|(?:please )?(?:don't|do not)(?! (?:let|forget|be|miss|want))|i don't (?:need|want) (?:an?|any|the|it|that|you to)|no (?:more )?$NOUN)\\b(?!.*\\b(?:but|instead|until|till|before|make it)\\b).*)$",
    )
    private val THANKS = Regex("^(?:ok |okay |great |cool |no )?(?:thanks|thank you|cheers|ta)(?: $POLITE| for [^0-9]{1,40})*$")
    private val ACKNOWLEDGED = Regex("^(?:$YES|$POLITE)$")

    /** True when [text] is only a yes. The app runs the held call for it. */
    fun isYes(text: String): Boolean = text.length <= 80 && ONLY_YES.matches(normalize(text))

    private fun isNo(text: String): Boolean {
        val parts = text.split(PARTS).map { it.trim() }.filter { it.isNotEmpty() }
        return parts.any { NO.matches(it) || THANKS.matches(it) } && parts.all { NO.matches(it) || THANKS.matches(it) || ACKNOWLEDGED.matches(it) }
    }

    private val CLOCK_WORD = Regex("\\b(?:$NOUN|remind|wake|what time|which day|what day|how long|passed)\\b")
    private val OFFER = Regex("\\b(?:i can|i could|let me know|just say|if you(?:'d)? (?:like|want))\\b")
    private val WAS_SET = Regex("\\b$NOUN\\b.*\\b(?:set|added)\\b|\\bset\\b.*\\b$NOUN\\b|\\bi(?:'ll| will) (?:remind|wake)\\b")
    private val OTHER_SUBJECT = Regex("^(?:the|my|our|he|she|they|we|there|i(?! (?:meant|said|want|need)\\b))\\b")

    private fun isAnswer(text: String, previousUserText: String, reply: String): Boolean {
        if (text.isEmpty() || reply.isEmpty() || text.split(" ").size > 12) return false
        if (QUESTION.containsMatchIn(text) && !TO_JANDAL.containsMatchIn(text)) return false
        val sentences = reply.split(SENTENCES)
        val asked = sentences.any { (it.endsWith("?") || OFFER.containsMatchIn(it)) && CLOCK_WORD.containsMatchIn(it) } ||
            ('?' in reply && clauses(previousUserText).any(::asks))
        val says = HAS_TIME.containsMatchIn(text) || RequestedDay.find(text, Clock.systemDefaultZone()) != RequestedDay.None
        return (asked && !isNo(text) && (STARTS_YES.containsMatchIn(text) || says)) ||
            (says && WAS_SET.containsMatchIn(reply) && !OTHER_SUBJECT.containsMatchIn(text))
    }

    // ---- Which day? -------------------------------------------------------------------------------------------------

    private val IN_A_WHILE = Regex("\\bin (?:about |another )?(?:\\d+|an?|half an|$HOUR|\\w+teen|twenty|thirty|forty|fifty)[ -]?(?:\\w+[ -])?(?:secs?|seconds?|mins?|minutes?|hrs?|hours?)\\b")
    private val PAST = Regex("\\b(?:was|were|did|had|went|last|ago|yesterday|worked|slept|forgot|missed)\\b")

    /** A part with nothing but a day and a time belongs to the request: "Tomorrow, wake me at 7". */
    private val WHEN_WORDS = Regex("$TIME|\\b(?:on|at|by|in|the|for|next|this|of|not|morning|arvo|afternoon|evening|night|[a-z]+day|tomorrow|tonight|make|it|please|no|sorry|actually|instead|am|pm|o'clock)\\b|[^a-z]")

    /** [previousUserText] and [previousReply] are given for an answer: they hold the day when the answer has none. */
    private fun day(text: String, previousUserText: String?, previousReply: String?, clock: Clock): RequestedDay {
        val clauses = clauses(text)
        val (request, beside) = clauses.partition { previousReply != null || asks(it) || isNote(it) || WHEN_WORDS.replace(it, "").length <= 2 }
        val requested = request.map { RequestedDay.find(it, clock) }.filter { it != RequestedDay.None }.distinct()
        if (requested.size == 1) return requested.single()
        if (requested.size > 1) return RequestedDay.Unclear(null)
        if (previousReply != null) {
            // The last day Jandal named, or the day of the request it asked about.
            val inReply = RequestedDay.find(lastPartWithDay(previousReply, clock), clock)
            if (inReply is RequestedDay.Clear) return inReply
            (inReply as? RequestedDay.Unclear)?.guess?.let { return RequestedDay.Clear(it) }
            return if (previousUserText.isNullOrEmpty()) RequestedDay.None else day(previousUserText, null, null, clock)
        }
        if (clauses.any { IN_A_WHILE.containsMatchIn(it) }) return RequestedDay.None
        val others = beside.filterNot { PAST.containsMatchIn(it) }.map { RequestedDay.find(it, clock) }.filter { it != RequestedDay.None }
        if (others.isEmpty()) return RequestedDay.None
        return RequestedDay.Unclear(others.map { (it as? RequestedDay.Clear)?.date ?: (it as? RequestedDay.Unclear)?.guess }.distinct().singleOrNull())
    }

    private fun lastPartWithDay(reply: String, clock: Clock): String =
        reply.split(SENTENCES).lastOrNull { RequestedDay.find(it.trim(), clock) != RequestedDay.None }?.trim()?.trimEnd('?').orEmpty()

    // ---- Text -------------------------------------------------------------------------------------------------------

    private val SENTENCES = Regex("(?<=[.!?\\n])\\s+")
    private val PARTS = Regex("[,;.!?\\n]+(?=\\s|$)")
    private val CLAUSES = Regex("[,;.!?\\n]+(?=\\s|$)|:\\s|\\s[-\u2013\u2014]+\\s|\\s(?:and|then|but|so|because|cos)(?=\\s)")
    private val OPENER = Regex("^(?:(?:hey|hi|hello|kia ora|jandal|oh|um|ok|okay|right|sorry|actually|yeah|yes|no|please|just|also|and|well)\\b[ ,]*)+")
    private val MARKS = Regex("\\p{Mn}+")

    private fun clauses(text: String): List<String> = text.split(CLAUSES).map { it.trim().replace(OPENER, "") }.filter { it.isNotEmpty() }

    private fun normalize(text: String): String = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(MARKS, "")
        .replace('\u2019', '\'').replace('\u2018', '\'')
        .replace(Regex("\\b([ap])\\.m\\b\\.?"), "$1m").replace(Regex("\\bdont\\b"), "don't").replace(Regex("[ \\t\u00a0\u202f]+"), " ").trim()
}
