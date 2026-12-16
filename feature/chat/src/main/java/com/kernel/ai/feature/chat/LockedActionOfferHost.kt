package com.kernel.ai.feature.chat

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.kernel.ai.core.skills.intent.LockedActionPreferences
import com.kernel.ai.core.ui.LockedActionExplainDialog
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The one-time offer after a locked turn was blocked (#2673). Shown once, the next time the app is open unlocked. */
@HiltViewModel
class LockedActionOfferViewModel @Inject constructor(
    private val prefs: LockedActionPreferences,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    /** True while a blocked turn is waiting to be offered (false once it has been offered or dismissed). */
    val offerPending = prefs.offerPending.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun isLocked(): Boolean = context.isScreenOffOrLocked()

    fun turnOn() {
        // The opt-in is only switched on while the phone is unlocked, checked again here at the moment of the tap.
        if (isLocked()) return
        viewModelScope.launch {
            prefs.setOptIn(true)
            prefs.markExplained()
            prefs.markOffered()
        }
    }

    fun notNow() {
        viewModelScope.launch { prefs.markOffered() }
    }
}

/** Shows the one-time lock-screen offer when the app comes to the front on an unlocked phone (#2673). */
@Composable
fun LockedActionOfferHost(viewModel: LockedActionOfferViewModel = hiltViewModel()) {
    val pending by viewModel.offerPending.collectAsStateWithLifecycle()
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumes++ }
    if (pending && resumes > 0 && !viewModel.isLocked()) {
        LockedActionExplainDialog(
            title = stringResource(R.string.locked_offer_title),
            body = stringResource(R.string.locked_offer_body),
            confirmLabel = stringResource(R.string.locked_offer_turn_on),
            dismissLabel = stringResource(R.string.locked_offer_not_now),
            onConfirm = { viewModel.turnOn() },
            onDismiss = { viewModel.notNow() },
        )
    }
}
