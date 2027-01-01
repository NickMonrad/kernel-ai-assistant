package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.slot.bareAlarmTimeSchedule
import com.kernel.ai.core.skills.slot.clockAt
import com.kernel.ai.core.skills.slot.clockReadingOf
import com.kernel.ai.core.skills.slot.isWholeClockAnswer
import java.time.LocalDateTime

/**
 * #3326, #3199: how people ask for an alarm to move: "change my 6am alarm to 8", "push my alarm back to 8", "cancel my 6am alarm and set one
 * for 8", and right after an alarm was set "make that 8 instead". [read] gives the parameters of [INTENT]; the alarm itself is found by the
 * handler, which asks when several fit.
 *
 * The whole clause must be the request, so a question, a story, a reminder or a message that holds an alarm is never one. "Set another alarm
 * for 8" and "set my alarm for 8" add an alarm, as before. ICU-safe: no lookbehind, and no repeated group with overlapping alternatives.
 */
object AlarmChange {

    const val INTENT = "change_alarm"

    /** The time the alarm has now, HH:mm. With [OLD_TIME_AMBIGUOUS] it fits the morning and the evening. */
    const val OLD_TIME = "old_time"
    const val OLD_TIME_AMBIGUOUS = "old_time_ambiguous"
    const val OLD_DAY = "old_day"
    const val OLD_DAY_PART = "old_day_part"
    const val LABEL = "label"

    /** The alarm itself, once the user said which one. */
    const val ALARM_ID = "alarm_id"

    /** "That alarm": the last one that was set or moved. */
    const val LAST = "last"
    const val NEXT = "next"

    /** "Cancel it and set one for 8": the new alarm is wanted even when there is no old one. */
    const val REPLACE = "replace"

    /** A new hour without morning or evening. Not [BARE_TIME_PARAM]: the question is only asked once the alarm is known and does not tell. */
    const val NEW_BARE_TIME = "new_bare_time"
    const val NEW_BARE_SPOKEN = "new_bare_spoken"

    private const val MAX_CHARS = 160
    private const val HALF_DAY = 12 * 60

    private const val CHANGE_VERB = "change|move|shift|push|bring|bump|reschedule|adjust|update|edit|delay|postpone"
    private const val PARTICLE = "(?:back|forwards?|out|up|over)"

    /** Groups: verb, its particle, article, what the alarm is called or when it is, the rest. */
    private val CHANGE = Regex(
        "^($CHANGE_VERB|switch|put|make|set)(?: ($PARTICLE))? (?:the time (?:of|on|for) )?(?:(my|the|that|this|our) )?((?:[^ ]+ ){0,5}?)alarm(?: clock)?(?: time)?(?: (.+))?$",
        RegexOption.IGNORE_CASE,
    )

    /** Groups: article, what the alarm is called or when it is, its time after "for", the new time. */
    private val SWAP = Regex(
        "^(?:cancel|delete|remove|scrap|stop|clear|turn off|switch off|get rid of) (?:(my|the|that|this|our) )?((?:[^ ]+ ){0,5}?)alarm(?: (?:set )?(?:for|at) (.{1,30}?))?" +
            "(?:[,.;]? (?:and then|and|then)|[,.;]) (?:please )?(?:set|make|create|add|put|do) (?:me )?(?:one|another one|another|a new one|it)(?: (?:to|for|at))? (.+)$",
        RegexOption.IGNORE_CASE,
    )

    /** "Make that 8 instead", "no, change it to 8". The group is the new time. */
    private val FOLLOW_UP = Regex(
        "^(?:(?:no|nah|actually|sorry|wait|oh|hmm)[, ]+)*(?:make|change|move|set|switch|push) (?:it|that|this)(?: one)?(?: $PARTICLE)?(?: (?:to|for|at))? (.+)$",
        RegexOption.IGNORE_CASE,
    )

    /** The first words of a change request, for [RouterClauses]: "turn on the torch and move my alarm to 8". */
    const val REQUEST_HEAD = "(?:$CHANGE_VERB)(?:\\s+[\\p{L}\\d:'\u2019.]+){0,6}?\\s+alarm"

    private val OLD_BEFORE_NEW = Regex("^(?:(?:that(?:['\u2019]s| is) )?(?:set )?(for|at)|(from|on|called|named)) (.+)$", RegexOption.IGNORE_CASE)
    private val TO = Regex(" to ", RegexOption.IGNORE_CASE)
    private val CONNECTOR = Regex(
        "^(?:$PARTICLE )?(?:(to go off at|go off at|to ring at|ring at|to be at|to be|to|until|till|for|at) )?(.+)$",
        RegexOption.IGNORE_CASE,
    )
    private const val AMOUNT = "(?:a (?:bit|little|little bit)|(?:about )?(?:half an hour|an hour|an hour and a half|(?:\\d{1,3}|five|ten|fifteen|twenty|thirty|forty five|two) (?:minutes?|mins?|hours?)))"

