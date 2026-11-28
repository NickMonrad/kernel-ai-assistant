package com.kernel.ai.core.datetime

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val Context.dateTimeDataStore by preferencesDataStore(name = "date_time_preferences")

/**
 * Stores Settings > Date & time in DataStore and mirrors it into [DateTimeDisplaySettings]. Inject it once at app start
 * so the snapshot is primed before the first formatted string.
 */
@Singleton
class DateTimeSettingsRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
    context: Context,
    scope: CoroutineScope,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        dataStore = context.dateTimeDataStore,
        context = context,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    )

    private val timeKey = stringPreferencesKey("time_format")
    private val dateKey = stringPreferencesKey("date_format")

    val choice: Flow<DateTimeChoice> = dataStore.data
        .catch { error ->
            if (error !is IOException) throw error
            emit(emptyPreferences())
        }
        .map { prefs ->
            DateTimeChoice(
                time = enumOrDefault(prefs[timeKey], TimeFormatChoice.FOLLOW_PHONE),
                date = enumOrDefault(prefs[dateKey], DateFormatChoice.FOLLOW_PHONE),
            )
        }

    // Declared after [choice]: property initialisers and init blocks run in declaration order.
    init {
        DateTimeDisplaySettings.attach(context)
        scope.launch { choice.distinctUntilChanged().collect { DateTimeDisplaySettings.update(it) } }
    }

    suspend fun setTimeFormat(value: TimeFormatChoice) {
        dataStore.edit { it[timeKey] = value.name }
    }

    suspend fun setDateFormat(value: DateFormatChoice) {
        dataStore.edit { it[dateKey] = value.name }
    }

    private inline fun <reified E : Enum<E>> enumOrDefault(stored: String?, default: E): E =
        enumValues<E>().firstOrNull { it.name == stored } ?: default
}
