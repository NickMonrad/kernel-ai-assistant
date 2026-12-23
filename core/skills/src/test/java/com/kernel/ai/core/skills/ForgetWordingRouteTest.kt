package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration

/** #3040, #2958: every way to ask Jandal to forget something reaches forget_memory, and its neighbours keep their route. */
class ForgetWordingRouteTest {

    private val router = QuickIntentRouter()

    @ParameterizedTest(name = "{0}")
    @MethodSource("table")
    fun `the wording routes as the table says`(row: Row) {
        val result = router.route(row.phrase)
        val actual = when (result) {
            is RouteResult.RegexMatch -> result.intent.intentName
            is RouteResult.NeedsSlot -> result.intent.intentName
            is RouteResult.FallThrough -> if (result.frame == FallThroughFrame.UnsafeClauses) "framed" else "model"
            else -> result.toString()
        }
        assertEquals(row.route, actual, result.toString())
        if (row.route == "forget_memory") assertEquals(row.query, (result as RouteResult.RegexMatch).intent.params["query"])
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Forget I'm allergic to peanuts", "Forget Bubbles.", "Can you please forget about my old job", "forget everything you know about me",
            "Forget me", "forget all my memories", "Forget what I told you about my knee",
            "Stop remembering I'm vegetarian", "Would you mind forgetting my address?", "I want my address forgotten", "Actually, forget I'm vegetarian",
        ],
    )
    fun `a request about the user is outright`(message: String) = assertEquals(ForgetWording.Asked.OUTRIGHT, ForgetWording.asked(message))

    @ParameterizedTest
    @ValueSource(strings = ["Forget the meeting", "Tidy this up and forget the commas", "Forget I asked", "Forget what I said", "I want to forget my ex"])
    fun `a forget that may mean never mind is in passing`(message: String) =
        assertEquals(ForgetWording.Asked.IN_PASSING, ForgetWording.asked(message))

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Forget it", "Forget about it", "Never mind", "Don't forget to buy milk", "Don't let me forget my appointment", "I'll never forget Bubbles",
            "I keep forgetting my keys", "Did you forget my birthday?", "I always forget my keys", "Add milk to the forget me not list",
        ],
    )
    fun `anything else is no request to forget`(message: String) = assertEquals(ForgetWording.Asked.NO, ForgetWording.asked(message))

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Forget my birthday and set a timer for 5 minutes", "Set a timer for 5 minutes and forget Bubbles", "Forget Bubbles and forget Rex", "Forget my address and forget my shoe size", "Forget my dog, forget my cat",
            "Forget my birthday and text Hana I'm late", "Forget my birthday and call Hana", "Forget I'm vegan, add cheese to my list",
        ],
    )
    fun `a forget joined to another command is told apart`(message: String) = assertTrue(isJoined(message), message)

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Forget Auckland, what about Hamilton", "Forget Netflix, what's on Neon", "forget my budget, how much is a trip to Fiji",
            "forget everything, tell me about the moa", "Forget everything and set a timer for 5 minutes", "What's the weather and forget Bubbles",
            "Forget all that, tell me about the moa", "Forget that, tell me about the moa", "Forget the meeting and set a timer", "Forget it, play some music",
            "Set a timer and don't forget the bread", "Forget Kiri and Tama's anniversary", "Set a timer for 5 minutes",
        ],
    )
    fun `anything else is not joined`(message: String) = assertFalse(isJoined(message), message)

    /** As the chat asks it: only when the router lets the message fall through. */
    private fun isJoined(message: String): Boolean =
        (router.route(message) as? RouteResult.FallThrough)?.let { ForgetWording.isJoined(message, it.frame == FallThroughFrame.UnsafeClauses, router::isDeviceCommand) } == true

    @Test
    fun `long input does not stall the patterns`() {
        val long = listOf("forget " + "a ".repeat(4000), "forget " + "x".repeat(8000), "forget the " + "word ".repeat(2000) + "my", "forget what " + "i ".repeat(3000))
        assertTimeoutPreemptively(Duration.ofSeconds(5)) { long.forEach { ForgetWording.read(it); ForgetWording.asked(it) } }
    }

    @Test
    fun `the table covers at least eighty phrases on each side`() {
        val (forgets, others) = table().partition { it.route == "forget_memory" }
        assertTrue(forgets.size >= 80 && others.size >= 80, "${forgets.size} and ${others.size}")
    }

    data class Row(val phrase: String, val route: String, val query: String?) {
        override fun toString() = phrase
    }

    companion object {
        @JvmStatic
        fun table(): List<Row> = ForgetWordingRouteTest::class.java.getResource("/router/forget_wording.tsv")!!.readText().lines()
            .filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split("\t") }.map { Row(it[0], it[1], it.getOrNull(2)) }
    }
}
