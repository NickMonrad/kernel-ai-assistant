package com.kernel.ai.core.skills.slot

import org.json.JSONArray
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** The slot name a which-one reminder question asks (#2789). */
const val WHICH_REMINDER_SLOT = "which_reminder"

/** Pending-request param carrying the candidate reminders as a JSON array of `{"id":..,"time":..}`. */
const val WHICH_REMINDER_CANDIDATES = "which_reminder_candidates"

/** Pending-request param carrying the list id the candidates live in. */
const val WHICH_REMINDER_LIST_ID = "which_reminder_list_id"

/** Completed-params key carrying the chosen reminder ids as a JSON array, e.g. `[13,14]`. */
const val WHICH_REMINDER_SELECTION = "which_reminder_selection"

/**
 * How many non-answers the which-one question takes before it gives up (#2789). One re-ask, then a polite give-up:
 * nothing is ever deleted on a guess.
 */
const val WHICH_REMINDER_MAX_RETRIES = 1

/** The polite give-up when the which-one question is re-asked and still not answered. */
const val WHICH_REMINDER_GIVEUP_REPLY = "OK, I'll leave them."

/** One reminder the which-one question can pick between. [notificationTime] is the epoch millis it is set for. */
data class WhichReminderCandidate(val id: Long, val notificationTime: Long?)

/** The outcome of reading a which-one reply against the candidates (#2789). */
sealed interface WhichReminderResolution {
    /** The reply named [ids]; remove exactly these reminders. */
    data class Selected(val ids: List<Long>) : WhichReminderResolution

    /** The reply was an answer but named more than one candidate, or none; re-ask the question. */
    data object Reask : WhichReminderResolution

    /** The reply was not an answer at all (a change of topic); drop the slot and run it as a normal turn. */
    data object NotAnAnswer : WhichReminderResolution

    /** The reply declined every candidate ("neither", "none", "keep them"); cancel with a short line, delete nothing. */
    data object Decline : WhichReminderResolution
}

/**
 * Reads a which-one reminder reply (#2789) and picks the candidate(s) it names. The reply can name a time ("the one
 * at 7", "at 7pm"), a day ("the Friday one"), a part of the day ("the morning one"), an ordinal ("the second one",
 * "the 2nd one") or all of them ("both", "delete both"). A bare hour with no am/pm picks the only reminder at that
 * hour and re-asks when the am and the pm one both match. A part of the day picks only when exactly one candidate is
 * in that part. When every candidate is on one date, an ordinal with a suffix reads as a list position (#2816).
 * Anything else — including a time or day that matches nothing, or several — is [WhichReminderResolution.Reask].
 * Nothing is ever selected on a guess.
 */
object WhichReminderResolver {

    /** The candidates a pending which-one request carries, or an empty list when the param is missing or malformed. */
    fun parseCandidates(json: String?): List<WhichReminderCandidate> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(json)
            (0 until array.length()).mapNotNull { i ->
                val obj = array.optJSONObject(i) ?: return@mapNotNull null
                val id = obj.optLong("id", -1L)
                if (id < 0L) return@mapNotNull null
                val time = if (obj.has("time") && !obj.isNull("time")) obj.optLong("time") else null
                WhichReminderCandidate(id, time)
            }
        }.getOrDefault(emptyList())
    }

    /** The chosen ids as the JSON array the removal handler reads back. */
    fun selectionJson(ids: List<Long>): String = ids.joinToString(",", "[", "]")

    fun resolve(answer: String, candidates: List<WhichReminderCandidate>): WhichReminderResolution {
        if (candidates.isEmpty()) return WhichReminderResolution.Reask
        // A reply that negates a candidate is never an answer: re-ask rather than risk deleting the wrong one.
        if (NEGATION.containsMatchIn(answer)) return WhichReminderResolution.Reask
        // A reply that declines every candidate cancels the question; nothing is deleted.
        if (DECLINE_ANSWER.matches(stripFillers(answer))) return WhichReminderResolution.Decline
        // Only short, answer-shaped replies are read as answers; anything else is a change of topic.
        if (!isAnswerShaped(answer)) return WhichReminderResolution.NotAnAnswer
        return when (val criterion = parseCriterion(answer)) {
            // "both" removes every candidate only when there are exactly two; with more, only "all" is accepted.
            Criterion.Both ->
                if (candidates.size == 2) {
                    WhichReminderResolution.Selected(candidates.map { it.id })
                } else {
                    WhichReminderResolution.Reask
                }
            Criterion.All -> WhichReminderResolution.Selected(candidates.map { it.id })
            is Criterion.Ordinal -> {
                val index = criterion.index ?: (candidates.size - 1)
                if (index in candidates.indices) {
                    WhichReminderResolution.Selected(listOf(candidates[index].id))
                } else {
                    WhichReminderResolution.Reask
                }
            }
            is Criterion.Time -> {
                val hours = targetHours(criterion.hour, criterion.meridiem)
                val matches = candidates.filter { candidate ->
                    val dateTime = candidate.dateTime() ?: return@filter false
                    hours.contains(dateTime.hour) && dateTime.minute == criterion.minute
                }
                if (matches.size == 1) {
                    WhichReminderResolution.Selected(listOf(matches.single().id))
                } else {
                    WhichReminderResolution.Reask
                }
            }
            is Criterion.Day -> {
                val matches = candidates.filter { it.dateTime()?.dayOfWeek == criterion.day }
                if (matches.size == 1) {
                    WhichReminderResolution.Selected(listOf(matches.single().id))
                } else {
                    WhichReminderResolution.Reask
                }
            }
            // "the morning one" filters by the part of the day the time falls in; it picks only when exactly one
            // candidate is in that part, and re-asks otherwise (#2816).
            is Criterion.PartOfDay -> {
                val matches = candidates.filter { candidate ->
                    val dateTime = candidate.dateTime() ?: return@filter false
                    criterion.parts.any { it.matchesHour(dateTime.hour) }
                }
                if (matches.size == 1) {
                    WhichReminderResolution.Selected(listOf(matches.single().id))
                } else {
                    WhichReminderResolution.Reask
                }
            }
            // "the friday one at 9" must match the day and the time together.
            is Criterion.DayTime -> {
                val hours = targetHours(criterion.time.hour, criterion.time.meridiem)
                val matches = candidates.filter { candidate ->
                    val dateTime = candidate.dateTime() ?: return@filter false
                    dateTime.dayOfWeek == criterion.day &&
                        hours.contains(dateTime.hour) && dateTime.minute == criterion.time.minute
                }
                if (matches.size == 1) {
                    WhichReminderResolution.Selected(listOf(matches.single().id))
                } else {
                    WhichReminderResolution.Reask
                }
            }
            // "the 8th" is a date, never a position. No date match re-asks rather than deleting the candidate in that
            // position. A date match that disagrees with the position reading ("the 1st" when the reminder on the 1st
            // is the second one listed) re-asks too (#2809 review round 2).
            is Criterion.DayOfMonth -> {
                // When every candidate is on one date the date carries no information, so "the 2nd" reads as list
                // position 2 (#2816). When the dates differ the date still comes first (#2809).
                val dates = candidates.map { it.dateTime()?.toLocalDate() }
                if (dates.all { it != null } && dates.toSet().size == 1) {
                    val position = candidates.getOrNull(criterion.day - 1)
                    if (position != null) {
                        WhichReminderResolution.Selected(listOf(position.id))
                    } else {
                        WhichReminderResolution.Reask
                    }
                } else {
                    val byDay = candidates.filter { it.dateTime()?.dayOfMonth == criterion.day }
                    val position = candidates.getOrNull(criterion.day - 1)
                    if (byDay.size == 1 && (position == null || position.id == byDay.single().id)) {
                        WhichReminderResolution.Selected(listOf(byDay.single().id))
                    } else {
                        WhichReminderResolution.Reask
                    }
                }
            }
            Criterion.None -> WhichReminderResolution.Reask
        }
    }

    private fun WhichReminderCandidate.dateTime(): LocalDateTime? = notificationTime?.let {
        Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDateTime()
    }

    /**
     * The 24-hour hours a time reply can mean. An explicit am/pm is exact; a bare hour matches the am and the pm hour
     * the way cancel_alarm does (#2217), so "at 7" covers 07:00 and 19:00 and "at 12" covers noon and midnight.
     */
    private fun targetHours(hour: Int, meridiem: String?): Set<Int> = when {
        meridiem == "pm" && hour < 12 -> setOf(hour + 12)
        meridiem == "am" && hour == 12 -> setOf(0)
        meridiem == null && hour < 13 -> setOf(hour, if (hour == 12) 0 else hour + 12)
        else -> setOf(hour)
    }
}

