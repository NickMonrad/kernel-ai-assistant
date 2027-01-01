package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.AlarmChange
import com.kernel.ai.core.skills.BARE_SPOKEN_PARAM
import com.kernel.ai.core.skills.BARE_TIME_PARAM
import com.kernel.ai.core.skills.DAY_CUE_PARAM
import com.kernel.ai.core.skills.DAY_PART_PARAM
import com.kernel.ai.core.skills.RepeatWords
import com.kernel.ai.core.skills.RequestedDay
import com.kernel.ai.core.skills.RouterFrames
import com.kernel.ai.core.skills.RouterLeads
import com.kernel.ai.core.skills.SpokenDates
import com.kernel.ai.core.skills.TIME_OF_DAY_SLOT
import com.kernel.ai.core.skills.alarmClockParams
import com.kernel.ai.core.skills.alarmTimeParams
import com.kernel.ai.core.skills.dayAfterIso
import com.kernel.ai.core.skills.hasEveningCue
import com.kernel.ai.core.skills.intent.CalendarSlotExtractor
import com.kernel.ai.core.skills.natives.resolveTime
import com.kernel.ai.core.skills.TimerWording
import com.kernel.ai.core.skills.joinSplitMeridiem
import com.kernel.ai.core.skills.normalizeSpokenClock
import com.kernel.ai.core.skills.pendingTimeOfDaySlot
import com.kernel.ai.core.skills.reminderScheduleParams
import com.kernel.ai.core.skills.timeOfDayParams
import java.time.Clock
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * Describes a required parameter that is missing from a matched intent, together with
 * a template for the clarifying question to ask the user.
 *
 * [promptTemplate] may reference existing params using {key} placeholders:
 *   e.g. "What would you like to say to {contact}?"
 */
data class SlotSpec(
    val name: String,
    val promptTemplate: String,
) {
    fun buildPrompt(existingParams: Map<String, String>): String =
        existingParams.entries.fold(promptTemplate) { acc, (k, v) -> acc.replace("{$k}", v) }
}

/**
 * The joining word for a reminder item (#2810): "to" by default, so a verb phrase ("call mum", "stretch",
 * "pay the phone bill") reads "remind you to {item}" as it always has. "about" only for a clear noun phrase:
 * an item that opens with an article or possessive ("the dentist", "my appointment") or with the word "that"
 * ("that I called the vet"), or a one- or two-word item whose head noun is a common reminder noun ("dentist",
 * "phone bill", "vet appointment") unless it opens with a verb ("pay rent", "book flight"). The item text is
 * never rewritten — only the joining word changes. Plain string checks only, so it is ICU-safe.
 */
fun reminderItemJoiningWord(item: String): String {
    val words = item.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val first = words.firstOrNull()?.lowercase()?.trimEnd(',', '.', '!', '?').orEmpty()
    val head = words.lastOrNull()?.lowercase()?.trimEnd(',', '.', '!', '?').orEmpty()
    // (a) An article, possessive or "that" opens a noun phrase.
    if (first == "that" || first in REMINDER_NOUN_DETERMINERS) return "about"
    // (b) A short item whose head noun is a common reminder noun, unless it opens with a verb.
    if (words.size in 1..2 && head in REMINDER_NOUN_ITEMS && first !in REMINDER_LEADING_VERBS) return "about"
    return "to"
}

/** Articles and possessives that open a noun phrase, so the question reads "remind you about {item}". */
private val REMINDER_NOUN_DETERMINERS = setOf(
    "the", "a", "an", "my", "our", "your", "his", "her", "their",
)

/**
 * Verbs a short reminder item may open with, so "pay rent" and "book flight" stay verb phrases ("to"). "phone" is
 * deliberately absent: in "phone bill" it is a noun modifier, and the pinned test reads "phone bill" as "about".
 */
private val REMINDER_LEADING_VERBS = setOf(
    "call", "ring", "text", "email", "pay", "book", "see", "visit", "take", "cancel", "renew", "check", "feed",
    "walk", "collect", "pick",
)

/** Common reminder nouns: a short item that is one of these, or whose head noun is one, reads "about". */
private val REMINDER_NOUN_ITEMS = setOf(
    "dentist", "doctor", "appointment", "meeting", "bins", "rubbish", "recycling", "birthday", "anniversary",
    "bill", "rent", "flight", "haircut", "physio", "vet", "school", "work",
)


/**
 * #3369: an answer with its clock as it is written: "9 p m" is "9 pm", and "7 30" is "7:30" for an event. A dictated text keeps its
 * words. Chat and Quick Actions both use it.
 */
fun withWrittenClock(answer: String, intentName: String, slotName: String): String {
    if (slotName in RouterLeads.PAYLOAD_SLOTS) return answer
    val joined = joinSplitMeridiem(answer)
    return if (intentName == "create_calendar_event") CalendarSlotExtractor.withClockColon(joined, isTime = slotName == "time") else joined
}

fun normalizeSlotReply(text: String, slotName: String): String {
    val trimmed = text.trim()
    if (trimmed.isBlank()) return trimmed

    return when (slotName.lowercase()) {
        "contact" -> trimmed.replace(Regex("^(?:to|for)\\s+", RegexOption.IGNORE_CASE), "").trim()
        "date" -> normalizeDateSlotReply(trimmed)
        "time" -> normalizeTimeSlotReply(trimmed)
        "duration_seconds" -> normalizeDurationSlotReply(trimmed)
        "list_name" -> trimmed
        "destination", "location" -> normalizePlaceReply(trimmed, slotName)
        else -> trimmed
    }
}

/**
 * A relative time answer to a reminder, alarm or timer question (#2982): "in 20 minutes", "half an hour", "twenty minutes
 * from now". It reads through [RouterFrames.relativeWhen], the parser a remind sentence uses, and gives the clock that many
 * minutes after [now]. Null for any other reply, so a bare number stays a clock ("20" is 20:00).
 */
private fun relativeClockAnswer(text: String, now: LocalDateTime): RouterFrames.RelativeClock? =
    RouterFrames.relativeClock(RouterFrames.relativeWhen(text.trim().trimEnd('.', '!', '?')), now)

/**
 * A day other than today or tonight is already set, so a relative time cannot be placed on it: "remind me tomorrow",
 * then "half an hour" is asked again (#2982 review).
 */
