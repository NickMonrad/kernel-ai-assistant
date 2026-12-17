package com.kernel.ai.core.skills.natives

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** NZ public holidays that the date questions answer offline (#2447). */
internal enum class NzPublicHoliday(val spokenName: String) {
    KINGS_BIRTHDAY("King's Birthday"),
    LABOUR_DAY("Labour Day"),
    MATARIKI("Matariki"),
}

internal sealed interface NzHolidayAnswer {
    data class Date(val date: LocalDate) : NzHolidayAnswer

    /** The holiday has no set date for [year]. Only Matariki can be unset: its dates come from a table. */
    data class NotSet(val holiday: NzPublicHoliday, val year: Int) : NzHolidayAnswer
}

/**
 * Offline date rules for the NZ public holidays (#2447).
 *
 * - King's Birthday: the first Monday in June.
 * - Labour Day: the fourth Monday in October.
 * - Matariki: set by law for each year, not computed. The dates come from the table in Schedule 1 of the
 *   Te Kāhui o Matariki Public Holiday Act 2022. A year outside the table has no set date yet.
 */
internal object NzPublicHolidays {

    private fun d(year: Int, month: Int, day: Int): LocalDate = LocalDate.of(year, month, day)

    private val matarikiByYear: Map<Int, LocalDate> = listOf(
        d(2022, 6, 24), d(2023, 7, 14), d(2024, 6, 28), d(2025, 6, 20), d(2026, 7, 10),
        d(2027, 6, 25), d(2028, 7, 14), d(2029, 7, 6), d(2030, 6, 21), d(2031, 7, 11),
        d(2032, 7, 2), d(2033, 6, 24), d(2034, 7, 7), d(2035, 6, 29), d(2036, 7, 18),
        d(2037, 7, 10), d(2038, 6, 25), d(2039, 7, 15), d(2040, 7, 6), d(2041, 7, 19),
        d(2042, 7, 11), d(2043, 7, 3), d(2044, 6, 24), d(2045, 7, 7), d(2046, 6, 29),
        d(2047, 7, 19), d(2048, 7, 3), d(2049, 6, 25), d(2050, 7, 15), d(2051, 6, 30),
        d(2052, 6, 21),
    ).associateBy { it.year }

    /** The date of [holiday] in [year], or null when the year has no set date. */
    fun dateIn(holiday: NzPublicHoliday, year: Int): LocalDate? = when (holiday) {
        NzPublicHoliday.KINGS_BIRTHDAY -> nthWeekdayOfMonth(year, Month.JUNE, DayOfWeek.MONDAY, 1)
        NzPublicHoliday.LABOUR_DAY -> nthWeekdayOfMonth(year, Month.OCTOBER, DayOfWeek.MONDAY, 4)
        NzPublicHoliday.MATARIKI -> matarikiByYear[year]
    }

    /** The holiday a user's phrase names, or null. Apostrophes, a leading "the" and case are ignored. */
    fun nameOf(text: String): NzPublicHoliday? {
        val normalized = text.lowercase(Locale.ENGLISH)
            .replace(Regex("[‘’'`]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .removePrefix("the ")
            .trim()
        return when (normalized) {
            "kings birthday", "king birthday", "queens birthday", "queen birthday" -> NzPublicHoliday.KINGS_BIRTHDAY
            "labour day", "labor day" -> NzPublicHoliday.LABOUR_DAY
            "matariki", "matariki day" -> NzPublicHoliday.MATARIKI
            else -> null
        }
    }

    /**
     * True for a king's or queen's birthday. A royal birthday is never a calendar birthday, so it must not reach the
     * Android Calendar lookup.
     */
    fun isRoyalBirthday(text: String): Boolean =
        ROYAL_BIRTHDAY.containsMatchIn(text)

    private val ROYAL_BIRTHDAY =
        Regex("""^\s*(?:the\s+)?(?:king|queen)(?:['’]s|s)?\s+birthday\s*$""", RegexOption.IGNORE_CASE)
    private val TRAILING_YEAR = Regex("""^(.+?)\s+(?:in\s+)?(\d{4})$""")
    private val TRAILING_PUNCTUATION = Regex("""[?.!]+$""")

    /**
     * Answers a holiday question.
     *
     * [yearWord] is "this" or "next" (from "this year" / "next year"). A year written after the name ("Matariki 2027")
     * is read the same way. With no year, the next occurrence is returned, or the last one when [preferPast].
     * Returns null when [text] names no NZ public holiday.
     */
    fun answer(text: String, yearWord: String?, today: LocalDate, preferPast: Boolean): NzHolidayAnswer? {
        val trimmed = text.trim().replace(TRAILING_PUNCTUATION, "").trim()
        val trailing = TRAILING_YEAR.matchEntire(trimmed)
        val holiday = nameOf(trailing?.groupValues?.get(1) ?: trimmed) ?: return null
        val explicitYear = trailing?.groupValues?.get(2)?.toInt()
            ?: when (yearWord?.lowercase(Locale.ENGLISH)) {
                "this" -> today.year
                "next" -> today.year + 1
                else -> null
            }
        if (explicitYear != null) return dateOrNotSet(holiday, explicitYear)

        val thisYear = dateIn(holiday, today.year) ?: return dateOrNotSet(holiday, today.year)
        val year = if (preferPast) {
            if (!thisYear.isAfter(today)) today.year else today.year - 1
        } else {
            if (!thisYear.isBefore(today)) today.year else today.year + 1
        }
        return dateOrNotSet(holiday, year)
    }

    private fun dateOrNotSet(holiday: NzPublicHoliday, year: Int): NzHolidayAnswer =
        dateIn(holiday, year)?.let { NzHolidayAnswer.Date(it) } ?: NzHolidayAnswer.NotSet(holiday, year)

    private fun nthWeekdayOfMonth(year: Int, month: Month, dow: DayOfWeek, n: Int): LocalDate =
        LocalDate.of(year, month, 1)
            .with(TemporalAdjusters.nextOrSame(dow))
            .plusWeeks((n - 1).toLong())
}
