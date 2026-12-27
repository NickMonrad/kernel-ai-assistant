package com.kernel.ai.core.voice

import com.kernel.ai.core.inference.diagnostics.WakeDailyCounts
import com.kernel.ai.core.inference.diagnostics.WakePath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Mapping tests for the daily Hey Jandal summary inputs (#3057). */
class WakeDailyWiringTest {

    @Test
    fun `fast accept is the high path, a verified check is the low path, and ignore accepts nothing`() {
        assertEquals(WakePath.HIGH, WakeFrameDecision.FAST_ACCEPT.acceptedPath())
        assertEquals(WakePath.LOW, WakeFrameDecision.VERIFY.acceptedPath())
        assertNull(WakeFrameDecision.IGNORE.acceptedPath())
    }

    @Test
    fun `counts map silence-gate skips to rest, stage 2 plus skips to eligible, and high activations to accepted`() {
        val counters = WakeWordDiagnosticCounters()
        repeat(5) { counters.recordStage2Execution() }
        repeat(3) { counters.recordSilenceGateSkip() }
        counters.recordHighConfidenceActivation()
        counters.recordHighConfidenceActivation()
        // Verifier results never feed the accepted count; they are counted by the speech-check hook.
        counters.recordVerifierResult(passed = false)
        counters.recordVerifiedActivation()

        assertEquals(WakeDailyCounts(restFrames = 3, eligibleFrames = 8, highAccepted = 2), counters.toWakeDailyCounts())
    }
}