private fun dayConflicts(existingDay: String?): Boolean = existingDay != null && existingDay !in setOf("today", "tonight")

/** Schedule keys a reminder reply can fill. */
private val REMINDER_SCHEDULE_KEYS = setOf("day", "time", BARE_TIME_PARAM, BARE_SPOKEN_PARAM, DAY_CUE_PARAM, DAY_PART_PARAM)

private val DAY_TOKEN = Regex(
    """\b((?:next\s+)?(?:today|tomorrow|tonight|monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|weds?|thurs?|fri|sat|sun))\b""",
    RegexOption.IGNORE_CASE,
)

/**
 * A reply that is only "twelve", "midday", "noon" or "midnight", optionally with "at" first, or "12" or "twelve"
 * before "noon" or "midnight" (#2523). Trailing commas and answer fillers ("please", "thanks") are ignored.
 */
private val LONE_NOON_OR_MIDNIGHT =
    Regex("""^(?:at\s+)?(?:(?:twelve|12)\s+)?(twelve|midday|noon|midnight)$""", RegexOption.IGNORE_CASE)

/** Fillers dropped from a lone noon or midnight reply before it is matched. Same words as [ANSWER_FILLERS] in ReminderBareHour. */
private val LONE_REPLY_FILLERS = setOf("please", "pls", "thanks", "thank", "you", "mate")

/** The lone word ("twelve", "midday", "noon" or "midnight") of a noon or midnight reply, or null for any other text. */
internal fun loneNoonOrMidnightWord(text: String): String? {
    val words = text.trim().split(Regex("\\s+"))
        .map { it.trim(',', '.', '!', '?') }
        .filter { it.isNotEmpty() && it.lowercase() !in LONE_REPLY_FILLERS }
    return LONE_NOON_OR_MIDNIGHT.find(words.joinToString(" "))?.groupValues?.get(1)?.lowercase()
}

/**
 * [text] as the clock digits a lone noon or midnight reply means (#2523): "twelve" is "12", so it asks midday or midnight
 * on set_alarm and reads 12:00 on a reminder, as "12" does; "midday" and "noon" are "12 pm"; "midnight" is "12 am".
 * Other text is returned unchanged.
 */
internal fun loneNoonOrMidnightAsDigits(text: String): String = when (loneNoonOrMidnightWord(text)) {
    null -> text
    "twelve" -> "12"
    "midnight" -> "12 am"
    else -> "12 pm"
}

/**
 * Extracts reminder schedule values from one natural-language reply (#2132).
 *
 * A reply can fill both `day` and `time`, e.g. "tomorrow at 5 pm". A bare hour 1 to 11 with no am/pm
 * becomes [BARE_TIME_PARAM] and is asked am/pm. [existingDay] is the day already filled: it applies to
 * the reply's hour, but on its own it is not a schedule answer.
 */
fun parseReminderScheduleReply(
    text: String,
    existingDay: String? = null,
    now: LocalDateTime = LocalDateTime.now(),
    existingDayPart: String? = null,
): Map<String, String> {
    val spoken = normalizeSpokenClock(text.trim()).trimEnd('.', '!', '?')
    if (spoken.isBlank()) return emptyMap()
    val lone = loneNoonOrMidnightWord(spoken)
    val existingDayWord = existingDay?.let(::normalizeReminderDay)
    // Midnight on a day said with "night" is the end of that night, read as "12 at night" as "twelve" is (#2164, #2523).
    val cleaned = if (lone == "midnight" && existingDayWord != null && existingDayWord !in setOf("today", "tonight") &&
        existingDayPart == "night"
    ) {
        "12 at night"
    } else {
        loneNoonOrMidnightAsDigits(spoken)
    }

    val replyDay = DAY_TOKEN.find(cleaned)?.groupValues?.get(1)?.let(::normalizeReminderDay)
    val day = replyDay ?: existingDayWord
    val schedule = reminderScheduleParams(cleaned, day, hasEveningCue(cleaned), now, existingDayPart)
        .filterKeys { it in REMINDER_SCHEDULE_KEYS }
        .let { s ->
            // Midnight on today or tonight is the midnight that ends that day: 00:00 on the day after (#2523).
            if (lone == "midnight" && day in setOf("today", "tonight")) {
                dayAfterIso("today", now)?.let { s + ("day" to it) } ?: s
            } else {
                s
            }
        }
    val hasSchedule = "time" in schedule || BARE_TIME_PARAM in schedule || DAY_PART_PARAM in schedule
    if (replyDay == null && !hasSchedule) return emptyMap()
    return schedule
}

/**
 * A reply to a reminder slot question, split into the text for the slot being asked and the
 * schedule values the same reply carries.
 *
 * [value] is null when the reply is only schedule words, so the asked slot has nothing to take.
 */
data class ReminderSlotReply(
    val value: String?,
    val schedule: Map<String, String>,
    /** The am/pm question got a reply that is not an answer: ask it again, store nothing. */
    val unanswered: Boolean = false,
)

private val REMINDER_SCHEDULE_SLOTS = setOf("day", "time")

private val REMINDER_DAY_PHRASE = "(?:today|tomorrow|tonight|(?:next\\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday))"

/** A day part said after the day: "tomorrow evening at 7". */
private val REMINDER_DAY_PART = "(?:morning|afternoon|evening|night)"

// Times need am/pm or a colon, or the "N to H" form, so a bare number inside an item ("call 3 people") is never a time.
// The dot after "a.m" / "p.m" is optional: replies lose their final dot when trailing punctuation is trimmed.
private val REMINDER_TIME_PHRASE =
    "(?:\\d{1,2}(?::\\d{2})?\\s*(?:am|pm|a\\.m\\.?|p\\.m\\.?)|\\d{1,2}:\\d{2}|(?:quarter|\\d{1,2})\\s+to\\s+\\d{1,2}(?:\\s*(?:am|pm|a\\.m\\.?|p\\.m\\.?))?)"

/** The hour of a bare-hour phrase: "7", "6:30", "10 to 8" (ten to eight) or "quarter to 1". */
private val REMINDER_HOUR = "(?:quarter\\s+to\\s+\\d{1,2}|\\d{1,2}(?::\\d{2})?(?:\\s+to\\s+\\d{1,2})?)"

