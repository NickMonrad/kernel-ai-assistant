package com.kernel.ai.core.inference

import android.util.Log
import com.google.ai.edge.litertlm.ExperimentalApi
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #2884: thinking is capped with a budget that fits the room left, and off only below the minimum useful budget. */
@OptIn(ExperimentalApi::class)
class ThinkingTokenPlanTest {
    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any<String>(), any<String>()) } returns 0
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    @Test
    fun `full room keeps thinking on with no cap`() {
        assertEquals(ThinkingPlan(ThinkingChoice.ON, null), chooseThinkingPlan(headroomTokens = 2048))
        assertEquals(ThinkingPlan(ThinkingChoice.ON, null), chooseThinkingPlan(headroomTokens = 6000))
    }

    @Test
    fun `less than full room is capped at the one proven budget`() {
        for (headroom in THINKING_CAP_TOKENS until ContextWindowManager.THINKING_MIN_HEADROOM_TOKENS) {
            assertEquals(ThinkingPlan(ThinkingChoice.CAPPED, 512), chooseThinkingPlan(headroomTokens = headroom), "headroom $headroom")
        }
    }

    @Test
    fun `the cap ends a thought before the watchdog cut by size`() {
        // Measured on the S23U: up to 4.5 characters a token (#2884).
        assertTrue(THINKING_CAP_TOKENS * 4.5 < THINKING_BUDGET_TOKENS * THINKING_CHARS_PER_TOKEN)
    }

    @Test
    fun `a tool turn is capped only when the thought and a load_skill result both fit`() {
        val reserve = ContextWindowManager.COMPACT_RUN_INTENT_ENVELOPE_TOKENS
        assertEquals(ThinkingPlan(ThinkingChoice.CAPPED, 512), chooseThinkingPlan(headroomTokens = 512 + reserve, toolResultReserve = reserve))
        assertEquals(ThinkingPlan(ThinkingChoice.OFF, null), chooseThinkingPlan(headroomTokens = 511 + reserve, toolResultReserve = reserve))
        assertEquals(ThinkingPlan(ThinkingChoice.ON, null), chooseThinkingPlan(headroomTokens = 2048, toolResultReserve = reserve))
    }

    @Test
    fun `the minimum useful budget is the cut-off between capped and off`() {
        assertEquals(ThinkingPlan(ThinkingChoice.CAPPED, 512), chooseThinkingPlan(headroomTokens = 512))
        assertEquals(ThinkingPlan(ThinkingChoice.OFF, null), chooseThinkingPlan(headroomTokens = 511))
    }

    @Test
    fun `no room or negative room turns thinking off`() {
        assertEquals(ThinkingPlan(ThinkingChoice.OFF, null), chooseThinkingPlan(headroomTokens = 0))
        assertEquals(ThinkingPlan(ThinkingChoice.OFF, null), chooseThinkingPlan(headroomTokens = -900))
    }

    @Test
    fun `the blank-response retry runs with thinking off even with full room`() {
        assertEquals(
            ThinkingPlan(ThinkingChoice.OFF, null),
            chooseThinkingPlan(headroomTokens = 6000, blankRetry = true),
        )
        assertEquals(
            ThinkingPlan(ThinkingChoice.OFF, null),
            chooseThinkingPlan(headroomTokens = 1000, blankRetry = true),
        )
    }

    @Test
    fun `a long chat near the window keeps thinking capped rather than off`() {
        // The #2419 failure point (window 7000, fixed 4100, 26-token prompt) was off before #2884: 1850 headroom is now capped.
        val headroom = ContextWindowManager.promptFitHeadroom(7000, fixedPromptTokens = 4100, promptTokens = 26)
        assertEquals(ThinkingPlan(ThinkingChoice.CAPPED, 512), chooseThinkingPlan(headroomTokens = headroom))
    }

    @Test
    fun `the full-room boundary is the window headroom at 2048, through promptFitHeadroom`() {
        // Moved from ContextWindowManagerReplayBudgetTest with thinkingHasRoom (#2884): 7000 window, 3000 fixed, 928 prompt.
        val full = ContextWindowManager.promptFitHeadroom(7000, fixedPromptTokens = 3000, promptTokens = 928)
        assertEquals(2048, full)
        assertEquals(ThinkingChoice.ON, chooseThinkingPlan(headroomTokens = full).choice)
        val oneUnder = ContextWindowManager.promptFitHeadroom(7000, fixedPromptTokens = 3000, promptTokens = 929)
        assertEquals(ThinkingPlan(ThinkingChoice.CAPPED, 512), chooseThinkingPlan(headroomTokens = oneUnder))
    }

    @Test
    fun `no budget means no thinking config, so LiteRT keeps its default`() {
        assertNull(thinkingConfigFor(null))
    }

    @Test
    fun `a budget passed to LiteRT goes through safeTokenCount`() {
        // 512 is a power of 2, which safeTokenCount nudges down (#2884). 1536 is not a power of 2 and passes unchanged.
        assertEquals(500, thinkingConfigFor(512)?.thinkingTokenBudget)
        assertEquals(1000, thinkingConfigFor(1024)?.thinkingTokenBudget)
        assertEquals(1536, thinkingConfigFor(1536)?.thinkingTokenBudget)
        assertTrue(thinkingConfigFor(1536)?.enableThinking == true)
    }

    @Test
    fun `an unverified cap is off with the production delimiters`() {
        val state = thinkingCapState(debugOverride = null, verified = false)
        assertEquals(false, state.capped)
        assertEquals("<|think|>", state.open)
        assertEquals("<|/think|>", state.close)
        assertEquals("production", state.delimiterName)
    }

    @Test
    fun `a debug override turns the cap on with the real Gemma-4 delimiters`() {
        val state = thinkingCapState(debugOverride = true, verified = false)
        assertEquals(true, state.capped)
        assertEquals("<|channel>thought", state.open)
        assertEquals("<channel|>", state.close)
        assertEquals("real", state.delimiterName)
    }

    @Test
    fun `a verified cap uses the real delimiters without any debug override`() {
        val state = thinkingCapState(debugOverride = null, verified = true)
        assertEquals(true, state.capped)
        assertEquals("<|channel>thought", state.open)
    }

    @Test
    fun `a debug override turns a verified cap off`() {
        assertEquals("production", thinkingCapState(debugOverride = false, verified = true).delimiterName)
    }

    @Test
    fun `the capped flag and the real delimiters can never disagree`() {
        for (verified in listOf(false, true)) for (debug in listOf(null, false, true)) {
            val state = thinkingCapState(debugOverride = debug, verified = verified)
            assertEquals(state.capped, state.delimiterName == "real", "verified=$verified debug=$debug")
        }
    }
}
