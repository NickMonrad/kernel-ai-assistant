package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * #2551 — the app-name lead ("Jandal, ", "Hey Jandal, ", "jandal ") is stripped once, before every router pattern. A
 * command with a lead routes exactly as the same command without it: same route, intent and params.
 */
class QuickIntentRouterWakeLeadTest {

    private lateinit var router: QuickIntentRouter

    @BeforeEach
    fun setUp() {
        router = QuickIntentRouter()
    }

    private fun summary(result: QuickIntentRouter.RouteResult): String = when (result) {
        is QuickIntentRouter.RouteResult.RegexMatch -> "regex:${result.intent.intentName}:${result.intent.params}"
        is QuickIntentRouter.RouteResult.NeedsSlot -> "slot:${result.intent.intentName}:${result.intent.params}"
        is QuickIntentRouter.RouteResult.FallThrough -> "fall:${result.input}"
        else -> result.toString()
    }

    private val commands = listOf(
        "remind me to call mum at 5pm",
        "add milk to my shopping list",
        "set a timer for 10 minutes",
        "turn on the torch",
        "remember my passport is in the drawer",
        "remember the milk",
        "create a list called Groceries",
    )

    private val leads = listOf("Jandal, ", "jandal, ", "jandal ", "Jandal ", "Hey Jandal, ", "hey jandal ", "Hey, Jandal, ")

    @Test
    fun `every lead routes each command exactly as the bare command does`() {
        for (command in commands) {
            val bare = summary(router.route(command))
            for (lead in leads) {
                val input = "$lead$command"
                assertEquals(bare, summary(router.route(input)), input)
            }
        }
    }

    @Test
    fun `the bare commands are real matches, so the parity test is not vacuous`() {
        for (command in commands) {
            assertFalse(summary(router.route(command)).startsWith("fall:"), command)
        }
    }

    @Test
    fun `a Hey Jandal lead with please routes like the bare command`() {
        assertEquals(
            summary(router.route("turn on the torch")),
            summary(router.route("Hey Jandal, please turn on the torch")),
        )
    }

    @Test
    fun `the lead is stripped from the text kept for slot extraction`() {
        assertEquals("turn on the torch", router.stripWakeLead("  Jandal, turn on the torch  "))
        assertEquals("remind me to call mum", router.stripWakeLead("Hey, Jandal, remind me to call mum"))
        assertEquals("remind me to call mum", router.stripWakeLead("jandal remind me to call mum"))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "add milk to my Jandal list",
            "create a list called Jandal",
            "Jandal list add milk",
            "Jandal  list add milk",
            "jandalista on my list",
            "Hey Jandal",
            "Jandal",
            "remind me to call Jandal at 5pm",
        ],
    )
    fun `a Jandal that is not a lead is left alone`(input: String) {
        assertEquals(input.trim(), router.stripWakeLead(input), input)
    }
}