/** What a which-one reply names: all of them, an ordinal, a time, a day, or nothing readable. */
private sealed interface Criterion {
    /** "both" / "both of them": removes every candidate only when there are exactly two. */
    data object Both : Criterion
    /** "all" / "all of them" / "every one": removes every candidate. */
    data object All : Criterion
    /** [index] is 0-based; null is "last". */
    data class Ordinal(val index: Int?) : Criterion
    /** "the 8th": matches the day of the month first, then the position. */
    data class DayOfMonth(val day: Int) : Criterion
    data class Time(val hour: Int, val minute: Int, val meridiem: String?) : Criterion
    data class Day(val day: DayOfWeek) : Criterion
    /** "the friday one at 9": the day and the time must match together. */
    data class DayTime(val day: DayOfWeek, val time: Time) : Criterion
    /** "the morning one": the part of the day the reminder's time falls in (#2816). */
    data class PartOfDay(val parts: Set<DayPart>) : Criterion
    data object None : Criterion
}

/** The part of a day a part-of-day answer names (#2816). */
private enum class DayPart { MORNING, AFTERNOON, EVENING, NIGHT }

/** Filler words that may wrap a which-one answer; stripped from both ends before reading the criterion. */
private val ANSWER_FILLERS = setOf("the", "one", "at", "on", "that", "please", "um")

