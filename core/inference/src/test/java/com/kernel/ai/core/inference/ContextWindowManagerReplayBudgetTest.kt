package com.kernel.ai.core.inference

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ContextWindowManagerReplayBudgetTest {

    private val manager = ContextWindowManager()

    // S21 tier: window 7000 → reset trigger 5250; fixed prompt 2612 → 5250 - 1024 - 2612 = 1614
    @Test
    fun replayBudget_7000window_isSizedToResetTrigger() {
        assertEquals(1614, ContextWindowManager.replayHistoryBudget(7000, fixedPromptTokens = 2612))
    }

    // TRIGGER replay: 5250 - 1024 - 2612 - 500 (current prompt) = 1114
    @Test
    fun turnReplayBudget_triggerMode_reservesCurrentPrompt() {
        assertEquals(
            1114,
            ContextWindowManager.turnReplayBudget(
                7000, fixedPromptTokens = 2612, currentPromptTokens = 500, mode = ReplayBudgetMode.TRIGGER,
            ),
        )
    }

    // RARE at W 7000, F 2300, C 170: 7000 - 1024 - 2470 = 3506 (the GPU budget current main uses).
    // TRIGGER at the same inputs: 5250 - 1024 - 2470 = 1756. OVERFLOW_RECOVERY: 1756 / 2 = 878.
    @Test
    fun turnReplayBudget_rareMode_isFullWindowBudget() {
        assertEquals(
            3506,
            ContextWindowManager.turnReplayBudget(
                7000, fixedPromptTokens = 2300, currentPromptTokens = 170, mode = ReplayBudgetMode.RARE,
            ),
        )
    }

    @Test
    fun turnReplayBudget_triggerMode_isResetTriggerBudget() {
        assertEquals(
            1756,
            ContextWindowManager.turnReplayBudget(
                7000, fixedPromptTokens = 2300, currentPromptTokens = 170, mode = ReplayBudgetMode.TRIGGER,
            ),
        )
    }

    // Overflow recovery is half the trigger-sized budget: (5250 - 1024 - 2612 - 500) / 2 = 557
    @Test
    fun turnReplayBudget_overflowRecovery_isHalfTriggerBudget() {
        assertEquals(
            557,
            ContextWindowManager.turnReplayBudget(
                7000, fixedPromptTokens = 2612, currentPromptTokens = 500, mode = ReplayBudgetMode.OVERFLOW_RECOVERY,
            ),
        )
        assertEquals(
            878,
            ContextWindowManager.turnReplayBudget(
                7000, fixedPromptTokens = 2300, currentPromptTokens = 170, mode = ReplayBudgetMode.OVERFLOW_RECOVERY,
            ),
        )
    }

    // 4096 window → trigger 3072; fixed prompt 2612 leaves no room, so the floor keeps recent history
    @Test
    fun replayBudget_fixedPromptFillingTrigger_keepsMinimumHistory() {
        assertEquals(
            ContextWindowManager.MIN_REPLAY_HISTORY_TOKENS,
            ContextWindowManager.replayHistoryBudget(4096, fixedPromptTokens = 2612),
        )
    }

    @Test
    fun conservativeEstimate_countsMoreTokensThanDefaultEstimate() {
        val text = "x".repeat(700)
        assertEquals(400, manager.conservativeTokenEstimate(text))
        assertEquals(233, manager.estimateTokens(text))
    }

    @Test
    fun selectHistory_conservativeCost_truncatesTurnThatDefaultCostKeeps() {
        val turn = "x".repeat(300) to "y".repeat(300)
        assertEquals(listOf(turn), manager.selectHistory(listOf(turn), budget = 300))
        val conservative = manager.selectHistory(listOf(turn), budget = 300, conservative = true).single()
        assertTrue(conservative.first.length < turn.first.length)
        assertTrue(conservative.second.length < turn.second.length)
    }

    // Tool turn reserve: the compact run_intent envelope (878) plus the built tool-use rules, or the envelope alone.
    @Test
    fun toolTurnPromptTokens_followsBuiltRules() {
        assertEquals(2478, ContextWindowManager.toolTurnPromptTokens(toolUseRulesTokens = 1600, includeToolUseRules = true))
        assertEquals(878, ContextWindowManager.toolTurnPromptTokens(toolUseRulesTokens = 1600, includeToolUseRules = false))
    }

    // 4000 window, fixed prompt 2601, plain prompt 316: 4000 - 2601 - 316 - 1024 = 59 fits.
    // With the tool-use rules sent (1767 tokens) the turn is over by 1392, so the gate drops them.
    @Test
    fun promptFitHeadroom_4000window_fitsPlainPromptAndRejectsToolRules() {
        assertEquals(59, ContextWindowManager.promptFitHeadroom(4000, fixedPromptTokens = 2601, promptTokens = 316))
        assertEquals(-1392, ContextWindowManager.promptFitHeadroom(4000, fixedPromptTokens = 2601, promptTokens = 1767))
    }

    // Keep/reset boundary at 7000: the TRIGGER history budget (1114) leaves zero headroom in the reset-trigger window,
    // and one more history token does not fit. The reset projection and the pre-send check use the same formula.
    @Test
    fun promptFitHeadroom_triggerHistoryBudget_isExactlyTheBoundary() {
        val history = ContextWindowManager.turnReplayBudget(
            7000, fixedPromptTokens = 2612, currentPromptTokens = 500, mode = ReplayBudgetMode.TRIGGER,
        )
        val window = ContextWindowManager.resetTriggerTokens(7000)
        assertEquals(0, ContextWindowManager.promptFitHeadroom(window, 2612 + history, 500))
        assertEquals(-1, ContextWindowManager.promptFitHeadroom(window, 2612 + history + 1, 500))
    }

    // 4000 window: the history floor (512) does not fit beside the fixed prompt and plain prompt, so the gate
    // drops history to zero. With zero history the plain turn fits.
    @Test
    fun promptFitHeadroom_4000window_historyFloorDoesNotFit_zeroHistoryDoes() {
        val floor = ContextWindowManager.replayHistoryBudget(4000, fixedPromptTokens = 2601)
        assertEquals(ContextWindowManager.MIN_REPLAY_HISTORY_TOKENS, floor)
        assertTrue(ContextWindowManager.promptFitHeadroom(4000, 2601 + floor, 316) < 0)
        assertTrue(ContextWindowManager.promptFitHeadroom(4000, 2601, 316) >= 0)
    }

    // #2419: thinking has no output cap, so it may run only when THINKING_MIN_HEADROOM_TOKENS remain beyond the reserve.
    @Test
    fun thinkingHasRoom_boundaryIsTheThinkingHeadroom() {
        // 7000 - 3000 - prompt - 1024 = headroom. Prompt 928 leaves exactly 2048; prompt 929 leaves 2047.
        assertTrue(ContextWindowManager.thinkingHasRoom(7000, fixedPromptTokens = 3000, promptTokens = 928))
        assertFalse(ContextWindowManager.thinkingHasRoom(7000, fixedPromptTokens = 3000, promptTokens = 929))
    }

    @Test
    fun thinkingHasRoom_offAtTheMainFailurePoint() {
        // Main's failing turn: native 5,145 going in, about 1,850 headroom. Must be below the threshold.
        assertFalse(ContextWindowManager.thinkingHasRoom(7000, fixedPromptTokens = 4100, promptTokens = 26))
    }

    @Test
    fun thinkingHasRoom_shortChatKeepsThinkingOn() {
        assertTrue(ContextWindowManager.thinkingHasRoom(7000, fixedPromptTokens = 2530, promptTokens = 300))
    }

    @Test
    fun thinkingHasRoom_nearWindowTurnTurnsThinkingOff() {
        // A chat at 6,000 native tokens on a 7000 window has 1000 tokens of raw room, below the reserve plus headroom.
        assertFalse(ContextWindowManager.thinkingHasRoom(7000, fixedPromptTokens = 6000, promptTokens = 50))
    }

    @Test
    fun thinkingHasRoom_usesTheSameHeadroomAsThePreSendCheck() {
        val headroom = ContextWindowManager.promptFitHeadroom(7000, fixedPromptTokens = 5000, promptTokens = 200)
        assertEquals(headroom >= ContextWindowManager.THINKING_MIN_HEADROOM_TOKENS, ContextWindowManager.thinkingHasRoom(7000, 5000, 200))
    }
}
