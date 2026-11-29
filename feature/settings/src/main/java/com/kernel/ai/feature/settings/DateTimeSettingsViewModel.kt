package com.kernel.ai.feature.settings

import android.content.Context
import android.text.format.DateFormat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kernel.ai.core.datetime.DateFormatChoice
import com.kernel.ai.core.datetime.DateTimeChoice
import com.kernel.ai.core.datetime.DateTimeSettingsRepository
import com.kernel.ai.core.datetime.DateTimeStyle
import com.kernel.ai.core.datetime.JandalDateTimeFormat
import com.kernel.ai.core.datetime.TimeFormatChoice
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Fixed sample time shown on every Date & time option and in the Settings row. Formatted, never typed. */
internal val DATE_TIME_SAMPLE_TIME: LocalTime = LocalTime.of(19, 30)

/** Fixed sample date shown on every Date & time option and in the Settings row. Formatted, never typed. */
internal val DATE_TIME_SAMPLE_DATE: LocalDate = LocalDate.of(2026, 12, 3)

data class DateTimeSettingsUiState(
    val choice: DateTimeChoice,
    val style: DateTimeStyle,
)

@HiltViewModel
class DateTimeSettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: DateTimeSettingsRepository,
) : ViewModel() {

    val uiState: StateFlow<DateTimeSettingsUiState> = repository.choice
        .map { choice -> DateTimeSettingsUiState(choice = choice, style = styleFor(choice)) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = DateTimeSettingsUiState(choice = DateTimeChoice(), style = styleFor(DateTimeChoice())),
        )

    /** The style [choice] resolves to on this phone; used for the per-option samples. */
    fun styleFor(choice: DateTimeChoice): DateTimeStyle = DateTimeStyle.resolve(
        choice = choice,
        phone24Hour = DateFormat.is24HourFormat(context),
        locale = Locale.getDefault(),
    )

    fun setTimeFormat(value: TimeFormatChoice) {
        viewModelScope.launch { repository.setTimeFormat(value) }
    }

    fun setDateFormat(value: DateFormatChoice) {
        viewModelScope.launch { repository.setDateFormat(value) }
    }
}

internal fun timeFormatLabel(choice: TimeFormatChoice): String = when (choice) {
    TimeFormatChoice.FOLLOW_PHONE -> "Follow phone"
    TimeFormatChoice.TWELVE_HOUR -> "12-hour"
    TimeFormatChoice.TWENTY_FOUR_HOUR -> "24-hour"
}

internal fun dateFormatLabel(choice: DateFormatChoice): String = when (choice) {
    DateFormatChoice.FOLLOW_PHONE -> "Follow phone"
    DateFormatChoice.DAY_MONTH_YEAR -> "Day month year"
    DateFormatChoice.DAY_SLASH_MONTH_SLASH_YEAR -> "Day/month/year"
    DateFormatChoice.YEAR_MONTH_DAY -> "Year-month-day"
}

/** Second line of the Settings row: "Follow phone time, Follow phone date · 7:30 pm · 3 Dec 2026". */
internal fun dateTimeSettingsSummary(state: DateTimeSettingsUiState): String =
    listOf(
        "${timeFormatLabel(state.choice.time)} time, ${dateFormatLabel(state.choice.date)} date",
        JandalDateTimeFormat.formatTime(DATE_TIME_SAMPLE_TIME, state.style),
        JandalDateTimeFormat.formatDate(DATE_TIME_SAMPLE_DATE, state.style),
    ).joinToString(" · ")