/** A reply that declines every candidate: cancel the question with a short line, delete nothing. */
private val DECLINE_ANSWER = Regex("""^(?:neither|none|keep\s+them|keep\s+both(?:\s+of\s+them)?)$""", RegexOption.IGNORE_CASE)

/** A reply that negates a candidate is never an answer (#2789 review). */
private val NEGATION = Regex("""\bnot\b|\b\w+n't\b""", RegexOption.IGNORE_CASE)

/**
 * Shape-only all-words: the reply must be one of these (fillers stripped) to count as an answer. "either"/"each" pass
 * the shape but are neither [BOTH_ANSWER] nor [ALL_ANSWER], so they re-ask instead of deleting every candidate.
 */
private val SHAPE_ALL_WORD = Regex(
    """^(?:both|all|either|each|every\s+one|all\s+of\s+them|both\s+of\s+them|either\s+of\s+them|either\s+one|each\s+one|(?:delete|remove)\s+both(?:\s+of\s+them)?)$""",
    RegexOption.IGNORE_CASE,
)
private val SHAPE_ORDINAL_WORD = Regex(
    """^(?:first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|last)$""",
    RegexOption.IGNORE_CASE,
)
private val SHAPE_ORDINAL_DIGIT = Regex("""^\d{1,2}(?:st|nd|rd|th)$""", RegexOption.IGNORE_CASE)
private val SHAPE_ORDINAL_NUMBER = Regex("""^(?:number|num|#)\s*\d{1,2}$""", RegexOption.IGNORE_CASE)
private val SHAPE_TIME = Regex(
    """^\d{1,2}(?::\d{2})?\s*(?:am|pm|a\.m\.?|p\.m\.?)?(?:\s*o'?clock)?$""",
    RegexOption.IGNORE_CASE,
)
private val SHAPE_DAY = Regex(
    """^(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun)$""",
    RegexOption.IGNORE_CASE,
)
private val SHAPE_PART_OF_DAY = Regex(
    """^(?:morning|afternoon|evening|night|tonight|this\s+morning|in\s+the\s+morning)$""",
    RegexOption.IGNORE_CASE,
)
private val NUMBER_WORDS = mapOf(
    "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6,
    "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12,
)
private val SHAPE_TIME_WORD = Regex(
    """^(""" + NUMBER_WORDS.keys.joinToString("|") + """)(?:\s*(am|pm|a\.m\.?|p\.m\.?))?$""",
    RegexOption.IGNORE_CASE,
)
private val SHAPE_DAY_TIME = Regex(
    """^(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun)""" +
        """\s+(?:one\s+)?(?:at\s+)?\d{1,2}(?::\d{2})?\s*(?:am|pm|a\.m\.?|p\.m\.?)?(?:\s*o'?clock)?$""",
    RegexOption.IGNORE_CASE,
)

