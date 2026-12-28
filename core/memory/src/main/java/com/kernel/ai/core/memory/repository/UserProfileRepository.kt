package com.kernel.ai.core.memory.repository

import android.util.Log
import com.kernel.ai.core.inference.diagnostics.DebugVerboseLog
import com.kernel.ai.core.memory.dao.UserProfileDao
import com.kernel.ai.core.memory.entity.UserProfileEntity
import com.kernel.ai.core.memory.profile.ProfileRemovals
import com.kernel.ai.core.memory.profile.ProfileText
import com.kernel.ai.core.memory.profile.UserProfileExtractionUseCase
import com.kernel.ai.core.memory.profile.UserProfileParser
import com.kernel.ai.core.memory.profile.UserProfileYaml
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UserProfileRepository @Inject constructor(
    private val dao: UserProfileDao,
    private val extractionUseCase: UserProfileExtractionUseCase,
) {
    /** Max character length — roughly 500 tokens. Enforced on save. */
    val maxLength = 2000

    /** Observe the current profile text (empty string when not set). */
    fun observe(): Flow<String> = dao.observe().map { it?.profileText ?: "" }

    /** Observe the structured profile (null when not parsed or empty). */
    fun observeStructured(): Flow<UserProfileYaml?> = dao.observe().map { structureOf(it) }

    /** Get the current profile text once (empty string when not set). */
    suspend fun get(): String = dao.get()?.profileText ?: ""

    /** Get the structured profile (null when not yet parsed). */
    suspend fun getStructured(): UserProfileYaml? = structureOf(dao.get())

    /** Null when nothing is left in it, as for a stored `{"name":"null"}` (#3159): callers then use the text. */
    private fun structureOf(entity: UserProfileEntity?): UserProfileYaml? =
        entity?.structuredJson?.let { UserProfileYaml.fromJson(it) }?.takeUnless { it.isEmpty() }

    /**
     * Get the structured profile, parsing the raw text with [UserProfileParser] when the stored
     * structure is not yet populated (the same fallback as [getName]). Empty when no profile is set.
     */
    suspend fun getStructuredOrParsed(): UserProfileYaml =
        getStructured() ?: UserProfileParser.parse(get())

    /**
     * Get the user's name from the structured profile, falling back to heuristic
     * parsing of the raw profile text if [structuredJson] is not yet populated.
     * Returns null if no name can be determined.
     */
    suspend fun getName(): String? {
        val structuredName = getStructured()?.name
        if (structuredName != null) return structuredName
        val profileText = get()
        val parsedName = UserProfileParser.parse(profileText).name
        if (parsedName == null) {
            Log.w(
                "KernelAI",
                "UserProfileRepository.getName(): both paths returned null " +
                    "(profileText length=${profileText.length}). " +
                    "Profile may not contain a recognisable name field.",
            )
        }
        return parsedName
    }

    /**
     * Save [text] as the user profile. Trims to [maxLength] if needed.
     * Attempts LLM-based extraction (#374 Phase 2b) first; falls back to heuristic regex
     * if the inference engine is not ready. If the model is not asked because it runs at default precision (#3299), no
     * structure is stored: the parser can drop part of a sentence, and callers use the text without a structure.
     * The parsed YAML is logged to logcat (tag KernelAI)
     * so device testing can validate output via `adb logcat -s KernelAI`.
     * Pass an empty string to effectively clear the profile content.
     */
    suspend fun save(text: String) {
        val trimmed = text.take(maxLength)
        val removalsAtStart = ProfileRemovals.count()
        val extracted = extractionUseCase.extract(trimmed)
        val textOnly = extracted == null && extractionUseCase.isSkippedForPrecision
        val parsed = extracted
            ?: if (textOnly) UserProfileYaml() else UserProfileParser.parse(trimmed).also { fallback ->
                Log.d(
                    "KernelAI",
                    if (DebugVerboseLog.active()) "Profile regex fallback:\n${fallback.toYaml()}"
                    else "Profile regex fallback (yamlLen=${fallback.toYaml().length})",
                )
            }
        do {
            // A forget may have run during the extraction: what it removed is not written back (#3009).
            val removals = ProfileRemovals.count()
            val removed = ProfileRemovals.since(removalsAtStart)
            val kept = if (removed.isEmpty()) trimmed else ProfileText.withoutLike(trimmed, removed)
            val structure = if (textOnly || kept == trimmed) parsed else UserProfileParser.parse(kept)
            dao.upsert(
                UserProfileEntity(
                    profileText = kept,
                    updatedAt = System.currentTimeMillis(),
                    structuredJson = if (structure.isEmpty()) null else structure.toJson(),
                )
            )
        } while (ProfileRemovals.count() != removals)
    }

    /**
     * Writes [text] with the regex parse only, at once, with no LLM extraction (#2530). A save runs this first, so the
     * text is kept even if the caller is cancelled during [save]'s extraction; [save] then upgrades the structure.
     */
    suspend fun saveRaw(text: String) {
        val trimmed = text.take(maxLength)
        // Keeps an existing structure, so an LLM-quality one is not downgraded while extraction runs. The kept structuredJson
        // can go stale if extraction never finishes: the new text is then saved with the old structure until the next save.
        // [save] stores none at default precision (#3299), so the old one goes here too.
        val structured = if (extractionUseCase.isSkippedForPrecision) null else dao.get()?.structuredJson
            ?: UserProfileParser.parse(trimmed).takeIf { !it.isEmpty() }?.toJson()
        dao.upsert(
            UserProfileEntity(
                profileText = trimmed,
                updatedAt = System.currentTimeMillis(),
                structuredJson = structured,
            )
        )
    }

    /** Remove the profile entirely. */
    suspend fun clear() = dao.clear()
}
