package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.calendarDefaultHour
import com.kernel.ai.core.skills.slot.SlotSpec
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/*
 * Bare-hour rule for reminder times (#2132, #2146).
 *
 * A clock hour 1 to 11 given with no am/pm and no day-part word ("7", "6:30", "7 o'clock", "six")
 * is ambiguous. Then: "tonight" / "this evening" makes it PM on that day (hours 5 to 11); hours 1 to 4
 * with "tonight" ask which. With no day or a named future day, the calendar's rule reads it (owner 17 Dec):
 * 1 to 7 is pm, 8 to 11 am, 12 noon ("tomorrow at 2" is 14:00, "tomorrow at 9" is 09:00). With no day, a time that has
 * already passed moves to tomorrow ("at 4" said at 5 pm is 16:00 tomorrow). Hour 0, hour 12, 24-hour
 * times, and any am/pm or day-part word keep their meaning.
 * "tonight" with an explicit morning time ("6 in the morning", "7am") is the next occurrence of that clock time.
 * "quarter to 1" and "ten to eight" are bare hours too: the spoken hour (1, 8) is the one asked about.
 */

/** Param holding an "HH:mm" clock time that still needs am/pm. For "quarter to 1" it is 00:45. */
internal const val BARE_TIME_PARAM = "bare_time"

/** Param holding the spoken form of a [BARE_TIME_PARAM] question ("quarter to 1") when it is not a plain hour. */
internal const val BARE_SPOKEN_PARAM = "bare_spoken"

/** Slot name of the am/pm question for a pending [BARE_TIME_PARAM]. */
internal const val TIME_OF_DAY_SLOT = "time_of_day"

/** Param set to "tonight" when the reminder's day was said as tonight; the past-time message uses it. */
internal const val DAY_CUE_PARAM = "day_cue"

/**
 * Param set when a reminder's weekday and its date disagree ("next wednesday the 5th"). The handler answers with the
 * question in it and saves nothing (#2698 review).
 */
internal const val DAY_CONFLICT_PARAM = "day_conflict"

/** Param holding the day part ("morning", "night") said with a day and no time, for the later time question. */
internal const val DAY_PART_PARAM = "day_part"

/**
 * A bare reading. [hour] and [minute] are the clock time before am/pm. [spokenHour] is the hour the user
 * named, which differs from [hour] for "N to H" ("quarter to 1" is hour 0 and spoken hour 1). [spoken] is
 * that phrase, kept for the question when it is not a plain hour.
 */
internal data class BareHour(
    val hour: Int,
    val minute: Int,
    val spokenHour: Int = hour,
    val spoken: String? = null,
) {
    // Adding 12 for pm then stays within 12..23: no path can build an hour above 23.
    init {
        require(hour in 0..11 && minute in 0..59) { "bare hour $hour:$minute is outside 0..11:0..59" }
    }
}

private val EVENING_CUE = Regex("""\b(?:tonight|this\s+evening)\b(?!')""", RegexOption.IGNORE_CASE)
private val TRAILING_EVENING_CUE = Regex("""\b(?:tonight|this\s+evening)\s*[.!?]*$""", RegexOption.IGNORE_CASE)
private val DAY_PART = Regex("""\b(?:morning|afternoon|evening|night)\b""", RegexOption.IGNORE_CASE)
private val TONIGHT_AT_TWELVE_RE = Regex(
    """\btonight\s+(?:at\s+)?(?:12|twelve)(?::(\d{2}))?\b|\b(?:12|twelve)(?::(\d{2}))?\s+tonight\b""",
    RegexOption.IGNORE_CASE,
)
private val AM_PM = Regex("""(?<![a-z])(?:am|pm|a\.m\.?|p\.m\.?)(?![a-z])""", RegexOption.IGNORE_CASE)

/** "N to H" or "quarter to H" with the spoken hour H, after [normalizeSpokenClock]. */
private val TO_HOUR_PHRASE = Regex("""\b(quarter|\d{1,2})\s+to\s+(\d{1,2})(?![\d:])""", RegexOption.IGNORE_CASE)

/** Words of an answer to "Morning or evening?" once fillers are dropped. */
private val AM_WORDS = setOf("morning", "am")
private val PM_WORDS = setOf("evening", "afternoon", "night", "pm", "tonight")
private val ANSWER_FILLERS = setOf("please", "pls", "thanks", "thank", "you", "mate")
private val YES_ANSWER = setOf("yes", "yeah", "yep", "yup")
private val NO_ANSWER = setOf("no", "nope")

/** True when the text says "tonight" or "this evening" (not "tonight's"). */
internal fun hasEveningCue(text: String): Boolean = EVENING_CUE.containsMatchIn(text)

