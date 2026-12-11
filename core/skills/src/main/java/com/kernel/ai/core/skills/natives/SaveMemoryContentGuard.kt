package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.skills.QuickIntentRouter

private val SAVE_MEMORY_META_RE = Regex(
    """\b(?:wants|asked|would\s+like|wants\s+me)\s+to\s+(?:remember|save|store|keep)\b""",
    RegexOption.IGNORE_CASE,
)
private val SAVE_MEMORY_UNRESOLVED_RE = Regex(
    """^(?:this|that|it|these|those|them)\b|\b(?:this|that|it|these|those|them)\s+is\s+important\b""",
    RegexOption.IGNORE_CASE,
)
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

    val words = lower.split(Regex("\\s+")).filter { it.isNotBlank() }
    if (words.size <= 4 && SAVE_MEMORY_SHORT_RECIPE_RE.matches(lower)) {
        return "Do you want me to remember the full recipe, or a specific fact about it?"
    }

    return null
}

/**
 * #2516 — a dictated list is never a memory. Gemma sometimes passes "here is my list: apples, bread, cheese" (or the
 * third-person "Nick's list: ...") to save_memory after the router fell through. This reuses the router's dictated-list
 * detector (#2488, the add_to_list patterns) and returns the list question instead of saving. Null means save normally.
 * Never throws: a detector failure falls through to the normal save.
 */
internal fun dictatedListPromptForSaveMemory(rawContent: String, userName: String?): String? = try {
    // Runs of whitespace are collapsed first: the router's regexes are slow on a long run of spaces before a word
    // ("my" + 20,000 spaces + "list" takes minutes), and collapsing does not change what they match.
    val trimmed = rawContent.trim().trim('"').replace(SAVE_MEMORY_WHITESPACE_RUN_RE, " ")
    // The router's patterns need "my", so a third-person "Nick's list is ..." is read as "my list is ...".
    val asFirstPerson = userName?.trim()?.takeIf { it.isNotEmpty() }?.let { name ->
        trimmed.replaceFirst(Regex("^${Regex.escape(name)}'s ", RegexOption.IGNORE_CASE), "my ")
    } ?: trimmed
    val isDictatedList = QuickIntentRouter.matchQuickIntent(asFirstPerson)?.action == "add_to_list"
    if (isDictatedList) "Which list should I add these to?" else null
} catch (e: Exception) {
    null
}

private val SAVE_MEMORY_WHITESPACE_RUN_RE = Regex("\\s+")
