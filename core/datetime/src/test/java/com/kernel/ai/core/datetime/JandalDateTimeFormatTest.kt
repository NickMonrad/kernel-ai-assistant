package com.kernel.ai.core.datetime

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class JandalDateTimeFormatTest {
    private val nz = Locale.forLanguageTag("en-NZ")
    private val us = Locale.forLanguageTag("en-US")
    private val thursdayThe3rdOfDecember = LocalDate.of(2026, 12, 3)

    // Android's getBestDateTimePattern for each skeleton, as CLDR gives it. These JVM tests cannot call the Android
    // lookup, so they inject this table. Real platform data is not exercised here.
    private val cldrPatterns = mapOf(
        "en-NZ" to mapOf("dMMMy" to "d MMM y", "dMMM" to "d MMM", "EEEdMMMy" to "EEE d MMM y", "EEEdMMM" to "EEE d MMM"),
        "en-US" to mapOf("dMMMy" to "MMM d, y", "dMMM" to "MMM d", "EEEdMMMy" to "EEE, MMM d, y", "EEEdMMM" to "EEE, MMM d"),
        "en-GB" to mapOf("dMMMy" to "d MMM y", "dMMM" to "d MMM", "EEEdMMMy" to "EEE d MMM y", "EEEdMMM" to "EEE d MMM"),
    )

    @BeforeEach
    fun injectCldrPatterns() {
        JandalDateTimeFormat.datePatterns = DatePatternLookup { locale, skeleton ->
            cldrPatterns.getValue(locale.toLanguageTag()).getValue(skeleton)
        }
    }

    @AfterEach
    fun restoreAndroidPatterns() {
        JandalDateTimeFormat.datePatterns = AndroidDatePatternLookup
    }

    private fun style(
        time: TimeFormatChoice,
        date: DateFormatChoice,
        phone24Hour: Boolean = false,
        locale: Locale = nz,
    ) = DateTimeStyle.resolve(DateTimeChoice(time, date), phone24Hour, locale)

    private fun time(hhmm: String, time: TimeFormatChoice, phone24Hour: Boolean = false): String {
        val parsed = LocalTime.parse(hhmm)
        return JandalDateTimeFormat.formatTime(parsed, style(time, DateFormatChoice.FOLLOW_PHONE, phone24Hour))
    }

    // ── Time: 12-hour, lower-case am/pm ───────────────────────────────────────

    @Test
    fun `12-hour evening time reads as 7 30 pm`() {
        assertEquals("7:30 pm", time("19:30", TimeFormatChoice.TWELVE_HOUR))
    }

    @Test
    fun `12-hour morning time keeps a padded minute`() {
        assertEquals("7:05 am", time("07:05", TimeFormatChoice.TWELVE_HOUR))
    }

    @Test
    fun `12-hour midnight and noon are 12 with am and pm`() {
        assertEquals("12:00 am", time("00:00", TimeFormatChoice.TWELVE_HOUR))
        assertEquals("12:00 pm", time("12:00", TimeFormatChoice.TWELVE_HOUR))
    }

    @Test
    fun `12-hour formatting ignores the phone clock`() {
        assertEquals("7:30 pm", time("19:30", TimeFormatChoice.TWELVE_HOUR, phone24Hour = true))
    }

    // ── Time: 24-hour ─────────────────────────────────────────────────────────

    @Test
    fun `24-hour time is zero padded`() {
        assertEquals("19:30", time("19:30", TimeFormatChoice.TWENTY_FOUR_HOUR))
        assertEquals("07:05", time("07:05", TimeFormatChoice.TWENTY_FOUR_HOUR))
        assertEquals("00:00", time("00:00", TimeFormatChoice.TWENTY_FOUR_HOUR))
    }

    @Test
    fun `24-hour formatting ignores the phone clock`() {
        assertEquals("19:30", time("19:30", TimeFormatChoice.TWENTY_FOUR_HOUR, phone24Hour = false))
    }

    // ── Time: follow the phone ────────────────────────────────────────────────

    @Test
    fun `follow phone uses 24-hour when the phone is set to 24-hour`() {
        assertEquals("19:30", time("19:30", TimeFormatChoice.FOLLOW_PHONE, phone24Hour = true))
    }

    @Test
    fun `follow phone uses 12-hour when the phone is set to 12-hour`() {
        assertEquals("7:30 pm", time("19:30", TimeFormatChoice.FOLLOW_PHONE, phone24Hour = false))
    }

    // ── Date: explicit formats ────────────────────────────────────────────────

    private fun date(date: DateFormatChoice, locale: Locale = nz, value: LocalDate = thursdayThe3rdOfDecember): String =
        JandalDateTimeFormat.formatDate(value, style(TimeFormatChoice.FOLLOW_PHONE, date, locale = locale))

    @Test
    fun `day month year reads 3 Dec 2026`() {
        assertEquals("3 Dec 2026", date(DateFormatChoice.DAY_MONTH_YEAR))
    }

    @Test
    fun `day slash month slash year is zero padded and in that order`() {
        assertEquals("03/12/2026", date(DateFormatChoice.DAY_SLASH_MONTH_SLASH_YEAR))
    }

    @Test
    fun `year month day is ISO order`() {
        assertEquals("2026-12-03", date(DateFormatChoice.YEAR_MONTH_DAY))
    }

    @Test
    fun `explicit formats do not change with the locale`() {
        assertEquals("03/12/2026", date(DateFormatChoice.DAY_SLASH_MONTH_SLASH_YEAR, locale = us))
        assertEquals("3 Dec 2026", date(DateFormatChoice.DAY_MONTH_YEAR, locale = us))
    }

    // ── Date: follow the phone locale ─────────────────────────────────────────

    @Test
    fun `follow phone gives day first for en-NZ`() {
        assertEquals("3 Dec 2026", date(DateFormatChoice.FOLLOW_PHONE, locale = nz))
    }

    @Test
    fun `follow phone gives month first for en-US`() {
        assertEquals("Dec 3, 2026", date(DateFormatChoice.FOLLOW_PHONE, locale = us))
    }

    // ── Weekday, date and time together ───────────────────────────────────────

    @Test
    fun `weekday date uses the chosen date format`() {
        val value = thursdayThe3rdOfDecember
        assertEquals("Thu 3 Dec 2026", JandalDateTimeFormat.formatDateWithWeekday(value, style(TimeFormatChoice.FOLLOW_PHONE, DateFormatChoice.DAY_MONTH_YEAR)))
        assertEquals("Thu 03/12/2026", JandalDateTimeFormat.formatDateWithWeekday(value, style(TimeFormatChoice.FOLLOW_PHONE, DateFormatChoice.DAY_SLASH_MONTH_SLASH_YEAR)))
        assertEquals("Thu 2026-12-03", JandalDateTimeFormat.formatDateWithWeekday(value, style(TimeFormatChoice.FOLLOW_PHONE, DateFormatChoice.YEAR_MONTH_DAY)))
        assertEquals("Thu 3 Dec 2026", JandalDateTimeFormat.formatDateWithWeekday(value, style(TimeFormatChoice.FOLLOW_PHONE, DateFormatChoice.FOLLOW_PHONE, locale = nz)))
        assertEquals("Thu, Dec 3, 2026", JandalDateTimeFormat.formatDateWithWeekday(value, style(TimeFormatChoice.FOLLOW_PHONE, DateFormatChoice.FOLLOW_PHONE, locale = us)))
    }

    @Test
    fun `weekday date at time joins the chosen date and time`() {
        val at = LocalDateTime.of(2026, 12, 3, 19, 30)
        assertEquals(
            "Thu 3 Dec 2026 at 7:30 pm",
            JandalDateTimeFormat.formatWeekdayDateAtTime(at, style(TimeFormatChoice.TWELVE_HOUR, DateFormatChoice.DAY_MONTH_YEAR)),
        )
        assertEquals(
            "Thu 03/12/2026 at 19:30",
            JandalDateTimeFormat.formatWeekdayDateAtTime(at, style(TimeFormatChoice.TWENTY_FOUR_HOUR, DateFormatChoice.DAY_SLASH_MONTH_SLASH_YEAR)),
        )
    }

    // ── Day and month with no year (yearly dates such as birthdays) ───────────

    @Test
    fun `day month without a year follows the chosen date format`() {
        val value = thursdayThe3rdOfDecember
        assertEquals("3 Dec", JandalDateTimeFormat.formatDayMonth(value, style(TimeFormatChoice.FOLLOW_PHONE, DateFormatChoice.DAY_MONTH_YEAR)))
        assertEquals("03/12", JandalDateTimeFormat.formatDayMonth(value, style(TimeFormatChoice.FOLLOW_PHONE, DateFormatChoice.DAY_SLASH_MONTH_SLASH_YEAR)))
        assertEquals("3 Dec", JandalDateTimeFormat.formatDayMonth(value, style(TimeFormatChoice.FOLLOW_PHONE, DateFormatChoice.YEAR_MONTH_DAY)))
        assertEquals("3 Dec", JandalDateTimeFormat.formatDayMonth(value, style(TimeFormatChoice.FOLLOW_PHONE, DateFormatChoice.FOLLOW_PHONE, locale = nz)))
        assertEquals("Dec 3", JandalDateTimeFormat.formatDayMonth(value, style(TimeFormatChoice.FOLLOW_PHONE, DateFormatChoice.FOLLOW_PHONE, locale = us)))
    }

    @Test
    fun follow_phone_day_month_takes_the_locale_order_and_drops_the_year() {
        val gb = Locale.forLanguageTag("en-GB")
        assertEquals("3 Dec", JandalDateTimeFormat.formatDayMonth(thursdayThe3rdOfDecember, style(TimeFormatChoice.FOLLOW_PHONE, DateFormatChoice.FOLLOW_PHONE, locale = gb)))
    }

    @Test
    fun forecast_weekday_day_month_drops_the_year() {
        val monday = LocalDate.of(2026, 6, 1)
        assertEquals("Mon 1 Jun", JandalDateTimeFormat.formatWeekdayDayMonth(monday, style(TimeFormatChoice.FOLLOW_PHONE, DateFormatChoice.DAY_MONTH_YEAR)))
        assertEquals("Mon 01/06", JandalDateTimeFormat.formatWeekdayDayMonth(monday, style(TimeFormatChoice.FOLLOW_PHONE, DateFormatChoice.DAY_SLASH_MONTH_SLASH_YEAR)))
        assertEquals("Mon 1 Jun", JandalDateTimeFormat.formatWeekdayDayMonth(monday, style(TimeFormatChoice.FOLLOW_PHONE, DateFormatChoice.YEAR_MONTH_DAY)))
        assertEquals("Mon, Jun 1", JandalDateTimeFormat.formatWeekdayDayMonth(monday, style(TimeFormatChoice.FOLLOW_PHONE, DateFormatChoice.FOLLOW_PHONE, locale = us)))
    }

    // ── Model-facing dates ────────────────────────────────────────────────────

    @Test
    fun model_facing_date_is_unambiguous_iso_whatever_the_setting() {
        assertEquals("2026-12-03", JandalDateTimeFormat.formatModelDate(thursdayThe3rdOfDecember))
    }

    // ── Resolution of the stored choice ───────────────────────────────────────

    @Test
    fun `resolve keeps an explicit time choice and follows the phone only for follow`() {
        assertEquals(false, DateTimeStyle.resolve(DateTimeChoice(TimeFormatChoice.TWELVE_HOUR, DateFormatChoice.FOLLOW_PHONE), phone24Hour = true, locale = nz).twentyFourHour)
        assertEquals(true, DateTimeStyle.resolve(DateTimeChoice(TimeFormatChoice.TWENTY_FOUR_HOUR, DateFormatChoice.FOLLOW_PHONE), phone24Hour = false, locale = nz).twentyFourHour)
        assertEquals(true, DateTimeStyle.resolve(DateTimeChoice(TimeFormatChoice.FOLLOW_PHONE, DateFormatChoice.FOLLOW_PHONE), phone24Hour = true, locale = nz).twentyFourHour)
        assertEquals(false, DateTimeStyle.resolve(DateTimeChoice(TimeFormatChoice.FOLLOW_PHONE, DateFormatChoice.FOLLOW_PHONE), phone24Hour = false, locale = nz).twentyFourHour)
    }

    @Test
    fun `default choice is follow phone for both time and date`() {
        assertEquals(TimeFormatChoice.FOLLOW_PHONE, DateTimeChoice().time)
        assertEquals(DateFormatChoice.FOLLOW_PHONE, DateTimeChoice().date)
    }
}
