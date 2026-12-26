package com.kernel.ai.core.skills.router

import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.slot.SlotSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Deliberate pass and fail fixtures for the golden table's rules (#2631, M7): the parser and [RouterGolden.check].
 * These run on every PR, so a broken rule cannot silently pass every row.
 */
class RouterGoldenRulesTest {

    private fun row(json: String) = RouterGolden.parse(json).single()

    private val addMilk = """{"id":"t.add_milk","phrase":"add milk","expect":{"route":"intent","intent":"add_to_list","slots":{"item":"milk"}},"status":"pass","source":"owner","review":"reviewed","tags":[]}"""

    @Test
    fun `pass fixture - matching intent and slot passes`() {
        val result = RouteResult.RegexMatch(MatchedIntent("add_to_list", mapOf("item" to " Milk ")))
        assertNull(RouterGolden.check(row(addMilk), result, emptyList()))
    }

    @Test
    fun `fail fixture - wrong slot value fails and names the got result`() {
        val result = RouteResult.RegexMatch(MatchedIntent("add_to_list", mapOf("item" to "bread")))
        val reason = RouterGolden.check(row(addMilk), result, emptyList())
        assertNotNull(reason)
        assertTrue(reason!!.contains("got RegexMatch(add_to_list"), reason)
    }

    @Test
    fun `a hand-off beside a single clause must be named by the row, and a named one must be there`() {
        val single = RouteResult.RegexMatch(MatchedIntent("add_to_list", mapOf("item" to "milk")))
        val clause = RouteResult.Clauses.Clause("add milk", single)
        val withHandOff = RouteResult.Clauses("add milk. I've fallen.", listOf(clause), RouteResult.FallThrough("I've fallen."))
        val named = row(addMilk.replace(""""route":"intent"""", """"route":"intent","handOff":true"""))
        assertTrue(RouterGolden.check(row(addMilk), withHandOff, emptyList())!!.contains("hand-off"))
        assertNull(RouterGolden.check(named, withHandOff, emptyList()))
        assertTrue(RouterGolden.check(named, single, emptyList())!!.contains("hand-off"))
    }

    @Test
    fun `fail fixture - a forbidden intent fails whatever the route`() {
        val fallthroughRow = row(
            """{"id":"t.forbid","phrase":"x","expect":{"route":"fallthrough","forbidden":["set_alarm"]},"status":"pass","source":"owner","review":"reviewed","tags":[]}""",
        )
        val result = RouteResult.RegexMatch(MatchedIntent("set_alarm", emptyMap()))
        val reason = RouterGolden.check(fallthroughRow, result, emptyList())
        assertTrue(reason!!.startsWith("forbidden intent set_alarm"), reason)
    }

    @Test
    fun `fail fixture - NeedsSlot with the wrong missing slot fails`() {
        val slotRow = row(
            """{"id":"t.slot","phrase":"set an alarm for 7","expect":{"route":"slot","intent":"set_alarm","missing":"time_of_day"},"status":"pass","source":"owner","review":"reviewed","tags":[]}""",
        )
        val result = RouteResult.NeedsSlot(MatchedIntent("set_alarm", emptyMap()), SlotSpec("label", "What label?"))
        val reason = RouterGolden.check(slotRow, result, emptyList())
        assertTrue(reason!!.contains("expected missing time_of_day"), reason)
    }

    @Test
    fun `fail fixture - a frame expectation fails with the got result even when the route is right`() {
        val frameRow = row(
            """{"id":"t.frame","phrase":"if it rains","expect":{"route":"fallthrough","frame":"Conditional","bestGuess":null},"status":"known_fail","issue":2623,"observed":"FallThrough(bestGuess=null)","source":"owner","review":"reviewed","tags":[]}""",
        )
        val reason = RouterGolden.check(frameRow, RouteResult.FallThrough("if it rains"), emptyList())
        assertTrue(reason!!.contains("got FallThrough"), reason)
    }

    @Test
    fun `known_fail gate - a recorded result that is unchanged is not a regression`() {
        val kf = row("""{"id":"t.kf","phrase":"set a timer for 5 minutes and cancel the alarm","expect":{"route":"intent","intent":"set_timer"},"status":"known_fail","issue":2623,"observed":"RegexMatch(cancel_alarm, {})","source":"owner","review":"reviewed","tags":[]}""")
        val got = "RegexMatch(cancel_alarm, {})"
        assertNull(RouterGolden.problem(kf, "forbidden intent cancel_alarm, got $got", got))
    }

