package com.kernel.ai.core.skills

import android.util.Log
import dagger.Lazy
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** Issue #3347: a model's set_timer call runs for the length the user's own message gives, when the two differ. */
class KernelAIToolSetTimerLengthTest {

    private val calls = mutableListOf<SkillCall>()
    private var result: SkillResult = SkillResult.Success("Timer set.")
    private lateinit var toolSet: KernelAIToolSet

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        val runIntentSkill = mockk<Skill>()
        every { runIntentSkill.name } returns "run_intent"
        coEvery { runIntentSkill.execute(capture(calls)) } answers { result }
        val registry = mockk<SkillRegistry>()
        every { registry.get("run_intent") } returns runIntentSkill
        toolSet = KernelAIToolSet(
            object : Lazy<SkillRegistry> {
                override fun get(): SkillRegistry = registry
            },
        )
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    @Test
    fun `a model's 7 minutes for a message that says 17 runs as 17`() = runTest {
        for (message in listOf("Setus 17 mine timer", "set us a 17 min timer", "set a timer for 17")) {
            calls.clear()
            toolSet.resetTurnState(userMessage = message)
            toolSet.runIntent("set_timer", """{"duration_minutes":"7"}""")

            val arguments = calls.single().arguments
            assertEquals("1020", arguments["duration_seconds"], message)
            assertNull(arguments["duration_minutes"], message)
        }
    }

    @Test
    fun `a model's seconds are corrected too`() = runTest {
        toolSet.resetTurnState(userMessage = "set a 17 min timer")
        toolSet.runIntent("set_timer", """{"duration_seconds":"420"}""")

        assertEquals("1020", calls.single().arguments["duration_seconds"])
    }

    @Test
    fun `a model's call that matches the message is left as it is`() = runTest {
        toolSet.resetTurnState(userMessage = "set a 17 min timer")
        toolSet.runIntent("set_timer", """{"duration_minutes":"17"}""")

        assertEquals("17", calls.single().arguments["duration_minutes"])
        assertNull(calls.single().arguments["duration_seconds"])
    }

    @Test
    fun `a message with a sum, a number that is no length, or two timers leaves the model's call`() = runTest {
        for (message in listOf(
            "set a timer for the 2 pizzas, 12 minutes",
            "timer 2",
            "set a timer for level 5",
            "set a timer until 5pm",
            "an hour and a half timer",
            "5 minutes and 10 minutes timer",
            "set a timer for half of 30 minutes",
        )) {
            calls.clear()
            toolSet.resetTurnState(userMessage = message)
            toolSet.runIntent("set_timer", """{"duration_minutes":"7"}""")

            assertEquals("7", calls.single().arguments["duration_minutes"], message)
            assertNull(calls.single().arguments["duration_seconds"], message)
        }
    }

    @Test
    fun `a follow-up answer with only a number leaves the model's call`() = runTest {
        toolSet.resetTurnState(
            userMessage = "17",
            previousAssistantReply = "How long should the timer be?",
        )
        toolSet.runIntent("set_timer", """{"duration_seconds":"600"}""")

        assertEquals("600", calls.single().arguments["duration_seconds"])
    }

    @Test
    fun `no message leaves the model's call`() = runTest {
        toolSet.runIntent("set_timer", """{"duration_minutes":"7"}""")

        assertEquals("7", calls.single().arguments["duration_minutes"])
    }

    @Test
    fun `only the first set_timer that works is checked against the message`() = runTest {
        toolSet.resetTurnState(userMessage = "6 minute egg timer. Toast timer too")
        toolSet.runIntent("set_timer", """{"duration_minutes":"7"}""")
        toolSet.runIntent("set_timer", """{"duration_minutes":"3"}""")

        assertEquals("360", calls[0].arguments["duration_seconds"])
        assertEquals("3", calls[1].arguments["duration_minutes"])
        assertTrue(toolSet.timerCorrectedInTurn())
    }

    /** The reported case: the first call failed and the second set 7 minutes. */
    @Test
    fun `a set_timer that fails does not use up the check`() = runTest {
        toolSet.resetTurnState(userMessage = "Setus 17 mine timer")
        result = SkillResult.Failure("run_intent", "Could not schedule the timer.")
        toolSet.runIntent("set_timer", """{"duration_minutes":"7"}""")
        assertFalse(toolSet.timerCorrectedInTurn())
        toolSet.runIntent("set_timer", "{}")
        result = SkillResult.Success("Timer set for 17 minutes.")
        toolSet.runIntent("set_timer", """{"duration_minutes":"7"}""")

        assertEquals("1020", calls.last().arguments["duration_seconds"])
        assertTrue(toolSet.timerCorrectedInTurn())
    }

    @Test
    fun `a corrected timer counts as set and is no direct reply`() = runTest {
        toolSet.resetTurnState(userMessage = "set a timer for 17")
        toolSet.runIntent("set_timer", """{"duration_minutes":"7"}""")

        assertTrue(toolSet.clockSetInTurn())
        assertFalse(toolSet.lastToolWasDirectReply())
        assertEquals(listOf("Timer set."), toolSet.actionConfirmationsInTurn())
        assertEquals("Timer set for 17 minutes.", toolSet.withCorrectedTimer("Timer set for 7 minutes."))
    }

