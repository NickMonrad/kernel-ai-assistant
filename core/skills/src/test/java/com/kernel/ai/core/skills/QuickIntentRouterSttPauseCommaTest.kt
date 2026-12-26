package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/**
 * #2374 — STT puts a pause comma after the command head ("Turn off, do not disturb."). The regex path must route
 * these like the typed form. The comma is removed only after a start-anchored command head, so list items keep theirs.
 */
class QuickIntentRouterSttPauseCommaTest {

    private val router = QuickIntentRouter()

    @ParameterizedTest(name = "[{index}] \"{0}\" -> {1}")
    @MethodSource("pauseCommaRoutes")
    fun `comma after the command head routes like the typed form`(
        input: String,
        intentName: String,
        expectedParams: Map<String, String>,
    ) {
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, router.route(input))

        assertEquals(intentName, match.intent.intentName)
        expectedParams.forEach { (key, value) ->
            assertEquals(value, match.intent.params[key], "param '$key' for \"$input\"")
        }
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" keeps its commas")
    @MethodSource("listCommas")
    fun `commas inside a list item are not removed`(input: String, item: String) {
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, router.route(input))

        assertEquals("add_to_list", match.intent.intentName)
        assertEquals(item, match.intent.params["item"])
    }

    @Test
    fun `fall-through hands the classifier the original text with its comma`() {
        val input = "Turn off, the DND."

        val result = assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, router.route(input))

        assertEquals(input, result.input)
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" keeps its second comma and falls through")
    @MethodSource("correctionsAndCompounds")
    fun `a second comma or semicolon keeps the pause comma and falls through`(input: String) {
        val result = assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, router.route(input))

        assertEquals(input, result.input)
    }

    @Test
    fun `compound command split by a full stop still routes its timer`() {
        val clauses = assertInstanceOf(QuickIntentRouter.RouteResult.Clauses::class.java, router.route("Turn on, the torch. And set a timer for 5 minutes."))

        assertEquals(listOf("toggle_flashlight_on", "set_timer"), clauses.clauses.map { (it.result as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName })
        assertEquals("300", (clauses.clauses[1].result as QuickIntentRouter.RouteResult.RegexMatch).intent.params["duration_seconds"])
    }

    @Test
    fun `compound command with a second comma still routes its timer`() {
        val clauses = assertInstanceOf(QuickIntentRouter.RouteResult.Clauses::class.java, router.route("Turn on, the torch, and set a timer for 5 minutes."))

        assertEquals(listOf("toggle_flashlight_on", "set_timer"), clauses.clauses.map { (it.result as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName })
        assertEquals("300", (clauses.clauses[1].result as QuickIntentRouter.RouteResult.RegexMatch).intent.params["duration_seconds"])
    }

    companion object {
        @JvmStatic
        fun pauseCommaRoutes() = listOf(
            Arguments.of("Turn off, do not disturb.", "toggle_dnd_off", emptyMap<String, String>()),
            Arguments.of("Turn on, do not disturb.", "toggle_dnd_on", emptyMap<String, String>()),
            Arguments.of("Turn off, do not disturb?", "toggle_dnd_off", emptyMap<String, String>()),
            Arguments.of("Turn on, DND.", "toggle_dnd_on", emptyMap<String, String>()),
            Arguments.of("Set a timer, 10 minutes.", "set_timer", mapOf("duration_seconds" to "600")),
            Arguments.of("Set a timer, for 10 minutes.", "set_timer", mapOf("duration_seconds" to "600")),
            Arguments.of("Turn on, the flashlight.", "toggle_flashlight_on", emptyMap<String, String>()),
            Arguments.of("Turn off, flashlight.", "toggle_flashlight_off", emptyMap<String, String>()),
            Arguments.of("Turn off, the torch.", "toggle_flashlight_off", emptyMap<String, String>()),
            Arguments.of("Turn on, the light.", "toggle_flashlight_on", emptyMap<String, String>()),
            Arguments.of("Turn off, do not disturb, please.", "toggle_dnd_off", emptyMap<String, String>()),
            Arguments.of("Set a timer, 10 minutes, please.", "set_timer", mapOf("duration_seconds" to "600")),
        )

        @JvmStatic
        fun listCommas() = listOf(
            Arguments.of("Add apples, bananas and bread to my shopping list.", "apples, bananas and bread"),
        )

        @JvmStatic
        fun correctionsAndCompounds() = listOf(
            Arguments.of("Turn off, do not disturb, wait no, keep it on."),
            Arguments.of("Turn on, Bluetooth? No, I mean wifi."),
            Arguments.of("Set a timer, 10 minutes, no, 20 minutes."),
            Arguments.of("Turn off, actually, never mind."),
            Arguments.of("Turn off, do not disturb. Wait no keep it on."),
            Arguments.of("Turn on, Bluetooth? No I mean wifi."),
            Arguments.of("Set a timer, 10 minutes. No 20 minutes."),
        )
    }
}
