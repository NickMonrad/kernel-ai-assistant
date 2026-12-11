package com.kernel.ai.core.inference

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ThinkingBudgetTest {
    private val budgetChars = THINKING_BUDGET_TOKENS * THINKING_CHARS_PER_TOKEN

    @Test
    fun `thinking exactly at the budget is not cut`() {
        assertFalse(isThinkingBudgetExceeded(visibleChunks = 0, thinkingChars = budgetChars))
    }

    @Test
    fun `thinking one character past the budget with no visible text is cut`() {
        assertTrue(isThinkingBudgetExceeded(visibleChunks = 0, thinkingChars = budgetChars + 1))
    }

    @Test
    fun `thinking past the budget after visible text has started is never cut`() {
        assertFalse(isThinkingBudgetExceeded(visibleChunks = 1, thinkingChars = budgetChars * 4))
    }

    @Test
    fun `budget is 1536 tokens at 3 characters per token`() {
        assertTrue(THINKING_BUDGET_TOKENS == 1536)
        assertTrue(THINKING_CHARS_PER_TOKEN == 3)
    }
}
