package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3208: the app's own notes in a reply, and messages that ask for nothing. */
class LeakedNotesTest {

    @Test
    fun `a note goes in every form and the rest stays`() {
        val notes = listOf(
            "[System: saveMemory — User likes bread that is a bit burnt.]",
            "[system: toggle_flashlight_on failed — No torch.]",
            "[ System : Do NOT start with a greeting. Answer directly. ]",
            "[System note: the user said [hello] twice.]",
            "[SYSTEM - add_to_list — Added milk.]",
            "**[System: get_date — Friday]**",
            "`[System: get_date — Friday]`",
            "[System: add_to_list — Added:\n- milk\n- eggs]",
        )
        for (note in notes) {
            assertEquals("", withoutSystemNotes(note), note)
            assertEquals("Sounds good.", withoutSystemNotes("$note\n\nSounds good."), note)
            assertEquals("Sounds good.", withoutSystemNotes("Sounds good. $note"), note)
            assertEquals("Nice. Which one?", withoutSystemNotes("Nice. $note Which one?"), note)
        }
        assertEquals("Hi.\n\nBye.", withoutSystemNotes("Hi.\n\n[System: a — b]\n\n[System: c — d]\n\nBye."))
        assertEquals("Sounds good.", withoutSystemNotes("Sounds good.\nSystem: saveMemory — User likes bread."))
        assertEquals("Sounds good.", withoutSystemNotes("System: toggle_flashlight_on — Flashlight turned on.\nSounds good."))
        assertEquals("Sounds good.", withoutSystemNotes("[System: saveMemory — never closed\nSounds good."))
    }

    @Test
    fun `other text about a system stays as it is`() {
        for (text in listOf(
            "The solar system has eight planets.", "Operating system: macOS - the newest one.", "System: 16 GB of memory - enough.",
            "Use [System.Environment]::OSVersion in PowerShell.", "[System::Runtime] is an attribute.", "See [the manual](https://example.com) and item [2].",
        )) assertSame(text, withoutSystemNotes(text))
    }

    @Test
    fun `a streamed text never shows a part of a note and never loses what it showed`() {
        for (reply in listOf(
            "Sounds good. [System: saveMemory — User likes bread.] Which one?", "**[System: a_b — c]**\n\nSounds good.", "Sure.\nSystem: saveMemory — User likes bread.",
            "See [the manual](https://example.com) and [Sydney] now.",
        )) {
            var shown = ""
            for (end in 1..reply.length) {
                val now = withoutSystemNotes(reply.take(end), isStreaming = true)
                assertTrue(now.startsWith(shown.trimEnd(' ', '\n', '*', '`')), "$shown -> $now")
                assertFalse(Regex("\\[sys|system", RegexOption.IGNORE_CASE).containsMatchIn(now), now)
                shown = now
            }
            assertEquals(withoutSystemNotes(reply), shown.trimEnd())
        }
    }

    @Test
    fun `the calls of the long chat are calls, prose about one is not`() {
        assertTrue(looksLikeUnambiguousToolCall("""Run intent(run_intent, {intent_name: "create_calendar_event", parameters: "{}")"})"""))
        assertTrue(looksLikeUnambiguousToolCall("""You could start soon. run_intent(run_intent: 'set_alarm', parameters: '{"time": "14:30"}')"""))
        assertFalse(looksLikeUnambiguousToolCall("The app has a function `run_intent(intent_name)` for that."))
        assertFalse(looksLikeUnambiguousToolCall("Athletes run intent (and focused) at the start."))
    }

    @Test
    fun `plain talk asks for no action`() {
        for (message in listOf(
            "Maybe a light green", "My last try took a whole weekend", "I'll try a small patch first", "I made soup for lunch", "It needed more salt", "It is steep at the start",
            "I should air the room as well", "I might start on Saturday", "I want to walk a bit further tomorrow", "I'm going to have a cup of tea", "I might try some poems next", "I've been sleeping better this week",
            "I'm not very good at painting", "I think the walks help", "That makes sense", "The last one was a bit disappointing", "Mostly old mystery novels", "I got a lot done",
            "Would green look odd with a wooden floor?", "What goes well with pumpkin soup?", "Any idea why walking helps with sleep?", "Thanks for the chat", "I'm a bit tired now. It was a good day though",
        )) assertTrue(asksForNoAction(message), message)
    }

    /** A miss here would hide that nothing was done, so indirect and unclear requests count as requests. */
    @Test
    fun `a request is never taken for plain talk`() {
        for (message in listOf(
            "Turn on the torch", "Can you turn on the torch?", "Set an alarm for 7", "Add milk to my list", "Remember that I like tea", "Remind me to call Kiri", "Play some jazz", "Maybe play some jazz",
            "Maybe some music", "The lounge lights off", "The torch on", "That one off", "I'd like some music", "I want to listen to jazz", "I want to go home", "I want jazz", "I want to dim the lights", "I need to wake up at 7", "The calculator would be handy, please",
            "I got a lot done and set an alarm for 6", "It was a good day. Now text Kiri", "I made soup. Put salt on the list", "I should set a timer", "It should be brighter", "Louder", "Yes", "Do it", "Not the lounge one",
            "What's on my calendar?", "Where's my phone?", "How about some music?", "Could we have some light?", "I think you can cancel it", "It's too loud, turn it down", "Forget it", "Block out Friday morning", "Message Kiri that I'm late",
            "It's too dark in here", "It's getting cold", "It's so loud", "We're out of milk", "I've run out of coffee",
        )) assertFalse(asksForNoAction(message), message)
    }

    /** These keep their tool turn when the classifier has a weak guess, because the answer can need a lookup. */
    @Test
    fun `a question is no plain statement`() {
        for (message in listOf(
            "Is it going to rain tomorrow?", "Is it going to rain tomorrow", "What's the temperature outside", "Who won the match last night", "I'm off to Nelson. Is it warm there", "I'm off to Nelson. Is it warm there?",
            "How many grams are in a cup", "When does the sun set?", "Turn on the torch", "It's too dark in here",
        )) assertFalse(isPlainStatement(message, null, null), message)
        for (message in listOf("Maybe a light green", "My last try took a whole weekend", "I should air the room as well")) assertTrue(isPlainStatement(message, null, null), message)
    }

    @Test
    fun `an answer to a question about a request is part of the request`() {
        assertFalse(asksForNoAction("Maybe the long one", "Add milk to a list", "Which one do you mean?"))
        assertTrue(asksForNoAction("Maybe a light green", "I'm thinking about painting the hallway", "Which colour do you like?"))
        assertTrue(asksForNoAction("It was a long day", "Turn on the torch", "The torch is on."))
    }
}
