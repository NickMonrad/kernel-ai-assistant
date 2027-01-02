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
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * #3141: an alarm, a timer or a reminder that the model wants to set runs, unless
 *  - the user said no,
 *  - the message shows no wish for one and answers nothing that Jandal said, or
 *  - the message names another day than the call.
 * In the last two cases the app asks, and a yes runs the held call.
 *
 * ICU-safe, and only the start and the end of a long message are read.
 */
object ClockRequest {

    private val INTENTS = setOf("set_alarm", "set_timer", "add_reminder")
    internal const val MAX_READ = 1_000

    private val SET_INTENTS = setOf("set_alarm", "set_timer")

    fun isClockIntent(intentName: String?): Boolean = intentName in INTENTS

    internal sealed interface Decision {
        object Run : Decision

        /** The user said no. */
        object No : Decision

        /**
         * [question] is asked after the model's answer, or alone with [isWholeReply] (#3394). A yes, or a day ([heldAnswer]), runs [held].
         * [what] names it when it is not the first one.
         */
        data class Ask(val question: String, val held: Map<String, String>, val what: String, val isWholeReply: Boolean = false) : Decision
    }

    internal fun decide(
        intentName: String,
        args: Map<String, String>,
        userText: String?,
        previousReply: String?,
        clock: Clock = Clock.systemDefaultZone(),
    ): Decision {
        // No message: no turn is in progress.
        if (userText.isNullOrBlank()) return Decision.Run
        val text = normalize(if (userText.length > MAX_READ) userText.take(MAX_READ / 2) + "\n" + userText.takeLast(MAX_READ / 2) else userText)
        val isAnswer = isAnswer(text, previousReply)
        if (isNo(text, isAnswer)) return Decision.No
        // "Skip the alarm for 6am" (#3416) has the words of a request and wants none.
        val isWanted = isAnswer || (wants(text) && !(intentName in SET_INTENTS && AskedForClock.wantsNone(text)))
        if (intentName == "set_timer") {
            val seconds = args["duration_seconds"]?.trim()?.toLongOrNull()?.takeIf { it > 0 }
            return if (isWanted || seconds == null) Decision.Run else ask("a timer for ${durationText(seconds)}", args)
        }

        // The skill itself asks for a missing time.
        val time = args["time"]?.let { resolveTime(it) } ?: return Decision.Run
        val now = LocalDateTime.now(clock)
        val today = now.toLocalDate()
        val callText = args["day"]?.ifBlank { null } ?: args["date"]?.ifBlank { null }
        // A call without a day means the next time the clock shows that time.
        val callDate = if (callText == null) defaultReminderDate(time, now) else resolveCalendarDate(callText, clock)
        val named = namedDay(RequestedDay.withoutTaskDates(text, today), previousReply, callDate.takeIf { callText != null }, clock)
        val other = (named as? RequestedDay.One)?.date
            // "Thursday" said on a Thursday can be today. A day whose time has passed is not what is meant.
            ?.takeIf { it != callDate && !(it == today.plusWeeks(1) && callDate == today) && it.atTime(time).isAfter(now) }
        // "1 March 2025" has passed (#3322). A call for another day is asked about, and the question names that day.
        val hasPassed = named is RequestedDay.One && named.date.isBefore(today) && named.date != callDate
        if (isWanted && other == null && named != RequestedDay.Unclear && !hasPassed) return Decision.Run

        val date = other ?: callDate?.takeIf { it.atTime(time).isAfter(now) } ?: defaultReminderDate(time, now)
        val held = args - "date" + ("day" to date.toString())
        val item = args["item"]?.trim()?.takeIf { intentName == "add_reminder" && it.isNotEmpty() }?.let { ": $it" }.orEmpty()
        val what = "${if (intentName == "set_alarm") "an alarm" else "a reminder"} for ${timeText(time)} on ${dayText(date)}$item"
        val question = if (isWanted && !hasPassed) "Did you mean ${dayText(date)}, ${timeText(time)}?" else "Want me to set $what?"
        return Decision.Ask(question, held, what, isWholeReply = isWanted && asksOnlyForIt(text, clock))
    }

