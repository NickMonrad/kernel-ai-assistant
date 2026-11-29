package com.kernel.ai.core.datetime

import java.util.Locale

/** Settings > Date & time: how times are shown. [FOLLOW_PHONE] uses the system 12/24-hour setting. */
enum class TimeFormatChoice { FOLLOW_PHONE, TWELVE_HOUR, TWENTY_FOUR_HOUR }

/**
 * Settings > Date & time: how dates are shown. [FOLLOW_PHONE] uses the locale's order. There is no manual month-first
 * option: US users get month-first dates through [FOLLOW_PHONE].
 */
enum class DateFormatChoice { FOLLOW_PHONE, DAY_MONTH_YEAR, DAY_SLASH_MONTH_SLASH_YEAR, YEAR_MONTH_DAY }

/** The stored user choice. Both fields default to following the phone. */
data class DateTimeChoice(
    val time: TimeFormatChoice = TimeFormatChoice.FOLLOW_PHONE,
    val date: DateFormatChoice = DateFormatChoice.FOLLOW_PHONE,
)

/** [DateTimeChoice] resolved against the phone: what the formatter actually does. */
data class DateTimeStyle(
    val twentyFourHour: Boolean,
    val date: DateFormatChoice,
    val locale: Locale,
) {
    companion object {
        fun resolve(choice: DateTimeChoice, phone24Hour: Boolean, locale: Locale): DateTimeStyle = DateTimeStyle(
            twentyFourHour = when (choice.time) {
                TimeFormatChoice.FOLLOW_PHONE -> phone24Hour
                TimeFormatChoice.TWELVE_HOUR -> false
                TimeFormatChoice.TWENTY_FOUR_HOUR -> true
            },
            date = choice.date,
            locale = locale,
        )
    }
}
