package com.kernel.ai.core.inference

import org.junit.jupiter.api.Assertions.assertEquals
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

    @Test
    fun `a silent pass with no visible text is cut at 30 s with pass_timeout_no_callback`() {
        // #2833 fake clock: silence is measured from the later of the last callback and the send start.
        val sendStart = 1_000_000L
        assertFalse(isNoCallbackPassTimedOut(visibleChunks = 0, silentSinceMs = sendStart, nowMs = sendStart + 29_999L))
        assertTrue(isNoCallbackPassTimedOut(visibleChunks = 0, silentSinceMs = sendStart, nowMs = sendStart + 30_000L))
        assertEquals("pass_timeout_no_callback", "${WATCHDOG_SEND_TIMEOUT_PREFIX}no_callback")
    }

    @Test
    fun `callbacks keep a pass alive and visible text is never cut by the no-callback bound`() {
        val sendStart = 1_000_000L
        val lastCallback = sendStart + 100_000L
        // A thinking pass that keeps sending callbacks is measured from its last callback, not from the send start.
        assertFalse(isNoCallbackPassTimedOut(visibleChunks = 0, silentSinceMs = lastCallback, nowMs = lastCallback + 29_000L))
        // Visible text has started, so the silent-pass bound never applies.
        assertFalse(isNoCallbackPassTimedOut(visibleChunks = 3, silentSinceMs = sendStart, nowMs = sendStart + 120_000L))
    }

    @Test
    fun `a long prompt with no callback yet is not cut at 31 s but is cut past its prefill allowance`() {
        // #2833: prefill sends no callback until its first token, so the first-callback limit includes the prefill allowance.
        val sendStart = 1_000_000L
        val allowance = prefillAllowanceMs(promptChars = 60_000)
        assertTrue(allowance > 1_000L, "the test needs a prompt whose prefill allowance exceeds 1 s")
        val limit = noCallbackLimitMs(callbackSinceSend = false, prefillAllowanceMs = allowance)
        assertFalse(isNoCallbackPassTimedOut(0, sendStart, sendStart + 31_000L, limitMs = limit))
        assertTrue(isNoCallbackPassTimedOut(0, sendStart, sendStart + limit, limitMs = limit))
    }

    @Test
    fun `after a callback the plain 30 s bound applies, and an override drops the prefill allowance`() {
        val sendStart = 1_000_000L
        val allowance = prefillAllowanceMs(promptChars = 60_000)
        // A callback has arrived: the plain bound applies even for a long prompt.
        val afterCallback = noCallbackLimitMs(callbackSinceSend = true, prefillAllowanceMs = allowance)
        assertEquals(PASS_NO_CALLBACK_TIMEOUT_MS, afterCallback)
        assertTrue(isNoCallbackPassTimedOut(0, sendStart, sendStart + 31_000L, limitMs = afterCallback))
        // An override passes a zero allowance, so the plain bound applies before the first callback too.
        val overridden = noCallbackLimitMs(callbackSinceSend = false, prefillAllowanceMs = 0L)
        assertTrue(isNoCallbackPassTimedOut(0, sendStart, sendStart + 31_000L, limitMs = overridden))
    }
}
