package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.memory.repository.MemorySearchResult

/**
 * Debug builds only (#3401, spike): prompt changes that may stop the smaller model from losing track of what a follow-up
 * is about. All are off by default, and then every prompt is the same as without this file. The choice is kept in memory,
 * so a restart of the app turns them off again. A new choice counts from the next new chat.
 */
object FollowUpPromptTrial {
    enum class Change {
        /** The heading of the profile says that the profile is about the user and nobody else. */
        PROFILE,

        /** A later question that points back gets only the found facts that fit it or the last exchange: [fitsFollowUp]. */
        LEAN,
    }

    @Volatile
    private var chosen: Set<Change> = emptySet()

    /** The changes that are on. Always empty in a release build. */
    val active: Set<Change> get() = if (BuildConfig.DEBUG) chosen else emptySet()

    /** Turns on exactly the changes named in [names] ("lean,profile"); "off" or "" turns all off. False, and no change, for an unknown name. */
    fun choose(names: String): Boolean {
        val words = names.split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() && it != "OFF" }
        val changes = words.map { word -> Change.entries.firstOrNull { it.name == word } ?: return false }
        chosen = changes.toSet()
        return true
    }

    /** The active changes as one word for the log: "off" or "profile+lean". */
    fun label(): String = active.sorted().joinToString("+") { it.name.lowercase() }.ifEmpty { "off" }

    internal fun profileHeading(): String = if (Change.PROFILE in active) LABELLED_PROFILE_HEADING else PROFILE_HEADING

    /**
     * What decides whether a found fact goes in front of [question], or null when every found fact does: with the change
     * off, on a first question, and for a question that does not point back.
     */
    internal fun factFilter(question: String, lastExchange: List<String>, userName: String?): ((MemorySearchResult) -> Boolean)? {
        val filters = Change.LEAN in active && lastExchange.isNotEmpty() && pointsBack(question)
        if (BuildConfig.DEBUG) Log.d("KernelAI", "followup_trial changes=${label()} filters_facts=$filters")
        if (!filters) return null
        val chatWords = contentWords((lastExchange + question).joinToString("\n"), userName)
        return { fact ->
            fitsFollowUp(fact, chatWords, userName).also {
                if (BuildConfig.DEBUG) Log.d("KernelAI", "followup_trial fact source=${fact.source} kept=$it")
            }
        }
    }

    internal const val PROFILE_HEADING = "[User Profile]"
    internal const val LABELLED_PROFILE_HEADING =
        "[User Profile — facts about the user only. They say nothing about the other people, places and things in this chat.]"
}

private const val MAX_FOLLOW_UP_CHARS = 80
private val QUESTION_OPENING_REGEX = Regex(
    """^(?:(?:and|so|but|ok|okay)\s+)?(?:what|who|how|why|when|where|which|is|are|was|were|do|does|did|has|have|had|can|could|will|would)(?:'s)?\b""",
)
private val PRONOUN_REGEX = Regex("""\b(?:he|she|him|her|his|hers|it|its|they|them|their)\b""")

/** "there" as a place: the last word, or before a time. */
private val PLACE_THERE_REGEX = Regex("""(?:^|\s)(\S+)\s+there(?:\s+(?:in|at|during|now|today|these\s+days)\b.*)?$""")

/** Words before "there" that make it "there is": "how many planets are there". */
private val EXISTS_WORDS = setOf("is", "are", "was", "were", "be", "been")

/** A short question that points at something said before: "how many people live there", "when was she born". */
internal fun pointsBack(text: String): Boolean {
    val lower = text.lowercase().replace('’', '\'').trim().trimEnd('?', '!', '.', ' ')
    if (lower.length > MAX_FOLLOW_UP_CHARS || !QUESTION_OPENING_REGEX.containsMatchIn(lower)) return false
    if (PRONOUN_REGEX.containsMatchIn(lower)) return true
    val before = PLACE_THERE_REGEX.find(lower)?.groupValues?.get(1) ?: return false
    return before !in EXISTS_WORDS
}
