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
        assertEquals(ThinkingPlan(ThinkingChoice.ON, null), chooseThinkingPlan(headroomTokens = 2048, thinkingEnabled = true))
        assertEquals(ThinkingPlan(ThinkingChoice.ON, null), chooseThinkingPlan(headroomTokens = 6000, thinkingEnabled = true))
    }

    @Test
    fun `just under full room is capped at the normal budget`() {
        assertEquals(ThinkingPlan(ThinkingChoice.CAPPED, 1536), chooseThinkingPlan(headroomTokens = 2047, thinkingEnabled = true))
        assertEquals(ThinkingPlan(ThinkingChoice.CAPPED, 1536), chooseThinkingPlan(headroomTokens = 1536, thinkingEnabled = true))
    }

    @Test
    fun `middle headroom is capped to the largest whole step that fits`() {
        assertEquals(ThinkingPlan(ThinkingChoice.CAPPED, 1024), chooseThinkingPlan(headroomTokens = 1535, thinkingEnabled = true))
        assertEquals(ThinkingPlan(ThinkingChoice.CAPPED, 1024), chooseThinkingPlan(headroomTokens = 1024, thinkingEnabled = true))
        assertEquals(ThinkingPlan(ThinkingChoice.CAPPED, 512), chooseThinkingPlan(headroomTokens = 1023, thinkingEnabled = true))
    }

    @Test
    fun `the minimum useful budget is the cut-off between capped and off`() {
        assertEquals(ThinkingPlan(ThinkingChoice.CAPPED, 512), chooseThinkingPlan(headroomTokens = 512, thinkingEnabled = true))
        assertEquals(ThinkingPlan(ThinkingChoice.OFF, null), chooseThinkingPlan(headroomTokens = 511, thinkingEnabled = true))
    }

    @Test
    fun `no room or negative room turns thinking off`() {
        assertEquals(ThinkingPlan(ThinkingChoice.OFF, null), chooseThinkingPlan(headroomTokens = 0, thinkingEnabled = true))
        assertEquals(ThinkingPlan(ThinkingChoice.OFF, null), chooseThinkingPlan(headroomTokens = -900, thinkingEnabled = true))
    }

    @Test
    fun `a budget never exceeds the room left and is always a whole step`() {
        for (headroom in THINKING_MIN_BUDGET_TOKENS until ContextWindowManager.THINKING_MIN_HEADROOM_TOKENS) {
            val plan = chooseThinkingPlan(headroomTokens = headroom, thinkingEnabled = true)
            val budget = plan.budgetTokens ?: error("no budget at headroom $headroom")
            assertTrue(budget <= headroom, "budget $budget over headroom $headroom")
            assertEquals(0, budget % THINKING_BUDGET_STEP_TOKENS, "budget $budget is not a whole step")
            assertTrue(budget >= THINKING_MIN_BUDGET_TOKENS)
        }
    }

    @Test
    fun `the normal budget caps the budget even with more room`() {
        assertEquals(
            ThinkingPlan(ThinkingChoice.CAPPED, 1024),
            chooseThinkingPlan(headroomTokens = 2000, thinkingEnabled = true, normalBudgetTokens = 1024),
        )
    }

    @Test
    fun `thinking switched off by the user stays off at every headroom`() {
        for (headroom in listOf(0, 700, 1600, 5000)) {
            assertEquals(ThinkingPlan(ThinkingChoice.OFF, null), chooseThinkingPlan(headroomTokens = headroom, thinkingEnabled = false))
        }
    }

    @Test
    fun `the blank-response retry runs with thinking off even with full room`() {
        assertEquals(
            ThinkingPlan(ThinkingChoice.OFF, null),
            chooseThinkingPlan(headroomTokens = 6000, thinkingEnabled = true, blankRetry = true),
        )
        assertEquals(
            ThinkingPlan(ThinkingChoice.OFF, null),
            chooseThinkingPlan(headroomTokens = 1000, thinkingEnabled = true, blankRetry = true),
        )
    }

    @Test
    fun `a long chat near the window keeps thinking capped rather than off`() {
        // The #2419 failure point (window 7000, fixed 4100, 26-token prompt) was off before #2884: 1850 headroom is now capped.
        val headroom = ContextWindowManager.promptFitHeadroom(7000, fixedPromptTokens = 4100, promptTokens = 26)
        assertEquals(ThinkingPlan(ThinkingChoice.CAPPED, 1536), chooseThinkingPlan(headroomTokens = headroom, thinkingEnabled = true))
    }

    @Test
    fun `the full-room boundary is the window headroom at 2048, through promptFitHeadroom`() {
        // Moved from ContextWindowManagerReplayBudgetTest with thinkingHasRoom (#2884): 7000 window, 3000 fixed, 928 prompt.
        val full = ContextWindowManager.promptFitHeadroom(7000, fixedPromptTokens = 3000, promptTokens = 928)
        assertEquals(2048, full)
        assertEquals(ThinkingChoice.ON, chooseThinkingPlan(headroomTokens = full, thinkingEnabled = true).choice)
        val oneUnder = ContextWindowManager.promptFitHeadroom(7000, fixedPromptTokens = 3000, promptTokens = 929)
        assertEquals(ThinkingPlan(ThinkingChoice.CAPPED, 1536), chooseThinkingPlan(headroomTokens = oneUnder, thinkingEnabled = true))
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
    fun `production cap state is off with the production delimiters`() {
        val state = thinkingCapState(debugOverride = false, verified = false)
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
        val state = thinkingCapState(debugOverride = false, verified = true)
        assertEquals(true, state.capped)
        assertEquals("<|channel>thought", state.open)
    }

    @Test
    fun `the capped flag and the real delimiters can never disagree`() {
        for (verified in listOf(false, true)) for (debug in listOf(false, true)) {
            val state = thinkingCapState(debugOverride = debug, verified = verified)
            assertEquals(state.capped, state.delimiterName == "real", "verified=$verified debug=$debug")
        }
    }
}
