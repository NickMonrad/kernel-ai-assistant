package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.inference.diagnostics.DebugVerboseLog
import com.kernel.ai.core.skills.FramedTurnGate
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.FallThrough
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.ToolPresentation
import com.kernel.ai.core.skills.natives.UnknownIntentReplies
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

private const val TAG = "KernelAI"

/** What one clause did when the chat ran it (ADR 0023 step 2). */
sealed interface ClauseOutcome {
    data class Done(
        val intentName: String,
        val reply: String,
        val spoken: String?,
        val requestJson: String,
        val presentation: ToolPresentation?,
        /** The text a memory save really stored (#2956), or null for any other clause. */
        val savedMemory: String? = null,
    ) : ClauseOutcome

    /**
     * The clause failed. Its message is its bubble, and the next clause still runs. [lockRefused] marks a refusal by the
     * lock gate, whose message the turn has already shown (see the turn's lock-hold bookkeeping).
     */
    data class Failed(val intentName: String, val message: String, val lockRefused: Boolean = false) : ClauseOutcome

    /** The clause goes to the model: a fall-through that the model answers, or a fallback the skill hands off. */
    data object HandOff : ClauseOutcome

    /** A required slot is missing. The run stops here and the question is asked. */
    data class AskSlot(val request: PendingSlotRequest) : ClauseOutcome

    /** The lock-screen gate held the clause. The run stops here. */
    data class Held(val text: String) : ClauseOutcome

    /** A permission is needed first. The permission card stops the run, as a question does (owner, 18 Dec 2026, PR #2723). */
    data class NeedsCapability(
        val result: SkillResult.CapabilityRequired,
        val intentName: String,
        val params: Map<String, String>,
    ) : ClauseOutcome

    /** A plain answer that is not a failure, such as "You don't have a packing list yet." It is shown as a bubble, not a card. */
    data class Answered(val intentName: String, val text: String) : ClauseOutcome

    /**
     * The clause opened another app: an SMS or email draft, or a call. The run stops after it, and the rest are named
     * (owner, 18 Dec 2026, PR #2723 review).
     */
    data class LeftApp(val intentName: String, val reply: String, val requestJson: String) : ClauseOutcome
}

/**
 * Runs one [RouteResult.RegexMatch] or [RouteResult.NeedsSlot] clause, exactly as it would run alone. An exception other
 * than cancellation is caught by the runner and becomes that clause's [ClauseOutcome.Failed].
 */
fun interface ClauseExecutor {
    suspend fun execute(result: RouteResult): ClauseOutcome
}

/**
 * The result of one joined request.
 *
 * [ran] holds one outcome per clause that ran, in order. [ranIntents] are the intents that ran (done, or left the app).
 * [failedIntents] are the intents whose clause failed: the model must not claim them done. [stop] is the outcome that
 * ended the run (a slot, a hold, a permission or an app launch). [notRun] names every clause that did not run: the
 * commands after the stop, plus any fall-through or classifier clause, or hand-off outcome, that came before it. Those
 * never reach the model when the run stops. [handOff] is the fall-through for the model, or null when nothing was left to
 * hand off. After a stop other than a hold it has the later clauses that only the model can answer (#2956), so
 * "I've fallen" after a permission card is still answered. [cancelled] is true when the turn was cancelled between clauses.
 */
data class ClauseReport(
    val ran: List<ClauseOutcome>,
    val ranIntents: Set<String>,
    val failedIntents: Set<String>,
    val stop: ClauseOutcome?,
    val notRun: List<String>,
    val handOff: FallThrough?,
    val cancelled: Boolean = false,
)

/**
 * Runs the clauses of a joined request one at a time, in the order said (ADR 0023 step 2, owner decision D1).
 *
 * Each clause goes through [ClauseExecutor], so the lock gate and the skill checks apply per clause. A slot, a hold or a
 * permission stops the run, and the clauses after it are named as not run. A failed clause does not stop the others.
 * A clause that falls through or classifies joins the model's hand-off and never runs in place. A turn id runs once:
 * a retry or a recomposition gets null back.
 */
class ClauseTurnRunner {
    private val startedTurns = mutableSetOf<String>()

