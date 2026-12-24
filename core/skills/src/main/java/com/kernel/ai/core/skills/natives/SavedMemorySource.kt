package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.inference.diagnostics.IntentRoute

/** Words of a request to save, and words too weak to show that two texts are about the same thing. */
private val NOT_ABOUT_THE_FACT = listOf(
    "remember", "remembers", "save", "saved", "store", "keep", "note", "memory", "mind", "yes", "yeah", "yep", "sure", "no",
    "can", "could", "would", "will", "should", "like", "want", "need", "know", "tell", "told", "say",
    "there", "here", "also", "too", "all", "some", "any", "one", "thing", "something", "fact",
).mapTo(HashSet(), ForgetText.Companion::stem)

/**
 * Which stored messages may be named as the source of a saved memory (#1828). A model save comes from a turn that need not
 * state the fact ("Remember that", "yes"), so its message must share a content word with [savedText]. Null means no check:
 * on every other route the message is the user's own statement.
 */
internal fun sourceCheck(route: IntentRoute, savedText: String, userName: String?): ((String) -> Boolean)? {
    if (route != IntentRoute.LLM_TOOL) return null
    val words = ForgetText(savedText).bare - NOT_ABOUT_THE_FACT
    // Almost every saved text holds the user's name, so the name counts only when it is the fact.
    val fact = (words - ForgetText(userName.orEmpty()).bare).ifEmpty { words }
    return { message -> (ForgetText(message).bare - NOT_ABOUT_THE_FACT).any { w -> fact.any { ForgetText.sameWord(w, it) } } }
}
