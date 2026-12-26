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

    /** Two days, "the day before Friday", "next Friday", "next week", "in 3 days", "Christmas". */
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
                // Expressions that only sound like a day. Most have no date here, so the app asks.
                "\\b(?:christmas|xmas|easter|matariki|new year(?:'?s)?|good friday)(?: (?:day|eve|morning|monday|sunday))?\\b(?! (?:part|present|gift|card|cake|dinner|lunch|tree|shopping|light|ham|egg|holiday)[a-z]*)|" +
                "\\b(?!$NOT_A_DAY )[a-z']+ (?:day|eve)\\b|\\b(?:the )?day (?:before|after)\\b|\\bon (?:[a-z']+ )?birthday\\b|\\b(?:payday|weekend|weekdays|midweek)\\b|" +
                "\\b(?:days?|weeks?|fortnights?|months?|years?)(?= time\\b| from\\b)|" +
                "\\b(?:in|next|within) (?:(?:\\d{1,3}|[a-z]+) ){0,2}?(?:of )?(?:days|weeks?|fortnights?|months?|years?)\\b|\\bin (?:a|one) day\\b|" +
                "\\b(?:end|start|beginning|middle|last|first|rest) of (?:the |this |next )?(?:week|month|year|$MONTH)\\b|\\b(?:in|by|until|till|next) $MONTH\\b",
        )
        private const val NOT_A_DAY = "(?:every|all|each|per|whole|an?|the|this|that|of|to|one|big|long|good|nice|great|busy|hard|rest|same|other|my|your|his|her|our|their|first|last|working|school|bin|sick|rainy|sunny|lovely|new)"
        private val SHIFTED = Regex("\\b(?:before|after|from|week|fortnight|not|except)(?: on)? $")
        private val LATER_WEEK = Regex("^ (?:week|fortnight|after next)\\b")

        /** [message]: lower case and without macrons. */
        fun find(message: String, clock: Clock): RequestedDay {
            val dates = dates(message, clock)
            return if (dates.isEmpty()) None else dates.singleOrNull()?.let(::One) ?: Unclear
        }

        private val DAYS_AHEAD = Regex(
            "\\b(?:the )?day after tomorrow\\b|(?<!\\bdue |\\bis |['\u2019]s )\\bin (two|three|four|five|six|[2-6]) days\\b(?:['\u2019]? time\\b)?",
            RegexOption.IGNORE_CASE,
        )
        private val COUNT = listOf("two", "three", "four", "five", "six")

        /**
         * [message] with "the day after tomorrow" or "in three days" as the weekday it is, which every pattern reads (#3240). Null when
         * there is no such day, or when the message names another day too.
         */
        fun asWeekday(message: String, clock: Clock): String? {
            val said = DAYS_AHEAD.find(message) ?: return null
            val count = said.groupValues[1].lowercase()
            val ahead = if (count.isEmpty()) 2 else count.toIntOrNull() ?: (COUNT.indexOf(count) + 2)
            val date = LocalDate.now(clock).plusDays(ahead.toLong())
            val text = message.replaceRange(said.range, date.dayOfWeek.name.lowercase())
            return text.takeIf { find(it.lowercase(), clock) == One(date) }
        }

        private val NEXT_WEEKDAY = Regex("\\bnext (?=$WEEKDAY\\b)")
        private val ON_NUMBER = Regex("\\bon (?=\\d)")

        /**
         * The day that a question about the calendar names (#3242): "on Wednesday", "for the 3rd", "in three days". "Next Wednesday" is
         * the same day here as when an event is added.
         */
        fun inQuestion(question: String, clock: Clock): RequestedDay {
            val text = ClockRequest.normalize(question).let { asWeekday(it, clock) ?: it }
                .replace(" for ", " on ").replace(ON_NUMBER, "on the ").replace(NEXT_WEEKDAY, "")
                .replace("this " + LocalDate.now(clock).dayOfWeek.name.lowercase(), "today")
            return find(text, clock)
        }

        /** The different days in [message]. Null stands for one without a clear date. */
        fun dates(message: String, clock: Clock): List<LocalDate?> {
            val text = TE_REO_DAY.replace(message) { TE_REO.getValue(it.groupValues[1].ifEmpty { it.groupValues[2] }) }
            return DAY.findAll(text).map {
                val isShifted = it.value.startsWith("next ") || SHIFTED.containsMatchIn(text.substring(0, it.range.first)) ||
                    LATER_WEEK.containsMatchIn(text.substring(it.range.last + 1))
                if (isShifted) null else date(it.value, clock)
            }.distinct().toList()
        }

        /** The date that [words] name, or null: "next week", or a weekday that does not fit its date. */
        private fun date(words: String, clock: Clock): LocalDate? {
            val today = LocalDate.now(clock)
            val plain = words.replace(",", "").removePrefix("on ").removePrefix("this ").replace(" of ", " ").replace("the ", "")
            if (plain == "day after tomorrow") return today.plusDays(2)
            if (plain.startsWith("tom") || plain.startsWith("tmr")) return today.plusDays(1)
            if (plain in TODAY) return today
            if (plain.startsWith("in ") || PERIOD.containsMatchIn(plain)) return null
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

        private val PERIOD = Regex("\\b(?:days?|weeks?|fortnights?|months?|years?)$|week|\\bof\\b|^(?:by|until|till|next) $MONTH$")
        private val TODAY = setOf("today", "tonight", "morning", "arvo", "afternoon", "evening")
        private val WEEKDAY_OF_DATE = Regex("^($WEEKDAY) (?=.*\\d|.*(?:st|nd|rd|th)\\b)")
        private val ORDINAL_END = Regex("^(\\d+)(?:st|nd|rd|th)$")
    }
}
