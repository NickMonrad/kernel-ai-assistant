package com.kernel.ai.core.inference

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

/**
 * Resets per 30 turns and turns kept per reset, for the old chars * 4/7 replay count and the native one (#2880). The chats
 * are made up, the token count is [GemmaLikeTokenizer], and the reset rule copies the ViewModel's: a plain turn resets when
 * the projection passes the trigger, a tool turn when it does not fit, and the turn after a tool-turn reset replays again.
 */
class ReplayCadenceSimulationTest {

    private enum class Chat { PROSE, DIGITS, TOOLS }

    private class Turn(val user: String, val reply: String, val tool: Boolean, val thinking: String, val rag: String) {
        val exchange = GemmaLikeTokenizer.count(user) + GemmaLikeTokenizer.count(reply)
    }

    private class Replay(val turns: Int, val tokens: Int)

    private data class Result(val resets: Double, val kept: Double, val replayed: Double)

    private val manager = ContextWindowManager()

    private fun chat(kind: Chat, seed: Int): List<Turn> {
        val random = Random(seed)
        val text = ReplayTestText(random)
        return List(TURNS) {
            val digits = kind == Chat.DIGITS && random.nextInt(10) < 6
            val tool = kind == Chat.TOOLS && random.nextInt(2) == 0
            Turn(
                user = if (digits) text.digits(random.nextInt(60, 300)) else text.prose(random.nextInt(40, 250)),
                reply = when {
                    digits -> text.digits(random.nextInt(150, 700))
                    tool -> text.prose(random.nextInt(60, 300))
                    else -> text.prose(random.nextInt(250, 1500))
                },
                tool = tool,
                thinking = text.prose(random.nextInt(600, 2600)),
                // For a tool turn, the tool call and its result.
                rag = if (tool) text.json(random.nextInt(100, 700)) else text.prose(random.nextInt(0, 1050)),
            )
        }
    }

    /** Main before #2880: the budget filled at chars * 4/7, the newest turn cut when it does not fit. */
    private fun oldReplay(history: List<ReplayTurn>, budget: Int): Replay {
        var remaining = budget
        var kept = 0
        var tokens = 0
        for (turn in history.asReversed()) {
            val cost = manager.conservativeTokenEstimate(turn.user) + manager.conservativeTokenEstimate(turn.assistant)
            if (cost > remaining) {
                if (kept > 0) break
                val chars = (remaining * 1.75 / 2).toInt()
                return Replay(1, GemmaLikeTokenizer.count(turn.user.take(chars)) + GemmaLikeTokenizer.count(turn.assistant.take(chars)))
            }
            kept++
            tokens += GemmaLikeTokenizer.count(turn.user) + GemmaLikeTokenizer.count(turn.assistant)
            remaining -= cost
        }
        return Replay(kept, tokens)
    }

    private fun newReplay(history: List<ReplayTurn>, budget: Int, fraction: Double): Replay {
        val kept = manager.selectHistory(history, budget, cap = (budget * fraction).toInt())
        return Replay(kept.size, kept.sumOf { GemmaLikeTokenizer.count(it.user) + GemmaLikeTokenizer.count(it.assistant) })
    }

