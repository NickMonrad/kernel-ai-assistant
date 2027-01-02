package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.natives.SaveThat
import com.kernel.ai.core.skills.natives.UnaskedSecrets
import com.kernel.ai.core.skills.natives.defaultReminderDate
import com.kernel.ai.core.skills.natives.resolveTime
import java.time.Clock
import java.time.LocalDateTime

/**
 * #3298: "We're moving house tomorrow. Set an alarm for 6am." asks for the alarm, and the words beside it are only what is so. The router
 * refused that, since it did not know the statement. This says which words are such a statement ([isBeside]) and which day they give the
 * request ([dayFor]). Only alarms, timers and reminders are read with it: what sends, deletes or changes a setting keeps its older rules.
 *
 * A statement is known by its shape ([RouterClauses.isPlainStatement]). What may be about the request, a danger, a question, a condition, a
 * quote or what somebody said is none, and the message goes where it went before. ICU-safe: no lookbehind.
 */
internal object StatementBesideClock {

    val INTENTS = setOf("set_alarm", "set_timer", "add_reminder")

    private val QUOTE_OR_PASTE = Regex("[\"\u201C\u201D\u00AB\u00BB\n]")

    /** False for a quote, a paste, a code to keep out, and words about somebody in danger. */
    fun mayRead(text: String): Boolean = text.length <= RouterClauses.PASTE_CHARS && !QUOTE_OR_PASTE.containsMatchIn(text) &&
        !EmergencyCall.tellsOfHarm(text) && !UnaskedSecrets.namesOne(text)

    private const val OPENERS = "(?:(?:and|also|so|then|now|ok|okay|hey|hi|please|just|jandal)[ ,]+)*"
    private const val CLOCK_THING = "(?:alarms?|timers?|reminders?|countdown|wake[- ]up(?: call)?)"

    /** The ways to ask without a command verb at the start: "I need an alarm for 7am", "timer for 10 minutes", "can I get …", "would you mind …". */
    private val REQUEST_RE = Regex(
        "^$OPENERS(?:" +
            "(?:i|we)(?: (?:just|really|also|only))* (?:need|want|could (?:use|do with)) (?:an?|another|one|some|two|three|\\d+|to|you to|$CLOCK_THING)\\b" +
            "|(?:i|we)(?:['\u2019]d| would)(?: (?:just|really|also))* (?:like|love) (?:an?|another|one|some|two|three|\\d+|to|you to)\\b" +
            "|(?:can|could|may) (?:i|we) (?:please |just )*(?:get|have|set|make|add|start|put|do)\\b" +
            "|(?:can|could|will|would) you (?:please |just |also |possibly )*(?:get|give|set|make|add|start|put|do|wake|remind|time|create|chuck)\\b" +
            "|(?:would|do) you mind \\p{L}+ing\\b" +
            "|(?:i|we)(?:['\u2019]ll| will|['\u2019](?:m|re) going to) need (?:an?|another|to)\\b|(?:i|we)['\u2019]d better set\\b" +
            "|(?:my|the) $CLOCK_THING for (?!.*$ALREADY).*\\bplease[.!]*$" +
            "|(?:get|give|wake|time|remind) (?:me|us)\\b" +
            "|(?!(?:my|the|this|that|your|his|her|our|their|no|any|mum|dad|i|we|he|she|they|it|you|there)\\b)(?:(?!(?:is|was|are|were|has|have|had|will|did|does|said|says|wants|needs|used|went|got|not|never|set|sets|turned|the|my)\\b)[\\p{L}\\d:.'\u2019-]+ ){0,4}?$CLOCK_THING(?![\\p{L}'\u2019])(?!.*$ALREADY))",
        RegexOption.IGNORE_CASE,
    )

    /** "Alarm for 6am went off", "a timer for 10 minutes is running": words about it. */
    private const val ALREADY = "(?:\\b(?:is|was|are|were|has|have|had|will|won|went|goes|did|didn|does|doesn|isn|wasn|rang|rings|woke|wakes|never|already|finished|ended|stopped|started|failed|worked|works|sounded|beeped|buzzed|expired)\\b)"

    /** True when [part], which the router reads as an alarm, a timer or a reminder, asks for one. "My alarm for 6am didn't go off" does not. */
    fun isRequest(part: String): Boolean = part.trim().let { RouterClauses.hasHead(it) || REQUEST_RE.containsMatchIn(it) }

    private val SENTENCE_START = Regex("[?!]\\s+|\\.\\s+(?=\\p{Lu})|(?:[^m]|[^ap.\\s\\d]m)\\.\\s+")
    private val ASKS_JANDAL = Regex("(?:^|[,;]\\s*|\\b(?:so|and|then|please|jandal|now|also)[ ,]+)(?:(?:can|could|will|would|may) (?:you|i|we)|do you mind)\\b", RegexOption.IGNORE_CASE)