    /**
     * #3394: the message asks for the held call and for nothing else, so the question is the whole reply: what the model writes beside it
     * can only be about a thing that was not done. [text] is normalized.
     */
    internal fun asksOnlyForIt(text: String, clock: Clock): Boolean =
        text.split(CLAUSES).flatMap { it.split(ALSO) }.map { it.trim().replace(OPENER, "") }.filter { it.isNotEmpty() }.all { clause ->
            when {
                GIVE_ME.containsMatchIn(clause) -> false
                QUESTION.containsMatchIn(clause) && !TO_JANDAL.containsMatchIn(clause) -> false
                WISH.containsMatchIn(clause) -> true
                WONDERS.containsMatchIn(clause) || ASKS_MORE.containsMatchIn(clause) || ASKS_FOR.containsMatchIn(clause) -> false
                else -> TELLS.containsMatchIn(clause) || TIME.containsMatchIn(clause) || DURATION.containsMatchIn(clause) ||
                    RequestedDay.dates(clause, clock).isNotEmpty() || clause.count { it == ' ' } < 2
            }
        }

    /** "I have to move house", "my flight's early". */
    private val TELLS = Regex("^(?:i|we|my|our|it|there|the|he|she|they|that)\\b")

    /** "Help me plan my morning tomorrow" wants an answer. */
    private val ASKS_MORE = Regex("^(?:please )?(?:help|tell|explain|write|suggest|recommend|list|show|find|teach|describe|read|sing|play|convert|translate|calculate|work out|check|give|" +
        "get me|make me|define|spell|summari[sz]e|search|look up|google|turn|switch|call|text|send|message|email|open|stop|cancel|delete|plan|draft|compare|count|pick|choose|" +
        "remember|add (?!it\\b|that\\b|this\\b))\\b")

    /** "I need a good pancake recipe", "the weather for tomorrow". Not "I need to leave at 7", "I want it at 6" or "the weather is bad tomorrow". */
    private val ASKS_FOR = Regex(
        "^(?:i|we)(?:'d| would)? (?:really |just )?(?:need|want|like|love|fancy|could use|could do with)\\b(?! (?:to|it|one|that|this|an early|(?:(?:an?|some) )?(?:good |decent )?(?:night's )?sleep)\\b)|" +
            "^(?:(?:the|an?|some|any|my|today's|tomorrow's) )?(?:\\w+ )?(?:weather|forecast|news|headlines|traffic|recipes?|jokes?|tips|ideas|directions|scores?)\\b" +
            "(?!'s\\b| (?:is|are|was|looks?|says?|will)\\b)",
    )
    private val GIVE_ME = Regex("^(?:please )?give (?:me|us) an?\\b(?!.*\\b(?:alarms?|timers?|reminders?|countdown|wake|nudge|buzz|ping|shout|call|yell|poke|prod|heads)\\b)")
    private val ALSO = Regex("\\s(?:also|plus)(?=\\s)")
    private val WONDERS = Regex("^(?:i|we)\\b.*\\b(?:know|wonder|wondering|curious)\\b")

    /**
     * #3394: the call to run when [text] answers its question with a day ("tomorrow", "yes, Sunday", "no, today"), with or without the
     * time of the call. Null for anything else: a plain yes ([isYes]), another time, or another request.
     */
    fun heldAnswer(held: Map<String, String>, text: String, clock: Clock = Clock.systemDefaultZone()): Map<String, String>? {
        if (text.length > 80 || '?' in text) return null
        val key = listOf("day", "date").firstOrNull { it in held } ?: return null
        val heldDate = runCatching { LocalDate.parse(held.getValue(key)) }.getOrNull() ?: return null
        val said = normalize(text)
        if (QUESTION.containsMatchIn(said)) return null
        val named = RequestedDay.find(said, clock)
        val withoutDay = RequestedDay.withoutDays(said)
        val times = TIME.findAll(withoutDay).map { it.value }.toList()
        if (named == RequestedDay.Unclear || (named == RequestedDay.None && times.isEmpty())) return null
        if (!TIME.replace(withoutDay, " ").split(NOT_LETTERS).all { it.isEmpty() || it in ANSWER_WORDS }) return null
        val time = held["time"]?.let { resolveTime(it) }
        if (time != null && (LATER_IN_DAY.containsMatchIn(said) && time.hour < 12 || "morning" in said && time.hour >= 12)) return null
        if (!times.all { isSameTime(if (Regex("\\bat $it$").containsMatchIn(withoutDay.trim())) onTheHour(it) else it, time) }) return null
        // "Sunday" is the Sunday in the question, also on a Sunday. "Sunday the 10th" has a date of its own.
        val weekday = heldDate.dayOfWeek.name.lowercase()
        val isOnlyWeekday = weekday in said && RequestedDay.find(said.replace(weekday, " "), clock) == RequestedDay.None
        val date = (named as? RequestedDay.One)?.date?.takeUnless { isOnlyWeekday } ?: heldDate
        val now = LocalDateTime.now(clock)
        val isAhead = if (time == null) !date.isBefore(now.toLocalDate()) else date.atTime(time).isAfter(now)
        return if (isAhead) held + (key to date.toString()) else null
    }

