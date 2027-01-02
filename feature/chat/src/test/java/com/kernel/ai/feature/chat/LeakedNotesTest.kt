package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3208: only the app's own notes and calls go, and everything else stays as the model wrote it. */
class LeakedNotesTest {

    private val good = "A small patch is a good start."
    private val notes = listOf(
        "[System: saveMemory — User likes bread that is a bit burnt.]", "[System: toggle_flashlight_on — Flashlight turned on.]", "[System: set_alarm failed — No time given.]",
        "**System:** saveMemory — User likes [burnt] bread.", "**[System: save_memory — User paints.]**", "(System: saveMemory — User paints.)", "\"System: saveMemory — User paints.\"", "System: saveMemory — User paints.", "System saveMemory — User paints.", "[System: I need to load the skill first.]", "[System: I'll call set_alarm now.]", "[System — set_alarm(\"7:00\")]",
        "[System: Your previous response was blocked. It contained tool-call syntax.]", "[System: This looks like a normal conversational or reasoning reply.]",
        "[System: Alarms have been set.]", "[System: Your alarm for 7:00 am has been set.]", "[System: Alarm set for 7:00 am.]", "**[System: Timer cancelled.]**", "[System: Milk added to your shopping list.]", "(System: Alarms have been set.)", "System: Alarms have been set.", "**System:** Your timer has been cancelled.",
        "[System:]", "[System: ]",
    )
    private val calls = listOf("""run_intent(run_intent: 'set_alarm', parameters: '{"time": "14:30"}')""", """Run intent(run_intent, {intent_name: "create_calendar_event", parameters: "{}"})""", "saveMemory(content=\"User paints (a lot)\")")

    @Test
    fun `a note goes in every form and the rest of its line stays`() {
        for (note in notes - "[System — set_alarm(\"7:00\")]") for (reply in listOf("$note $good", "$good $note", "$note\n\n$good")) assertEquals(good, withoutLeakedNotes(reply), reply)
        assertEquals("One. Two.", withoutLeakedNotes("One. ${notes[0]} Two."))
        assertEquals("See this (yes). Two.", withoutLeakedNotes("See this (yes System: saveMemory — User paints.). Two."))
        for (call in calls) for (reply in listOf("$call $good", "$good $call", "$good ($call)")) assertEquals(good, withoutLeakedCalls(reply), reply)
    }

    @Test
    fun `a leak is read with its name and what it says`() {
        assertEquals(listOf("savememory" to " User paints.]"), leaksIn(notes[0].replace("likes bread that is a bit burnt", "paints")))
        assertEquals(listOf("savememory", "runintent"), leaksIn("(${calls[2]}) ${calls[1]}").map { it.first }.sortedDescending())
    }

    @Test
    fun `code, configs, links, names and prompts that are no note stay whole`() {
        for (reply in listOf(
            "`[System: saveMemory — x]` is a note.", "```\n[System: set_alarm — x]\nrunIntent(a = 1)\n```", "[System.String]::Join(',', \$a)", "[System::Attribute]", "[system]\nport: 80", "[System: Docs](https://example.org)",
            "(system: the parts of a whole)", "[System: You are a helpful pirate. Answer in rhyme.]", "[System: You have been set a riddle.]", "[System: Alarms added](https://example.org)", "[System: Quest started]", "[System: Your sword has been added.]", "System: Quest started.", "Our system: alarms are set by hand.", "The System: Alarms set by hand.", "System: Linux 6.1", "The solar system — eight planets.", "The System: a history", "Our immune system saves you (often).", "Athletes run intent (and focused).",
            "Call save_memory(content) in your code.", "The Kiwirail system: Auckland — Hamilton.",
        )) {
            assertSame(reply, withoutLeakedNotes(reply), reply)
            assertSame(reply, withoutLeakedCalls(reply), reply)
        }
    }

    @Test
    fun `a streamed text never shows a part of a leak and ends as the finished one`() {
        for (leak in notes.dropLast(13).filterNot { it.startsWith("**S") } + listOf("[System:]", "[System: Alarms have been set.]", "[System: Your alarm for 7:00 am has been set.]", "(System: Alarms have been set.)", "System: Your alarm has been set.") + calls) for (reply in listOf("Sure. $leak $good", "$good $leak")) {
            for (length in 1..reply.length) {
                val shown = withoutStreamedLeaks(reply.take(length))
                assertTrue("yst" !in shown && '[' !in shown && '(' !in shown && "aveM" !in shown, shown)
            }
            assertEquals(withoutLeakedCalls(withoutLeakedNotes(reply)), withoutStreamedLeaks(reply), reply)
        }
    }
}