/** True when the utterance ends with "tonight" or "this evening": "remind me to put the bins out tonight". */
internal fun endsWithEveningCue(utterance: String): Boolean = TRAILING_EVENING_CUE.containsMatchIn(utterance)

/** True when the utterance says "tonight at <timePhrase>" or "this evening by <timePhrase>". */
internal fun eveningCueBeforeTime(utterance: String, timePhrase: String): Boolean {
    if (timePhrase.isBlank()) return false
    return Regex("""\b(?:tonight|this\s+evening)\s+(?:at|by)\s+""" + Regex.escape(timePhrase), RegexOption.IGNORE_CASE)
        .containsMatchIn(utterance)
}

/**
 * The bare reading of a time phrase, or null when the phrase has am/pm or a day-part word (other than
 * the evening cue), or its hour is not 1 to 11. Digits go through [QuickIntentRouter.parseAlarmTime]
 * so compact times ("7 30") read as 7:30. Spoken hours ("six", "at six") are read when there are no digits.
 */
internal fun bareHourIn(timePhrase: String, evening: Boolean = hasEveningCue(timePhrase)): BareHour? {
    val cleaned = normalizeSpokenClock(timePhrase.trim().lowercase())
    if (cleaned.isEmpty() || AM_PM.containsMatchIn(cleaned)) return null
    // "06:00", "0600" and "oh six hundred" are explicit clocks, not bare hours (#2234).
    if (LEADING_ZERO_TIME.containsMatchIn(cleaned)) return null
    val parsed = QuickIntentRouter.parseAlarmTime(cleaned)
    // "tonight" and "this evening" are the evening cue, not a day part: "this evening at 7" is a bare 7.
    // "at night" is a day part, except that "tonight at 2 at night" is asked which, like "tonight at 2".
    val dayPart = QuickIntentRouter.parseClockTime(EVENING_CUE.replace(cleaned, " ")).dayPartNextToHour
    if (dayPart != null) {
        val asked = dayPart == "night" && evening && parsed["hours"]?.toInt() in 1..4
        if (!asked) return null
    }

    // "at 7 to 8" is not a minute phrase, so the bare hour rule reads its hour.
    TO_HOUR_PHRASE.find(cleaned)?.takeIf { isMinuteStep(it) }?.let { return toHourBare(it, parsed) }

    val hours = parsed["hours"]
    if (hours != null) {
        val hour = hours.toInt()
        return if (hour in 1..11) BareHour(hour, parsed.getValue("minutes").toInt()) else null
    }

    // "a" and "an" are quantities, not hours.
    val spoken = cleaned
        .replace(Regex("""\s*o'?clock\b"""), "")
        .replace(Regex("""^(?:at|by)\s+"""), "")
        .trim()
    if (spoken.split(Regex("""[\s-]+""")).any { it == "a" || it == "an" }) return null
    val hour = writtenQuantity(spoken) ?: return null
    return if (hour in 1..11) BareHour(hour, 0) else null
}

/** True when the "N to H" phrase names a minute step (see [QuickIntentRouter.isToMinuteCount]). */
private fun isMinuteStep(match: MatchResult): Boolean {
    val before = match.groupValues[1].let { if (it == "quarter") 15 else it.toInt() }
    return QuickIntentRouter.isToMinuteCount(before)
}

/**
 * "N to H" as a bare reading, from the spoken hour: "twenty to eight" is 7:40, "quarter to 12" is 11:45. The parsed
 * hour is not used, because an evening cue has already moved it to pm ("this evening at twenty to eight" parses as 19:40).
 */
private fun toHourBare(match: MatchResult, parsed: Map<String, String>): BareHour? {
    val spokenHour = match.groupValues[2].toInt()
    if (spokenHour !in 1..12) return null
    val minute = parsed["minutes"]?.toInt() ?: return null
    return BareHour((spokenHour + 11) % 12, minute, spokenHour, match.value)
}

/**
 * The clock time of a bare hour with no evening cue, by the calendar's rule (owner 17 Dec): 1 to 7 is pm, 8 to 11 am and
 * 12 noon. A "N to H" phrase reads its spoken hour H by that rule, then steps back by its minutes ("quarter to 1" is 12:45).
 * With an evening cue it is pm ("tonight at 7" is 19:00).
 */
internal fun resolveBareHour(bare: BareHour, evening: Boolean): LocalTime {
    if (evening) return LocalTime.of(bare.hour + 12, bare.minute)
    val spokenClock = calendarDefaultHour(bare.spokenHour)
    return LocalTime.of(if (bare.spoken != null) spokenClock - 1 else spokenClock, bare.minute)
}

