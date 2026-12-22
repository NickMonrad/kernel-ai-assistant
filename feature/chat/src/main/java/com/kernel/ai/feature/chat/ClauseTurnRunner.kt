package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.FallThrough
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.ToolPresentation
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import kotlinx.coroutines.CancellationException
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
        /** The values a store intent stored (#2956 H1); null for other intents. */
        val saved: String? = null,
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
 * clauses after the stop, plus any fall-through or classifier clause, or hand-off outcome, that came before it. Those
 * never reach the model when the run stops. [handOff] is the fall-through for the model, or null when the run stopped or
 * nothing was left to hand off. [cancelled] is true when the turn was cancelled between clauses.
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
                        // An answer that stored nothing (a save that asked a question) is not a run intent (#2956).
                        is ClauseOutcome.Answered -> if (outcome.intentName !in STORE_INTENTS) ranIntents += outcome.intentName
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
        // The clauses that go to the model, as one hand-off (its note names what ran).
        fun handOffFor(indexes: List<Int>): FallThrough? {
            val texts = indexes.map { list[it].text }
            if (texts.isEmpty()) return null
            val fallThroughs = indexes.mapNotNull { list[it].result as? FallThrough }
            val said = ran.filterIsInstance<ClauseOutcome.Done>().mapNotNull { it.spoken ?: it.reply }
            return FallThrough(
                input = texts.joinToString(". "),
                handOff = texts.joinToString(". "),
                frame = clauses.handOff?.frame ?: fallThroughs.firstNotNullOfOrNull { it.frame },
                framedIntents = fallThroughs.flatMap { it.framedIntents }.toSet() + (clauses.handOff?.framedIntents.orEmpty()),
                handOffNote = said.takeIf { it.isNotEmpty() }?.joinToString(" "),
            )
        }
        if (stop != null && stop !is ClauseOutcome.Held) {
            // #2956 H2: a permission card, a missing detail or an app launch stops the commands, but the clauses AFTER the stop that
            // go to the model still answer (a help call is never left unanswered). The clauses before the stop keep their
            // earlier rule: they are named as not run. The commands after the stop are named as not run too.
            val later = list.indices.filter { it > stopAt }
            val laterHand = later.filter { list[it].result is FallThrough || list[it].result is RouteResult.ClassifierMatch }
            val notRun = list.indices.filter { it in handIndexes || (it > stopAt && it !in laterHand) }.map { list[it].text }
            return ClauseReport(ran, ranIntents, failedIntents, stop, notRun, handOffFor(laterHand))
        }
        if (stop != null) {
            // Nothing reaches the model after a hold, so the clauses that were to go there are named as not run too.
            val notRun = list.indices.filter { it in handIndexes || it > stopAt }.map { list[it].text }
            return ClauseReport(ran, ranIntents, failedIntents, stop, notRun, null)
        }
        return ClauseReport(ran, ranIntents, failedIntents, null, emptyList(), handOffFor(handIndexes))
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
            ClauseOutcome.Failed(name, e.message ?: "Sorry, that didn't work.")
        }
}

/** The intents that store something (#2956): an answer from one of these did not store, so it is not a run intent. */
private val STORE_INTENTS = setOf("save_memory", "save_important_date", "add_to_list", "add_reminder")
