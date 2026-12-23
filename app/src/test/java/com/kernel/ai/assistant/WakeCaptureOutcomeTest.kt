package com.kernel.ai.assistant

import com.kernel.ai.core.inference.diagnostics.WakeCaptureOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** How a capture ended, from the transcript and the silence flag (#3057). The handoff tests drive the real flag. */
class WakeCaptureOutcomeTest {

    @Test
    fun `a transcript is speech even when the overlay was cancelled or the command was held`() {
        assertEquals(WakeCaptureOutcome.SPEECH, wakeCaptureOutcome("turn on the light", silence = false))
        assertEquals(WakeCaptureOutcome.SPEECH, wakeCaptureOutcome("hello", silence = true))
    }

    @Test
    fun `silence with no transcript is no speech`() {
        assertEquals(WakeCaptureOutcome.NO_SPEECH, wakeCaptureOutcome(null, silence = true))
    }

    @Test
    fun `a failure with no transcript is other`() {
        assertEquals(WakeCaptureOutcome.OTHER, wakeCaptureOutcome(null, silence = false))
    }
}
