package com.kernel.ai.core.skills

import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.permissions.requiredReply
import com.kernel.ai.core.skills.natives.UnaskedSecrets
import com.kernel.ai.core.skills.natives.NativeIntentHandler
import com.kernel.ai.core.skills.natives.REST_NOT_SUPPORTED
import com.kernel.ai.core.skills.natives.SAVE_NOT_SUPPORTED
import com.kernel.ai.core.skills.natives.SearchMemorySkill
import com.kernel.ai.core.skills.natives.SECRET_NOT_SAVED
import com.kernel.ai.core.skills.natives.STATE_NOT_KEPT
import com.kernel.ai.core.skills.natives.SaveMemorySkill
import com.kernel.ai.core.skills.natives.UnknownIntentReplies
import com.kernel.ai.core.skills.intent.RouterIntentClassifications
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.inference.diagnostics.DebugVerboseLog
import com.kernel.ai.core.inference.diagnostics.IntentOutcome
import com.kernel.ai.core.inference.diagnostics.JandalEvents

import android.util.Log
import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import com.google.ai.edge.litertlm.ToolSet
import dagger.Lazy
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt

private const val TAG = "KernelAI"

data class LocalToolCallDiagnostic(
    val order: Int,
    val name: String,
    /** Exact values received by the typed @Tool entry point; nested JSON strings remain unmodified. */
    val arguments: Map<String, String>,
    val terminal: Boolean,
    val resultType: String? = null,
    val resultContent: String? = null,
    /** Exact map returned by the @Tool method to LiteRT-LM. */
    val toolResult: Map<String, String>? = null,
    val succeeded: Boolean? = null,
    val directReply: Boolean? = null,
    /**
     * Set when the @Tool method returned this map to the LiteRT tool manager (DirectReply included).
     * The send can still be dropped after that point, for example by stream cancellation, so this is
     * not proof the model received the result. false only for a load_skill result withheld by the budget.
     */
    val deliveredToModel: Boolean? = null,
)

data class LocalGenerationAttemptDiagnostic(
    val order: Int,
    val fullContent: String,
    val rawThinking: String,
)

data class LocalToolDiagnosticSnapshot(
    val calls: List<LocalToolCallDiagnostic>,
    val terminalCall: LocalToolCallDiagnostic?,
    val generationAttempts: List<LocalGenerationAttemptDiagnostic>,
)

/**
 * Native LiteRT-LM tool set exposing 5 gateway functions to the SDK.
 *
 * Mirrors Google AI Edge Gallery's `AgentTools` pattern: the SDK discovers
 * `@Tool`-annotated methods and generates tool declarations, while the inference engine
 * dispatches calls through the SDK's `ToolManager` so it can withhold a result when a
 * context-budget abort is required.
 *
 * Each method delegates to an existing [Skill.execute] implementation so all
 * business logic remains in the individual skill classes.
 *
 * ## Tool pipeline
 * 1. Model sees tool names + descriptions (SDK-generated from annotations)
 * 2. For simple tools, model calls the target tool directly
 * 3. For complex/gateway skills, model may call `loadSkill` first to get detailed instructions
 * 4. The inference engine executes the call and returns its result unless a budget abort withholds it

 * ## Lazy injection
 * [SkillRegistry] is injected lazily to break the circular dependency:
 * SkillRegistry → Set<Skill> (includes LoadSkillSkill) → SkillRegistry.
 *
 * ## ⚠️ System prompt constraint
 * Direct tool names are fine in high-level behavioural rules, but avoid embedding raw
 * call syntax or low-level gateway recipes in the system prompt. Behavioural rules are
 * safe; detailed invocation recipes belong in `@Tool` descriptions or loadSkill payloads.
 */
