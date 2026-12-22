package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.ContextWindowManager
import com.kernel.ai.core.inference.GenerationResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FixedPromptTokenBudgetTest {
    @Test
    fun `small prefill after replay cannot lower fixed estimate or raise history budget`() {
        val systemPromptTokens = 800
        val requestPromptTokens = 100
        val fallbackToolTokens = 500
        val previouslyMeasuredToolTokens = 500
        val beforeFixedPromptTokens = FixedPromptTokenBudget.estimateFixedPromptTokens(
            systemPromptTokens = systemPromptTokens,
            measuredToolDeclarationTokens = previouslyMeasuredToolTokens,
            fallbackToolDeclarationTokens = fallbackToolTokens,
        )
        val beforeHistoryBudget = ContextWindowManager.historyBudget(3_072, beforeFixedPromptTokens)

        val calibration = FixedPromptTokenBudget.calibratedToolDeclarationTokens(
            result = GenerationResult.Complete(durationMs = 1L, prefillTokenCount = 26),
            systemPromptTokens = systemPromptTokens,
            requestPromptTokens = requestPromptTokens,
            turnInvolvedToolCallOrContinuation = false,
        )
        assertNull(calibration, "A last-prefill count below system+request tokens is not a full-prompt measurement")

        val afterFixedPromptTokens = FixedPromptTokenBudget.estimateFixedPromptTokens(
            systemPromptTokens = systemPromptTokens,
            measuredToolDeclarationTokens = calibration ?: previouslyMeasuredToolTokens,
            fallbackToolDeclarationTokens = fallbackToolTokens,
        )
        val afterHistoryBudget = ContextWindowManager.historyBudget(3_072, afterFixedPromptTokens)

        assertTrue(afterFixedPromptTokens >= beforeFixedPromptTokens)
        assertTrue(afterHistoryBudget <= beforeHistoryBudget)
        assertEquals(systemPromptTokens + previouslyMeasuredToolTokens, afterFixedPromptTokens)
    }

    @Test
    fun `tool call continuation cannot calibrate declaration tokens`() {
        assertNull(
            FixedPromptTokenBudget.calibratedToolDeclarationTokens(
                result = GenerationResult.Complete(durationMs = 1L, prefillTokenCount = 5_000),
                systemPromptTokens = 800,
                requestPromptTokens = 100,
                turnInvolvedToolCallOrContinuation = true,
            ),
        )
    }

    @Test
    fun `complete non tool prefill estimates declaration cost`() {
        assertEquals(
            4_100,
            FixedPromptTokenBudget.calibratedToolDeclarationTokens(
                result = GenerationResult.Complete(durationMs = 1L, prefillTokenCount = 5_000),
                systemPromptTokens = 800,
                requestPromptTokens = 100,
                turnInvolvedToolCallOrContinuation = false,
            ),
        )
    }

    @Test
    fun `measured estimate never undercuts fallback declaration estimate`() {
        assertEquals(
            2_900,
            FixedPromptTokenBudget.estimateFixedPromptTokens(
                systemPromptTokens = 2_400,
                measuredToolDeclarationTokens = 10,
                fallbackToolDeclarationTokens = 500,
            ),
        )
    }

    @Test
    fun `seven thousand characters of replayed history cannot shrink the fixed estimate below the fallback`() {
        // The calibration subtracts the replayed history at chars/3, so the measured declarations can be tiny.
        val systemPromptTokens = 440 + 7_000 / 3
        val fallback = FixedPromptTokenBudget.fallbackDeclarationTokens("d".repeat(5_600))
        assertEquals(
            systemPromptTokens + fallback,
            FixedPromptTokenBudget.estimateFixedPromptTokens(
                systemPromptTokens = systemPromptTokens,
                measuredToolDeclarationTokens = 128,
                fallbackToolDeclarationTokens = fallback,
            ),
        )
    }

    @Test
    fun `six thousand character first message keeps the fallback as the floor of the estimate`() {
        val calibration = FixedPromptTokenBudget.calibratedToolDeclarationTokens(
            result = GenerationResult.Complete(durationMs = 1L, prefillTokenCount = 2_600),
            systemPromptTokens = 440,
            requestPromptTokens = 6_000 / 3,
            turnInvolvedToolCallOrContinuation = false,
        )
        val fallback = FixedPromptTokenBudget.fallbackDeclarationTokens("d".repeat(5_600))
        assertEquals(160, calibration)
        assertEquals(
            440 + fallback,
            FixedPromptTokenBudget.estimateFixedPromptTokens(
                systemPromptTokens = 440,
                measuredToolDeclarationTokens = calibration,
                fallbackToolDeclarationTokens = fallback,
            ),
        )
    }

    @Test
    fun `fallback declaration estimate is used only before the first measurement`() {
        assertEquals(
            1_300,
            FixedPromptTokenBudget.estimateFixedPromptTokens(
                systemPromptTokens = 800,
                measuredToolDeclarationTokens = null,
                fallbackToolDeclarationTokens = 500,
            ),
        )
    }

    @Test
    fun `small fixed prompt has no floor`() {
        assertEquals(
            150,
            FixedPromptTokenBudget.estimateFixedPromptTokens(
                systemPromptTokens = 100,
                measuredToolDeclarationTokens = null,
                fallbackToolDeclarationTokens = 50,
            ),
        )
    }

    @Test
    fun `fallback declaration estimate uses the Gemma ratio plus schema overhead, not chars over three`() {
        assertEquals(0, FixedPromptTokenBudget.fallbackDeclarationTokens(""))
        // 2,025 chars at 4.5 per token is 450, plus 350 for the schema and template.
        assertEquals(800, FixedPromptTokenBudget.fallbackDeclarationTokens("x".repeat(2_025)))
    }
}
