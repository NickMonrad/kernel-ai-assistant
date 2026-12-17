package com.kernel.ai.feature.settings

import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.hilt.navigation.compose.hiltViewModel
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.intent.LockedActionPreferences
import com.kernel.ai.core.ui.LockedActionExplainDialog
import com.kernel.ai.feature.settings.R
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The lock-screen opt-in in Settings (#2673). Off by default. Turning it on needs an unlocked phone. */
@HiltViewModel
class LockedActionSettingsViewModel @Inject constructor(
    private val prefs: LockedActionPreferences,
) : ViewModel() {
    val optIn = prefs.optIn.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    private val explained = prefs.explained.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** True when the phone is locked or the screen is off, so the opt-in cannot be turned on from here. */
    fun isLocked(): Boolean = LockedActionGate.isLockedNow()

    /** True when the one-time explanation still has to be shown before turning on. */
    fun needsExplanation(): Boolean = !explained.value

    fun turnOff() {
        viewModelScope.launch { prefs.setOptIn(false) }
    }

    fun turnOn() {
        // Switched on only while the phone is unlocked, checked here as on the offer path (#2673).
        if (LockedActionGate.isLockedNow()) return
        viewModelScope.launch {
            prefs.setOptIn(true)
            prefs.markExplained()
        }
    }
}

/** The Settings row and its dialogs: the one-time explanation on first turn-on, and the unlock refusal. */
@Composable
fun LockedActionSettingsItem(viewModel: LockedActionSettingsViewModel = hiltViewModel()) {
    val enabled by viewModel.optIn.collectAsStateWithLifecycle()
    var showExplain by remember { mutableStateOf(false) }
    var showUnlock by remember { mutableStateOf(false) }

    // One toggle for the whole row: the switch has no handler of its own, so a tap or a switch change is one action.
    val onValueChange: (Boolean) -> Unit = { wanted ->
        when {
            !wanted -> viewModel.turnOff()
            viewModel.isLocked() -> showUnlock = true
            viewModel.needsExplanation() -> showExplain = true
            else -> viewModel.turnOn()
        }
    }
    ListItem(
        modifier = Modifier.fillMaxWidth().toggleable(value = enabled, role = Role.Switch, onValueChange = onValueChange),
        headlineContent = { Text(stringResource(R.string.locked_action_title)) },
        supportingContent = {
            Text(
                stringResource(
                    if (enabled) R.string.locked_action_summary_on else R.string.locked_action_summary_off,
                ),
            )
        },
        trailingContent = { Switch(checked = enabled, onCheckedChange = null) },
    )

    if (showExplain) {
        LockedActionExplainDialog(
            title = stringResource(R.string.locked_action_explain_title),
            body = stringResource(R.string.locked_action_explain_body),
            confirmLabel = stringResource(R.string.locked_action_turn_on),
            dismissLabel = stringResource(R.string.locked_action_cancel),
            onConfirm = {
                showExplain = false
                viewModel.turnOn()
            },
            onDismiss = { showExplain = false },
        )
    }
    if (showUnlock) {
        AlertDialog(
            onDismissRequest = { showUnlock = false },
            text = { Text(stringResource(R.string.locked_action_unlock_to_turn_on)) },
            confirmButton = { TextButton(onClick = { showUnlock = false }) { Text(stringResource(R.string.locked_action_cancel)) } },
        )
    }
}
