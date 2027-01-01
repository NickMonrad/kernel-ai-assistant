package com.kernel.ai.core.skills.intent

import com.kernel.ai.core.skills.joinSplitMeridiem
import com.kernel.ai.core.skills.natives.resolveCalendarDate
import java.time.Clock
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Deterministic slot extractor for the `create_calendar_event` intent.
 *
 * This is the canonical implementation of calendar slot extraction.
 * [QuickIntentRouter.extractCalendarHints] delegates here, and the
 * [IntentRecoveryOrchestrator] uses this via the [IntentSlotExtractor]
 * interface for recovery from FallThrough.
 *
 * Title extraction (#1100): when both a verb-title (e.g. "set up a meeting")
 * and a for-title (e.g. "for marketing") match, the verb-title wins because
 * "for X" may be metadata (attendee/context/category), not the event title.
 * When only one matches, it is used; generic verb titles (meeting, appointment)
 * are filtered out unless they conflict with a for-title.
 */
@Singleton
class CalendarSlotExtractor @Inject constructor() : IntentSlotExtractor {

    override fun supports(intentName: String): Boolean =
        intentName == "create_calendar_event" || intentName == "create_event"

    // Phrases that are always capability questions, never calendar requests.
    // Expanded per #1103 false-positive sweep: weather queries, search requests,
    // and general knowledge questions commonly trigger false extractions.
    private val PURE_QUESTION_PHRASES = listOf(
        "do you know how to",
        "how do i",
        "how to",
        "what is",
        "what's",
        "whats",
        "what will",
        "what would",
        "what does",
        "will it",
        "is it going",
        "tell me the",
        "tell me about",
        "explain",
    )

    // Phrases at the start of input that indicate a non-calendar intent
    // even though they aren't explicitly question phrases.
    private val NON_CALENDAR_STARTS_WITH = listOf(
        "weather",
        "search",
        "find",
        "look up",
        "navigate",
        "call ",
        "phone ",
        "text ",
        "email ",
        "message ",
    )

    // Phrases that can be either capability questions or polite requests.
    // Only blocked when there's no actionable evidence.
    private val AMBIGUOUS_CAPABILITY_PHRASES = listOf(
        "can you",
        "are you able to",
    )

    override fun extract(input: String, contract: IntentContract): ExtractionResult =
        extract(input, contract, Clock.systemDefaultZone())

    /** [extract] on the given clock, whose year bounds the trailing year after a day and month (#2478). */
    fun extract(input: String, contract: IntentContract, clock: Clock): ExtractionResult =
        extractPlain(withClockColon(joinSplitMeridiem(input)), clock)

    private fun extractPlain(input: String, clock: Clock): ExtractionResult {
        val lower = input.lowercase().trim()
        val params = mutableMapOf<String, String>()

        // ── Title ─────────────────────────────────────────────────────────────
        val titleFromFor = REGEX_TITLE_FOR.find(input)
        val titleFromVerb = REGEX_TITLE_VERB.find(input)
        val hasCalendarEvidence = titleFromFor != null || titleFromVerb != null

        val rawTitle = run {
            val fromFor = titleFromFor?.groupValues?.get(1)?.trim()
                ?.takeIf { it.isNotBlank() && it.length >= 2 && !DATE_WORDS.contains(it.lowercase()) }
            val fromVerb = titleFromVerb?.groupValues?.get(1)?.trim()
                ?.takeIf { it.isNotBlank() && it.length >= 2 }

            if (titleFromVerb != null && fromFor != null) {
                // Both match (#1100). Verb-title wins — the user explicitly named an
                // action (e.g. "set up a meeting"), so "for X" is metadata (context/
                // attendee/category), not the event title.
                // Exceptions: titles in BLOCKED_ALWAYS_TITLES (calendar event, session,
                // booking, etc.) are so generic they add no value even in context.
                val blockedAlways = BLOCKED_ALWAYS_TITLES.contains(fromVerb?.lowercase() ?: "")
                if (!blockedAlways) fromVerb else fromFor
            } else {
                fromVerb?.takeIf { !GENERIC_CALENDAR_TITLES.contains(it.lowercase()) } ?: fromFor
            }
        }
        val normalizedTitle = rawTitle?.let { candidate ->
            val trimmed = candidate.trim()
            val strippedTrailingUp = trimmed.replace(REGEX_TRAILING_UP, "").trim()
            when {
                strippedTrailingUp != trimmed && GENERIC_CALENDAR_TITLES.contains(strippedTrailingUp.lowercase()) -> null
                else -> trimmed
            }
        }
        if (normalizedTitle != null) {
            params["title"] = normalizedTitle.split(" ")
                .joinToString(" ") { w -> w.replaceFirstChar { c -> c.uppercase() } }
        }

        // ── Date: relative terms and day names ────────────────────────────────
        val nowYear = LocalDate.now(clock).year
        REGEX_DATE_RELATIVE.find(lower)?.value?.trim()?.let { params["date"] = it }

        // A day and month may replace a relative "tonight" / "this evening" date only when the bare hour after it carries
        // that day part ("June 5 3 tonight", #2536). A day and month anywhere else ("tonight at 7 may be", "tonight at 8"
        // with "June 5" in the title) leaves the date as it was.
        fun monthDayReplacesDate(trailingToken: String): Boolean {
            val current = params["date"] ?: return true
            if (current.replace(REGEX_SPACES, " ") !in setOf("tonight", "this evening")) return false
            val hour = trailingBareHourToken(trailingToken, readTrailingNumber(trailingToken, nowYear)) ?: return false
            return dayPartNearTime(lower, hour) in setOf("tonight", "evening")
        }

        // A number after a day and month is a year or a bare hour (#2478), read by trailingYear and trailingHour.
        // The bare hour only applies when no "at/for <time>" phrase is also present.
        var trailingTime: String? = null
        var trailingHour: String? = null
        REGEX_DATE_ORDINAL.find(input)?.let { match ->
            if (monthDayReplacesDate(match.groupValues[3])) {
                val day = SpokenDayOrdinals.dayDigits(match.groupValues[1])
                val month = match.groupValues[2].lowercase()
                    .replaceFirstChar { c -> c.uppercase() }
                val trailing = readTrailingNumber(match.groupValues[3], nowYear)
                params["date"] = listOfNotNull(day, month, trailing.year).joinToString(" ")
                trailingTime = trailing.time ?: meridiemAfter(input, match.range.last + 1)
                trailingHour = trailingBareHourToken(match.groupValues[3], trailing)
            }
        }
        REGEX_DATE_MONTH_FIRST.find(input)?.let { match ->
            if (monthDayReplacesDate(match.groupValues[3])) {
                val month = match.groupValues[1].lowercase()
                    .replaceFirstChar { c -> c.uppercase() }
                val day = SpokenDayOrdinals.dayDigits(match.groupValues[2])
                val trailing = readTrailingNumber(match.groupValues[3], nowYear)
                params["date"] = listOfNotNull(day, month, trailing.year).joinToString(" ")
                trailingTime = trailing.time ?: meridiemAfter(input, match.range.last + 1)
                trailingHour = trailingBareHourToken(match.groupValues[3], trailing)
            }
        }

        // ── Time ──
        // An "at <time>" wins over a bare "for <number>" before it: "book a table for 4 tonight at 7" is 19:00, and
        // "schedule a meeting for 30 minutes at 3" is 15:00. An explicit "for 7pm" or "for noon" keeps priority (#2521 review).
        run {
            val first = REGEX_TIME.find(lower)
            val atTime = REGEX_TIME_AT.find(lower)
            val chosen = if (first != null && atTime != null && BARE_CLOCK.matches(first.groupValues[1].trim())) atTime else first
            chosen?.groupValues?.get(1)?.trim()
        }
            ?.takeIf { it.isNotBlank() }
            ?.let { t ->
                // A day part next to the hour decides a bare hour (#2479, #2510). A day part in the title does not.
                val lowerTime = t.lowercase()
                when {
                    lowerTime == "noon" -> params["time"] = "12:00pm"
                    lowerTime == "midnight" -> params["time"] = "12:00am"
                    else -> when (val bare = calendarBareHour(t, dayPartNearTime(lower, t))) {
                        is CalendarHour.Time -> params["time"] = bare.hhmm
                        CalendarHour.Ask -> {
                            params[AMBIGUOUS_TIME_KEY] = "true"
                            params[CALENDAR_HOUR_KEY] = t
                        }
                        null -> params["time"] = if (t.matches(REGEX_BARE_HOUR)) "${t.padStart(2, '0')}:00" else t
                    }
                }
            }
        // A trailing bare hour ("June 5 3") reads like "at 3" with the same day-part cue (#2514), so both give 15:00.
        // A number that is not a bare hour ("1530", "23") keeps its clock reading.
        if (!params.containsKey("time")) {
            val hour = trailingHour
            val bare = hour?.let { calendarBareHour(it, dayPartNearTime(lower, it)) }
            if (hour != null && bare is CalendarHour.Time) {
                params["time"] = bare.hhmm
            } else if (hour != null && bare == CalendarHour.Ask) {
                params[AMBIGUOUS_TIME_KEY] = "true"
                params[CALENDAR_HOUR_KEY] = hour
            } else {
                trailingTime?.let { params["time"] = it }
            }
        }
        // A bare hour asked for next to "tonight" or "tomorrow night" keeps a resolved day, so the router asks the
        // am/pm question next and does not ask for the day again (#2510).
        if (params.containsKey(AMBIGUOUS_TIME_KEY)) {
            params["date"]?.let { day -> relativeDayIso(day, LocalDate.now(clock))?.let { params["date"] = it } }
        }

        // P1 guard: suppress extraction for capability questions.
        // Pure question phrases (what's, how to, explain, etc.) are NEVER calendar intents.
        val isPureQuestion = PURE_QUESTION_PHRASES.any { phrase -> lower.startsWith(phrase) }
        if (isPureQuestion) return ExtractionResult.NotActionable

        // #1103 guard: non-calendar starting phrases (weather, search, find, etc.)
        // without calendar verb evidence are not calendar events.
        val isNonCalendar = NON_CALENDAR_STARTS_WITH.any { phrase -> lower.startsWith(phrase) }
        if (isNonCalendar && !hasCalendarEvidence) {
            return ExtractionResult.NotActionable
        }

        // Ambiguous phrases (can you, are you able to) may be polite requests.
        // Require calendar evidence (title match or calendar verb match) — a bare
        // date/time without a title/verb is not sufficient (e.g. "can you tell me
        // the weather tomorrow?" has date but no calendar event evidence).
        val isAmbiguousQuery = AMBIGUOUS_CAPABILITY_PHRASES.any { phrase -> lower.startsWith(phrase) }
        if (isAmbiguousQuery && !hasCalendarEvidence) {
            return ExtractionResult.NotActionable
        }

        return ExtractionResult.Extracted(params)
    }

    companion object {
        private val REGEX_TITLE_FOR = Regex(
            """(?:^|\s)for\s+(?:a\s+|an\s+)?([a-zA-Z][a-zA-Z\s]{1,40}?)(?=\s+(?:at|from|on|to|in|into|next|this|tomorrow|today|monday|tuesday|wednesday|thursday|friday|saturday|sunday|\d)|$)""",
            RegexOption.IGNORE_CASE,
        )
        private val REGEX_TITLE_VERB = Regex(
            """(?:add|create|schedule|put|book|set(?:\s+up)?)\s+(?:a\s+|an\s+)?([a-zA-Z][a-zA-Z\s]{1,40}?)(?=\s+(?:for|at|from|on|to|in|into|next|this|tomorrow|today|monday|tuesday|wednesday|thursday|friday|saturday|sunday|\d)|$)""",
            RegexOption.IGNORE_CASE,
        )
        private val REGEX_TRAILING_UP = Regex("""\s+up$""", RegexOption.IGNORE_CASE)
        private val REGEX_DATE_RELATIVE = Regex(
            """\b(today|tonight|this\s+evening|tomorrow|next\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)|this\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""",
            RegexOption.IGNORE_CASE,
        )
        // The optional last group (group 3 in both) is a year or a bare hour after the day and month (#2478): "2027",
        // "'27", "27" (24 and up), or "3" / "10". A number followed by am/pm, an ordinal suffix, a colon or a dot is not
        // taken, so "June 5 3pm" and "5 June 3:30" keep their current reading.
        private const val DATE_TRAILING_NUMBER =
            """(?:,?\s+(['’]\d{2}|\d{4}|\d{1,2})(?![\d:.]|\s*(?:am|pm|a\.m|p\.m|st|nd|rd|th|hours?|hrs?|mins?|minutes?|people|days?|weeks?)\b))?"""
        private val REGEX_DATE_ORDINAL = Regex(
            """\b(?:the\s+)?(\d{1,2}|${SpokenDayOrdinals.PATTERN})(?:st|nd|rd|th)?\s+(?:of\s+)?(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:tember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\b""" +
                DATE_TRAILING_NUMBER,
            RegexOption.IGNORE_CASE,
        )
        private val REGEX_DATE_MONTH_FIRST = Regex(
            """\b(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:tember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\s+(\d{1,2}|${SpokenDayOrdinals.PATTERN})(?:st|nd|rd|th)?\b""" +
                DATE_TRAILING_NUMBER,
            RegexOption.IGNORE_CASE,
        )
        // Supports `at/for/@ <time>` (e.g. "for 3pm", "at 10:30am").
        // The bare-digit alternative guards against ordinals ("for 9th" → time=09:00)
        // by rejecting numbers followed by st/nd/rd/th or additional digits.
        private const val TIME_CLOCK_GROUP =
            """(noon|midnight|\d{1,2}(?:[:.]\d{2})?\s*(?:am|pm|a\.m\.?|p\.m\.?)|\d{1,2}(?:[:.]\d{2})?(?!\s*(?:(?:st|nd|rd|th)\b|\d))(?!(?:[.,]\d+)?\s*(?:hours?|hrs?|h|mins?|minutes?|days?|nights?|weeks?|people|guests?|persons?)\b))(?!\s*(?:am|pm|a\.m\.?|p\.m\.?))"""
        // A bare number before a duration or head count is not a time ("for 2 hours", "for 2h", "for 3 nights", #2536).
        // A decimal before a duration unit is not a time ("for 1.5 hours"); "7.30" and "9.15" are clock times (#2536).
        // The "at"/"for" must start a word: "great 8" is not "at 8" (#2536).
        private val REGEX_TIME = Regex("""(?<![a-z])(?:at|@|for)\s+$TIME_CLOCK_GROUP""")
        /** The "at <time>" form alone, which [extract] reads before a "for <time>" (#2521 review). */
        private val REGEX_TIME_AT = Regex("""(?<![a-z])(?:at|@)\s+$TIME_CLOCK_GROUP""")
        private val REGEX_SPACES = Regex("""\s+""")
        /** A dotted clock time ("7.30") with its minutes, read as "7:30" (#2536). */
        private val REGEX_DOTTED_CLOCK = Regex("""^(\d{1,2})\.(\d{2})(?!\d)""")
        /** An am or pm straight after a day and month ("June 5 3pm", "5 June 3 p.m."), read as written (#2536). */
        private val REGEX_MERIDIEM_AFTER_DATE = Regex(
            """^,?\s+(\d{1,2}(?::\d{2})?\s*(?:am|pm|a\.m\.?|p\.m\.?))(?![a-z])""",
            RegexOption.IGNORE_CASE,
        )
        /** The am or pm time that follows a day and month at [from] in [input], lowercase, or null (#2536). */
        internal fun meridiemAfter(input: String, from: Int): String? =
            REGEX_MERIDIEM_AFTER_DATE.find(input.substring(from))?.groupValues?.get(1)?.lowercase()

        private const val CLOCK_DIGITS = """(\d{1,2})\s+([0-5]\d)(?![\d:.,/]|\s*(?:st|nd|rd|th|hours?|hrs?|h|mins?|minutes?|people|guests?|persons?|days?|nights?|weeks?)\b)"""
        private const val MONTH_WORD = "(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"

        /** "At 7 30". Not "for 7 30 minute sessions". */
        private val SPACED_CLOCK_AFTER_AT = Regex("""((?:^|\s)(?:at|@|for|from|by)\s+)$CLOCK_DIGITS""", RegexOption.IGNORE_CASE)

        /** "20 january 7 30", "friday 7 30", "tomorrow 7:30": the clock right after the day. "January 7 30" has no day beside its clock, so it is left. */
        private val CLOCK_AFTER_DAY = Regex(
            """(\b(?:(?:\d{1,2}(?:st|nd|rd|th)?|${SpokenDayOrdinals.PATTERN})\s+(?:of\s+)?$MONTH_WORD(?:,?\s+20\d{2})?|$MONTH_WORD\s+(?:\d{1,2}(?:st|nd|rd|th)?|${SpokenDayOrdinals.PATTERN})|today|tonight|tomorrow|(?:mon|tues|wednes|thurs|fri|satur|sun)day),?\s+)$CLOCK_DIGITS""",
            RegexOption.IGNORE_CASE,
        )
        private val WHOLE_SPACED_CLOCK = Regex("""^\s*$CLOCK_DIGITS(?=\s*(?:[ap]\.?m\b|[.!?]|$))""", RegexOption.IGNORE_CASE)

        /** #3369: "7 30" in an event's time is "7:30". [isTime]: the text is the answer to "What time?". */
        internal fun withClockColon(text: String, isTime: Boolean = false): String {
            fun colon(m: MatchResult, hour: Int, before: String): String =
                if (m.groupValues[hour].toInt() > 23) m.value else "$before${m.groupValues[hour]}:${m.groupValues[hour + 1]}"
            val whole = if (isTime) WHOLE_SPACED_CLOCK.replace(text) { colon(it, 1, "") } else text
            val at = SPACED_CLOCK_AFTER_AT.replace(whole) { colon(it, 2, it.groupValues[1]) }
            return CLOCK_AFTER_DAY.replace(at) { colon(it, 2, it.groupValues[1] + "at ") }
        }

        private val REGEX_BARE_HOUR = Regex("""\d{1,2}""")
        /** A clock time with no am, pm or day part ("3", "30", "7:30"), which an "at <time>" may replace (#2521 review). */
        private val BARE_CLOCK = Regex("""\d{1,2}(?:[:.]\d{2})?""")
        /** am and pm as written after an hour ("3 pm", "3am", "3 a.m."). Read by hand, not by regex (see [calendarBareHour]). */
        private val AM_PM_WORDS = listOf("am", "pm", "a.m", "p.m")

        /** Set on the params when a bare hour next to an evening cue is asked, not guessed ("tonight at 3"). */
        internal const val AMBIGUOUS_TIME_KEY = "ambiguous_time"

        /** The bare hour an am/pm question asks about, kept with the pending params (#2510). */
        internal const val CALENDAR_HOUR_KEY = "calendar_bare_hour"

        /** The ISO date of a relative day a bare hour can ride on ("tonight", "tomorrow"), or null (#2510). */
        internal fun relativeDayIso(day: String, today: LocalDate): String? = when (day.lowercase()) {
            "today", "tonight", "this evening" -> today.toString()
            "tomorrow" -> today.plusDays(1).toString()
            else -> null
        }

        /** The day parts that cue a bare hour (#2510). Read by word, not by regex. */
        internal val DAY_PART_WORDS = setOf("morning", "afternoon", "evening", "night", "tonight")

        /** The lowercase words of [text], with trailing sentence punctuation dropped. */
        internal fun wordsOf(text: String): List<String> =
            text.lowercase().split(' ').map { it.trimEnd('.', ',', '!', '?') }.filter { it.isNotEmpty() }

        /**
         * The day part next to [time] in [lower] (#2510): "tomorrow afternoon at 3" and "at 3 in the afternoon" are
         * "afternoon". A day part in the title ("afternoon tea on Tuesday at 3") is not next to the time. Null when none.
         * Read by word, so no regex is built from the time.
         */
        internal fun dayPartNearTime(lower: String, time: String): String? {
            val words = wordsOf(lower)
            for (i in words.indices) {
                if (words[i] != time) continue
                // "tomorrow afternoon at 3" and "afternoon at 3"
                if (i >= 2 && words[i - 1] in setOf("at", "by") && words[i - 2] in DAY_PART_WORDS) return words[i - 2]
                // "at 3 afternoon" and "at 3 in the afternoon"
                if (i + 1 < words.size && words[i + 1] in DAY_PART_WORDS) return words[i + 1]
                // "at 7 this evening" and "June 5 3 this evening" (#2536)
                if (i + 2 < words.size && words[i + 1] == "this" && words[i + 2] in DAY_PART_WORDS) return words[i + 2]
                if (i + 3 < words.size && words[i + 1] == "in" && words[i + 2] == "the" && words[i + 3] in DAY_PART_WORDS) {
                    return words[i + 3]
                }
            }
            return null
        }

        /** The day part that ends a time phrase ("3 in the afternoon" is "afternoon"), or null. "tonight" is not one. */
        internal fun dayPartEndingTime(timeText: String): String? =
            wordsOf(timeText).lastOrNull()?.takeIf { it in DAY_PART_WORDS && it != "tonight" }

        /**
         * The first word that is a bare hour ("3", "7:30"), read by [calendarBareHour] with no day part (#2510). Am or pm
         * straight after the hour ("3pm") is not a bare hour, so no word with one is returned. Null when none is.
         */
        internal fun bareHourToken(text: String): String? =
            wordsOf(text).firstOrNull { it.isNotEmpty() && it[0].isDigit() && calendarBareHour(it) != null }

        private val REGEX_MERIDIEM_AFTER_HOUR = Regex("""\d\s*(a\.?m\.?|p\.?m\.?)(?![a-z])""", RegexOption.IGNORE_CASE)
        private val REGEX_SPLIT_MERIDIEM = Regex("""\b([ap])\s+m\b""", RegexOption.IGNORE_CASE)
        private val SPOKEN_HOURS = listOf(
            "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
        ).withIndex().associate { (i, word) -> word to i + 1 }

        /**
         * "am" or "pm" written straight after a number in [text] ("at 3am", "7 p.m."), or null (#2510). "I am" is not
         * one, because no number comes before it. Only this reads a model's bare hour as am or pm.
         */
        internal fun explicitMeridiemAfterHour(text: String): String? =
            REGEX_MERIDIEM_AFTER_HOUR.find(joinSplitMeridiem(text))?.groupValues?.get(1)?.lowercase()?.let { if (it.startsWith("a")) "am" else "pm" }

        /**
         * The clock time a reply to the am/pm question gives (#2510), for the bare [hourText] that was asked about. "pm",
         * "afternoon" or "3pm" is pm and "am", "morning" or "3am" is am; the reply's own hour wins over [hourText]. Null
         * when the reply has no am, pm or day-part cue, so the question is asked again.
         */
        internal fun calendarAmPmAnswer(reply: String, hourText: String): String? {
            // Speech recognition splits "pm" into "p m", so the two letters are joined first.
            val words = wordsOf(reply.replace(REGEX_SPLIT_MERIDIEM, "\$1m"))
            val cues = words.mapNotNull { word ->
                val suffix = word.dropWhile { it.isDigit() || it == ':' }
                when {
                    suffix == "am" || suffix == "a.m" || word == "morning" -> "am"
                    suffix == "pm" || suffix == "p.m" || word in setOf("afternoon", "evening", "tonight", "night") -> "pm"
                    else -> null
                }
            }.toSet()
            // No cue, or both am and pm ("3am or 3pm", an echo of the question), is not an answer (#2510).
            val cue = cues.singleOrNull() ?: return null
            val digitWord = words.firstOrNull { it.isNotEmpty() && it[0].isDigit() }
            val hourToken = digitWord?.takeWhile { it.isDigit() || it == ':' }
                ?: words.firstNotNullOfOrNull { SPOKEN_HOURS[it]?.toString() }
                ?: hourText
            val hour = hourToken.substringBefore(':').toIntOrNull() ?: return null
            // "half past" and "quarter past" give the minutes of a spoken hour ("half past three pm" is 15:30).
            val spokenMinutes = when {
                words.zipWithNext().any { (a, b) -> a == "half" && b == "past" } -> 30
                words.zipWithNext().any { (a, b) -> a == "quarter" && b == "past" } -> 15
                else -> 0
            }
            val minutes = if (':' in hourToken) hourToken.substringAfter(':').toIntOrNull() ?: return null else spokenMinutes
            if (hour !in 1..12 || minutes !in 0..59) return null
            val hour24 = when (cue) {
                "am" -> if (hour == 12) 0 else hour
                else -> if (hour == 12) 12 else hour + 12
            }
            return "%02d:%02d".format(hour24, minutes)
        }

        /**
         * A calendar bare hour (#2479, #2510): "3" or "3:30" with no am/pm and no leading zero. [dayPart] is the day part
         * next to the hour, or null. With no cue a bare 1 to 7 is pm, 8 to 11 stay am and 12 is noon. "afternoon" is pm
         * for 1 to 11, and 12 stays noon. "morning" is am, and asks for 12. "tonight", "this evening", "evening" and
         * "night" are pm for 5 to 11, and ask for 1 to 4 and 12. Am or pm straight after the hour is a cue, so the hour
         * is not a bare one (null). Words after the hour are allowed ("7 for the game"). Null when [raw] is not a bare hour.
         */
        internal fun calendarBareHour(raw: String, dayPart: String? = null): CalendarHour? {
            val text = raw.trim().replace(REGEX_DOTTED_CLOCK, "\$1:\$2")
            // The hour token is read by hand, so no regex engine decides it: 1 to 12, no leading zero, then an optional
            // ":mm" with 00 to 59. A token that runs on into more digits or a colon is not a bare hour.
            val token = text.takeWhile { it.isDigit() || it == ':' }
            val hourText = token.substringBefore(':')
            val minutes = if (':' in token) token.substringAfter(':') else "00"
            val hour = hourText.toIntOrNull() ?: return null
            if (hourText.length !in 1..2 || hourText[0] == '0' || hour !in 1..12) return null
            if (minutes.length != 2 || minutes.any { !it.isDigit() } || minutes.toInt() > 59) return null
            // Am or pm straight after the hour is a cue, so it is not a bare hour. "am" further along ("if I am free") is not.
            val rest = text.substring(token.length).trimStart().lowercase()
            if (AM_PM_WORDS.any { rest.startsWith(it) && rest.getOrNull(it.length)?.isLetter() != true }) return null
            fun at(h: Int) = CalendarHour.Time("%02d:%s".format(h, minutes))
            return when (dayPart) {
                "tonight", "evening", "night" -> if (hour in 5..11) at(hour + 12) else CalendarHour.Ask
                "afternoon" -> at(if (hour in 1..11) hour + 12 else hour)
                "morning" -> if (hour == 12) CalendarHour.Ask else at(hour)
                else -> at(calendarDefaultHour(hour))
            }
        }

        private fun isApostrophe(c: Char): Boolean = c == '\'' || c == '\u2019'

        /** What a number after a day and month means: a [year] as digits, a [time] as "HH:mm", or neither. */
        internal data class TrailingNumber(val year: String?, val time: String?)

        /**
         * Reads the number after a day and month (#2478), with [nowYear] the current year.
         * - 4 digits: a year from [nowYear] to +10, or one of the two years before it (kept so a past date is refused
         *   downstream). Otherwise a valid HHMM ("1530" is 15:30, "1930" is 19:30). Anything else is ignored.
         * - 2 digits, or an apostrophe ('27): a year from two years before the current 2-digit year to +10 (24 to 36 in
         *   2026), as 4-digit years are (#2483). Without an apostrophe, 0 to 23 is a bare hour. Anything else is ignored.
         * - 1 digit: a bare hour.
         */
        internal fun readTrailingNumber(token: String, nowYear: Int): TrailingNumber {
            if (token.isEmpty()) return TrailingNumber(null, null)
            val apostrophe = isApostrophe(token.first())
            val digits = token.dropWhile { isApostrophe(it) }
            val yearRangeTwoDigit = (nowYear % 100 - 2)..(nowYear % 100 + 10)
            return when (digits.length) {
                1 -> TrailingNumber(null, "${digits.padStart(2, '0')}:00")
                2 -> {
                    val two = digits.toInt()
                    when {
                        two in yearRangeTwoDigit -> TrailingNumber((nowYear / 100 * 100 + two).toString(), null)
                        apostrophe -> TrailingNumber(null, null)
                        two <= 23 -> TrailingNumber(null, "%02d:00".format(two))
                        else -> TrailingNumber(null, null)
                    }
                }
                4 -> {
                    val n = digits.toInt()
                    when {
                        n in nowYear..(nowYear + 10) -> TrailingNumber(digits, null)
                        n in (nowYear - 2) until nowYear -> TrailingNumber(digits, null)
                        else -> {
                            val hh = n / 100
                            val mm = n % 100
                            if (hh <= 23 && mm <= 59) TrailingNumber(null, "%02d:%02d".format(hh, mm))
                            else TrailingNumber(null, null)
                        }
                    }
                }
                else -> TrailingNumber(null, null)
            }
        }

        /**
         * The digits of a trailing number that may be a bare hour (#2514): a number that [readTrailingNumber] read as a
         * clock time and not as a year ("3" in "June 5 3", not "2027" or "'27"). Null otherwise. [calendarBareHour]
         * decides whether it is an hour with a day-part cue; a number it does not take keeps [TrailingNumber.time].
         */
        internal fun trailingBareHourToken(token: String, trailing: TrailingNumber): String? =
            if (trailing.year == null && trailing.time != null) token.dropWhile { isApostrophe(it) } else null

        /**
         * A whole date in a sentence (#3322): where its words are ([range], with a weekday said before it), the date in words
         * ("1 March 2027"), or as said when it can't be read, and the [date], null for one that does not exist ("31 June 2027").
         */
        internal data class FullDate(val range: IntRange, val text: String, val date: LocalDate?, val weekday: String?)

        private val FULL_DATE_YEAR = Regex(
            """^,?\s+(?:(20\d{2})(?![\d:]|\.\d|\s*[ap]\.?m\b)|(next|this)\s+year\b|""" +
                """(?:twenty|two\s+thousand(?:\s+and)?)[\s-]+twenty[\s-]+(one|two|three|four|five|six|seven|eight|nine)\b)""",
            RegexOption.IGNORE_CASE,
        )
        private val YEAR_DIGIT_WORDS = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine")

        /** "Christmas 2027", and digits only: "2027-03-01", "1/3/2027" and "1-3-2027". The day comes before the month, as [resolveCalendarDate] reads it. */
        private val NUMBER_DATE = Regex(
            """(?<![\d/.-])(?:\bchristmas(?:\s+day)?,?\s+20\d{2}|\d{4}-\d{1,2}-\d{1,2}|\d{1,2}/\d{1,2}/\d{2,4}|\d{1,2}-\d{1,2}-\d{4})(?![\d/-]|\.\d)""",
            RegexOption.IGNORE_CASE,
        )
        private val WEEKDAY_BEFORE = Regex(
            """\b(?:(?:this|next)\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday),?\s+(?:the\s+)?$""",
            RegexOption.IGNORE_CASE,
        )

        /** The calendar's month patterns, and "Sept", which the calendar does not read yet. */
        private fun withSept(regex: Regex) = Regex(regex.pattern.replace("sep(?:tember)?", "sept?(?:ember)?"), RegexOption.IGNORE_CASE)
        private val DATE_PATTERNS = listOf(withSept(REGEX_DATE_ORDINAL) to (1 to 2), withSept(REGEX_DATE_MONTH_FIRST) to (2 to 1))

        /** The dates in [input] with a day, a month and a year, in the order said (#3322). */
        internal fun datesWithYear(input: String, today: LocalDate): List<FullDate> {
            val inWords = DATE_PATTERNS.flatMap { (regex, groups) ->
                regex.findAll(input).mapNotNull { match ->
                    // The number after the month is read again here: its own group leaves out a year before a full stop.
                    val last = match.groups[groups.second]!!.range.last.coerceAtLeast(match.groups[groups.first]!!.range.last)
                    val end = last + 1 + (DAY_SUFFIX.find(input.substring(last + 1))?.value?.length ?: 0)
                    val said = FULL_DATE_YEAR.find(input.substring(end))
                    val (year, stop) = if (said == null) {
                        // "1 March 27" has its year in the calendar's own group. "20 january 7 30" is not 7 January 2030: its day stands
                        // before the month, so "7 30" is a clock.
                        if (groups.first == 2 && DAY_BEFORE_MONTH.containsMatchIn(input.substring(0, match.range.first))) return@mapNotNull null
                        val year = readTrailingNumber(match.groupValues[3], today.year).year?.toInt() ?: return@mapNotNull null
                        year to match.range.last
                    } else {
                        val digits = said.groupValues[1]
                        val word = said.groupValues[2].lowercase()
                        val spoken = YEAR_DIGIT_WORDS.indexOf(said.groupValues[3].lowercase()) + 1
                        val year = when {
                            digits.isNotEmpty() -> digits.toInt()
                            word.isNotEmpty() -> today.year + if (word == "next") 1 else 0
                            else -> 2020 + spoken
                        }
                        year to end + said.value.length - 1
                    }
                    val day = SpokenDayOrdinals.dayDigits(match.groupValues[groups.first]).toInt()
                    val month = MONTH_STARTS.indexOf(match.groupValues[groups.second].take(3).lowercase()) + 1
                    val monthName = java.time.Month.of(month).getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)
                    fullDate(input, match.range.first..stop, "$day $monthName $year") { LocalDate.of(year, month, day) }
                }
            }
            val inDigits = NUMBER_DATE.findAll(input).map { match ->
                val zone = java.time.ZoneOffset.UTC
                val date = resolveCalendarDate(match.value.replace(CHRISTMAS_DAY, "christmas "), Clock.fixed(today.atStartOfDay(zone).toInstant(), zone))
                val text = date?.format(java.time.format.DateTimeFormatter.ofPattern("d MMMM yyyy", java.util.Locale.ENGLISH)) ?: match.value
                fullDate(input, match.range, text) { date }
            }
            val all = (inWords + inDigits).sortedBy { it.range.first }
            // "1 March 2027" is not also "March 20".
            return all.filterIndexed { i, date -> all.take(i).none { it.range.last >= date.range.first } }
        }

        private val DAY_BEFORE_MONTH =
            Regex("(?<!\\bat |[\\w:./-])(?:\\d{1,2}(?:st|nd|rd|th)?|${SpokenDayOrdinals.PATTERN})\\s+(?:of\\s+)?$", RegexOption.IGNORE_CASE)
        private val CHRISTMAS_DAY = Regex("christmas(?:\\s+day)?,?\\s+", RegexOption.IGNORE_CASE)
        private val DAY_SUFFIX = Regex("^(?:st|nd|rd|th)\\b", RegexOption.IGNORE_CASE)
        private val MONTH_STARTS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

        private fun fullDate(input: String, range: IntRange, text: String, read: () -> LocalDate?): FullDate {
            val weekday = WEEKDAY_BEFORE.find(input.substring(0, range.first))
            val date = try { read() } catch (_: java.time.DateTimeException) { null }
            return FullDate((weekday?.range?.first ?: range.first)..range.last, text, date, weekday?.groupValues?.get(1)?.lowercase())
        }

        private val DATE_WORDS = setOf(
            "today", "tomorrow", "next", "this",
            "monday", "tuesday", "wednesday",
            "thursday", "friday", "saturday", "sunday",
        )
        private val GENERIC_CALENDAR_TITLES = setOf(
            "appointment", "meeting", "event", "session",
            "booking", "invite", "entry", "something",
            "calendar event", "calendar events",
        )
        // Titles so generic that even paired with a for-title they add no value.
        // Subset of GENERIC_CALENDAR_TITLES that are rejected even in both-match mode.
        private val BLOCKED_ALWAYS_TITLES = setOf(
            "calendar event", "calendar events", "event", "session",
            "booking", "entry", "something",
        )
    }
}

/**
 * The calendar's bare-hour rule with no day part (#2510): a bare 1 to 7 is pm, 8 to 11 stay am and 12 is noon.
 * Shared with reminder times, so "remind me tomorrow at 2" is 14:00 (owner rule, 17 Dec).
 */
internal fun calendarDefaultHour(hour: Int): Int = if (hour in 1..7) hour + 12 else hour

/** A calendar bare hour read as a time, or asked for because it is not guessed (#2510). Null is not a bare hour at all. */
internal sealed interface CalendarHour {
    data class Time(val hhmm: String) : CalendarHour
    object Ask : CalendarHour
}
