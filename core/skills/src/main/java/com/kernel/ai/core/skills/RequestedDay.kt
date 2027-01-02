package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.CalendarSlotExtractor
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

        /** Days with a fixed date. "New year" alone is New Year's Day. */
        private val FIXED_DAYS = mapOf(
            Regex("\\bnew year(?:['\u2019]?s)? eve\\b") to "31 december",
            Regex("\\bnew year(?:['\u2019]?s)?(?: day)?\\b") to "1 january",
            Regex("\\bchristmas eve\\b") to "24 december",
            Regex("\\bchristmas day\\b") to "25 december",
            Regex("\\bboxing day\\b") to "26 december",
            Regex("\\bwaitangi day\\b") to "6 february",
            Regex("\\banzac day\\b") to "25 april",
        )

        /** Past days and whole months: the calendar shows neither, so the reply asks which day. */
        private val NOT_ONE_DAY =
            Regex("\\byesterday\\b|\\bago\\b|\\b(?:this|the|last|past) (?:month|year)\\b|\\blast (?:week|weekend|night|$WEEKDAY)\\b")

        /**
         * The day that a question about the calendar names (#3242): "on Wednesday", "for the 3rd", "in three days". "Next Wednesday" is
         * the same day here as when an event is added.
         */
        fun inQuestion(question: String, clock: Clock): RequestedDay {
            val text = ClockRequest.normalize(question).let { asWeekday(it, clock) ?: it }
                .replace(" for ", " on ").replace(ON_NUMBER, "on the ").replace(NEXT_WEEKDAY, "")
                .let { FIXED_DAYS.entries.fold(it) { said, (name, date) -> said.replace(name, date) } }
                .replace("this " + LocalDate.now(clock).dayOfWeek.name.lowercase(), "today")
            return if (NOT_ONE_DAY.containsMatchIn(text)) Unclear else find(text, clock)
        }

        val SET_WITH = Regex("\\b(?:remind|reminder|alarm|wake)\\b", RegexOption.IGNORE_CASE)
        private val LEADING_TIME = Regex(
            "\\d|\\b(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|noon|midday|midnight|hour|tonight|morning|arvo|afternoon|evening)\\b",
            RegexOption.IGNORE_CASE,
        )
        private val CLAUSE = Regex(
            "\\b(?:i|we|he|she|they)\\b(?=['\u2019 ])|\\b[a-z]+['\u2019](?:m|re|ll|ve|d)\\b|\\b(?:it|that|there|what|who)['\u2019]s\\b|\\b(?:is|are|isn['\u2019]t|aren['\u2019]t|can['\u2019]t|won['\u2019]t)\\b|" +
                "\\bthat (?:the|my|our|your|his|their|there)\\b|\\b(?:tell|text|email|message|let) \\S+ (?:know )?(?:the|my|our) \\S+ \\S",
            RegexOption.IGNORE_CASE,
        )

        /** "Renew my licence, it expires" or "it runs out", right before the day. Not "take it upstairs", "return that dress" or "pick it up". */
        private val IT_EXPIRES = Regex(
            "\\b(?:it|that) (?!(?:this|as|its|always|sometimes|perhaps|bus|gas|\\w+(?:stairs|doors|wards|seas)) )[a-z]*[a-rt-z]s(?: (?!at )[a-z]+)?(?: on)? $",
            RegexOption.IGNORE_CASE,
        )

        /**
         * True when the "day after tomorrow" or "in two days" of [message] belongs to what is reminded of: "at 5pm to tell mum I'm back in
         * two days". After a time and "to", "in two days" is nearly always about the item, and "the day after tomorrow" about the reminder,
         * unless it is "for the day after tomorrow" ("at 5pm to book a table for …").
         */
        fun isInItem(message: String): Boolean {
            val day = DAYS_AHEAD.find(message) ?: return false
            val before = message.substring(0, day.range.first)
            val head = SET_WITH.find(before)
            val item = if (head == null) before else before.substring(head.range.last + 1).substringAfter(" to ", "")
            val hasLeadingTime = head != null && item.isNotEmpty() && LEADING_TIME.containsMatchIn(before.removeSuffix(item))
            return CLAUSE.containsMatchIn(item) || IT_EXPIRES.containsMatchIn(item) || (hasLeadingTime && (day.groupValues[1].isNotEmpty() || item.endsWith("for ", ignoreCase = true)))
        }

        /** [isInItem] for a date at [range] (#3322): also true in a reason, "for 7am because the exam is on …". */
        fun isDateInItem(message: String, range: IntRange): Boolean {
            val head = SET_WITH.find(message.substring(0, range.first))
            return isInItem(message.replaceRange(range, "the day after tomorrow")) ||
                (head != null && CLAUSE.containsMatchIn(message.substring(head.range.last + 1, range.first)))
        }

        /** "Pay the invoice from <date>", "book flights for <date>": the date may be the task's own (#3322). */
        val DATE_OF_ITEM = Regex("\\b(from|dated|since|for|until|till|before|after|by)$", RegexOption.IGNORE_CASE)

        /** Words that tie a date to the task also with "on" between them: "the rego due (on) <date>", "the voucher expiring (on) <date>". */
        private const val DUE_WORDS = "dated|due|ending|expiring|expires"

        /** Words that make a date part of the task (#2826): "move the dentist to <date>", "the photos of <date>". */
        private const val TASK_WORDS = "from|since|to|about|of|regarding|between|ends|starting|starts|beginning|begins|closing|closes|finishing|finishes|$DUE_WORDS"

        /** Every word that can join a date to the words before it. "Before", "for" and "around" can also say when it rings. */
        const val JOINING_WORDS = "$TASK_WORDS|for|until|till|before|after|by|around"
        private val JOINING_AT_END = Regex("\\b($JOINING_WORDS)$", RegexOption.IGNORE_CASE)
        private val DUE_AT_END = Regex("\\b($DUE_WORDS)$", RegexOption.IGNORE_CASE)
        private val ON_AT_END = Regex("\\bon\\s*$", RegexOption.IGNORE_CASE)

        /**
         * The word that joins the date after [before] to a title that was cut to [item], or null when the date stands on its own. "Drop by on
         * <date>" and "log in on <date>" have a date of their own.
         */
        fun joiningWord(item: String, before: String): String? =
            (if (ON_AT_END.containsMatchIn(before)) DUE_AT_END else JOINING_AT_END).find(item.trim())?.groupValues?.get(1)?.lowercase()
                // "On the 20th that the rent is due": the word is not beside the date.
                ?.takeIf { before.replace(ON_AT_END, "").trimEnd().endsWith(" $it", ignoreCase = true) }

        private val UNTIL_AT_END = Regex("\\b(?:(?:un)?till?|(?:up|through) to)(?: the)? $", RegexOption.IGNORE_CASE)

        /** "At 5pm remind me to …". Not "good morning, remind me to …" or "one more thing, remind me to …". */
        private val CLOCK_BEFORE_REQUEST = Regex(
            "\\b\\d{1,2}(?:[:.]\\d{2})? ?[ap]\\.?m\\b|" +
                "\\b(?:at|by) (?:\\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|half|quarter|noon|midday|midnight)\\b(?! [a-z]+s\\b)",
            RegexOption.IGNORE_CASE,
        )

        /** Not the "to" of "ten to nine". */
        val TASK_START = Regex(
            " (?:to(?! (?:\\d|one\\b|two\\b|three\\b|four\\b|five\\b|six\\b|seven\\b|eight\\b|nine\\b|ten\\b|eleven\\b|twelve\\b))|about|that) ",
            RegexOption.IGNORE_CASE,
        )

        /** A day or a wait that a reminder is set with: "tonight", "tomorrow", "in 20 minutes". */
        private val OWN_DAY = Regex(
            "\\b(?:today|tonight|tomorrow|tomoz|tmrw|this (?:morning|arvo|afternoon|evening))\\b(?!['\u2019])|" +
                "\\bin (?:about )?(?:\\d+|an?|half an?|[a-z]+)(?: (?:few|couple(?: of)?|half))?[ -](?:sec|second|min|minute|hour|hr|day|week|month)s?\\b",
            RegexOption.IGNORE_CASE,
        )

        /**
         * True when the date at [range] is not when the reminder or alarm rings (#3322): it is the end ("until 5 January 2027"), the
         * message has a day or a wait of its own, or a time comes before the task that has the date ("at 5pm to confirm the booking on …").
         */
        fun isNotTheDay(message: String, range: IntRange): Boolean {
            val before = message.substring(0, range.first)
            if (UNTIL_AT_END.containsMatchIn(before) || OWN_DAY.containsMatchIn(message.replaceRange(range, "|"))) return true
            val head = SET_WITH.find(before) ?: return false
            val task = TASK_START.find(before, head.range.last + 1) ?: return false
            return CLOCK_BEFORE_REQUEST.containsMatchIn(before.substring(0, head.range.first)) ||
                LEADING_TIME.containsMatchIn(before.substring(head.range.last + 1, task.range.first))
        }

        /** [message] without the dates that are not the day asked for ([isNotTheDay]). */
        fun withoutTaskDates(message: String, today: LocalDate): String =
            CalendarSlotExtractor.datesWithYear(message, today).filter { isNotTheDay(message, it.range) }
                .foldRight(message) { date, text -> text.replaceRange(date.range, " ") }

        /** [message] with a word in place of "the day after tomorrow" that no pattern reads as a day, and the words it stands for. */
        fun hidden(message: String): Pair<String, String>? = DAYS_AHEAD.find(message)?.let { message.replaceRange(it.range, HIDDEN) to it.value }
        const val HIDDEN = "overmorrow"

        /** [message] without the words that [dates] reads as a day (#3394). */
        fun withoutDays(message: String): String = DAY.replace(TE_REO_DAY.replace(message, " "), " ")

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
