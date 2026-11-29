package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.datetime.DateFormatChoice
import com.kernel.ai.core.datetime.DateTimeChoice
import com.kernel.ai.core.datetime.DateTimeStyle
import com.kernel.ai.core.datetime.TimeFormatChoice
import java.util.Locale
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class GetWeatherForecastLabelTest {
    @BeforeEach
    fun installJvmDatePatterns() = JvmDatePatterns.install()

    @AfterEach
    fun restoreAndroidDatePatterns() = JvmDatePatterns.restore()

    private val nz = Locale.forLanguageTag("en-NZ")

    private fun style(date: DateFormatChoice, locale: Locale = nz) =
        DateTimeStyle.resolve(DateTimeChoice(TimeFormatChoice.FOLLOW_PHONE, date), phone24Hour = false, locale = locale)

    @Test
    fun forecast_day_label_is_weekday_and_day_month_without_the_year() {
        assertEquals("Mon 1 Jun", formatForecastDate("2026-06-01", style(DateFormatChoice.DAY_MONTH_YEAR)))
    }

    @Test
    fun forecast_day_label_follows_the_chosen_day_month_order() {
        assertEquals("Mon 01/06", formatForecastDate("2026-06-01", style(DateFormatChoice.DAY_SLASH_MONTH_SLASH_YEAR)))
    }
}
