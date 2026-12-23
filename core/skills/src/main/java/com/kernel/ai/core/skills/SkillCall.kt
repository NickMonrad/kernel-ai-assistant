package com.kernel.ai.core.skills

import com.kernel.ai.core.inference.diagnostics.IntentRoute
/**
 * A parsed skill invocation.
 */
data class SkillCall(
    val skillName: String,
    val arguments: Map<String, String>, // all args as strings; skills coerce as needed
    /** Maximum estimated token cost for the complete load_skill tool-result envelope. */
    val maxToolResultTokens: Int? = null,
    /** Layer that chose this call; recorded on the outcome event (#1870). */
    val route: IntentRoute = IntentRoute.OTHER,
    /**
     * Ids of the user's chat messages this call came from, for a saved memory's sources (#1828). Empty outside a chat. For a
     * model call they are only candidates: the save links one that shares a word with the saved text.
     */
    val sourceMessageIds: List<String> = emptyList(),
    /** The chat whose model turn made this call, or null outside a model turn (#2452). */
    val conversationId: String? = null,
    /** The caller already ran this skill's check on the text and it passed, so the skill does not run it again (#2452). */
    val alreadyChecked: Boolean = false,
)
