package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.FallThrough
import com.kernel.ai.core.skills.intent.IntentContractRegistry

/**
 * The mutating-tool gate for one framed turn (ADR 0023, PR 2a).
 *
 * A framed fall-through hands the turn to the model without a command. For that turn the model can read but cannot
 * change anything: `save_memory` and `run_js` are refused, a `run_intent` to a mutating intent is refused, and so is a
 * `run_intent` to an intent that a framed payload reads to. Tools not listed in [READ_ONLY_SKILLS] are refused too.
 *
 * [KernelAIToolSet] checks this at dispatch. [SkillExecutor] checks it for legacy text tool calls. A refusal is a plain
 * message, never an exception.
 */
class FramedTurnGate(
    private val contracts: IntentContractRegistry,
    val framedIntents: Set<String> = emptySet(),
    /** The text the model sees for this framed turn (the hand-off), so the send path needs no extra local (H1, L-b). */
    val handOffText: String? = null,
    /**
     * True for a framed turn (the model reads only). False for an unframed hand-off after a joined request ran some of
     * its clauses (ADR 0023 step 2): only [ranIntents] and [framedIntents] are refused, so the model cannot run a clause
     * a second time.
     */
    val readOnly: Boolean = true,
    /** The intents that a joined request's clauses already ran this turn. */
    val ranIntents: Set<String> = emptySet(),
    /**
     * The intents whose clause failed this turn. The model may not claim them done, so a retry is refused with
     * [REFUSAL], not [ALREADY_DONE].
     */
    val failedIntents: Set<String> = emptySet(),
    /** The saves that a clause stored this turn, as (intent, values): a repeat of one is answered, not stored again (#2956 H1). */
    savedThisTurn: List<Pair<String, String>> = emptyList(),
) {
    private val saved = savedThisTurn.toMutableList()

    /** True when [intentName] already stored these values this turn. Compared after normalising (see [sameFact]). */
    fun isRepeat(intentName: String, values: String): Boolean =
        saved.any { (intent, stored) -> intent == intentName && sameFact(stored, values) }

    /** Records a save that stored this turn, so a later repeat in the same generation is answered. */
    fun recordSave(intentName: String, values: String) {
        saved += intentName to values
    }

    /**
     * The refusal for a call to the skill [skillName], or null when the call may run. [intentName] is the target of a
     * `run_intent` call.
     */
    fun refusalForSkill(skillName: String, intentName: String? = null): String? = when {
        skillName == RUN_INTENT_SKILL -> refusalForIntent(intentName)
        // #2956: a save that a clause already stored this turn may be followed by another save. A repeat of the same fact is
        // answered by KernelAIToolSet with ALREADY_SAVED, before this gate; a different fact goes through.
        skillName in SAVE_SKILLS && skillName in ranIntents -> null
        !readOnly ->
            if (skillName in ranIntents || skillName in failedIntents || skillName in framedIntents) refusalFor(skillName) else null
        skillName in READ_ONLY_SKILLS -> null
        else -> REFUSAL
    }

    /** The refusal for a `run_intent` call to [intentName], or null when it may run. */
    fun refusalForIntent(intentName: String?): String? = when {
        intentName == null -> REFUSAL
        intentName in ranIntents -> ALREADY_DONE
        intentName in failedIntents -> REFUSAL
        !readOnly -> if (intentName in framedIntents) REFUSAL else null
        contracts.mutates(intentName) || intentName in framedIntents -> REFUSAL
        else -> null
    }

    private fun refusalFor(name: String): String = if (name in ranIntents) ALREADY_DONE else REFUSAL

    companion object {
        /** Shown to the user when a framed turn's tool call is refused. Plain words, nothing about internals. */
        const val REFUSAL = "I can't do that in this reply. Ask for it in its own message and I'll help then."

        /** Shown when a joined request's clause already ran and the model tries it again. */
        const val ALREADY_DONE = "I've already done that."

        /** Shown to the model when it saves again after the save already ran this turn (#2956). */
        const val ALREADY_SAVED = "That's already saved. Answer what the user asked next."

        private val SAVE_SKILLS = setOf("save_memory", "save_important_date")

        private const val RUN_INTENT_SKILL = "run_intent"

        /** Skills that only read. A framed turn may call them. */
        val READ_ONLY_SKILLS: Set<String> = setOf(
            "load_skill",
            "get_weather",
            "get_weather_gps",
            "query_wikipedia",
            "search_memory",
            "get_system_info",
            "convert_currency",
        )

        /**
         * The hand-off text of a framed turn: the note (what already ran or is waiting), then the hand-off text. The
         * model receives this in place of the full message, and the engine history keeps this too. A framed payload's
         * text is never part of it.
         */
        /** The intents that store something (#2956 H1): a repeat of one is answered, never a terminal failure. */
        val STORE_INTENTS: Set<String> = setOf("save_important_date", "add_to_list", "add_reminder")

        private val FACT_STOP = setOf("is", "are", "the", "a", "an", "that", "this", "it", "its", "s", "my", "your", "his", "her", "their", "our")

        /**
         * The fact's words, for a repeat check: the subject is dropped ("my", "Nick's"), punctuation and case are ignored, and
         * the small words of a sentence do not count. "my gate code is 7719." and "Nick's gate code is 7719" are one fact.
         */
        internal fun sameFact(a: String, b: String): Boolean = factWords(a) == factWords(b)

        private fun factWords(content: String): Set<String> {
            val trimmed = content.trim()
            val first = trimmed.substringBefore(' ')
            val body = if (first.equals("my", ignoreCase = true) || first.endsWith("'s") || first.endsWith("\u2019s")) {
                trimmed.substringAfter(' ', "")
            } else {
                trimmed
            }
            return body.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() && it !in FACT_STOP }.toSet()
        }

        /** The values of a save's JSON parameters, joined in order, so a repeat check can compare them (#2956 H1). */
        internal fun factValues(parameters: String): String? {
            val values = Regex(":\\s*\"([^\"]*)\"|:\\s*([^,}\\]]+)").findAll(parameters)
                .map { (it.groupValues[1].ifEmpty { it.groupValues[2] }).trim() }
                .filter { it.isNotEmpty() }
                .toList()
            return values.takeIf { it.isNotEmpty() }?.joinToString(" ")
        }

        /** The text the search index holds for a hand-off: the hand-off itself, never the note (#2956). */
        fun indexText(fallThrough: FallThrough): String = fallThrough.handOff ?: fallThrough.input

        /**
         * The hand-off text of a framed turn: the note (what already ran or is waiting), then the hand-off text. The model
         * receives this in place of the full message, and the engine history keeps this too. A framed payload's text is never
         * part of it.
         */
        fun handOffText(fallThrough: FallThrough): String =
            listOfNotNull(
                fallThrough.handOffNote?.takeIf { it.isNotBlank() }?.let { "[System: $it]" },
                fallThrough.handOff ?: fallThrough.input,
            ).joinToString("\n\n")
    }
}
