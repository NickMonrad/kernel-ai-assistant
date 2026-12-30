package com.kernel.ai.core.skills

import java.util.concurrent.atomic.AtomicLong

/**
 * Counts the tool runs that really removed, cancelled or stopped something of the user's (#2920). [SkillOutcomeEvents.execute] is the
 * one place every tool runs, for the model and for the router, so it notes the run here. The chat compares [count] with its
 * value at the start of the turn: only when it went up may a reply say "I've cancelled your alarm".
 */
object RemovalRuns {
    private const val RUN_INTENT = "run_intent"
    private val runs = AtomicLong()

    /** Every tool that can remove, cancel or stop a thing Jandal keeps. A test fails when a new tool is not sorted into this set or out of it. */
    internal val REMOVING_INTENTS = setOf(
        "cancel_alarm", "cancel_timer", "cancel_timer_named", "pause_stopwatch", "reset_stopwatch", "remove_from_list",
        "remove_important_date", "confirm_forget_memory",
    )

    /** How these tools report a removal: "Removed milk from your shopping list.", "Okay, I deleted 2 chat summaries." */
    private val REPORTS_REMOVAL = Regex("^(?:okay, )?(?:i )?(?:removed|deleted|forgotten|stopped|cancelled|cleared)\\b", RegexOption.IGNORE_CASE)

    fun note(call: SkillCall, result: SkillResult) {
        // A direct reply can also be a question or a miss: "Which alarm should I cancel?", "No timers running."
        val hasRemoved = result is SkillResult.Success || (result is SkillResult.DirectReply && REPORTS_REMOVAL.containsMatchIn(result.content))
        if (!hasRemoved) return
        val tool = if (call.skillName == RUN_INTENT) {
            call.arguments["intent_name"]?.let { KernelAIToolSet.resolveRunIntentName(it) }
        } else {
            call.skillName
        }
        if (tool in REMOVING_INTENTS) runs.incrementAndGet()
    }

    /** The number of removals so far, in every chat: a claim may be kept without need, but a true one is never lost. */
    fun count(): Long = runs.get()
}