/** A whole schedule phrase: "tomorrow", "on friday at 9am", "at 5 pm", "by 5pm on monday". */
private val REMINDER_SCHEDULE_PHRASE = Regex(
    "^(?:(?:on\\s+)?$REMINDER_DAY_PHRASE(?:\\s+$REMINDER_DAY_PART)?(?:\\s+(?:at|by)\\s+$REMINDER_TIME_PHRASE)?" +
        "|(?:at|by)\\s+$REMINDER_TIME_PHRASE(?:\\s+(?:on\\s+)?$REMINDER_DAY_PHRASE)?)$",
    RegexOption.IGNORE_CASE,
)

/**
 * A bare hour with a day or "this evening": "tomorrow at 6", "on monday at 3", "at 7 tomorrow",
 * "this evening at 7". The hour has no am/pm, so it is a day plus a bare hour, and the am/pm question follows.
 */
private val REMINDER_BARE_HOUR_PHRASE = Regex(
        "^(?:(?:at|by)\\s+$REMINDER_HOUR\\s+(?:on\\s+)?$REMINDER_DAY_PHRASE" +
        "|(?:(?:on\\s+)?$REMINDER_DAY_PHRASE(?:\\s+$REMINDER_DAY_PART)?|this\\s+evening)\\s+(?:at|by)\\s+$REMINDER_HOUR)$",
    RegexOption.IGNORE_CASE,
)

private fun isReminderSchedulePhrase(phrase: String): Boolean =
    REMINDER_SCHEDULE_PHRASE.matches(phrase) || REMINDER_BARE_HOUR_PHRASE.matches(phrase)

/** A preposition left at the end of an item once its day words moved to the schedule: "book a table for friday". */
private val TRAILING_PREPOSITION = Regex("""\s+(?:for|on|at|by)$""", RegexOption.IGNORE_CASE)

private fun parseReminderPhraseSchedule(
    text: String,
    existingDay: String?,
    now: LocalDateTime,
    existingDayPart: String? = null,
): Map<String, String> =
    parseReminderScheduleReply(text.trim().trimEnd('.', '!', '?'), existingDay, now, existingDayPart)

/**
 * Splits a reply to a reminder slot question.
 *
 * For `day` and `time` the reply is the schedule itself, so [ReminderSlotReply.value] is null
 * whenever the reply carries schedule values. For the am/pm question ([TIME_OF_DAY_SLOT]) the reply is
 * morning or evening (yes or no when the hour was given with "tonight"). For any other missing slot (the
 * item) the reply is the item, unless it ends in a separate schedule phrase: "put the bins out at 5 pm"
 * gives item "put the bins out" and time 17:00, while "call 3 people" and "put on sun cream" stay whole.
 * "ring mum tomorrow at 6" gives item "ring mum" and day tomorrow; the bare hour is then asked am/pm.
 * A reply that is only a schedule phrase gives a null value.
 */
fun parseReminderSlotReply(
    text: String,
    missingSlot: String,
    existingParams: Map<String, String> = emptyMap(),
    now: LocalDateTime = LocalDateTime.now(),
): ReminderSlotReply {
    val trimmed = text.trim()
    val existingDay = existingParams["day"]
    // #3240: "ring mum the day after tomorrow at 8am" is not tomorrow. "In two days" is still asked again (#2982).
    if (trimmed.contains("tomorrow", ignoreCase = true)) {
        RequestedDay.asWeekday(trimmed, clockAt(now))?.let { weekday ->
            val isInItem = missingSlot !in REMINDER_SCHEDULE_SLOTS && RequestedDay.isInItem(trimmed)
            return if (isInItem) ReminderSlotReply(value = trimmed, schedule = emptyMap()) else parseReminderSlotReply(weekday, missingSlot, existingParams, now)
        }
    }
    // #3322, #2996: a date is read as a weekday, as the router does, so "5 march at 9am" is never an hour of today. In the answer to what
    // the reminder is about, a date is the day only when no day or time was given before.
    if (missingSlot != TIME_OF_DAY_SLOT && missingSlot !in REMINDER_SCHEDULE_SLOTS && existingDay == null && existingParams["time"] == null) {
        itemWithDate(trimmed, missingSlot, existingParams, now)?.let { return it }
        // "Water the ferns on tuesdays at 6pm" is the next Tuesday, once, as in a whole request.
        (RepeatWords.oneDayOf(trimmed) ?: RepeatWords.onceInTask(trimmed))?.let { (once, said) ->
            val reply = parseReminderSlotReply(once, missingSlot, existingParams, now)
            if (reply.value != null) return reply.copy(schedule = reply.schedule + (RepeatWords.PARAM to said))
        }
    }
    if (missingSlot == TIME_OF_DAY_SLOT) {
        val schedule = timeOfDayParams(
            existingParams[BARE_TIME_PARAM],
            existingDay,
            trimmed,
            now,
            existingParams[DAY_PART_PARAM],
            existingParams[BARE_SPOKEN_PARAM],
        ) ?: return ReminderSlotReply(value = null, schedule = emptyMap(), unanswered = true)
        return ReminderSlotReply(value = null, schedule = schedule)
    }
    // Spoken clock words become digits here, for every reminder reply path: typed, voice and the chat screen.
    val spoken = normalizeSpokenClock(trimmed)
    if (missingSlot in REMINDER_SCHEDULE_SLOTS) {
        // A time answer that is a length the parser cannot read, or a relative time on a day already set, is refused:
        // the reply stays as the value, which the time validator rejects, and the question is asked again (#2982).
        if (missingSlot == "time" && RouterFrames.refusesTimeAnswer(normalizeSpokenClock(ReminderAnswer.withoutDays(trimmed, now.toLocalDate())))) return ReminderSlotReply(value = trimmed, schedule = emptyMap())
        relativeClockAnswer(spoken, now)?.let { relative ->
            if (missingSlot == "time" && dayConflicts(existingDay)) return ReminderSlotReply(value = trimmed, schedule = emptyMap())
            return ReminderSlotReply(value = null, schedule = reminderScheduleParams(relative.clock, relative.day, false, now))
        }
        return ReminderAnswer.time(trimmed, now, existingParams["item"]) { parseReminderPhraseSchedule(normalizeSpokenClock(it), existingDay, now, existingParams[DAY_PART_PARAM]) }
    }
    val phrase = spoken.trimEnd('.', '!', '?')
    if (isReminderSchedulePhrase(phrase)) {
        val schedule = parseReminderPhraseSchedule(phrase, existingDay, now)
        if (schedule.isNotEmpty()) return ReminderSlotReply(value = null, schedule = schedule)
    }
    // Earliest split first, so the item keeps as many words as possible. Splits are on the raw words, so the
    // item keeps number words as said; each tail is normalised on its own.
    val words = trimmed.trimEnd('.', '!', '?').split(Regex("\\s+"))
    for (count in 1 until words.size) {
        val head = words.take(count).joinToString(" ")
        val tail = normalizeSpokenClock(words.drop(count).joinToString(" "))
        if (!isReminderSchedulePhrase(tail)) continue
        val schedule = parseReminderPhraseSchedule(tail, existingDay, now)
        if (schedule.isNotEmpty()) return ReminderSlotReply(value = head.replace(TRAILING_PREPOSITION, ""), schedule = schedule)
    }
    return ReminderSlotReply(value = trimmed, schedule = emptyMap())
}

