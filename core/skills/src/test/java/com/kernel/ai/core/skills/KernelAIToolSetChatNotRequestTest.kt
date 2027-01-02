package com.kernel.ai.core.skills

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #2938: the model chose the weather card for "the hills were green after the rain". Its call is checked against the user's words. */
class KernelAIToolSetChatNotRequestTest {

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

    private val remark = "The hills were green after the rain"
    private val chat = "I play netball on Tuesdays"

    @Test
    fun `a remark about the weather looks nothing up, and the model's own answer is kept`() {
        tools.resetTurnState(userMessage = remark)
        assertTrue(tools.getWeather("", "0").getValue("result").startsWith("No weather was looked up"))
        assertEquals(emptyList<SkillCall>(), calls)
        // No tool result of this turn may replace the model's words.
        assertFalse(tools.wasToolCalled())
        assertNull(tools.lookupArgumentsFromText("get_weather", emptyMap()))
        assertTrue(tools.isTextCallNotAskedFor("""{"name":"get_weather","arguments":{"location":"Nelson"}}"""))
    }

    @Test
    fun `questions and requests about the weather are looked up, past weather too`() {
        for (message in listOf("how was the weather in Napier yesterday", "was it windy yesterday", "what's the weather", "do I need a coat", "and in Nelson?", "it rained yesterday weather for Sunday")) {
            calls.clear()
            tools.resetTurnState(userMessage = message)
            assertNotNull(tools.lookupArgumentsFromText("get_weather", emptyMap()), message)
            assertFalse(tools.isTextCallNotAskedFor("""{"name":"get_weather","arguments":{}}"""), message)
            tools.getWeather("Napier", "0")
            assertEquals(1, calls.size, message)
        }
    }

    @Test
    fun `what somebody plays starts no playback, and every other call still runs`() {
        tools.resetTurnState(userMessage = chat)
        for (intent in listOf("play_media", "play_spotify", "play_youtube")) {
            assertTrue(tools.runIntent(intent, """{"query":"netball"}""").getValue("result").startsWith("Nothing was played"), intent)
            assertTrue(tools.isTextCallNotAskedFor("""{"name":"run_intent","arguments":{"intent_name":"$intent","query":"netball"}}"""), intent)
        }
        assertEquals(emptyList<SkillCall>(), calls)
        assertFalse(tools.wasToolCalled())

        assertFalse(tools.isTextCallNotAskedFor("""{"name":"run_intent","arguments":{"intent_name":"toggle_flashlight_on"}}"""))
        assertFalse(tools.isTextCallNotAskedFor("no call"))
        tools.runIntent("toggle_flashlight_on", "{}")
        assertEquals(1, calls.size)
    }

    @Test
    fun `a request to play runs`() {
        for (message in listOf("put on some Queen", "I play guitar, put on some Hendrix", "I want to play guitar", "yes please")) {
            calls.clear()
            tools.resetTurnState(userMessage = message)
            tools.runIntent("play_media", """{"query":"Queen"}""")
            assertEquals(1, calls.size, message)
        }
    }
}
