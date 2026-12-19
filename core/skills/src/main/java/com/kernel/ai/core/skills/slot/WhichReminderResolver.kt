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

    /** The reply was not an answer, or named more than one candidate; re-ask the question. */
    data object Reask : WhichReminderResolution
}

/**
 * Reads a which-one reminder reply (#2789) and picks the candidate(s) it names. The reply can name a time ("the one
 * at 7", "at 7pm"), a day ("the Friday one"), an ordinal ("the second one") or all of them ("both"). A bare hour with
 * no am/pm picks the only reminder at that hour and re-asks when the am and the pm one both match. Anything else —
 * including a time or day that matches nothing, or several — is [WhichReminderResolution.Reask]. Nothing is ever
 * selected on a guess.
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
        return when (val criterion = parseCriterion(answer)) {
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
    data object All : Criterion
    /** [index] is 0-based; null is "last". */
    data class Ordinal(val index: Int?) : Criterion
    data class Time(val hour: Int, val minute: Int, val meridiem: String?) : Criterion
    data class Day(val day: DayOfWeek) : Criterion
    data object None : Criterion
}

private val ANSWER_FILLER_PREFIX = Regex("""^(?:the|a|an|my|that|this|it|one)\s+""", RegexOption.IGNORE_CASE)
private val ANSWER_FILLER_SUFFIX = Regex("""\s+(?:one|reminder|item)\s*$""", RegexOption.IGNORE_CASE)

private val ALL_ANSWER = Regex(
    """^(?:both|all|either|each|every\s+one|all\s+of\s+them|both\s+of\s+them|either\s+of\s+them)(?:\s+of\s+them)?$""",
    RegexOption.IGNORE_CASE,
)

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

/** Strips the spoken framing around a which-one reply so the criterion regexes see only the answer. */
private fun normalizeAnswer(text: String): String {
    var normalized = text.trim().lowercase().trimEnd('.', '!', '?', ',').trim()
    // "the one at 7" frames the time with two fillers; each pass strips one leading word.
    normalized = ANSWER_FILLER_PREFIX.replace(normalized, "").trim()
    normalized = ANSWER_FILLER_PREFIX.replace(normalized, "").trim()
    normalized = ANSWER_FILLER_SUFFIX.replace(normalized, "").trim()
    return normalized
}

private fun parseCriterion(answer: String): Criterion {
    val normalized = normalizeAnswer(answer)
    if (normalized.isBlank()) return Criterion.None
    if (ALL_ANSWER.matches(normalized)) return Criterion.All

    ORDINAL_WORD.find(normalized)?.let { match ->
        val word = match.groupValues[1].lowercase()
        return if (word == "last") Criterion.Ordinal(null) else Criterion.Ordinal(ORDINAL_INDEX[word])
    }
    ORDINAL_DIGIT.find(normalized)?.let { return Criterion.Ordinal(it.groupValues[1].toInt() - 1) }
    ORDINAL_NUMBER.find(normalized)?.let { return Criterion.Ordinal(it.groupValues[1].toInt() - 1) }

    TIME_ANSWER.find(normalized)?.let { match ->
        val hour = match.groupValues[1].toInt()
        val minute = match.groupValues[2].ifEmpty { "0" }.toInt()
        val meridiem = match.groupValues[3].lowercase().replace(".", "").ifEmpty { null }
            ?.let { if (it == "am" || it == "pm") it else null }
        return Criterion.Time(hour, minute, meridiem)
    }

    DAY_ANSWER.find(normalized)?.let { match ->
        DAY_INDEX[match.groupValues[1].lowercase()]?.let { return Criterion.Day(it) }
    }

    return Criterion.None
}