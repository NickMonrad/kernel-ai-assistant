package com.kernel.ai.core.skills

import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

/**
 * Which replies may hold text that is neither Jandal's own nor the user's: a web page, an email, a calendar, a stored
 * memory (#2452). [SkillOutcomeEvents.execute] is the one place every tool runs, so it notes the run here. The chat asks
 * for [runs] at each reply it stores, and marks the row when the number went up. A row with the mark is never taken as Jandal's words.
 */
object OutsideContent {
    private const val KEY = "outsideContent"
    private const val RUN_INTENT = "run_intent"
    private val runs = AtomicLong()

    /** Tools whose result is only Jandal's own words, the phone's state or what the user asked for. Any other tool is outside content. */
    private val LOCAL_TOOLS = setOf(
        "load_skill", "save_memory", "forget_memory", "confirm_forget_memory", "undo_forget",
        "get_system_info", "get_time", "get_date", "get_battery", "get_date_diff",
        "toggle_flashlight_on", "toggle_flashlight_off", "toggle_dnd_on", "toggle_dnd_off", "toggle_wifi", "toggle_bluetooth",
        "toggle_airplane_mode", "toggle_hotspot", "set_volume", "set_brightness",
        "set_alarm", "change_alarm", "cancel_alarm", "set_timer", "cancel_timer", "cancel_timer_named", "list_timers", "list_alarms", "ask_to_cancel", "get_timer_remaining",
        "start_stopwatch", "pause_stopwatch", "resume_stopwatch", "lap_stopwatch", "reset_stopwatch", "get_stopwatch_status",
        "add_to_list", "bulk_add_to_list", "create_list", "remove_from_list", "add_reminder", "create_note",
        "save_important_date", "remove_important_date", "create_calendar_event",
        "calculate_arithmetic", "convert_units", "convert_cooking_measure",
        "open_app", "navigate_to", "play_media", "play_media_album", "play_media_playlist", "play_youtube", "play_spotify",
        "play_plexamp", "play_youtube_music", "play_netflix", "play_plex", "play_podcast", "pause_media", "stop_media",
        "next_track", "previous_track", "podcast_skip_forward", "podcast_skip_back", "podcast_speed",
    )

    fun note(call: SkillCall) {
        val tool = if (call.skillName == RUN_INTENT) {
            call.arguments["intent_name"]?.let { KernelAIToolSet.resolveRunIntentName(it) }
        } else {
            call.skillName
        }
        if (tool !in LOCAL_TOOLS) runs.incrementAndGet()
    }

    /** The number of outside tool runs so far. Counts runs of every chat, so a reply can be marked without need, never the reverse. */
    fun runs(): Long = runs.get()

    /** [toolCallJson] with the mark. Without a tool call the row gets only the mark, which the chat does not show. */
    fun marked(toolCallJson: String?): String =
        (toolCallJson?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()).put(KEY, true).toString()

    fun isMarked(toolCallJson: String?): Boolean = when {
        toolCallJson.isNullOrBlank() -> false
        else -> runCatching { JSONObject(toolCallJson).optBoolean(KEY) }.getOrDefault(true)
    }
}