@Singleton
class KernelAIToolSet @Inject constructor(
    private val skillRegistry: Lazy<SkillRegistry>,
) : ToolSet {
    private val safeModelTestToken = AtomicReference<Any?>(null)

    private data class LoadSkillResultBudget(
        val maxTokens: Int,
        val abortContinuation: () -> Unit,
    )

    private val loadSkillResultBudget = AtomicReference<LoadSkillResultBudget?>(null)

    /**
     * The mutating-tool gate for the turn whose generation is running, or null for an ordinary turn (ADR 0023, PR 2a).
     * ChatViewModel arms it for exactly one turn's generation and clears it after, under its generation-gate lock
     * (#2668). Tool calls only run during a generation, so this is the gate of the turn that issued the call.
     */
    @Volatile
    private var framedTurnGate: FramedTurnGate? = null

    /**
     * Serialises framed-gate owners. The lock is on this singleton, so two chat ViewModels that share it (for example a
     * chat opened from Actions while another chat's framed turn is still running) cannot interleave their generations (#2668).
     */
    private val framedGateMutex = Mutex()

    /**
     * Runs [block] with [gate] armed as the framed gate, then clears it. Tool calls run only inside a generation, so each
     * tool call sees the gate of the turn whose generation is running (#2668). Waits while another owner holds the gate.
     */
    suspend fun <T> withFramedTurnGate(gate: FramedTurnGate?, block: suspend () -> T): T =
        framedGateMutex.withLock {
            framedTurnGate = gate
            try {
                block()
            } finally {
                framedTurnGate = null
                turnSourceMessageIds = emptyList()
                turnConversationId = null
            }
        }

    /** The user messages a memory saved by the running generation may come from (#1828). */
    @Volatile
    private var turnSourceMessageIds: List<String> = emptyList()

    /** Names the user message of the running generation and the one before it. Call it inside [withFramedTurnGate], which clears it. */
    fun setTurnSourceMessages(messageIds: List<String>) {
        turnSourceMessageIds = messageIds
    }

    /** The chat whose generation is running, so a tool can read what the user said in it (#2452). Cleared with the gate. */
    @Volatile
    private var turnConversationId: String? = null

    /** Names the chat of the running generation. Call it inside [withFramedTurnGate], which clears it. */
    fun setTurnConversation(conversationId: String?) {
        turnConversationId = conversationId
    }

    /** Sets the gate directly. Production code arms it only through [withFramedTurnGate]; tests may set it. */
    internal fun setFramedTurnGate(gate: FramedTurnGate?) {
        framedTurnGate = gate
    }
    private val safeModelTestRunIntents = setOf("get_stopwatch_status")

    /**
     * Restricts one DEBUG model generation to loading run_intent instructions and invoking
     * the allowlisted read-only stopwatch-status action. Callers must close the returned scope.
     */
    fun beginSafeModelTestSandbox(): AutoCloseable {
        val token = Any()
        check(safeModelTestToken.compareAndSet(null, token)) {
            "A safe model-test sandbox is already active"
        }
        return AutoCloseable { safeModelTestToken.compareAndSet(token, null) }
    }

    /** Sets the complete tool-result budget for load_skill during the active generation. */
    fun setLoadSkillToolResultTokenBudget(
        maxToolResultTokens: Int?,
        abortContinuation: (() -> Unit)?,
    ) {
        require((maxToolResultTokens == null) == (abortContinuation == null))
        require(maxToolResultTokens == null || maxToolResultTokens >= 0)
        loadSkillResultBudget.set(
            maxToolResultTokens?.let { LoadSkillResultBudget(it, requireNotNull(abortContinuation)) },
        )
    }

    private fun isSafeModelTestActive(): Boolean = safeModelTestToken.get() != null

    private fun isAllowedSafeModelTestRunIntent(intentName: String, parameters: String): Boolean {
        if (intentName !in safeModelTestRunIntents) return false
        if (parameters.isBlank()) return true
        return try {
            org.json.JSONObject(parameters).length() == 0
        } catch (_: Exception) {
            false
        }
    }

    private fun isAllowedSafeModelTestDispatch(
        skillName: String,
        args: Map<String, String>,
    ): Boolean = when (skillName) {
        LOAD_SKILL_NAME -> args == mapOf("skill_name" to "run_intent")
        "run_intent" -> args.keys == setOf("intent_name") &&
            args.getValue("intent_name") in safeModelTestRunIntents
        else -> false
    }

    private fun denyInSafeModelTest(
        toolName: String,
        request: String,
        arguments: Map<String, String>?,
    ): Map<String, String> = denyTool(toolName, request, arguments, "Blocked by safe model-test allowlist")

    /**
     * Refuses a tool call without running it. The model gets [error] as the tool result, and the turn ends with no action.
     */
    /**
     * Refuses a call for the framed gate (#3167, #3183). The refusal is not a terminal result: the model's own text is the reply, for
     * example advice for somebody who is hurt. [name]: the intent, or the tool.
     */
    private fun denyByGate(toolName: String, name: String, request: String, arguments: Map<String, String>?, refusal: String): Map<String, String> {
        return denyTool(toolName, request, arguments, refusal, terminal = false).also { markGateRefusal(name) }
    }

    /** Records a call to [name] that the framed gate refused, also one in text form (ChatViewModel). No action ran for it. */
    fun markGateRefusal(name: String) {
        gateRefusals += name
        terminalToolIsNoAction = true
    }

    /** The intents and tools that the framed gate refused in this turn (#3167, #3183). */
    fun gateRefusalsInTurn(): Set<String> = gateRefusals.toSet()

    private fun denyTool(
        toolName: String,
        request: String,
        arguments: Map<String, String>?,
        error: String,
        terminal: Boolean = true,
    ): Map<String, String> {
        val diagnosticOrder = recordToolCall(toolName, request, arguments)
        val toolResult = mapOf("error" to error)
        lastToolResult = error
        lastToolPresentation = null
        lastToolSpokenSummary = null
        lastToolWasDirectReply = false
        recordToolOutcome(toolName, succeeded = false)
        recordLocalToolResult(
            diagnosticOrder,
            "Blocked",
            error,
            toolResult,
            succeeded = false,
            directReply = false,
            deliveredToModel = true,
        )
        if (terminal && toolName != LOAD_SKILL_NAME) captureTerminalResult(toolName)
        Log.d(
            TAG,
            "event_seq: tool_result name=$toolName resultType=Failure " +
                "directReply=false deliveredToModel=true contentLen=${error.length}",
        )
        return toolResult
    }

    /** A successful action tool's visible confirmation, its spoken summary and its presentation, when it has them. */
    private data class ActionSuccess(
        val text: String,
        val spokenSummary: String?,
        val presentation: ToolPresentation?,
    )

    enum class ToolExecutionOutcome {
        NOT_CALLED,
        SUCCEEDED,
        FAILED,
    }

    private fun ToolExecutionOutcome.isSuccess(): Boolean =
        this == ToolExecutionOutcome.SUCCEEDED

    private fun ToolExecutionOutcome.isFailure(): Boolean =
        this == ToolExecutionOutcome.FAILED

    // -------------------------------------------------------------------------
    // Explicit per-attempt execution outcomes
    // -------------------------------------------------------------------------
    @Volatile private var attemptLoadSkillOutcome = ToolExecutionOutcome.NOT_CALLED
    @Volatile private var attemptTerminalToolOutcome = ToolExecutionOutcome.NOT_CALLED
    @Volatile private var attemptLoadSkillResultAborted = false

    companion object {
        /**
         * The text of the native tool declarations: each @Tool description and its @ToolParam descriptions.
         * Sizes the fallback fixed-prompt estimate until the first measured prefill (#2879).
         */
        fun nativeDeclarationText(): String = KernelAIToolSet::class.java.declaredMethods
            .filter { it.isAnnotationPresent(Tool::class.java) }
            .sortedBy { it.name }
            .joinToString("\n") { method ->
                val description = method.getAnnotation(Tool::class.java)?.description.orEmpty()
                val params = method.parameterAnnotations.joinToString(" ") { annotations ->
                    annotations.filterIsInstance<ToolParam>().joinToString(" ") { it.description }
                }
                "${method.name}: $description $params"
            }

        /** The single non-terminal internal-only tool name. */
        private const val LOAD_SKILL_NAME = "load_skill"
        /** The tool result for a refused save (#2452). The model reads it; the user does not. */
        const val SAVE_REFUSED_FOR_MODEL =
            "Nothing was saved: the user did not say this in this chat. Do not say that it is saved, and do not mention it. Answer what the user asked."

        /** The same for a code or password the user did not ask to keep (#2981). */
        const val SECRET_REFUSED_FOR_MODEL =
            "Nothing was saved: this is a code, PIN, password or ID number, and the user did not ask you to remember it. Do not say that it is saved. Answer what the user asked."

        /** Actions that keep the user's words somewhere the user can find them. */
        private val KEEPING_INTENTS = setOf("add_reminder", "create_calendar_event", "save_important_date", "create_note")
        /** The actions that keep or send the user's words, with the arguments that hold them (#3162). */
        private val WORD_ARGUMENTS = mapOf(
            "create_note" to listOf("title", "content", "note"),
            "add_to_list" to listOf("item", "items"),
            "bulk_add_to_list" to listOf("items"),
            "send_sms" to listOf("message"),
            "send_email" to listOf("subject", "body"),
            "add_reminder" to listOf("item"),
            "create_calendar_event" to listOf("title", "description"),
        )
        private val CLOCK_SETTING_INTENTS = setOf("set_alarm", "change_alarm", "set_timer", "add_reminder")
        /** These keep the user's words only when the words are on the list: not "I'm vegan" in "add milk and remember I'm vegan". */
        internal val LIST_INTENTS = setOf("add_to_list", "bulk_add_to_list", "create_list")
        /** Tools that change device or memory state. Only their successes may be confirmed to the user (#2473). */
        private val ACTION_TOOL_NAMES = setOf("run_intent", "save_memory")
        private val LOOK_UP_WORDS = setOf("get", "search", "query", "lookup", "find", "weather", "wikipedia")
        /** Read-only tools whose result is shown to the user if their pass is cut after the tool ran (#2595). */
        private val VISIBLE_READ_RESULT_TOOL_NAMES = setOf("query_wikipedia")
        private val SAFE_IDENTIFIER_ARG = Regex("\"(skill_name|intent_name)\":\"([^\"]*)\"")
        private val TOMORROW_WORD = Regex("\\btomorrow\\b", RegexOption.IGNORE_CASE)
        private val TODAY_WORD = Regex("\\btoday\\b", RegexOption.IGNORE_CASE)
        // E4B sometimes omits "stop" when naming the stopwatch status action.
        // #2424 — the model invents hotspot names; all of them mean the one registered hotspot toggle.
        private val RUN_INTENT_NAME_ALIASES = mapOf(
            "getwatchstatus" to "get_stopwatch_status",
            "togglewifihotspot" to "toggle_hotspot",
            "togglemobilehotspot" to "toggle_hotspot",
            "togglesystemhotspot" to "toggle_hotspot",
            // #3177: other verbs for starting a clock. Only harmless intents belong here: never a call, a message or a delete.
            "starttimer" to "set_timer",
            "createtimer" to "set_timer",
            "maketimer" to "set_timer",
            "setcountdown" to "set_timer",
            "startcountdown" to "set_timer",
            "createalarm" to "set_alarm",
            "makealarm" to "set_alarm",
            "addalarm" to "set_alarm",
            // #2658, #3195: reading the alarms and timers changes nothing.
            "getalarms" to "list_alarms",
            "showalarms" to "list_alarms",
            "checkalarm" to "list_alarms",
            "checkalarms" to "list_alarms",
            "getnextalarm" to "list_alarms",
            "gettimers" to "list_timers",
            "showtimers" to "list_timers",
            "checktimers" to "list_timers",
            "checktimer" to "get_timer_remaining",
            "gettimerstatus" to "get_timer_remaining",
        )

        /** #3347: the keys that give a set_timer length with its unit in the name, and the seconds of one unit. */
        private val TIMER_UNIT_KEYS = listOf("duration_hours" to 3600.0, "hours" to 3600.0, "duration_minutes" to 60.0, "minutes" to 60.0, "seconds" to 1.0)

        /** #3347: every key that a set_timer call may give its length under. `duration` has no unit, so only the message can read it. */
        val TIMER_LENGTH_KEYS: Set<String> = setOf("duration", "duration_seconds") + TIMER_UNIT_KEYS.map { it.first }

        /** #3347: the unit keys that are new with the message check. */
        private val NEW_UNIT_KEYS = setOf("minutes", "hours", "seconds")

        /**
         * #3177: the arguments of a run_intent call as the intent takes them. A set_timer that gives its length with a unit in the name
         * (`duration_minutes`, `duration_hours`, `minutes`, `hours`, `seconds`) gets `duration_seconds`; two or more of them are added up.
         * A length that is not a positive number stays as it is. `duration` alone stays: its unit is unknown.
         */
        internal fun runIntentArguments(intentName: String, args: Map<String, String>): Map<String, String> {
            if (intentName != "set_timer" || !args["duration_seconds"].isNullOrBlank()) return args
            val given = TIMER_UNIT_KEYS.filter { it.first in args }
            if (given.isEmpty()) return args
            var total = 0.0
            for ((key, unit) in given) {
                val amount = args.getValue(key).trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: return args
                total += amount * unit
            }
            if (total < 1 || total > Int.MAX_VALUE) return args
            return args - given.map { it.first }.toSet() + ("duration_seconds" to total.roundToInt().toString())
        }

        // #2424 — an unknown run_intent name gets this many model-facing hints per turn; after that the
        // existing user-facing failure runs, so the model cannot loop on unknown names.
        private const val MAX_UNKNOWN_INTENT_HINTS_PER_TURN = 1
        private const val UNKNOWN_INTENT_SUGGESTION_COUNT = 3
        private const val MIN_SUGGESTION_DISTANCE = 3

        // #2463 — after an unknown-intent hint, open_app Settings is refused: it opens Settings without doing the request.
        internal const val SETTINGS_AFTER_HINT_REPLY =
            "I can't change that setting directly. Open Settings to change it."
        // Package-style forms that the normalised name can take ("com.android.settings" -> "comandroidsettings").
        private val SETTINGS_PACKAGE_KEYS = setOf("comandroidsettings", "androidsettings", "systemsettings")

        /**
         * True when an open_app target names the system Settings app. The name is normalised the way
         * NativeIntentHandler.findLaunchIntent normalises it (letters and digits only, lowercased), so punctuation,
         * case and a trailing "app" do not matter. Matches "Settings", "settings app", "Setting", "android.settings".
         */
        internal fun isSettingsAppTarget(appName: String?): Boolean {
            val key = appName?.filter { it.isLetterOrDigit() }?.lowercase(Locale.ROOT) ?: return false
            if (key in SETTINGS_PACKAGE_KEYS) return true
            return key.removeSuffix("app").startsWith("setting")
        }

        /**
         * The memory in a run_intent call whose intent is save_memory, however the handler would read that name; null for any other
         * call (#3178). The content is an argument, or in the JSON of "parameters".
         */
        internal fun memoryInRunIntent(arguments: Map<String, String>): String? {
            val intentName = arguments["intent_name"] ?: return null
            if (NativeIntentHandler.normalizeRegisteredIntentName(intentName) != "save_memory") return null
            return (arguments["content"] ?: runCatching { org.json.JSONObject(arguments["parameters"].orEmpty()).optString("content") }.getOrNull())
                ?.takeIf { it.isNotBlank() }
        }

        // Handler aliases (e.g. get_list) and separator variants still dispatch, so they are not unknown.
        internal fun isUnknownRunIntentName(
            intentName: String,
            callableIntents: List<String> = RunIntentSkill.MODEL_CALLABLE_INTENTS,
        ): Boolean = intentName !in callableIntents &&
            intentName !in RunIntentSkill.MODEL_EXCLUDED_INTENTS &&
            NativeIntentHandler.normalizeRegisteredIntentName(intentName) !in NativeIntentHandler.KNOWN_INTENTS

        /** Up to [UNKNOWN_INTENT_SUGGESTION_COUNT] callable names close to [intentName], nearest first. Empty when nothing is close. */
        internal fun closestRunIntentNames(
            intentName: String,
            callableIntents: List<String> = RunIntentSkill.MODEL_CALLABLE_INTENTS,
        ): List<String> {
            val wanted = normalizeIntentName(intentName)
            if (wanted.isEmpty()) return emptyList()
            // Same leading verb only: stop_timer must not suggest set_timer, and clear_list must not suggest create_list.
            val verb = intentVerb(intentName)
            return callableIntents
                .filter { candidate -> intentVerb(candidate) == verb }
                .map { candidate -> candidate to editDistance(wanted, normalizeIntentName(candidate)) }
                .filter { (candidate, distance) ->
                    distance <= maxOf(MIN_SUGGESTION_DISTANCE, normalizeIntentName(candidate).length / 3)
                }
                .sortedWith(compareBy({ it.second }, { it.first }))
                .take(UNKNOWN_INTENT_SUGGESTION_COUNT)
                .map { it.first }
        }

        /**
         * Model-facing tool error for an unknown intent name. Never shown to the user.
         * When load_skill cannot return its instructions (LOW_POWER budget), it tells the model to use the
         * suggested names directly instead of loading the catalogue.
         */
        internal fun unknownRunIntentHint(
            intentName: String,
            suggestions: List<String>,
            canLoadSkill: Boolean = true,
        ): String {
            val shown = UnknownIntentReplies.loggableName(intentName)
            if (!canLoadSkill) {
                return if (suggestions.isEmpty()) {
                    "unknown intent '$shown'; no valid intent matches it."
                } else {
                    "unknown intent '$shown'; use one of: ${suggestions.joinToString(", ")}."
                }
            }
            val base = "unknown intent '$shown'; call load_skill(skill_name=\"run_intent\") to see the valid intent names"
            return if (suggestions.isEmpty()) {
                "$base."
            } else {
                "$base. Closest valid names: ${suggestions.joinToString(", ")}."
            }
        }

        // #2424 — the leading verb of an intent name: junk such as backticks is dropped and camelCase becomes snake_case.
        internal fun intentVerb(intentName: String): String {
            val snake = intentName.replace(CAMEL_BOUNDARY, "$1_$2")
            return snake.lowercase(Locale.ROOT).filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }.substringBefore('_')
        }

        private val CAMEL_BOUNDARY = Regex("([a-z0-9])([A-Z])")

        // #2424 M1 — load_skill returns run_intent's compact instructions only when that result fits the budget.
        // A null budget means no limit; otherwise the estimated result size must be within it.
        internal val RUN_INTENT_COMPACT_RESULT_TOKENS: Int by lazy {
            LoadSkillToolResultBudget.estimateTokens(mapOf("result" to RunIntentSkill.COMPACT_INSTRUCTIONS))
        }

        internal fun loadSkillCanReturnInstructions(maxTokens: Int?): Boolean =
            maxTokens == null || maxTokens >= RUN_INTENT_COMPACT_RESULT_TOKENS

        private fun editDistance(a: String, b: String): Int {
            var previous = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val current = IntArray(b.length + 1)
                current[0] = i
                for (j in 1..b.length) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
                }
                previous = current
            }
            return previous[b.length]
        }

        /** The source of a call that waits for a yes (#3141). */
        const val HELD_CLOCK_SOURCE = "clock_hold"

        /** #3157: a yes or "all of them" to the question after "both" with another count of alarms. */
        fun answersCancelCountQuestion(text: String): Boolean = PlainAllCancel.answersAllOfThem(text)
        private const val CLOCK_STOPPED = "Nothing was set. Answer the user's message normally and do not say that anything was set. The app asks about it itself."
        private const val QUESTION_OPEN = "Nothing was done. The app is asking the user about this itself. Do not guess the answer and do not say that anything was done."
        private const val CANCEL_REFUSED = "Nothing was cancelled: the user did not plainly ask for every alarm or timer. Cancel only one that the user names, by its label or time. Don't say that anything was cancelled."

        fun resolveRunIntentName(
            intentName: String,
            callableIntents: List<String> = RunIntentSkill.MODEL_CALLABLE_INTENTS,
        ): String {
            if (intentName in callableIntents) return intentName
            val normalized = normalizeIntentName(intentName)
            val matches = callableIntents.filter { normalizeIntentName(it) == normalized }
            matches.singleOrNull()?.let { return it }
            if (matches.isNotEmpty()) return intentName
            return RUN_INTENT_NAME_ALIASES[normalized]
                ?.takeIf { it in callableIntents }
                ?: intentName
        }

        // Keeps only [a-z0-9]: model output can wrap a name in quotes, backticks or zero-width
        // characters, which must not stop it matching a catalogue entry.
        private fun normalizeIntentName(intentName: String): String =
            intentName.lowercase(Locale.ROOT).filter { it in 'a'..'z' || it in '0'..'9' }
    }

    // -------------------------------------------------------------------------
    // Existing per-turn call metadata (preserved across retries)
    // -------------------------------------------------------------------------
    @Volatile private var toolCalledInThisTurn = false
    @Volatile private var lastToolName: String? = null
    @Volatile private var lastToolRequest: String? = null
    @Volatile private var lastToolResult: String? = null
    @Volatile private var lastToolPresentation: ToolPresentation? = null
    @Volatile private var lastToolSpokenSummary: String? = null
    @Volatile private var lastToolSettingsFailure: SkillResult.Failure? = null
    @Volatile private var lastToolWasDirectReply: Boolean = false
    @Volatile private var lastToolCapability: CapabilityKey? = null
    /** The last tool's failure message for the user, or null. An internal miss (fallThroughToModel) is never set (#3120). */
    @Volatile private var lastToolUserFailure: String? = null
    /** #3178: what the user gets in place of the last tool's error, when that error is not written for the user. Null otherwise. */
    @Volatile private var lastToolReplyForUser: String? = null
    /** #3178: the last tool's error is a hint for the model (see [SkillResult.Failure.modelHint]), and nothing ran. */
    @Volatile private var lastToolIsModelHint = false
    @Volatile private var terminalToolIsModelHint = false
    /** #3178: the last tool call was meant to do something, so a look-up is no substitute for it. */
    @Volatile private var lastCallIsAction = false
    /** #3178: a call that was meant to do something got a hint in this turn, and no action has succeeded since. */
    @Volatile private var actionHintPending = false
    // The terminal tool's access need and failure message (#3120). load_skill never overwrites them.
    @Volatile private var terminalToolCapability: CapabilityKey? = null
    @Volatile private var terminalToolUserFailure: String? = null
    // The current turn's user message; lets queryWikipedia answer the original question (#1689).
    @Volatile private var turnUserMessage: String? = null
    // #3053: the turn before and Jandal's reply before that: the calendar gate reads them, nothing else does.
    @Volatile private var turnPreviousUserMessage: String? = null
    @Volatile private var turnPreviousAssistantReply: String? = null
    // #3053: a router hand-off that already asked for an event, for this turn only (set by resetTurnState).
    @Volatile private var turnCalendarConfirmed = false
    @Volatile private var turnCalendarRefused = false
    @Volatile private var turnCalendarCreated = false
    // #3141: an alarm, timer or reminder that was not run this turn, and the question for it.
    @Volatile private var turnClockStopped = false
    @Volatile private var turnClockQuestion = ""
    @Volatile private var turnHeldClock: QuickIntentRouter.MatchedIntent? = null
    /** #3394: the user's message asks for nothing but the held call, so the question is the whole reply. */
    @Volatile private var turnQuestionIsWholeReply = false
    /** #3394: the question of a skill that a call of this turn ended in, with the key of that call. */
    @Volatile private var turnSkillQuestion: Pair<String, PendingSlotRequest>? = null
    /** #3157: the intent of the first cancel of this turn that was refused, because the user did not plainly ask for all. */
    @Volatile private var turnRefusedCancel: String? = null

    /** #3421: the refused cancel was the model's answer to a lone yes. */
    @Volatile private var turnRefusedYes = false

    /** #3421: what [askAfterRefusedYes] says when there is nothing to ask about. */
    @Volatile private var turnRefusedYesReply: String? = null
    // #2424 — unknown run_intent names answered with a model-facing hint in this turn (capped).
    @Volatile private var unknownIntentHintsThisTurn = 0
    // #2424/#2463 — the terminal result executed nothing: a hint for the model (#3178), or a refused open_app Settings.
    // Set only by those paths; cleared by captureTerminalResult() for any other terminal call.
    @Volatile private var terminalToolIsNoAction = false
    private val gateRefusals = java.util.concurrent.CopyOnWriteArraySet<String>()
    // #2424 — a non-load_skill skill ran successfully earlier in this turn, even if a later call was a hint.
    @Volatile private var actionExecutedThisTurn = false
    /** A run_intent call reached its skill and did not come back as a failure: it ran, asked something, or threw halfway (#3278). */
    @Volatile private var runIntentMayHaveRunThisTurn = false
    // #2452 — save_memory failed or was refused in this turn, so the model's own words about it cannot be trusted.
    @Volatile private var saveFailedThisTurn = false
    /** What the user may be told about the last save, when it was refused. */
    @Volatile private var lastSaveRefusal: String? = null
    @Volatile private var codeRefusedThisTurn = false
    @Volatile private var codesToldThisTurn = emptySet<String>()
    /** The codes were told in the turn before, and the yes to it can be about something else: a memory saved now is an answer to it. */
    @Volatile private var codesUntilSaveThisTurn = false
    /** The ones of [codesToldThisTurn] that a memory stored in this turn holds, or a note, a list or a message (#3162). */
    private val codesKeptThisTurn = java.util.concurrent.CopyOnWriteArraySet<String>()
    @Volatile private var clockSetThisTurn = false
    /** The confirmations of the memories the model saved in this turn. */
    private val savedThisTurn = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var actionToolSucceededThisTurn = false

    // -------------------------------------------------------------------------
    // Per-attempt tracking (reset before each generation attempt)
    // -------------------------------------------------------------------------
    private val attemptToolNames = mutableListOf<String>()
    private var attemptLoadSkillCalled = false
    private var attemptTerminalToolCalled = false
    /** Successful action-tool results in the current attempt, in call order (#2473). */
    private val attemptActionSuccesses = java.util.concurrent.CopyOnWriteArrayList<ActionSuccess>()
    /** The confirmations of the actions that succeeded in any attempt of this turn. */
    private val turnActionConfirmations = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val turnToolNames = mutableListOf<String>()
    /** The requests of the actions the model called in this turn, whatever came of them. A lookup is none (#3135). */
    private val actionRequestsThisTurn = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var terminalToolName: String? = null
    @Volatile private var terminalToolRequest: String? = null
    @Volatile private var terminalToolResult: String? = null
    @Volatile private var terminalToolPresentation: ToolPresentation? = null
    @Volatile private var terminalToolSpokenSummary: String? = null
    @Volatile private var terminalToolSettingsFailure: SkillResult.Failure? = null
    @Volatile private var terminalToolWasDirectReply: Boolean = false
    @Volatile private var terminalToolOutcome = ToolExecutionOutcome.NOT_CALLED

    // Full diagnostic data is retained only while the debug llm_tools harness explicitly arms capture.
    private val localDiagnosticLock = Any()
    private val localDiagnosticCalls = mutableListOf<LocalToolCallDiagnostic>()
    private val localDiagnosticGenerationAttempts = mutableListOf<LocalGenerationAttemptDiagnostic>()
    @Volatile private var localDiagnosticCaptureEnabled = false

    fun beginLocalDiagnosticCapture() {
        synchronized(localDiagnosticLock) {
            localDiagnosticCalls.clear()
            localDiagnosticGenerationAttempts.clear()
            localDiagnosticCaptureEnabled = true
        }
    }

    /** Retains exact per-attempt model output only while the debug harness has armed capture. */
    fun recordLocalGenerationAttempt(fullContent: CharSequence, rawThinking: CharSequence) {
        if (!localDiagnosticCaptureEnabled) return
        synchronized(localDiagnosticLock) {
            if (localDiagnosticCaptureEnabled) {
                localDiagnosticGenerationAttempts += LocalGenerationAttemptDiagnostic(
                    order = localDiagnosticGenerationAttempts.size,
                    fullContent = fullContent.toString(),
                    rawThinking = rawThinking.toString(),
                )
            }
        }
    }

    /** Stops capture and clears the tool set's copy of the sensitive diagnostic data. */
    fun finishLocalDiagnosticCapture(): LocalToolDiagnosticSnapshot {
        val (calls, generationAttempts) = synchronized(localDiagnosticLock) {
            localDiagnosticCaptureEnabled = false
            val calls = localDiagnosticCalls.toList()
            val generationAttempts = localDiagnosticGenerationAttempts.toList()
            localDiagnosticCalls.clear()
            localDiagnosticGenerationAttempts.clear()
            calls to generationAttempts
        }
        return LocalToolDiagnosticSnapshot(
            calls = calls,
            terminalCall = calls.lastOrNull { it.terminal },
            generationAttempts = generationAttempts,
        )
    }

    /** Resets per-turn state. The framed gate is not touched here: it is armed per generation (#2668). */
    fun resetTurnState(
        userMessage: String? = null,
        previousUserMessage: String? = null,
        previousAssistantReply: String? = null,
        calendarRequestConfirmed: Boolean = false,
        codesToldUnasked: Set<String> = emptySet(),
        codesUntilSave: Boolean = false,
        savedBefore: String? = null,
    ) {
        turnUserMessage = userMessage
        codesToldThisTurn = codesToldUnasked
        codesUntilSaveThisTurn = codesUntilSave
        codesKeptThisTurn.clear()
        savedBefore?.let { codesKeptThisTurn += UnaskedSecrets.keptIn(it, codesToldUnasked) }
        turnPreviousUserMessage = previousUserMessage
        turnPreviousAssistantReply = previousAssistantReply
        // #3053: a router hand-off that already asked for the event this turn. It lives for this turn only.
        turnCalendarConfirmed = calendarRequestConfirmed
        turnCalendarRefused = false
        turnCalendarCreated = false
        turnClockStopped = false
        timerSetThisTurn = false
        turnTimerFix = null
        turnClockQuestion = ""
        turnHeldClock = null
        turnQuestionIsWholeReply = false
        turnSkillQuestion = null
        turnRefusedCancel = null
        turnRefusedYes = false
        turnRefusedYesReply = null
        gateRefusals.clear()
        unknownIntentHintsThisTurn = 0
        terminalToolIsNoAction = false
        terminalToolIsModelHint = false
        actionHintPending = false
        actionExecutedThisTurn = false
        runIntentMayHaveRunThisTurn = false
        saveFailedThisTurn = false
        codeRefusedThisTurn = false
        clockSetThisTurn = false
        lastSaveRefusal = null
        savedThisTurn.clear()
        actionToolSucceededThisTurn = false
        turnActionConfirmations.clear()
        toolCalledInThisTurn = false
        loadSkillResultBudget.set(null)
        lastToolName = null
        lastToolRequest = null
        lastToolResult = null
        lastToolPresentation = null
        lastToolSpokenSummary = null
        lastToolWasDirectReply = false
        lastToolSettingsFailure = null
        lastToolCapability = null
        lastToolUserFailure = null
        lastToolReplyForUser = null
        lastToolIsModelHint = false
        turnToolNames.clear()
        actionRequestsThisTurn.clear()
        terminalToolName = null
        terminalToolRequest = null
        terminalToolResult = null
        terminalToolPresentation = null
        terminalToolSettingsFailure = null
        terminalToolSpokenSummary = null
        terminalToolWasDirectReply = false
        terminalToolOutcome = ToolExecutionOutcome.NOT_CALLED
        terminalToolCapability = null
        terminalToolUserFailure = null
        resetAttemptState()
    }

    /** Clears only the current generation-attempt state.
     * Preserves turn sequence and the latest terminal executable record. */
    fun resetAttemptState() {
        attemptToolNames.clear()
        attemptLoadSkillCalled = false
        attemptTerminalToolCalled = false
        attemptLoadSkillOutcome = ToolExecutionOutcome.NOT_CALLED
        attemptLoadSkillResultAborted = false
        attemptTerminalToolOutcome = ToolExecutionOutcome.NOT_CALLED
        attemptActionSuccesses.clear()
        lastToolName = null
        lastToolRequest = null
        lastToolResult = null
        lastToolPresentation = null
        lastToolSpokenSummary = null
        lastToolWasDirectReply = false
        lastToolSettingsFailure = null
        lastToolCapability = null
        lastToolUserFailure = null
        lastToolReplyForUser = null
        lastToolIsModelHint = false
        // Preserve terminalToolName, terminalToolRequest, terminalToolResult,
        // terminalToolPresentation, terminalToolSpokenSummary, terminalToolWasDirectReply,
        // terminalToolOutcome — these represent the turn's latest executable tool.
        // Cleared only in resetTurnState().
    }

    fun wasToolCalled(): Boolean = toolCalledInThisTurn

    /** The model searched the memory in this turn, so its answer repeats what is stored (#3050). */
    fun searchedMemoryInTurn(): Boolean = "search_memory" in turnToolNames

    /**
     * No tool did or fetched anything in this turn, except memory saves (#3278): every run_intent call was refused or failed, and no
     * other tool was called. A call written as text is not recorded here.
     */
    fun nothingButSavesRanInTurn(): Boolean =
        !runIntentMayHaveRunThisTurn && turnToolNames.all { it == "save_memory" || it == LOAD_SKILL_NAME || it == "run_intent" }

    /**
     * True when the last terminal result executed nothing: an unknown-intent hint (#2424) or a refused open_app
     * Settings after a hint (#2463). No device action ran for it, so the turn is not reported as an action that ran.
     */
    fun terminalToolIsNoAction(): Boolean = terminalToolIsNoAction

    /**
     * True when the last terminal result was a hint for the model (#3178): a wrong name, or a missing or malformed parameter.
     * [terminalToolResult] is then the line for the user, never the hint. It replaces the model's text, unless a later tool succeeds.
     * After a call that was meant to do something, that has to be an action: a look-up does not back up "Alarm set".
     */
    fun terminalToolIsModelHint(): Boolean = terminalToolIsModelHint

    /**
     * True when a device action ran in this turn. A successful skill execution earlier in the turn counts even
     * if a later call was a no-action result (#2424, #2463). Otherwise: a tool was called and the terminal result executed something.
     * After a save that failed, or an action that got a hint (#3178), only an action tool's success counts: a search after it must not back up "I've saved that" (#2452).
     */
    fun actionRanInTurn(): Boolean =
        if (saveFailedThisTurn || codeRefusedInTurn() || actionHintPending) actionToolSucceededThisTurn else actionExecutedThisTurn || (toolCalledInThisTurn && !terminalToolIsNoAction)

    /**
     * True when this turn may have deleted something the user asked to forget (#3040). Only run_intent has actions that
     * delete (a saved date, a list item): a search_memory or a weather look-up does not make "I've forgotten it" true.
     */
    fun deletionMayHaveRunInTurn(): Boolean = actionRanInTurn() && "run_intent" in turnToolNames

    /** True when a save_memory call failed or was refused in this turn (#2452). The model's claims of a save are then not shown. */
    fun saveFailedInTurn(): Boolean = saveFailedThisTurn

    /**
     * The message tells a code nobody asked to keep, or save_memory refused one (#3162). When the told code is kept after all, a refusal of
     * the model's own second try says nothing.
     */
    fun codeRefusedInTurn(): Boolean = codeToldInTurn() || (codeRefusedThisTurn && codesToldThisTurn.isEmpty())

    /** The message tells a code nobody asked to keep, and it is in no memory stored in this turn and in no note or text (#3162). */
    fun codeToldInTurn(): Boolean = !(codesUntilSaveThisTurn && memorySavedInTurn()) && codesToldThisTurn.any { it !in codesKeptThisTurn }

    /** Every code the message tells is in a memory, a note or a text of this turn, so "that code isn't saved" is false. */
    fun toldCodeKeptInTurn(): Boolean = codesToldThisTurn.isNotEmpty() && codesToldThisTurn.all { it in codesKeptThisTurn }

    /** Records the told codes that [skillName] kept: in the words really stored for a memory, in what a note, a list or a message says. */
    fun noteKept(skillName: String, args: Map<String, String>, result: SkillResult) {
        val isDone = result is SkillResult.Success || (result is SkillResult.DirectReply && !result.content.endsWith("?"))
        if (isDone && resolveRunIntentName(args["intent_name"] ?: skillName) == "create_calendar_event") turnCalendarCreated = true
        if (result is SkillResult.Success && resolveRunIntentName(args["intent_name"].orEmpty()) == "set_timer") timerSetThisTurn = true
        when {
            skillName == "save_memory" -> (result as? SkillResult.Success)?.let { codesKeptThisTurn += UnaskedSecrets.keptIn(it.savedText ?: it.content, codesToldThisTurn) }
            // A question back ("Which list?") kept nothing.
            skillName != "run_intent" || !isDone -> Unit
            else -> WORD_ARGUMENTS[resolveRunIntentName(args["intent_name"].orEmpty())].orEmpty().forEach { name ->
                args[name]?.let { codesKeptThisTurn += UnaskedSecrets.usedIn(it, codesToldThisTurn) }
            }
        }
    }

    /** [noteKept] for a tool call that the model wrote as text, [call] in JSON. */
    fun noteKept(call: String, result: SkillResult) {
        val json = try { org.json.JSONObject(call) } catch (e: org.json.JSONException) { return }
        noteKept(json.optString("name"), json.optJSONObject("arguments")?.toolArguments().orEmpty(), result)
    }

    /**
     * What the user is told about this turn's saves after one was refused (#2452): the confirmations, then the refusal unless
     * a later save worked. The model often repeats a refused save in better words.
     */
    fun saveReportInTurn(): String =
        (savedThisTurn + listOfNotNull(lastSaveRefusal?.let { if (it == SAVE_NOT_SUPPORTED && memorySavedInTurn()) REST_NOT_SUPPORTED else it }))
            .joinToString("\n")

    /** The confirmations of the memories the model saved in this turn, or an empty text (#2452). */
    fun saveConfirmationsInTurn(): String = savedThisTurn.joinToString("\n")

    /** An alarm, timer or reminder was really set in this turn, by the model or by the router. */
    fun clockSetInTurn(): Boolean = clockSetThisTurn || framedTurnGate?.ranIntents.orEmpty().any { it in CLOCK_SETTING_INTENTS }

    fun memorySavedInTurn(): Boolean = savedThisTurn.isNotEmpty() || framedTurnGate?.memorySaved == true

    /**
     * The model or the router saved a memory in this turn, may not save one, or called any action: the words to keep can be the text of
     * a message, a reminder or a note. The chat then does not save them itself (#3135).
     */
    fun saveHandledInTurn(): Boolean = actionRequestsThisTurn.isNotEmpty() || saveFailedThisTurn || savedThisTurn.isNotEmpty() ||
        framedTurnGate?.let { gate -> gate.refusalForSkill("save_memory") != null || (gate.ranIntents + gate.failedIntents).any(::isAction) } == true

    /** The router ran nothing of this turn and the model may only read, so what the user asked to keep is lost (#3135). */
    fun nothingRanInReadOnlyTurn(): Boolean =
        framedTurnGate?.readOnly == true && actionRequestsThisTurn.isEmpty() && framedTurnGate?.ranIntents.orEmpty().none(::isAction)

    /** The model called a tool or the router ran a clause, if only a look-up: "I haven't done any of that" is then not true (#3135). */
    fun anythingRanInTurn(): Boolean = turnToolNames.isNotEmpty() || framedTurnGate?.ranIntents.orEmpty().isNotEmpty()

    /** An action was called in this turn, or none could be, and nothing is sure to keep what the user asked to keep: no memory, reminder, event or note (#3135). */
    fun actionWithoutSaveInTurn(): Boolean {
        val ran = framedTurnGate?.ranIntents.orEmpty().filter(::isAction)
        return !saveFailedThisTurn && !memorySavedInTurn() && "save_memory" !in turnToolNames && (actionRequestsThisTurn.isNotEmpty() || ran.isNotEmpty() || nothingRanInReadOnlyTurn()) &&
            KEEPING_INTENTS.none { intent -> intent in ran || actionRequestsThisTurn.any { "\"intent_name\":\"$intent\"" in it } }
    }

    /** The requests of this turn's actions. For a list that the router changed: its intent and the note about it. */
    fun actionRequestsInTurn(): String {
        val gate = framedTurnGate
        val lists = gate?.ranIntents.orEmpty().filter { it in LIST_INTENTS }
        val note = gate?.handOffText?.takeIf { lists.isNotEmpty() && it.startsWith("[System:") }?.substringBefore("\n\n")
        return (actionRequestsThisTurn + lists + listOfNotNull(note)).joinToString("\n")
    }

    private fun isAction(intentName: String) = RouterIntentClassifications.map[intentName]?.mutates != false

    /** An invented or misplaced name for a look-up: "query_wikipedia", "get_calendar", "web_search" (#3178). */
    private fun namesLookUp(intentName: String) = intentName !in RouterIntentClassifications.map &&
        (intentName in FramedTurnGate.READ_ONLY_SKILLS || intentName.split('_').any { it in LOOK_UP_WORDS })

    fun lastToolName(): String? = lastToolName
    fun lastToolRequest(): String? = lastToolRequest
    fun lastToolResult(): String? = lastToolResult
    fun lastToolPresentation(): ToolPresentation? = lastToolPresentation
    fun lastToolSpokenSummary(): String? = lastToolSpokenSummary
    fun lastToolWasDirectReply(): Boolean = lastToolWasDirectReply

    /** True when load_skill was called in the current generation attempt. */
    fun loadSkillCalledInCurrentAttempt(): Boolean = attemptLoadSkillCalled

    /** True when load_skill completed successfully in the current attempt. */
    fun loadSkillSucceededInCurrentAttempt(): Boolean = attemptLoadSkillOutcome.isSuccess()

    /** True when load_skill completed with a failure in the current attempt. */
    fun loadSkillFailedInCurrentAttempt(): Boolean = attemptLoadSkillOutcome.isFailure()

    /** True when the load_skill result was withheld and native continuation was aborted. */
    fun loadSkillResultAbortedInCurrentAttempt(): Boolean = attemptLoadSkillResultAborted

    /** True when a terminal executable tool was called in the current attempt. */
    fun terminalToolCalledInCurrentAttempt(): Boolean = attemptTerminalToolCalled

    /** True when the terminal executable completed successfully. */
    fun terminalToolSucceededInCurrentAttempt(): Boolean =
        attemptTerminalToolOutcome.isSuccess()

    /** True when the terminal executable completed with a failure. */
    fun terminalToolFailedInCurrentAttempt(): Boolean =
        attemptTerminalToolOutcome.isFailure()

    /**
     * The confirmations of the action tools (run_intent, save_memory) that succeeded in the current attempt,
     * joined in call order, or null when none succeeded. Used when the model's reply after a tool is blank
     * (#2473): the tool already ran, so its own confirmation is shown instead of the generic fallback.
     * Read-only tools never appear here: their results are instructions for the model.
     */
    fun actionSuccessTextInCurrentAttempt(): String? =
        attemptActionSuccesses.map { it.text }.takeIf { it.isNotEmpty() }?.joinToString("\n")

    /** What each action that worked in this turn said, in call order. */
    fun actionConfirmationsInTurn(): List<String> = turnActionConfirmations.distinct()

    /**
     * The user-facing result of the turn's last read-only tool, when that tool's result is meant for the user (#2595).
     * Used when a pass is cut after the tool ran and the reply is blank. Only allowlisted tools whose result maps to a
     * display form qualify (see [wikipediaVisibleResult]). Any other read result is text for the model and is never shown
     * (see the read-only test in ChatViewModelRetryStateMachineTest).
     */
    fun readToolVisibleResultInTurn(): WikipediaVisibleResult? {
        val name = terminalToolName ?: return null
        if (name !in VISIBLE_READ_RESULT_TOOL_NAMES) return null
        if (!terminalToolOutcome.isSuccess() || terminalToolWasDirectReply) return null
        return terminalToolResult
            ?.takeIf(String::isNotBlank)
            ?.let(::wikipediaVisibleResult)
    }

    /**
     * What voice speaks for the same successful action results, joined in call order, or null when there are none (#2473).
     * Per result, in order: the tool's spoken summary, then its presentation's spoken summary (the normal path's order),
     * then the visible confirmation with the check mark and quotes removed. Never the raw "✓ …" text.
     */
    fun actionSuccessSpokenTextInCurrentAttempt(): String? =
        attemptActionSuccesses.mapNotNull { success ->
            (success.spokenSummary ?: success.presentation?.toSpokenSummary())?.takeIf(String::isNotBlank)
                ?: speechTextOf(success.text)
        }.takeIf { it.isNotEmpty() }?.joinToString(" ")

    private fun speechTextOf(visibleText: String): String? =
        visibleText.replace("✓", "")
            .replace(Regex("[\"“”]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .takeIf(String::isNotBlank)

    /** The last terminal (executable) tool name, or null. Never returns "load_skill". */
    fun terminalToolName(): String? = terminalToolName

    /** The last terminal tool request, or null. */
    fun terminalToolRequest(): String? = terminalToolRequest

    /** The last terminal tool result, or null. */
    fun terminalToolResult(): String? = terminalToolResult

    /** Chip text for the terminal tool: the same text as in the bubble. A diagnostic goes to the model only (#3178). */
    fun terminalToolDetail(): String? = terminalToolResult

    /** The last terminal tool presentation, or null. */
    fun terminalToolPresentation(): ToolPresentation? = terminalToolPresentation

    /** The last terminal tool spoken summary, or null. */
    fun terminalToolSpokenSummary(): String? = terminalToolSpokenSummary

    /** The last terminal tool's failure when it carries in-app recovery actions (#1859), else null. */
    fun terminalToolSettingsFailure(): SkillResult.Failure? = terminalToolSettingsFailure

    /** True when the last terminal tool was a DirectReply. */
    fun terminalToolWasDirectReply(): Boolean = terminalToolWasDirectReply

    /** Whether the turn's terminal executable tool succeeded. Turn-level (survives retry). */
    fun terminalToolSucceeded(): Boolean = terminalToolOutcome.isSuccess()

    /** Whether the turn's terminal executable tool failed. Turn-level (survives retry). */
    fun terminalToolFailed(): Boolean = terminalToolOutcome.isFailure()

    fun attemptToolSequence(): String = buildString {
        if (attemptToolNames.isEmpty()) { append("none"); return@buildString }
        attemptToolNames.joinTo(this, ">")
    }

    fun turnToolSequence(): String = buildString {
        if (turnToolNames.isEmpty()) { append("none"); return@buildString }
        turnToolNames.joinTo(this, ">")
    }

    /** The terminal tool name for diagnostics, or "none". */
    fun terminalToolNameOrDefault(): String = terminalToolName ?: "none"

    // -------------------------------------------------------------------------
    // Internal tool-call tracking helpers
    // -------------------------------------------------------------------------

    /** Records a tool call for per-attempt, per-turn, terminal, and opt-in local diagnostics. */
    private fun recordToolCall(
        name: String,
        request: String,
        arguments: Map<String, String>?,
    ): Int? {
        toolCalledInThisTurn = true
        setLastToolCall(name, request)
        attemptToolNames.add(name)
        turnToolNames.add(name)
        if (name != "run_intent" && name !in FramedTurnGate.READ_ONLY_SKILLS) actionRequestsThisTurn += request
        if (name == LOAD_SKILL_NAME) {
            attemptLoadSkillCalled = true
        } else {
            attemptTerminalToolCalled = true
        }
        val diagnosticArguments = arguments ?: return null
        return synchronized(localDiagnosticLock) {
            if (!localDiagnosticCaptureEnabled) {
                null
            } else {
                val order = localDiagnosticCalls.size
                localDiagnosticCalls += LocalToolCallDiagnostic(
                    order = order,
                    name = name,
                    arguments = diagnosticArguments,
                    terminal = name != LOAD_SKILL_NAME,
                )
                order
            }
        }
    }

    private fun recordLocalToolResult(
        order: Int?,
        resultType: String,
        resultContent: String?,
        toolResult: Map<String, String>,
        succeeded: Boolean,
        directReply: Boolean,
        deliveredToModel: Boolean,
    ) {
        if (order == null) return
        synchronized(localDiagnosticLock) {
            val call = localDiagnosticCalls.getOrNull(order) ?: return@synchronized
            localDiagnosticCalls[order] = call.copy(
                resultType = resultType,
                resultContent = resultContent,
                toolResult = toolResult.toMap(),
                succeeded = succeeded,
                directReply = directReply,
                deliveredToModel = deliveredToModel,
            )
        }
    }

    /** Records the actual SkillResult outcome, independent of its rendered text. */
    private fun recordToolOutcome(name: String, succeeded: Boolean) {
        val outcome = if (succeeded) {
            ToolExecutionOutcome.SUCCEEDED
        } else {
            ToolExecutionOutcome.FAILED
        }
        if (name == LOAD_SKILL_NAME) {
            attemptLoadSkillOutcome = outcome
        } else {
            attemptTerminalToolOutcome = outcome
        }
    }

    /** The text of [result] that the user may see. An error that is not written for the user is replaced (#3178). */
    private fun userResultOf(result: Map<String, String>): String? =
        lastToolReplyForUser ?: result["result"] ?: result["error"]

    /** Marks the last tool's error as a hint for the model (#3178). The user gets [userReply] in its place. */
    private fun markModelHint(userReply: String = UnknownIntentReplies.GENERIC_REPLY) {
        lastToolIsModelHint = true
        lastToolReplyForUser = userReply
        lastToolUserFailure = userReply
    }

    /**
     * Refuses a run_intent call with [hint], which only the model reads (#3178). Nothing runs. [userReply] is what the user
     * gets when the model gives no answer of its own.
     */
    private fun rejectWithModelHint(
        diagnosticOrder: Int?,
        resultType: String,
        hint: String,
        userReply: String = UnknownIntentReplies.GENERIC_REPLY,
    ): Map<String, String> {
        markModelHint(userReply)
        lastToolResult = userReply
        recordToolOutcome("run_intent", succeeded = false)
        captureTerminalResult("run_intent")
        val toolResult = mapOf("status" to "error", "error" to hint)
        recordLocalToolResult(
            diagnosticOrder,
            resultType,
            hint,
            toolResult,
            succeeded = false,
            directReply = false,
            deliveredToModel = true,
        )
        return toolResult
    }

    /** After executeSkill returns, copies result metadata into terminal fields.
     * Only copies for non-load_skill tools. Also preserves the attempt-level outcome
     * so the turn-level outcome survives resetAttemptState(). */
    private fun captureTerminalResult(name: String) {
        if (name != LOAD_SKILL_NAME) {
            val succeeded = attemptTerminalToolOutcome.isSuccess()
            if (lastCallIsAction && (lastToolIsModelHint || succeeded)) actionHintPending = lastToolIsModelHint
            // #3178: a look-up that succeeds does not do what the refused action was meant to do, so that result stays.
            if (actionHintPending && succeeded) return
            terminalToolIsNoAction = lastToolIsModelHint
            terminalToolIsModelHint = lastToolIsModelHint
            terminalToolName = lastToolName
            terminalToolRequest = lastToolRequest
            terminalToolResult = lastToolResult
            terminalToolPresentation = lastToolPresentation
            terminalToolSpokenSummary = lastToolSpokenSummary
            terminalToolSettingsFailure = lastToolSettingsFailure
            terminalToolWasDirectReply = lastToolWasDirectReply
            terminalToolCapability = lastToolCapability
            terminalToolUserFailure = lastToolUserFailure
            terminalToolOutcome = attemptTerminalToolOutcome
            val succeededAction = name in ACTION_TOOL_NAMES &&
                attemptTerminalToolOutcome.isSuccess() &&
                !lastToolWasDirectReply
            lastToolResult?.takeIf { succeededAction && it.isNotBlank() }?.let {
                turnActionConfirmations += it
                attemptActionSuccesses += ActionSuccess(
                    text = it,
                    spokenSummary = lastToolSpokenSummary,
                    presentation = lastToolPresentation,
                )
            }
        }
    }

    /** Logs the per-attempt + per-turn + terminal diagnostic summary. */
    fun logToolSequence() {
        Log.d(TAG, buildString {
            append("llm_tools_tool_sequence:")
            append(" attempt="); append(attemptToolSequence())
            append(" turn="); append(turnToolSequence())
            append(" terminal="); append(terminalToolNameOrDefault())
        })
    }

    private fun setLastToolCall(name: String, request: String) {
        lastToolName = name
        lastToolRequest = request
        lastCallIsAction = name == "save_memory"
        lastToolResult = null
        lastToolPresentation = null
        lastToolSpokenSummary = null
        lastToolWasDirectReply = false
        lastToolCapability = null
        lastToolUserFailure = null
        lastToolReplyForUser = null
        lastToolIsModelHint = false
        lastToolSettingsFailure = null
        Log.d(TAG, "event_seq: tool_call name=$name argsLen=${request.length} args=${safeIdentifierArgs(request)}")
        if (DebugVerboseLog.active()) Log.d(TAG, "verbose_tool_call: name=$name request=$request")
    }

    /** Sanitised `{"skill_name"|"intent_name":"..."}` from a tool request; no other fields are logged. */
    private fun safeIdentifierArgs(request: String): String {
        val match = SAFE_IDENTIFIER_ARG.find(request) ?: return "{}"
        return """{"${match.groupValues[1]}":"${UnknownIntentReplies.loggableName(match.groupValues[2])}"}"""
    }


    /** Capability the current tool call needed but did not have, if any (drives the in-app permission prompt). */
    fun lastToolCapabilityRequired(): CapabilityKey? = lastToolCapability

    /** The terminal tool's access need, when that tool ran in the current attempt (#3120). */
    fun terminalToolCapabilityRequiredInCurrentAttempt(): CapabilityKey? =
        terminalToolCapability.takeIf { attemptTerminalToolCalled }

    /** The terminal tool's failure message for the user, when that tool ran in the current attempt (#3120). */
    fun terminalToolUserFailureInCurrentAttempt(): String? =
        terminalToolUserFailure.takeIf { attemptTerminalToolCalled || terminalToolIsModelHint }

    // -------------------------------------------------------------------------
    // Gateway tools — each delegates to the matching Skill.execute()
    // -------------------------------------------------------------------------

    @Tool(description = "Loads instructions for a gateway skill (meal_planner, run_js, run_intent). Load it when parameters or gateway-specific rules are unclear. For run_intent, a successful load_skill MUST be followed by run_intent for the original request before any final reply.")
    fun loadSkill(
        @ToolParam(description = "The gateway skill name to load, such as run_intent.") skillName: String,
    ): Map<String, String> {
        val request = """{"skill_name":"$skillName"}"""
        val arguments = if (localDiagnosticCaptureEnabled) mapOf("skill_name" to skillName) else null
        val diagnosticOrder = recordToolCall(LOAD_SKILL_NAME, request, arguments)
        Log.d(TAG, "ToolSet: loadSkill(${UnknownIntentReplies.loggableName(skillName)})")
        val resultBudget = loadSkillResultBudget.get()
        val result = executeSkill(
            LOAD_SKILL_NAME,
            mapOf("skill_name" to skillName),
            diagnosticOrder,
            maxToolResultTokens = resultBudget?.maxTokens,
        )
        return finishLoadSkillToolResult(result, diagnosticOrder, resultBudget)
    }

    private fun finishLoadSkillToolResult(
        result: Map<String, String>,
        diagnosticOrder: Int?,
        resultBudget: LoadSkillResultBudget?,
    ): Map<String, String> {
        val resultContent = result["result"] ?: result["error"] ?: result.values.firstOrNull().orEmpty()
        val resultType = when {
            "result" in result -> "Success"
            "error" in result -> "Failure"
            else -> "Unknown"
        }
        if (resultBudget == null) {
            lastToolResult = userResultOf(result)
            logLoadSkillToolResult(resultType, resultContent, deliveredToModel = true)
            return result
        }
        val resultTokens = LoadSkillToolResultBudget.estimateTokens(result)
        if (resultTokens <= resultBudget.maxTokens) {
            lastToolResult = userResultOf(result)
            logLoadSkillToolResult(resultType, resultContent, deliveredToModel = true)
            return result
        }

        attemptLoadSkillResultAborted = true
        lastToolResult = null
        recordLocalToolResult(
            diagnosticOrder,
            "ContextBudgetExceeded",
            result.values.firstOrNull().orEmpty(),
            emptyMap(),
            succeeded = false,
            directReply = false,
            deliveredToModel = false,
        )
        logLoadSkillToolResult("ContextBudgetExceeded", resultContent, deliveredToModel = false)
        Log.w(
            TAG,
            "load_skill_tool_result_context_abort resultTokens=$resultTokens budget=${resultBudget.maxTokens}",
        )
        resultBudget.abortContinuation()
        return emptyMap()
    }

    private fun logLoadSkillToolResult(
        resultType: String,
        content: String,
        deliveredToModel: Boolean,
    ) {
        Log.d(
            TAG,
            "event_seq: tool_result name=$LOAD_SKILL_NAME " +
                "resultType=$resultType directReply=false " +
                "deliveredToModel=$deliveredToModel " +
                "content=\"${content.take(256).replace("\n", "\\n").replace("\"", "\\\"")}\"",
        )
    }

    @Tool(description = "Native Android actions and list/note operations. Call run_intent directly when the action is clear. Reserving, blocking, booking or scheduling time ('keep Friday free') is create_calendar_event; date/time words alone are not. Alarms, timers, reminders and date/time queries keep their own intents. NOT for weather, system info, web search, or currency; use dedicated top-level tools.")
    fun runIntent(
        @ToolParam(description = "One exact name. Common names: ${RunIntentSkill.COMMON_INTENT_NAMES}. For any other action call load_skill('run_intent') first; never make up a name.") intentName: String,
        @ToolParam(description = "A valid JSON object encoded as a string, not CSV or separate fields. For get_date_diff: ${RunIntentSkill.GET_DATE_DIFF_PARAMETER_HELP}. For bulk_add_to_list, use items as one JSON array of strings and pass the requested list_name. For create_calendar_event use title, date (pass relative dates as-is like \"next friday\"), time (HH:MM 24h; a bare hour with no colon is 1 to 7 pm, 8 to 11 am, 12 noon, unless the user wrote am or pm after it), duration_minutes (integer minutes from start to end). A day and a part of the day are enough: choose time and duration, don't ask. For other intents, pass required fields directly.") parameters: String,
    ): Map<String, String> {
        val resolvedIntentName = resolveRunIntentName(intentName)
        if (resolvedIntentName != intentName) {
            Log.i(TAG, "ToolSet: normalized run_intent '${UnknownIntentReplies.loggableName(intentName)}' to '${resolvedIntentName?.let { UnknownIntentReplies.loggableName(it) }}'")
        }
        val request =
            """{"intent_name":"$intentName","parameters":${if (parameters.isBlank()) "{}" else parameters}}"""
        val arguments = if (localDiagnosticCaptureEnabled) {
            mapOf("intent_name" to intentName, "parameters" to parameters)
        } else {
            null
        }
        // #2424 — the unknown-intent hint executes nothing, so the safe sandbox lets it through to the hint below.
        val unknownHintWouldApply = isUnknownRunIntentName(resolvedIntentName) &&
            RunIntentSkill.dndToggleFor(resolvedIntentName, mapOf("state" to "on")) == null &&
            unknownIntentHintsThisTurn < MAX_UNKNOWN_INTENT_HINTS_PER_TURN
        if (isSafeModelTestActive() &&
            !isAllowedSafeModelTestRunIntent(resolvedIntentName, parameters) &&
            !unknownHintWouldApply
        ) {
            recordRunIntentRejected(IntentOutcome.FAILURE)
            return denyInSafeModelTest("run_intent", request, arguments)
        }
        // #3178: the model puts a memory in run_intent. It goes the way of a save_memory call, with all of its checks.
        memoryInRunIntent(mapOf("intent_name" to resolvedIntentName, "parameters" to parameters))?.let { return saveMemory(it) }
        notAskedFor(resolvedIntentName)?.let {
            recordRunIntentRejected(IntentOutcome.FAILURE)
            return it
        }
        framedTurnGate?.refusalForIntent(resolvedIntentName)?.let {
            recordRunIntentRejected(IntentOutcome.FAILURE)
            return denyByGate("run_intent", resolvedIntentName ?: intentName, request, arguments, it)
        }
        val hadTerminalCall = attemptTerminalToolCalled
        val diagnosticOrder = recordToolCall("run_intent", request, arguments)
        if (isAction(resolvedIntentName)) actionRequestsThisTurn += request
        lastCallIsAction = isAction(resolvedIntentName) && !namesLookUp(resolvedIntentName)
        Log.d(TAG, "ToolSet: runIntent(${resolvedIntentName?.let { UnknownIntentReplies.loggableName(it) } ?: "unknown"}, paramsLen=${parameters.length})")

        // #3053: the same check runs for a text tool call (ChatViewModel), so a refused create never reaches the skill.
        if (resolvedIntentName == "create_calendar_event" && calendarCreateRefused(resolvedIntentName)) {
            Log.i(TAG, "ToolSet: create_calendar_event refused, the user did not ask for an event")
            recordRunIntentRejected(IntentOutcome.FAILURE)
            val refusal = CalendarEventRequest.REFUSAL
            val toolResult = mapOf("status" to "error", "error" to refusal)
            recordLocalToolResult(
                diagnosticOrder,
                "Refused",
                refusal,
                toolResult,
                succeeded = false,
                directReply = false,
                deliveredToModel = true,
            )
            markCalendarCreateRefused()
            return toolResult
        }

        val reservedSkillNames = setOf(
            "load_skill",
            "run_intent",
            "run_js",
            "get_weather",
            "get_weather_gps",
            "query_wikipedia",
            "meal_planner",
            "save_memory",
            "search_memory",
            "get_system_info",
        )
        if (resolvedIntentName in reservedSkillNames || resolvedIntentName in RunIntentSkill.CHAT_ONLY_INTENTS) {
            recordRunIntentRejected(IntentOutcome.UNKNOWN_SKILL)
            val error = if (resolvedIntentName in RunIntentSkill.CHAT_ONLY_INTENTS) {
                "Invalid run_intent call: '$resolvedIntentName' runs only from chat when the user answers a forget question. Tell the user to say 'forget that …' or use the Memory screen."
            } else {
                "Invalid run_intent call: '$resolvedIntentName' is a skill name, not an intent. Use load_skill first for skills like meal_planner or query_wikipedia."
            }
            return rejectWithModelHint(diagnosticOrder, "Rejected", error)
        }

        val args = mutableMapOf("intent_name" to resolvedIntentName)
        try {
            val json = org.json.JSONObject(parameters.ifBlank { "{}" })
            args.putAll(json.toolArguments())
        } catch (e: Exception) {
            if (parameters.isNotBlank()) {
                recordRunIntentRejected(IntentOutcome.PARSE_ERROR)
                val error = "Invalid parameters: expected a JSON object. Got: ${parameters.take(120)}"
                Log.w(TAG, "ToolSet: runIntent params not valid JSON — failing closed: ${e.javaClass.simpleName}")
                return rejectWithModelHint(diagnosticOrder, "Rejected", error)
            }
            Log.w(TAG, "ToolSet: runIntent blank params parse, using empty: ${e.javaClass.simpleName}")
        }

        // #3325 / #3330: read send and reminder alias keys before any check below sees the arguments.
        val normalizedArgs = NativeIntentHandler.withReminderAliases(
            resolvedIntentName.orEmpty(),
            NativeIntentHandler.withSendAliases(resolvedIntentName.orEmpty(), args),
        )
        args.putAll(normalizedArgs.mapValues { it.value.orEmpty() })

        // #3347: a set_timer runs for the length that the user's own message gives, when the model's call gives another one.
        val timerArgs = timerArgsFromMessage(resolvedIntentName, args)
        if (timerArgs != null) {
            args.clear()
            args.putAll(timerArgs)
        }

        // #3326: the message asks for an alarm to move, so no alarm is added or cancelled.
        alarmChangeFromMessage(resolvedIntentName, args)?.let {
            args.clear()
            args.putAll(it)
        }

        // #2424 — an invented intent name gets a hint the model can act on (load_skill, or a near valid name).
        // Only the first one per turn; a second unknown name falls through to the user-facing failure.
        if (isUnknownRunIntentName(resolvedIntentName) &&
            RunIntentSkill.dndToggleFor(resolvedIntentName, args) == null &&
            unknownIntentHintsThisTurn < MAX_UNKNOWN_INTENT_HINTS_PER_TURN
        ) {
            unknownIntentHintsThisTurn++
            recordRunIntentRejected(IntentOutcome.FAILURE)
            // load_skill with a zero result budget cannot return the catalogue, so the hint must not send the model there.
            val canLoadSkill = loadSkillCanReturnInstructions(loadSkillResultBudget.get()?.maxTokens)
            val suggestions = closestRunIntentNames(resolvedIntentName)
            val error = unknownRunIntentHint(resolvedIntentName, suggestions, canLoadSkill = canLoadSkill)
            if (DebugVerboseLog.active()) {
                Log.i(
                    TAG,
                    "ToolSet: unknown run_intent '${UnknownIntentReplies.loggableName(resolvedIntentName)}' hint " +
                        "suggestions=${suggestions.size} loadSkillFits=$canLoadSkill",
                )
            }
            // The hint is not a terminal call, but the turn must still end as a failure if the model gives up:
            // ChatViewModel then shows the honest UnknownIntentReplies text.
            attemptTerminalToolCalled = hadTerminalCall
            return rejectWithModelHint(diagnosticOrder, "UnknownIntent", error, UnknownIntentReplies.replyFor(resolvedIntentName))
        }

        // #2463 — the model reaches for open_app Settings after an unknown-intent hint when the real request is unsupported.
        // Launching Settings does not do the request, so this turn gets an honest failure instead. Per-turn state only:
        // unknownIntentHintsThisTurn is reset by resetTurnState(). A direct "open settings" with no hint still runs.
        if (resolvedIntentName == "open_app" &&
            unknownIntentHintsThisTurn > 0 &&
            isSettingsAppTarget(args["app_name"])
        ) {
            Log.i(TAG, "ToolSet: open_app Settings refused after an unknown run_intent hint")
            val toolResult = mapOf("status" to "error", "error" to SETTINGS_AFTER_HINT_REPLY)
            recordLocalToolResult(
                diagnosticOrder,
                "SettingsAfterHint",
                SETTINGS_AFTER_HINT_REPLY,
                toolResult,
                succeeded = false,
                directReply = false,
                deliveredToModel = true,
            )
            recordRunIntentRejected(IntentOutcome.FAILURE)
            lastToolResult = SETTINGS_AFTER_HINT_REPLY
            recordToolOutcome("run_intent", succeeded = false)
            captureTerminalResult("run_intent")
            // No device action ran, so the turn is not reported as "the action ran" (same as the unknown-intent hint).
            terminalToolIsNoAction = true
            return toolResult
        }

        // #3141: the same check runs for a text tool call (ChatViewModel).
        if (clockCallStopped(args.getValue("intent_name"), args)) {
            Log.i(TAG, "ToolSet: $resolvedIntentName not run, asked=${turnHeldClock != null}")
            recordRunIntentRejected(IntentOutcome.FAILURE)
            runBlocking { askAfterRefusedYes() }
            val stopped = lastToolResult ?: CLOCK_STOPPED
            val toolResult = mapOf("status" to "stopped", "error" to stopped)
            recordLocalToolResult(
                diagnosticOrder, "Stopped", stopped, toolResult, succeeded = false, directReply = false, deliveredToModel = true,
            )
            return toolResult
        }
        val result = executeSkill("run_intent", args, diagnosticOrder)
        lastToolResult = userResultOf(result)
        captureTerminalResult("run_intent")
        return result
    }

    /** #3347: a set_timer worked in this turn. Only the first one that works is checked against the message. */
    private var timerSetThisTurn = false

    /** #3347: the length in seconds of the model's last checked set_timer call and the user's own, when they differ. */
    private var turnTimerFix: Pair<Long, Long>? = null

    /**
     * #3347: the arguments that a set_timer call runs with, shared by the tool call ([runIntent]) and the text tool call (ChatViewModel).
     * The length of the user's message replaces the model's when the two differ. Null when the call stays as the model made it.
     */
    fun timerArgsFromMessage(intentName: String?, args: Map<String, String>): Map<String, String>? {
        if (intentName != "set_timer" || timerSetThisTurn) return null
        turnTimerFix = null
        val said = ClockRequest.timerLengthInMessage(turnUserMessage, turnPreviousAssistantReply)
        if (said == null) {
            // A number that is no time, and no time unit: a new unit key (#3347) is the model's guess, and it does not run.
            // duration_minutes and duration_hours are #3177 and stay as they are.
            val guessed = args.keys.any { it in NEW_UNIT_KEYS }
            if (!guessed || !ClockRequest.hasNumberButNoTimeUnit(turnUserMessage)) return null
            Log.i(TAG, "ToolSet: set_timer unit key not run, the message has a number and no time unit")
            return args - NEW_UNIT_KEYS
        }
        val modelled = runIntentArguments(intentName, args)["duration_seconds"]?.trim()?.toLongOrNull()?.takeIf { it > 0 }
        if (modelled == said) return null
        // No usable length from the model (missing, blank, not a number, or under an unknown key) counts as a wrong one.
        turnTimerFix = (modelled ?: ClockRequest.NO_TIMER_LENGTH) to said
        Log.i(TAG, "ToolSet: set_timer length taken from the message, the model's call differed")
        return (args - TIMER_LENGTH_KEYS) + ("duration_seconds" to said.toString())
    }

    /**
     * #3326: the arguments of a call that sets or cancels an alarm, when the user's message asks for an alarm to move: the same call as
     * change_alarm. So the user never ends with two alarms, or with none. Null when the call stays as the model made it. Shared by the tool
     * call ([runIntent]) and the text tool call (ChatViewModel).
     */
    fun alarmChangeFromMessage(intentName: String?, args: Map<String, String>): Map<String, String>? {
        val message = turnUserMessage?.takeIf { intentName in setOf("set_alarm", "cancel_alarm") && AlarmChange.asksForChange(it) } ?: return null
        Log.i(TAG, "ToolSet: $intentName run as ${AlarmChange.INTENT}, the message asks for an alarm to move")
        return AlarmChange.fromModelCall(message, intentName.orEmpty(), args, java.time.LocalDateTime.now()) + ("intent_name" to AlarmChange.INTENT)
    }

    /** #3347: a new send drops the last turn's correction, so a reply of the next turn (even a refused one) never repeats it. */
    fun clearTimerCorrection() {
        timerSetThisTurn = false
        turnTimerFix = null
    }

    /** #3347: the message gives a timer's length and none is set yet, so what the model says of it may be wrong and isn't spoken early. */
    fun timerLengthPendingInTurn(): Boolean = !timerSetThisTurn && ClockRequest.timerLengthInMessage(turnUserMessage, turnPreviousAssistantReply) != null

    /** #3347: a timer runs in this turn with the user's length, not the model's. */
    fun timerCorrectedInTurn(): Boolean = timerSetThisTurn && turnTimerFix != null

    /** #3347: [reply] with the length that the corrected timer really has. The same text when no timer was corrected. */
    fun withCorrectedTimer(reply: String): String =
        turnTimerFix?.takeIf { timerSetThisTurn }?.let { (wrong, right) -> ClockRequest.withTimerLength(reply, wrong, right) } ?: reply

    /**
     * #3053: the calendar gate, shared by the tool call ([runIntent]) and the text tool call (ChatViewModel). True when a
     * create_calendar_event must be refused this turn: the user's turn did not ask for an event and no router hand-off did.
     */
    fun calendarCreateRefused(intentName: String?): Boolean {
        if (intentName != "create_calendar_event") return false
        if (turnCalendarConfirmed) return false
        return !CalendarEventRequest.userAsksForCalendarEvent(turnUserMessage, turnPreviousUserMessage, turnPreviousAssistantReply)
    }

    /** Records a refused create. The refusal is not a terminal result, so the model's own reply is what the user sees. */
    fun markCalendarCreateRefused() {
        turnCalendarRefused = true
        lastToolResult = CalendarEventRequest.REFUSAL
        // No device action ran, so the turn is not reported as "the action ran" (same as the unknown-intent hint).
        terminalToolIsNoAction = true
        recordToolOutcome("run_intent", succeeded = false)
    }

    /**
     * #3141, #3149: true when this alarm, timer, reminder or calendar event must not run now. The app then asks [clockQuestion] after the model's answer.
     * The first held call of a turn waits for the yes, and the question says that another one isn't set.
     */
    fun clockCallStopped(intentName: String, args: Map<String, String>): Boolean {
        if (cancelRefused(intentName, args)) {
            if (turnRefusedCancel == null) {
                turnRefusedCancel = intentName
                turnRefusedYes = PlainAllCancel.refusesYes(intentName, args, turnUserMessage)
            }
            return stopClockCall(CANCEL_REFUSED)
        }
        if (intentName == AlarmChange.INTENT && !AlarmChange.mayModelChange(turnUserMessage, turnPreviousAssistantReply)) return stopClockCall(CLOCK_STOPPED)
        val decision = when {
            ClockRequest.isClockIntent(intentName) -> ClockRequest.decide(intentName, runIntentArguments(intentName, args) - "intent_name", turnUserMessage, turnPreviousAssistantReply)
            // #3149: a calendar event is asked about only for its day.
            intentName == "create_calendar_event" -> CalendarEventRequest.decideDay(args - "intent_name", turnUserMessage, turnPreviousAssistantReply)
            else -> return false
        }
        if (decision == ClockRequest.Decision.Run) return false
        if (decision is ClockRequest.Decision.Ask) {
            val held = turnHeldClock
            if (held == null) {
                turnHeldClock = QuickIntentRouter.MatchedIntent(intentName, decision.held, source = HELD_CLOCK_SOURCE)
                turnClockQuestion = decision.question
                turnQuestionIsWholeReply = decision.isWholeReply
            } else if (held.intentName != intentName || held.params != decision.held) {
                turnClockQuestion = "I haven't set ${decision.what}. Ask me again for that one.\n\n$turnClockQuestion"
            }
        }
        return stopClockCall(CLOCK_STOPPED)
    }

    /**
     * #3421: a lone yes that the model took for a cancel names no alarm, so after [clockCallStopped] the app asks its own question. The slot waits
     * for the answer, which cancels by id. Also for a call written as text (ChatViewModel).
     */
    suspend fun askAfterRefusedYes() {
        if (!turnRefusedYes || turnRefusedYesReply != null || turnSkillQuestion != null) return
        val params = mapOf("intent_name" to ClockRefusal.INTENT, ClockRefusal.KIND to ClockRefusal.ALARM)
        val result = try {
            skillRegistry.get().get("run_intent")?.execute(SkillCall(skillName = "run_intent", arguments = params, route = IntentRoute.LLM_TOOL))
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "ToolSet: the question which alarm to cancel failed: ${e.javaClass.simpleName}")
            null
        }
        when (result) {
            is SkillResult.SlotQuestion -> noteSkillQuestion("run_intent", params, result.request)
            is SkillResult.DirectReply -> turnRefusedYesReply = result.content.removePrefix("OK, ").replaceFirstChar(Char::uppercase)
            else -> Unit
        }
    }

    private fun stopClockCall(resultForModel: String): Boolean {
        turnClockStopped = true
        lastToolResult = resultForModel
        terminalToolIsNoAction = true
        recordToolOutcome("run_intent", succeeded = false)
        return true
    }

    /** #3157: `all` or `count` without a plain request for it, any cancel for "all except …", and after that every cancel that names no alarm or timer, so they don't go one by one. */
    private fun cancelRefused(intentName: String, args: Map<String, String>): Boolean =
        PlainAllCancel.refusesCall(intentName, args, turnUserMessage, turnPreviousAssistantReply) ||
            PlainAllCancel.refusesOne(intentName, args, turnUserMessage) ||
            PlainAllCancel.refusesYes(intentName, args, turnUserMessage) ||
            (turnRefusedCancel != null && intentName in RouterFrames.CANCEL_INTENTS && listOf("label", "time", "name").all { args[it].isNullOrBlank() })

    /** After a refused cancel (#3157): [reply] without the sentences that say something was cancelled, and without [otherDenial], which [clockQuestion] repeats. */
    fun withoutRefusedCancel(reply: String, otherDenial: String): String =
        if (turnRefusedCancel == null) reply else ClockRequest.withoutClaims(reply.replace(otherDenial, "").trim(), PlainAllCancel::claimsCancelled)

    /** True when an alarm, timer or reminder was stopped this turn, after a no or for a question. */
    fun clockStoppedInTurn(): Boolean = turnClockStopped

    /** What the app says about the stopped calls: that nothing was cancelled (#3157), and the question for [heldClockCall]. Empty after a no. */
    fun clockQuestion(): String =
        listOfNotNull(turnRefusedCancel?.let { if (turnRefusedYes) turnRefusedYesReply ?: PlainAllCancel.NO_ALARM_NAMED else PlainAllCancel.refusal(it, isPartDone = actionToolSucceededThisTurn) }, turnClockQuestion.ifEmpty { null }).joinToString("\n\n")

    /** The exact call that a yes to [clockQuestion] runs. */
    fun heldClockCall(): QuickIntentRouter.MatchedIntent? = turnHeldClock

    /** #3394: [call] waits for the answer to the reply [replyId] of a chat. It outlives the chat screen, as an open slot question does. */
    data class WaitingClockCall(val conversationId: String, val replyId: String?, val call: QuickIntentRouter.MatchedIntent)

    @Volatile
    private var waitingClockCall: WaitingClockCall? = null

    fun waitForClockAnswer(waiting: WaitingClockCall) {
        waitingClockCall = waiting
    }

    /** The call that waits in [conversationId], once: every message of the user takes it, whether it answers or not. */
    fun takeWaitingClockCall(conversationId: String): WaitingClockCall? =
        waitingClockCall?.takeIf { it.conversationId == conversationId }?.also { waitingClockCall = null }

    /** #3394: [clockQuestion] is the whole reply, and the model's own words are left out. */
    fun questionIsWholeReply(): Boolean = turnQuestionIsWholeReply && turnRefusedCancel == null

    /** #3394: a call of this turn ended in a skill's own question ("Which one should I change?"). The app asks it, and its slot waits for the answer. */
    fun skillAskedInTurn(): Boolean = turnSkillQuestion != null

    fun skillQuestion(): PendingSlotRequest? = turnSkillQuestion?.second

    /** Records the first [SkillResult.SlotQuestion] of the turn. Also for a call written as text (ChatViewModel). */
    fun noteSkillQuestion(skillName: String, args: Map<String, String>, request: PendingSlotRequest) {
        if (turnSkillQuestion == null) turnSkillQuestion = callKey(skillName, args) to request
    }

    private fun callKey(skillName: String, args: Map<String, String>) = args["intent_name"] ?: skillName

    /** True when a create was refused this turn (#3053) and no event was created after all (#3178). ChatViewModel uses it for the fallback and the no-claim check. */
    fun calendarCreateRefusedThisTurn(): Boolean = turnCalendarRefused && !turnCalendarCreated

    /**
     * The user said yes to the app's offer to add an event, and this turn created none (#3178): whatever the reply says, the app says so.
     * Not when another action worked, which may be what the yes was for.
     */
    fun calendarAgreedNotMade(): Boolean = calendarOfferedNotMade() && !actionToolSucceededThisTurn && UnaskedSecrets.isYes(turnUserMessage.orEmpty())

    /**
     * The reply before this turn ended with the app's offer to add an event, and this turn created none (#3178). A reply that states something
     * about a calendar is then about that event, whatever the user's words were and whatever else ran. Not after a clear no.
     */
    fun calendarOfferedNotMade(): Boolean = !turnCalendarCreated && CalendarEventRequest.endsWithOffer(turnPreviousAssistantReply) && !UnaskedSecrets.isNo(turnUserMessage.orEmpty())

    /**
     * #3053: true when this turn's user message or Jandal's reply before it speaks of a calendar, an event or an appointment.
     * The calendar fallback is shown only then, or when the model's reply speaks of one (#3178).
     */
    fun calendarTopicThisTurn(): Boolean =
        CalendarEventRequest.mentionsCalendar(turnUserMessage) || CalendarEventRequest.mentionsCalendar(turnPreviousAssistantReply)

    @Tool(description = "Run a JS-backed skill. Call loadSkill first to learn which skills are available and what parameters each needs.")
    fun runJs(
        @ToolParam(description = "A JSON object with skill_name (the JS skill to run) and data (a JSON object with the skill's parameters).") parameters: String,
    ): Map<String, String> {
        val request = parameters
        val arguments = if (localDiagnosticCaptureEnabled) mapOf("parameters" to parameters) else null
        if (isSafeModelTestActive()) {
            return denyInSafeModelTest("run_js", request, arguments)
        }
        framedTurnGate?.refusalForSkill("run_js")?.let { return denyByGate("run_js", "run_js", request, arguments, it) }
        val diagnosticOrder = recordToolCall("run_js", request, arguments)
        Log.d(TAG, "ToolSet: runJs(paramsLen=${parameters.length})")

        val args = mutableMapOf<String, String>()
        try {
            val json = org.json.JSONObject(parameters.ifBlank { "{}" })
            val skillName = json.optString("skill_name", "")
            val dataJson = json.opt("data")
            if (dataJson is org.json.JSONObject) {
                args.putAll(dataJson.toolArguments())
            }
            args["skill_name"] = skillName
        } catch (e: Exception) {
            Log.w(TAG, "ToolSet: runJs params parse failed, treating as empty: ${e.javaClass.simpleName}")
        }

        val result = executeSkill("run_js", args, diagnosticOrder)
        lastToolResult = userResultOf(result)
        captureTerminalResult("run_js")
        return result
    }

    @Tool(description = "Convert an amount between currencies at the latest ECB rates. NOT for unit conversion (run_intent convert_units).")
    fun convertCurrency(
        @ToolParam(description = "The amount to convert, as a number (e.g. '100', '50.75')") amount: String,
        @ToolParam(description = "Source currency code or full name (e.g. 'AUD', 'USD', 'Australian dollars')") fromCurrency: String,
        @ToolParam(description = "Target currency code or full name.") toCurrency: String,
    ): Map<String, String> {
        val request =
            """{"amount":"$amount","from_currency":"$fromCurrency","to_currency":"$toCurrency"}"""
        val arguments = if (localDiagnosticCaptureEnabled) {
            mapOf("amount" to amount, "from_currency" to fromCurrency, "to_currency" to toCurrency)
        } else {
            null
        }
        if (isSafeModelTestActive()) {
            return denyInSafeModelTest("convert_currency", request, arguments)
        }
        val diagnosticOrder = recordToolCall("convert_currency", request, arguments)
        Log.d(TAG, "ToolSet: convertCurrency(amount=$amount, from=$fromCurrency, to=$toCurrency)")

        val args = mapOf(
            "amount" to amount,
            "from_currency" to fromCurrency,
            "to_currency" to toCurrency,
        )

        val result = executeSkill("convert_currency", args, diagnosticOrder)
        lastToolResult = userResultOf(result)
        captureTerminalResult("convert_currency")
        return result
    }

    /** #2938: the result for a media or weather call when the user's message is only chat. It goes to the model alone, so its own answer is kept. Null when the call may run. */
    private fun notAskedFor(name: String?): Map<String, String>? = ChatNotRequest.refusal(name, turnUserMessage)?.let {
        Log.i(TAG, "ToolSet: $name not run, the message is chat")
        mapOf("result" to it)
    }

    /** The same check for a call written as text (ChatViewModel). */
    fun isTextCallNotAskedFor(json: String): Boolean {
        val call = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return false
        val intentName = call.optJSONObject("arguments")?.optString("intent_name")?.takeIf { it.isNotBlank() }
        return notAskedFor(intentName?.let { resolveRunIntentName(it.trim()) } ?: call.optString("name")) != null
    }

    @Tool(description = "Get current weather or a forecast. NOT for date, time, or general knowledge.")
    fun getWeather(
        @ToolParam(description = "Optional location/city name. Leave blank for device GPS location.") location: String,
        @ToolParam(description = "Forecast days starting today (1-7; use 2 for tomorrow). Omit or pass 0 for current conditions only.") forecastDays: String,
    ): Map<String, String> {
        val request = """{"location":"$location","forecast_days":"$forecastDays"}"""
        val arguments = if (localDiagnosticCaptureEnabled) {
            mapOf("location" to location, "forecast_days" to forecastDays)
        } else {
            null
        }
        if (isSafeModelTestActive()) {
            return denyInSafeModelTest("get_weather", request, arguments)
        }
        notAskedFor("get_weather")?.let { return it }
        val diagnosticOrder = recordToolCall("get_weather", request, arguments)
        Log.d(TAG, "ToolSet: getWeather(locationLen=${location.length}, forecastDays=$forecastDays)")

        val args = mutableMapOf<String, String>()
        if (location.isNotBlank()) {
            args["location"] = location
        }
        args.putAll(forecastWindowArgs(forecastDays, turnUserMessage))
        Log.d(TAG, "ToolSet: getWeather effective window=${args.filterKeys { it != "location" }}")

        val result = executeSkill("get_weather_gps", args, diagnosticOrder)
        lastToolResult = userResultOf(result)
        captureTerminalResult("get_weather")
        return result
    }

    /**
     * Forecast window for get_weather_gps, decided from the user's turn when the model asked for at most one day (#2033).
     * A model forecastDays of 2 or more is kept, so an implicit comparison ("hotter tomorrow?") keeps today's row.
     * Turn with "tomorrow" and "today" gives forecast_days=2; "tomorrow" alone gives day=tomorrow (one row, the same
     * request the QuickIntentRouter path sends). Otherwise the model's forecastDays is used unchanged.
     */
    private fun forecastWindowArgs(modelForecastDays: String, userMessage: String?): Map<String, String> {
        val message = userMessage.orEmpty()
        val modelDays = modelForecastDays.trim().toIntOrNull() ?: 0
        val asksTomorrow = TOMORROW_WORD.containsMatchIn(message) && modelDays <= 1
        return when {
            asksTomorrow && TODAY_WORD.containsMatchIn(message) -> mapOf("forecast_days" to "2")
            asksTomorrow -> mapOf("day" to "tomorrow")
            modelForecastDays.isNotBlank() && modelForecastDays != "0" -> mapOf("forecast_days" to modelForecastDays)
            else -> emptyMap()
        }
    }

    /**
     * #3404: the arguments with which the tool call [toolName] runs its skill, for the same call written as text. Only for lookups that
     * change nothing and answer with text for the user, with exactly the arguments the tool declares. Null for any other call: an action,
     * a save or a memory search runs only as a real tool call. Null too when a tool was called in this turn, as its result may hold the text.
     */
    fun lookupArgumentsFromText(toolName: String, given: Map<String, String>): Map<String, String>? {
        if (isSafeModelTestActive() || toolCalledInThisTurn || notAskedFor(toolName) != null) return null
        return when (toolName) {
            "query_wikipedia" -> given.takeIf { it.keys == setOf("query") && it.getValue("query").isNotBlank() }
                ?.plus(listOfNotNull(turnUserMessage?.let { QueryWikipediaSkill.QUESTION_ARGUMENT to it }))
            "convert_currency" -> given.takeIf { it.keys == setOf("amount", "from_currency", "to_currency") && it.values.none(String::isBlank) }
            "get_weather" -> given.takeIf { (it.keys - setOf("location", "forecast_days")).isEmpty() }?.let {
                it.filter { (key, value) -> key == "location" && value.isNotBlank() } + forecastWindowArgs(it["forecast_days"].orEmpty(), turnUserMessage)
            }
            else -> null
        }
    }

    @Tool(description = "Look up a named person, place, organisation, event, or other encyclopedia topic on Wikipedia. Use ONLY for explicit Wikipedia searches or fact lookups about a specific named entity. NOT for unit, measurement, or cooking conversions (cups, grams, ml, tbsp), arithmetic, weather, date/time, definitions, or how-to questions — answer those directly without a tool.")
    fun queryWikipedia(
        @ToolParam(description = "Topic or article title.") query: String,
    ): Map<String, String> {
        val request = """{"query":"${query.replace("\"", "\\\"").take(200)}"}"""
        val arguments = if (localDiagnosticCaptureEnabled) mapOf("query" to query) else null
        if (isSafeModelTestActive()) {
            return denyInSafeModelTest("query_wikipedia", request, arguments)
        }
        val diagnosticOrder = recordToolCall("query_wikipedia", request, arguments)
        Log.d(TAG, "ToolSet: queryWikipedia(queryLen=${query.length})")
        val skillArgs = buildMap {
            put("query", query)
            turnUserMessage?.let { put(QueryWikipediaSkill.QUESTION_ARGUMENT, it) }
        }
        val result = executeSkill("query_wikipedia", skillArgs, diagnosticOrder)
        lastToolResult = userResultOf(result)?.let(::toVisibleWikipediaEvidenceResult)
        captureTerminalResult("query_wikipedia")
        return result
    }

    @Tool(description = "Get current date/time and device info: hardware tier, available memory, battery level. ALWAYS use this for current date, time, or day queries.")
    fun getSystemInfo(): Map<String, String> {
        val request = "{}"
        val arguments = if (localDiagnosticCaptureEnabled) emptyMap<String, String>() else null
        if (isSafeModelTestActive()) {
            return denyInSafeModelTest("get_system_info", request, arguments)
        }
        val diagnosticOrder = recordToolCall("get_system_info", request, arguments)
        Log.d(TAG, "ToolSet: getSystemInfo()")
        val result = executeSkill("get_system_info", emptyMap(), diagnosticOrder)
        lastToolResult = userResultOf(result)
        captureTerminalResult("get_system_info")
        return result
    }

    @Tool(description = "Save an important fact or preference to long-term memory. NOT for list items, calendar events, or alarms — use runIntent for those. Dictated items (\"apples, bread, eggs\") go to runIntent bulk_add_to_list.")
    fun saveMemory(
        @ToolParam(description = "The exact fact or preference. Use the user's name in the third person if you know it; otherwise keep the user's words.") content: String,
    ): Map<String, String> {
        val request = """{"content":"${content.replace("\"", "\\\"").take(200)}"}"""
        val arguments = if (localDiagnosticCaptureEnabled) mapOf("content" to content) else null
        if (isSafeModelTestActive()) {
            return denyInSafeModelTest("save_memory", request, arguments)
        }
        val gate = framedTurnGate
        // #2956: a repeat, or a memory the user took back, is answered to the model only. It records no terminal tool, so the reply the user sees is kept.
        gate?.quietSaveAnswer(content)?.let { answer ->
            // The repeat also ends a load_skill chain, so the reply is not failed as a chain with no tool.
            attemptLoadSkillCalled = false
            attemptLoadSkillOutcome = ToolExecutionOutcome.NOT_CALLED
            return mapOf("result" to answer)
        }
        gate?.refusalForSkill("save_memory")?.let { return denyByGate("save_memory", "save_memory", request, arguments, it) }
        // #2452: a refusal is told to the model only. It records no terminal tool, so the model's answer to the user is kept.
        val checked = refusalOfSave(content)
        val refusal = checked.getOrNull()
        if (refusal != null) {
            saveFailedThisTurn = true
            if (refusal == SECRET_NOT_SAVED) codeRefusedThisTurn = true
            // The user did not ask for an unasked code, so nothing is said about it beside a save that worked (#2981).
            if ((refusal != SECRET_NOT_SAVED && refusal != STATE_NOT_KEPT) || !memorySavedInTurn()) lastSaveRefusal = refusal
            attemptLoadSkillCalled = false
            attemptLoadSkillOutcome = ToolExecutionOutcome.NOT_CALLED
            SkillOutcomeEvents.record(
                SkillCall("save_memory", emptyMap(), route = IntentRoute.LLM_TOOL),
                SkillResult.Failure("save_memory", refusal),
            )
            Log.i(TAG, "event_seq: save_memory refused, ${if (refusal == SECRET_NOT_SAVED) "unasked secret" else "not supported by the chat"}")
            return mapOf("result" to if (refusal == SECRET_NOT_SAVED) SECRET_REFUSED_FOR_MODEL else SAVE_REFUSED_FOR_MODEL)
        }
        val diagnosticOrder = recordToolCall("save_memory", request, arguments)
        Log.d(TAG, "ToolSet: saveMemory(contentLen=${content.length})")
        val result = executeSkill("save_memory", mapOf("content" to content), diagnosticOrder, alreadyChecked = checked.isSuccess)
        // A direct reply is a clarifying question: nothing was stored.
        if (result["error"] == null && !lastToolWasDirectReply) gate?.recordSave(content)
        lastToolResult = userResultOf(result)
        lastSaveRefusal = null
        if (result["error"] == null && !lastToolWasDirectReply) lastToolResult?.let(savedThisTurn::add)
        captureTerminalResult("save_memory")
        return result
    }

    /** A failure when the check did not run. The skill then runs it, and saves nothing if it fails again. */
    private fun refusalOfSave(content: String): Result<String?> = runCatching {
        val skill = checkNotNull(skillRegistry.get().get("save_memory") as? SaveMemorySkill)
        runBlocking { skill.refusal(content, turnConversationId) }
    }

    @Tool(description = "Search saved memories and past conversations. NOT for web search, Wikipedia, or weather. To delete a memory the user can say 'forget that ...' or use the Memory screen; you have no tool that deletes memories.")
    fun searchMemory(
        @ToolParam(description = "What to search for in saved memories and past messages.") query: String,
    ): Map<String, String> {
        val request = """{"query":"$query"}"""
        val arguments = if (localDiagnosticCaptureEnabled) mapOf("query" to query) else null
        if (isSafeModelTestActive()) {
            return denyInSafeModelTest("search_memory", request, arguments)
        }
        val diagnosticOrder = recordToolCall("search_memory", request, arguments)
        Log.d(TAG, "ToolSet: searchMemory(queryLen=${query.length})")
        val question = turnUserMessage?.let { mapOf(SearchMemorySkill.QUESTION_ARGUMENT to it) }.orEmpty()
        val result = executeSkill("search_memory", mapOf("query" to query) + question, diagnosticOrder)
        lastToolResult = userResultOf(result)
        captureTerminalResult("search_memory")
        return result
    }

    /** Records a rejected Gemma run_intent call before any dispatch. Never logs the intent or skill name (#1870). */
    private fun recordRunIntentRejected(outcome: IntentOutcome) {
        JandalEvents.record("intent", "run_intent", "route" to IntentRoute.LLM_TOOL, "success" to false, "outcome" to outcome)
    }

    // -------------------------------------------------------------------------
    // Internal dispatch
    private fun executeSkill(
        skillName: String,
        args: Map<String, String>,
        diagnosticOrder: Int?,
        maxToolResultTokens: Int? = null,
        alreadyChecked: Boolean = false,
    ): Map<String, String> {
        if (isSafeModelTestActive() && !isAllowedSafeModelTestDispatch(skillName, args)) {
            JandalEvents.record("skill", skillName, "route" to IntentRoute.LLM_TOOL, "success" to false, "outcome" to IntentOutcome.FAILURE)
            recordToolOutcome(skillName, succeeded = false)
            val toolResult = mapOf("error" to "Blocked by safe model-test allowlist")
            recordLocalToolResult(
                diagnosticOrder,
                "Blocked",
                toolResult["error"],
                toolResult,
                succeeded = false,
                directReply = false,
                deliveredToModel = true,
            )
            return toolResult
        }
        val skill = skillRegistry.get().get(skillName)
            ?: run {
                JandalEvents.record("skill", skillName, "route" to IntentRoute.LLM_TOOL, "success" to false, "outcome" to IntentOutcome.UNKNOWN_SKILL)
                recordToolOutcome(skillName, succeeded = false)
                markModelHint()
                val toolResult = mapOf("error" to "Unknown skill: $skillName")
                recordLocalToolResult(
                    diagnosticOrder,
                    "UnknownSkill",
                    toolResult["error"],
                    toolResult,
                    succeeded = false,
                    directReply = false,
                    deliveredToModel = true,
                )
                return toolResult
            }

        // #3394: the user is being asked about this call, so a second try of the model is a guess, and it does not run.
        if (turnSkillQuestion?.first == callKey(skillName, args)) {
            Log.i(TAG, "ToolSet: $skillName not run, its question is open")
            recordToolOutcome(skillName, succeeded = false)
            val toolResult = mapOf("status" to "stopped", "error" to QUESTION_OPEN)
            recordLocalToolResult(
                diagnosticOrder, "Stopped", QUESTION_OPEN, toolResult, succeeded = false, directReply = false, deliveredToModel = true,
            )
            return toolResult
        }

        val call = SkillCall(
            skillName = skillName,
            arguments = args,
            maxToolResultTokens = maxToolResultTokens,
            route = IntentRoute.LLM_TOOL,
            sourceMessageIds = turnSourceMessageIds,
            conversationId = turnConversationId,
            alreadyChecked = alreadyChecked,
        )
        val hadRun = runIntentMayHaveRunThisTurn
        // Set before the call, so that it stays set when the skill throws.
        if (skillName == "run_intent") runIntentMayHaveRunThisTurn = true
        return try {
            val result = runBlocking { SkillOutcomeEvents.execute(skill, call) }
            if (result is SkillResult.Failure || result is SkillResult.ParseError || result is SkillResult.UnknownSkill) runIntentMayHaveRunThisTurn = hadRun
            lastToolCapability = (result as? SkillResult.CapabilityRequired)?.capabilityKey
            lastToolUserFailure = (result as? SkillResult.Failure)?.takeUnless { it.fallThroughToModel }?.error?.takeIf { it.isNotBlank() }
            if ((result as? SkillResult.Failure)?.modelHint != null) markModelHint(result.error)
            if (result is SkillResult.ParseError || result is SkillResult.UnknownSkill) markModelHint()
            if (result is SkillResult.SlotQuestion) noteSkillQuestion(skillName, args, result.request)
            val succeeded = result is SkillResult.Success || result is SkillResult.DirectReply
            if (succeeded && skillName != LOAD_SKILL_NAME) actionExecutedThisTurn = true
            recordToolOutcome(skillName, succeeded)
            if (succeeded && lastCallIsAction) actionToolSucceededThisTurn = true
            noteKept(skillName, args, result)
            if (result is SkillResult.Success && args["intent_name"] in CLOCK_SETTING_INTENTS) clockSetThisTurn = true
            if (skillName == "save_memory" && !succeeded) saveFailedThisTurn = true
            lastToolWasDirectReply = result is SkillResult.DirectReply
            lastToolSettingsFailure = (result as? SkillResult.Failure)?.takeIf { it.actions.isNotEmpty() }
            lastToolPresentation = when (result) {
                is SkillResult.Success -> result.presentation
                is SkillResult.DirectReply -> result.presentation
                else -> null
            }
            lastToolSpokenSummary = when (result) {
                is SkillResult.Success -> result.spokenSummary
                is SkillResult.DirectReply -> result.spokenSummary
                else -> null
            }
            // The map returned below goes to LiteRT for every result, DirectReply included.
            val resultContent = when (result) {
                is SkillResult.Success -> result.content
                is SkillResult.DirectReply -> result.content
                is SkillResult.Failure -> result.textForModel
                // The model reads the question. The app asks it, and opens its slot (#3394).
                is SkillResult.SlotQuestion -> result.request.promptMessage
                else -> result::class.simpleName ?: "Unknown"
            }
            if (skillName != LOAD_SKILL_NAME) {
                Log.d(
                    TAG,
                    "event_seq: tool_result name=$skillName " +
                        "resultType=${result::class.simpleName} " +
                        "directReply=$lastToolWasDirectReply " +
                        "deliveredToModel=true " +
                        "contentLen=${resultContent.length}",
                )
            }
            if (DebugVerboseLog.active()) Log.d(TAG, "verbose_tool_result: name=$skillName content=$resultContent")
            val toolResult = when (result) {
                is SkillResult.Success -> mapOf("result" to result.content)
                is SkillResult.DirectReply -> mapOf("result" to result.content)
                is SkillResult.SlotQuestion -> mapOf("result" to result.request.promptMessage)
                is SkillResult.Failure -> mapOf("error" to result.textForModel) +
                    (result.technicalDetail?.let { mapOf("detail" to it) } ?: emptyMap())
                is SkillResult.ParseError -> mapOf("error" to "Parse error: ${result.reason}")
                is SkillResult.UnknownSkill -> mapOf("error" to "Unknown skill: ${result.skillName}")
                is SkillResult.CapabilityRequired -> mapOf(
                    "error" to when (result.capabilityKey) {
                        // The app already shows the calendar permission request and the user-facing copy;
                        // repair steps here would repeat it on a voice turn.
                        CapabilityKey.CalendarLookup, CapabilityKey.CalendarWrite -> "Waiting for calendar permission."
                        else -> result.capabilityKey.requiredReply()
                    },
                )
            }
            recordLocalToolResult(
                diagnosticOrder,
                result::class.simpleName ?: "Unknown",
                resultContent,
                toolResult,
                succeeded = succeeded,
                directReply = lastToolWasDirectReply,
                deliveredToModel = true,
            )
            toolResult
        } catch (e: Exception) {
            SkillOutcomeEvents.record(call, SkillResult.unexpected(skillName))
            recordToolOutcome(skillName, succeeded = false)
            // An exception's message is not written for the user either (#3178). It is no hint: the skill may have done something.
            lastToolReplyForUser = UnknownIntentReplies.GENERIC_REPLY
            lastToolPresentation = null
            lastToolSpokenSummary = null
            Log.e(TAG, "ToolSet: $skillName execution failed", e)
            val error = e.message ?: "Unknown error executing $skillName"
            val toolResult = mapOf("error" to error)
            recordLocalToolResult(
                diagnosticOrder,
                "Exception",
                error,
                toolResult,
                succeeded = false,
                directReply = false,
                deliveredToModel = true,
            )
            toolResult
        }
    }
}
