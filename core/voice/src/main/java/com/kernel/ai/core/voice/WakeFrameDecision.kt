package com.kernel.ai.core.voice

import com.kernel.ai.core.inference.diagnostics.WakePath

/** How the detector handles one stage-3 confidence frame (#2018). */
internal enum class WakeFrameDecision {
    /** Activate immediately, without STT verification. */
    FAST_ACCEPT,

    /** Run the wake verifier on the PCM ring; activate only if it accepts. */
    VERIFY,

    /** Below the verification band, or no verifier is wired for the band. */
    IGNORE,
}

/**
 * Routes one frame. `confidence >= highThreshold` is the only path that skips verification.
 * The verifier band is `[lowThreshold, highThreshold)` and exists only when [verifierWired].
 */
internal fun decideWakeFrame(
    confidence: Float,
    highThreshold: Float,
    lowThreshold: Float,
    verifierWired: Boolean,
): WakeFrameDecision = when {
    confidence >= highThreshold -> WakeFrameDecision.FAST_ACCEPT
    verifierWired && confidence >= lowThreshold -> WakeFrameDecision.VERIFY
    else -> WakeFrameDecision.IGNORE
}

/** Path a frame decision accepts a wake by, or null when the frame does not accept (#3057). */
internal fun WakeFrameDecision.acceptedPath(): WakePath? = when (this) {
    WakeFrameDecision.FAST_ACCEPT -> WakePath.HIGH
    WakeFrameDecision.VERIFY -> WakePath.LOW
    WakeFrameDecision.IGNORE -> null
}
