package com.kernel.ai.feature.settings

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kernel.ai.core.inference.ModelCapabilities
import com.kernel.ai.core.inference.capabilities
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.memory.entity.ModelSettingsEntity
import kotlin.math.roundToInt
import kotlin.system.exitProcess

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSettingsScreen(
    onBack: () -> Unit,
    viewModel: ModelSettingsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("🩴 Model Settings") },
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
            uiState.e2bSettings?.let { settings ->
                ModelSettingsCard(
                    modelName = "Gemma 4 E-2B",
                    settings = settings,
                    capabilities = KernelModel.GEMMA_4_E2B.capabilities,
                    state = uiState.e2bAvailability,
                    contextCapTokens = uiState.e2bContextCapTokens,
                    onSettingsChanged = viewModel::updateE2bSettings,
                    onReset = viewModel::resetE2bToDefaults,
                )
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            uiState.e4bSettings?.let { settings ->
                ModelSettingsCard(
                    modelName = "Gemma 4 E-4B",
                    settings = settings,
                    capabilities = KernelModel.GEMMA_4_E4B.capabilities,
                    state = uiState.e4bAvailability,
                    contextCapTokens = uiState.e4bContextCapTokens,
                    onSettingsChanged = viewModel::updateE4bSettings,
                    onReset = viewModel::resetE4bToDefaults,
                )
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            // Screen-level actions: Cancel discards drafts; Save & Restart persists and cold-starts.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        viewModel.cancelChanges()
                        onBack()
                    },
                    enabled = uiState.hasUnsavedChanges && !uiState.isSaving,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Cancel")
                }
                Button(
                    onClick = {
                        viewModel.saveSettings { restartApp(context) }
                    },
                    enabled = uiState.hasUnsavedChanges && !uiState.isSaving,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (uiState.isSaving) "Saving…" else "Save & Restart App")
                }
            }
        }
    }
}

@Composable
private fun ModelSettingsCard(
    modelName: String,
    settings: ModelSettingsEntity,
    capabilities: ModelCapabilities,
    state: com.kernel.ai.core.model.availability.ModelAvailabilityState? = null,
    contextCapTokens: Int,
    onSettingsChanged: (ModelSettingsEntity) -> Unit,
    onReset: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Default.Tune,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = modelName,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 8.dp).weight(1f),
            )
            if (state != null) {
                com.kernel.ai.core.model.availability.StateBadge(state = state)
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Context window — steps of 500. Minimum 4000 to ensure non-negative history budget
        // (fixed overhead is RESPONSE_RESERVE=1024 + SYSTEM_OVERHEAD=2048 = 3072 tokens).
        // Avoids exact powers-of-2 (4096, 8192) which trigger a GPU reshape alignment bug.
        val contextWindow = contextWindowDisplay(settings.contextWindowSize, contextCapTokens)
        SliderRow(
            label = "Context window",
            valueLabel = "${contextWindow.tokens} tokens",
            note = contextWindow.cappedNote,
            value = settings.contextWindowSize.toFloat(),
            valueRange = 4000f..32000f,
            steps = ((32000 - 4000) / 500) - 1,
            isInteger = true,
            snap = ::snapContextWindow,
            onDraftChange = { onSettingsChanged(settings.copy(contextWindowSize = it.roundToInt())) },
        )

        // Temperature
        SliderRow(
            label = "Temperature",
            valueLabel = "%.1f".format(settings.temperature),
            value = settings.temperature,
            valueRange = 0.1f..2.0f,
            steps = 18,
            isInteger = false,
            snap = { (it * 10).roundToInt() / 10f },
            onDraftChange = { onSettingsChanged(settings.copy(temperature = it)) },
        )

        // Top-P
        SliderRow(
            label = "Top-P",
            valueLabel = "%.2f".format(settings.topP),
            value = settings.topP,
            valueRange = 0.0f..1.0f,
            steps = 19,
            isInteger = false,
            snap = { (it * 20).roundToInt() / 20f },
            onDraftChange = { onSettingsChanged(settings.copy(topP = it)) },
        )

        // Top-K
        SliderRow(
            label = "Top-K",
            valueLabel = "${settings.topK}",
            value = settings.topK.toFloat(),
            valueRange = 1f..100f,
            steps = 98,
            isInteger = true,
            snap = { it.roundToInt().toFloat() },
            onDraftChange = { onSettingsChanged(settings.copy(topK = it.roundToInt())) },
        )

        // Thinking toggle — shown for models that support thinking tokens (Gemma 4 E-2B and E-4B)
        if (capabilities.supportsThinking) {
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Thinking mode",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "Enable chain-of-thought reasoning. Disabling saves tokens and speeds up responses.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = settings.showThinkingProcess,
                    onCheckedChange = { onSettingsChanged(settings.copy(showThinkingProcess = it)) },
                )
            }
        }

        if (capabilities.supportsSpeculativeDecoding) {
            // Speculative decoding toggle — available on Gemma 4 conversation models
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Speculative decoding (MTP)",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "Multi-Token Prediction for faster responses. Only effective on Gemma 4 models. Requires app restart.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = settings.speculativeDecodingEnabled,
                    onCheckedChange = { onSettingsChanged(settings.copy(speculativeDecodingEnabled = it)) },
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        OutlinedButton(
            onClick = {
                focusManager.clearFocus()
                onReset()
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Reset to defaults")
        }
    }
}