/** The next time [hour]:[minute] reads after [now], as today or tomorrow. A time equal to [now] counts as passed. */
private fun nextOccurrence(hour: Int, minute: Int, now: LocalDateTime): Pair<LocalTime, String> {
    val time = LocalTime.of(hour, minute)
    return if (now.toLocalDate().atTime(time).isAfter(now)) time to "today" else time to "tomorrow"
}

internal fun clockText(hour: Int, minute: Int): String = String.format(Locale.ROOT, "%02d:%02d", hour, minute)

/** The day after [day], a day word as the router normalises it ("tomorrow", "friday", "this friday"), as an ISO date, or null. */
internal fun dayAfterIso(day: String, now: LocalDateTime): String? {
    val today = now.toLocalDate()
    val word = day.lowercase()
    val date = when {
        word == "today" -> today
        word == "tomorrow" -> today.plusDays(1)
        else -> {
            val dayName = word.removePrefix("next ").removePrefix("this ")
            val target = DayOfWeek.entries.firstOrNull { it.name.lowercase() == dayName }
                // "5 March" or "20th", as a date is kept (#2826).
                ?: return SpokenDates.find(if (word.last().isLetter() && " " !in word) "the $word" else word, today).singleOrNull()?.date?.plusDays(1)?.toString()
            if (word.startsWith("this ") && today.dayOfWeek == target) today
            else today.with(TemporalAdjusters.next(target))
        }
    }
    return date.plusDays(1).toString()
}

/**
 * A time with the day part said after its day ("tomorrow evening at 7"), rewritten from the hour so trailing text
 * cannot hide the day part: "7." or "7 please" still read as pm. Afternoon and evening add 12 to hours 1 to 11, as
 * [QuickIntentRouter.parseAlarmTime] does; morning keeps hours 1 to 11 as am. "night" adds 12 to hours 5 to 11;
 * hours 1 to 4 and 12 keep "at night", so [bareHourIn] still asks about 1 to 4, and 12 at night is midnight.
 * A spoken hour with no digits ("seven") is read as its hour. A time with am/pm, or an hour that cannot change,
 * is returned unchanged.
 */
internal fun timeWithDayPart(time: String, dayPart: String?): String {
    if (dayPart == null || AM_PM.containsMatchIn(time)) return time
    val parsed = QuickIntentRouter.parseAlarmTime(time)
    val hours = parsed["hours"]?.toInt() ?: spokenHour(time) ?: return time
    val minutes = parsed["minutes"]?.toInt() ?: 0
    return when (dayPart.lowercase()) {
        "morning" -> when (hours) {
            in 1..11 -> "${plainClock(hours, minutes)} am"
            // "Tomorrow morning at 12" is "tomorrow at 12 in the morning": asked, not noon (#3047).
            12 -> "${plainClock(hours, minutes)} in the morning"
            else -> time
        }
        "afternoon", "evening" -> if (hours in 1..11) "${plainClock(hours, minutes)} pm" else time
        "night" -> when (hours) {
            in 5..11 -> "${plainClock(hours, minutes)} pm"
            in 1..4, 12 -> "${plainClock(hours, minutes)} at night"
            else -> time
        }
        else -> time
    }
}

private fun plainClock(hour: Int, minute: Int): String = String.format(Locale.ROOT, "%d:%02d", hour, minute)

/** The hour a spoken time names with no digits ("seven", "at seven o'clock"), or null. */
private fun spokenHour(time: String): Int? {
    val words = time.trim().lowercase().replace(Regex("""^(?:at|by)\s+"""), "").replace(Regex("""\s*o'?clock$"""), "")
    return writtenQuantity(words) ?: spokenHourWord(words)
}

/**
 * Schedule params for a reminder time phrase (#2132, #2146, #2164).
 *
 * [QuickIntentRouter.parseAlarmTime] runs first, so its day, label and compact times are kept.
 * [dayWord] is the day the utterance or reply gave, normalised, or null. [eveningCue] is a "tonight" or
 * "this evening" cue in the utterance. "tonight" as a day counts as the same cue. [dayPart] is a day part kept
 * from an earlier turn ("tomorrow morning"); it reads a bare hour as am, pm or night.
 *
 * "<day> night at 12" is midnight at the end of that night, so its day is the day after. A day part said with
 * a day and no time is kept as [DAY_PART_PARAM] for the time question.
 */