    /** True when the day and time of a held call are behind us, so a late yes must not run it. A timer never passes. */
    fun hasPassed(held: Map<String, String>, clock: Clock = Clock.systemDefaultZone()): Boolean {
        val date = (held["day"] ?: held["date"])?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return false
        val now = LocalDateTime.now(clock)
        val time = held["time"]?.let { resolveTime(it) } ?: return date.isBefore(now.toLocalDate())
        return !date.atTime(time).isAfter(now)
    }

    /** "At 3" and "at seven" are 3:00 and 7:00. A number without "at" can be a date: "Sunday the 10". */
    private fun onTheHour(said: String): String {
        val hour = said.toIntOrNull() ?: HOURS.indexOf(said) + 1
        return if (hour in 1..12) "$hour:00" else said
    }

    private val HOURS = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve")

    private fun isSameTime(said: String, held: LocalTime?): Boolean {
        val time = resolveTime(said) ?: return false
        if (held == null || time.minute != held.minute) return false
        return time.hour == held.hour || (said.none { it == 'm' } && time.hour % 12 == held.hour % 12)
    }

    private val NOT_LETTERS = Regex("[^a-z']+")
    private val LATER_IN_DAY = Regex("\\b(?:tonight|evening|afternoon|arvo)\\b")
    private val ANSWER_WORDS = setOf(
        "yes", "yeah", "yep", "yup", "ok", "okay", "sure", "please", "correct", "right", "no", "nah", "nope", "sorry", "actually", "i", "meant", "mean", "said",
        "want", "it", "it's", "that's", "is", "make", "for", "on", "at", "the", "um", "oh", "thanks", "thank", "you", "cheers", "ta", "jandal", "mate",
        "morning", "evening", "afternoon", "arvo", "fine", "good", "great", "then",
    )

    /**
     * The day that the message names. When it names none and Jandal just offered one, the call must have an offered day ([callDate],
     * null when the call has none), whatever the words of the answer. A full request of its own is no answer.
     */
    internal fun namedDay(text: String, previousReply: String?, callDate: LocalDate?, clock: Clock): RequestedDay {
        val named = RequestedDay.find(text, clock)
        val reply = previousReply?.let { normalize(it.takeLast(MAX_READ)) }.orEmpty()
        if (named != RequestedDay.None || !OFFER.containsMatchIn(reply) || (OWN_REQUEST.containsMatchIn(text) && TIME.containsMatchIn(text))) return named
        val offered = reply.split(SENTENCE_END).filter(OFFER::containsMatchIn).flatMap { RequestedDay.dates(it, clock) }.distinct()
            .ifEmpty { RequestedDay.dates(reply, clock) }
        return when {
            offered.isEmpty() || (null !in offered && callDate in offered) -> RequestedDay.None
            null in offered -> RequestedDay.Unclear
            else -> RequestedDay.One(offered.filterNotNull().min())
        }
    }

    private fun ask(what: String, held: Map<String, String>) = Decision.Ask("Want me to set $what?", held, what)

    internal fun dayText(date: LocalDate): String =
        date.format(DateTimeFormatter.ofPattern("EEEE d MMMM", DateTimeDisplaySettings.current().locale))

    internal fun timeText(time: LocalTime): String =
        JandalDateTimeFormat.formatTime(time, DateTimeDisplaySettings.current()).replace(":00 ", " ")

