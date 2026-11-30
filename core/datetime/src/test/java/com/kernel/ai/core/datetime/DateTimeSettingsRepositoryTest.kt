package com.kernel.ai.core.datetime

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.nio.file.Path
import java.util.Locale
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class DateTimeSettingsRepositoryTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun current_style_reads_the_saved_choice_from_datastore() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            dir.resolve("date_time.preferences_pb").toFile()
        }
        val repository = DateTimeSettingsRepository(store, phone24Hour = { false }, scope = backgroundScope)
        repository.setTimeFormat(TimeFormatChoice.TWENTY_FOUR_HOUR)
        repository.setDateFormat(DateFormatChoice.DAY_SLASH_MONTH_SLASH_YEAR)

        val style = repository.currentStyle(Locale.forLanguageTag("en-NZ"))

        assertEquals(true, style.twentyFourHour)
        assertEquals(DateFormatChoice.DAY_SLASH_MONTH_SLASH_YEAR, style.date)
    }

    @Test
    fun current_style_follows_the_phone_clock_only_for_follow_phone() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            dir.resolve("follow.preferences_pb").toFile()
        }
        val repository = DateTimeSettingsRepository(store, phone24Hour = { true }, scope = backgroundScope)

        assertEquals(true, repository.currentStyle(Locale.forLanguageTag("en-NZ")).twentyFourHour)

        repository.setTimeFormat(TimeFormatChoice.TWELVE_HOUR)
        assertEquals(false, repository.currentStyle(Locale.forLanguageTag("en-NZ")).twentyFourHour)
    }
}
