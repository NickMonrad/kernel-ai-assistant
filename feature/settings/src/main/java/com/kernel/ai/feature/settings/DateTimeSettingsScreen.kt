package com.kernel.ai.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kernel.ai.core.datetime.DateFormatChoice
import com.kernel.ai.core.datetime.DateTimeChoice
import com.kernel.ai.core.datetime.JandalDateTimeFormat
import com.kernel.ai.core.datetime.TimeFormatChoice

private val TIME_FORMAT_CHOICES = listOf(
    TimeFormatChoice.FOLLOW_PHONE,
    TimeFormatChoice.TWELVE_HOUR,
    TimeFormatChoice.TWENTY_FOUR_HOUR,
)

private val DATE_FORMAT_CHOICES = listOf(
    DateFormatChoice.FOLLOW_PHONE,
    DateFormatChoice.DAY_MONTH_YEAR,
    DateFormatChoice.DAY_SLASH_MONTH_SLASH_YEAR,
    DateFormatChoice.YEAR_MONTH_DAY,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateTimeSettingsScreen(
    onBack: () -> Unit = {},
    viewModel: DateTimeSettingsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Date & time") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState()),
        ) {
            SectionHeader("Time format")
            Column(modifier = Modifier.selectableGroup()) {
                TIME_FORMAT_CHOICES.forEach { option ->
                    FormatOptionRow(
                        label = timeFormatLabel(option),
                        sample = JandalDateTimeFormat.formatTime(
                            DATE_TIME_SAMPLE_TIME,
                            viewModel.styleFor(DateTimeChoice(time = option)),
                        ),
                        selected = uiState.choice.time == option,
                        onSelect = { viewModel.setTimeFormat(option) },
                    )
                    HorizontalDivider()
                }
            }

            SectionHeader("Date format")
            Column(modifier = Modifier.selectableGroup()) {
                DATE_FORMAT_CHOICES.forEach { option ->
                    FormatOptionRow(
                        label = dateFormatLabel(option),
                        sample = JandalDateTimeFormat.formatDate(
                            DATE_TIME_SAMPLE_DATE,
                            viewModel.styleFor(DateTimeChoice(date = option)),
                        ),
                        selected = uiState.choice.date == option,
                        onSelect = { viewModel.setDateFormat(option) },
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp).semantics { heading() },
    )
}

@Composable
private fun FormatOptionRow(
    label: String,
    sample: String,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    ListItem(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onSelect, role = Role.RadioButton),
        headlineContent = { Text(label) },
        supportingContent = { Text(sample) },
        leadingContent = { RadioButton(selected = selected, onClick = null) },
    )
}