    private fun durationText(seconds: Long): String =
        listOf(seconds / 3600 to "hour", seconds % 3600 / 60 to "minute", seconds % 60 to "second").filter { it.first > 0 }
            .joinToString(" ") { (n, unit) -> if (n == 1L) "1 $unit" else "$n ${unit}s" }

    // ---- Does the user want one? ------------------------------------------------------------------------------------

    private const val HOUR = "(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)"
    private val TIME = Regex(
        "\\b(?:(?:half|quarter) (?:past|to) |half )?(?:\\d{1,2}(?:[:.]\\d{2})?(?: ?[ap]m)?|$HOUR)\\b(?! ?(?:%|percent|people|times|km))|\\b(?:noon|midday|midnight)\\b",
    )
    private val DURATION = Regex("\\b(?:\\d+|an?|half an|few|$HOUR|\\w+teen|twenty|thirty|forty|fifty)[ -]?(?:sec(?:ond)?s?|min(?:ute)?s?|hrs?|hours?)\\b")
    private val WISH = Regex(
        "\\b(?:wak(?:e|ing|en)|woken|alarms?|timers?|countdown|count down|remind\\w*|alert|nudge|notify|ping|buzz|poke|prod|rouse|warn|time me|" +
            "let (?:me|us) (?:forget|sleep|oversleep|miss|know)|tell (?:me|us) (?:when|at)|give (?:me|us) an?|make sure (?:i|we)|get me up|be up|" +
            "when it's|can't (?:be|afford|forget|miss)|keep me|yell at me)\\b|" +
            "^(?:please |then |now |just )*(?:set|start|do|put|make|try) (?:it|one|that|another|the same|a new)\\b",
    )
    /** "Wake me at 7", "add golf at 3": it starts with the request. "Rightio, 3 then" and "set it for 3" answer. */
    private val OWN_REQUEST = Regex(
        "^(?:(?:please|hey|hi|jandal|actually|instead|also|now|just|(?:can|could|will|would) you|(?:i|we)(?:'d)? (?:need|want|like)(?: to)?|be|get|set|start|put|make|do|an?|the|new|another)[ ,]+)*" +
            "(?:wak(?:e|en)|woken|alarm|timer|countdown|remind|reminder|nudge|notify|ping|buzz|(?:add|put|book|schedule|pop|create) (?!it\\b|that\\b|this\\b|one\\b))",
    )
    private val NEED = Regex("\\b(?:(?:need|want|have|got|like|love) to|gotta|must(?:n't)?)\\b")
    private val QUESTION = Regex(
        "^(?:what|how|why|which|who|where|when (?:is|are|do|does|did|should|will|would|can)|should|shall|do|does|did|is|are|am|was|were|has|had|have|will|would|can|could|may)\\b",
    )
    private val TO_JANDAL = Regex("^(?:(?:can|could|will|would|may) (?:you|i|we)|(?:what|how) about|what if you|shall we|why don't you|are you able|do you (?:mind|think you)|would it be|is (?:it|there) (?:ok|possible|any chance))\\b")
    private val PAST_OR_HABIT = Regex("\\b(?:was|were|had|did|didn't|went|woke|rang|slept|used to|already|always|usually|never|hate|yesterday|last (?:night|week)|ago|been|took|drove|\\w+ed for)\\b|^(?:i|we) have (?:an?|the|my)\\b")

    /** "I have a dentist visit at 3": what is so, not a wish. */
    private val STATEMENT = Regex("\\b(?:is|are|has|have|start|starts|finish|finishes|open|opens|leave|leaves|comes|close|closes|like|likes|think|got)\\b|'(?:s|ve|re|m)\\b")

    private fun wants(text: String): Boolean {
        val clauses = text.split(CLAUSES).map { it.trim().replace(OPENER, "") }.filter { it.isNotEmpty() }
        val open = clauses.filterNot { (QUESTION.containsMatchIn(it) && !TO_JANDAL.containsMatchIn(it)) || PAST_OR_HABIT.containsMatchIn(it) }
        val hasQuestion = clauses.any { QUESTION.containsMatchIn(it) && !TO_JANDAL.containsMatchIn(it) }
        return open.any { WISH.containsMatchIn(it) || (NEED.containsMatchIn(it) && TIME.containsMatchIn(text)) } ||
            // Hints: "cake's in, 25 minutes", "7 sharp".
            (!hasQuestion && open.any { DURATION.containsMatchIn(it) || (TIME.containsMatchIn(it) && !STATEMENT.containsMatchIn(it)) })
    }

