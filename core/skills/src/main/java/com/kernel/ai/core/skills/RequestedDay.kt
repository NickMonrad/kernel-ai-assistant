package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.SpokenDayOrdinals
import com.kernel.ai.core.skills.natives.resolveCalendarDate
import java.time.Clock
import java.time.LocalDate

/**
 * The day that a request names (#3141). [Clear] only when the request holds exactly one day and that day says when; every other
 * day is [Unclear], and the caller asks. Callers pass the clause that holds the request, lower case and without macrons.
 */
internal sealed interface RequestedDay {
    object None : RequestedDay

    data class Clear(val date: LocalDate) : RequestedDay

    /** [guess] is the likely date, for the question. */
    data class Unclear(val guess: LocalDate?) : RequestedDay

    companion object {
        private const val WEEKDAY = "(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|weds?|thurs?|thu|fri|sat|sun)"
        private const val MONTH =
            "(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"
        private const val ORDINAL = "(?:\\d{1,2}(?:st|nd|rd|th)|${SpokenDayOrdinals.PATTERN})"
        private const val COUNT = "(?:\\d{1,2}|an?|one|two|three|four|five|six|seven|eight|nine|ten)"
        private val COUNTS = listOf("", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")

        /** Te reo day names, both sets. Those that are also English words or names count only after "on", "te" or "hei". */
        private val TE_REO = mapOf(
            "rahina" to "monday", "ratu" to "tuesday", "raapa" to "wednesday", "rapare" to "thursday", "ramere" to "friday",
            "rahoroi" to "saturday", "ratapu" to "sunday", "turei" to "tuesday", "wenerei" to "wednesday", "paraire" to "friday",
            "hatarei" to "saturday", "mane" to "monday", "taite" to "thursday", "apopo" to "tomorrow",
        )
        private val TE_REO_DAY = Regex("\\b(?:(?:te |hei )?(rahina|ratu|raapa|rapare|ramere|rahoroi|ratapu|turei|wenerei|paraire|hatarei|apopo)|(?<=on |te |hei )(mane|taite))\\b")

        private val DAY = Regex(
            "\\b\\d{4}-\\d{2}-\\d{2}\\b|\\b\\d{1,2}/\\d{1,2}(?:/\\d{4})?\\b|" +
                "\\b(?:$WEEKDAY,? )?(?:the )?(?:$ORDINAL|\\d{1,2})(?: of)? $MONTH\\b(?:,? \\d{4}\\b)?|" +
                "\\b(?:$WEEKDAY,? )?$MONTH (?:the )?(?:$ORDINAL|\\d{1,2})\\b(?![:.]\\d| ?[ap]m\\b)(?:,? \\d{4}\\b)?|" +
                "\\b(?:$WEEKDAY,? )?the $ORDINAL(?=$|[,.!?]| (?:at|by|around|please|to|and|or)\\b| \\d)|" +
                "\\b(?:the )?day after tomorrow\\b|\\b(?:tomorrow|tomorow|tommorow|tomorro|tmrw|tmr|tomoz)\\b|" +
                "\\b(?:today|tonight|this (?:morning|arvo|afternoon|evening))\\b|" +
                "\\b(?:next |this )?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)s?\\b|\\b(?:next |this )?(?:tues|weds|thurs|thur|fri)\\b|" +
                "\\b(?:on|next|this) (?:mon|tue|wed|thu|sat|sun)\\b|(?<=\\d |[ap]m )(?:mon|tue|wed|thu|sat|sun)\\b|\\b(?:mon|tue|wed|thu|sat|sun)(?= (?:at )?\\d)|" +
                "\\b(?:christmas eve|christmas day|christmas|xmas|boxing day|new year's eve|new year's day|waitangi day|anzac day|good friday|easter \\w+)\\b|" +
                "\\bin (?:$COUNT|a couple of|a few) (?:days?|weeks?|months?)\\b|\\ba (?:week|fortnight) from\\b|" +
                "\\b(?:next|this) (?:weekend|week|month|year)\\b|\\b(?:weekends?|weekdays?|a fortnight)\\b",
        )

        /** Words directly before a day that make it another day, a part of something ("the Tuesday report"), or a deadline. */
        private val NOT_THE_DAY = Regex(
            "\\b(?:before|after|by|until|till|since|from|except|not|last|first|second|third|every|each|most|the|my|our|your|his|her|their|an?|week|fortnight)(?: on| next| this)? $",
        )

        /** What may follow a day that says when. "Friday's lunch" and "Tuesday meeting" are what the request is about. */
        private val AFTER_DAY = Regex("^(?:$|[,.!?]| (?:at|to|about|please|and|or|by|around|on|for|in|thanks|then|instead|morning|arvo|afternoon|evening|night|noon|midday|\\d+(?:[ap]m)?)\\b)")

        /** The day comes after what the request is about: "about the dentist on Tuesday", "to pack for my flight on Friday". */
        private val TOPIC = Regex(
            "\\b(?:about|for|before|after|until|that|of|when|if|what|whether|how|who|where|because|forget|remember|miss)\\b" +
                "(?! *$| (?:to|me|us|half|quarter|noon|midday|midnight|on|at|\\d+)\\b| (?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)\\b)",
        )
        private val TASK_FOR = Regex("\\b(?:remind \\w+|reminder) to \\w[^,]* for (?:the )?$")
        private val WAKING = Regex("\\b(?:wake|waking|woken|up|awake)\\b")
        private val LEADING = Regex("^(?:on |for |ok |and |then )*$")

        fun find(request: String, clock: Clock): RequestedDay {
            val text = TE_REO_DAY.replace(request) { TE_REO.getValue(it.groupValues[1].ifEmpty { it.groupValues[2] }) }
            val days = DAY.findAll(text).toList()
            val day = days.firstOrNull() ?: return None
            val date = date(day.value, clock)
            if (days.map { date(it.value, clock) }.distinct().size > 1) return Unclear(null)
            val before = text.substring(0, day.range.first)
            val after = text.substring(day.range.last + 1)
            // "Next Friday" is tomorrow for some people, and a week later for others.
            val isNext = day.value.startsWith("next ")
            val ownWeekday = date == LocalDate.now(clock).plusWeeks(1) && WEEKDAY_ONLY.matches(day.value)
            return when {
                date == null || NOT_THE_DAY.containsMatchIn(before) && !day.value.startsWith("the ") -> Unclear(if (DAY_SHIFT.containsMatchIn(before)) null else date)
                isNext || ownWeekday || day.value.endsWith("days") && !day.value.startsWith("in ") -> Unclear(date)
                after.startsWith(" after next") || after.startsWith(" week") || after.startsWith(" fortnight") -> Unclear(null)
                LEADING.matches(before) && !after.startsWith("'s") -> Clear(date)
                !AFTER_DAY.containsMatchIn(after) || TASK_FOR.containsMatchIn(before) -> Unclear(date)
                !WAKING.containsMatchIn(before) && TOPIC.containsMatchIn(before) -> Unclear(date)
                else -> Clear(date)
            }
        }

        private val WEEKDAY_ONLY = Regex("(?:on |this )?$WEEKDAY")
        private val DAY_SHIFT = Regex("\\b(?:day|night|evening|morning|week|weeks|days|not|last|before|after|from|first|second|third)\\b(?: \\w+)? $")

        /** The one date that [words] name, or null: "next week", "a few days", or a weekday that does not fit its date. */
        private fun date(words: String, clock: Clock): LocalDate? {
            val today = LocalDate.now(clock)
            val plain = words.replace(",", "").removePrefix("on ").replace(" of ", " ").replace("the ", "")
            IN_DAYS.matchEntire(words)?.let { m ->
                val count = m.groupValues[1].toLongOrNull() ?: COUNTS.indexOf(m.groupValues[1]).coerceAtLeast(1).toLong()
                return if (m.groupValues[2] == "day") today.plusDays(count) else today.plusWeeks(count)
            }
            if (plain == "day after tomorrow") return today.plusDays(2)
            if (plain.startsWith("tom") || plain.startsWith("tmr")) return today.plusDays(1)
            if (plain == "today" || plain == "tonight" || THIS_PART.matches(plain)) return today
            if ("week" in plain || "fortnight" in plain || "month" in plain) return null
            val weekday = Regex("^($WEEKDAY) (?=.*\\d|.*(?:st|nd|rd|th)\\b)").find(plain)
            val rest = if (weekday != null) plain.removePrefix(weekday.value) else plain
            val date = resolveCalendarDate(forResolver(rest), clock) ?: return null
            return date.takeIf { weekday == null || resolveCalendarDate(weekday.groupValues[1], clock)?.dayOfWeek == date.dayOfWeek }
        }

        /** The resolver wants digits and a capital month: "5 January". A day alone keeps its ordinal: "5th". */
        private fun forResolver(words: String): String {
            val digits = SpokenDayOrdinals.withDayDigits(words)
            if (Regex("\\d{1,2}").matches(digits)) return "${digits}th"
            if (digits.none(Char::isDigit) || '/' in digits || '-' in digits) return digits.removeSuffixS()
            return digits.split(" ").joinToString(" ") { word -> word.replace(ORDINAL_END, "$1").replaceFirstChar(Char::uppercase) }
                .let { if (it.all(Char::isDigit)) "${it}th" else it }
        }

        private fun String.removeSuffixS(): String = if (endsWith("days")) dropLast(1) else this
        private val ORDINAL_END = Regex("^(\\d+)(?:st|nd|rd|th)$")
        private val IN_DAYS = Regex("in (\\d{1,2}|an?|one|two|three|four|five|six|seven|eight|nine|ten) (day|week)s?")
        private val THIS_PART = Regex("this (?:morning|arvo|afternoon|evening)")
    }
}
