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

    fun isClockIntent(intentName: String?): Boolean = intentName in INTENTS

    internal sealed interface Decision {
        object Run : Decision

        /** The user said no. */
        object No : Decision

        /** [question] is asked after the model's answer. A yes runs [held]. [what] names it when it is not the first one. */
        data class Ask(val question: String, val held: Map<String, String>, val what: String) : Decision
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
        val isWanted = isAnswer || wants(text)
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
        val named = RequestedDay.find(text, clock)
        val other = (named as? RequestedDay.One)?.date
            // "Thursday" said on a Thursday can be today. A day whose time has passed is not what is meant.
            ?.takeIf { it != callDate && !(it == today.plusWeeks(1) && callDate == today) && it.atTime(time).isAfter(now) }
        if (isWanted && other == null && named != RequestedDay.Unclear) return Decision.Run

        val date = other ?: callDate?.takeIf { it.atTime(time).isAfter(now) } ?: defaultReminderDate(time, now)
        val held = args - "date" + ("day" to date.toString())
        val item = args["item"]?.trim()?.takeIf { intentName == "add_reminder" && it.isNotEmpty() }?.let { ": $it" }.orEmpty()
        val what = "${if (intentName == "set_alarm") "an alarm" else "a reminder"} for ${timeText(time)} on ${dayText(date)}$item"
        return if (isWanted) Decision.Ask("Did you mean ${dayText(date)}, ${timeText(time)}?", held, what) else ask(what, held)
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
        "^(?:oh |um )?(?:no|nah|nope|yeah nah|never ?mind|maybe later|later|not now|not yet|not today|not sure|another time|leave it|skip it|forget it|don't bother|all good|i'm (?:good|fine|all good))" +
            "(?: $POLITE| need| now| it| all good| not now)*$",
    )
    private val NO_COMMAND = Regex(
        "^(?:please )?(?:no need|(?:don't|do not) (?:set|remind|wake|bother|add|make|create|start|put)|i don't (?:need|want) (?:an?|any|the|that|another) (?:\\w+ )?(?:alarm|timer|reminder)s?|i don't (?:need|want) (?:it|that|one)$)\\b",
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
        return OFFER.containsMatchIn(reply) || (WAS_SET.containsMatchIn(reply) && (TIME.containsMatchIn(text) || RequestedDay.find(text, Clock.systemDefaultZone()) != RequestedDay.None))
    }

    // ---- Does the model's answer claim that something is set? -------------------------------------------------------

    private const val DONE = "(?:set|sorted|done|scheduled|added|saved|created|booked|noted|ready|covered|organi[sz]ed|handled|running|started|ticking|going|on it|in place|locked in)"
    private val CLAIM = Regex(
        "\\bi(?:'ve| have|'m| am)?(?: just| now| also| already| gone ahead and)* $DONE\\b|\\bi(?:'ll| will|'m going to| am going to) (?:remind|wake|let you know|ping|buzz|nudge|alert|set|make sure)\\b|" +
            "\\b(?:(?:it|that|everything|you|all)(?:'s| is|'re| are| has been| have been)|(?:alarm|reminder|timer|countdown)s?(?:'s| is| are| has been)?)(?: now| all| already)* $DONE\\b|\\b(?:alarm|reminder|timer|countdown) (?:for|will)\\b|" +
            "^(?:all |now )?$DONE\\b|\\bgot (?:it|you|that)\\b|\\bconsider it\\b|\\bno worries\\b|\\btaken care\\b|\\bgo(?:es)? off\\b",
    )
    private val NOT_A_CLAIM = Regex("\\?$|\\b(?:haven't|have not|hasn't|isn't|not|couldn't|can't|cannot|didn't)\\b")

    /** True when a sentence of [reply] can be read as "it is set". In doubt true: the app's question then stands alone. */
    fun claimsSet(reply: String): Boolean =
        normalize(reply).split(SENTENCES).any { CLAIM.containsMatchIn(it.trim()) && !NOT_A_CLAIM.containsMatchIn(it.trim()) }

    // ---- Text -------------------------------------------------------------------------------------------------------

    private val SENTENCES = Regex("(?<=[.!?\\n])\\s+")
    private val PARTS = Regex("[,;.!?\\n]+(?=\\s|$)")
    private val CLAUSES = Regex("[,;.!?\\n]+(?=\\s|$)|:\\s|\\s[-\u2013\u2014]+\\s|\\s(?:and|then|but|so|because|cos)(?=\\s)")
    private val OPENER = Regex("^(?:(?:hey|hi|hello|kia ora|jandal|oh|um|ok|okay|right|sorry|actually|yeah|yes|no|please|just|also|and|well)\\b[ ,]*)+")
    private val MARKS = Regex("\\p{Mn}+")

    internal fun normalize(text: String): String = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(MARKS, "")
        .replace('\u2019', '\'').replace('\u2018', '\'')
        .replace(Regex("\\b([ap])\\.m\\b\\.?"), "$1m").replace(Regex("\\bdont\\b"), "don't").replace(Regex("[ \\t\u00a0\u202f]+"), " ").trim()
}