    // ---- Is it an answer, a yes or a no? ----------------------------------------------------------------------------

    private const val YES = "(?:yes|yeah|yep|yup|ya|aye|ae|ka pai|sure(?: thing)?|ok|okay|great|cool|awesome|sweet(?: as)?|choice|perfect|lovely|nice|alright|all right|" +
        "good idea|great idea|good call|sounds (?:good|great)|that works|that(?:'d| would) be (?:good|great|lovely|nice|perfect)|please(?: do)?|do it|do that|set it|go (?:ahead|for it|on)|" +
        "absolutely|definitely|of course|why not|correct|that's right|exactly)"
    private const val POLITE = "(?:thanks|thank you|cheers|ta|jandal|mate|then|heaps|so much|a lot)"
    private val ONLY_YES = Regex("^(?:$POLITE[ ,.!]+)?$YES(?:[ ,.!]+(?:$YES|$POLITE))*[ ,.!]*$")
    private val NO = Regex(
        "^(?:oh |um )?(?:no|nah|nope|yeah nah|never ?mind|maybe later|later|not now|not yet|not today|not sure|another time|leave it|skip it|forget it|(?:please )?don't|do not|don't bother|all good|i'm (?:good|fine|all good))" +
            "(?: $POLITE| need| now| it| all good| not now)*$",
    )
    private val NO_COMMAND = Regex(
        "^(?:(?:no|nah|nope) (?:don't|do not)(?! (?:let|forget|miss)\\b)|(?:please )?(?:no need|(?:don't|do not) (?:set|remind|wake|bother|worry|add|make|create|start|put)|i don't (?:need|want) (?:an?|any|the|that|another) (?:\\w+ )?(?:alarm|timer|reminder)s?|i don't (?:need|want) (?:it|that|one)$))\\b",
    )

    /** "Don't wake me until 9", "don't set it for 7 but 8": a request. */
    private val CONTRAST = Regex("\\b(?:but|instead|until|till|before|after|make it|just|only|unless)\\b")
    private val THANKS = Regex("^$POLITE(?: $POLITE| for [^0-9]{1,40})*$")
    private val THANKED = Regex("\\b(?:thanks|thank you|cheers|ta)\\b")
    private val ACKNOWLEDGED = Regex("^(?:$YES|$POLITE)(?: (?:$YES|$POLITE))*$")
    private val WAS_SET = Regex("\\b(?:alarm|timer|reminder)s?\\b.*\\b(?:set|added)\\b|\\b(?:set|added)\\b.*\\b(?:alarm|timer|reminder)s?\\b|\\bremind you\\b|\\bwake you\\b")
    private val OFFER = Regex("\\?|\\b(?:i can|i could|let me know|just say|if you(?:'d)? (?:like|want))\\b")

    /** True when [text] is only a yes. The app runs the held call for it. */
    fun isYes(text: String): Boolean = text.length <= 80 && ONLY_YES.matches(normalize(text))

    /** True when [text] is only a no. */
    fun isNo(text: String): Boolean = text.length <= 80 && isNo(normalize(text), isAnswer = true)

    /** A no, or thanks with nothing to answer. Any part that says something else makes it a request: "not 7, 8". */
    private fun isNo(text: String, isAnswer: Boolean): Boolean {
        val parts = text.split(PARTS).map { it.trim() }.filter { it.isNotEmpty() }
        val noes = parts.count { NO.matches(it) || (NO_COMMAND.containsMatchIn(it) && !CONTRAST.containsMatchIn(it) && TIME.findAll(it).count() < 2) }
        val thanks = parts.count { THANKS.matches(it) || (ACKNOWLEDGED.matches(it) && THANKED.containsMatchIn(it)) }
        val rest = parts.count { ACKNOWLEDGED.matches(it) && !THANKED.containsMatchIn(it) && !THANKS.matches(it) }
        return noes + thanks + rest == parts.size && (noes > 0 || (thanks > 0 && !isAnswer))
    }

