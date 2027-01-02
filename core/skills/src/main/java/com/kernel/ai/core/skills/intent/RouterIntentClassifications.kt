package com.kernel.ai.core.skills.intent

/** How one intent acts: whether running it changes something, and the domain it acts on (ADR 0023). */
data class IntentClassification(val mutates: Boolean, val kind: IntentKind)

/**
 * The (mutates, kind) classification of every router and run_intent name that has no [IntentContract]. Contracts
 * still carry slots and risk; this map carries only the two ADR 0023 flags, so no slot or risk behaviour changes.
 * An intent in neither place fails closed in [IntentContractRegistry] (treated as mutating, no kind).
 */
object RouterIntentClassifications {

    /**
     * Lookups that change nothing. Every other listed name mutates. get_weather and find_nearby are not here: via
     * run_intent they open a browser or Maps, so a framed turn must not reach them (the get_weather skill is allowed
     * separately, in FramedTurnGate).
     */
    private val READ_ONLY: Set<String> = setOf(
        "get_system_info",
        "get_time",
        "get_date",
        "get_battery",
        "get_date_diff",
        "get_list_items",
        "get_stopwatch_status",
        "get_timer_remaining",
        "list_timers",
        "list_alarms",
        "ask_to_cancel",
        "list_notes",
        "list_important_dates",
        "read_calendar_events",
        "calculate_arithmetic",
        "convert_cooking_measure",
        "convert_units",
        "convert_currency",
    )

    private val BY_KIND: Map<IntentKind, Set<String>> = mapOf(
        IntentKind.CLOCK to setOf(
            "set_alarm", "change_alarm", "cancel_alarm", "set_timer", "cancel_timer", "cancel_timer_named", "get_timer_remaining",
            "list_timers", "list_alarms", "ask_to_cancel", "add_reminder", "create_calendar_event", "read_calendar_events", "get_time", "get_date",
            "get_date_diff", "get_stopwatch_status", "start_stopwatch", "lap_stopwatch", "pause_stopwatch",
            "resume_stopwatch", "reset_stopwatch",
        ),
        IntentKind.DEVICE to setOf(
            "open_app", "navigate_to", "toggle_airplane_mode", "toggle_bluetooth", "toggle_dnd_on", "toggle_dnd_off",
            "toggle_flashlight_on", "toggle_flashlight_off", "toggle_hotspot", "toggle_wifi", "set_brightness",
            "set_volume", "play_media", "play_media_album", "play_media_playlist", "play_netflix", "play_plex",
            "play_plexamp", "play_podcast", "play_spotify", "play_youtube", "play_youtube_music", "pause_media",
            "stop_media", "next_track", "previous_track", "podcast_skip_back", "podcast_skip_forward", "podcast_speed",
            "smart_home_on", "smart_home_off",
        ),
        IntentKind.PEOPLE to setOf("make_call", "send_sms", "send_email"),
        IntentKind.CONTENT to setOf(
            "add_to_list", "bulk_add_to_list", "create_list", "get_list_items", "remove_from_list", "create_note",
            "list_notes", "save_important_date", "remove_important_date", "list_important_dates", "save_memory",
            "forget_memory", "confirm_forget_memory", "undo_forget", "start_meal_planner",
        ),
        IntentKind.INFO to setOf(
            "get_weather", "get_system_info", "get_battery", "find_nearby", "calculate_arithmetic",
            "convert_cooking_measure", "convert_units", "convert_currency",
        ),
    )

    /** Every classified name. */
    val map: Map<String, IntentClassification> = buildMap {
        for ((kind, names) in BY_KIND) {
            for (name in names) put(name, IntentClassification(mutates = name !in READ_ONLY, kind = kind))
        }
    }
}