/** The answer to the item question when it names one date, or null when it has none, or the date cannot be told from the task. */
private fun itemWithDate(answer: String, missingSlot: String, existingParams: Map<String, String>, now: LocalDateTime): ReminderSlotReply? {
    val dates = SpokenDates.find(answer, now.toLocalDate())
    val said = dates.singleOrNull() ?: return null
    fun read(text: String) = parseReminderSlotReply(text, missingSlot, existingParams, now)
    ReminderAnswer.dateOfTask(answer, said, ::read)?.let { return it }
    val (plain, weekday) = ReminderAnswer.itemWithWeekday(answer, said)
    val reply = read(plain)
    if (reply.value?.contains(weekday) == true) {
        if (!ReminderAnswer.isDayOfReminder(answer, said) || ReminderAnswer.dateIn(answer, now.toLocalDate()) == null) return null
        return ReminderSlotReply(value = answer.trimEnd('.', '!', '?'), schedule = mapOf("day" to said.text))
    }
    val day = ReminderAnswer.dayFor(said, weekday, reply.schedule["day"]) ?: return null
    // "Ring mum on 31 april" has no such day: nothing is kept, and the question is asked again.
    if (ReminderAnswer.dateIn(answer, now.toLocalDate()) == null) return ReminderSlotReply(value = null, schedule = emptyMap())
    return reply.copy(schedule = reply.schedule + ("day" to day))
}

/**
 * The reply to a pending slot, read the way the reminder and set_alarm rules read it (#2234): the schedule split for
 * add_reminder and the morning/evening reply to set_alarm's am/pm question. Null when the slot takes the plain reply.
 */
fun scheduleSlotReply(
    intentName: String,
    missingSlot: String,
    message: String,
    existingParams: Map<String, String>,
    now: LocalDateTime = LocalDateTime.now(),
): ReminderSlotReply? =
    if (intentName == "add_reminder" || (intentName in ALARM_TIME_INTENTS && missingSlot == TIME_OF_DAY_SLOT)) {
        parseReminderSlotReply(message, missingSlot, existingParams, now)
    } else {
        null
    }

private val ALARM_TIME_INTENTS = setOf("set_alarm", AlarmChange.INTENT)

/** The alarm time question again, after an answer that is no time. */
fun alarmTimeReask(intentName: String): String =
    "$SLOT_RETRY_APOLOGY " + if (intentName == AlarmChange.INTENT) "What time should I move it to?" else "What time should I set the alarm for?"

/** A bare 24-hour alarm answer, "20" or "at 20" (#2993): 13 to 23, read as that clock on the hour. */
private val BARE_24_HOUR_ALARM_RE = Regex("""(?:at\s+)?(1[3-9]|2[0-3])""")

/**
 * A set_alarm `time` reply that is a bare hour (#2229): the schedule params that ask morning or evening. Null when the reply
 * is an explicit time or the slot is not set_alarm's `time`. Shared by the chat slot filler and the Actions screen (#2234).
 */
fun bareAlarmTimeSchedule(
    intentName: String,
    missingSlot: String,
    message: String,
    now: LocalDateTime = LocalDateTime.now(),
    existingParams: Map<String, String> = emptyMap(),
): Map<String, String>? {
    // #3326: the handler knows the alarm, so it decides whether "8" has to be asked.
    if (intentName == AlarmChange.INTENT) {
        return bareAlarmTimeSchedule("set_alarm", missingSlot, message, now, existingParams)?.let(AlarmChange::timeAnswer)
    }
    if (intentName != "set_alarm" || missingSlot != "time") return null
    // #3240: "8am the day after tomorrow" keeps its day. "In two days" is still asked again (#2982).
    // Read first: the length check below takes "the day" for a length.
    if (message.contains("tomorrow", ignoreCase = true)) {
        RequestedDay.asWeekday(message, clockAt(now))?.let { said ->
            if (dayConflicts(existingParams["day"]) || !isWholeClockAnswer(said.trim().trimEnd('.', '!', '?'))) return null
            return alarmTimeParams(said, now).takeIf { "time" in it || BARE_TIME_PARAM in it }
        }
    }
    // A relative time ("in 20 minutes", "half an hour") is the clock that many minutes after now, on its own day (#2982).
    // A refused length, or a relative time on a day already set, is not read here: the alarm validator asks again.
    val spoken = normalizeSpokenClock(message.trim())
    if (RouterFrames.refusesTimeAnswer(spoken)) return null
    relativeClockAnswer(spoken, now)?.let { relative ->
        if (dayConflicts(existingParams["day"])) return null
        return alarmClockParams(relative.clock, now) + ("day" to relative.day)
    }
    // A lone "noon", "midday", "midnight" or "twelve" is the clock it means (#2523), so it is read as that clock.
    val trimmed = message.trim().trimEnd('.', '!', '?')
    // A bare 24-hour hour, "20" or "at 20", is that clock on the hour: it has no am or pm to ask (#2993).
    BARE_24_HOUR_ALARM_RE.matchEntire(trimmed.lowercase())?.let { m ->
        return alarmClockParams("${m.groupValues[1]}:00", now)
    }
    val lone = loneNoonOrMidnightAsDigits(trimmed)
    if (lone != trimmed) return alarmTimeParams(lone, now)
    // #3003 review: a reply is read only when the whole of it is a clock phrase. Anything else is refused, not stored, so the
    // filler asks again or cancels (see refusesAlarmTimeReply).
    if (!isWholeClockAnswer(trimmed)) return null
    // Round 2: the label is split off the end first, so "noon" or "midnight" in a label never replaces the time. Only
    // "called X" or "for the X" names the alarm; "for work" is filler and sets no label.
    val split = splitAnswerLabel(clockReadingOf(trimmed))
    val reading = split.clock
    val labelParams = split.label?.let { mapOf("label" to it) } ?: emptyMap()
    MORNING_TWELVE_RE.matchEntire(reading)?.let { m ->
        val minutes = m.groupValues[1].ifEmpty { "00" }
        return mapOf("hours" to "0", "minutes" to minutes, "time" to "00:$minutes") + labelParams
    }
    wordClockSchedule(reading)?.let { return it + labelParams }
    val worked = alarmTimeParams(reading, now).filterKeys { it != "label" }
    if (worked.containsKey(BARE_TIME_PARAM)) return worked + labelParams
    // A time already worked out ("1900 hours", "20 o'clock", "half 5 pm") is kept when the reply itself is not a clock that
    // resolveTime reads, so the alarm is set and not "Couldn't parse time" (#2998). A reply resolveTime reads keeps its path.
    if (!worked.containsKey("time") || resolveTime(normalizeSlotReply(message, "time")) != null) return null
    return thisWeekday(reading, tonightDay(reading, worked)) + labelParams
}

