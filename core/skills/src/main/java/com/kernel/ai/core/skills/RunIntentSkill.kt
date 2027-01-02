package com.kernel.ai.core.skills
import com.kernel.ai.core.inference.diagnostics.IntentOutcome
import com.kernel.ai.core.inference.diagnostics.JandalEvents

import com.kernel.ai.core.skills.natives.NativeIntentHandler
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import javax.inject.Inject
import javax.inject.Singleton

private data class RunIntentModelAction(val name: String, val parameterHelp: String)
private data class RunIntentModelCategory(val title: String, val actions: List<RunIntentModelAction>)

/**
 * Gateway skill that mirrors Google AI Edge Gallery's `run_intent` pattern.
 *
 * All native Android device actions are routed through this single skill so the model only
 * needs to know ONE function name for all device operations. The [NativeIntentHandler] then
 * maps [intent_name] to the concrete Android API or system Intent.
 *
 * Additional params (time, subject, body, message, label, day) are passed alongside
 * intent_name in the tool call and forwarded to the handler as-is.
 * For set_alarm, pass `time` as the user said it (e.g. "10pm", "9:30am") — NativeIntentHandler
 * runs it through resolveTime() so no 12h→24h conversion is needed from the model.
 */
@Singleton
class RunIntentSkill @Inject constructor(
    private val handler: NativeIntentHandler,
) : Skill {

    companion object {
        internal const val GET_DATE_DIFF_PARAMETER_HELP =
            "target_date (required YYYY-MM-DD), from_date? (earlier YYYY-MM-DD)"

        /**
         * Real intent names for the native declaration (#2879). The full catalogue only arrives through load_skill, so
         * without some names in the prompt the model makes them up (toggle_flashlight, calc, access_internet). One set
         * per everyday action; create_calendar_event, bulk_add_to_list and get_date_diff are named in the declaration already.
         * A note in brackets tells near neighbours apart. calculate_arithmetic is left out on purpose: the smaller model took it,
         * without a sum, for a request for an app. The router takes most sums, and load_skill still lists it.
         * open_app comes first, because that model also took the first name, then the flashlight, for a request for an app.
         */
        internal const val COMMON_INTENT_NAMES =
            "open_app (any app, by app_name), toggle_flashlight_on, toggle_flashlight_off, toggle_wifi (this phone's own connection), " +
                "toggle_hotspot (share this phone's internet), toggle_bluetooth, toggle_dnd_on, " +
                "toggle_dnd_off, set_volume, set_brightness, navigate_to, find_nearby, make_call, send_sms, " +
                "send_email, set_alarm, set_timer, add_reminder, play_media, play_media_album, pause_media, add_to_list, " +
                "get_list_items, create_note"

        private val MODEL_ACTION_CATEGORIES = listOf(
            RunIntentModelCategory("FLASHLIGHT", listOf(
                RunIntentModelAction("toggle_flashlight_on", ""),
                RunIntentModelAction("toggle_flashlight_off", ""),
            )),
            RunIntentModelCategory("COMMUNICATION", listOf(
                RunIntentModelAction("send_email", "contact, subject, body"),
                RunIntentModelAction("send_sms", "contact|phone, message"),
                RunIntentModelAction("make_call", "contact"),
            )),
            RunIntentModelCategory("ALARMS AND TIMERS", listOf(
                RunIntentModelAction("set_alarm", "time, day?, label?"),
                RunIntentModelAction("change_alarm", "time, old_time?, label?"),
                RunIntentModelAction("cancel_alarm", "label?, all? for every alarm"),
                RunIntentModelAction("list_alarms", ""),
                RunIntentModelAction("set_timer", "duration_seconds, label?"),
                RunIntentModelAction("cancel_timer", "all? true only for explicit all timers; count? 2 for explicit both timers"),
                RunIntentModelAction("cancel_timer_named", "name? for a specific timer; omit name for a generic request, never for bulk"),
                RunIntentModelAction("list_timers", ""),
                RunIntentModelAction("get_timer_remaining", "name?"),
            )),
            RunIntentModelCategory("STOPWATCH", listOf(
                RunIntentModelAction("start_stopwatch", ""),
                RunIntentModelAction("pause_stopwatch", ""),
                RunIntentModelAction("resume_stopwatch", ""),
                RunIntentModelAction("lap_stopwatch", ""),
                RunIntentModelAction("reset_stopwatch", ""),
                RunIntentModelAction("get_stopwatch_status", ""),
            )),
            RunIntentModelCategory("CALENDAR", listOf(
                RunIntentModelAction("create_calendar_event", "title, date, time, duration_minutes?, description?, location?"),
                RunIntentModelAction("read_calendar_events", "range? (today|tomorrow|this_week|next_week|upcoming), keyword?"),
            )),
            RunIntentModelCategory("INFO QUERIES", listOf(
                RunIntentModelAction("get_battery", ""),
                RunIntentModelAction("get_time", ""),
                RunIntentModelAction("get_date", ""),
            )),
            RunIntentModelCategory("DO NOT DISTURB", listOf(
                RunIntentModelAction("toggle_dnd_on", ""),
                RunIntentModelAction("toggle_dnd_off", ""),
            )),
            RunIntentModelCategory("VOLUME", listOf(
                RunIntentModelAction("set_volume", "value, is_percent"),
            )),
            RunIntentModelCategory("SYSTEM SETTINGS", listOf(
                RunIntentModelAction("toggle_wifi", "state"),
                RunIntentModelAction("toggle_bluetooth", "state"),
                RunIntentModelAction("toggle_airplane_mode", ""),
                RunIntentModelAction("toggle_hotspot", ""),
                RunIntentModelAction("set_brightness", "value|direction, is_percent?"),
            )),
            RunIntentModelCategory("MEDIA PLAYBACK", listOf(
                RunIntentModelAction("play_media", "query, artist?"),
                RunIntentModelAction("play_media_album", "album, artist?"),
                RunIntentModelAction("play_media_playlist", "playlist"),
                RunIntentModelAction("play_youtube", "query"),
                RunIntentModelAction("play_spotify", "query"),
                RunIntentModelAction("play_plexamp", "query"),
                RunIntentModelAction("play_youtube_music", "query"),
                RunIntentModelAction("play_netflix", "query"),
                RunIntentModelAction("play_plex", "title"),
                RunIntentModelAction("pause_media", ""),
                RunIntentModelAction("stop_media", ""),
                RunIntentModelAction("next_track", ""),
                RunIntentModelAction("previous_track", ""),
            )),
            RunIntentModelCategory("PODCASTS", listOf(
                RunIntentModelAction("play_podcast", "show"),
                RunIntentModelAction("podcast_skip_forward", "seconds?"),
                RunIntentModelAction("podcast_skip_back", "seconds?"),
                RunIntentModelAction("podcast_speed", "rate"),
            )),
            RunIntentModelCategory("NAVIGATION", listOf(
                RunIntentModelAction("navigate_to", "destination"),
                RunIntentModelAction("find_nearby", "query"),
            )),
            RunIntentModelCategory("APPS", listOf(
                RunIntentModelAction("open_app", "app_name"),
            )),
            RunIntentModelCategory("LISTS AND REMINDERS", listOf(
                RunIntentModelAction("create_list", "list_name"),
                RunIntentModelAction("add_to_list", "item, list_name"),
                RunIntentModelAction("bulk_add_to_list", "items[] (JSON strings), list_name? (defaults to shopping list; creates it if needed)"),
                RunIntentModelAction("get_list_items", "list_name? (defaults to shopping list)"),
                RunIntentModelAction("remove_from_list", "item, list_name?"),
                RunIntentModelAction("add_reminder", "item, time, day? (defaults to the next occurrence of the time)"),
            )),
            RunIntentModelCategory("DATE AND MATH", listOf(
                RunIntentModelAction("get_date_diff", GET_DATE_DIFF_PARAMETER_HELP),
                RunIntentModelAction("calculate_arithmetic", "expression"),
                RunIntentModelAction("convert_units", "value, from_unit, to_unit"),
                RunIntentModelAction("convert_cooking_measure", "amount, from_unit, ingredient, to_unit?"),
            )),
            RunIntentModelCategory("IMPORTANT DATES", listOf(
                RunIntentModelAction("save_important_date", "label, date"),
                RunIntentModelAction("list_important_dates", ""),
                RunIntentModelAction("remove_important_date", "label"),
            )),
            RunIntentModelCategory("NOTES", listOf(
                RunIntentModelAction("create_note", "content"),
                RunIntentModelAction("list_notes", ""),
            )),
        )

        internal val MODEL_CALLABLE_INTENTS =
            MODEL_ACTION_CATEGORIES.flatMap { category -> category.actions.map { it.name } }

        // #2424 — the compact instruction text, shared with the unknown-intent hint budget check.
        internal val COMPACT_INSTRUCTIONS: String = buildString {
            appendLine("run_intent: use one exact catalogue intent_name and a JSON object string of parameters.")
            appendLine("After successful load_skill, call run_intent once for the original request before replying.")
            appendLine("For set_alarm, label may be a name given with called/named/labelled or a purpose after 'for'; never use a time, day, or part of day as the label.")
            appendLine("For bulk_add_to_list, include all items in one JSON array and the requested list_name.")
            appendLine("If a list-add pronoun is unclear, ask instead of guessing; never create a list from a pronoun.")
            appendLine("Intents and parameters:")
            MODEL_ACTION_CATEGORIES.forEach { category ->
                appendLine(
                    category.actions.joinToString("; ") { action ->
                        if (action.parameterHelp.isBlank()) {
                            action.name
                        } else {
                            "${action.name}(${action.parameterHelp})"
                        }
                    },
                )
            }
        }

        internal val CHAT_ONLY_INTENTS = setOf("forget_memory", "confirm_forget_memory", "undo_forget")

        /** #3421: it asks the user a question that only the app can hold open, so the model is not told of it. */
        internal const val ROUTER_ONLY_INTENT = "ask_to_cancel"

        internal val MODEL_EXCLUDED_INTENTS = linkedMapOf(
            "get_weather" to "Dedicated top-level tool; use get_weather.",
            "get_system_info" to "Dedicated top-level tool; use get_system_info.",
            "save_memory" to "Dedicated top-level tool; use save_memory.",
            "forget_memory" to "Chat only: the user says 'forget that ...' and confirms in chat.",
            "confirm_forget_memory" to "Chat only: follows the user's yes in chat.",
            "undo_forget" to "Chat only: the user says 'undo the forget' in chat.",
            "ask_to_cancel" to "Router only: the user says 'I don't need the alarm for 6am', and a yes cancels it.",
            "convert_currency" to "Dedicated top-level tool; use convert_currency.",
            "smart_home_on" to "Non-callable stub; integration unavailable.",
            "smart_home_off" to "Non-callable stub; integration unavailable.",
        )

        // #2374 — the model sometimes invents DND names. Map an exact near-miss name to the registered toggle
        // by the on/off state it passes. Exact-name table, no fuzzy matching. Null when the name is not a
        // DND near-miss or the state is missing or unclear, so the request keeps its original name.
        private val DND_NEAR_MISS_INTENTS = setOf("toggle_do_not_disturb", "set_do_not_disturb")
        private val DND_STATE_PARAMS = listOf("state", "enabled", "value")

        internal fun dndToggleFor(intentName: String, arguments: Map<String, String>): String? {
            if (intentName !in DND_NEAR_MISS_INTENTS) return null
            return when (DND_STATE_PARAMS.firstNotNullOfOrNull { arguments[it] }?.trim()?.lowercase()) {
                "on", "true", "enable", "enabled" -> "toggle_dnd_on"
                "off", "false", "disable", "disabled" -> "toggle_dnd_off"
                else -> null
            }
        }
    }

    private val validationRegistry: SlotValidationRegistry by lazy { SlotValidationRegistry() }
    override val name = "run_intent"
    override val description =
        "Native actions, lists/notes; weather/system/memory/currency use dedicated tools."

    override val schema = SkillSchema(
        parameters = mapOf(
            "intent_name" to SkillParameter(
                type = "string",
                description = "The user-callable action to perform.",
                enum = MODEL_CALLABLE_INTENTS,
            ),
        ),
        required = listOf("intent_name"),
    )

    override val examples: List<String> = listOf(
        "Check stopwatch → runIntent(intentName=\"get_stopwatch_status\", parameters=\"{}\")",
        "Set timer → runIntent(intentName=\"set_timer\", parameters='{\"duration_seconds\":\"180\"}')",
        "Bulk list → runIntent(intentName=\"bulk_add_to_list\", parameters='{\"items\":[\"apples\",\"rice\"],\"list_name\":\"groceries\"}')",
        "Calendar event → runIntent(intentName=\"create_calendar_event\", parameters='{\"title\":\"Dinner\",\"date\":\"tomorrow\",\"time\":\"19:00\"}')",
    )
    override val fullInstructions: String = buildString {
        appendLine("run_intent: Execute a supported native Android action or local calculation.")
        appendLine("Parameters: use the exact catalogue intent_name and a JSON object string with the shown field names.")
        appendLine("If instructions are requested first, call load_skill(\"run_intent\"); wait for success.")
        appendLine("After successful load_skill, call run_intent once for the same request before replying; do not stop, reload, summarize, or ask the user to repeat.")
        appendLine("For bulk_add_to_list, call once with all items as a JSON array and the requested list_name.")
        appendLine("If a list-add pronoun is unclear, ask instead of guessing; never create a list from a pronoun.")
        MODEL_ACTION_CATEGORIES.forEach { category ->
            val actions = category.actions.joinToString(", ") { action ->
                "${action.name}(${action.parameterHelp})"
            }
            appendLine("${category.title}: $actions")
        }
        appendLine("Excluded:")
        // Chat-only intents (forget_memory) are never offered to the model, so they are not listed here.
        MODEL_EXCLUDED_INTENTS.filterKeys { it !in CHAT_ONLY_INTENTS && it != ROUTER_ONLY_INTENT }.forEach { (intent, reason) -> appendLine("$intent: $reason") }
        appendLine("Alarm: use set_alarm for clock-time alarms, wake-ups, or reminders at a time; pass time/day as said. A label may be a name given with called/named/labelled or a purpose after 'for' (for example, for work, for my flight, or for meds); never infer one from a time, day, or part of day. Reminders in X minutes/seconds use set_timer.")
        appendLine("Never use a time, day, or part of day as an alarm label.")
        appendLine("Calendar: create_calendar_event for event requests; preserve relative dates, use HH:MM, and set duration_minutes from start/end.")
        appendLine("Never claim alarm/calendar success without a successful tool result; for alarms, issue only the tool call.")
        appendLine("Lists and notes: retrieve saved contents with get_list_items/list_notes; never use search_memory to answer list-content requests.")
        appendLine()
        appendLine("Examples:")
        examples.forEach { appendLine(it) }
    }

    override val compactInstructions: String = COMPACT_INSTRUCTIONS

    // Success: action result — delegates to NativeIntentHandler; LLM narration appropriate
    override suspend fun execute(call: SkillCall): SkillResult {
        val requestedIntent = call.arguments["intent_name"]?.takeIf { it.isNotBlank() }?.let { KernelAIToolSet.resolveRunIntentName(it) }
            ?: return rejected(call, IntentOutcome.PARSE_ERROR, SkillResult.modelHint(name, "Missing required parameter: intent_name."))
        // The state argument only selects the toggle; the registered toggle takes no parameters.
        val dndToggle = dndToggleFor(requestedIntent, call.arguments)
        val intentName = dndToggle ?: requestedIntent
        val extraParams = if (dndToggle != null) emptyMap() else KernelAIToolSet.runIntentArguments(intentName, call.arguments - "intent_name")
        // Validate slot values before dispatching — catches invalid already-populated
        // params from direct model tool calls (KernelAIToolSet.runIntent) that bypass
        // ChatViewModel.validateBeforeDispatch, and recovery/anaphoric paths
        val invalid = validationRegistry.validateParams(intentName, extraParams)
        if (invalid != null) {
            val failure = invalid.errorMessage?.let { SkillResult.Failure("$name/$intentName", it) }
                ?: SkillResult.modelHint("$name/$intentName", "Invalid value for $intentName. Please try again.")
            return rejected(call, IntentOutcome.FAILURE, failure)
        }
        return handler.handle(intentName, extraParams, call.route, call.sourceMessageIds)
    }

    /** Records a run_intent rejected before the handler so the export shows the attempt. Never logs the intent name (#1870). */
    private fun rejected(call: SkillCall, outcome: IntentOutcome, result: SkillResult): SkillResult {
        JandalEvents.record("intent", "run_intent", "route" to call.route, "success" to false, "outcome" to outcome)
        return result
    }
}
