package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.inference.JandalPersona

/**
 * Debug builds only (#3401, spike): prompt changes that may stop the smaller model from losing track of what a follow-up
 * is about. All are off by default, and then every prompt is the same as without this file. The choice is kept in memory,
 * so a restart of the app turns them off again. A new choice counts from the next new chat.
 */
object FollowUpPromptTrial {
    enum class Change {
        /** A later turn no longer says "Use the user's name occasionally". The first turn still does. */
        NAME,

        /** A question with "there", "she", "it" and the like gets the previous exchange in its prompt. */
        EXCHANGE,

        /** The heading of the profile says that the profile is about the user and nobody else. */
        PROFILE,

        /** A later turn has no greeting and name line at all, and the first turn no longer says "Do not say 'Morena'". */
        GREETING,

        /** A question with "there", "she", "it" and the like gets no found memories, as "what is it" and "who are they" already do. */
        LEAN,
    }

    @Volatile
    private var chosen: Set<Change> = emptySet()

    /** The changes that are on. Always empty in a release build. */
    val active: Set<Change> get() = if (BuildConfig.DEBUG) chosen else emptySet()

    /** Turns on exactly the changes named in [names] ("name,exchange"); "off" or "" turns all off. False, and no change, for an unknown name. */
    fun choose(names: String): Boolean {
        val words = names.split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() && it != "OFF" }
        val changes = words.map { word -> Change.entries.firstOrNull { it.name == word } ?: return false }
        chosen = changes.toSet()
        return true
    }

    /** The active changes as one word for the log: "off" or "name+exchange". */
    fun label(): String = active.sorted().joinToString("+") { it.name.lowercase() }.ifEmpty { "off" }

    internal fun profileHeading(): String = if (Change.PROFILE in active) LABELLED_PROFILE_HEADING else PROFILE_HEADING

    /** The greeting [instruction] of this turn, without its name line on a later turn. "Do not address the user by name" stays (#3055). */
    internal fun greeting(instruction: String, isFirstReply: Boolean): String {
        if (BuildConfig.DEBUG) Log.d("KernelAI", "followup_trial changes=${label()} first_reply=$isFirstReply")
        if (Change.GREETING in active) {
            return if (isFirstReply) {
                instruction.removePrefix(JandalPersona.NOT_MORNING_LINE)
            } else {
                JandalPersona.NO_NAME_LINE.takeIf { instruction.endsWith(it) }.orEmpty()
            }
        }
        return if (isFirstReply || Change.NAME !in active) instruction else instruction.removeSuffix(JandalPersona.NAME_USE_LINE).trimEnd()
    }

    /** The `[System: …]` block of the greeting, or nothing when no instruction is left. */
    internal fun greetingBlock(instruction: String, isFirstReply: Boolean): String =
        greeting(instruction, isFirstReply).let { if (it.isEmpty()) "" else "[System: $it]\n\n" }

    /** True when this later turn gets no found memories. Nothing decides who or what the question is about. */
    internal fun skipsFoundMemories(text: String): Boolean {
        val skips = Change.LEAN in active && pointsBack(text)
        if (BuildConfig.DEBUG) Log.d("KernelAI", "followup_trial changes=${label()} skips_memories=$skips")
        return skips
    }

    /** True when this turn gets the previous exchange although [prefersImmediateConversationContext] does not ask for it. */
    internal fun addsPreviousExchange(text: String): Boolean = Change.EXCHANGE in active && pointsBack(text)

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
