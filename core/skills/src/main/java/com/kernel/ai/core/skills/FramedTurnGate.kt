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
     * a refusal, not [ALREADY_DONE].
     */
    val failedIntents: Set<String> = emptySet(),
    /** The memories a clause really stored this turn (#2956). A save that only asked a question is not one. */
    savedMemories: List<String> = emptyList(),
    /** The user's own name: "I'm allergic to nuts" and "Nick is allergic to nuts" are one fact (#2956). */
    private val userName: String? = null,
    /** The memory the user took back this turn (#2956). */
    takenBack: String? = null,
    /**
     * True when the model answers what was said after a command that ran (#3167). The user did ask for the command in its own
     * sentence, so a refusal does not tell them to.
     */
    val besideCommand: Boolean = false,
) {
    private val refusal = if (besideCommand) NOTHING_ELSE_DONE else REFUSAL

    // Per turn, not on the KernelAIToolSet singleton: resetTurnState runs after the clauses and would clear it there.
    private val savedFacts = savedMemories.flatMapTo(mutableSetOf()) { MemoryFactKey.sentenceKeys(it, userName) }

    private val takenBackFacts = takenBack?.let { MemoryFactKey.sentenceKeys(it, userName) }.orEmpty()

    /**
     * What the model is told, and the user is not, when a save of [content] must not run: the fact is stored already, or the
     * user took it back. Null when the save may go on to the usual checks.
     */
    fun quietSaveAnswer(content: String): String? = when {
        isRepeatSave(content) -> ALREADY_SAVED
        MemoryFactKey.sentenceKeys(content, userName).any { it in takenBackFacts } -> NOT_SAVED
        else -> null
    }

    /** The words of the memories really stored this turn, by a clause or by the model. Null when none was (#2956). */
    var savedMemory: String? = savedMemories.joinToString("\n").takeIf { it.isNotBlank() }
        private set

    /** True when a memory was really stored this turn (#2956). */
    val memorySaved: Boolean get() = savedMemory != null

    /** True when every sentence of [content] was already stored this turn, so the model's call is a repeat (#2956). */
    fun isRepeatSave(content: String): Boolean {
        val keys = MemoryFactKey.sentenceKeys(content, userName)
        return keys.isNotEmpty() && savedFacts.containsAll(keys)
    }

    /** Records a memory the model stored. Call it only for a real [SkillResult.Success]. */
    fun recordSave(content: String) {
        savedFacts += MemoryFactKey.sentenceKeys(content, userName)
        if (content.isNotBlank()) savedMemory = listOfNotNull(savedMemory, content).joinToString("\n")
    }

    /**
     * The reply when the model wrote nothing (#3167), or null when the gate has nothing to say about it. [refused]: what the gate told
     * the model when it refused a call.
     */
    fun replyWithoutText(refused: String?): String? = when {
        refused == ALREADY_DONE -> refused
        !besideCommand -> refused
        ranIntents.isEmpty() -> SAY_THE_REST_AGAIN
        else -> "I've done what you asked first. $SAY_THE_REST_AGAIN"
    }

    /** The turn's own words for the search index: the hand-off without its system note (#2956). */
    val indexText: String? = handOffText?.replace(HAND_OFF_NOTE_RE, "")

    /**
     * The refusal for a call to the skill [skillName], or null when the call may run. [intentName] is the target of a
     * `run_intent` call.
     */
    fun refusalForSkill(skillName: String, intentName: String? = null): String? = when {
        skillName == RUN_INTENT_SKILL -> refusalForIntent(intentName)
        // #2956: a second, different memory may be stored. The same one again never gets here (isRepeatSave).
        skillName == SAVE_MEMORY_SKILL && !readOnly && memorySaved -> null
        !readOnly ->
            if (skillName in ranIntents || skillName in failedIntents || skillName in framedIntents) refusalFor(skillName) else null
        skillName in READ_ONLY_SKILLS -> null
        else -> refusal
    }

    /** The refusal for a `run_intent` call to [intentName], or null when it may run. */
    fun refusalForIntent(intentName: String?): String? = when {
        intentName == null -> refusal
        intentName in ranIntents -> ALREADY_DONE
        intentName in failedIntents -> refusal
        !readOnly -> if (intentName in framedIntents) refusal else null
        contracts.mutates(intentName) || intentName in framedIntents -> refusal
        else -> null
    }

    private fun refusalFor(name: String): String = if (name in ranIntents) ALREADY_DONE else refusal

    companion object {
        /** Shown to the user when a framed turn's tool call is refused. Plain words, nothing about internals. */
        const val REFUSAL = "I can't do that in this reply. Ask for it in its own message and I'll help then."

        /** The refusal beside a command that ran (#3167). True whatever the model tried, and no advice on how to ask. */
        const val NOTHING_ELSE_DONE = "I haven't done anything else."

        /** The reply beside a command when the model has no words for the rest (#3167). It may matter, so the user is asked for it again. */
        const val SAY_THE_REST_AGAIN = "Tell me the rest again and I'll help."

        /** Shown when a joined request's clause already ran and the model tries it again. */
        const val ALREADY_DONE = "I've already done that."

        /** What the user may be told about a refused call. */
        val REFUSALS = setOf(REFUSAL, NOTHING_ELSE_DONE, ALREADY_DONE)

        /** The tool result for a memory that is already stored this turn. The model reads it; the user does not (#2956). */
        const val ALREADY_SAVED = "That's already saved. Answer what the user asked next."

        /** The tool result for a memory the user took back this turn (#2956). */
        const val NOT_SAVED = "The user does not want that saved. Answer what the user asked next."

        const val SAVE_MEMORY_SKILL = "save_memory"
        private const val RUN_INTENT_SKILL = "run_intent"
        private val HAND_OFF_NOTE_RE = Regex("^\\[System: [\\s\\S]*?\\]\\n\\n")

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
        fun handOffText(fallThrough: FallThrough): String =
            listOfNotNull(
                fallThrough.handOffNote?.takeIf { it.isNotBlank() }?.let { "[System: $it]" },
                fallThrough.handOff ?: fallThrough.input,
            ).joinToString("\n\n")
    }
}