    /** A short reply to a question or an offer, or a correction of what was just set. A question of the user's own is neither. */
    private fun isAnswer(text: String, previousReply: String?): Boolean {
        if (previousReply.isNullOrBlank() || text.split(" ").size > 12) return false
        if (QUESTION.containsMatchIn(text) && !TO_JANDAL.containsMatchIn(text)) return false
        val reply = normalize(previousReply.takeLast(MAX_READ))
        // "I didn't hear my alarm this morning" (#3418) names a day and corrects nothing.
        return OFFER.containsMatchIn(reply) || (WAS_SET.containsMatchIn(reply) && !AskedForClock.wantsNone(text) && (TIME.containsMatchIn(text) || RequestedDay.find(text, Clock.systemDefaultZone()) != RequestedDay.None))
    }

    // ---- What the model's answer says is set, but is not -------------------------------------------------------

    private const val DONE = "(?:set|added|saved|created|scheduled|made|put|started|booked)"
    private const val THING = "(?:alarm|timer|countdown|reminder)s?"
    private val CLAIM = Regex(
        "\\bi(?:'ve| have|'m| am)?(?: just| now| also| already| gone ahead and)* (?:(?:set|added|saved|created|scheduled) (?:it|that)\\b|$DONE (?:another )?one\\b(?= for\\b|[.!]*$)|$DONE (?:[\\w'-]+ ){0,5}$THING\\b)|" +
            "\\bi(?:'ll| will|'m going to| am going to) (?:remind|wake|alert) you\\b|\\bi(?:'ll| will) set (?:it|that|(?:[\\w'-]+ ){0,3}$THING)\\b|" +
            "\\b$THING(?: (?!(?:is|are|has|have|so|and|the|which|until|but|then|while) )[\\w':.,-]+){0,8}(?:'s| is| are| has been| have been)(?: now| all| already)* (?:$DONE|running)\\b|" +
            "\\b(?:it|that|everything)(?:'s| is| has been)(?: now| all| already)* set(?= (?:for|up)\\b|[.!]*$)|" +
            // "There you go, an alarm set for 6:30 am" (#3394). "It helps to have an alarm set for 7" is advice.
            "(?:^|[,!] |\\bgo )(?:an?|your|the) (?:[\\w'-]+ ){0,3}$THING (?:all )?set (?:for|up)\\b",
    )

    /** "Done!", "All set.", "Alarm set for 3 pm.": short for "it is set". */
    private val DONE_ALONE = Regex("^(?:(?:you're |you are )?all )?(?:done|set|sorted)[.!]*$|^$THING set(?: for\\b.*|[.!]*)$")

    /** "Once your alarm is set", "I'll set it if you like", a question, a "not". */
    private val NOT_A_CLAIM = Regex("\\?$|\\b(?:haven't|have not|hasn't|isn't|not|couldn't|can't|cannot|didn't|if|once|when|until|after|before|make sure|check|ensure|whether)\\b")

    /** [reply] without the sentences for which [isClaim] is true. By default those that say an alarm, a timer or a reminder is set. */
    fun withoutClaims(reply: String, isClaim: (String) -> Boolean = ::claimsSet): String {
        val ends = SENTENCE_END.findAll(reply).map { it.range.last + 1 }.toList() + reply.length
        return (listOf(0) + ends).zipWithNext { from, to -> reply.substring(from, to) }.filterNot { isClaim(it.trim()) }.joinToString("").trim()
    }

    private fun claimsSet(sentence: String): Boolean {
        val text = normalize(sentence)
        return DONE_ALONE.matches(text) || (CLAIM.containsMatchIn(text) && !NOT_A_CLAIM.containsMatchIn(text))
    }

    // ---- The length that the message gives (#3347) -------------------------------------------------------------------

    private const val COUNT = "\\d+|(?:$WRITTEN_TENS)(?:[ -](?:$WRITTEN_UNITS))?|$WRITTEN_TEENS|ten|$WRITTEN_UNITS"
    /** "An hour", "a minute". Not "a second": that is mostly another timer. */
    private const val ONE_UNIT = "an?(?= (?:hour|hr|minute|min)\\b)"
    private const val UNIT = "hours?|hrs?|minutes?|mins?|seconds?|secs?"
    private const val LENGTH_START = "(?<![\\w.:/-])($COUNT|$ONE_UNIT)[ -]?"
    private const val LENGTH = "$LENGTH_START($UNIT)\\b"
    private const val POLITE_END = "[ ,.!?]*(?:(?:please|thanks|thank you|cheers)[ .!?]*)?$"
    /** What may follow a length. "Sooner", "left" and "before" make it another one. */
    private const val LENGTH_ENDS = "(?= ?(?:$|[,.;!?\\n]|(?:please|thanks|thank you|cheers|for|called|named|and|now)\\b))"

