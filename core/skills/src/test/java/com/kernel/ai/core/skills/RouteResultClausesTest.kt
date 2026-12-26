package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** ADR 0023 step 2: the shape of a joined request. The router does not emit it yet (a2.2); the type's rules hold now. */
class RouteResultClausesTest {

    private fun timer(): RouteResult = RouteResult.RegexMatch(MatchedIntent("set_timer", mapOf("duration" to "5 minutes")))
    private fun torch(): RouteResult = RouteResult.RegexMatch(MatchedIntent("toggle_flashlight_on", emptyMap()))
    private fun clause(text: String, result: RouteResult) = RouteResult.Clauses.Clause(text, result)

    @Test
    fun `two and three clauses are accepted`() {
        RouteResult.Clauses("a", listOf(clause("a", timer()), clause("b", torch())), handOff = null)
        RouteResult.Clauses("a", listOf(clause("a", timer()), clause("b", torch()), clause("c", timer())), handOff = null)
    }

    @Test
    fun `one clause is a joined request only with a skipped part, and four clauses are rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            RouteResult.Clauses("a", listOf(clause("a", timer())), handOff = null)
        }
        assertEquals(listOf("don't cancel the alarm"), RouteResult.Clauses("a", listOf(clause("a", timer())), null, listOf("don't cancel the alarm")).skipped)
        assertThrows(IllegalArgumentException::class.java) {
            RouteResult.Clauses("a", List(4) { clause("c$it", timer()) }, handOff = null)
        }
    }

    @Test
    fun `a nested joined request is rejected`() {
        val inner = RouteResult.Clauses("b", listOf(clause("b", timer()), clause("c", torch())), handOff = null)
        assertThrows(IllegalArgumentException::class.java) {
            RouteResult.Clauses("a", listOf(clause("a", timer()), clause("b", inner)), handOff = null)
        }
    }

    @Test
    fun `a hand-off never carries a best guess`() {
        val guessed = RouteResult.FallThrough(
            input = "tell me a joke",
            bestGuess = MatchedIntent("tell_joke", emptyMap()),
            bestConfidence = 0.9f,
        )
        assertThrows(IllegalArgumentException::class.java) {
            RouteResult.Clauses("a", listOf(clause("a", timer()), clause("b", guessed)), handOff = guessed)
        }
        RouteResult.Clauses(
            "a",
            listOf(clause("a", timer()), clause("tell me a joke", RouteResult.FallThrough("tell me a joke", frame = FallThroughFrame.Statement))),
            handOff = RouteResult.FallThrough("tell me a joke", frame = FallThroughFrame.Statement),
        )
    }
}
