package com.kernel.ai.core.skills
import com.kernel.ai.core.inference.diagnostics.IntentRoute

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
     */
    suspend fun execute(rawOutput: String, framedTurn: FramedTurnGate? = null): SkillResult {
        val call = parseSkillCall(rawOutput)?.copy(route = IntentRoute.LLM_TOOL)
            ?: return SkillResult.ParseError(rawOutput, "Invalid JSON or missing 'name' field")

        // An unknown skill stays UnknownSkill (plain-text fallback), even in a framed turn (AGENTS.md hard constraint).
        val skill = registry.get(call.skillName)
            ?: return SkillResult.UnknownSkill(call.skillName)

        framedTurn?.let { gate ->
            // run_intent is checked under the name KernelAIToolSet would run, so an alias cannot slip past the gate.
            val intentName = call.arguments["intent_name"]?.let { KernelAIToolSet.resolveRunIntentName(it) }
            gate.refusalForSkill(call.skillName, intentName)?.let { refusal ->
                return SkillResult.Failure(call.skillName, refusal)
            }
            // #2956 H1, legacy text path: a save of a fact this turn already stored is answered, not stored again.
            if (call.skillName == "save_memory" && gate.isRepeat("save_memory", call.arguments["content"].orEmpty())) {
                return SkillResult.Success(FramedTurnGate.ALREADY_SAVED)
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
            SkillOutcomeEvents.execute(skill, call).also { outcome ->
                if (outcome is SkillResult.Success && framedTurn != null && call.skillName == "save_memory") {
                    framedTurn.recordSave("save_memory", call.arguments["content"].orEmpty())
                }
            }
        } catch (e: Exception) {
            SkillResult.Failure(call.skillName, e.message ?: "Unknown error")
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
            val args = mutableMapOf<String, String>()
            argsObj.keys().forEach { key -> args[key] = argsObj.optString(key) }
            SkillCall(skillName = name, arguments = args)
        } catch (e: Exception) {
            null
        }
    }
}
