package com.kernel.ai.core.skills
import android.util.Log
import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.skills.natives.NativeIntentHandler

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Executes a skill by name with the given arguments via [SkillRegistry].
 */
@Singleton
class SkillExecutor @Inject constructor(
    private val registry: SkillRegistry,
) {
    /**
     * Runs the skill named in [rawOutput]. A call in a framed turn ([framedTurn] set) that the [FramedTurnGate] refuses
     * returns a [SkillResult.Failure] with the gate's plain message, and the skill does not run (ADR 0023, PR 2a).
     * [sourceMessageIds]: see [SkillCall.sourceMessageIds]. [conversationId] is the chat the call came from (#2452).
     */
    suspend fun execute(
        rawOutput: String,
        framedTurn: FramedTurnGate? = null,
        sourceMessageIds: List<String> = emptyList(),
        conversationId: String? = null,
    ): SkillResult {
        val call = parseSkillCall(rawOutput)?.copy(route = IntentRoute.LLM_TOOL, sourceMessageIds = sourceMessageIds, conversationId = conversationId)
            ?: return SkillResult.ParseError(rawOutput, "Invalid JSON or missing 'name' field")

        // An unknown skill stays UnknownSkill (plain-text fallback), even in a framed turn (AGENTS.md hard constraint).
        val skill = registry.get(call.skillName)
            ?: return SkillResult.UnknownSkill(call.skillName)

        val memory = call.arguments["content"].orEmpty().takeIf { call.skillName == FramedTurnGate.SAVE_MEMORY_SKILL }
        framedTurn?.let { gate ->
            // #2956: the chat removes a repeat from the reply before it gets here; this keeps a missed one from being stored twice.
            when (memory?.let(gate::quietSaveAnswer)) {
                null -> Unit
                FramedTurnGate.ALREADY_SAVED -> return SkillResult.Success("That's already saved.")
                else -> return SkillResult.Success("I won't save that.")
            }
            // run_intent is checked under the name KernelAIToolSet would run, so an alias cannot slip past the gate.
            val intentName = call.arguments["intent_name"]?.let { KernelAIToolSet.resolveRunIntentName(it) }
            gate.refusalForSkill(call.skillName, intentName)?.let { refusal ->
                return SkillResult.Failure(call.skillName, refusal)
            }
        }

        val missingParams = skill.schema.required.filter { it !in call.arguments }
        if (missingParams.isNotEmpty()) {
            return SkillResult.ParseError(
                rawOutput,
                "Missing required parameters: ${missingParams.joinToString()}"
            )
        }

        return try {
            SkillOutcomeEvents.execute(skill, call).also {
                if (memory != null && it is SkillResult.Success) framedTurn?.recordSave(memory)
            }
        } catch (e: Exception) {
            Log.e("KernelAI", "SkillExecutor: ${call.skillName} failed", e)
            SkillResult.unexpected(call.skillName)
        }
    }

    private fun parseSkillCall(raw: String): SkillCall? {
        return try {
            val cleaned = raw.trim()
                .removePrefix("```json").removePrefix("```")
                .removeSuffix("```")
                .trim()
            val json = org.json.JSONObject(cleaned)
            val name = json.optString("name").takeIf { it.isNotBlank() } ?: return null
            val argsObj = json.optJSONObject("arguments") ?: org.json.JSONObject()
            // #3325 / #3330: read send and reminder alias keys in text tool calls, as runIntent does.
            val intentName = if (name == "run_intent") argsObj.optString("intent_name").takeIf { it.isNotBlank() }?.let { KernelAIToolSet.resolveRunIntentName(it) } else name
            val args = NativeIntentHandler.withReminderAliases(
                intentName.orEmpty(),
                NativeIntentHandler.withSendAliases(intentName.orEmpty(), argsObj.toolArguments()),
            ).mapValues { it.value.orEmpty() }
            // #3178: a memory in run_intent is a save_memory call, so it gets the framed gate's and the skill's checks for one.
            val memory = args.takeIf { name == "run_intent" }?.let(KernelAIToolSet::memoryInRunIntent)
            if (memory != null) SkillCall("save_memory", mapOf("content" to memory)) else SkillCall(skillName = name, arguments = args)
        } catch (e: Exception) {
            null
        }
    }
}