    /** "Back half an hour", "a bit later", "by 30 minutes": which way and how far is not worked out, so the time is asked. */
    private val BY_AN_AMOUNT = Regex(
        "^(?:$PARTICLE(?: (?:by )?$AMOUNT)?|by $AMOUNT|(?:$AMOUNT )?(?:later|earlier)|$AMOUNT $PARTICLE)$",
        RegexOption.IGNORE_CASE,
    )
    private const val SMALL_NUMBER =
        "(?:\\d{1,3}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|" +
            "(?:twenty|thirty|forty|fifty|sixty)(?:[ -](?:one|two|three|four|five|six|seven|eight|nine))?)"

    /** "Back 15", "by 10": an amount and not a clock time, when no "to" comes before it. Groups: how it starts, a day after it. */
    private val BARE_AMOUNT = Regex("^((?:$PARTICLE )?(?:by )?)$SMALL_NUMBER(?: $PARTICLE)?(?: (today|tonight|tomorrow))?$", RegexOption.IGNORE_CASE)

    /** With these a bare number is an amount also without "back" or "by": "push my alarm 15". */
    private val MOVES_BY = setOf("push", "bump", "shift", "delay", "postpone", "move", "bring")

    /** "Push it back 15". Groups: verb, the amount. */
    private val FOLLOW_UP_AMOUNT = Regex("^(?:(?:no|nah|actually|sorry|wait|oh|hmm)[, ]+)*($CHANGE_VERB|put|make) (?:it|that|this) (.+)$", RegexOption.IGNORE_CASE)

    private val LAST_WORDS = Regex("[, ]+(?:instead|now)$", RegexOption.IGNORE_CASE)
    private val SPACES = Regex("\\s+")
    private val POSSESSIVE = Regex("['\u2019]s$", RegexOption.IGNORE_CASE)

    private val AROUND_DATE = Regex("^(?:on|at)\\b ?|(?:^| )(?:on|at)$", RegexOption.IGNORE_CASE)

    private const val DAY_NAME = "(?:(?:this |next )?(?:mon|tues|wednes|thurs|fri|satur|sun)day)"
    private val DAY = Regex("^(?:on )?(today|tonight|tomorrow|$DAY_NAME)(?:['\u2019]?s)?(?: (morning|afternoon|evening|night)(?:['\u2019]s)?)?$", RegexOption.IGNORE_CASE)
    private val DAY_PART = Regex("^(morning|afternoon|evening|night)(?:['\u2019]s)?$", RegexOption.IGNORE_CASE)
    private val NAME_WORD = Regex("^[\\p{L}\\d'\u2019-]+$")
    private const val MAX_NAME_WORDS = 3

    /** Not the name of an alarm: another alarm, all of them, or an alarm that is a thing in the house. */
    private val NOT_A_NAME = setOf(
        "all", "every", "each", "both", "any", "some", "no", "one", "the", "my", "about", "for", "to", "and", "or",
        "of", "on", "off", "in", "with", "me", "it", "that", "not", "don't", "never", "sure", "timer", "reminder", "volume", "sound",
        "smoke", "fire", "car", "house", "security", "burglar", "water", "door", "false",
    )

    /** "Set one more alarm for 8". */
    internal val ANOTHER = setOf("a", "an", "another", "new", "other", "extra", "more", "second")

    private val ASKS_ONLY_THE_TIME = setOf("change", "move", "shift", "reschedule", "adjust", "update", "edit", "delay", "postpone")
    private val SETS = setOf("make", "set", "put")

    internal fun words(clause: String): String {
        val said = RouterLeads.stripTrailingSignOffs(RouterLeads.strip(clause).text).replace(SPACES, " ").trim(' ', ',', '.', '!', '?')
        return joinSplitMeridiem(RouterFrames.needToPayload(said) ?: said).replace(LAST_WORDS, "")
    }

    /** The parameters of [INTENT] when [clause] asks for an alarm to move, else null. */
    fun read(clause: String, now: LocalDateTime): Map<String, String>? {
        if (clause.length > MAX_CHARS || !clause.contains("alarm", ignoreCase = true)) return null
        val said = words(clause)
        return readSwap(said, now) ?: readChange(said, now)
    }

