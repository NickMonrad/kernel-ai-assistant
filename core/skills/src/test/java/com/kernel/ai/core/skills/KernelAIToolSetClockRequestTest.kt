package com.kernel.ai.core.skills

import android.util.Log
import dagger.Lazy
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** Issue #3141: a model call that sets an alarm, a timer or a reminder is refused when the user asked for none. */
class KernelAIToolSetClockRequestTest {

    private val visit = "I have a dentist visit on Tuesday at 3. What should I do so I don't forget?"
    private val calls = mutableListOf<SkillCall>()
    private lateinit var runIntentSkill: Skill
    private lateinit var toolSet: KernelAIToolSet

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        runIntentSkill = mockk()
        every { runIntentSkill.name } returns "run_intent"
        coEvery { runIntentSkill.execute(capture(calls)) } returns SkillResult.Success("Alarm set.")
        val registry = mockk<SkillRegistry>()
        every { registry.get("run_intent") } returns runIntentSkill
        toolSet = KernelAIToolSet(
            object : Lazy<SkillRegistry> {
                override fun get(): SkillRegistry = registry
            },
        )
    }

    @AfterEach
    fun tearDown() = unmockkStatic(Log::class)

    @Test
    fun `the message and call of the issue set nothing`() = runTest {
        for ((intent, parameters) in listOf(
            "set_alarm" to """{"time":"15:00"}""",
            "set_timer" to """{"duration_seconds":"600"}""",
            "add_reminder" to """{"item":"dentist","time":"15:00"}""",
        )) {
            toolSet.resetTurnState(userMessage = visit)
            val result = toolSet.runIntent(intent, parameters)

            assertEquals(ClockRequest.REFUSAL, result["error"], intent)
            assertTrue(toolSet.clockCreateRefusedThisTurn(), intent)
            assertFalse(toolSet.calendarCreateRefusedThisTurn(), intent)
            assertFalse(toolSet.actionRanInTurn(), intent)
        }
        coVerify(exactly = 0) { runIntentSkill.execute(any()) }

        toolSet.resetTurnState(userMessage = "wake me at 7")
        assertFalse(toolSet.clockCreateRefusedThisTurn(), "the next turn starts clean")
    }

    @Test
    fun `a request runs, with the day the user named`() = runTest {
        toolSet.resetTurnState(userMessage = "wake me at 7 tomorrow")
        toolSet.runIntent("set_alarm", """{"time":"07:00"}""")

        assertEquals(java.time.LocalDate.now().plusDays(1).toString(), calls.single().arguments["day"])
        assertFalse(toolSet.clockCreateRefusedThisTurn())
    }

    @Test
    fun `a yes to the offer runs for the day of the visit`() = runTest {
        toolSet.resetTurnState(userMessage = "yes", previousUserMessage = visit, previousAssistantReply = ClockRequest.FALLBACK_REPLY)
        toolSet.runIntent("set_alarm", """{"time":"15:00"}""")

        val day = java.time.LocalDate.parse(calls.single().arguments["day"])
        assertEquals(java.time.DayOfWeek.TUESDAY, day.dayOfWeek)
    }

    @Test
    fun `other intents are not touched`() = runTest {
        toolSet.resetTurnState(userMessage = visit)
        toolSet.runIntent("toggle_flashlight_on", "{}")

        coVerify(exactly = 1) { runIntentSkill.execute(any()) }
    }
}
