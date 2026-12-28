package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult

internal object FixedPromptTokenBudget {
    /**
     * System prompt plus native tool declarations. A measured declaration cost is never allowed to undercut the
     * fallback: the calibration subtracts the replayed history at chars/3, so a long chat can leave a measured
     * value far too low (#2879). There is no 2,400 floor, so a shorter prompt shows up as a shorter fixed prompt.
     */
    fun estimateFixedPromptTokens(
        systemPromptTokens: Int,
        measuredToolDeclarationTokens: Int?,
        fallbackToolDeclarationTokens: Int,
    ): Int {
        val fallbackEstimate = systemPromptTokens + fallbackToolDeclarationTokens
        val estimate = systemPromptTokens + (measuredToolDeclarationTokens ?: fallbackToolDeclarationTokens)
        return maxOf(estimate, fallbackEstimate)
    }

    /**
     * Estimates the native declarations before any measurement: the declaration text at the Gemma ratio measured on
     * the prompts (4.5 chars per token, docs/research/1594-chat-context-design.md), plus [SCHEMA_OVERHEAD_TOKENS] for the
     * JSON schema and chat template that the text does not cover. chars/3 would over-count prose by 1.4 to 1.5 times.
     */
    fun fallbackDeclarationTokens(declarationText: String): Int =
        if (declarationText.isBlank()) 0 else (declarationText.length / GEMMA_CHARS_PER_TOKEN).toInt() + SCHEMA_OVERHEAD_TOKENS

    private const val GEMMA_CHARS_PER_TOKEN = 4.5
    /** Schema and template tokens beyond the declaration text, estimated from the measured prefill (#2879). */
    private const val SCHEMA_OVERHEAD_TOKENS = 350

    /** Uses only positive measurements that include the complete app-owned prompt. */
    fun calibratedToolDeclarationTokens(
        result: GenerationResult.Complete,
        systemPromptTokens: Int,
        requestPromptTokens: Int,
        turnInvolvedToolCallOrContinuation: Boolean,
    ): Int? {
        if (turnInvolvedToolCallOrContinuation) return null
        val prefillTokenCount = result.prefillTokenCount ?: return null
        val appOwnedPromptTokens = systemPromptTokens + requestPromptTokens
        if (prefillTokenCount < appOwnedPromptTokens) return null
        return (prefillTokenCount - appOwnedPromptTokens).takeIf { it > 0 }
    }
}
