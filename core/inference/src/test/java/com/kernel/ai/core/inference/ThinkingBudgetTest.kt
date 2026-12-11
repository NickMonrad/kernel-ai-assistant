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

    @Test
    fun `wall clock is not exceeded before the first thought callback`() {
        assertFalse(isThinkingWallClockExceeded(visibleChunks = 0, thinkingStartedMs = null, nowMs = Long.MAX_VALUE))
    }

    @Test
    fun `wall clock is not exceeded just under the backstop`() {
        assertFalse(isThinkingWallClockExceeded(visibleChunks = 0, thinkingStartedMs = 1_000L, nowMs = 1_000L + THINKING_WALL_CLOCK_MS - 1))
    }

    @Test
    fun `wall clock is exceeded exactly at the backstop with no visible text`() {
        assertTrue(isThinkingWallClockExceeded(visibleChunks = 0, thinkingStartedMs = 1_000L, nowMs = 1_000L + THINKING_WALL_CLOCK_MS))
    }

    @Test
    fun `wall clock is never exceeded once visible text has started`() {
        assertFalse(isThinkingWallClockExceeded(visibleChunks = 3, thinkingStartedMs = 1_000L, nowMs = 1_000L + THINKING_WALL_CLOCK_MS * 2))
    }

    @Test
    fun `a callback that repeats its text in the thought channel and the message counts once`() {
        assertTrue(fedCharsForCallback(channelDelta = "abcd", raw = "abcd") == 4)
    }

    @Test
    fun `a thought-only or text-only callback counts its own length`() {
        assertTrue(fedCharsForCallback(channelDelta = "abcdef", raw = "") == 6)
        assertTrue(fedCharsForCallback(channelDelta = null, raw = "abc") == 3)
    }

    @Test
    fun `wall clock backstop is 100 seconds`() {
        assertTrue(THINKING_WALL_CLOCK_MS == 100_000L)
    }
}
