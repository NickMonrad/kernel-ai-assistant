package com.kernel.ai.core.skills

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3404: the arguments of a lookup written as text are those of the tool call, and nothing but a lookup gets any. */
class KernelAIToolSetLookupFromTextTest {

    private val calls = mutableListOf<SkillCall>()
    private val skill = object : Skill {
        override val name = "any"
        override val description = name
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult {
            calls += call
            return SkillResult.Success("ok")
        }
    }
    private val registry = mockk<SkillRegistry>().also { every { it.get(any()) } returns skill }
    private val tools = KernelAIToolSet { registry }

    @BeforeEach
    fun setUp() {
        mockkStatic(android.util.Log::class)
        every { android.util.Log.d(any<String>(), any<String>()) } returns 0
        every { android.util.Log.i(any<String>(), any<String>()) } returns 0
    }

    @AfterEach
    fun tearDown() = unmockkStatic(android.util.Log::class)

    private fun fromText(name: String, vararg given: Pair<String, String>) = tools.lookupArgumentsFromText(name, mapOf(*given))

    private fun sameAsToolCall(message: String, name: String, given: Map<String, String>, toolCall: () -> Unit) {
        tools.resetTurnState(userMessage = message)
        val text = tools.lookupArgumentsFromText(name, given)
        toolCall()
        assertEquals(calls.last().arguments, text, "$message $given")
    }

    @Test
    fun `the arguments are those of the tool call`() {
        sameAsToolCall("How many people live in Paris?", "query_wikipedia", mapOf("query" to "Paris")) { tools.queryWikipedia("Paris") }
        sameAsToolCall("10 NZD in AUD", "convert_currency", mapOf("amount" to "10", "from_currency" to "NZD", "to_currency" to "AUD")) {
            tools.convertCurrency("10", "NZD", "AUD")
        }
        for (message in listOf("coat in Nelson", "coat in Nelson tomorrow", "warmer in Nelson tomorrow than today")) {
            for (days in listOf("", "0", "1", "3")) {
                sameAsToolCall(message, "get_weather", mapOf("location" to "Nelson", "forecast_days" to days)) { tools.getWeather("Nelson", days) }
            }
        }
        sameAsToolCall("do I need a coat", "get_weather", emptyMap()) { tools.getWeather("", "") }
    }

    @Test
    fun `nothing but a lookup with its own arguments gets any`() {
        tools.resetTurnState(userMessage = "hi")
        for (name in RawToolCallNames.all - setOf("query_wikipedia", "convert_currency", "get_weather")) assertNull(fromText(name), name)
        assertNull(fromText("run_intent", "intent_name" to "set_alarm"))
        assertNull(fromText("query_wikipedia"))
        assertNull(fromText("query_wikipedia", "query" to " "))
        assertNull(fromText("query_wikipedia", "query" to "Paris", "question" to "x"))
        assertNull(fromText("convert_currency", "amount" to "10"))
        assertNull(fromText("get_weather", "location" to "Nelson", "day" to "tomorrow"))
    }

    @Test
    fun `none after a tool was called, or in the safe model test`() {
        tools.resetTurnState(userMessage = "hi")
        tools.beginSafeModelTestSandbox().use { assertNull(fromText("query_wikipedia", "query" to "Paris")) }
        tools.queryWikipedia("Rome")
        assertNull(fromText("query_wikipedia", "query" to "Paris"))
    }
}