internal fun reminderScheduleParams(
    timePhrase: String,
    dayWord: String?,
    eveningCue: Boolean,
    now: LocalDateTime,
    dayPart: String? = null,
): Map<String, String> {
    val phrase = timeWithDayPart(timePhrase, dayPart)
    val clock = QuickIntentRouter.parseClockTime(phrase)
    val parsed = clock.params
    val day = dayWord ?: parsed["day"]
    val evening = eveningCue || day == "tonight"
    val sameDay = day == null || day == "today" || day == "tonight"
    val schedule = twelveParams(phrase, clock, day, evening && sameDay, now)
        ?: scheduleFromPhrase(timePhrase, phrase, parsed, clock.nightNextToHour, day, evening, sameDay, now)
    // "<day> night at 12:xx" is 00:xx at the end of that night, so the day after (#2164). Only the 12-to-0 night
    // conversion moves the day: an am/pm time, or a night word in the label or task, does not.
    val nextDay = day?.takeIf { clock.midnightOfNight && schedule["hours"] == "0" && it != "tonight" }
        ?.let { dayAfterIso(it, now) }
    return if (nextDay != null) schedule + ("day" to nextDay) else schedule
}

/**
 * "12 in the morning" and "tonight at 12" for a reminder, read as for an alarm (#3047, #3012), never as noon. "12 in the morning" alone is
 * 00:00, and with a day it asks "Midday or midnight?". "Tonight at 12" is midnight at the end of tonight. Null for every other time.
 */
private fun twelveParams(
    phrase: String,
    clock: QuickIntentRouter.Companion.ClockTime,
    day: String?,
    isTonight: Boolean,
    now: LocalDateTime,
): Map<String, String>? {
    if (clock.params["hours"] != "12" || AM_PM.containsMatchIn(phrase)) return null
    val minute = clock.params.getValue("minutes").toInt()
    val midnight = mapOf("hours" to "0", "minutes" to minute.toString(), "time" to clockText(0, minute))
    return when {
        clock.dayPartNextToHour == "morning" ->
            if (day == null && BARE_MORNING_TWELVE_RE.matches(normalizeSpokenClock(phrase.trim().lowercase()))) {
                midnight
            } else {
                mapOf(BARE_TIME_PARAM to clockText(0, minute), BARE_SPOKEN_PARAM to "12") + (day?.let { mapOf("day" to it) } ?: emptyMap())
            }
        isTonight -> midnight + ("day" to nextOccurrence(0, minute, now).second)
        else -> null
    }
}

private fun scheduleFromPhrase(
    timePhrase: String,
    phrase: String,
    parsed: Map<String, String>,
    nightNextToHour: Boolean,
    day: String?,
    evening: Boolean,
    sameDay: Boolean,
    now: LocalDateTime,
): Map<String, String> {
    val hours = parsed["hours"]?.toInt()
    val minutes = parsed["minutes"]?.toInt() ?: 0
    // "tomorrow night at 2" is 2 am or 2 at night on that day: ask which, as "tonight at 2" does.
    if (day != null && !sameDay && hours != null && hours in 1..4 && nightNextToHour) {
        return mapOf(BARE_TIME_PARAM to clockText(hours, minutes), "day" to day, DAY_PART_PARAM to "night")
    }
    val bare = bareHourIn(phrase, evening)
    if (bare == null) {
        // "tonight at 6 in the morning" / "tonight at 7am": the next time that clock reads, not tonight.
        if (evening && hours != null && hours in 1..11) {
            val (time, dayFor) = nextOccurrence(hours, minutes, now)
            return parsed.filterKeys { it != "time" && it != "hours" && it != "minutes" && it != "day" } +
                mapOf("time" to clockText(time.hour, time.minute), "day" to dayFor)
        }
        return buildMap {
            putAll(parsed)
            if (day != null) put("day", day)
            if (evening && sameDay) {
                put("day", "today")
                put(DAY_CUE_PARAM, "tonight")
            }
            // A day part said with a day and no time ("tomorrow morning"): kept for the time question.
            if (hours == null) DAY_PART.find(timePhrase)?.let { put(DAY_PART_PARAM, it.value.lowercase()) }
        }
    }
    return parsed.filterKeys { it != "time" && it != "hours" && it != "minutes" } +
        bareHourParams(bare, day, evening, sameDay, now)
}

