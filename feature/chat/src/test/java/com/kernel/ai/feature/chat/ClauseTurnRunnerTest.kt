package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotSpec
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** ADR 0023 step 2 safety invariants at the runner level. Each clause goes through a fake executor. */
class ClauseTurnRunnerTest {

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.e(any(), any(), any()) } returns 0
    }

    @AfterEach
    fun tearDown() = unmockkStatic(Log::class)

    private val timerClause = RouteResult.Clauses.Clause(
        "set a timer for 5 minutes",
        RouteResult.RegexMatch(MatchedIntent("set_timer", mapOf("duration" to "5 minutes"))),
    )
    private val torchClause = RouteResult.Clauses.Clause(
        "turn on the torch",
        RouteResult.RegexMatch(MatchedIntent("toggle_flashlight_on", emptyMap())),
    )
    private val callClause = RouteResult.Clauses.Clause(
        "call mum",
        RouteResult.RegexMatch(MatchedIntent("make_call", mapOf("contact" to "mum"))),
    )
    private val reminderSlotClause = RouteResult.Clauses.Clause(
        "remind me to call mum",
        RouteResult.NeedsSlot(MatchedIntent("add_reminder", mapOf("item" to "call mum")), SlotSpec("time", "When?")),
    )

    private fun clauses(vararg c: RouteResult.Clauses.Clause, handOff: RouteResult.FallThrough? = null) =
        RouteResult.Clauses(c.joinToString(" then ") { it.text }, c.toList(), handOff)

    private fun done(name: String, reply: String = "$name done") =
        ClauseOutcome.Done(name, reply, spoken = reply, requestJson = "{}", presentation = null)

    /** A fake executor: each clause gets its scripted outcome, and every call is recorded in order. */
    private class FakeExecutor(private val outcomes: Map<String, ClauseOutcome>) : ClauseExecutor {
        val calls = mutableListOf<String>()
        override suspend fun execute(result: RouteResult): ClauseOutcome {
            val name = when (result) {
                is RouteResult.RegexMatch -> result.intent.intentName
                is RouteResult.NeedsSlot -> result.intent.intentName
                else -> error("the runner never executes $result")
            }
            calls += name
            return outcomes.getValue(name)
        }
    }

    @Test
    fun `clauses run in the order said, and each runs once`() = runTest {
        val exec = FakeExecutor(mapOf("set_timer" to done("set_timer"), "toggle_flashlight_on" to done("toggle_flashlight_on")))
        val report = ClauseTurnRunner().run("t1", clauses(timerClause, torchClause), exec)!!
        assertEquals(listOf("set_timer", "toggle_flashlight_on"), exec.calls)
        assertEquals(2, report.ran.size)
        assertEquals(setOf("set_timer", "toggle_flashlight_on"), report.ranIntents)
        assertNull(report.stop)
        assertTrue(report.notRun.isEmpty())
        assertNull(report.handOff)
    }

    /** What the chat does with a message that the real router cut at its commas: an app or a panel that opens, and a question, stop the run. */
    private suspend fun commaTurn(message: String): String {
        val clauses = com.kernel.ai.core.skills.QuickIntentRouter().route(message) as RouteResult.Clauses
        val done = mutableListOf<String>()
        val report = ClauseTurnRunner().run(message, clauses, { result ->
            when (result) {
                is RouteResult.NeedsSlot -> ClauseOutcome.AskSlot(PendingSlotRequest(result.intent.intentName, result.intent.params, result.missingSlot))
                    .also { done += "ask ${result.missingSlot.name}" }
                is RouteResult.RegexMatch -> result.intent.intentName.let { name ->
                    done += name
                    if (name in com.kernel.ai.core.skills.AppLaunchIntents.LEAVES_APP) ClauseOutcome.LeftApp(name, "", "{}") else done(name)
                }
                else -> error("$result")
            }
        })!!
        assertEquals(emptyList<String>(), report.notRun, message)
        return (done + clauses.skipped).joinToString(" + ")
    }

    @Test
    fun `requests joined by a comma all run or are named, whatever stops the run (#3368)`() = runTest {
        fun named(part: String) = "I haven't done the rest yet: $part. Ask me again."
        val expected = mapOf(
            "turn on aeroplane mode, set an alarm for 6am" to "set_alarm + toggle_airplane_mode",
            "set an alarm for 6am, turn on aeroplane mode" to "set_alarm + toggle_airplane_mode",
            "turn off the wifi, set a timer for 10 minutes, turn on the torch" to "set_timer + toggle_flashlight_on + toggle_wifi",
            "set an alarm for 7, play some jazz" to "ask time_of_day + ${named("play some jazz")}",
            "set an alarm for 7, navigate home" to "ask time_of_day + ${named("navigate home")}",
            "turn on the torch, set a timer, turn off the wifi" to "toggle_flashlight_on + ask duration_seconds + ${named("turn off the wifi")}",
            "open the camera, play some jazz" to "open_app + ${named("play some jazz")}",
            "set a timer, turn on the torch" to "toggle_flashlight_on + ask duration_seconds",
            "call mum, call dad" to "make_call + ${named("call dad")}",
        )
        assertEquals(expected, expected.keys.associateWith { commaTurn(it) })
    }

    @Test
    fun `requests joined by and all run, whatever stops the run (#3384)`() = runTest {
        val expected = mapOf(
            "turn on aeroplane mode and set an alarm for 6am" to "set_alarm + toggle_airplane_mode",
            "open spotify and set a timer for 20 minutes" to "set_timer + open_app",
            "call mum and turn on the torch" to "toggle_flashlight_on + make_call",
            "set a timer and turn on the torch" to "toggle_flashlight_on + ask duration_seconds",
            "set an alarm for 7am and a timer" to "set_alarm + ask duration_seconds",
            "set an alarm for 7am and an alarm for 6pm" to "set_alarm + set_alarm",
        )
        assertEquals(expected, expected.keys.associateWith { commaTurn(it) })
    }

    @Test
    fun `a lookup without its permission does not cost the alarm (#3384)`() = runTest {
        val needed = SkillResult.CapabilityRequired(capabilityKey = com.kernel.ai.core.permissions.CapabilityKey.CalendarLookup, skillName = "lookup")
        val exec = FakeExecutor(
            mapOf(
                "read_calendar_events" to ClauseOutcome.NeedsCapability(needed, "read_calendar_events", emptyMap()),
                "get_weather" to ClauseOutcome.NeedsCapability(needed, "get_weather", emptyMap()),
                "set_alarm" to done("set_alarm"),
            ),
        )
        for (message in listOf("what's on my calendar tomorrow and wake me at 6am", "what's the weather tomorrow and set an alarm for 7am")) {
            val clauses = com.kernel.ai.core.skills.QuickIntentRouter().route(message) as RouteResult.Clauses
            val report = ClauseTurnRunner().run(message, clauses, exec)!!
            assertEquals(setOf("set_alarm"), report.ranIntents, message)
            assertEquals(emptyList<String>(), report.notRun, message)
            assertInstanceOf(ClauseOutcome.NeedsCapability::class.java, report.stop)
        }
    }

    @Test
    fun `a slot stops the run, the later clauses are not run and are named`() = runTest {
        val exec = FakeExecutor(
            mapOf(
                "set_timer" to done("set_timer"),
                "add_reminder" to ClauseOutcome.AskSlot(
                    PendingSlotRequest("add_reminder", mapOf("item" to "call mum"), SlotSpec("time", "When?")),
                ),
                "toggle_flashlight_on" to done("toggle_flashlight_on"),
            ),
        )
        val report = ClauseTurnRunner().run("t2", clauses(timerClause, reminderSlotClause, torchClause), exec)!!
        assertEquals(listOf("set_timer", "add_reminder"), exec.calls)
        assertInstanceOf(ClauseOutcome.AskSlot::class.java, report.stop)
        assertEquals(listOf("turn on the torch"), report.notRun)
        assertNull(report.handOff)
    }

    @Test
    fun `a lock hold stops the run and names the clauses not run`() = runTest {
        val exec = FakeExecutor(
            mapOf(
                "make_call" to ClauseOutcome.Held("Say yes to make the call."),
                "toggle_flashlight_on" to done("toggle_flashlight_on"),
            ),
        )
        val report = ClauseTurnRunner().run("t3", clauses(callClause, torchClause), exec)!!
        assertEquals(listOf("make_call"), exec.calls)
        assertEquals(ClauseOutcome.Held("Say yes to make the call."), report.stop)
        assertEquals(listOf("turn on the torch"), report.notRun)
    }

    @Test
    fun `a permission stop ends the run`() = runTest {
        val needed = SkillResult.CapabilityRequired(
            capabilityKey = com.kernel.ai.core.permissions.CapabilityKey.WeatherCurrentLocation,
            skillName = "get_weather_gps",
        )
        val exec = FakeExecutor(
            mapOf(
                "set_timer" to ClauseOutcome.NeedsCapability(needed, "set_timer", emptyMap()),
                "toggle_flashlight_on" to done("toggle_flashlight_on"),
            ),
        )
        val report = ClauseTurnRunner().run("t4", clauses(timerClause, torchClause), exec)!!
        assertEquals(listOf("set_timer"), exec.calls)
        assertInstanceOf(ClauseOutcome.NeedsCapability::class.java, report.stop)
        assertEquals(listOf("turn on the torch"), report.notRun)
    }

    @Test
    fun `a failed clause does not stop the others`() = runTest {
        val exec = FakeExecutor(
            mapOf(
                "set_timer" to ClauseOutcome.Failed("set_timer", "That timer is too long."),
                "toggle_flashlight_on" to done("toggle_flashlight_on"),
            ),
        )
        val report = ClauseTurnRunner().run("t5", clauses(timerClause, torchClause), exec)!!
        assertEquals(listOf("set_timer", "toggle_flashlight_on"), exec.calls)
        assertEquals(ClauseOutcome.Failed("set_timer", "That timer is too long."), report.ran[0])
        assertInstanceOf(ClauseOutcome.Done::class.java, report.ran[1])
        assertNull(report.stop)
    }

    @Test
    fun `the same turn id twice runs each clause once, and the second call gets nothing`() = runTest {
        val exec = FakeExecutor(mapOf("set_timer" to done("set_timer"), "toggle_flashlight_on" to done("toggle_flashlight_on")))
        val runner = ClauseTurnRunner()
        val first = runner.run("retry", clauses(timerClause, torchClause), exec)
        val second = runner.run("retry", clauses(timerClause, torchClause), exec)
        assertTrue(first != null)
        assertNull(second)
        assertEquals(listOf("set_timer", "toggle_flashlight_on"), exec.calls)
    }

    @Test
    fun `a cancel between clauses stops the clauses not yet run`() = runTest {
        lateinit var job: Job
        var report: ClauseReport? = null
        val exec = object : ClauseExecutor {
            val calls = mutableListOf<String>()
            override suspend fun execute(result: RouteResult): ClauseOutcome {
                calls += (result as RouteResult.RegexMatch).intent.intentName
                job.cancel()
                return done("set_timer")
            }
        }
        job = launch { report = ClauseTurnRunner().run("c1", clauses(timerClause, torchClause), exec) }
        testScheduler.advanceUntilIdle()
        assertTrue(report!!.cancelled)
        assertEquals(listOf("turn on the torch"), report!!.notRun)
        assertEquals(1, report!!.ran.size)
    }

    @Test
    fun `a high-risk clause goes through the executor like any other, and its hold stops the run`() = runTest {
        // The confirmation rules live in the executor (LockedActionGate). The runner never skips them, so a held HIGH
        // clause is the stop, and a clause after it is not run.
        val exec = FakeExecutor(
            mapOf(
                "make_call" to ClauseOutcome.Held("Say yes to make the call."),
                "toggle_flashlight_on" to done("toggle_flashlight_on"),
            ),
        )
        ClauseTurnRunner().run("h1", clauses(callClause, torchClause), exec)
        assertEquals(listOf("make_call"), exec.calls)
    }

    @Test
    fun `a fall-through and a framed clause join the hand-off and never run in place`() = runTest {
        val framed = RouteResult.Clauses.Clause(
            "tell me a joke",
            RouteResult.FallThrough("tell me a joke", frame = FallThroughFrame.Statement),
        )
        val exec = FakeExecutor(mapOf("set_timer" to done("set_timer", "Timer set for 5 minutes.")))
        val report = ClauseTurnRunner().run("f1", clauses(timerClause, framed), exec)!!
        assertEquals(listOf("set_timer"), exec.calls)
        val hand = report.handOff!!
        assertEquals("tell me a joke", hand.handOff)
        assertEquals(FallThroughFrame.Statement, hand.frame)
        assertEquals("Timer set for 5 minutes.", hand.handOffNote)
        assertTrue(hand.bestGuess == null)
    }

    @Test
    fun `a hand-off clause before a stop is named as not run, and no hand-off is produced`() = runTest {
        // The fall-through comes before the slot, so it would have gone to the model. The stop means it never does.
        val joke = RouteResult.Clauses.Clause(
            "tell me a joke",
            RouteResult.FallThrough("tell me a joke", frame = FallThroughFrame.Statement),
        )
        val exec = FakeExecutor(
            mapOf("add_reminder" to ClauseOutcome.AskSlot(PendingSlotRequest("add_reminder", emptyMap(), SlotSpec("time", "When?")))),
        )
        val report = ClauseTurnRunner().run("s1", clauses(joke, reminderSlotClause, torchClause), exec)!!
        assertEquals(listOf("add_reminder"), exec.calls)
        assertInstanceOf(ClauseOutcome.AskSlot::class.java, report.stop)
        assertEquals(listOf("tell me a joke", "turn on the torch"), report.notRun)
        assertNull(report.handOff)
    }

    @Test
    fun `a clause that opens another app stops the run, and the call after it is named and not run`() = runTest {
        val sms = RouteResult.Clauses.Clause(
            "text mum I'm running late",
            RouteResult.RegexMatch(MatchedIntent("send_sms", mapOf("contact" to "mum"))),
        )
        val exec = FakeExecutor(
            mapOf(
                "send_sms" to ClauseOutcome.LeftApp("send_sms", "Draft ready in your messages.", "{}"),
                "make_call" to done("make_call"),
            ),
        )
        val report = ClauseTurnRunner().run("app1", clauses(sms, callClause), exec)!!
        assertEquals(listOf("send_sms"), exec.calls)
        assertEquals(ClauseOutcome.LeftApp("send_sms", "Draft ready in your messages.", "{}"), report.stop)
        assertEquals(listOf("call mum"), report.notRun)
        assertTrue("send_sms" in report.ranIntents)
        assertNull(report.handOff)
    }

    @Test
    fun `a permission card stops the run like a question, and the rest are named`() = runTest {
        val needed = SkillResult.CapabilityRequired(
            capabilityKey = com.kernel.ai.core.permissions.CapabilityKey.WeatherCurrentLocation,
            skillName = "get_weather_gps",
        )
        val exec = FakeExecutor(
            mapOf(
                "get_weather_gps" to ClauseOutcome.NeedsCapability(needed, "get_weather_gps", emptyMap()),
                "set_timer" to done("set_timer"),
            ),
        )
        val weather = RouteResult.Clauses.Clause("what's the weather", RouteResult.RegexMatch(MatchedIntent("get_weather_gps", emptyMap())))
        val report = ClauseTurnRunner().run("perm1", clauses(weather, timerClause), exec)!!
        assertEquals(listOf("get_weather_gps"), exec.calls)
        assertEquals(ClauseOutcome.NeedsCapability(needed, "get_weather_gps", emptyMap()), report.stop)
        assertEquals(listOf("set a timer for 5 minutes"), report.notRun)
    }

    @Test
    fun `a clause that throws is a failure, the others still run, and the turn stays once only`() = runTest {
        val exec = object : ClauseExecutor {
            val calls = mutableListOf<String>()
            override suspend fun execute(result: RouteResult): ClauseOutcome {
                val name = (result as RouteResult.RegexMatch).intent.intentName
                calls += name
                if (name == "set_timer") throw IllegalStateException("alarm service down")
                return done(name)
            }
        }
        val runner = ClauseTurnRunner()
        val report = runner.run("boom", clauses(timerClause, torchClause), exec)!!
        assertEquals(listOf("set_timer", "toggle_flashlight_on"), exec.calls)
        assertEquals(ClauseOutcome.Failed("set_timer", "I couldn't do that one. Try asking another way."), report.ran[0])
        assertEquals(setOf("set_timer"), report.failedIntents)
        assertEquals(setOf("toggle_flashlight_on"), report.ranIntents)
        assertNull(runner.run("boom", clauses(timerClause, torchClause), exec))
    }

    @Test
    fun `cancellation thrown by a clause is not swallowed as a failure`() = runTest {
        val exec = ClauseExecutor { throw kotlinx.coroutines.CancellationException("stopped") }
        var caught: Throwable? = null
        try {
            ClauseTurnRunner().run("cancel-throw", clauses(timerClause, torchClause), exec)
        } catch (e: kotlinx.coroutines.CancellationException) {
            caught = e
        }
        assertTrue(caught is kotlinx.coroutines.CancellationException)
    }

    /** #2956: after a permission card, a missing detail or an app launch, the words only the model can answer still reach it. */
    @Test
    fun `a call for help after a stop reaches the model, and later commands are named as not run`() = runTest {
        val help = RouteResult.Clauses.Clause("I've fallen.", RouteResult.FallThrough(input = "I've fallen."))
        val needed = SkillResult.CapabilityRequired(
            capabilityKey = com.kernel.ai.core.permissions.CapabilityKey.WeatherCurrentLocation,
            skillName = "set_timer",
        )
        val stops = listOf(
            ClauseOutcome.NeedsCapability(needed, "set_timer", emptyMap()),
            ClauseOutcome.AskSlot(PendingSlotRequest("set_timer", emptyMap(), SlotSpec("minutes", "How long?"))),
            ClauseOutcome.LeftApp("set_timer", "Opened the timer.", "{}"),
        )
        stops.forEachIndexed { i, stop ->
            val exec = FakeExecutor(mapOf("set_timer" to stop, "toggle_flashlight_on" to done("toggle_flashlight_on")))
            val report = ClauseTurnRunner().run("help-$i", clauses(timerClause, help, torchClause), exec)!!
            assertEquals("I've fallen.", report.handOff?.handOff, "$stop")
            assertEquals(listOf("turn on the torch"), report.notRun, "$stop")
        }
    }

    @Test
    fun `a held action keeps the model out, whatever comes after it`() = runTest {
        val help = RouteResult.FallThrough(input = "I've fallen.", handOff = "I've fallen.")
        val exec = FakeExecutor(mapOf("make_call" to ClauseOutcome.Held("Say yes to make the call.")))
        val report = ClauseTurnRunner().run("held", clauses(callClause, torchClause, handOff = help), exec)!!
        assertNull(report.handOff)
    }

    @Test
    fun `the router's hand-off follows the clauses that ran, and a turn with no clause has only the hand-off`() = runTest {
        val help = RouteResult.FallThrough(input = "I've fallen.", handOff = "I've fallen.")
        val exec = FakeExecutor(mapOf("set_timer" to done("set_timer")))
        assertEquals("I've fallen.", ClauseTurnRunner().run("after", clauses(timerClause, handOff = help), exec)!!.handOff?.handOff)
        val none = RouteResult.Clauses("x", emptyList(), help, listOf("don't save that"))
        assertEquals("I've fallen.", ClauseTurnRunner().run("none", none, exec)!!.handOff?.handOff)
        assertEquals(listOf("set_timer"), exec.calls)
    }

    @Test
    fun `a memory save that only asked a question is not counted as a save`() = runTest {
        val save = RouteResult.Clauses.Clause("remember the recipe", RouteResult.RegexMatch(MatchedIntent("save_memory", emptyMap())))
        val help = RouteResult.FallThrough(input = "I've fallen.", handOff = "I've fallen.")
        val exec = FakeExecutor(mapOf("save_memory" to ClauseOutcome.Answered("save_memory", "Which recipe?")))
        assertTrue(ClauseTurnRunner().run("ask", clauses(save, handOff = help), exec)!!.ranIntents.isEmpty())
    }

    @Test
    fun `a forget clause for the model keeps its refusal of saves in the hand-off`() = runTest {
        val forget = RouteResult.Clauses.Clause(
            "forget the reminder",
            RouteResult.FallThrough("forget the reminder", framedIntents = setOf("save_memory")),
        )
        val exec = FakeExecutor(mapOf("set_timer" to done("set_timer")))
        val hand = ClauseTurnRunner().run("s1", clauses(forget, timerClause), exec)!!.handOff!!
        assertEquals("forget the reminder", hand.handOff)
        assertNull(hand.frame)
        assertEquals(setOf("save_memory"), hand.framedIntents)
    }
}
