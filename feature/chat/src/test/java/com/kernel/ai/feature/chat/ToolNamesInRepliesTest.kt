package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** #3141: the names of Jandal's own tools do not show in a reply. */
class ToolNamesInRepliesTest {

    @Test
    fun `a tool name goes where Jandal says it uses it`() {
        mapOf(
            "You should use `run_intent` to set a reminder or calendar event." to "You should ask me to set a reminder or calendar event.",
            "You can use the run_intent tool to set an alarm." to "You can ask me to set an alarm.",
            "I can use `set_alarm` to wake you." to "I can wake you.",
            "I'll call load_skill to check." to "I'll check.",
            "I used search_memory and found nothing." to "I used one of my tools and found nothing.",
        ).forEach { (reply, shown) -> assertEquals(shown, withoutToolNames(reply)) }
    }

    @Test
    fun `an answer about code, and any other reply, is the same object`() {
        listOf(
            "You could set a reminder for Monday.",
            "Name the function `get_weather` and call it from onCreate.",
            "You can use `get_weather` to fetch the temperature, then pass it to set_alarm().",
            "Your class needs a save_memory method. The `set_timer` function takes seconds.",
            "In Python, query_wikipedia(term) returns a page.",
            "You can use `my_run_intent_x` to test it.",
            "```python\nrun_intent()\n```",
            """{"name":"run_intent","arguments":{"intent_name":"set_alarm"}}""",
            "<|tool_call>call:run_intent{intent_name:set_alarm}<tool_call|>",
        ).forEach { assertSame(it, withoutToolNames(it), it) }
    }

    @Test
    fun `a note that was never made goes, and a true or other note stays`() {
        fun shown(reply: String, asked: Boolean = false, toolRan: Boolean = false, before: Boolean = false) =
            replyWithoutUnexecutedChange(reply, userAskedForDataChange = asked, toolRanThisTurn = toolRan, actionRanBeforeModel = before)
        val claim = "Okay, I\u2019ve made a note of the visit."
        assertEquals("Want a reminder?", shown("$claim Want a reminder?"))
        assertEquals(UnexecutedDataChange.SAVE.honestReply, shown(claim))
        assertEquals(UnexecutedDataChange.SAVE.honestReply, shown("$claim Anything else?", asked = true))
        assertEquals(claim, shown(claim, toolRan = true))
        assertEquals(claim, shown(claim, before = true))
        listOf("I can make a note of it.", "You could make a note of it.", "I haven't made a note of it.", "Here's a line: I've made a note of the sea.")
            .forEach { assertEquals(it, shown(it)) }
    }
}