    /** True when [text], with its "can you", has a question that is no polite request: "Is there an alarm for 6am?", "An alarm for 6am?" */
    fun asksOtherwise(text: String): Boolean = text.indices.filter { text[it] == '?' }.any { end ->
        val before = text.substring(0, end)
        !ASKS_JANDAL.containsMatchIn(before.substring(SENTENCE_START.findAll(before).lastOrNull()?.range?.last?.plus(1) ?: 0))
    }

    private val TOMORROW_WORD = Regex("\\b(?:tomorrow|tomorow|tommorow|tmrw|tomoz)\\b", RegexOption.IGNORE_CASE)
    private val PAST = Regex("\\b(?:was|were|wasn['\u2019]?t|weren['\u2019]?t|had|since|yesterday|ago|last (?:night|week|weekend|month|year|time|\\p{L}+day))\\b", RegexOption.IGNORE_CASE)

    private val PAST_VERB = Regex("\\b(?!(?:need|tired|excited)\\b)\\p{L}{2,}ed\\b", RegexOption.IGNORE_CASE)

    /** "It was moved to Sunday", "we booked a table on Saturday": the day is still to come. */
    private val AHEAD = Regex(
        "\\b(?:to|for|until|till?) (?:(?:this|next|the) )?(?:mon|tues|wednes|thurs|fri|satur|sun)day\\b|\\b(?:booked|invited|planned|scheduled|rostered|moved|changed|postponed|supposed|expected)\\b",
        RegexOption.IGNORE_CASE,
    )

    private fun namesDayAhead(statement: String): Boolean = TOMORROW_WORD.containsMatchIn(statement) || AHEAD.containsMatchIn(statement)

    /** "I was late on Monday" names a day that is over, so the request does not get it. */
    fun isOver(statement: String): Boolean = PAST.containsMatchIn(statement) && !namesDayAhead(statement)

    /**
     * True when the older rules ran the request and their day stays: "It's bin day tomorrow. Remind me at 8pm to put the bins out." is for
     * tonight, and a statement about the past gives no day.
     */
    fun keepsOlderDay(statement: String, intent: MatchedIntent, said: RequestedDay, clock: Clock): Boolean {
        if (isOver(statement) || (PAST_VERB.containsMatchIn(statement) && !namesDayAhead(statement))) return true
        val time = intent.params["time"]?.let(::resolveTime) ?: return false
        return time.hour >= 12 && said == RequestedDay.One(LocalDateTime.now(clock).toLocalDate().plusDays(1))
    }

    /** True when [part] of [text] is a statement, a greeting or thanks, so that the request beside it stands as it was said. */
    fun isBeside(text: String, part: String, isAfter: Boolean): Boolean {
        if (RememberTurn.isThanks(part) || (part.any(Char::isLetter) && SaveThat.isGreeting(part))) return true
        val end = text.indexOf(part).takeIf { it >= 0 }?.plus(part.length) ?: return false
        if (text.startsWith("?", end) || !RouterClauses.isPlainStatement(part) || RememberTurn.commandTakeBack(part) != null) return false
        return !isAfter || !OverheardSpeech.refersBack(OWN_NEED.replaceFirst(part, "I "))
    }

    /** "I need to be up early" and "we have to leave at 7" are about the speaker. "I need it later" is about the alarm. */
    private val OWN_NEED = Regex("^(?:i|we)(?:['\u2019]ve)? (?:(?:really|also|just) )?(?:have|need|want|got) to (?:be|go|leave|get|catch)\\b", RegexOption.IGNORE_CASE)

    private val TIME_OR_NUMBER = Regex(
        "\\d|\\b(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|thirty|forty|fifty|half|noon|midday|midnight|hour)\\b", RegexOption.IGNORE_CASE,
    )

    fun hasNumber(statement: String): Boolean = TIME_OR_NUMBER.containsMatchIn(statement)

    /** True when [statement] may give what the request leaves out: "Set an alarm. I need to be up at 6." */
    fun tellsWhen(statement: String, clock: Clock): Boolean = hasNumber(statement) || dayIn(statement, clock) != RequestedDay.None

    fun dayIn(words: String, clock: Clock): RequestedDay = RequestedDay.find(ClockRequest.normalize(words), clock)

    enum class Day {
        /** The request needs no day, or its next time is on that day. */
        FITS,

        /** The request is for tomorrow. */
        TOMORROW,

        /** Two days are possible: the model gets the message, and [ClockRequest] lets a call for that day run and asks about any other. */
        UNCLEAR,
    }

