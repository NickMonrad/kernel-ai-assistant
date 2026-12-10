package com.kernel.ai.core.inference

import com.kernel.ai.core.inference.hardware.LOAD_SKILL_ENVELOPE_TOKENS
import com.kernel.ai.core.inference.hardware.TOOL_USE_PROMPT_TOKENS
import com.kernel.ai.core.inference.hardware.safeTokenCount

/**
 * Budget mode for a native history replay. See [ContextWindowManager.turnReplayBudget].
 */
enum class ReplayBudgetMode { RARE, TRIGGER, OVERFLOW_RECOVERY }

/**
 * Manages context window budget for LiteRT-LM conversations.
 *
 * After a reset (cancel, restore from Room), prior conversation turns must be re-injected
 * so the model has context. This class estimates token usage and selects which turns to
 * include within the available budget, scaled to the active context window size.
 *
 * Token estimation uses a conservative 3 chars/token heuristic to account
 * for code, punctuation, and non-English text.
 */
class ContextWindowManager {

    companion object {
        /** Reserved for the model's generated response. */
        const val RESPONSE_RESERVE = 1024

        /** Reserved for a tool turn's reply. Tool replies are short, so the window check reserves less than RESPONSE_RESERVE. */
        const val TOOL_REPLY_RESERVE = 512

        /** Conservative fallback overhead when no fixed-prompt estimate is available. */
        const val SYSTEM_OVERHEAD = 1400

        /** Conservative average tokens per (user + assistant) turn pair. */
        const val AVG_TOKENS_PER_TURN = 100

        /**
         * Tokens available for conversation history given [contextWindowSize].
         * [fixedPromptTokens] is the estimated system prompt plus native tool declaration cost.
         * The default preserves the conservative estimate for callers without a prompt estimate.
         * Clamped to zero so callers never receive a negative budget.
         */
        fun historyBudget(
            contextWindowSize: Int,
            fixedPromptTokens: Int = SYSTEM_OVERHEAD,
        ): Int = (contextWindowSize - RESPONSE_RESERVE - fixedPromptTokens.coerceAtLeast(0)).coerceAtLeast(0)

        /** Fraction of the context window at which the chat resets the native conversation proactively. */
        const val RESET_TRIGGER_FRACTION = 0.75

        /** Native context tokens that trigger a proactive reset for [contextWindowSize]. */
        fun resetTriggerTokens(contextWindowSize: Int): Int = (contextWindowSize * RESET_TRIGGER_FRACTION).toInt()

        /**
         * History budget for a replay after a reset. Sized to the reset trigger, not the full window:
         * a replay that lands above [resetTriggerTokens] would reset again on the next turn.
         * [fixedPromptTokens] is the estimated system prompt plus native tool declaration cost.
         * When the fixed prompt alone fills the trigger, the floor [MIN_REPLAY_HISTORY_TOKENS] keeps the
         * most recent turns, and the next turn may reset again.
         */
        fun replayHistoryBudget(
            contextWindowSize: Int,
            fixedPromptTokens: Int = SYSTEM_OVERHEAD,
        ): Int = (resetTriggerTokens(contextWindowSize) - RESPONSE_RESERVE - fixedPromptTokens.coerceAtLeast(0))
            .coerceAtLeast(MIN_REPLAY_HISTORY_TOKENS)

        /**
         * Prompt tokens a tool turn adds on top of the user text: the tool-use rules unless the turn is a personal-memory
         * or conversation recall, and the load_skill envelope only when [includeLoadSkillEnvelope] (#1703). A turn that
         * skips the envelope and still calls load_skill is bounded by the load_skill result budget; an oversized result
         * aborts with ContextBudgetExceeded.
         */
        fun toolTurnPromptTokens(includeToolUseRules: Boolean, includeLoadSkillEnvelope: Boolean): Int = safeTokenCount(
            (if (includeLoadSkillEnvelope) LOAD_SKILL_ENVELOPE_TOKENS else 0) +
                (if (includeToolUseRules) TOOL_USE_PROMPT_TOKENS else 0),
        )

        /**
         * History budget for the next native rebuild. [currentPromptTokens] (user text, anaphora block, RAG) is
         * sent after the replay, so it is reserved too (#2409). [mode] selects the budget:
         *
         * - [ReplayBudgetMode.RARE]: rebuilds not caused by the context filling up (eviction, reopen, prompt
         *   install, Stop, title generation). Full window minus the reply reserve and the fixed prompt, the same
         *   budget current main uses on GPU. The conservative cost is above the measured 1.7x token overcount
         *   (#2409), so the replay leaves room for the next turn. Its count can pass the reset trigger, which
         *   causes one proactive reset; that reset is TRIGGER-sized, so RARE never repeats in a streak.
         * - [ReplayBudgetMode.TRIGGER]: replays that recur (proactive or turn-count reset, tool and recall turns).
         *   Sized to the reset trigger, so the next turn does not reset again.
         * - [ReplayBudgetMode.OVERFLOW_RECOVERY]: TRIGGER halved, because an overflow means the estimate was wrong.
         *
         * The tool-turn prefix is reserved by the caller through [currentPromptTokens] (see [toolTurnPromptTokens]).
         * Not yet reserved: the greeting and turn instructions ChatViewModel sends after the replay. #2410 owns them.
         */
        fun turnReplayBudget(
            contextWindowSize: Int,
            fixedPromptTokens: Int = SYSTEM_OVERHEAD,
            currentPromptTokens: Int = 0,
            mode: ReplayBudgetMode,
        ): Int {
            val reserved = fixedPromptTokens.coerceAtLeast(0) + currentPromptTokens.coerceAtLeast(0)
            return when (mode) {
                ReplayBudgetMode.RARE -> historyBudget(contextWindowSize, reserved).coerceAtLeast(MIN_REPLAY_HISTORY_TOKENS)
                ReplayBudgetMode.TRIGGER -> replayHistoryBudget(contextWindowSize, reserved)
                ReplayBudgetMode.OVERFLOW_RECOVERY -> replayHistoryBudget(contextWindowSize, reserved) / 2
            }
        }

        /** Smallest replay history budget, in tokens. */
        const val MIN_REPLAY_HISTORY_TOKENS = 512

        /**
         * Maximum conversation turns to retain given [contextWindowSize].
         * Derived from the history token budget assuming [avgTokensPerTurn] per turn.
         * Acts as a hard ceiling that scales with the active model context window.
         */
        fun maxTurnsForContext(
            contextWindowSize: Int,
            avgTokensPerTurn: Int = AVG_TOKENS_PER_TURN,
        ): Int = (historyBudget(contextWindowSize) / avgTokensPerTurn).coerceAtLeast(4)

        /**
         * Token budget for RAG context block, scaled to [contextWindowSize].
         * 5% of the window, clamped to [200, 600] tokens.
         */
        fun episodicBudget(contextWindowSize: Int): Int =
            (contextWindowSize * 0.05).toInt().coerceIn(200, 600)

        private const val CHARS_PER_TOKEN = 3
    }

