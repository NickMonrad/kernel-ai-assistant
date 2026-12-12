package com.kernel.ai.core.inference

/** Represents a single unit of output from the LLM streaming pipeline. */
sealed class GenerationResult {

    /** A partial text token from the model. */
    data class Token(val text: String) : GenerationResult()

    /** Internal reasoning token (from Gemma thinking mode). */
    data class Thinking(val text: String) : GenerationResult()

    /** Generation finished successfully. */
    data class Complete(
        val durationMs: Long,
        /** Token count from the last LiteRT prefill event, not necessarily the full prompt. */
        val prefillTokenCount: Int? = null,
        /** Whole-context token count of the native conversation after this turn; null when unavailable. */
        val contextTokenCount: Int? = null,
        /** True when the pass showed visible text, then went silent past the idle bound and was cut (#2595). */
        val interruptedAfterText: Boolean = false,
    ) : GenerationResult()

    /** Generation failed with an error. */
    data class Error(val message: String, val cause: Throwable? = null) : GenerationResult()
}