    /** True when [clause] cancels one alarm and sets another in its place, which is one request. */
    fun isSwap(clause: String, now: LocalDateTime): Boolean =
        clause.length <= MAX_CHARS && clause.contains("alarm", ignoreCase = true) && readSwap(words(clause), now) != null

    /** "Make that 8 instead", said right after an alarm was set or moved. The caller checks that it was. */
    fun readFollowUp(message: String, now: LocalDateTime): Map<String, String>? {
        if (message.length > MAX_CHARS) return null
        val said = words(message)
        FOLLOW_UP_AMOUNT.find(said)?.destructured?.let { (verb, rest) ->
            if (BY_AN_AMOUNT.matches(rest) || bareAmountOf(rest, verb, particle = "") != null) return mapOf(LAST to "true")
        }
        return newTime(FOLLOW_UP.find(said)?.groupValues?.get(1) ?: return null, mayBeDay = false, now)?.plus(LAST to "true")
    }

    private val SET_REPLY = Regex("(?:^|\\. )(?:Alarm set for|Moved your .{1,40}? alarm to) ")

    /** True when [reply] is, or ends with, the app's own confirmation that an alarm was set or moved. */
    fun saysAlarmIsSet(reply: String): Boolean = SET_REPLY.containsMatchIn(reply)

    private fun readSwap(said: String, now: LocalDateTime): Map<String, String>? {
        val (article, described, oldTime, new) = SWAP.find(said)?.destructured ?: return null
        val which = alarmOf(article, described, now) ?: return null
        val old = if (oldTime.isEmpty()) emptyMap() else oldTimeOf(oldTime, now) ?: return null
        return which + old + (newTime(new, mayBeDay = false, now) ?: return null) + (REPLACE to "true")
    }

    private fun readChange(said: String, now: LocalDateTime): Map<String, String>? {
        val (verbSaid, particle, article, described, rest) = CHANGE.find(said)?.destructured ?: return null
        val verb = verbSaid.lowercase()
        val which = alarmOf(article, described, now) ?: return null
        if (rest.isEmpty()) return which.takeIf { verb in ASKS_ONLY_THE_TIME || particle.isNotEmpty() }
        if (verb != "set" && BY_AN_AMOUNT.matches(rest)) return which
        bareAmountOf(rest, verb, particle)?.let { return which + it }
        // "Make alarm 7am": without "my" or "the" it sets one, as before.
        if (verb == "make" && article.isEmpty() && which.isEmpty()) return null
        OLD_BEFORE_NEW.find(rest)?.let { match ->
            val isName = match.groupValues[2].lowercase() in setOf("called", "named")
            for (to in TO.findAll(match.groupValues[3])) {
                val before = match.groupValues[3].substring(0, to.range.first)
                val old = if (isName) nameOf(before) else oldTimeOf(before, now) ?: dayOf(before)
                val new = newTime(match.groupValues[3].substring(to.range.last + 1), mayBeDay = true, now)
                if (old != null && new != null) return which + old + new
            }
        }
        val (connector, new) = CONNECTOR.find(rest)?.destructured ?: return null
        // "Set my alarm to 7" and "make my alarm for 7" add one. With the alarm's old time it is clear that it moves.
        val isNamed = OLD_TIME in which || LAST in which
        if (verb == "set" && !(OLD_TIME in which || (isNamed && connector.startsWith("to", ignoreCase = true)))) return null
        if (verb in SETS && connector.lowercase() in setOf("for", "at") && OLD_TIME !in which) return null
        val moved = newTime(new, mayBeDay = connector.equals("to", ignoreCase = true), now) ?: return null
        // "Set my 7am alarm for 7am tomorrow" only says the time twice.
        if (verb == "set" && isSameTime(which, moved)) return null
        return which + moved
    }