    @Test
    fun `a timer that matches leaves the reply, and a new turn forgets the correction`() = runTest {
        toolSet.resetTurnState(userMessage = "set a timer for 17")
        toolSet.runIntent("set_timer", """{"duration_minutes":"17"}""")
        assertEquals("Timer set for 7 minutes.", toolSet.withCorrectedTimer("Timer set for 7 minutes."))

        toolSet.resetTurnState(userMessage = "set a timer for 17")
        toolSet.runIntent("set_timer", """{"duration_minutes":"7"}""")
        toolSet.resetTurnState(userMessage = "thanks")
        assertFalse(toolSet.timerCorrectedInTurn())
    }

    @Test
    fun `the text call shares the check until one works`() {
        toolSet.resetTurnState(userMessage = "Setus 17 mine timer")
        val call = """{"name":"run_intent","arguments":{"intent_name":"set_timer","duration_seconds":"1020"}}"""
        fun args() = toolSet.timerArgsFromMessage("set_timer", mapOf("duration_minutes" to "7"))
        assertEquals(mapOf("duration_seconds" to "1020"), args())
        toolSet.noteKept(call, SkillResult.Failure("run_intent", "no"))
        assertEquals(mapOf("duration_seconds" to "1020"), args())
        toolSet.noteKept(call, SkillResult.Success("Timer set for 17 minutes."))
        assertNull(args())
        assertTrue(toolSet.timerCorrectedInTurn())
    }

    @Test
    fun `other intents are not changed`() = runTest {
        toolSet.resetTurnState(userMessage = "wake me at 7 tomorrow, 17 minutes early")
        toolSet.runIntent("set_alarm", """{"time":"07:00","day":"tomorrow"}""")

        assertEquals("07:00", calls.single().arguments["time"])
        assertNull(calls.single().arguments["duration_seconds"])
    }

    @Test
    fun `clearing the correction forgets it for the reply`() = runTest {
        toolSet.resetTurnState(userMessage = "set a 17 min timer")
        toolSet.runIntent("set_timer", """{"duration_minutes":"7"}""")
        assertTrue(toolSet.timerCorrectedInTurn())

        toolSet.clearTimerCorrection()

        assertFalse(toolSet.timerCorrectedInTurn())
        assertEquals("A reply.", toolSet.withCorrectedTimer("A reply."))
    }

    @Test
    fun `a duration key with no unit is read from the message, and dropped`() = runTest {
        toolSet.resetTurnState(userMessage = "Setus 17 mine timer")
        toolSet.runIntent("set_timer", """{"duration":"17"}""")

        assertEquals("1020", calls.single().arguments["duration_seconds"])
        assertNull(calls.single().arguments["duration"])
        assertEquals("Timer set for 17 minutes.", toolSet.withCorrectedTimer("Timer set for 7 minutes."))
    }

    @Test
    fun `a call with no length at all runs as the message says`() = runTest {
        toolSet.resetTurnState(userMessage = "set us a 17 min timer")
        toolSet.runIntent("set_timer", """{}""")

        assertEquals("1020", calls.single().arguments["duration_seconds"])
        assertEquals("Timer set for 17 minutes.\n\nDone!", toolSet.withCorrectedTimer("Done!"))
    }

    @Test
    fun `a unit key is a guess when the message has a number and no time unit`() = runTest {
        toolSet.resetTurnState(userMessage = "set a timer for 3 eggs")
        toolSet.runIntent("set_timer", """{"minutes":"3"}""")

        assertNull(calls.single().arguments["minutes"])
        assertNull(calls.single().arguments["duration_seconds"])
    }

    @Test
    fun `a unit key is kept for a message that names a unit, with the length it gives`() = runTest {
        toolSet.resetTurnState(userMessage = "set a hundred and twenty minute timer")
        toolSet.runIntent("set_timer", """{"minutes":"120"}""")

        assertEquals("120", calls.single().arguments["minutes"])
    }

    @Test
    fun `unit keys give the length, added up when there are two`() {
        assertEquals("1020", KernelAIToolSet.runIntentArguments("set_timer", mapOf("minutes" to "17"))["duration_seconds"])
        assertEquals("3600", KernelAIToolSet.runIntentArguments("set_timer", mapOf("hours" to "1"))["duration_seconds"])
        assertEquals("90", KernelAIToolSet.runIntentArguments("set_timer", mapOf("seconds" to "90"))["duration_seconds"])
        assertEquals("5400", KernelAIToolSet.runIntentArguments("set_timer", mapOf("hours" to "1", "minutes" to "30"))["duration_seconds"])
        assertEquals("420", KernelAIToolSet.runIntentArguments("set_timer", mapOf("duration_minutes" to "7"))["duration_seconds"])
    }

    @Test
    fun `no unit key, a bad number, or another intent gives no length from the unit keys`() {
        assertNull(KernelAIToolSet.runIntentArguments("set_timer", mapOf("duration" to "17"))["duration_seconds"])
        assertNull(KernelAIToolSet.runIntentArguments("set_timer", mapOf("minutes" to "abc"))["duration_seconds"])
        assertNull(KernelAIToolSet.runIntentArguments("set_alarm", mapOf("minutes" to "17"))["duration_seconds"])
    }
}
