package com.kernel.ai.core.inference

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ContextWindowManagerReplayBudgetTest {

    private val manager = ContextWindowManager()

    // S21 tier: window 7000 → reset trigger 5250; fixed prompt 2612 → 5250 - 1024 - 2612 = 1614
    @Test
    fun replayBudget_7000window_isSizedToResetTrigger() {
        assertEquals(1614, ContextWindowManager.replayHistoryBudget(7000, fixedPromptTokens = 2612))
    }

    // Replay mode: 5250 - 1024 - 2612 - 500 (current prompt) = 1114
    @Test
    fun turnReplayBudget_replayMode_reservesCurrentPrompt() {
        assertEquals(
            1114,
            ContextWindowManager.turnReplayBudget(
                7000, fixedPromptTokens = 2612, currentPromptTokens = 500, perTurnReset = false, overflowRecovery = false,
            ),
        )
    }

    // Per-turn reset mode: the replay only has to fit the window: 7000 - 1024 - 2612 - 500 = 2864
    @Test
    fun turnReplayBudget_perTurnResetMode_fitsWindowNotResetTrigger() {
        assertEquals(
            2864,
            ContextWindowManager.turnReplayBudget(
                7000, fixedPromptTokens = 2612, currentPromptTokens = 500, perTurnReset = true, overflowRecovery = false,
            ),
        )
    }

    // Overflow recovery is half the trigger-sized budget in both modes: (5250 - 1024 - 2612 - 500) / 2 = 557
    @Test
    fun turnReplayBudget_overflowRecovery_isHalfTriggerBudgetInBothModes() {
        for (perTurnReset in listOf(false, true)) {
            assertEquals(
                557,
                ContextWindowManager.turnReplayBudget(
                    7000, fixedPromptTokens = 2612, currentPromptTokens = 500,
                    perTurnReset = perTurnReset, overflowRecovery = true,
                ),
            )
        }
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
}
