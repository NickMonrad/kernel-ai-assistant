package com.kernel.ai.feature.chat

import androidx.lifecycle.ViewModel
import com.kernel.ai.core.voice.InflectAutoCheckResult
import com.kernel.ai.core.voice.InflectMicroAutoCheck
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** Carries the Inflect setup speed-check result to the chat, which shows it once as a snackbar (#2494). */
@HiltViewModel
class InflectCheckNoticeViewModel @Inject constructor(
    private val inflectMicroAutoCheck: InflectMicroAutoCheck,
) : ViewModel() {
    val result: StateFlow<InflectAutoCheckResult?> = inflectMicroAutoCheck.result

    /** Clears the result once it is shown, so the next chat screen does not repeat it. */
    fun consume() {
        inflectMicroAutoCheck.takeResult()
    }
}
