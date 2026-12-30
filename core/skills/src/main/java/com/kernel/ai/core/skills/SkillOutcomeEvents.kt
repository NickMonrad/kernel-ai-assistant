package com.kernel.ai.core.skills

import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.inference.diagnostics.IntentOutcome
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.natives.NativeIntentHandler

/**
 * Records one outcome event per skill call (#1870). Every path that runs a skill goes through
 * [execute] or [record], so direct chat/actions calls and LLM tool calls produce the same event.
 *
 * `run_intent` is skipped: [NativeIntentHandler] records the intent it dispatches, with the route.
 */
object SkillOutcomeEvents {

    suspend fun execute(
        skill: Skill,
        arguments: Map<String, String>,
        route: IntentRoute,
        outsideChat: Boolean = false,
        voiceHandoffQuery: String? = null,
        sourceMessageIds: List<String> = emptyList(),
    ): SkillResult = execute(
        skill,
        SkillCall(skill.name, arguments, route = route, sourceMessageIds = sourceMessageIds),
        outsideChat,
        voiceHandoffQuery,
    )

    /** Runs [call] and records its outcome. Used by the Gemma native tool path with its token budget (#1870). */
    suspend fun execute(
        skill: Skill,
        call: SkillCall,
        outsideChat: Boolean = false,
        voiceHandoffQuery: String? = null,
    ): SkillResult {
        // #2673: the one gate before any skill runs. A refused or held call never reaches skill.execute.
        // An outside-chat caller (widget, Actions) cannot take a spoken yes and never writes the chat's hold. A voice
        // quick action ([voiceHandoffQuery]) hands a HIGH call to chat, which asks and takes the spoken answer.
        val held = LockedActionGate.check(call, outsideChat, voiceHandoffQuery)
        return (held ?: skill.execute(call).also {
            OutsideContent.note(call)
            RemovalRuns.note(call, it)
            if (!outsideChat) StartedContacts.note(call, it)
        }).also { record(call, it) }
    }

    fun record(call: SkillCall, result: SkillResult) {
        if (call.skillName == RUN_INTENT) return
        val outcome = NativeIntentHandler.intentOutcomeOf(result)
        JandalEvents.record(
            "skill",
            call.skillName,
            "route" to call.route,
            "success" to (outcome == IntentOutcome.SUCCESS),
            "outcome" to outcome,
        )
    }

    private const val RUN_INTENT = "run_intent"
}