/** "12 in the morning", "12:15 in the morning", "12 am": the small hours, 00:mm. */
private val MORNING_TWELVE_RE = Regex(
    """^(?:at\s+)?12(?::(\d{2}))?\s+(?:in\s+the\s+morning|am|a\.m\.)$""",
    RegexOption.IGNORE_CASE,
)

/**
 * #3003 review: a reply to the alarm time question that is not a whole clock phrase, and not a relative time or a
 * refused length. The filler does not store it: a cancel-led reply cancels, anything else asks the time again.
 */
fun refusesAlarmTimeReply(intentName: String, missingSlot: String, message: String, now: LocalDateTime): Boolean {
    if (intentName !in ALARM_TIME_INTENTS || missingSlot != "time") return false
    // A reply with no number in it ("what's the weather", "never mind") has no wrong time to refuse: it takes the path it
    // takes on dev, so its wording and state do not change.
    if (!NUMBER_IN_REPLY.containsMatchIn(message)) return false
    val spoken = normalizeSpokenClock(message.trim())
    if (RouterFrames.refusesTimeAnswer(spoken) || relativeClockAnswer(spoken, now) != null) return false
    return !isWholeClockAnswer(message)
}

/** A digit or a number word (one to twelve, twenty to fifty, hundred): a reply that gives a time or a count. */
private val NUMBER_IN_REPLY = Regex(
    "\\d|\\b(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|twenty|thirty|forty|fifty|hundred)\\b",
    RegexOption.IGNORE_CASE,
)

/** A reply that starts with a cancel word, so "stop, 8pm" and "cancel the 8pm one" cancel the question. */
fun isCancelLedAlarmReply(message: String): Boolean = CANCEL_LED_REPLY.containsMatchIn(message.trim())

private val CANCEL_LED_REPLY = Regex(
    """^(?:(?:ok(?:ay)?|no|just|please)[\s,.!]+)*(?:stop|cancel|never\s*mind|forget\s+it|no\s+thanks|leave\s+it)\b""",
    RegexOption.IGNORE_CASE,
)

private const val WEEKDAY = "(?:mon|monday|tue|tues|tuesday|wed|weds|wednesday|thu|thur|thurs|thursday|fri|friday|sat|saturday|sun|sunday)"
private const val DAY_PART = "(?:in\\s+the\\s+(?:morning|afternoon|evening|arvo)|at\\s+night|morning|afternoon|evening|arvo)"
private const val DAY_WORD = "(?:today|tonight|tomorrow(?:\\s+(?:$DAY_PART|night))?|(?:this|next)\\s+$WEEKDAY|$WEEKDAY(?:\\s+$DAY_PART)?|" +
    "this\\s+(?:morning|afternoon|evening|arvo)|on\\s+$WEEKDAY)"
private const val NUM_HOUR = "(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)"
private const val NUM_UNIT = "(?:one|two|three|four|five|six|seven|eight|nine)"
private const val NUM_MINUTE = "(?:oh\\s+$NUM_UNIT|ten|fifteen|twenty(?:\\s+$NUM_UNIT)?|thirty|forty(?:\\s+five)?|fifty|five)"
private const val HOUR = "(?:\\d{1,2}|$NUM_HOUR)"
private const val CLOCK = "(?:(?:a\\s+)?(?:half|quarter)\\s+(?:past|to)\\s+$HOUR|(?:$NUM_MINUTE|\\d{1,2})\\s+(?:past|to)\\s+$HOUR|" +
    "$HOUR(?:[:.\\s]+(?:\\d{2}|$NUM_MINUTE))?|\\d{4}|noon|midday|midnight)(?:\\s*(?:a\\.?m\\.?|p\\.?m\\.?|am|pm|o'clock|hours|hrs|ish))*"
private const val LEAD = "(?:(?:yes|yeah|ok|okay|um|uh|please|let's say|i'd like|set it for|set (?:an? )?alarm for|" +
    "set (?:an? )?alarm at|wake me up at|wake me at|at about|about|at|for|by|around|make it|sure)[ ,]+)*"
private const val ENDING = "(?:,?\\s*(?:please|thank you|thanks|sharp))*"
private const val LABEL = "(?:,?\\s+(?:called|for)\\s+[a-z][a-z ]*)?"

/**
 * #3003 review: the whole reply is a clock phrase, read on its normalised form (see [clockReadingOf]). An optional lead-in
 * (yes, ok, um, please, let's say, I'd like, set it for, at about, for), an optional day word, one clock (digits with
 * optional minutes, a.m./p.m., "7ish", "5 past 7", "a quarter to 8", noon, midday, midnight), an optional day word or day part
 * after it, optional please or thanks, and an optional label. Nothing else ("8pm on the 3rd", "every friday", "not 8", "8 or 9",
 * "20 percent") is a clock. ICU-safe syntax (#1968).
 */
