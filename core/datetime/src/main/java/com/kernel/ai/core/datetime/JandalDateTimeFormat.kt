package com.kernel.ai.core.datetime

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The one formatter for on-screen times and dates (#2202). Pure: every input is explicit, so the same [DateTimeStyle]
 * always gives the same text. Call sites read the current style through [DateTimeDisplaySettings].
 *
 * Output examples (en-NZ, 3 Dec 2026, 19:30):
 * - Time: 12-hour "7:30 pm" / 24-hour "19:30" (zero padded). Digits are always ASCII.
 * - Date: "3 Dec 2026" (Day month year), "03/12/2026" (Day/month/year), "2026-12-03" (Year-month-day). Follow phone uses the locale's own pattern.
 * - Weekday: "Thu 3 Dec 2026"; with a time, "Thu 3 Dec 2026 at 7:30 pm".
 * - Day and month without a year: "3 Dec", "03/12". The month is always a name or a zero-padded day/month pair, never
 *   a bare "12-03". Follow phone uses the locale's order without the year: "Dec 3" (en-US), day first in en-NZ.
 * - Model-facing dates: [formatModelDate] is always ISO "2026-12-03", whatever the setting.
 */
object JandalDateTimeFormat {
    private val english = Locale.ENGLISH

    // A year token with the separators around it, taken out of a localised medium date pattern: "MMM d, y" → "MMM d",
    // "d/MM/y" → "d/MM" (the slash before the year must go too, or the result ends in "/").
    private val yearToken = Regex("""[\s,/.\-]*y+[\s,/.\-]*""")

    fun formatTime(time: LocalTime, style: DateTimeStyle): String {
        if (style.twentyFourHour) {
            return String.format(Locale.ROOT, "%02d:%02d", time.hour, time.minute)
        }
        val hour12 = if (time.hour % 12 == 0) 12 else time.hour % 12
        val meridiem = if (time.hour < 12) "am" else "pm"
        return String.format(Locale.ROOT, "%d:%02d %s", hour12, time.minute, meridiem)
    }

    fun formatDate(date: LocalDate, style: DateTimeStyle): String = when (style.date) {
        DateFormatChoice.FOLLOW_PHONE -> date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(style.locale))
        DateFormatChoice.DAY_MONTH_YEAR -> date.format(DateTimeFormatter.ofPattern("d MMM yyyy", english))
        DateFormatChoice.DAY_SLASH_MONTH_SLASH_YEAR -> date.format(DateTimeFormatter.ofPattern("dd/MM/yyyy", english))
        DateFormatChoice.YEAR_MONTH_DAY -> date.format(DateTimeFormatter.ofPattern("yyyy-MM-dd", english))
    }

    /** Day and month with no year, for yearly dates such as birthdays and forecast days. */
    fun formatDayMonth(date: LocalDate, style: DateTimeStyle): String = when (style.date) {
        DateFormatChoice.FOLLOW_PHONE -> date.format(DateTimeFormatter.ofPattern(dayMonthPattern(style.locale), style.locale))
        DateFormatChoice.DAY_MONTH_YEAR -> date.format(DateTimeFormatter.ofPattern("d MMM", english))
        DateFormatChoice.DAY_SLASH_MONTH_SLASH_YEAR -> date.format(DateTimeFormatter.ofPattern("dd/MM", english))
        DateFormatChoice.YEAR_MONTH_DAY -> date.format(DateTimeFormatter.ofPattern("d MMM", english))
    }

    fun formatDateWithWeekday(date: LocalDate, style: DateTimeStyle): String =
        "${weekday(date, style)} ${formatDate(date, style)}"

    /** "Thu 3 Dec": a forecast day label. The year is left out because a forecast is always the next few days. */
    fun formatWeekdayDayMonth(date: LocalDate, style: DateTimeStyle): String =
        "${weekday(date, style)} ${formatDayMonth(date, style)}"

    /** "Thu 3 Dec 2026 at 7:30 pm": the weekday, date and time shown together on alarms and schedules. */
    fun formatWeekdayDateAtTime(dateTime: LocalDateTime, style: DateTimeStyle): String =
        "${formatDateWithWeekday(dateTime.toLocalDate(), style)} at ${formatTime(dateTime.toLocalTime(), style)}"

    /** Dates the model reads: always ISO, so the Date & time setting cannot make them ambiguous (#2202). */
    fun formatModelDate(date: LocalDate): String = date.format(DateTimeFormatter.ISO_LOCAL_DATE)

    private fun weekday(date: LocalDate, style: DateTimeStyle): String =
        date.format(DateTimeFormatter.ofPattern("EEE", style.locale))

    /** The locale's medium date pattern with its year removed: "d MMM y" → "d MMM" (en-NZ), "MMM d, y" → "MMM d" (en-US). */
    private fun dayMonthPattern(locale: Locale): String {
        val medium = DateTimeFormatterBuilder.getLocalizedDateTimePattern(FormatStyle.MEDIUM, null, IsoChronology.INSTANCE, locale)
        return medium.replace(yearToken, " ").trim()
    }
}
