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
import java.time.DayOfWeek
import java.time.LocalDate

/** Issue #3141: a model call for an alarm, a timer or a reminder runs, or the app holds it and asks. */
class KernelAIToolSetClockRequestTest {

    private val visit = "I have a dentist visit on Tuesday at 3. What should I do so I don't forget?"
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
        coEvery { runIntentSkill.execute(capture(calls)) } returns SkillResult.Success("Set.")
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
    fun `the message and call of the issue are held with a question`() = runTest {
        for ((intent, parameters) in listOf(
            "set_alarm" to """{"time":"15:00"}""",
            "set_timer" to """{"duration_seconds":"600"}""",
            "add_reminder" to """{"item":"dentist","time":"15:00"}""",
        )) {
            toolSet.resetTurnState(userMessage = visit)
            toolSet.runIntent(intent, parameters)

            assertTrue(toolSet.clockStoppedInTurn(), intent)
            assertTrue(toolSet.clockQuestion().startsWith("Want me to set a"), toolSet.clockQuestion())
            val held = toolSet.heldClockCall()!!
            assertEquals(intent, held.intentName)
            assertFalse("intent_name" in held.params)
            if (intent != "set_timer") assertEquals(DayOfWeek.TUESDAY, LocalDate.parse(held.params["day"]).dayOfWeek)
            assertFalse(toolSet.actionRanInTurn(), intent)
        }
        assertEquals(emptyList<SkillCall>(), calls)

        toolSet.resetTurnState(userMessage = "hi")
        assertFalse(toolSet.clockStoppedInTurn(), "the next turn starts clean")
        assertNull(toolSet.heldClockCall())
    }

    @Test
    fun `a second held call is named, and the same call twice is not`() = runTest {
        toolSet.resetTurnState(userMessage = visit)
        toolSet.runIntent("set_alarm", """{"time":"15:00"}""")
        val first = toolSet.clockQuestion()
        toolSet.runIntent("set_alarm", """{"time":"15:00"}""")
        assertEquals(first, toolSet.clockQuestion())
        toolSet.runIntent("set_timer", """{"duration_seconds":"600"}""")

        assertEquals("set_alarm", toolSet.heldClockCall()?.intentName)
        assertEquals("I haven't set a timer for 10 minutes. Ask me again for that one.\n\n$first", toolSet.clockQuestion())
    }

    @Test
    fun `a request runs as the model made it`() = runTest {
        toolSet.resetTurnState(userMessage = "wake me at 7 tomorrow")
        toolSet.runIntent("set_alarm", """{"time":"07:00","day":"tomorrow"}""")

        assertEquals(mapOf("intent_name" to "set_alarm", "time" to "07:00", "day" to "tomorrow"), calls.single().arguments)
        assertFalse(toolSet.clockStoppedInTurn())
    }

    @Test
    fun `a no sets nothing and has no question`() = runTest {
        toolSet.resetTurnState(userMessage = "no thanks")
        toolSet.runIntent("set_alarm", """{"time":"07:00"}""")

        assertTrue(toolSet.clockStoppedInTurn())
        assertEquals("", toolSet.clockQuestion())
        assertNull(toolSet.heldClockCall())
    }

    @Test
    fun `other intents are not touched`() = runTest {
        toolSet.resetTurnState(userMessage = visit)
        toolSet.runIntent("toggle_flashlight_on", "{}")
        assertEquals(1, calls.size)
    }
}
