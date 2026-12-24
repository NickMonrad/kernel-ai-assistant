package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.SpokenDayOrdinals
import com.kernel.ai.core.skills.natives.resolveCalendarDate
import java.time.Clock
import java.time.LocalDate

/** The day that one message names (#3141). It only finds a difference with the model's call: the app then asks, and never replaces. */
internal sealed interface RequestedDay {
    object None : RequestedDay

    /** Exactly one day or date. */
    data class One(val date: LocalDate) : RequestedDay

    /** Two days, "the day before Friday", "next Friday", "next week", "in 3 days". */
    object Unclear : RequestedDay

    companion object {
        private const val WEEKDAY = "(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|weds?|thurs?|thu|fri|sat|sun)"
        private const val MONTH =
            "(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"
        private const val ORDINAL = "(?:\\d{1,2}(?:st|nd|rd|th)|${SpokenDayOrdinals.PATTERN})"

        /** Te reo day names, both sets. "Mane" and "taite" are also names, so they count only after "on", "te" or "hei". */
        private val TE_REO = mapOf(
            "rahina" to "monday", "ratu" to "tuesday", "raapa" to "wednesday", "rapare" to "thursday", "ramere" to "friday",
            "rahoroi" to "saturday", "ratapu" to "sunday", "turei" to "tuesday", "wenerei" to "wednesday", "paraire" to "friday",
            "hatarei" to "saturday", "mane" to "monday", "taite" to "thursday", "apopo" to "tomorrow",
        )
        private val TE_REO_DAY = Regex("\\b(?:(?:te |hei )?(rahina|ratu|raapa|rapare|ramere|rahoroi|ratapu|turei|wenerei|paraire|hatarei|apopo)|(?<=on |te |hei )(mane|taite))\\b")

        private val DAY = Regex(
            "\\b\\d{4}-\\d{2}-\\d{2}\\b|\\b\\d{1,2}/\\d{1,2}(?:/\\d{4})?\\b|" +
                "\\b(?:$WEEKDAY,? )?(?:the )?(?:$ORDINAL|\\d{1,2})(?: of)? $MONTH\\b(?:,? \\d{4}\\b)?|" +
                "\\b(?:$WEEKDAY,? )?$MONTH (?:the )?(?:$ORDINAL|\\d{1,2})\\b(?![:.]\\d| ?[ap]m\\b| times\\b)(?:,? \\d{4}\\b)?|" +
                "\\b(?:$WEEKDAY,? )?the $ORDINAL(?=$|[,.!?]| (?:at|by|around|please|to|and|or)\\b| \\d)|" +
                "\\b(?:the )?day after tomorrow\\b|\\b(?:tomorrow|tomorow|tommorow|tomorro|tmrw|tmr|tomoz)\\b|" +
                "\\b(?:today|tonight|this (?:morning|arvo|afternoon|evening))\\b|" +
                "\\b(?:next )?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)s?\\b|\\b(?:next )?(?:tues|weds|thurs|thur|fri)\\b|" +
                "\\b(?:on|next|this) (?:mon|tue|wed|thu|sat|sun)\\b|(?<=\\d |[ap]m )(?:mon|tue|wed|thu|sat|sun)\\b|\\b(?:mon|tue|wed|thu|sat|sun)(?= (?:at )?\\d)|" +
                "\\b(?:christmas eve|christmas day|boxing day|new year's eve|new year's day|waitangi day|anzac day|good friday|easter \\w+)\\b|" +
                "\\bin (?:\\d{1,2}|an?|one|two|three|four|five|six|seven|eight|nine|ten) (?:days?|weeks?)\\b|\\ba (?:week|fortnight) from\\b|" +
                "\\b(?:next week|next month|weekend|weekdays|a fortnight)\\b",
        )
        private val SHIFTED = Regex("\\b(?:before|after|from|week|fortnight|not|except)(?: on)? $")
        private val LATER_WEEK = Regex("^ (?:week|fortnight|after next)\\b")

        /** [message]: lower case and without macrons. */
        fun find(message: String, clock: Clock): RequestedDay {
            val text = TE_REO_DAY.replace(message) { TE_REO.getValue(it.groupValues[1].ifEmpty { it.groupValues[2] }) }
            val days = DAY.findAll(text).toList()
            val date = days.map { date(it.value, clock) }.distinct().singleOrNull()
            return when {
                days.isEmpty() -> None
                date == null || days.any {
                    it.value.startsWith("next ") || SHIFTED.containsMatchIn(text.substring(0, it.range.first)) || LATER_WEEK.containsMatchIn(text.substring(it.range.last + 1))
                } -> Unclear
                else -> One(date)
            }
        }

        /** The date that [words] name, or null: "next week", or a weekday that does not fit its date. */
        private fun date(words: String, clock: Clock): LocalDate? {
            val today = LocalDate.now(clock)
            val plain = words.replace(",", "").removePrefix("on ").removePrefix("this ").replace(" of ", " ").replace("the ", "")
            if (plain == "day after tomorrow") return today.plusDays(2)
            if (plain.startsWith("tom") || plain.startsWith("tmr")) return today.plusDays(1)
            if (plain in TODAY) return today
            if (plain.startsWith("in ") || "week" in plain || "fortnight" in plain || "month" in plain) return null
            val weekday = WEEKDAY_OF_DATE.find(plain)
            val date = resolveCalendarDate(forResolver(plain.removePrefix(weekday?.value.orEmpty())), clock) ?: return null
            return date.takeIf { weekday == null || resolveCalendarDate(weekday.groupValues[1], clock)?.dayOfWeek == date.dayOfWeek }
        }

        /** The resolver wants digits and a capital month: "5 January". A day alone keeps its ordinal: "5th". */
        private fun forResolver(words: String): String {
            val digits = SpokenDayOrdinals.withDayDigits(words)
            if (digits.none(Char::isDigit) || '/' in digits || '-' in digits) return if (digits.endsWith("days")) digits.dropLast(1) else digits
            return digits.split(" ").joinToString(" ") { it.replace(ORDINAL_END, "$1").replaceFirstChar(Char::uppercase) }
                .let { if (it.all(Char::isDigit)) "${it}th" else it }
        }

        private val TODAY = setOf("today", "tonight", "morning", "arvo", "afternoon", "evening")
        private val WEEKDAY_OF_DATE = Regex("^($WEEKDAY) (?=.*\\d|.*(?:st|nd|rd|th)\\b)")
        private val ORDINAL_END = Regex("^(\\d+)(?:st|nd|rd|th)$")
    }
}
