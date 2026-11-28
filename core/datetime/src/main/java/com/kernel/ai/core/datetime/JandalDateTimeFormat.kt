package com.kernel.ai.core.datetime

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The one formatter for on-screen times and dates (#2202). Pure: every input is explicit, so the same [DateTimeStyle]
 * always gives the same text. Call sites read the current style through [DateTimeDisplaySettings].
 *
 * Output examples (en-NZ, 3 Dec 2026, 19:30):
 * - Time: 12-hour "7:30 pm" / 24-hour "19:30" (zero padded). Digits are always ASCII.
 * - Date: "3 Dec 2026" (Follow phone and Day month year), "03/12/2026" (Day/month/year), "2026-12-03" (Year-month-day).
 * - Weekday: "Thu 3 Dec 2026"; with a time, "Thu 3 Dec 2026 at 7:30 pm".
 * - Day and month without a year: "3 Dec", "03/12", "12-03"; Follow phone reads "Dec 3" in US locales.
 */
object JandalDateTimeFormat {
    private val english = Locale.ENGLISH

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

    /** Day and month with no year, for yearly dates such as birthdays. Follow phone is month first only for en-US. */
    fun formatDayMonth(date: LocalDate, style: DateTimeStyle): String = when (style.date) {
        DateFormatChoice.FOLLOW_PHONE -> {
            val pattern = if (style.locale.country == "US") "MMM d" else "d MMM"
            date.format(DateTimeFormatter.ofPattern(pattern, style.locale))
        }
        DateFormatChoice.DAY_MONTH_YEAR -> date.format(DateTimeFormatter.ofPattern("d MMM", english))
        DateFormatChoice.DAY_SLASH_MONTH_SLASH_YEAR -> date.format(DateTimeFormatter.ofPattern("dd/MM", english))
        DateFormatChoice.YEAR_MONTH_DAY -> date.format(DateTimeFormatter.ofPattern("MM-dd", english))
    }

    fun formatDateWithWeekday(date: LocalDate, style: DateTimeStyle): String {
        val weekday = date.format(DateTimeFormatter.ofPattern("EEE", style.locale))
        return "$weekday ${formatDate(date, style)}"
    }

    /** "Thu 3 Dec 2026 at 7:30 pm": the weekday, date and time shown together on alarms and schedules. */
    fun formatWeekdayDateAtTime(dateTime: LocalDateTime, style: DateTimeStyle): String =
        "${formatDateWithWeekday(dateTime.toLocalDate(), style)} at ${formatTime(dateTime.toLocalTime(), style)}"
}