    /**
     * The day that [said], the day of the statement, gives the request [part], which the router reads as [intent]. An alarm in the morning is
     * for the morning of what was said: "I've got a flight tomorrow. Set an alarm for 5am." at 4 am is tomorrow. Before 3 am "tomorrow" can be
     * the day that has just begun (#3394).
     */
    fun dayFor(said: RequestedDay, part: String, intent: MatchedIntent, clock: Clock): Day {
        val bare = intent.params[BARE_TIME_PARAM]
        val time = (intent.params["time"] ?: bare)?.let(::resolveTime)
        val hasOwnDay = intent.params["day"] != null || RepeatWords.PARAM in intent.params || dayIn(part, clock) != RequestedDay.None
        if (said == RequestedDay.None || intent.intentName == "set_timer" || time == null || hasOwnDay) return Day.FITS
        val date = (said as? RequestedDay.One)?.date ?: return Day.UNCLEAR
        val now = LocalDateTime.now(clock)
        val tomorrow = now.toLocalDate().plusDays(1)
        return when {
            bare != null && date == now.toLocalDate() -> Day.FITS
            // "I'm tired today. Set an alarm for 6am." in the evening.
            !date.atTime(time).isAfter(now) -> Day.FITS
            defaultReminderDate(time, now) == date -> if (bare != null) Day.TOMORROW else Day.FITS
            intent.intentName == "set_alarm" && date == tomorrow && time.hour in MORNING && now.hour >= MORNING.first -> Day.TOMORROW
            else -> Day.UNCLEAR
        }
    }

    private val MORNING = 3..11

    private val REQUEST_IN_SENTENCE = Regex(
        "(?:,\\s*|\\s+)(?:(?:so|and|then|please)\\s+)*(?:(?:can|could|would|will)\\s+you\\s+(?:please\\s+)?)?(?=(?:set|make|create|add|wake|get\\s+me\\s+up|remind)\\b)", RegexOption.IGNORE_CASE,
    )

    /** "I've got a flight tomorrow so set an alarm for 5am" as its statement and its request, or null. */
    fun inOneSentence(text: String): Pair<String, String>? = REQUEST_IN_SENTENCE.find(text)
        ?.let { text.substring(0, it.range.first).trim() to text.substring(it.range.last + 1).trim() }
        ?.takeIf { (statement, request) -> RouterClauses.headCount(request) == 1 && !ENDS_OPEN.containsMatchIn(statement) && RouterClauses.isPlainStatement(statement) }

    /** "I have work tomorrow don't", "Mum is home and will": the verb that follows is no request. */
    private val ENDS_OPEN = Regex("\\b(?:not|never|dont|\\p{L}+n['\u2019]t|will|can|must|might|may|shall|to)$|['\u2019]ll$", RegexOption.IGNORE_CASE)

    private val NEGATION_IN_SENTENCE = Regex("(?:,\\s*|\\s+)(?:(?:so|and|but|please)[ ,]+)*(?=(?:don['\u2019]?t|do not|never) )", RegexOption.IGNORE_CASE)

    /** "Don't wake me until 9am" and "don't set it for 6 but 7" ask for something. */
    private val ASKS_INSTEAD = Regex("\\b(?:until|till?|before|but|instead)\\b", RegexOption.IGNORE_CASE)

    fun asksInstead(part: String): Boolean = RouterClauses.negatedRest(part)?.let { RouterClauses.hasHead(it) && ASKS_INSTEAD.containsMatchIn(it) } == true

    /** True when [part] refuses a command and asks for nothing: "Don't set an alarm for 6am". */
    fun refuses(part: String): Boolean = RouterClauses.negatedRest(part)?.let { RouterClauses.hasHead(it) && !ASKS_INSTEAD.containsMatchIn(it) } == true

    /** True for "I have work tomorrow so don't set an alarm for 6am". Not when another command follows: "… don't play music set a timer". */
    fun refusesInOneSentence(text: String): Boolean = text.takeIf { it.length <= RouterClauses.PASTE_CHARS }?.let(NEGATION_IN_SENTENCE::find)?.let {
        val refusal = text.substring(it.range.last + 1)
        refuses(refusal) && !commandFollows(RouterClauses.negatedRest(refusal).orEmpty()) && RouterClauses.isPlainStatement(text.substring(0, it.range.first))
    } == true

    /** A command after the first one in [words]. "The text" and "to call Mum" are none. */
    private fun commandFollows(words: String): Boolean {
        val said = words.split(' ')
        return (1 until said.size).any { at -> said[at - 1].lowercase() !in BEFORE_NOUN && RouterClauses.hasHead(said.drop(at).joinToString(" ")) }
    }

    private val BEFORE_NOUN = setOf("to", "the", "a", "an", "my", "that", "any")
}
