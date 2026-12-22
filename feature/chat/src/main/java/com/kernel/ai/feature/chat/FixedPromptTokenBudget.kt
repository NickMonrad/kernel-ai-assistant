package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult

internal object FixedPromptTokenBudget {
    /**
     * System prompt plus native tool declarations. A measured declaration cost is used as it stands; the
     * fallback (estimated from the real declarations) is used only before the first measurement. There is
     * no floor, so a shorter prompt shows up as a shorter fixed prompt (#2879).
     */
    fun estimateFixedPromptTokens(
        systemPromptTokens: Int,
        measuredToolDeclarationTokens: Int?,
        fallbackToolDeclarationTokens: Int,
    ): Int = systemPromptTokens + (measuredToolDeclarationTokens ?: fallbackToolDeclarationTokens)

    /**
     * Estimates the native declaration text before any measurement. Uses the Gemma ratio measured on the prompts
     * (4.5 chars per token, docs/research/1594-chat-context-design.md), not chars/3, which over-counts English
     * prose by 1.4 to 1.5 times. The first calibrated prefill replaces this value.
     */
    fun fallbackDeclarationTokens(declarationText: String): Int =
        if (declarationText.isBlank()) 0 else maxOf(1, (declarationText.length / GEMMA_CHARS_PER_TOKEN).toInt())

    private const val GEMMA_CHARS_PER_TOKEN = 4.5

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