private fun bareHourParams(
    bare: BareHour,
    day: String?,
    evening: Boolean,
    sameDay: Boolean,
    now: LocalDateTime,
): Map<String, String> {
    val bareTime = clockText(bare.hour, bare.minute)
    val pmTime = clockText(bare.hour + 12, bare.minute)
    val calendar = resolveBareHour(bare, evening = false)
    // The question names the hour the user said: "quarter to 1" asks about 1, not 00:45.
    val spoken = bare.spoken?.let { mapOf(BARE_SPOKEN_PARAM to it) }.orEmpty()
    // A question about the hour, on the day it was given (or no day).
    fun askOnDay(): Map<String, String> = buildMap {
        put(BARE_TIME_PARAM, bareTime)
        if (day != null) put("day", day)
        putAll(spoken)
    }
    return when {
        // "tonight at 1" could be 1 am tomorrow or 1 pm today: ask which.
        evening && bare.spokenHour <= 4 && sameDay -> buildMap {
            put(BARE_TIME_PARAM, bareTime)
            put("day", "tonight")
            putAll(spoken)
        }
        // "this evening at 3" on another day: the hour could be morning or evening, so ask.
        evening && bare.spokenHour <= 4 -> askOnDay()
        evening && sameDay -> mapOf("time" to pmTime, "day" to "today", DAY_CUE_PARAM to "tonight")
        // "this evening at 7" on tomorrow: pm on that day, no question.
        evening -> buildMap {
            put("time", pmTime)
            if (day != null) put("day", day)
        }
        // A named future day: the calendar's rule reads the hour ("tomorrow at 9" is 09:00, "tomorrow at 2" is 14:00).
        day != null && !sameDay -> mapOf("time" to clockText(calendar.hour, calendar.minute), "day" to day)
        // No day: the calendar's time today, or tomorrow when it has already passed. An explicit "today" keeps its day,
        // so a past time is still refused downstream.
        else -> {
            val passed = day == null && !now.toLocalDate().atTime(calendar).isAfter(now)
            buildMap {
                put("time", clockText(calendar.hour, calendar.minute))
                if (passed) put("day", "tomorrow") else if (day != null) put("day", day)
            }
        }
    }
}

/** A leading zero or a 24-hour clock in digits ("0700", "07:00"): an explicit clock, not a bare hour. */
private val LEADING_ZERO_TIME = Regex("""(?<![\d:.])0\d(?::?\d{2})?(?!\d)""")

/** The clock keys [QuickIntentRouter.parseClockTime] sets; [alarmTimeParams] rebuilds them from the time it reads. */
private val ALARM_CLOCK_KEYS = setOf("time", "hours", "minutes", "day")

/**
 * The set_alarm params for a clock phrase as the router has always read it: [QuickIntentRouter.parseClockTime] with the
 * midnight shift ("tomorrow night at 12" is midnight at the end of that night, #2164). Reminder phrasing ("remind me at 7")
 * keeps this routing with no question (#2142).
 */
internal fun alarmClockParams(raw: String, now: LocalDateTime): Map<String, String> {
    val parsed = QuickIntentRouter.parseClockTime(raw)
    val day = parsed.params["day"]
    val nextDay = day
        ?.takeIf { parsed.midnightOfNight && it != "tonight" }
        ?.let { dayAfterIso(it, now) }
    return if (nextDay != null) parsed.params + ("day" to nextDay) else parsed.params
}

/**
 * The set_alarm params for a time phrase (#2229). A bare hour with no day part or evening cue is asked ("Morning or evening?").
 * Am/pm, a leading zero, a 24-hour hour, or a day part sets the clock directly, as [alarmClockParams] reads it. An evening
 * cue sets pm. A wake phrase ([wake]) reads a plain bare hour 1 to 11 as morning: "wake me at 7" is 07:00.
 */
