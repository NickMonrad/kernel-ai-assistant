package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.FallThrough
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.ToolPresentation
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

/** What one clause did when the chat ran it (ADR 0023 step 2). */
sealed interface ClauseOutcome {
    data class Done(
        val intentName: String,
        val reply: String,
        val spoken: String?,
        val requestJson: String,
        val presentation: ToolPresentation?,
    ) : ClauseOutcome

    /** The clause failed. Its message is its bubble, and the next clause still runs. */
    data class Failed(val intentName: String, val message: String) : ClauseOutcome

    /** The clause goes to the model: a fall-through that the model answers, or a fallback the skill hands off. */
    data object HandOff : ClauseOutcome

    /** A required slot is missing. The run stops here and the question is asked. */
    data class AskSlot(val request: PendingSlotRequest) : ClauseOutcome

    /** The lock-screen gate held the clause. The run stops here. */
    data class Held(val text: String) : ClauseOutcome

    /** A permission is needed first. The run stops here. */
    data class NeedsCapability(val result: SkillResult.CapabilityRequired) : ClauseOutcome
}

/** Runs one [RouteResult.RegexMatch] or [RouteResult.NeedsSlot] clause, exactly as it would run alone. */
fun interface ClauseExecutor {
    suspend fun execute(result: RouteResult): ClauseOutcome
}

/**
 * The result of one joined request.
 *
 * [ran] holds one outcome per clause that ran, in order. [stop] is the outcome that ended the run (a slot, a hold or a
 * permission), and [notRun] names the clause texts after it. [handOff] is the fall-through for the model, or null when
 * the run stopped or nothing was left to hand off. [cancelled] is true when the turn was cancelled between clauses.
 */
data class ClauseReport(
    val ran: List<ClauseOutcome>,
    val ranIntents: Set<String>,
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

    suspend fun run(turnId: String, clauses: RouteResult.Clauses, exec: ClauseExecutor): ClauseReport? {
        if (!startedTurns.add(turnId)) return null
        val list = clauses.clauses
        val ran = mutableListOf<ClauseOutcome>()
        val ranIntents = linkedSetOf<String>()
        val handTexts = mutableListOf<String>()
        var stop: ClauseOutcome? = null
        var stopAt = -1
        for ((index, clause) in list.withIndex()) {
            if (!currentCoroutineContext().isActive) {
                return ClauseReport(ran, ranIntents, null, list.drop(index).map { it.text }, null, cancelled = true)
            }
            when (val result = clause.result) {
                is RouteResult.RegexMatch, is RouteResult.NeedsSlot -> {
                    val outcome = exec.execute(result)
                    ran += outcome
                    when (outcome) {
                        is ClauseOutcome.Done -> ranIntents += outcome.intentName
                        is ClauseOutcome.Failed -> ranIntents += outcome.intentName
                        ClauseOutcome.HandOff -> handTexts += clause.text
                        is ClauseOutcome.AskSlot, is ClauseOutcome.Held, is ClauseOutcome.NeedsCapability -> {
                            stop = outcome
                            stopAt = index
                        }
                    }
                }
                is RouteResult.FallThrough, is RouteResult.ClassifierMatch -> handTexts += clause.text
                is RouteResult.Clauses -> error("clauses never nest")
            }
            if (stop != null) break
        }
        if (stop != null) {
            return ClauseReport(ran, ranIntents, stop, list.drop(stopAt + 1).map { it.text }, null)
        }
        val fallThroughs = list.mapNotNull { it.result as? FallThrough }
        val handOff = handTexts.takeIf { it.isNotEmpty() }?.let { texts ->
            val said = ran.filterIsInstance<ClauseOutcome.Done>().mapNotNull { it.spoken ?: it.reply }
            FallThrough(
                input = texts.joinToString(". "),
                handOff = texts.joinToString(". "),
                frame = clauses.handOff?.frame ?: fallThroughs.firstNotNullOfOrNull { it.frame },
                framedIntents = fallThroughs.flatMap { it.framedIntents }.toSet() + (clauses.handOff?.framedIntents.orEmpty()),
                handOffNote = said.takeIf { it.isNotEmpty() }?.joinToString(" "),
            )
        }
        return ClauseReport(ran, ranIntents, null, emptyList(), handOff)
    }
}
