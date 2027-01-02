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
        ?.takeIf { (statement, request) -> RouterClauses.headCount(request) == 1 && RouterClauses.isPlainStatement(statement) }
}
