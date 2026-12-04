package com.kernel.ai.core.inference

/**
 * Absolute backstop for one native synthesis call (#2257): no budget, however long the text, exceeds it. Lives here so the
 * voice watchdog and the speech hold (see [InferenceGenerationService.MAX_SPEECH_HOLD_MS], #2327) use one number.
 */
const val NATIVE_SYNTHESIS_MAX_BUDGET_MS = 180_000L

/** Budget for one reply-time model load step (#2327). The speech hold allows one such step after the latest speech start. */
const val NATIVE_LOAD_BUDGET_MS = 60_000L
