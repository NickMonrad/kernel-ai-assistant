package com.kernel.ai.core.voice

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2944: a capture that moved to the offline model is retried only when that model heard nothing. */
class HandOffBlocksRetryTest {

    private class FakeController(note: VoiceNotice?) : VoiceInputController {
        override val notices: SharedFlow<VoiceNotice> =
            MutableSharedFlow<VoiceNotice>(replay = 1).also { flow -> note?.let(flow::tryEmit) }

        override suspend fun startListening(mode: VoiceCaptureMode): VoiceInputStartResult = VoiceInputStartResult.Started(SESSION)
        override fun stopListening() = Unit
    }

    private val handedOff = FakeController(VoiceNotice(SESSION, "Switched to offline speech recognition."))

    private fun error(message: String, category: String? = null) =
        VoiceInputEvent.Error(VoiceCaptureMode.Command, message, captureSessionId = SESSION, category = category)

    @Test
    fun `a hand-off that heard nothing may be retried`() {
        assertFalse(handedOff.handOffBlocksRetry(error("No speech heard. Try again.", NO_SPEECH_WINDOW_EXHAUSTED)))
    }

    @Test
    fun `a hand-off that heard speech but no words is not retried`() {
        assertTrue(handedOff.handOffBlocksRetry(error("Didn't catch that. Try again.")))
    }

    @Test
    fun `a hand-off that ran out of time is not retried`() {
        assertTrue(handedOff.handOffBlocksRetry(error("Didn't catch that. Try again.", CAPTURE_DEADLINE_CATEGORY)))
    }

    @Test
    fun `a capture without a hand-off is never blocked`() {
        val otherCapture = FakeController(VoiceNotice(SESSION + 1, "Switched to offline speech recognition."))
        listOf(FakeController(null), otherCapture).forEach { controller ->
            assertFalse(controller.handOffBlocksRetry(error("No speech heard. Try again.", NO_SPEECH_WINDOW_EXHAUSTED)))
            assertFalse(controller.handOffBlocksRetry(error("Didn't catch that. Try again.")))
            assertFalse(controller.handOffBlocksRetry(error("Didn't catch that. Try again.", CAPTURE_DEADLINE_CATEGORY)))
        }
    }

    private companion object {
        const val SESSION = 7L
    }
}
