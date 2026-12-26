package com.kernel.ai.core.inference

import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ThinkingConfig
import com.kernel.ai.core.inference.hardware.safeTokenCount

/** How one pass thinks (#2884): with no cap, with a token budget, or not at all. */
enum class ThinkingChoice { ON, CAPPED, OFF }

/** The choice for one pass. [budgetTokens] is set only for [ThinkingChoice.CAPPED]. */
data class ThinkingPlan(val choice: ThinkingChoice, val budgetTokens: Int?)

/**
 * Whether the thinking cap ships on (#2884). While false, a CAPPED pass runs as OFF and the conversation keeps the production
 * delimiters. A debug build can force either state for a device run. Both decisions go through [thinkingCapState], so they
 * cannot disagree.
 */
const val THINKING_CAP_VERIFIED = true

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

/** [debugOverride] forces the cap on or off in a debug build; null leaves it to [verified]. */
fun thinkingCapState(debugOverride: Boolean?, verified: Boolean = THINKING_CAP_VERIFIED): ThinkingCapState =
    if (debugOverride ?: verified) {
        ThinkingCapState(capped = true, open = THINKING_CHANNEL_HEADER, close = THINKING_CLOSE_MARKER, delimiterName = "real")
    } else {
        ThinkingCapState(capped = false, open = "<|think|>", close = "<|/think|>", delimiterName = "production")
    }

/**
 * The one budget of a capped pass, and so the least room it needs (#2884). It is far below the [THINKING_BUDGET_TOKENS] cut, so
 * the cap ends the thought first; a cut would cost a blank retry and a rebuild. Larger budgets are not proven on a phone.
 */
internal const val THINKING_CAP_TOKENS = 512

/**
 * Chooses how one pass thinks from the room left in the window (#2884).
 *
 * [headroomTokens] is [ContextWindowManager.promptFitHeadroom]: the room after the fixed prompt, the prompt sent this turn and
 * the reply reserve ([ContextWindowManager.RESPONSE_RESERVE]). [toolResultReserve] is the room that this pass must keep for a
 * load_skill result, because the thought and the result share the headroom. Then:
 * - the blank-response retry: OFF;
 * - full room ([ContextWindowManager.THINKING_MIN_HEADROOM_TOKENS] or more): ON, with no cap (as before #2884);
 * - less room: CAPPED at [THINKING_CAP_TOKENS] when that and [toolResultReserve] both fit, otherwise OFF.
 */
fun chooseThinkingPlan(headroomTokens: Int, blankRetry: Boolean = false, toolResultReserve: Int = 0): ThinkingPlan = when {
    blankRetry -> ThinkingPlan(ThinkingChoice.OFF, null)
    headroomTokens >= ContextWindowManager.THINKING_MIN_HEADROOM_TOKENS -> ThinkingPlan(ThinkingChoice.ON, null)
    headroomTokens - toolResultReserve >= THINKING_CAP_TOKENS -> ThinkingPlan(ThinkingChoice.CAPPED, THINKING_CAP_TOKENS)
    else -> ThinkingPlan(ThinkingChoice.OFF, null)
}

/**
 * The LiteRT thinking config for a pass's budget (#2884). Every budget passed to LiteRT goes through [safeTokenCount].
 * Null means no budget: LiteRT's default, as before #2884.
 */
@OptIn(ExperimentalApi::class)
internal fun thinkingConfigFor(budgetTokens: Int?): ThinkingConfig? =
    budgetTokens?.let { ThinkingConfig(enableThinking = true, thinkingTokenBudget = safeTokenCount(it)) }