internal fun alarmTimeParams(rawInput: String, now: LocalDateTime, wake: Boolean = false): Map<String, String> {
    val raw = normalizeAlarmDayPartWords(rawInput)
    val cleaned = normalizeSpokenClock(raw.trim().lowercase())
    val isPlaced = unplaceableAfternoonHour(raw) == null
    if (AM_PM.containsMatchIn(cleaned) || (isPlaced && LEADING_ZERO_TIME.containsMatchIn(cleaned))) return alarmClockParams(raw, now)
    val parsed = QuickIntentRouter.parseClockTime(raw)
    val hours = parsed.params["hours"]?.toInt()
    // A day part said apart from the hour: "for the morning" sets am directly; "tomorrow night" and "at night" read as evening.
    // "night" followed by another word is a label ("night shift"), so it is not a day part.
    val dayPart = DAY_PART_IN_TIME_RE.find(cleaned)?.value
    // An hour the afternoon cannot place is asked (am or evening), and the alarm never runs (#2653). The reminder time uses the same reader.
    unplaceableAfternoonHour(raw)?.let { bare ->
        return buildMap {
            put(BARE_TIME_PARAM, clockText(bare.hour, bare.minute))
            parsed.params["day"]?.let { put("day", it) }
        }
    }
    if (hours != null && hours > 12) return alarmClockParams(raw, now)
    // #3003 review: "tonight at 12" is midnight at the end of tonight, 00:00 tomorrow, never noon.
    TONIGHT_AT_TWELVE_RE.find(cleaned)?.takeIf { hours == 12 }?.let { m ->
        // "tonight at 12:30" is 00:30 tomorrow: the minutes are kept.
        val minutes = (m.groupValues[1].ifEmpty { m.groupValues[2] }).ifEmpty { "00" }
        // Round 2: no day. The handler picks today if the time is still ahead, otherwise tomorrow.
        // Round 3: the label is kept ("set an alarm for 12 tonight called pills").
        return mapOf("hours" to "0", "minutes" to minutes.toInt().toString(), "time" to "00:$minutes") + alarmLabelOf(parsed.params)
    }
    if (dayPart == "morning") {
        // Round 3: a bare "12 in the morning" (or "12:15 in the morning") is 00:mm. With a day or a lead-in, 12 in the morning
        // is not stored as noon: it asks again.
        if (hours == 12) {
            val bareMorning = BARE_MORNING_TWELVE_RE.matchEntire(cleaned.trim()) ?: run {
                // Round 4: stored as a plain "12:mm" question (the hour is 00:mm, spoken "12"): the am/pm question is
                // "Midday or midnight?", never a noon time. The day and the label are kept.
                val minute = parsed.params["minutes"]?.toIntOrNull() ?: 0
                return buildMap {
                    put(BARE_TIME_PARAM, clockText(0, minute))
                    put(BARE_SPOKEN_PARAM, "12")
                    parsed.params["day"]?.let { put("day", it) }
                    putAll(alarmLabelOf(parsed.params))
                }
            }
            val minutes = bareMorning.groupValues[1].ifEmpty { "00" }
            return mapOf("hours" to "0", "minutes" to minutes.toInt().toString(), "time" to "00:$minutes") + alarmLabelOf(parsed.params)
        }
        return alarmClockParams(raw, now)
    }
    val evening = hasEveningCue(cleaned) || dayPart != null
    val bare = (if (hours == 12) twelveBare(raw, evening) else bareHourIn(raw, evening))
        ?: return alarmClockParams(raw, now)
    val day = parsed.params["day"]
    val alarm = when {
        evening -> bareHourParams(
            bare,
            day,
            evening = true,
            sameDay = day == null || day == "today" || day == "tonight",
            now = now,
        )
        wake && bare.spoken == null && bare.hour in 1..11 -> buildMap {
            put("time", plainClock(bare.hour, bare.minute))
            if (day != null) put("day", day)
        }
        else -> buildMap {
            put(BARE_TIME_PARAM, clockText(bare.hour, bare.minute))
            if (day != null) put("day", day)
            bare.spoken?.let { put(BARE_SPOKEN_PARAM, it) }
        }
    }
    val label = parsed.params.filterKeys { it !in ALARM_CLOCK_KEYS }
    val clock = alarm["time"]?.split(":")?.map { it.toInt() } ?: return label + alarm
    return label + alarm + mapOf(
        "time" to plainClock(clock[0], clock[1]),
        "hours" to clock[0].toString(),
        "minutes" to clock[1].toString(),
    )
}

/** "12 in the morning" as a bare phrase: the small hours (round 3). */
private val BARE_MORNING_TWELVE_RE = Regex("""^(?:at\s+)?12(?::(\d{2}))?\s+(?:in\s+the\s+morning|am|a\.m\.)$""", RegexOption.IGNORE_CASE)

/** The label a time phrase carries: every key that is not a clock or a day (see [alarmClockParams]). */
private fun alarmLabelOf(parsedParams: Map<String, String>): Map<String, String> =
    parsedParams.filterKeys { it !in ALARM_CLOCK_KEYS }

/** "arvo" is afternoon and "first thing" is morning, for an alarm time (#2653). The rest of the phrase is kept as it was said. */
private val ARVO_WORD_RE = Regex("""\barvo\b""", RegexOption.IGNORE_CASE)
private val FIRST_THING_RE = Regex("""\bfirst\s+thing\b""", RegexOption.IGNORE_CASE)
/** "half 3" for an alarm is half past three (#2654 round 3): the digit form of "half three". */
private val HALF_DIGIT_HOUR_RE = Regex("""\bhalf\s+(\d{1,2})(?![\d:.])""", RegexOption.IGNORE_CASE)
private val DAY_PART_WORD_RE = Regex("""\b(?:this\s+)?(?:arvo|afternoon|morning|evening|tonight)\b""", RegexOption.IGNORE_CASE)

/**
 * The day part of a time phrase, read for an alarm (#2653, #2654 round 2). A self-correction is one marker run ("no sorry",
 * "actually", "I meant", see [RouterCorrections.MARKER_RE]): when a day part follows the last marker, that day part wins and
 * the earlier day part words are dropped ("wake me at half six this arvo no sorry morning" is "wake me at half six morning").
 */
