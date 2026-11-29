package com.kernel.ai.core.datetime

import java.util.Locale

/**
 * Process-wide snapshot of the Date & time setting, for call sites without DI (speech frontends, skill helpers,
 * notification text). [DateTimeSettingsRepository] keeps it in step with DataStore; before it starts, the choice is
 * [DateTimeChoice] defaults (follow the phone). Code that can run before the repository has started reads it through
 * [DateTimeSettingsRepository.currentStyle] instead.
 */
object DateTimeDisplaySettings {
    @Volatile private var choice: DateTimeChoice = DateTimeChoice()
    @Volatile private var phone24Hour: () -> Boolean = { false }

    fun current(): DateTimeStyle = DateTimeStyle.resolve(
        choice = choice,
        phone24Hour = phone24Hour(),
        locale = Locale.getDefault(),
    )

    internal fun attachPhoneClock(is24Hour: () -> Boolean) {
        phone24Hour = is24Hour
    }

    internal fun update(value: DateTimeChoice) {
        choice = value
    }
}
