package com.kernel.ai.core.memory.profile

import android.util.Log
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.diagnostics.DebugVerboseLog
import java.text.Normalizer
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
- Copy names and places exactly as written; never add a country, region, surname or other detail the user didn't say
- Do not include markdown, explanation, or code fences — return only the JSON object
- If no information is available for a field, omit it entirely
- Preserve valuable non-name context: project relationships ("for this application", "developer of this application"), app references ("building an Android app called Jandal AI"), employer context, and any other useful facts
        """.trimIndent()

        // Strip markdown code fences the model may produce despite instructions
        private val CODE_FENCE = Regex("""^```(?:json)?\s*|\s*```$""")

        // A word is a run of letters, digits or combining marks (ICU-safe classes)
        private val WORD = Regex("""[\p{L}\p{N}\p{M}]+""")
        private val MARKS = Regex("""\p{M}+""")
        private val WHITESPACE = Regex("""\s+""")

        /**
         * Post-check (#2540): the model must not add words to a location.
         * - No location from the model: null. The parser is not consulted, so "I'm from the
         *   marketing team" does not save "the marketing team".
         * - Otherwise, the longest leading word-prefix of the model's location that appears as whole
         *   words in [freeText] (ignoring case and diacritics) is kept, in the user's own spelling.
         *   "Hamilton, Canada" for "...Hamilton with my wife" gives "Hamilton".
         * - If no prefix matches, the heuristic parser's location (read from the user's text) is the
         *   last resort.
         */
        internal fun keepLocationFromInput(location: String?, freeText: String): String? {
            if (location == null) return null
            val words = WORD.findAll(location).map { it.value }.toList()
            if (words.isEmpty()) return null
            // A one-word prefix is accepted only as the first comma-separated part of the model's
            // location ("Hamilton" from "Hamilton, Canada"), so "New" from "New Plymouth" is not.
            val firstPartIsOneWord = location.contains(',') &&
                WORD.findAll(location.substringBefore(',')).count() == 1
            for (count in words.size downTo 1) {
                if (count == 1 && words.size > 1 && !firstPartIsOneWord) break
                matchInInput(words.take(count), freeText)?.let { return it }
            }
            return UserProfileParser.parse(freeText).location
        }
        /** The user's spelling of [location] words if they match whole words in [freeText], else null. */
        private fun matchInInput(location: List<String>, freeText: String): String? {
            val wanted = location.map { foldWord(it) }
            if (wanted.isEmpty()) return null
            val words = WORD.findAll(freeText).toList()
            for (start in 0..words.size - wanted.size) {
                val matches = wanted.indices.all { foldWord(words[start + it].value) == wanted[it] }
                if (matches) {
                    val first = words[start].range.first
                    val last = words[start + wanted.size - 1].range.last
                    return freeText.substring(first, last + 1).replace(WHITESPACE, " ")
                }
            }
            return null
        }
        /** Lowercase, with diacritics removed ("Taupō" -> "taupo"). */
        private fun foldWord(word: String): String =
            Normalizer.normalize(word, Normalizer.Form.NFD).replace(MARKS, "").lowercase()
    }

    /**
     * #3299: the loaded model runs at default precision ([InferenceEngine.isReducedPrecisionLoad]), so [extract] does not ask
     * it. A wrong number in the copy would stay, because the copy is stored and the chat prompt prefers it.
     */
    val isSkippedForPrecision: Boolean get() = inferenceEngine.isReady.value && inferenceEngine.isReducedPrecisionLoad

    /**
     * Extract structured profile from [freeText] using the on-device LLM.
     *
     * @return Parsed [UserProfileYaml], or null if the engine is not ready, [isSkippedForPrecision], or extraction fails.
     */
    suspend fun extract(freeText: String): UserProfileYaml? {
        if (!inferenceEngine.isReady.value) {
            Log.d(TAG, "Profile LLM extraction skipped — engine not ready")
            return null
        }
        if (isSkippedForPrecision) {
            Log.i(TAG, "Profile LLM extraction skipped — engine loaded at default precision")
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
                Log.d(
                    TAG,
                    if (DebugVerboseLog.active()) "Profile LLM extraction succeeded:\n${result.toYaml()}"
                    else "Profile LLM extraction succeeded (yamlLen=${result.toYaml().length})",
                )
            } else {
                Log.w(
                    TAG,
                    if (DebugVerboseLog.active()) "Profile LLM extraction: JSON parse failed. Raw response:\n$raw"
                    else "Profile LLM extraction: JSON parse failed (rawLen=${raw.length})",
                )
            }
            result
        } catch (e: Exception) {
            Log.w(TAG, "Profile LLM extraction failed: ${e.javaClass.simpleName}")
            null
        }
    }
}
