package com.kernel.ai.core.skills

/**
 * The intents that leave Jandal: they open another app, a browser page, a system panel, or a message or call draft (ADR 0023
 * step 2). A joined request stops after one of them, and the clauses after it are named as not run.
 *
 * [AppLaunchIntentsTest] keeps this set equal to the native intents whose handler starts an activity and that no registered
 * skill shadows (get_weather is answered in app by GetWeatherUnifiedSkill, so it is not here). A new launching skill that is
 * not listed here fails the build.
 */
object AppLaunchIntents {
    val LEAVES_APP: Set<String> = setOf(
        "send_email",
        "send_sms",
        "make_call",
        "toggle_wifi",
        "toggle_bluetooth",
        "toggle_airplane_mode",
        "toggle_hotspot",
        "play_media",
        "play_media_album",
        "play_media_playlist",
        "play_youtube",
        "play_spotify",
        "play_plexamp",
        "play_youtube_music",
        "play_netflix",
        "play_plex",
        "play_podcast",
        "open_app",
        "navigate_to",
        "find_nearby",
    )
}