private val WHOLE_CLOCK_ANSWER = Regex(
    "^$LEAD(?:$DAY_WORD,?\\s+(?:at\\s+)?)?$CLOCK(?:,?\\s*(?:$DAY_WORD|$DAY_PART))?$ENDING$LABEL\\s*$",
    RegexOption.IGNORE_CASE,
)

private val LABEL_CLAUSE_RE = Regex("""\b(?:called|for\s+the)\s+[a-z]""", RegexOption.IGNORE_CASE)

/** The reply as the clock reader sees it: normalised spoken clock, lower case, no final punctuation. */
internal fun clockReadingOf(message: String): String =
    normalizeSpokenClock(normalizeSlotReply(message.trim(), "time")).trim().lowercase().trimEnd('.', '!', '?').trim()

/**
 * The grammar is matched on the spoken form of the whole reply, before [normalizeSlotReply] strips a restated command: that
 * strip would turn "set a timer for 20" into "20", which is not a clock answer for an alarm.
 */
internal fun isWholeClockAnswer(message: String): Boolean {
    val reading = normalizeSpokenClock(message.trim()).lowercase().trimEnd('.', '!', '?').trim()
    if (!WHOLE_CLOCK_ANSWER.matches(reading)) return false
    // Round 2: "7 to 8 pm" (a minute and an hour with an am or pm) could mean two things: asked again. "five to eight" and
    // "10 to 8" with no am or pm are a bare hour, asked morning or evening.
    if (DIGIT_TO_WITH_SUFFIX_RE.containsMatchIn(reading)) return false
    // Round 2: a "for X" or "called X" tail that holds a day, a date, a month, a holiday or a repeat is not a label: asked again.
    val tail = splitAnswerLabel(reading).tail ?: return true
    return !BAD_LABEL_RE.containsMatchIn(tail)
}

private val DIGIT_TO_WITH_SUFFIX_RE = Regex(
    """\b\d{1,2} to \d{1,2}\b.*\b(?:a\.?m\.?|p\.?m\.?|am|pm|o'clock|hours|hrs)\b""",
    RegexOption.IGNORE_CASE,
)

/** Words that make a "for X" or "called X" tail a day, date, month, holiday or repeat, so it is not a label. */
private val BAD_LABEL_RE = Regex(
    """\b(?:today|tonight|tomorrow|yesterday|weekdays?|weekends?|mondays?|tuesdays?|wednesdays?|thursdays?|fridays?|saturdays?|""" +
        """sundays?|mon|tue|tues|wed|thu|thur|thurs|fri|sat|sun|january|february|march|april|june|july|august|september|""" +
        """october|november|december|jan|feb|mar|apr|jun|jul|aug|sept|oct|nov|dec|christmas|easter|new\s+year|boxing|anzac|""" +
        """eve|every|daily|weekly|monthly|each|repeat|recurring|again|first|second|third|fourth|fifth|sixth|seventh|eighth|""" +
        """ninth|tenth|twelfth|\d+)\b""",
    RegexOption.IGNORE_CASE,
)

/** A reply split into its clock part, the label it names ("called X" or "for the X", else null) and the raw tail words. */
internal data class AnswerClock(val clock: String, val label: String?, val tail: String?)

private val ANSWER_ENDING_RE = Regex("""(?:,?\s*(?:please|thank you|thanks|sharp))+$""")
private val LABEL_TAIL_RE = Regex("""\s*,?\s+(called|for)\s+((?:the\s+)?[a-z][a-z ]*?)$""")

internal fun splitAnswerLabel(reading: String): AnswerClock {
    val body = reading.replace(ANSWER_ENDING_RE, "").trimEnd()
    val m = LABEL_TAIL_RE.find(body) ?: return AnswerClock(body, null, null)
    val words = m.groupValues[2]
    return AnswerClock(
        clock = body.substring(0, m.range.first),
        // Round 3: every tail that is not a day, date or repeat (BAD_LABEL_RE, checked in isWholeClockAnswer) is the label.
        label = words.removePrefix("the ").trim(),
        tail = words,
    )
}

/** "this friday" said, not "friday": the handler reads "this <day>" as today when it is that day (#3003 round 2). */
private val THIS_WEEKDAY_RE = Regex(
    """\bthis\s+(mon|monday|tue|tues|tuesday|wed|weds|wednesday|thu|thur|thurs|thursday|fri|friday|sat|saturday|sun|sunday)\b""",
    RegexOption.IGNORE_CASE,
)

private val WEEKDAY_FULL_NAMES = mapOf(
    "mon" to "monday", "monday" to "monday", "tue" to "tuesday", "tues" to "tuesday", "tuesday" to "tuesday",
    "wed" to "wednesday", "weds" to "wednesday", "wednesday" to "wednesday", "thu" to "thursday", "thur" to "thursday",
    "thurs" to "thursday", "thursday" to "thursday", "fri" to "friday", "friday" to "friday", "sat" to "saturday",
    "saturday" to "saturday", "sun" to "sunday", "sunday" to "sunday",
)

private fun thisWeekday(reading: String, params: Map<String, String>): Map<String, String> {
    val named = THIS_WEEKDAY_RE.find(reading)?.groupValues?.get(1)?.lowercase() ?: return params
    val full = WEEKDAY_FULL_NAMES[named] ?: return params
    return if (params["day"] == full) params + ("day" to "this $full") else params
}

private val NOON_WORD = Regex("""\b(?:noon|midday)\b""", RegexOption.IGNORE_CASE)
private val MIDNIGHT_WORD = Regex("""\bmidnight\b""", RegexOption.IGNORE_CASE)
private val TONIGHT_WORD = Regex("""\btonight\b""", RegexOption.IGNORE_CASE)
private val AM_WORD = Regex("""(?<![a-z])(?:a\.?m\.?|am)(?![a-z])""", RegexOption.IGNORE_CASE)

/**
 * "noon tomorrow", "tomorrow at noon", "midnight tonight", "midnight tomorrow": noon is 12:00, midnight is 00:00. Midnight
 * tonight is the end of tonight, so 00:00 tomorrow. Null when the reply has no noon or midnight.
 */
