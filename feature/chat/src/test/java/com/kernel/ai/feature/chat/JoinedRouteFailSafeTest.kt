package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.FramedTurnGate
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * ADR 0023 step 2 (a2.1a): a joined request that reaches chat before a2.1b runs it becomes an unsafe framed fall-through,
 * so the framed gate arms and no mutating tool runs.
 */
class JoinedRouteFailSafeTest {

    private val joined = RouteResult.Clauses(
        "set a timer for 5 minutes then turn on the torch",
        listOf(
            RouteResult.Clauses.Clause(
                "set a timer for 5 minutes",
                RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("set_timer", mapOf("duration" to "5 minutes"))),
            ),
            RouteResult.Clauses.Clause(
                "turn on the torch",
                RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("toggle_flashlight_on", emptyMap())),
            ),
        ),
        handOff = null,
    )

    @Test
    fun `a joined route becomes an unsafe framed fall-through with the text and no best guess`() {
        val result = failSafeJoinedRoute(joined, "typed text")!!
        val fallThrough = result.first as RouteResult.FallThrough
        assertEquals(FallThroughFrame.UnsafeClauses, fallThrough.frame)
        assertEquals(joined.input, fallThrough.input)
        assertNull(fallThrough.bestGuess)
        assertEquals("typed text", result.second)
    }

    @Test
    fun `a single-intent route is left alone`() {
        val single = RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("set_timer", emptyMap()))
        assertNull(failSafeJoinedRoute(single, "set a timer"))
    }

    @Test
    fun `the framed gate armed by the fail-safe refuses mutating tools and allows read-only ones`() {
        val fallThrough = failSafeJoinedRoute(joined, "typed text")!!.first as RouteResult.FallThrough
        // Mirrors beginFramedTurn: a framed fall-through arms a read-only gate.
        val gate = FramedTurnGate(IntentContractRegistry(), fallThrough.framedIntents, FramedTurnGate.handOffText(fallThrough), readOnly = fallThrough.frame != null)
        assertNotNull(gate.refusalForSkill("set_timer"))
        assertNotNull(gate.refusalForSkill("run_intent", "toggle_flashlight_on"))
        assertNotNull(gate.refusalForSkill("save_memory"))
        assertNull(gate.refusalForSkill("get_weather"))
    }
}