    private fun isSameTime(old: Map<String, String>, new: Map<String, String>): Boolean {
        fun minutes(time: String?) = time?.split(':')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 2 }?.let { (hour, minute) -> hour * 60 + minute }
        val before = minutes(old[OLD_TIME]) ?: return false
        val after = minutes(new["time"] ?: new[NEW_BARE_TIME]) ?: return false
        val isHalfKnown = OLD_TIME_AMBIGUOUS !in old && NEW_BARE_TIME !in new
        return before == after || (!isHalfKnown && before % HALF_DAY == after % HALF_DAY)
    }

    /** What is known besides the alarm when [rest] is only an amount, so that the time is asked. Null when it is not one. */
    private fun bareAmountOf(rest: String, verb: String, particle: String): Map<String, String>? {
        val (start, day) = BARE_AMOUNT.find(rest)?.destructured ?: return null
        if (start.isEmpty() && particle.isEmpty() && verb.lowercase() !in MOVES_BY) return null
        return if (day.isEmpty()) emptyMap() else dayOf(day)
    }

    /** Which alarm "my [described] alarm" is. Empty when nothing tells, null when it is not one of the user's alarms. */
    internal fun alarmOf(article: String, described: String, now: LocalDateTime): Map<String, String>? {
        val words = described.trim().split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return if (article.lowercase() in setOf("that", "this")) mapOf(LAST to "true") else emptyMap()
        if (words.any { it.lowercase() in ANOTHER }) return null
        if (words.size == 1 && words[0].lowercase() in setOf("next", "first")) return mapOf(NEXT to "true")
        for (count in words.size downTo 1) {
            val head = words.take(count).joinToString(" ")
            val whenSaid = oldTimeOf(head.replace(POSSESSIVE, ""), now) ?: dayOf(head) ?: continue
            val rest = words.drop(count)
            if (rest.isEmpty()) return whenSaid
            // "Tomorrow's 6am alarm": a day and then a time.
            val restSaid = rest.joinToString(" ")
            // "My night shift alarm", as it is called when it is set (#3393). "My morning wake up alarm" has no such name.
            if (OLD_DAY_PART in whenSaid && OLD_DAY !in whenSaid && !AlarmName.isWakeUp(restSaid)) nameOf("$head $restSaid")?.let { return it }
            return whenSaid + (oldTimeOf(restSaid, now)?.takeIf { OLD_TIME !in whenSaid } ?: nameOf(restSaid) ?: return null)
        }
        return nameOf(words.joinToString(" "))
    }

    private fun nameOf(said: String): Map<String, String>? {
        val words = said.trim().split(' ')
        val isName = words.size <= MAX_NAME_WORDS && words.all { NAME_WORD.matches(it) && it.lowercase() !in NOT_A_NAME }
        return if (isName) mapOf(LABEL to said.trim()) else null
    }

    private fun dayOf(said: String): Map<String, String>? {
        DAY_PART.find(said)?.let { return mapOf(OLD_DAY_PART to it.groupValues[1].lowercase()) }
        val (day, part) = DAY.find(said)?.destructured ?: return null
        return mapOf(OLD_DAY to day.lowercase()) + if (part.isEmpty()) emptyMap() else mapOf(OLD_DAY_PART to part.lowercase())
    }

    internal fun oldTimeOf(said: String, now: LocalDateTime): Map<String, String>? {
        val read = clockOf(said, now) ?: return null
        val bare = read[BARE_TIME_PARAM]
        val time = bare ?: read["time"] ?: return null
        return buildMap {
            put(OLD_TIME, time)
            if (bare != null) put(OLD_TIME_AMBIGUOUS, "true")
            read["day"]?.let { put(OLD_DAY, it) }
        }
    }

    private fun newTime(said: String, mayBeDay: Boolean, now: LocalDateTime): Map<String, String>? {
        // "The day after tomorrow", as every other reader has it (#3240).
        if (said.contains("tomorrow", ignoreCase = true)) {
            RequestedDay.asWeekday(said, clockAt(now))?.takeIf { it != said }?.let { return newTime(it, mayBeDay, now) }
        }
        val dates = SpokenDates.find(said, now.toLocalDate())
        if (dates.isNotEmpty()) {
            val date = dates.singleOrNull()?.takeIf { it.date != null } ?: return null
            val rest = said.replaceRange(date.range, " ").replace(SPACES, " ").trim().replace(AROUND_DATE, "")
            val day = mapOf("day" to date.date.toString())
            return if (rest.isEmpty()) day.takeIf { mayBeDay } else clockOf(rest, now)?.let { asNew(it) + day }
        }
        clockOf(said, now)?.let { return asNew(it) }
        val day = DAY.find(said)?.takeIf { mayBeDay && it.groupValues[2].isEmpty() } ?: return null
        return mapOf("day" to day.groupValues[1].lowercase()).takeUnless { it["day"] == "tonight" }
    }

    private fun asNew(read: Map<String, String>): Map<String, String> = buildMap {
        read["time"]?.let { put("time", it) }
        read["day"]?.let { put("day", it) }
        read[DAY_CUE_PARAM]?.let { put(DAY_CUE_PARAM, it) }
        read[BARE_TIME_PARAM]?.let { put(NEW_BARE_TIME, it) }
        read[BARE_SPOKEN_PARAM]?.let { put(NEW_BARE_SPOKEN, it) }
    }

    /** [said] as the answer to "What time?" is read, when it is a time and nothing else. "For work" after it says what the alarm is for. */
    private fun clockOf(said: String, now: LocalDateTime): Map<String, String>? {
        val isLength = RouterFrames.relativeWhen(said) is RouterFrames.RelativeWhen.Minutes
        if (isLength || NAMES_IT.containsMatchIn(said)) return null
        val read = bareAlarmTimeSchedule("set_alarm", "time", said, now)
            ?: said.takeIf(::isWholeClockAnswer)?.let { alarmTimeParams(clockReadingOf(it), now) }
        return read?.takeIf { "time" in it || BARE_TIME_PARAM in it }
    }

    private val NAMES_IT = Regex("\\b(?:called|named)\\b", RegexOption.IGNORE_CASE)

    /** The answer to "What time should I move it to?", read for [INTENT]. */
    fun timeAnswer(read: Map<String, String>): Map<String, String> = asNew(read)

    /** A change verb with the alarm as its own object, not "move my car …, set an alarm". Groups: article, what the alarm is called or when it is. */
    private val MODEL_CHANGE = Regex(
        "\\b(?:$CHANGE_VERB|switch)(?: $PARTICLE)? (?:(my|the|that|this|our) )?((?:[^ ,;!?\\n]+ ){0,3}?)alarm\\b" +
            "(?![ ](?:sound|tone|ringtone|volume|name|clock|code|battery|panel|app|song|music|off|on)\\b)",
        RegexOption.IGNORE_CASE,
    )

    /** The message's own request to set or stop an alarm. What the model makes of it stays. */
    private val OWN_REQUEST = Regex(
        "\\b(?:set|add|put|create|wake (?:me|us)|turn off|switch off|stop|cancel|delete|remove)\\b[^.?!;\\n]{0,40}?\\balarm\\b",
        RegexOption.IGNORE_CASE,
    )
    private val MERIDIEM = Regex("^(?:\\d{1,2})?[ap]\\.?m\\.$", RegexOption.IGNORE_CASE)
    private val MODEL_NOT_CHANGE = Regex(
        "\\b(?:another|also|too|as well|extra|new|remind|reminder|if|when|don['\u2019]?t|do not|never|didn['\u2019]?t|should i|how do i|repeat|every|cancel|delete)\\b",
        RegexOption.IGNORE_CASE,
    )
    private fun modelChangeIn(message: String): MatchResult? = MODEL_CHANGE.findAll(message).firstOrNull { match ->
        match.groupValues[2].trim().split(' ').all { word ->
            word.lowercase() !in NOT_A_NAME && word.lowercase() !in ANOTHER && (!word.endsWith('.') || MERIDIEM.matches(word))
        }
    }

    /** True when [message], in words that [read] does not know, still asks for an alarm to move. Then no alarm may be added or cancelled. */
    fun asksForChange(message: String?): Boolean =
        !message.isNullOrBlank() && message.length <= ClockRequest.MAX_READ && !MODEL_NOT_CHANGE.containsMatchIn(message) &&
            !OWN_REQUEST.containsMatchIn(message) && modelChangeIn(message) != null

    /**
     * The model's call [intentName], which sets or cancels an alarm in a message that [asksForChange], as the change that was asked for. The
     * time of a cancel is the old time, so the new one is asked.
     */
    fun fromModelCall(message: String, intentName: String, args: Map<String, String>, now: LocalDateTime): Map<String, String> {
        val which = modelChangeIn(message)?.let { alarmOf(it.groupValues[1], it.groupValues[2], now) }.orEmpty()
        if (intentName == "set_alarm") return which + args.filterKeys { it == "time" || it == "day" || it == "date" }
        val named = listOf("time" to OLD_TIME, LABEL to LABEL).mapNotNull { (from, to) -> args[from]?.ifBlank { null }?.let { to to it } }
        return which.ifEmpty { named.toMap() }
    }

    private val ABOUT_AN_ALARM = Regex("\\b(?:alarms?|wake|waking|get up)\\b", RegexOption.IGNORE_CASE)
    private val NOT_NOW = Regex(
        "\\b(?:don['\u2019]?t|do not|never|didn['\u2019]?t|unless|if (?:it|i|the|my)|should i|how (?:do|can|would) i)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** False for a model's own [INTENT] call when nobody spoke of an alarm, or the message says not to, asks how, or sets a condition. */
    fun mayModelChange(message: String?, previousReply: String?): Boolean =
        message == null || (!NOT_NOW.containsMatchIn(message) && listOf(message, previousReply.orEmpty()).any(ABOUT_AN_ALARM::containsMatchIn))
}
