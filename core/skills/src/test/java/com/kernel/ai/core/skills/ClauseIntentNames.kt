package com.kernel.ai.core.skills

/**
 * The intent names of a route, one per clause in order (a single route is a one-element list). A fall-through or a
 * text-only result gives null in its place. Used by router tests that assert a joined request (ADR 0023 PR a2.2).
 */
internal fun clauseIntents(result: QuickIntentRouter.RouteResult): List<String?> {
    fun name(r: QuickIntentRouter.RouteResult): String? = when (r) {
        is QuickIntentRouter.RouteResult.RegexMatch -> r.intent.intentName
        is QuickIntentRouter.RouteResult.ClassifierMatch -> r.intent.intentName
        is QuickIntentRouter.RouteResult.NeedsSlot -> r.intent.intentName
        else -> null
    }
    return if (result is QuickIntentRouter.RouteResult.Clauses) result.clauses.map { name(it.result) } else listOf(name(result))
}