    /** Every number in a message, and the words and signs for a part of one. */
    private val QUANTITY = Regex("\\d+|\\b(?:$COUNT|$ONE_UNIT|half|quarters?|hundred|thousand)\\b|\\p{No}")
    private val TIME_UNIT = Regex("\\b(?:hours?|hrs?|minutes?|mins?|seconds?|secs?)\\b")

    /** #3347: the length that a correction says the model gave when it gave none usable. Any length the reply names for a timer is wrong. */
    internal const val NO_TIMER_LENGTH = -1L

    /** #3347: the message has a number, and no time unit: "set a timer for 3 eggs". A unit key in the call is then a guess. */
    internal fun hasNumberButNoTimeUnit(userText: String?): Boolean {
        if (userText.isNullOrBlank() || userText.length > MAX_READ) return false
        val text = normalize(userText)
        return QUANTITY.containsMatchIn(text) && !TIME_UNIT.containsMatchIn(text)
    }
    private val TIMER_LENGTHS = listOf(
        // "17 min timer", "17 minute egg timer" and the mis-heard "17 mine timer". Not "3 minutes start timer".
        Regex("$LENGTH_START($UNIT|mines?)(?:(?<!s) \\w+)? timer\\b"),
        Regex("\\btimer for (?:about )?$LENGTH$LENGTH_ENDS"),
        Regex("\\btimer for ($COUNT)$POLITE_END"),
    )
    private val MAKE_IT_LENGTH = Regex("\\bmake it $LENGTH$LENGTH_ENDS")
    /** The whole message is the length ("3 minutes"): an answer to a question about a timer's length, and only that. */
    private val WHOLE_MESSAGE_LENGTH = Regex("^$LENGTH$POLITE_END")
    private val HOW_LONG_ASKED = Regex("\\bhow long (?:should|for)\\b")

    /**
     * #3347: the one length, in seconds, that [userText] gives for a timer. Null when it isn't in one of the forms above, or when the message
     * has another number or a fraction. A number without a unit is minutes. "Make it 5 minutes" needs a timer in the message or in [previousReply].
     */
    internal fun timerLengthInMessage(userText: String?, previousReply: String? = null): Long? {
        if (userText.isNullOrBlank() || userText.length > MAX_READ) return null
        // "Set my ten minute timer to fifteen minutes": never the old length.
        TimerWording.newLengthOf(userText)?.let { return it }
        val text = normalize(userText)
        if (QUANTITY.findAll(text).count() != 1) return null
        val match = TIMER_LENGTHS.firstNotNullOfOrNull { it.find(text) }
            ?: MAKE_IT_LENGTH.find(text)?.takeIf { "timer" in text || previousReply?.contains("timer", ignoreCase = true) == true }
            ?: WHOLE_MESSAGE_LENGTH.find(text)?.takeIf { askedHowLong(previousReply) }
            ?: return null
        return seconds(match.groupValues[1], match.groupValues.getOrElse(2) { "" }).takeIf { it in 1..Int.MAX_VALUE }
    }

    /** The reply before asked how long a timer should be ("How long should the timer be?"). "How long have the eggs been on?" is no ask. */
    private fun askedHowLong(previousReply: String?): Boolean =
        previousReply != null && previousReply.lowercase().let { "timer" in it && HOW_LONG_ASKED.containsMatchIn(it) }

    private fun seconds(count: String, unit: String): Long {
        val number = count.toIntOrNull() ?: writtenQuantity(count.lowercase()) ?: return 0
        return number * when (unit.take(1).lowercase()) { "h" -> 3600L; "s" -> 1L; else -> 60L }
    }

