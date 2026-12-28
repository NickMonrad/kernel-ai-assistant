package com.kernel.ai.feature.widget

import com.kernel.ai.core.voice.NO_SPEECH_WINDOW_EXHAUSTED
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceNotice
import com.kernel.ai.core.voice.handOffBlocksRetry
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2944: the voice overlay listens once more after a hand-off that heard nothing, and only once. */
class OverlayMayRetryTest {

    private val controller = object : VoiceInputController {
        override val notices: SharedFlow<VoiceNotice> = MutableSharedFlow<VoiceNotice>(replay = 1)
            .also { it.tryEmit(VoiceNotice(SESSION, "Switched to offline speech recognition.")) }

        override suspend fun startListening(mode: VoiceCaptureMode): VoiceInputStartResult = VoiceInputStartResult.Started(SESSION)
        override fun stopListening() = Unit
    }

    private fun mayRetryAfter(category: String?, lockedAnswer: Boolean = false, retryAttempted: Boolean = false): Boolean {
        val error = VoiceInputEvent.Error(VoiceCaptureMode.AlertCommand, "No words", captureSessionId = SESSION, category = category)
        return overlayMayRetry(lockedAnswer, retryAttempted, handedOff = controller.handOffBlocksRetry(error))
    }

    @Test
    fun `the first silent hand-off is retried`() = assertTrue(mayRetryAfter(NO_SPEECH_WINDOW_EXHAUSTED))

    @Test
    fun `the second silent hand-off is not retried`() =
        assertFalse(mayRetryAfter(NO_SPEECH_WINDOW_EXHAUSTED, retryAttempted = true))

    @Test
    fun `a locked answer is not retried here`() = assertFalse(mayRetryAfter(NO_SPEECH_WINDOW_EXHAUSTED, lockedAnswer = true))

    @Test
    fun `a hand-off that heard speech is not retried`() = assertFalse(mayRetryAfter(category = null))

    private companion object {
        const val SESSION = 7L
    }
}
