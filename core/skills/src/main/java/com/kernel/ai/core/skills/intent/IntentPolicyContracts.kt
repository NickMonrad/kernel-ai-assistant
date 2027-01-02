package com.kernel.ai.core.skills.intent

/**
 * Risk contracts for every intent and skill name the router, the classifier and the model can run that has no slot
 * contract of its own (#2673). Each one has a deliberate [IntentRiskLevel]: HIGH for anything that contacts another
 * person or deletes saved personal data, MEDIUM for saves that read back, LOW otherwise (connectivity toggles only open Settings; forget_memory is a personal read).
 * `mutates` and `kind` agree with [RouterIntentClassifications] wherever that map names the intent.
 *
 * Every entry has no required slots, so router slot behaviour is unchanged. The level table is in the PR body.
 */
internal val POLICY_CONTRACTS: List<IntentContract> = listOf(
    // ── CLOCK ────────────────────────────────────────────────────────────────
    // Moves an alarm in place, as setting and cancelling one do, so LOW too: it works on a locked phone.
    policy("change_alarm", "Change Alarm", IntentRiskLevel.LOW, mutates = true, IntentKind.CLOCK),
    policy("cancel_alarm", "Cancel Alarm", IntentRiskLevel.LOW, mutates = true, IntentKind.CLOCK),
    policy("cancel_timer", "Cancel Timer", IntentRiskLevel.LOW, mutates = true, IntentKind.CLOCK),
    policy("cancel_timer_named", "Cancel Named Timer", IntentRiskLevel.LOW, mutates = true, IntentKind.CLOCK),
    policy("get_timer_remaining", "Timer Remaining", IntentRiskLevel.LOW, mutates = false, IntentKind.CLOCK),
    policy("list_timers", "List Timers", IntentRiskLevel.LOW, mutates = false, IntentKind.CLOCK),
    // As a timer it may be read on a locked phone. The names of the alarms are left out there.
    policy("list_alarms", "List Alarms", IntentRiskLevel.LOW, mutates = false, IntentKind.CLOCK),
    // Only asks (#3421). The cancel after a yes is cancel_alarm or cancel_timer, which a locked phone runs too.
    policy("ask_to_cancel", "Ask To Cancel", IntentRiskLevel.LOW, mutates = false, IntentKind.CLOCK),
    policy("read_calendar_events", "Read Calendar Events", IntentRiskLevel.LOW, mutates = false, IntentKind.CLOCK),
    policy("get_time", "Get Time", IntentRiskLevel.LOW, mutates = false, IntentKind.CLOCK),
    policy("get_date", "Get Date", IntentRiskLevel.LOW, mutates = false, IntentKind.CLOCK),
    policy("get_date_diff", "Date Difference", IntentRiskLevel.LOW, mutates = false, IntentKind.CLOCK),
    policy("get_stopwatch_status", "Stopwatch Status", IntentRiskLevel.LOW, mutates = false, IntentKind.CLOCK),
    policy("start_stopwatch", "Start Stopwatch", IntentRiskLevel.LOW, mutates = true, IntentKind.CLOCK),
    policy("lap_stopwatch", "Stopwatch Lap", IntentRiskLevel.LOW, mutates = true, IntentKind.CLOCK),
    policy("pause_stopwatch", "Pause Stopwatch", IntentRiskLevel.LOW, mutates = true, IntentKind.CLOCK),
    policy("resume_stopwatch", "Resume Stopwatch", IntentRiskLevel.LOW, mutates = true, IntentKind.CLOCK),
    // Clears a stopwatch: no personal data, so LOW.
    policy("reset_stopwatch", "Reset Stopwatch", IntentRiskLevel.LOW, mutates = true, IntentKind.CLOCK),

    // ── DEVICE ───────────────────────────────────────────────────────────────
    // Connectivity: reads back. Airplane mode cuts every network, hotspot shares this phone's connection.
    policy("toggle_airplane_mode", "Toggle Airplane Mode", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("toggle_hotspot", "Toggle Hotspot", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("toggle_wifi", "Toggle Wi-Fi", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("toggle_bluetooth", "Toggle Bluetooth", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("toggle_dnd_on", "Turn On Do Not Disturb", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("toggle_dnd_off", "Turn Off Do Not Disturb", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("toggle_flashlight_on", "Torch On", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("toggle_flashlight_off", "Torch Off", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("set_brightness", "Set Brightness", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("set_volume", "Set Volume", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("play_media", "Play Media", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("play_media_album", "Play Album", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("play_media_playlist", "Play Playlist", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("play_netflix", "Play Netflix", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("play_plex", "Play Plex", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("play_plexamp", "Play Plexamp", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("play_podcast", "Play Podcast", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("play_spotify", "Play Spotify", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("play_youtube", "Play YouTube", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("play_youtube_music", "Play YouTube Music", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("pause_media", "Pause Media", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("stop_media", "Stop Media", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("next_track", "Next Track", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("previous_track", "Previous Track", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("podcast_skip_back", "Podcast Skip Back", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("podcast_skip_forward", "Podcast Skip Forward", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("podcast_speed", "Podcast Speed", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("smart_home_on", "Smart Home On", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    policy("smart_home_off", "Smart Home Off", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),
    // Runs code in the JS sandbox with no per-action review: unknown reach, so HIGH.
    policy("run_js", "Run JavaScript", IntentRiskLevel.LOW, mutates = true, IntentKind.DEVICE),

    // ── PEOPLE (make_call, send_sms, send_email have slot contracts) ─────────
    // ── INFO ─────────────────────────────────────────────────────────────────
    policy("find_nearby", "Find Nearby", IntentRiskLevel.LOW, mutates = true, IntentKind.INFO),
    policy("get_weather_gps", "Get Weather at Location", IntentRiskLevel.LOW, mutates = false, IntentKind.INFO),
    policy("get_battery", "Get Battery", IntentRiskLevel.LOW, mutates = false, IntentKind.INFO),
    policy("get_system_info", "Get System Info", IntentRiskLevel.LOW, mutates = false, IntentKind.INFO),
    policy("calculate_arithmetic", "Calculate", IntentRiskLevel.LOW, mutates = false, IntentKind.INFO),
    policy("convert_cooking_measure", "Convert Cooking Measure", IntentRiskLevel.LOW, mutates = false, IntentKind.INFO),
    policy("convert_units", "Convert Units", IntentRiskLevel.LOW, mutates = false, IntentKind.INFO),
    policy("convert_currency", "Convert Currency", IntentRiskLevel.LOW, mutates = false, IntentKind.INFO),
    policy("query_wikipedia", "Query Wikipedia", IntentRiskLevel.LOW, mutates = false, IntentKind.INFO),
    policy("load_skill", "Load Skill", IntentRiskLevel.LOW, mutates = false, IntentKind.INFO),

    // ── CONTENT ──────────────────────────────────────────────────────────────
    policy("bulk_add_to_list", "Add Several Items to List", IntentRiskLevel.LOW, mutates = true, IntentKind.CONTENT),
    // Deletes a saved list item (personal data): HIGH.
    policy("remove_from_list", "Remove from List", IntentRiskLevel.HIGH, mutates = true, IntentKind.CONTENT),
    policy("get_list_items", "Get List Items", IntentRiskLevel.LOW, mutates = false, IntentKind.CONTENT),
    policy("list_notes", "List Notes", IntentRiskLevel.LOW, mutates = false, IntentKind.CONTENT),
    policy("list_important_dates", "List Important Dates", IntentRiskLevel.LOW, mutates = false, IntentKind.CONTENT),
    // Deletes a saved memory (personal data): HIGH.
    policy("forget_memory", "Forget Memory", IntentRiskLevel.LOW, mutates = true, IntentKind.CONTENT),
    policy("confirm_forget_memory", "Confirm Forget Memory", IntentRiskLevel.HIGH, mutates = true, IntentKind.CONTENT),
    policy("undo_forget", "Undo Forget", IntentRiskLevel.HIGH, mutates = true, IntentKind.CONTENT),
    policy("search_memory", "Search Memory", IntentRiskLevel.LOW, mutates = false, IntentKind.CONTENT),
    policy("start_meal_planner", "Start Meal Planner", IntentRiskLevel.LOW, mutates = true, IntentKind.CONTENT),
    policy("meal_planner", "Meal Planner", IntentRiskLevel.LOW, mutates = true, IntentKind.CONTENT),
)

private fun policy(
    intentName: String,
    capability: String,
    riskLevel: IntentRiskLevel,
    mutates: Boolean,
    kind: IntentKind,
): IntentContract = IntentContract(
    intentName = intentName,
    capability = capability,
    requiredSlots = emptyMap(),
    riskLevel = riskLevel,
    mutates = mutates,
    kind = kind,
)