internal fun normalizeAlarmDayPartWords(text: String): String {
    var t = text
    val marker = RouterCorrections.MARKER_RE.findAll(text).lastOrNull()
    if (marker != null) {
        val after = DAY_PART_WORD_RE.findAll(text.substring(marker.range.last + 1)).lastOrNull()
        if (after != null) {
            t = DAY_PART_WORD_RE.replace(text.substring(0, marker.range.first), " ").trim() + " " + after.value
        }
    }
    return HALF_DIGIT_HOUR_RE.replace(FIRST_THING_RE.replace(ARVO_WORD_RE.replace(t, "afternoon"), "morning")) { "${it.groupValues[1]}:30" }
}

/** A day part word in a time phrase, not a label: "night" followed by another word is a label ("night shift"). */
private val DAY_PART_IN_TIME_RE = Regex("""\b(?:morning|afternoon|evening)\b|\bnight\b(?!\s+(?!at\b)[a-z])""")

/**
 * The hour an afternoon cannot place, as its am reading, or null (#2653, #2824). "9 this arvo" and "11 this afternoon" read as
 * 19:00 to 23:00 after the pm reading, so they are asked, never run, and so is "09:00 this arvo" (#2826). An afternoon places only hours 12 to 6. Alarms and
 * reminder times both use this reader. [raw] has been through [normalizeAlarmDayPartWords].
 */
internal fun unplaceableAfternoonHour(raw: String): BareHour? {
    val cleaned = normalizeSpokenClock(raw.trim().lowercase())
    if (AM_PM.containsMatchIn(cleaned)) return null
    val parsed = QuickIntentRouter.parseClockTime(raw)
    val hours = parsed.params["hours"]?.toInt() ?: return null
    if (DAY_PART_IN_TIME_RE.find(cleaned)?.value != "afternoon" || hours !in 19..23) return null
    return BareHour(hours - 12, parsed.params.getValue("minutes").toInt())
}

/** Hour 12 with no evening cue or day part: a bare 12, asked midday or midnight (#2234). Null when the clock is explicit. */
private fun twelveBare(raw: String, evening: Boolean): BareHour? {
    if (evening) return null
    val clock = QuickIntentRouter.parseClockTime(raw)
    if (clock.dayPartNextToHour != null) return null
    // Hour 12 is stored as hour 0, its am/pm base, with spoken hour 12; "12" marks it for the midday question.
    return BareHour(0, clock.params.getValue("minutes").toInt(), spokenHour = 12, spoken = "12")
}

/**
 * The answer to a pending [BARE_TIME_PARAM] question, as the time and day it gives. Null when the reply is
 * not an answer. With [day] "tonight" the question is "1 in the morning?" and yes/no answer it. With [dayPart]
 * "night" the reply is morning or night: night is that hour at night, which is on the day after. Otherwise the
 * reply is morning/evening, am/pm, or a time that names its own day part ("6 pm", "7 in the evening").
 */
internal fun timeOfDayParams(
    bareTime: String?,
    day: String?,
    reply: String,
    now: LocalDateTime,
    dayPart: String? = null,
    spoken: String? = null,
): Map<String, String>? {
    if (bareTime.isNullOrBlank()) return null
    val (hour, minute) = bareTime.split(":").map { it.toInt() }
    // Round 4/5: a reply with hour 12 and a morning or evening word ("12 this morning", "twelve in the evening") does not
    // answer "Midday or midnight?": it asks again, never noon. A reply with another hour ("6 in the evening") is a full time
    // and goes on to middayParams, as before; a bare "morning" or "evening" has no hour and is not an answer either.
    if (spoken == "12") {
        if (MORNING_OR_EVENING_RE.containsMatchIn(reply) && replyHourIsTwelve(reply)) return null
        return middayParams(reply, minute, day, now)
    }
    explicitTimeOfDay(reply, day, now)?.let { return it }
    val tonight = day.equals("tonight", ignoreCase = true)
    if (dayPart == "night" && !tonight) {
        val pm = pmAnswer(reply, tonight = false) ?: return null
        val answerDay = if (pm && day != null) dayAfterIso(day, now) ?: day else day
        return buildMap {
            put("time", clockText(hour, minute))
            if (answerDay != null) put("day", answerDay)
        }
    }
    val pm = pmAnswer(reply, tonight) ?: return null
    return when {
        tonight && pm -> mapOf("time" to clockText(hour + 12, minute), "day" to "today", DAY_CUE_PARAM to "tonight")
        tonight -> nextOccurrence(hour, minute, now).let { (time, dayWord) ->
            mapOf("time" to clockText(time.hour, time.minute), "day" to dayWord)
        }
        else -> buildMap {
            put("time", clockText(if (pm) hour + 12 else hour, minute))
            if (day != null) put("day", day)
        }
    }
}

