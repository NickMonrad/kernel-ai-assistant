package com.kernel.ai.core.inference

import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ThinkingConfig
import com.kernel.ai.core.inference.hardware.safeTokenCount

/** How one pass thinks (#2884): with no cap, with a token budget, or not at all. */
enum class ThinkingChoice { ON, CAPPED, OFF }

/** The choice for one pass. [budgetTokens] is set only for [ThinkingChoice.CAPPED]. */
data class ThinkingPlan(val choice: ThinkingChoice, val budgetTokens: Int?)

/**
 * False until a phone run proves that LiteRT-LM applies a per-send thinking budget to Gemma-4's real thought delimiters (#2884).
 * While false, a CAPPED pass runs as OFF, on dev's path, and the conversation keeps the production delimiters. A debug build can
 * force the cap on for the device run. Both decisions go through [thinkingCapState], so they cannot disagree.
 */
const val THINKING_CAP_VERIFIED = false

/**
 * Whether the thinking cap is on, and which thought delimiters the conversation registers (#2884). The ViewModel applies CAPPED
 * only when [capped] is true; the engine registers [open]/[close] for the conversation's first channel only when it is true.
 * [delimiterName] is "real" or "production", for logs.
 */
data class ThinkingCapState(
    val capped: Boolean,
    val open: String,
    val close: String,
    val delimiterName: String,
)

fun thinkingCapState(debugOverride: Boolean, verified: Boolean = THINKING_CAP_VERIFIED): ThinkingCapState =
    if (verified || debugOverride) {
        ThinkingCapState(capped = true, open = THINKING_CHANNEL_HEADER, close = THINKING_CLOSE_MARKER, delimiterName = "real")
    } else {
        ThinkingCapState(capped = false, open = "<|think|>", close = "<|/think|>", delimiterName = "production")
    }

/** The smallest budget worth a thought. With less room than this, thinking is off for the pass (#2884). */
internal const val THINKING_MIN_BUDGET_TOKENS = 512

/**
 * Budgets are whole multiples of this, so a budget does not follow the headroom token by token. The budget rides on each
 * initial send (#2884); it does not rebuild the conversation.
 */
internal const val THINKING_BUDGET_STEP_TOKENS = 512

/**
 * Chooses how one pass thinks from the room left in the window (#2884).
 *
 * [headroomTokens] is [ContextWindowManager.promptFitHeadroom]: the room after the fixed prompt, the prompt sent this turn and
 * the reply reserve ([ContextWindowManager.RESPONSE_RESERVE]). Then:
 * - thinking off for the user, or the blank-response retry: OFF;
 * - full room ([ContextWindowManager.THINKING_MIN_HEADROOM_TOKENS] or more): ON, with no cap (as before #2884);
 * - less room: CAPPED, at the largest whole [THINKING_BUDGET_STEP_TOKENS] that fits both the room and [normalBudgetTokens];
 * - less than [THINKING_MIN_BUDGET_TOKENS] of room: OFF.
 */
fun chooseThinkingPlan(
    headroomTokens: Int,
    thinkingEnabled: Boolean,
    blankRetry: Boolean = false,
    normalBudgetTokens: Int = THINKING_BUDGET_TOKENS,
): ThinkingPlan {
    if (!thinkingEnabled || blankRetry) return ThinkingPlan(ThinkingChoice.OFF, null)
    if (headroomTokens >= ContextWindowManager.THINKING_MIN_HEADROOM_TOKENS) return ThinkingPlan(ThinkingChoice.ON, null)
    val room = minOf(headroomTokens, normalBudgetTokens)
    val budget = room / THINKING_BUDGET_STEP_TOKENS * THINKING_BUDGET_STEP_TOKENS
    return if (budget >= THINKING_MIN_BUDGET_TOKENS) {
        ThinkingPlan(ThinkingChoice.CAPPED, budget)
    } else {
        ThinkingPlan(ThinkingChoice.OFF, null)
    }
}

/**
 * The LiteRT thinking config for a pass's budget (#2884). Every budget passed to LiteRT goes through [safeTokenCount].
 * Null means no budget: LiteRT's default, as before #2884.
 */
@OptIn(ExperimentalApi::class)
internal fun thinkingConfigFor(budgetTokens: Int?): ThinkingConfig? =
    budgetTokens?.let { ThinkingConfig(enableThinking = true, thinkingTokenBudget = safeTokenCount(it)) }
