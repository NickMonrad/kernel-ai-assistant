package com.kernel.ai.core.skills

import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.skills.intent.RouterIntentClassifications
import com.kernel.ai.core.skills.natives.ForgetMemoryReplies
import com.kernel.ai.core.skills.natives.ListConfirmationText
import com.kernel.ai.core.skills.natives.NativeIntentHandler
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2920: only a run that really removed something counts. */
class RemovalRunsTest {

    private suspend fun countedBy(name: String, arguments: Map<String, String>, result: SkillResult): Long {
        val skill = mockk<Skill>(relaxed = true) {
            every { this@mockk.name } returns name
            coEvery { execute(any()) } returns result
        }
        val before = RemovalRuns.count()
        SkillOutcomeEvents.execute(skill, arguments, IntentRoute.OTHER)
        return RemovalRuns.count() - before
    }

    @Test
    fun `a removal that worked counts, by the router or the model`() = runTest {
        assertEquals(1, countedBy("run_intent", mapOf("intent_name" to "cancel_alarm"), SkillResult.Success("Cancelled your 7:00 AM alarm.")))
        assertEquals(1, countedBy("run_intent", mapOf("intent_name" to "remove_from_list", "item" to "milk"), SkillResult.DirectReply("Removed milk from your list.")))
    }

    @Test
    fun `a failed removal and every other tool do not count`() = runTest {
        assertEquals(0, countedBy("run_intent", mapOf("intent_name" to "cancel_alarm"), SkillResult.Failure("run_intent", "No alarm set.")))
        assertEquals(0, countedBy("run_intent", mapOf("intent_name" to "set_alarm"), SkillResult.Success("Alarm set.")))
        assertEquals(0, countedBy("search_memory", emptyMap(), SkillResult.Success("Found: a note")))
    }

    @Test
    fun `a stopped stopwatch and a forgotten memory count`() = runTest {
        assertEquals(1, countedBy("run_intent", mapOf("intent_name" to "pause_stopwatch"), SkillResult.Success("Paused the stopwatch at 0:42.")))
        for (reply in listOf("Forgotten: \"I like tea\".", "I deleted 2 memories.", "Okay, I deleted 1 chat summary.", "Okay, I removed \"I like tea\" from your profile.")) {
            assertEquals(1, countedBy("run_intent", mapOf("intent_name" to "confirm_forget_memory"), SkillResult.DirectReply(reply)), reply)
        }
    }

    @Test
    fun `a question or a miss of a removing tool does not count`() = runTest {
        val replies = mapOf(
            "cancel_timer" to "No timers running.",
            "cancel_alarm" to "Which alarm should I cancel? Matching alarms: 7 am today; 7 pm today.",
            "reset_stopwatch" to "Stopwatch is already cleared.",
            "remove_from_list" to ListConfirmationText.notFound("milk", "shopping list"),
            "confirm_forget_memory" to ForgetMemoryReplies.ALREADY_GONE,
        )
        for ((intent, reply) in replies) assertEquals(0, countedBy("run_intent", mapOf("intent_name" to intent), SkillResult.DirectReply(reply)), intent)
        assertEquals(1, countedBy("run_intent", mapOf("intent_name" to "remove_from_list"), SkillResult.DirectReply(ListConfirmationText.removed("milk", "shopping list"))))
    }

    /** The name of every skill class in the source, "run_intent" aside: its intents are sorted one by one. */
    private fun skillNames(): Set<String> = java.io.File("src/main/java").walk().filter { it.extension == "kt" }
        .flatMap { file -> Regex("""override val name\b[^=\n]*=\s*"([a-z_0-9]+)"""").findAll(file.readText()).map { it.groupValues[1] } }
        .toSet().also { assertTrue(it.size > 10, "the scan found only $it") } - "run_intent"

    /** A new tool must be added to one of the two: does "I've removed / cancelled / stopped it" about a kept thing become true by it? */
    @Test
    fun `every tool is sorted into removing or not removing`() {
        val notRemoving = setOf(
            "forget_memory", "undo_forget", "toggle_flashlight_on", "toggle_flashlight_off", "send_email", "send_sms", "make_call", "set_alarm", "change_alarm", "set_timer",
            "list_timers", "list_alarms", "ask_to_cancel", "get_timer_remaining", "start_stopwatch", "resume_stopwatch", "lap_stopwatch", "get_stopwatch_status",
            "create_calendar_event", "get_battery", "get_time", "get_date", "toggle_dnd_on", "toggle_dnd_off", "set_volume", "set_brightness",
            "toggle_wifi", "toggle_bluetooth", "toggle_airplane_mode", "toggle_hotspot", "play_media", "play_media_album",
            "play_media_playlist", "play_youtube", "play_spotify", "play_plexamp", "play_youtube_music", "play_netflix", "play_plex",
            "play_podcast", "pause_media", "stop_media", "next_track", "previous_track", "podcast_skip_forward", "podcast_skip_back",
            "podcast_speed", "open_app", "navigate_to", "find_nearby", "add_to_list", "bulk_add_to_list", "create_list", "get_list_items",
            "add_reminder", "smart_home_on", "smart_home_off", "get_date_diff", "calculate_arithmetic", "convert_units",
            "convert_cooking_measure", "save_important_date", "list_important_dates", "create_note", "list_notes", "start_meal_planner",
        )
        // Skill classes that remove nothing.
        val skills = setOf(
            "load_skill", "meal_planner", "run_js", "query_wikipedia", "convert_currency", "get_system_info", "read_calendar_events",
            "search_memory", "get_weather_gps", "save_memory", "get_weather",
        )
        val all = NativeIntentHandler.KNOWN_INTENTS + RouterIntentClassifications.map.keys + skillNames()
        assertEquals(emptySet<String>(), RemovalRuns.REMOVING_INTENTS intersect notRemoving)
        assertEquals(emptySet<String>(), all - RemovalRuns.REMOVING_INTENTS - notRemoving - skills, "not sorted yet")
        assertEquals(emptySet<String>(), RemovalRuns.REMOVING_INTENTS - all, "no such tool")
    }
}