private fun wordClockSchedule(reading: String): Map<String, String>? {
    val noon = NOON_WORD.containsMatchIn(reading)
    if (!noon && !MIDNIGHT_WORD.containsMatchIn(reading)) return null
    val tonight = TONIGHT_WORD.containsMatchIn(reading)
    val tomorrow = reading.contains("tomorrow")
    if (!tonight && !tomorrow) return null
    return when {
        noon && tomorrow -> mapOf("hours" to "12", "minutes" to "0", "time" to "12:00", "day" to "tomorrow")
        noon -> mapOf("hours" to "12", "minutes" to "0", "time" to "12:00", "day" to "today", "day_cue" to "tonight")
        tonight -> mapOf("hours" to "0", "minutes" to "0", "time" to "00:00")
        else -> mapOf("hours" to "0", "minutes" to "0", "time" to "00:00", "day" to "tomorrow")
    }
}

/**
 * "tonight" with an am time (or 12:30am) means the coming night: tomorrow. "tonight" with a pm or 24-hour time is tonight, so it
 * carries day "today" and day cue "tonight", and set_alarm refuses it once it has passed (#3003 review). A time with a day
 * already set is left as it is.
 */
private fun tonightDay(reading: String, params: Map<String, String>): Map<String, String> {
    if (!TONIGHT_WORD.containsMatchIn(reading) || !params.containsKey("time") || reading.contains("tomorrow")) return params
    // Round 2: an am hour (0 to 11) with "tonight" means the coming night. It carries no day: the handler picks today if
    // that time is still ahead, otherwise tomorrow, so "1am tonight" at 00:30 is 01:00 today. A pm or 24-hour hour is tonight.
    val hour = resolveTime(params.getValue("time"))?.hour ?: return params
    return if (hour < 12) params - "day" - DAY_CUE_PARAM
    else params + mapOf("day" to "today", DAY_CUE_PARAM to "tonight")
}

/**
 * The am/pm question again after a reply that was not an answer: "Sorry, I didn't catch that. Morning or evening?"
 * The question is rebuilt from [existingParams], so repeated misses do not stack the apology.
 */
fun apologisedTimeOfDayQuestion(slot: SlotSpec, existingParams: Map<String, String>): SlotSpec {
    val question = pendingTimeOfDaySlot(existingParams)?.promptTemplate ?: slot.promptTemplate
    return slot.copy(promptTemplate = "$SLOT_RETRY_APOLOGY $question")
}

/** The apology that opens a slot re-ask (#2416). */
const val SLOT_RETRY_APOLOGY = "Sorry, I didn't catch that."

/**
 * The apology in front of a re-ask of [question], or "" when [question] already opens with one. A question that was
 * apologised on an earlier miss keeps its single apology, so a silence after a non-answer does not speak it twice
 * (#2416). Used by the display and the spoken text of every re-ask.
 */
fun retryApologyPrefix(question: String): String =
    if (question.trimStart().startsWith("sorry", ignoreCase = true)) "" else "$SLOT_RETRY_APOLOGY "

/** [question] re-asked with one apology in front (#2416). */
fun withRetryApology(question: String): String = retryApologyPrefix(question) + question

/**
 * The slot to ask next: the first required slot still blank, else the am/pm question for a pending
 * bare hour (#2132). While that question is pending it stands in for the blank "time".
 */
fun firstMissingSlot(requiredSlots: Map<String, SlotSpec>, params: Map<String, String>): SlotSpec? {
    val timeOfDay = pendingTimeOfDaySlot(params) ?: pendingCalendarAmPmSlot(params)
    val missing = requiredSlots.entries
        .firstOrNull { (key, _) ->
            // #3329: an email that has its text needs no subject. Only send_email has one.
            params[key].isNullOrBlank() && !(timeOfDay != null && key == "time") && !(key == "subject" && !params["body"].isNullOrBlank())
        }
        ?.value
        ?: timeOfDay
    // #2810: the reminder time question joins the item with "to" or "about" depending on whether the item is a verb
    // phrase or a noun phrase. The joining word is computed here, once, so both the registry and the router template
    // read the same natural wording.
    return if (missing?.name == "time" && params["item"] != null) {
        missing.copy(promptTemplate = missing.promptTemplate.replace("{join}", reminderItemJoiningWord(params["item"].orEmpty())))
    } else {
        missing
    }
}

/**
 * The am/pm question for a create_calendar_event bare hour that is not answered yet (#2510): "What time — 3am or 3pm?".
 * Null when no bare hour is pending or the time is already set.
 */
fun pendingCalendarAmPmSlot(params: Map<String, String>): SlotSpec? {
    val hour = params[CalendarSlotExtractor.CALENDAR_HOUR_KEY]?.takeIf { it.isNotBlank() } ?: return null
    if (!params["time"].isNullOrBlank()) return null
    return SlotSpec(name = "time", promptTemplate = "What time — ${hour}am or ${hour}pm?")
}

/**
 * The params of a completed reminder. "tonight" is today for the handler, and [DAY_CUE_PARAM] keeps the word
 * for the past-time message. The am/pm question's own keys are not part of the reminder.
 */
fun completedSlotParams(params: Map<String, String>): Map<String, String> {
    val reminder = params - BARE_TIME_PARAM - BARE_SPOKEN_PARAM - TIME_OF_DAY_SLOT - DAY_PART_PARAM
    return if (reminder["day"] == "tonight") reminder + mapOf("day" to "today", DAY_CUE_PARAM to "tonight") else reminder
}


private val DATE_AS_READ = Regex("\\d{1,2} [A-Z][a-z]+(?: \\d{4})?")

private fun normalizeReminderDay(raw: String): String {
    // "1 March 2027" and "1 March" are dates, not a day name (#3322).
    if (DATE_AS_READ.matches(raw)) return raw
    val maybeNext = if (raw.startsWith("next ", ignoreCase = true)) "next " else ""
    val day = raw.removePrefix("next ").removePrefix("Next ").lowercase()
    val normalized = when (day) {
        "mon" -> "monday"
        "tue", "tues" -> "tuesday"
        "wed", "weds" -> "wednesday"
        "thu", "thur", "thurs" -> "thursday"
        "fri" -> "friday"
        "sat" -> "saturday"
        "sun" -> "sunday"
        else -> day
    }
    return "$maybeNext$normalized"
}

private fun normalizeTimeSlotReply(trimmed: String): String {
    val withoutCommand = trimmed.replace(TIME_RESTATED_COMMAND, "")
    return withoutCommand.replace(Regex("^(?:for|at|by)\\s+", RegexOption.IGNORE_CASE), "").trim()
}

