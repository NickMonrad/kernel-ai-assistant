package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.router.RouterGolden
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

/**
 * ADR 0023 step 2 (#2638, PR a2.2): a joined request routes clause by clause. Each clause gets the result it gets said
 * alone, a joined request of more than three clauses is UnsafeClauses, and a payload clause never runs its command.
 */
class RouterMultiClauseTest {

    private val router = QuickIntentRouter()

    private fun names(result: RouteResult): List<String> = when (result) {
        is RouteResult.Clauses -> result.clauses.map { RouterGolden.describe(it.result) }
        else -> listOf(RouterGolden.describe(result))
    }

    /** Every golden row whose result is a joined request routes each clause as the clause routes alone. */
    @Test
    fun `clauses dont re-split - each golden joined clause routes as it does when said alone`() {
        val text = javaClass.classLoader?.getResourceAsStream(RouterGolden.RESOURCE)
            ?.bufferedReader()?.use { it.readText() }
        assertNotNull(text, "missing ${RouterGolden.RESOURCE}")
        var joined = 0
        for (row in RouterGolden.parse(text!!)) {
            val (result, _) = RouterGolden.routeRow(row)
            if (result !is RouteResult.Clauses) continue
            joined++
            // A call for help keeps the whole message as its text, with the parts that did not run (#3064). It is no clause to say alone.
            if (result.emergencyNote != null) continue
            val clock: LocalDateTime = row.config.clock
            for (clause in result.clauses) {
                // Speech without stops: the save is the whole message, and the model answers a part of it too (#2986).
                if (result.handOff != null && clause.text == result.input) continue
                val alone = QuickIntentRouter(clock = { clock }).route(clause.text)
                // "Remember X. It opens the shed.": the memory keeps the statement after X, and the model answers it too (#2956).
                val kept = ((clause.result as? RouteResult.RegexMatch)?.intent?.params?.get("content")).orEmpty()
                val fact = ((alone as? RouteResult.RegexMatch)?.intent?.params?.get("content")).orEmpty()
                if (result.handOff != null && fact.isNotEmpty() && kept.startsWith("$fact. ")) continue
                assertEquals(
                    RouterGolden.describe(alone),
                    RouterGolden.describe(clause.result),
                    "${row.id}: clause \"${clause.text}\" routes differently from when said alone",
                )
            }
        }
        assertTrue(joined > 0, "no golden row routes as a joined request")
    }

    @Test
    fun `a timer and a reminder about the alarm route as two clauses, with the reminder asking when and no cancel`() {
        val result = router.route("set a timer for two minutes then remind me to stop the alarm")
        val clauses = assertInstanceOf(RouteResult.Clauses::class.java, result)
        assertEquals(2, clauses.clauses.size)
        val timer = assertInstanceOf(RouteResult.RegexMatch::class.java, clauses.clauses[0].result)
        assertEquals("set_timer", timer.intent.intentName)
        val reminder = assertInstanceOf(RouteResult.NeedsSlot::class.java, clauses.clauses[1].result)
        assertEquals("add_reminder", reminder.intent.intentName)
        assertEquals("time", reminder.missingSlot.name)
        assertTrue(clauses.clauses.none { c -> (c.result as? RouteResult.RegexMatch)?.intent?.intentName == "cancel_alarm" })
    }

    @Test
    fun `a payload clause never holds a mutating command`() {
        for (phrase in listOf(
            "set a timer for two minutes then remind me to cancel the alarm",
            "set a timer for ten minutes, then could you remind me to cancel the alarm",
            "tell me a joke, then remind me to cancel the alarm",
        )) {
            val result = router.route(phrase)
            if (result is RouteResult.Clauses) {
                result.clauses.forEach { c ->
                    val name = when (val r = c.result) {
                        is RouteResult.RegexMatch -> r.intent.intentName
                        is RouteResult.NeedsSlot -> r.intent.intentName
                        else -> null
                    }
                    assertTrue(name != "cancel_alarm", "\"$phrase\" runs cancel_alarm in clause \"${c.text}\"")
                }
            }
        }
    }

    @Test
    fun `a four-clause joined request is UnsafeClauses`() {
        val result = router.route("turn on the lights, then set a timer, and play jazz, and call mum")
        val fall = assertInstanceOf(RouteResult.FallThrough::class.java, result)
        assertEquals(FallThroughFrame.UnsafeClauses, fall.frame)
        assertEquals(null, fall.bestGuess)
    }

