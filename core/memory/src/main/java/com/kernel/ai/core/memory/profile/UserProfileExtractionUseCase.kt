package com.kernel.ai.core.memory.profile

import android.util.Log
import com.kernel.ai.core.inference.InferenceEngine
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Phase 2b (#374): Extract structured user profile fields from free-text using the on-device LLM.
 *
 * Uses [InferenceEngine.generateOnce] — an isolated conversation that does not affect
 * the active chat KV cache. Falls back gracefully (returns null) if the engine is not
 * ready, so [UserProfileRepository] can fall back to the heuristic regex parser.
 *
 * The extracted [UserProfileYaml] is logged to logcat (tag KernelAI) at DEBUG level
 * so device testing can validate the parsed output via `adb logcat -s KernelAI`.
 */
@Singleton
class UserProfileExtractionUseCase @Inject constructor(
    private val inferenceEngine: InferenceEngine,
) {
    companion object {
        private const val TAG = "KernelAI"

        private val SYSTEM_PROMPT = """
You are a structured data extractor. Extract user profile information from the input text.

Return ONLY a JSON object using these fields (omit any field that is absent or unknown):
  "name"        – the person's given name or full name (string)
  "role"        – their job title or occupation (string, e.g. "software developer")
  "location"    – the place as the user wrote it (string, e.g. "I live in Hamilton" gives "Hamilton")
  "environment" – tools, devices, OS, apps, or infrastructure they use (array of strings, one item per tool/system)
  "context"     – hobbies, interests, family, or background facts (array of strings, one item per fact)
  "rules"       – preferences, tone instructions, or directives for the AI assistant (array of strings, one item per rule)
  "facts"       – miscellaneous profile facts that don't fit other fields (array of strings, one item per fact)

Rules for extraction:
- Each "facts" item must be a short, standalone fact (one sentence or phrase maximum)
- Do not invent information not present in the input
- Copy names, places and facts exactly as written; never add a country, region, surname or other detail the user didn't say
- Do not include markdown, explanation, or code fences — return only the JSON object
- If no information is available for a field, omit it entirely
- Preserve valuable non-name context: project relationships ("for this application", "developer of this application"), app references ("building an Android app called Jandal AI"), employer context, and any other useful facts
        """.trimIndent()

        // Strip markdown code fences the model may produce despite instructions
        private val CODE_FENCE = Regex("""^```(?:json)?\s*|\s*```$""")
    }

    /**
     * Extract structured profile from [freeText] using the on-device LLM.
     *
     * @return Parsed [UserProfileYaml], or null if the engine is not ready or extraction fails.
     */
    suspend fun extract(freeText: String): UserProfileYaml? {
        if (!inferenceEngine.isReady.value) {
            Log.d(TAG, "Profile LLM extraction skipped — engine not ready")
            return null
        }
        return try {
            val raw = inferenceEngine.generateOnce(
                prompt = freeText,
                systemPrompt = SYSTEM_PROMPT,
                thinkingEnabled = false,
                stopOnFirstJsonObject = true,
            )
            if (raw.isBlank()) {
                Log.w(TAG, "Profile LLM extraction returned blank response")
                return null
            }
            val json = CODE_FENCE.replace(raw.trim(), "").trim()
            val result = UserProfileYaml.fromJson(json)?.let {
                it.copy(location = keepLocationFromInput(it.location, freeText))
            }
            if (result != null) {
                Log.d(TAG, "Profile LLM extraction succeeded:\n${result.toYaml()}")
            } else {
                Log.w(TAG, "Profile LLM extraction: JSON parse failed. Raw response:\n$raw")
            }
            result
        } catch (e: Exception) {
            Log.w(TAG, "Profile LLM extraction failed: ${e.message}")
            null
        }
    }

    /**
     * Post-check (#2540): the model must not add words to a location. If the extracted
     * location appears verbatim in [freeText], keep it. Otherwise keep only its first
     * comma-separated part (e.g. "Hamilton, Canada" -> "Hamilton") when that part is in the
     * input. If even that is not in the input, drop the location.
     */
    private fun keepLocationFromInput(location: String?, freeText: String): String? {
        if (location == null) return null
        if (freeText.contains(location, ignoreCase = true)) return location
        val head = location.substringBefore(',').trim()
        return head.takeIf { it.isNotEmpty() && freeText.contains(it, ignoreCase = true) }
    }
}