    private fun run(chat: List<Turn>, fixedPrompt: Int, counted: Boolean, replay: (List<ReplayTurn>, Int) -> Replay): Triple<Int, Int, Int> {
        val history = mutableListOf<ReplayTurn>()
        var context = fixedPrompt
        var lastGrowth = 0
        var lastRag = 0
        var replayNext = false
        var resets = 0
        var kept = 0
        var replayed = 0
        chat.forEachIndexed { index, turn ->
            val userEstimate = manager.conservativeTokenEstimate(turn.user)
            val toolPrompt = TOOL_RULES + ContextWindowManager.COMPACT_RUN_INTENT_ENVELOPE_TOKENS
            val next = maxOf(lastGrowth, if (turn.tool) toolPrompt else userEstimate + lastRag)
            val full = if (turn.tool) {
                ContextWindowManager.promptFitHeadroom(WINDOW, context, next) < 0
            } else {
                context + next > ContextWindowManager.resetTriggerTokens(WINDOW)
            }
            val reset = index > 0 && (full || replayNext)
            replayNext = false
            if (reset) {
                val reserve = if (turn.tool) toolPrompt else ContextWindowManager.episodicBudget(WINDOW)
                val result = replay(
                    history,
                    ContextWindowManager.turnReplayBudget(WINDOW, fixedPrompt, userEstimate + reserve, ReplayBudgetMode.TRIGGER),
                )
                resets++
                kept += result.turns
                replayed += result.tokens
                context = fixedPrompt + result.tokens
                replayNext = turn.tool
            }
            val rag = GemmaLikeTokenizer.count(turn.rag)
            val thinks = !turn.tool &&
                ContextWindowManager.promptFitHeadroom(WINDOW, context, rag + userEstimate) >= ContextWindowManager.THINKING_MIN_HEADROOM_TOKENS
            val notReplayed = INSTRUCTIONS + turn.rag + if (thinks) turn.thinking else ""
            val growth = turn.exchange + GemmaLikeTokenizer.count(notReplayed) + if (turn.tool) TOOL_RULES else 0
            context += growth
            lastRag = if (turn.tool) 0 else rag
            // As in the app: no growth is known for the first turn after a rebuild, and a tool turn's is not the exchange's.
            lastGrowth = if (reset || index == 0) 0 else growth
            history += ReplayTurn(
                turn.user,
                turn.reply,
                if (counted && !turn.tool) exchangeReplayTokens(lastGrowth, turn.user, turn.reply, notReplayed) else null,
            )
        }
        return Triple(resets, kept, replayed)
    }

    private fun average(chats: List<List<Turn>>, fixedPrompt: Int, counted: Boolean, replay: (List<ReplayTurn>, Int) -> Replay): Result {
        val runs = chats.map { run(it, fixedPrompt, counted, replay) }
        val resets = runs.sumOf { it.first }.toDouble()
        return Result(resets / CHATS, runs.sumOf { it.second } / resets, runs.sumOf { it.third } / resets)
    }

    @Test
    fun `the capped native count stays within the reset tolerance of main in every chat kind`() {
        val lines = mutableListOf<String>()
        val worse = mutableListOf<String>()
        for (kind in Chat.entries) {
            val chats = List(CHATS) { chat(kind, seed = it) }
            for (fixed in FIXED_PROMPTS) {
                fun report(name: String, result: Result): Result = result.also { lines += "$fixed $kind $name $it" }
                fun native(fraction: Double, counted: Boolean = true) =
                    average(chats, fixed, counted) { history, budget -> newReplay(history, budget, fraction) }
                val old = report("main", average(chats, fixed, counted = false) { history, budget -> oldReplay(history, budget) })
                val capped = report("capped", native(ContextWindowManager.REPLAY_CAP_FRACTION))
                // A restored chat from before the stored counts.
                val uncounted = report("uncounted", native(ContextWindowManager.REPLAY_CAP_FRACTION, counted = false))
                val uncapped = report("uncapped", native(1.0))
                // The limit applies at today's prompt size. The other size is printed for the prompt diet (#2879).
                if (fixed != MEASURED_PROMPT) continue
                val limit = old.resets * (1 + RESET_TOLERANCE)
                if (capped.resets > limit || uncounted.resets > limit) worse += lines.takeLast(4)
                if (kind == Chat.PROSE) {
                    assertTrue(uncapped.resets > limit, "the cap is not needed:\n" + lines.joinToString("\n"))
                    assertTrue(capped.kept >= old.kept * 1.4, "the cap gives prose too little:\n" + lines.joinToString("\n"))
                }
            }
        }
        println(lines.joinToString("\n"))
        assertTrue(worse.isEmpty(), "over the reset tolerance:\n${worse.joinToString("\n")}")
    }

    private companion object {
        const val WINDOW = 7000
        const val TURNS = 30
        const val CHATS = 200
        const val TOOL_RULES = 420

        /** The native prefill of the fixed prompt, from the #1594 design note. */
        const val MEASURED_PROMPT = 2515

        /** The measured prompt, and the estimate after the prompt diet (#2879). */
        val FIXED_PROMPTS = listOf(MEASURED_PROMPT, 1700)

        /**
         * How many more resets than main the capped replay may cause. At the same prompt size, more replayed history always
         * leaves less room before the next reset, so "no more resets" would mean "no more history". 5% is under one more reset
         * in 60 turns of prose, for about 50% more turns kept (coordinator decision on PR #3094).
         */
        const val RESET_TOLERANCE = 0.05
        const val INSTRUCTIONS = "[System: Do not greet the user again.]\n\n[System: Answer directly without calling a tool.]\n\n"
    }
}