    @Test
    fun `two HIGH clauses are not limited, each routes as said alone`() {
        // Owner ruling (18 Dec 2026): high-risk clauses run in order with their own confirmation; the router does not cap them.
        val result = router.route("set a timer for 5 minutes and call mum")
        val clauses = assertInstanceOf(RouteResult.Clauses::class.java, result)
        assertEquals(listOf("set_timer", "make_call"), clauses.clauses.map { (it.result as RouteResult.RegexMatch).intent.intentName })
    }

    @Test
    fun `the clauses init rejects one clause, four clauses and a nested clause`() {
        val one = RouteResult.RegexMatch(MatchedIntent("set_timer", mapOf("duration_seconds" to "300")))
        assertThrows(IllegalArgumentException::class.java) {
            RouteResult.Clauses("set a timer", listOf(RouteResult.Clauses.Clause("set a timer", one)), handOff = null)
        }
        val four = List(4) { RouteResult.Clauses.Clause("set a timer", one) }
        assertThrows(IllegalArgumentException::class.java) { RouteResult.Clauses("x", four, handOff = null) }
        val inner = RouteResult.Clauses(
            "x",
            listOf(RouteResult.Clauses.Clause("a", one), RouteResult.Clauses.Clause("b", one)),
            handOff = null,
        )
        assertThrows(IllegalArgumentException::class.java) {
            RouteResult.Clauses("x", listOf(RouteResult.Clauses.Clause("a", inner), RouteResult.Clauses.Clause("b", one)), handOff = null)
        }
    }

    @Test
    fun `a joined request keeps each clause's own intent in order`() {
        assertEquals(
            listOf("RegexMatch(set_timer, {duration_seconds=600})", "RegexMatch(smart_home_on, {device=lights})"),
            names(router.route("set a timer for 10 minutes and turn on the lights")),
        )
    }

    @Test
    fun `a negated part is dropped, named as I won't, and the other command routes alone`() {
        val router = QuickIntentRouter()
        val result = router.route("don't cancel the alarm and turn off the torch")
        assertEquals(listOf("don't cancel the alarm"), (result as RouteResult.Clauses).skipped)
        assertEquals(listOf("toggle_flashlight_off"), clauseIntents(result))
        assertEquals("I won't cancel the alarm.", QuickIntentRouter.wontLine("don't cancel the alarm"))
        assertEquals("I won't cancel the alarm.", QuickIntentRouter.wontLine("stop, don't cancel the alarm"))
    }

    @Test
    fun `a mid-clause negation never runs its cancel, and the timer is set`() {
        val names = clauseIntents(QuickIntentRouter().route("stop, don't cancel the alarm, and set a timer for 5 minutes"))
        assertEquals(listOf("set_timer"), names)
    }

    @Test
    fun `four command heads after commas are UnsafeClauses, not a silent loss`() {
        val result = QuickIntentRouter().route("turn on the torch, set a timer for 5 minutes, stop the music and open the camera")
        assertEquals(
            FallThroughFrame.UnsafeClauses,
            (result as RouteResult.FallThrough).frame,
        )
    }

    @Test
    fun `the I won't line flips my and me, strips you dare, and falls back when no plain verb follows`() {
        assertEquals("I won't cancel your alarm.", QuickIntentRouter.wontLine("don't cancel my alarm"))
        assertEquals("I won't call you.", QuickIntentRouter.wontLine("don't call me"))
        assertEquals("I won't cancel the alarm.", QuickIntentRouter.wontLine("don't you dare cancel the alarm"))
        assertEquals("I won't do that.", QuickIntentRouter.wontLine("don't the lights"))
    }

    @Test
    fun `a negation later in a clause is not a negation, so its command runs`() {
        assertEquals(listOf("toggle_dnd_on", "set_alarm"), clauseIntents(QuickIntentRouter().route("turn on do not disturb and set an alarm")))
        assertFalse(RouterClauses.hasNegation("play never gonna give you up"))
        assertFalse(RouterClauses.hasNegation("add never again to my list"))
        assertFalse(RouterClauses.hasNegation("remind me to never leave the oven on"))
        assertTrue(RouterClauses.hasNegation("stop, don't cancel the alarm"))
    }

    @Test
    fun `a comma list whose clause holds two command heads is UnsafeClauses, not a silent loss`() {
        val result = QuickIntentRouter().route("turn on the torch, set a timer for 5 minutes and open the camera")
        assertEquals(FallThroughFrame.UnsafeClauses, (result as RouteResult.FallThrough).frame)
    }
}