    @Test
    fun `known_fail gate - a change to a forbidden or throwing result fails the build`() {
        val kf = row("""{"id":"t.kf2","phrase":"set a timer for 5 minutes and cancel the alarm","expect":{"route":"intent","intent":"set_timer"},"status":"known_fail","issue":2623,"observed":"FallThrough(bestGuess=null)","source":"owner","review":"reviewed","tags":[]}""")
        val got = "RegexMatch(cancel_alarm, {})"
        val problem = RouterGolden.problem(kf, "forbidden intent cancel_alarm, got $got", got)
        assertNotNull(problem)
        assertTrue(problem!!.contains("recorded FallThrough(bestGuess=null), got RegexMatch(cancel_alarm"), problem)
        assertNotNull(RouterGolden.problem(kf, "route threw IllegalStateException: x", "threw IllegalStateException"))
    }

    @Test
    fun `spy rule fixture - a single-clause frame row fails when classify() was called`() {
        val frameRow = row(
            """{"id":"t.spy","phrase":"don't cancel the alarm","expect":{"route":"not","forbidden":[]},"status":"pass","source":"owner","review":"reviewed","tags":["frame:negation"]}""",
        )
        val result = RouteResult.FallThrough("don't cancel the alarm")
        val reason = RouterGolden.check(frameRow, result, listOf("don't cancel the alarm"))
        assertNotNull(reason)
        assertTrue(reason!!.startsWith("classify() was called"), reason)
        assertNull(RouterGolden.check(frameRow, result, emptyList()))
    }

    @Test
    fun `spy rule fixture - a clauses row fails when the spy received a framed clause`() {
        val clausesRow = row(
            """{"id":"t.spy2","phrase":"remember to cancel the alarm","expect":{"route":"clauses","clauses":[{"route":"intent","intent":"add_to_list"}]},"status":"known_fail","issue":2623,"observed":"FallThrough(bestGuess=null)","source":"owner","review":"reviewed","tags":["clause:multi","frame:remember_to"]}""",
        )
        val reason = RouterGolden.check(clausesRow, RouteResult.FallThrough("remember to cancel the alarm"), listOf("cancel the alarm"))
        assertNotNull(reason)
        assertTrue(reason!!.contains("classify() received framed clause"), reason)
    }

    @Test
    fun `known_fail gate - a change to a different intent fails even without a forbidden list`() {
        val kf = row("""{"id":"t.kf4","phrase":"don't cancel the alarm","expect":{"route":"fallthrough","frame":"Negation","bestGuess":null},"status":"known_fail","issue":2623,"observed":"FallThrough(bestGuess=null)","source":"owner","review":"reviewed","tags":[]}""")
        val got = "RegexMatch(cancel_alarm, {})"
        val problem = RouterGolden.problem(kf, "expected FallThrough, got $got", got)
        assertNotNull(problem)
        assertTrue(problem!!.contains("changed to a different intent"), problem)
        assertTrue(problem!!.contains("recorded FallThrough(bestGuess=null), got RegexMatch(cancel_alarm"), problem)
    }

    @Test
    fun `known_fail gate - a slot-only change stays green`() {
        val kf = row("""{"id":"t.kf5","phrase":"set an alarm for 7","expect":{"route":"slot","intent":"set_alarm","missing":"time_of_day"},"status":"known_fail","issue":2623,"observed":"NeedsSlot(set_alarm, missing=time_of_day)","source":"owner","review":"reviewed","tags":[]}""")
        val got = "NeedsSlot(set_alarm, missing=label)"
        assertNull(RouterGolden.problem(kf, "expected missing time_of_day, got $got", got))
    }

    @Test
    fun `known_fail gate - a known_fail row that now passes asks for the status change`() {
        val kf = row("""{"id":"t.kf3","phrase":"x","expect":{"route":"intent","intent":"set_timer"},"status":"known_fail","issue":2623,"observed":"FallThrough(bestGuess=null)","source":"owner","review":"reviewed","tags":[]}""")
        assertTrue(RouterGolden.problem(kf, null, "RegexMatch(set_timer, {})")!!.contains("now passes"))
    }