    private val REPLY_LENGTH = Regex("$LENGTH|(?<=\\bfor )($COUNT)(?=\\W*$)", RegexOption.IGNORE_CASE)
    private val THEN_TIMER = Regex("^ (?:\\w+ )?(?:timer|countdown)\\b", RegexOption.IGNORE_CASE)
    /** "Your other timer has 7 minutes left": another timer's length, or one that is still running, stays as it is. */
    private val OTHER_TIMER = Regex("\\b(?:other|still)\\b")
    /** What [claimsSet] does not know: "Your 7-minute timer", "Starting a timer", "It'll ring in …". Not advice: "Set a timer for 7 minutes". */
    private val OWN_TIMER = Regex(
        "\\byour (?:[\\w-]+ ){0,2}(?:timer|countdown)\\b|\\b(?:timer|countdown)(?::|(?:'s| is)?(?: now)? (?:set|started|running|on)\\b)|" +
            "\\b(?:starting|setting|started) (?:a|an|the|your) (?:[\\w-]+ ){0,3}(?:timer|countdown)\\b|\\bcounting down\\b|" +
            "\\b(?:it|i)(?:'ll| will) (?:\\w+ )?(?:ring|go off|buzz|beep|alert|remind|let you know)\\b",
    )

    /**
     * #3347: [reply] with the [right] length where it gives the [wrong] one for the timer that was set, and the app's own line first when it
     * gives neither. Only the words about that timer change: "boil them for 7 minutes" stays. Lengths are in seconds.
     */
    internal fun withTimerLength(reply: String, wrong: Long, right: Long): String {
        val length = durationText(right)
        val ends = CLAUSES.findAll(reply).map { it.range.last + 1 }.toList() + reply.length
        var isTimer = false
        var saysLength = false
        val text = (listOf(0) + ends).zipWithNext { from, to -> reply.substring(from, to) }.joinToString("") { clause ->
            // "Timer's set, 7 minutes."
            isTimer = !OTHER_TIMER.containsMatchIn(normalize(clause)) &&
                (claimsSet(clause) || OWN_TIMER.containsMatchIn(normalize(clause)) || (isTimer && REPLY_LENGTH.replace(clause, "").none(Char::isLetter)))
            if (!isTimer) return@joinToString clause
            var total = 0L
            REPLY_LENGTH.replace(clause) { said ->
                val (count, unit, bare) = said.destructured
                val given = seconds(count.ifEmpty { bare }, unit)
                val wrongOne = wrong < 0 || given == wrong
                total += if (wrongOne) right else given
                when {
                    !wrongOne -> said.value
                    THEN_TIMER.containsMatchIn(clause.substring(said.range.last + 1)) -> length.removeSuffix("s")
                    else -> length
                }
            }.also { if (total == right) saysLength = true }
        }
        return if (saysLength) text else "Timer set for $length.\n\n$text".trim()
    }

    // ---- Text -------------------------------------------------------------------------------------------------------

    /** Not after the "p.m." of "3 p.m. on Tuesday". */
    private val SENTENCE_END = Regex("(?<=[.!?\\n])(?:(?<![AaPp]\\.[Mm]\\.)|(?=\\s+(?!(?:Mon|Tues|Wednes|Thurs|Fri|Satur|Sun)day)\\p{Lu}))\\s+")
    private val PARTS = Regex("[,;.!?\\n]+(?=\\s|$)")
    private val CLAUSES = Regex("[,;.!?\\n]+(?=\\s|$)|:\\s|\\s[-\u2013\u2014]+\\s|\\s(?:and|then|but|so|because|cos)(?=\\s)")
    private val OPENER = Regex("^(?:(?:hey|hi|hello|kia ora|jandal|oh|um|ok|okay|right|sorry|actually|yeah|yes|no|please|just|also|and|well)\\b[ ,]*)+")
    private val MARKS = Regex("\\p{Mn}+")

    internal fun normalize(text: String): String = Normalizer.normalize(joinSplitMeridiem(text).lowercase(), Normalizer.Form.NFD).replace(MARKS, "")
        .replace('\u2019', '\'').replace('\u2018', '\'')
        .replace(Regex("\\b([ap])\\.m\\b\\.?"), "$1m").replace(Regex("\\bdont\\b"), "don't").replace(Regex("[ \\t\u00a0\u202f]+"), " ").trim()
}
