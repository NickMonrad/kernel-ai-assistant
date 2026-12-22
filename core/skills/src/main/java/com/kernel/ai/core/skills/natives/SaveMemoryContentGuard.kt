package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.QuickIntentRouter.Companion.QuickIntent

private val SAVE_MEMORY_META_RE = Regex(
    """\b(?:wants|asked|would\s+like|wants\s+me)\s+to\s+(?:remember|save|store|keep)\b""",
    RegexOption.IGNORE_CASE,
)
private val SAVE_MEMORY_UNRESOLVED_RE = Regex(
    """\b(?:this|that|it|these|those|them)\s+is\s+important\b""",
    RegexOption.IGNORE_CASE,
)
private val SAVE_MEMORY_LEADING_PRONOUN_RE = Regex("""^(?:this|that|it|these|those|them)\b""", RegexOption.IGNORE_CASE)

/** A sentence break followed by more text: the earlier sentence gives a leading pronoun its referent (#2951). */
private val SAVE_MEMORY_SENTENCE_BREAK_RE = Regex("""[.?!]\s+\S""")
private val SAVE_MEMORY_SHORT_RECIPE_RE = Regex(
    """^(?:(?:the|this|that)\s+)?(?:[\p{L}\d'’.-]+\s+){0,2}recipe(?:\s+to\s+memory)?$""",
    RegexOption.IGNORE_CASE,
)

internal fun clarificationPromptForSaveMemory(rawContent: String, userName: String?): String? {
    val trimmed = rawContent.trim().trim('"')
    if (trimmed.isBlank()) return "What would you like me to remember?"

    val normalized = normaliseSaveContent(trimmed, userName).trim()
    val lower = normalized.lowercase()

    if (SAVE_MEMORY_META_RE.containsMatchIn(lower)) {
        return "What would you like me to remember?"
    }
    if (SAVE_MEMORY_UNRESOLVED_RE.containsMatchIn(lower)) {
        return "What would you like me to remember?"
    }
    // #2951: "It is only a test fact. My test gate code is 1357." (a statement kept in front of a save) has its referent in the
    // first sentence, so a leading pronoun only counts when the content is one sentence.
    if (SAVE_MEMORY_LEADING_PRONOUN_RE.containsMatchIn(lower) && !SAVE_MEMORY_SENTENCE_BREAK_RE.containsMatchIn(normalized)) {
        return "What would you like me to remember?"
    }

    val words = lower.split(Regex("\\s+")).filter { it.isNotBlank() }
    if (words.size <= 4 && SAVE_MEMORY_SHORT_RECIPE_RE.matches(lower)) {
        return "Do you want me to remember the full recipe, or a specific fact about it?"
    }

    return null
}

private val SAVE_MEMORY_WHITESPACE_RUN_RE = Regex("\\s+")
private val SAVE_MEMORY_USER_POSSESSIVE_RE = Regex("^(?:the\\s+)?user['’]s\\s+", RegexOption.IGNORE_CASE)

/**
 * #2516 — "list" followed by a place word ("my list is on the fridge, behind the magnets", "... in the drawer",
 * "... next to the calendar") is a location memory, not a dictated list.
 */
private val SAVE_MEMORY_LIST_LOCATION_RE = Regex(
    """\blist\s*(?:is|are|was|were)?\s*(?:on|in|at|under|behind|inside|next|near|beside|by|above|below|over|off|from|into|onto|between)\b""",
    RegexOption.IGNORE_CASE,
)

/**
 * #2516 — the router's dictated-list add_to_list intent for [rawContent], or null when it is not a dictated list.
 * Reuses [router] (the #2488 patterns) so the detector is the same one the router uses. A third-person "Nick's list",
 * "Nick’s list", "The user's list" or "User's list" is read as "my list" first. Never throws: any failure is null,
 * which saves normally.
 */
internal fun dictatedListIntent(
    router: QuickIntentRouter,
    rawContent: String,
    userName: String?,
): QuickIntent? = try {
    // Runs of whitespace are collapsed first: the router's regexes are slow on a long run of spaces before a word
    // ("my" + 20,000 spaces + "list"), and collapsing does not change what they match.
    val collapsed = rawContent.trim().trim('"').replace(SAVE_MEMORY_WHITESPACE_RUN_RE, " ")
    val firstPerson = firstPersonForListRouting(collapsed, userName)
    if (SAVE_MEMORY_LIST_LOCATION_RE.containsMatchIn(firstPerson)) {
        null
    } else {
        val intent = when (val result = router.routePayload(firstPerson, QuickIntentRouter.PayloadKind.MemoryContent)) {
            is QuickIntentRouter.RouteResult.RegexMatch -> QuickIntent(result.intent.intentName, result.intent.params)
            is QuickIntentRouter.RouteResult.NeedsSlot -> QuickIntent(result.intent.intentName, result.intent.params)
            else -> null
        }
        intent?.takeIf { it.action == "add_to_list" }
    }
} catch (e: Exception) {
    null
}

private fun firstPersonForListRouting(text: String, userName: String?): String {
    val byUserWord = text.replaceFirst(SAVE_MEMORY_USER_POSSESSIVE_RE, "my ")
    val name = userName?.trim().orEmpty()
    if (name.isEmpty()) return byUserWord
    return byUserWord.replaceFirst(Regex("^${Regex.escape(name)}['’]s\\s+", RegexOption.IGNORE_CASE), "my ")
}

/**
 * #2516 — the question for a dictated list with no list named. The items go in the reply so the next turn ("shopping")
 * has them. One item is "this", several are "these".
 */
internal fun dictatedListQuestion(items: String): String {
    val single = !items.contains(", ")
    return if (single) {
        "Which list should I add this to? Item: $items."
    } else {
        "Which list should I add these to? Items: $items."
    }
}
