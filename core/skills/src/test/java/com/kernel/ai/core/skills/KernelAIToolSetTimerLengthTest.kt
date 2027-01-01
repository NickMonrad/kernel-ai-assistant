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
    private lateinit var toolSet: KernelAIToolSet

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        val runIntentSkill = mockk<Skill>()
        every { runIntentSkill.name } returns "run_intent"
        coEvery { runIntentSkill.execute(capture(calls)) } returns SkillResult.Success("Timer set.")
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
    fun `only the first set_timer of a turn is checked against the message`() = runTest {
        toolSet.resetTurnState(userMessage = "Eggs 6 minutes. Toast timer too")
        toolSet.runIntent("set_timer", """{"duration_minutes":"7"}""")
        toolSet.runIntent("set_timer", """{"duration_minutes":"3"}""")

        assertEquals("360", calls[0].arguments["duration_seconds"])
        assertEquals("3", calls[1].arguments["duration_minutes"])
        assertNull(calls[1].arguments["duration_seconds"])
    }

    @Test
    fun `a corrected timer is a direct reply, not the model's words`() = runTest {
        toolSet.resetTurnState(userMessage = "set a timer for 17")
        toolSet.runIntent("set_timer", """{"duration_minutes":"7"}""")

        assertTrue(toolSet.lastToolWasDirectReply())
    }

    @Test
    fun `the app's confirmation is spoken as it is shown`() {
        val reply = toolSet.directTimerReply(SkillResult.Success("Timer set for 17 minutes.")) as SkillResult.DirectReply

        assertEquals("Timer set for 17 minutes.", reply.content)
        assertEquals(reply.content, reply.spokenSummary)
    }

    @Test
    fun `a timer that matches is not a direct reply`() = runTest {
        toolSet.resetTurnState(userMessage = "set a timer for 17")
        toolSet.runIntent("set_timer", """{"duration_minutes":"17"}""")

        assertFalse(toolSet.lastToolWasDirectReply())
    }

    @Test
    fun `the text call shares the check, for its first set_timer only`() {
        toolSet.resetTurnState(userMessage = "Setus 17 mine timer")
        val first = toolSet.timerArgsFromMessage("set_timer", mapOf("duration_minutes" to "7"))
        assertEquals("1020", first?.get("duration_seconds"))
        assertNull(first?.get("duration_minutes"))
        assertNull(toolSet.timerArgsFromMessage("set_timer", mapOf("duration_minutes" to "7")))
    }

    @Test
    fun `other intents are not changed`() = runTest {
        toolSet.resetTurnState(userMessage = "wake me at 7 tomorrow, 17 minutes early")
        toolSet.runIntent("set_alarm", """{"time":"07:00","day":"tomorrow"}""")

        assertEquals("07:00", calls.single().arguments["time"])
        assertNull(calls.single().arguments["duration_seconds"])
    }
}
