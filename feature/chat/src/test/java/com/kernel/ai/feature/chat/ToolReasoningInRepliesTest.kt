package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** #3143: the model's reasoning about the user and Jandal's tools does not show in a reply. */
class ToolReasoningInRepliesTest {

    @Test
    fun `a paragraph about the user's request that names a tool goes, wherever it stands`() {
        val answer = "Tuis eat nectar."
        for (reasoning in listOf(
            "The user is asking me to save the previous exchange. I need to use the `save_memory` tool for this request.",
            "I should call search_memory because the user wants to know about birds.",
            "1.  **Intent:** The user just asked about birds.\n2.  **Tool:** Use queryWikipedia.",
            "The user\u2019s request needs `get_weather`.",
        )) {
            assertEquals(answer, withoutToolReasoning("$reasoning\n\n$answer"), reasoning)
            assertEquals("$answer\n\nAnything else?", withoutToolReasoning("$answer\n \n$reasoning\n\nAnything else?"), reasoning)
            assertEquals("", withoutToolReasoning(reasoning), reasoning)
        }
    }

    @Test
    fun `an ordinary answer stays as it is`() {
        for (reply in listOf(
            "The user is asked for a password first.\n\nThen the app opens.",
            "In the story the user wants to save the village. The save_the_whales club helps.",
            "Jandal has a tool called `save_memory`.",
            "The user manual names `save_memory`.",
            "When the user asks for a forecast, your code can call get_weather.",
            "The user wants a sample:\n\n```\nget_weather(city)\n```",
            "The user wants rain. <|tool_call>call:get_weather{}<tool_call|>",
        )) assertSame(reply, withoutToolReasoning(reply), reply)
    }
}