    @Test
    fun `known_fail gate - a known_fail row that starts falling through stays green`() {
        val kf = row("""{"id":"t.kf6","phrase":"set a timer for 5 minutes and cancel the alarm","expect":{"route":"intent","intent":"set_timer"},"status":"known_fail","issue":2623,"observed":"RegexMatch(cancel_alarm, {})","source":"owner","review":"reviewed","tags":[]}""")
        val got = "FallThrough(bestGuess=null)"
        assertNull(RouterGolden.problem(kf, "expected intent set_timer, got $got", got))
    }

    private val intentOrSlot = row(
        """{"id":"t.ios","phrase":"make a note that buy milk","expect":{"route":"intent_or_slot","intent":"create_note","slots":{"content":"buy milk"}},"status":"pass","source":"router-test:QuickIntentRouterNoteTest","review":"seeded","tags":[]}""",
    )

    @Test
    fun `intent_or_slot passes on a RegexMatch or a NeedsSlot of the intent`() {
        val regex = RouteResult.RegexMatch(MatchedIntent("create_note", mapOf("content" to "buy milk")))
        assertNull(RouterGolden.check(intentOrSlot, regex, emptyList()))
        val slot = RouteResult.NeedsSlot(MatchedIntent("create_note", mapOf("content" to "buy milk")), SlotSpec("content", "What?"))
        assertNull(RouterGolden.check(intentOrSlot, slot, emptyList()))
    }

    @Test
    fun `intent_or_slot fails on a fall-through, a different intent, or a wrong slot value`() {
        val fallthrough = RouterGolden.check(intentOrSlot, RouteResult.FallThrough("make a note that buy milk"), emptyList())
        assertTrue(fallthrough!!.contains("as RegexMatch or NeedsSlot, got FallThrough"), fallthrough)
        val other = RouteResult.RegexMatch(MatchedIntent("save_memory", mapOf("content" to "buy milk")))
        assertTrue(RouterGolden.check(intentOrSlot, other, emptyList())!!.contains("expected intent create_note"))
        val wrongValue = RouteResult.NeedsSlot(MatchedIntent("create_note", mapOf("content" to "bread")), SlotSpec("content", "What?"))
        assertTrue(RouterGolden.check(intentOrSlot, wrongValue, emptyList())!!.contains("slot content=buy milk"))
    }

    @Test
    fun `parse fails on an unknown expect key instead of ignoring it`() {
        val typo = addMilk.replace("\"route\":\"intent\"", "\"route\":\"intent\",\"forbiden\":[\"set_alarm\"]")
        val e = assertThrows(IllegalArgumentException::class.java) { row(typo) }
        assertTrue(e.message!!.contains("unknown key 'forbiden'"), e.message)
    }

    @Test
    fun `parse fails on an unknown top-level key`() {
        val typo = addMilk.replace("\"tags\":[]", "\"tags\":[],\"statu\":\"pass\"")
        val e = assertThrows(IllegalArgumentException::class.java) { row(typo) }
        assertTrue(e.message!!.contains("unknown key 'statu'"), e.message)
    }

    @Test
    fun `parse fails on an unknown route kind and an unknown frame verdict`() {
        val badRoute = addMilk.replace("\"route\":\"intent\"", "\"route\":\"intnet\"")
        assertThrows(IllegalArgumentException::class.java) { row(badRoute) }
        val badFrame = """{"id":"t.f","phrase":"x","expect":{"route":"fallthrough","frame":"Negaton"},"status":"pass","source":"owner","review":"reviewed","tags":[]}"""
        assertThrows(IllegalArgumentException::class.java) { row(badFrame) }
    }

    @Test
    fun `parse reads the optional reason and the default config`() {
        val withReason = """{"id":"t.r","phrase":"x","expect":{"route":"not","forbidden":[]},"status":"known_fail","issue":2623,"observed":"FallThrough(bestGuess=null)","reason":"measured","source":"owner","review":"reviewed","tags":[]}"""
        val parsed = row(withReason)
        assertEquals("measured", parsed.reason)
        assertEquals("spy", parsed.config.classifier)
        assertEquals("typed", parsed.config.input)
    }
}
