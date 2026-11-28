package com.kernel.ai.core.datetime

import android.content.Context
import android.text.format.DateFormat
import java.util.Locale

/**
 * Process-wide snapshot of the Date & time setting, for call sites without DI (speech frontends, skill helpers,
 * notification text). [DateTimeSettingsRepository] keeps it in step with DataStore; before it starts, the choice is
 * [DateTimeChoice] defaults (follow the phone).
 */
object DateTimeDisplaySettings {
    @Volatile private var choice: DateTimeChoice = DateTimeChoice()
    @Volatile private var phoneContext: Context? = null

    fun current(): DateTimeStyle = DateTimeStyle.resolve(
        choice = choice,
        phone24Hour = phoneContext?.let { DateFormat.is24HourFormat(it) } ?: false,
        locale = Locale.getDefault(),
    )

    internal fun attach(context: Context) {
        phoneContext = context.applicationContext
    }

    internal fun update(value: DateTimeChoice) {
        choice = value
    }
}