/** A time reply that restates the alarm command: "set an alarm for 6", "set a timer for 6" (#2585). */
private val TIME_RESTATED_COMMAND = Regex(
    """^(?:set\s+(?:an?|the)?\s*(?:alarm|timer|time)\s+(?:for|at)|timer\s+for)\s+""",
    RegexOption.IGNORE_CASE,
)

/** A duration reply that restates the timer command: "set a timer for 10 minutes", "set a time for five minutes" (#2585). */
private val DURATION_RESTATED_COMMAND = Regex(
    """^(?:set\s+(?:an?|the)?\s*(?:timer|time)\s+for|timer\s+for)\s+""",
    RegexOption.IGNORE_CASE,
)

/**
 * Convert a natural-language duration string to total seconds.
 *
 * Supports patterns like "5 minutes", "30 seconds", "1 hour", "2 hours 30 minutes",
 * "minute 5", "a minute", "an hour", and simple word numbers ("two minutes", "one hour").
 * Returns the raw input if parsing fails, letting downstream code produce a clear error.
 */
private fun normalizeDurationSlotReply(trimmed: String): String {
    // A restated command ("set a time for five minutes") is stripped first; anything else still has to parse on its own.
    val input = trimmed.trim().replace(DURATION_RESTATED_COMMAND, "").lowercase()
    // "An hour thirty" is an hour and thirty minutes (#3368).
    TimerWording.secondsOf(input)?.let { return it.toString() }
    // "5 minutes and 10" is asked again, as in a command. The 10 is never dropped.
    if (TimerWording.isUnclearLength(input)) return trimmed
    // A relative or written duration ("half an hour", "an hour and a half", "in 20 minutes") is its minutes (#2982).
    (RouterFrames.relativeWhen(input) as? RouterFrames.RelativeWhen.Minutes)?.let { return (it.minutes * 60).toString() }

    // Word-to-number mapping for simple English number words
    val wordNumbers = mapOf(
        "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4,
        "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
        "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15,
        "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19, "twenty" to 20,
        "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60,
    )

    // Multiplier per time unit
    fun unitMultiplier(unit: String): Long? = when (unit) {
        "second", "seconds", "sec", "secs", "s" -> 1
        "minute", "minutes", "min", "mins", "m" -> 60
        "hour", "hours", "hr", "hrs", "h" -> 3600
        else -> null
    }

    // Try to extract a numeric value and unit
    fun parseValue(raw: String): Pair<Long, Long>? {
        // Pattern 1: "<value> <unit>"  e.g. "5 minutes", "2 hours"
        val simplePattern = Regex("""^(?:about\s+|around\s+)?(\d+)\s+(second|seconds|sec|secs|s|minute|minutes|min|mins|m|hour|hours|hr|hrs|h)\s*(?:and\s+)?(\d+)?\s*(second|seconds|sec|secs|s|minute|minutes|min|mins|m|hour|hours|hr|hrs|h)?$""")
        val m1 = simplePattern.matchEntire(raw)
        if (m1 != null) {
            val v1 = m1.groupValues[1].toLongOrNull() ?: return null
            val u1 = unitMultiplier(m1.groupValues[2]) ?: return null
            var total = v1 * u1
            if (m1.groupValues[3].isNotBlank() && m1.groupValues[4].isNotBlank()) {
                val v2 = m1.groupValues[3].toLongOrNull() ?: return null
                val u2 = unitMultiplier(m1.groupValues[4]) ?: return null
                total += v2 * u2
            }
            return Pair(total, u1.coerceAtLeast(1) / 60)
        }

        // Pattern 2: word number + unit  e.g. "five minutes", "two hours"
        val wordPattern = Regex("""^(?:about\s+|around\s+)?([a-z]+)\s+(second|seconds|sec|secs|s|minute|minutes|min|mins|m|hour|hours|hr|hrs|h)$""")
        val m2 = wordPattern.matchEntire(raw)
        if (m2 != null) {
            val number = wordNumbers[m2.groupValues[1]] ?: return null
            val mult = unitMultiplier(m2.groupValues[2]) ?: return null
            return Pair(number.toLong() * mult, mult)
        }

        // Pattern 3: "a minute", "an hour" — special case for "a"/"an"
        val aPattern = Regex("""^(?:a|an)\s+(second|seconds|sec|secs|s|minute|minutes|min|mins|m|hour|hours|hr|hrs|h)$""")
        val m3 = aPattern.matchEntire(raw)
        if (m3 != null) {
            val mult = unitMultiplier(m3.groupValues[1]) ?: return null
            return Pair(1 * mult, mult)
        }

        // Pattern 4: unit-first  e.g. "minute 5"
        val unitFirstPattern = Regex("""^(second|seconds|sec|secs|s|minute|minutes|min|mins|m|hour|hours|hr|hrs|h)\s+(\d+)$""")
        val m4 = unitFirstPattern.matchEntire(raw)
        if (m4 != null) {
            val mult = unitMultiplier(m4.groupValues[1]) ?: return null
            val number = m4.groupValues[2].toLongOrNull() ?: return null
            return Pair(number * mult, mult)
        }

        return null
    }

    val parsed = parseValue(input)
    return if (parsed != null) {
        parsed.first.toString()
    } else {
        // Return raw — downstream handler will produce a clear error
        trimmed
    }
}

private fun normalizeDateSlotReply(trimmed: String): String {
    DATE_SLOT_TRAILING_VALUE.matchEntire(trimmed)?.groupValues?.get(1)?.trim()?.let { return it }
    return trimmed.replace(Regex("^(?:on|for)\\s+", RegexOption.IGNORE_CASE), "").trim()
}

private val DATE_SLOT_TRAILING_VALUE = Regex(
    """(?i).*(?:\b(?:is|on|for)\b)\s+((?:\d{1,2}(?:st|nd|rd|th)?(?:\s+of)?\s+[a-zA-Z]+(?:\s+\d{4})?|[a-zA-Z]+\s+\d{1,2}(?:st|nd|rd|th)?(?:,?\s+\d{4})?|\d{4}-\d{2}-\d{2}|\d{1,2}[/-]\d{1,2}[/-]\d{4}|today|tomorrow|tonight|(?:this|next)\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|week|month|year)|monday|tuesday|wednesday|thursday|friday|saturday|sunday))$""",
)

internal fun clockAt(now: LocalDateTime): Clock = Clock.fixed(now.toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
