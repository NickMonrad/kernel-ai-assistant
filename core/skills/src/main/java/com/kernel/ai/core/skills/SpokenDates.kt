package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.CalendarSlotExtractor
import com.kernel.ai.core.skills.intent.CalendarSlotExtractor.Companion.FullDate
import com.kernel.ai.core.skills.intent.SpokenDayOrdinals
import com.kernel.ai.core.skills.natives.nextDayOfMonth
import com.kernel.ai.core.skills.natives.resolveRecurringDate
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

/**
 * The dates in a sentence or an answer (#2826): "1 March 2027" (#3322), and without a year "5 March", "March 5", "the 5th of March",
 * "1/3" (the day comes first) and "the 20th". A date without a year is the next such date, today included.
 */
internal object SpokenDates {

    private const val WEEKDAY = "(?:mon(?:day)?|tue(?:s(?:day)?)?|wed(?:s|nesday)?|thu(?:rs(?:day)?)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?)"
    private const val MONTH =
        "(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"
    private const val ORDINAL = "(?:\\d{1,2}(?:st|nd|rd|th)|${SpokenDayOrdinals.PATTERN})"
    private const val DAY = "($ORDINAL|\\d{1,2})"

    /** "At 5 March" is not here: the 5 after "at" is an hour. */
    private val DAY_MONTH = Regex("(?<!\\bat |\\bpast |[\\d:./-])\\b(?:the\\s+)?$DAY\\s+(?:of\\s+)?$MONTH\\b", RegexOption.IGNORE_CASE)

    /** Not "March 5pm" or "March 5:30". */
    private val MONTH_DAY = Regex("\\b$MONTH\\s+(?:the\\s+)?$DAY\\b(?![:.]\\d|\\s*[ap]\\.?m\\b|\\s*o['\u2019]?clock)", RegexOption.IGNORE_CASE)

    /** What stands before "1/3" or "the 20th" when it is a day. "1/2 a tablet", "3/4 cup" and "the 3rd floor" have a different place. */
    private const val BEFORE = "(?:\\b(?:on|${RequestedDay.JOINING_WORDS}|$WEEKDAY,?)|\\d\\s?[ap]\\.?m\\.?,?|^)\\s*"
    private val DAY_ONLY = Regex("$BEFORE\\b(the\\s+($ORDINAL)(?:\\s+(?:of\\s+)?(the|this|every|each|next)\\s+month)?)\\b", RegexOption.IGNORE_CASE)
    private val IN_DIGITS = Regex("$BEFORE(?<![\\d/])((?!24/7)(\\d{1,2})/(\\d{1,2}))(?![\\d/-]|\\.\\d)", RegexOption.IGNORE_CASE)

    private val WEEKDAY_BEFORE = Regex("\\b(?:(?:this|next)\\s+)?($WEEKDAY),?\\s+$", RegexOption.IGNORE_CASE)
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

    /** The dates in [input] in the order said. When one has a year, only those with a year are read, as before #2826. */
    fun find(input: String, today: LocalDate): List<FullDate> =
        CalendarSlotExtractor.datesWithYear(input, today).ifEmpty { withoutYear(input, today) }

    /** The dates in [input] without a year. The text is the day and month ("5 March") or the day ("20th"), as the actions read it. */
    fun withoutYear(input: String, today: LocalDate): List<FullDate> {
        val dayMonth = DAY_MONTH.findAll(input).map { dayAndMonth(input, it.range, it.groupValues[1], it.groupValues[2], today) }
        val monthDay = MONTH_DAY.findAll(input).map { dayAndMonth(input, it.range, it.groupValues[2], it.groupValues[1], today) }
        val dayOnly = DAY_ONLY.findAll(input).map { match ->
            val day = dayOf(match.groupValues[2])
            // "The 20th of the month" and "of every month" are the next 20th. "Of next month" is not always the next one.
            if (match.groupValues[3].equals("next", ignoreCase = true)) {
                val month = YearMonth.from(today).plusMonths(1)
                return@map date(input, match.groups[1]!!.range, day, "$day ${monthName(month.monthValue)}") { month.atDay(day) }
            }
            date(input, match.groups[1]!!.range, day, QuickIntentRouter.ordinalOf(day)) { nextDayOfMonth(day, today) }
        }
        val inDigits = IN_DIGITS.findAll(input).map { match ->
            val (day, month) = match.groupValues[2].toInt() to match.groupValues[3].toInt()
            val text = if (month in 1..12) "$day ${monthName(month)}" else match.groupValues[1]
            date(input, match.groups[1]!!.range, day, text) { resolveRecurringDate(month, day, today) }
        }
        // "5 March 6" is "5 March", and "the 5th of March" is not also "the 5th".
        val all = (dayMonth + monthDay + dayOnly + inDigits).filterNotNull().sortedWith(compareBy({ it.range.first }, { -it.range.last })).toList()
        return all.filterIndexed { i, date -> all.take(i).none { it.range.last >= date.range.first } }
    }

    private fun dayAndMonth(input: String, range: IntRange, day: String, month: String, today: LocalDate): FullDate? {
        val number = MONTHS.indexOf(month.take(3).lowercase()) + 1
        return date(input, range, dayOf(day), "${dayOf(day)} ${monthName(number)}") { resolveRecurringDate(number, dayOf(day), today) }
    }

    private fun date(input: String, range: IntRange, day: Int, text: String, read: () -> LocalDate?): FullDate? {
        if (day !in 1..31) return null
        val weekday = WEEKDAY_BEFORE.find(input.substring(0, range.first))
        val date = try { read() } catch (_: DateTimeException) { null }
        return FullDate((weekday?.range?.first ?: range.first)..range.last, text, date, weekday?.let { fullName(it.groupValues[1]) })
    }

    private fun dayOf(said: String): Int = SpokenDayOrdinals.dayDigits(said).takeWhile(Char::isDigit).toInt()

    private fun monthName(month: Int): String = Month.of(month).getDisplayName(TextStyle.FULL, Locale.ENGLISH)

    private fun fullName(weekday: String): String =
        DayOfWeek.entries.first { it.name.startsWith(weekday.take(3), ignoreCase = true) }.name.lowercase()
}
