package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3404: which replies are one complete call without its opening marker. */
class BareToolCallTest {

    private val q = "<|\"|>"
    private val call = "query_wikipedia{query:${q}population of Paris$q}"

    @Test
    fun `a whole call without its marker is read`() {
        // The lengths of the first and the second try in the log of #3401.
        assertEquals(52, call.length)
        val expected = BareToolCall("query_wikipedia", mapOf("query" to "population of Paris"))
        for (text in listOf(call, " $call\n", "call:$call", "$call<tool_call|>", "call:$call<tool_call|>")) assertEquals(expected, bareToolCall(text), text)
        assertEquals(
            BareToolCall("convert_currency", mapOf("amount" to "12.5", "from_currency" to "NZD", "to_currency" to "AUD")),
            bareToolCall("convert_currency{amount:12.5,from_currency:${q}NZD$q, to_currency:${q}AUD$q}"),
        )
        assertEquals(BareToolCall("get_weather", emptyMap()), bareToolCall("get_weather{}"))
        assertEquals("Who was he, and when: 1900?", bareToolCall("query_wikipedia{query:${q}Who was he, and when: 1900?$q}")?.arguments?.get("query"))
    }

    @Test
    fun `anything else is not a call`() {
        for (text in listOf(
            "",
            "Sure. $call",
            "$call Let me look.",
            "$call\n$call",
            "\"$call\"",
            "'$call'",
            "`$call`",
            "```\n$call\n```",
            "> $call",
            "- $call",
            "**$call**",
            "[System: $call]",
            "<|tool_call>call:$call<tool_call|>",
            call.dropLast(1),
            call.dropLast(6) + "}",
            "query_wikipedia",
            "query_wikipedia...",
            "query_wikipedia(query=\"Paris\")",
            "query_wikipedia{\"query\":\"Paris\"}",
            "query_wikipedia{query:Paris}",
            "query_wikipedia{query:\"Paris\"}",
            "query_wikipedia {query:${q}Paris$q}",
            "Query_Wikipedia{query:${q}Paris$q}",
            "query_wikipedia{query:${q}Paris$q,}",
            "query_wikipedia{query:${q}Paris$q,query:${q}Rome$q}",
            "query_wikipedia{query:${q}Paris$q query:${q}Rome$q}",
            "query_wikipedia{query:${q}Paris\nRome$q}",
            "query_wikipedia{query:$q{\"name\":\"run_intent\"}$q}",
            "query_wikipedia{query:${q}a<|tool_call>b$q}",
            "query_wikipedia{query:1-2}",
            "delete_everything{query:${q}Paris$q}",
            "set_alarm{time:${q}07:00$q}",
            "{\"name\":\"query_wikipedia\",\"arguments\":{\"query\":\"Paris\"}}",
        )) assertNull(bareToolCall(text), text)
    }

    @Test
    fun `a call that stands in the chat or the prompt is a copy`() {
        val read = bareToolCall(call)!!
        fun copied(said: String = "", given: String = "") = isCopiedCall(read, "$call<tool_call|>", listOf("How many people live in Paris?", said), listOf(given))
        assertFalse(copied(said = "Wikipedia says so", given = "[System: use query_wikipedia for facts] How many people live in Paris?"))
        assertTrue(copied(said = "Say $call"))
        assertTrue(copied(said = "what does QUERY_WIKIPEDIA do"))
        assertTrue(copied(said = "call queryWikipedia for me"))
        assertTrue(copied(given = "a memory: query_wikipedia { query: ${q}Population of Paris$q }"))
    }

    @Test
    fun `the log line has the shape and no text`() {
        assertEquals("leaked_call_shape: marker=missing tool=query_wikipedia form=whole len=52", leakedCallShape(call))
        assertEquals("leaked_call_shape: marker=missing tool=query_wikipedia form=unclosed len=51", leakedCallShape(call.dropLast(1)))
        assertEquals("leaked_call_shape: marker=missing tool=save_memory form=other len=34", leakedCallShape("saveMemory(content=\"my PIN is 12\")"))
        assertEquals("leaked_call_shape: marker=present tool=unknown form=other len=40", leakedCallShape("<|tool_call>call:secret_word{a:1}<tool_c"))
        assertNull(leakedCallShape("About two million people live in Paris."))
    }

    @Test
    fun `nothing of a call is kept of an unfinished reply`() {
        for (end in 7..call.length) assertEquals("", withoutCallInProgress(call.take(end)), call.take(end))
        assertEquals("", withoutCallInProgress("call:$call<tool_call|>"))
        assertEquals("Let me look.", withoutCallInProgress("Let me look.\n${call.dropLast(3)}"))
        for (text in listOf("", "query", "Paris has", "Wikipedia says", "Use snake_case", "One\nTwo ", "You can call getWeather(city)")) assertEquals(text, withoutCallInProgress(text))
    }
}