/** "both" / "both of them" / "delete both" / "remove both": removes every candidate only when there are exactly two (#2816). */
private val BOTH_ANSWER = Regex("""^(?:(?:delete|remove)\s+)?both(?:\s+of\s+them)?$""", RegexOption.IGNORE_CASE)
/** "all" / "all of them" / "every one": removes every candidate. */
private val ALL_ANSWER = Regex("""^(?:all|all\s+of\s+them|every\s+one)$""", RegexOption.IGNORE_CASE)

private val ORDINAL_WORD = Regex(
    """\b(first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|last)\b""",
    RegexOption.IGNORE_CASE,
)
private val ORDINAL_DIGIT = Regex("""\b(\d{1,2})(?:st|nd|rd|th)\b""", RegexOption.IGNORE_CASE)
private val ORDINAL_NUMBER = Regex("""\b(?:number|num|#)\s*(\d{1,2})\b""", RegexOption.IGNORE_CASE)

private val ORDINAL_INDEX = mapOf(
    "first" to 0, "second" to 1, "third" to 2, "fourth" to 3, "fifth" to 4,
    "sixth" to 5, "seventh" to 6, "eighth" to 7, "ninth" to 8, "tenth" to 9,
)

private val TIME_ANSWER = Regex("""\b(\d{1,2})(?::(\d{2}))?\s*(am|pm|a\.m\.?|p\.m\.?)?""", RegexOption.IGNORE_CASE)

private val DAY_ANSWER = Regex(
    """\b(monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun)\b""",
    RegexOption.IGNORE_CASE,
)

private val DAY_INDEX = mapOf(
    "monday" to DayOfWeek.MONDAY, "mon" to DayOfWeek.MONDAY,
    "tuesday" to DayOfWeek.TUESDAY, "tue" to DayOfWeek.TUESDAY, "tues" to DayOfWeek.TUESDAY,
    "wednesday" to DayOfWeek.WEDNESDAY, "wed" to DayOfWeek.WEDNESDAY,
    "thursday" to DayOfWeek.THURSDAY, "thur" to DayOfWeek.THURSDAY, "thurs" to DayOfWeek.THURSDAY,
    "friday" to DayOfWeek.FRIDAY, "fri" to DayOfWeek.FRIDAY,
    "saturday" to DayOfWeek.SATURDAY, "sat" to DayOfWeek.SATURDAY,
    "sunday" to DayOfWeek.SUNDAY, "sun" to DayOfWeek.SUNDAY,
)

/**
 * Maps a part-of-day answer phrase to the parts of the day it names (#2816). "tonight" is evening or night, and
 * "this morning" / "in the morning" are the morning.
 */
private val DAY_PART_INDEX: Map<String, Set<DayPart>> = mapOf(
    "morning" to setOf(DayPart.MORNING),
    "this morning" to setOf(DayPart.MORNING),
    "in the morning" to setOf(DayPart.MORNING),
    "afternoon" to setOf(DayPart.AFTERNOON),
    "evening" to setOf(DayPart.EVENING),
    "night" to setOf(DayPart.NIGHT),
    "tonight" to setOf(DayPart.EVENING, DayPart.NIGHT),
)

/**
 * True when [hour] falls in this part of the day (#2816): morning before 12:00, afternoon 12:00 to 16:59, evening 17:00
 * to 23:59, and night from 17:00 through to 04:59 the next morning. Night overlaps evening, so an 11pm reminder and a
 * 1am reminder are both night and "the night one" re-asks; a 7pm reminder is still night, as the spec requires.
 */