    /** Conservative token count estimate for [text]. */
    fun estimateTokens(text: String): Int = (text.length / CHARS_PER_TOKEN).coerceAtLeast(1)

    /**
     * Token count for budgeting native context: [estimateTokens] scaled by 1.75. LiteRT counted
     * 1.4–1.7× more tokens than [estimateTokens] on device (#2409), so this covers the measured under-count.
     */
    fun conservativeTokenEstimate(text: String): Int = (text.length * 4 / 7).coerceAtLeast(1)

    /**
     * Returns the most recent (user, assistant) pairs from [turns] that fit
     * within [budget] tokens, in chronological order. [conservative] costs turns with
     * [conservativeTokenEstimate] instead of [estimateTokens].
     *
     * When the most recent turn alone exceeds [budget] (e.g. a very long tool
     * result), it is included truncated rather than dropping all history. This
     * prevents complete context amnesia (#446) when a single large turn fills
     * the budget.
     */
    fun selectHistory(
        turns: List<Pair<String, String>>,
        budget: Int,
        conservative: Boolean = false,
    ): List<Pair<String, String>> {
        if (turns.isEmpty() || budget <= 0) return emptyList()
        val costOf: (String) -> Int = if (conservative) this::conservativeTokenEstimate else this::estimateTokens
        val charsPerToken = if (conservative) 1.75 else CHARS_PER_TOKEN.toDouble()
        var remaining = budget
        val result = ArrayDeque<Pair<String, String>>()
        for (turn in turns.reversed()) {
            val cost = costOf(turn.first) + costOf(turn.second)
            if (remaining < cost) {
                // If we haven't collected any turns yet, the most recent turn alone exceeds
                // the budget. Include it truncated so at least one turn of context survives.
                // Guard requires remaining >= 2: estimateTokens() has coerceAtLeast(1) so each
                // half costs minimum 1 token — a budget of 1 would produce 2 tokens (overflow).
                if (result.isEmpty() && remaining >= 2) {
                    val maxCharsEach = (remaining * charsPerToken / 2).toInt()
                    result.addFirst(turn.first.take(maxCharsEach) to turn.second.take(maxCharsEach))
                }
                break
            }
            result.addFirst(turn)
            remaining -= cost
        }
        return result
    }

    /**
     * Formats selected history turns as a context prefix to inject before
     * the user's current message. Returns blank string if [turns] is empty.
     */
    fun formatHistoryBlock(turns: List<Pair<String, String>>): String {
        if (turns.isEmpty()) return ""
        return buildString {
            appendLine("[Previous conversation]")
            for ((user, assistant) in turns) {
                appendLine("User: $user")
                appendLine("Assistant: $assistant")
            }
            appendLine("[End of previous conversation]")
            appendLine()
        }
    }

    /**
     * Extracts complete (user, assistant) pairs from a flat message list.
     * Incomplete trailing pairs (e.g. a user message with no response yet) are dropped.
     */
    fun extractTurns(messages: List<Pair<String, Boolean>>): List<Pair<String, String>> {
        // messages is list of (content, isUser)
        val result = mutableListOf<Pair<String, String>>()
        var i = 0
        while (i < messages.size - 1) {
            val (userContent, isUser) = messages[i]
            val (assistantContent, isAssistant) = messages[i + 1]
            if (isUser && !isAssistant) {
                result.add(userContent to assistantContent)
                i += 2
            } else {
                i++
            }
        }
        return result
    }

    /** Fraction of [historyBudget] consumed by [turns]. Values > 1.0 indicate overflow. */
    fun historyFillFraction(turns: List<Pair<String, String>>, contextWindowSize: Int): Float {
        val used = turns.sumOf { estimateTokens(it.first) + estimateTokens(it.second) }
        return used.toFloat() / historyBudget(contextWindowSize)
    }

}