@Composable
private fun SliderRow(
    label: String,
    valueLabel: String,
    note: String? = null,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    isInteger: Boolean = false,
    snap: (Float) -> Float,
    onDraftChange: (Float) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    var sliderValue by remember(value) { mutableFloatStateOf(value) }
    var textValue by remember { mutableStateOf(formatSliderText(value, isInteger)) }
    var isFocused by remember { mutableStateOf(false) }
    // Draft when the current edit began; blank, partial or below-range text reverts the draft to it.
    var editStartValue by remember { mutableFloatStateOf(value) }

    // Keyed on focus too: losing focus resyncs to the draft even when the draft's value is unchanged since the
    // last composition (e.g. a focus-loss commit immediately replaced by Reset).
    LaunchedEffect(value, isFocused) {
        // While focused the text is the user's input; a draft echo that arrives during typing must not overwrite it.
        if (!isFocused) {
            sliderValue = value
            textValue = formatSliderText(value, isInteger)
            editStartValue = value
        }
    }

    fun commitText(raw: String) {
        val committed = committedSliderValue(raw, isInteger, valueRange, snap)
        if (committed != null) {
            sliderValue = committed
            textValue = formatSliderText(committed, isInteger)
            onDraftChange(committed)
        } else {
            // Revert to the current draft on invalid input
            textValue = formatSliderText(sliderValue, isInteger)
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        if (label.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = valueLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        } else {
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Slider(
                value = sliderValue,
                onValueChange = { newVal ->
                    sliderValue = newVal
                    textValue = formatSliderText(newVal, isInteger)
                },
                onValueChangeFinished = {
                    val snapped = snap(sliderValue)
                    textValue = formatSliderText(snapped, isInteger)
                    onDraftChange(snapped)
                },
                valueRange = valueRange,
                steps = steps,
                modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(
                    activeTrackColor = MaterialTheme.colorScheme.primary,
                    inactiveTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.24f),
                    thumbColor = MaterialTheme.colorScheme.primary,
                ),
            )
            Spacer(modifier = Modifier.width(8.dp))
            OutlinedTextField(
                value = textValue,
                onValueChange = { raw ->
                    textValue = raw
                    val typed = liveSliderValue(raw, isInteger, valueRange, snap, editStartValue)
                    onDraftChange(typed)
                },
                modifier = Modifier
                    .width(76.dp)
                    .onFocusChanged { focusState ->
                        isFocused = focusState.isFocused
                        if (focusState.isFocused) {
                            editStartValue = value
                        } else {
                            commitText(textValue)
                        }
                    },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (isInteger) KeyboardType.Number else KeyboardType.Decimal,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        commitText(textValue)
                        focusManager.clearFocus()
                    },
                ),
            )
        }
        if (note != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun ModelSettingsScreenPreview() {
    MaterialTheme {
        val sampleSettings = ModelSettingsEntity(
            modelId = "gemma_4_e2b",
            contextWindowSize = 4000,
            temperature = 1.0f,
            topP = 0.95f,
            speculativeDecodingEnabled = false,
        )
        ModelSettingsCard(
            modelName = "Gemma 4 E-2B",
            settings = sampleSettings,
            capabilities = KernelModel.GEMMA_4_E2B.capabilities,
            contextCapTokens = 8000,
            onSettingsChanged = {},
            onReset = {},
        )
    }
}

private fun restartApp(context: android.content.Context) {
    val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK) }
    if (intent != null) context.startActivity(intent)
    // Brief pause to let Android register the new activity and allow Room's WAL checkpoint
    // to flush before the process terminates.
    Thread.sleep(200)
    exitProcess(0)
}