    /**
     * [isCancelled] is the chat's Stop for this turn. It is checked before each clause, as the coroutine's cancellation is:
     * Stop ends the clauses not yet run, and names them.
     */
    suspend fun run(
        turnId: String,
        clauses: RouteResult.Clauses,
        exec: ClauseExecutor,
        isCancelled: () -> Boolean = { false },
    ): ClauseReport? {
        if (!startedTurns.add(turnId)) return null
        val list = clauses.clauses
        val ran = mutableListOf<ClauseOutcome>()
        val ranIntents = linkedSetOf<String>()
        val failedIntents = linkedSetOf<String>()
        // Indexes of the clauses that go to the model (fall-through, classifier, or a HandOff outcome), in clause order.
        val handIndexes = mutableListOf<Int>()
        var stop: ClauseOutcome? = null
        var stopAt = -1
        for ((index, clause) in list.withIndex()) {
            if (!currentCoroutineContext().isActive || isCancelled()) {
                return ClauseReport(ran, ranIntents, failedIntents, null, list.drop(index).map { it.text }, null, cancelled = true)
            }
            when (val result = clause.result) {
                is RouteResult.RegexMatch, is RouteResult.NeedsSlot -> {
                    val outcome = executeOrFail(exec, result)
                    ran += outcome
                    when (outcome) {
                        is ClauseOutcome.Done -> ranIntents += outcome.intentName
                        is ClauseOutcome.LeftApp -> {
                            // The app is open, so the rest wait for the user. The run stops here.
                            ranIntents += outcome.intentName
                            stop = outcome
                            stopAt = index
                        }
                        is ClauseOutcome.Failed -> failedIntents += outcome.intentName
                        // A memory save that only asked a question stored nothing, so the model may still save (#2956).
                        is ClauseOutcome.Answered -> if (outcome.intentName != FramedTurnGate.SAVE_MEMORY_SKILL) ranIntents += outcome.intentName
                        ClauseOutcome.HandOff -> handIndexes += index
                        is ClauseOutcome.AskSlot, is ClauseOutcome.Held, is ClauseOutcome.NeedsCapability -> {
                            stop = outcome
                            stopAt = index
                        }
                    }
                }
                is RouteResult.FallThrough, is RouteResult.ClassifierMatch -> handIndexes += index
                is RouteResult.Clauses -> error("clauses never nest")
            }
            if (stop != null) break
        }
        if (stop != null) {
            // A held action waits for the user's yes, so nothing reaches the model beside it. After any other stop the later
            // clauses that only the model can answer still go to it (#2956). The rest are named as not run.
            val answered = if (stop is ClauseOutcome.Held) {
                emptyList()
            } else {
                list.indices.filter { it > stopAt && (list[it].result is FallThrough || list[it].result is RouteResult.ClassifierMatch) }
            }
            val notRun = list.indices.filter { it in handIndexes || (it > stopAt && it !in answered) }.map { list[it].text }
            val handOff = if (stop is ClauseOutcome.Held) null else handOffOf(clauses, answered, ran)
            return ClauseReport(ran, ranIntents, failedIntents, stop, notRun, handOff)
        }
        return ClauseReport(ran, ranIntents, failedIntents, null, emptyList(), handOffOf(clauses, handIndexes, ran))
    }

    /** The clauses at [indexes], plus the router's own hand-off (#2956), as one turn for the model. Null when there is nothing. */
    private fun handOffOf(clauses: RouteResult.Clauses, indexes: List<Int>, ran: List<ClauseOutcome>): FallThrough? {
        val handTexts = indexes.map { clauses.clauses[it].text } + listOfNotNull(clauses.handOff?.let { it.handOff ?: it.input })
        val fallThroughs = indexes.mapNotNull { clauses.clauses[it].result as? FallThrough }
        return handTexts.takeIf { it.isNotEmpty() }?.let { texts ->
            val said = ran.filterIsInstance<ClauseOutcome.Done>().mapNotNull { it.spoken ?: it.reply }
            FallThrough(
                input = texts.joinToString(". "),
                handOff = texts.joinToString(". "),
                frame = clauses.handOff?.frame ?: fallThroughs.firstNotNullOfOrNull { it.frame },
                framedIntents = fallThroughs.flatMap { it.framedIntents }.toSet() + (clauses.handOff?.framedIntents.orEmpty()),
                handOffNote = said.takeIf { it.isNotEmpty() }?.joinToString(" "),
            )
        }
    }

    /** A clause that throws is that clause's failure. Cancellation is not a failure: it still ends the turn. */
    private suspend fun executeOrFail(exec: ClauseExecutor, result: RouteResult): ClauseOutcome =
        try {
            exec.execute(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val name = when (result) {
                is RouteResult.RegexMatch -> result.intent.intentName
                is RouteResult.NeedsSlot -> result.intent.intentName
                else -> "unknown"
            }
            // The message is for the log only (#3178), and it can hold the user's words, so release logs get the class.
            Log.e(TAG, "ClauseTurnRunner: $name threw ${e::class.simpleName}", e.takeIf { DebugVerboseLog.active() })
            ClauseOutcome.Failed(name, UnknownIntentReplies.GENERIC_REPLY)
        }
}
