package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** #3141: the names of Jandal's own tools do not show in a reply. */
class ToolNamesInRepliesTest {

    @Test
    fun `a tool name in prose goes`() {
        mapOf(
            "You should use `run_intent` to set a reminder or calendar event." to "You should ask me to set a reminder or calendar event.",
            "You can use the run_intent tool to set an alarm." to "You can ask me to set an alarm.",
            "I can use `set_alarm` to wake you." to "I can wake you.",
            "I'll call load_skill to check." to "I'll check.",
            "I checked with search_memory and found nothing." to "I checked with one of my tools and found nothing.",
            "The `runIntent` function failed." to "One of my tools failed.",
        ).forEach { (reply, shown) -> assertEquals(shown, withoutToolNames(reply)) }
    }

    @Test
    fun `other replies are the same object`() {
        listOf(
            "You could set a reminder for Monday.",
            "Set an alarm, then run it.",
            "Use `my_run_intent_x` in your code.",
            "```python\nrun_intent()\n```",
            """{"name":"run_intent","arguments":{"intent_name":"set_alarm"}}""",
            "<|tool_call>call:run_intent{intent_name:set_alarm}<tool_call|>",
        ).forEach { assertSame(it, withoutToolNames(it), it) }
    }
}