private fun DayPart.matchesHour(hour: Int): Boolean = when (this) {
    DayPart.MORNING -> hour < 12
    DayPart.AFTERNOON -> hour in 12..16
    DayPart.EVENING -> hour in 17..23
    DayPart.NIGHT -> hour >= 17 || hour < 5
}

/** Strips the filler words wrapping a which-one answer so the criterion regexes see only the answer. */
private fun stripFillers(text: String): String {
    var words = text.trim().lowercase().trimEnd('.', '!', '?', ',').trim()
        .split(Regex("\\s+")).filter { it.isNotEmpty() }
    while (words.isNotEmpty() && words.first() in ANSWER_FILLERS) words = words.drop(1)
    // "every one" is an all-word, not a filler-wrapped answer: keep its "one" (#2809 review round 2).
    if (words != listOf("every", "one")) {
        while (words.isNotEmpty() && words.last() in ANSWER_FILLERS) words = words.dropLast(1)
    }
    return words.joinToString(" ")
}

/** True when the reply is short and answer-shaped: filler words plus exactly one criterion, whole reply. */
private fun isAnswerShaped(answer: String): Boolean {
    val normalized = stripFillers(answer)
    if (normalized.isBlank()) return false
    return SHAPE_ALL_WORD.matches(normalized) ||
        SHAPE_ORDINAL_WORD.matches(normalized) ||
        SHAPE_ORDINAL_DIGIT.matches(normalized) ||
        SHAPE_ORDINAL_NUMBER.matches(normalized) ||
        SHAPE_TIME.matches(normalized) ||
        SHAPE_DAY.matches(normalized) ||
        SHAPE_PART_OF_DAY.matches(normalized) ||
        SHAPE_TIME_WORD.matches(normalized) ||
        SHAPE_DAY_TIME.matches(normalized)
}

private fun parseCriterion(answer: String): Criterion {
    val normalized = stripFillers(answer)
    if (normalized.isBlank()) return Criterion.None
    if (BOTH_ANSWER.matches(normalized)) return Criterion.Both
    if (ALL_ANSWER.matches(normalized)) return Criterion.All
    DAY_PART_INDEX[normalized]?.let { return Criterion.PartOfDay(it) }

    ORDINAL_WORD.find(normalized)?.let { match ->
        val word = match.groupValues[1].lowercase()
        return if (word == "last") Criterion.Ordinal(null) else Criterion.Ordinal(ORDINAL_INDEX[word])
    }
    ORDINAL_DIGIT.find(normalized)?.let { return Criterion.DayOfMonth(it.groupValues[1].toInt()) }
    ORDINAL_NUMBER.find(normalized)?.let { return Criterion.Ordinal(it.groupValues[1].toInt() - 1) }

    // A day and a time together ("the friday one at 9") must match both.
    DAY_ANSWER.find(normalized)?.let { dayMatch ->
        val day = DAY_INDEX[dayMatch.groupValues[1].lowercase()]
        if (day != null) {
            TIME_ANSWER.find(normalized)?.let { return Criterion.DayTime(day, timeFrom(it)) }
        }
    }
    TIME_ANSWER.find(normalized)?.let { return timeFrom(it) }
    SHAPE_TIME_WORD.find(normalized)?.let { match ->
        NUMBER_WORDS[match.groupValues[1].lowercase()]?.let { hour ->
            val meridiem = match.groupValues[2].lowercase().replace(".", "").ifEmpty { null }
                ?.let { if (it == "am" || it == "pm") it else null }
            return Criterion.Time(hour, 0, meridiem)
        }
    }

    DAY_ANSWER.find(normalized)?.let { match ->
        DAY_INDEX[match.groupValues[1].lowercase()]?.let { return Criterion.Day(it) }
    }

    return Criterion.None
}

private fun timeFrom(match: MatchResult): Criterion.Time {
    val hour = match.groupValues[1].toInt()
    val minute = match.groupValues[2].ifEmpty { "0" }.toInt()
    val meridiem = match.groupValues[3].lowercase().replace(".", "").ifEmpty { null }
        ?.let { if (it == "am" || it == "pm") it else null }
    return Criterion.Time(hour, minute, meridiem)
}