package com.kernel.ai.assistant

import com.kernel.ai.core.inference.diagnostics.WakeCaptureOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Which capture ends count as speech, real silence, or other (#3057). */
class WakeCaptureOutcomeTest {

    @Test
    fun `a transcript is speech even when the overlay was cancelled or the command was held`() {
        assertEquals(WakeCaptureOutcome.SPEECH, wakeCaptureOutcome("turn on the light", "wake_overlay_cancelled"))
        assertEquals(WakeCaptureOutcome.SPEECH, wakeCaptureOutcome("hello", "held_for_tap"))
    }

    @Test
    fun `no transcript from real silence is no speech`() {
        assertEquals(WakeCaptureOutcome.NO_SPEECH, wakeCaptureOutcome(null, "stt_no_final_result"))
        assertEquals(WakeCaptureOutcome.NO_SPEECH, wakeCaptureOutcome(null, "stt_stopped_without_result"))
        assertEquals(WakeCaptureOutcome.NO_SPEECH, wakeCaptureOutcome(null, "no_speech_window_exhausted"))
    }

    @Test
    fun `cancelled, failed and yielded captures are other, not silence`() {
        assertEquals(WakeCaptureOutcome.OTHER, wakeCaptureOutcome(null, "session_cancelled"))
        assertEquals(WakeCaptureOutcome.OTHER, wakeCaptureOutcome(null, "stt_unavailable"))
        assertEquals(WakeCaptureOutcome.OTHER, wakeCaptureOutcome(null, "stt_recognition_failed"))
        assertEquals(WakeCaptureOutcome.OTHER, wakeCaptureOutcome(null, "wake_capture_suspended"))
    }
}