/** A reply that names its own time and day part ("6 pm", "7 in the evening", "evening at 7"), read as a time. Null otherwise. */
private fun explicitTimeOfDay(reply: String, day: String?, now: LocalDateTime): Map<String, String>? {
    val text = reply.trim()
    if (!AM_PM.containsMatchIn(text) && !DAY_PART.containsMatchIn(text)) return null
    val schedule = reminderScheduleParams(text, day, hasEveningCue(text), now)
    if (!schedule.containsKey("time")) return null
    return schedule.filterKeys { it == "time" || it == "day" || it == DAY_CUE_PARAM }
}

/** The hour a reply names, read as a clock: true when it is twelve ("12", "12:30", "twelve", "half past 12"). */
private fun replyHourIsTwelve(reply: String): Boolean =
    QuickIntentRouter.parseClockTime(normalizeSpokenClock(reply.trim().lowercase())).params["hours"]?.toIntOrNull() == 12

/** A morning or evening word in a reply to "Midday or midnight?" (#3003 round 4, narrowed in round 5 to hour 12). */
private val MORNING_OR_EVENING_RE = Regex("""\b(?:morning|evening)\b""", RegexOption.IGNORE_CASE)

/** The midday and midnight words for a bare 12 (#2234). */
private val MIDDAY_WORDS = setOf("midday", "noon", "afternoon", "pm")
private val MIDNIGHT_WORDS = setOf("midnight", "night", "tonight", "am")

/**
 * The answer to "Midday or midnight?" (#2234): midday words give 12:mm, midnight words give 00:mm, and the day is kept.
 * A reply with digits or its own day part ("6 pm") is read as a time. Any other reply is not an answer.
 */
private fun middayParams(reply: String, minute: Int, day: String?, now: LocalDateTime): Map<String, String>? {
    val noon = middayAnswer(reply) ?: return explicitTimeOfDay(reply, day, now)
    return buildMap {
        put("time", clockText(if (noon) 12 else 0, minute))
        if (day != null) put("day", day)
    }
}

/** true = midday, false = midnight, null = not a midday or midnight answer. */
private fun middayAnswer(reply: String): Boolean? {
    if (reply.any { it.isDigit() }) return null
    val words = reply.lowercase().split(Regex("[^a-z]+")).filter { it.isNotEmpty() }
    val noon = words.any { it in MIDDAY_WORDS }
    val midnight = words.any { it in MIDNIGHT_WORDS }
    return when {
        noon && !midnight -> true
        midnight && !noon -> false
        else -> null
    }
}

/**
 * true = PM, false = AM, null = not an answer. Fillers such as "please" are ignored. With [tonight] the
 * question is yes/no: yes is AM (the morning hour), no is PM.
 */
private fun pmAnswer(reply: String, tonight: Boolean): Boolean? {
    val words = reply.lowercase().replace(".", "").split(Regex("[^a-z]+"))
        .filter { it.isNotEmpty() && it !in ANSWER_FILLERS }
    if (tonight && words.size == 1 && words[0] in YES_ANSWER) return false
    if (tonight && words.size == 1 && words[0] in NO_ANSWER) return true
    val am = words.any { it in AM_WORDS }
    val pm = words.any { it in PM_WORDS }
    return when {
        am && !pm -> false
        pm && !am -> true
        else -> null
    }
}

/**
 * The am/pm question for a pending [BARE_TIME_PARAM], or null when none is pending. The question is
 * asked in place of "time" once the other required slots are filled. A night question asks "Morning or night?",
 * because its answer decides the day as well as the hour.
 */
internal fun pendingTimeOfDaySlot(params: Map<String, String>): SlotSpec? {
    val bareTime = params[BARE_TIME_PARAM]?.takeIf { it.isNotBlank() } ?: return null
    if (!params["time"].isNullOrBlank()) return null
    val prompt = when {
        params["day"].equals("tonight", ignoreCase = true) -> {
            val spoken = params[BARE_SPOKEN_PARAM]?.takeIf { it.isNotBlank() } ?: run {
                val (hour, minute) = bareTime.split(":").map { it.toInt() }
                if (minute == 0) "$hour" else plainClock(hour, minute)
            }
            "Do you mean $spoken in the morning? Yes or no."
        }
        params[BARE_SPOKEN_PARAM] == "12" -> "Midday or midnight?"
        params[DAY_PART_PARAM] == "night" -> "Morning or night?"
        else -> "Morning or evening?"
    }
    return SlotSpec(name = TIME_OF_DAY_SLOT, promptTemplate = prompt)
}
