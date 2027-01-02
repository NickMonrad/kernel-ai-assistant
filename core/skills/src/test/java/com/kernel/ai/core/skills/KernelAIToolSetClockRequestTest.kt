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

    // #3298
    @Test
    fun `a call without the day of the statement is held, and one for that day runs`() = runTest {
        // Three days from now, so that no clock makes it the next 6 am.
        val later = LocalDate.now().plusDays(3).dayOfWeek
        val message = "We leave on ${later.name.lowercase().replaceFirstChar(Char::uppercase)}. Set an alarm for 6am."
        toolSet.resetTurnState(userMessage = message)
        toolSet.runIntent("set_alarm", """{"time":"06:00"}""")
        assertEquals(emptyList<SkillCall>(), calls)
        assertEquals(later, LocalDate.parse(toolSet.heldClockCall()!!.params["day"]).dayOfWeek)

        toolSet.resetTurnState(userMessage = message)
        toolSet.runIntent("set_alarm", """{"time":"06:00","day":"${later.name.lowercase()}"}""")
        assertEquals("06:00", calls.single().arguments["time"])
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

    // #3157
    @Test
    fun `cancel all runs only for a plain request, and then nothing is cancelled one by one without a name`() = runTest {
        toolSet.resetTurnState(userMessage = "cancel all the alarms I don't use")
        toolSet.beginLocalDiagnosticCapture()
        val result = toolSet.runIntent("cancel_alarm", """{"all":true}""")
        assertTrue(result.getValue("error").startsWith("Nothing was cancelled"), result.toString())
        toolSet.runIntent("cancel_alarm", "{}")
        toolSet.runIntent("cancel_timer", """{"count":2}""")
        toolSet.runIntent("cancel_timer_named", "{}")
        assertEquals(emptyList<SkillCall>(), calls)
        assertTrue(toolSet.finishLocalDiagnosticCapture().calls.all { it.resultType == "Stopped" && it.succeeded == false })
        assertFalse(toolSet.actionRanInTurn())
        assertEquals("I haven't cancelled any alarms. To cancel every alarm, say \"cancel all my alarms\".", toolSet.clockQuestion())
        assertEquals("Enjoy your run.", toolSet.withoutRefusedCancel("I've cancelled your alarms. Enjoy your run.\n\nNothing went.", otherDenial = "Nothing went."))

        toolSet.runIntent("cancel_alarm", """{"label":"work"}""")
        assertEquals("work", calls.single().arguments["label"])
        assertTrue(toolSet.clockQuestion().startsWith("I didn't cancel all your alarms."), toolSet.clockQuestion())
        calls.clear()

        toolSet.resetTurnState(userMessage = "I need you to cancel all my alarms")
        toolSet.runIntent("cancel_alarm", """{"all":"true"}""")
        toolSet.resetTurnState(userMessage = "all of them", previousAssistantReply = "Which alarm should I cancel?")
        toolSet.runIntent("cancel_alarm", """{"all":"true"}""")
        toolSet.resetTurnState(userMessage = "cancel my alarm")
        toolSet.runIntent("cancel_alarm", "{}")
        assertEquals(3, calls.size, "a new turn starts clean")
        assertFalse(toolSet.clockStoppedInTurn())
    }

    // #3157
    @Test
    fun `a cancel of one is refused when the user limited all, and without a name when the user asked for all`() = runTest {
        for (message in listOf("cancel all my alarms except the gym one", "Cancel all my alarms. Keep the gym one.")) {
            for (args in listOf("{}", """{"label":"gym"}""", """{"time":"07:00"}""")) {
                toolSet.resetTurnState(userMessage = message)
                toolSet.runIntent("cancel_alarm", args)
                assertTrue(toolSet.clockQuestion().startsWith("I haven't cancelled any alarms."), "$message $args")
            }
        }
        toolSet.resetTurnState(userMessage = "cancel all my work alarms")
        toolSet.runIntent("cancel_alarm", "{}")
        assertEquals(emptyList<SkillCall>(), calls)

        toolSet.runIntent("cancel_alarm", """{"label":"work"}""")
        toolSet.resetTurnState(userMessage = "cancel the gym alarm but keep the 7am one")
        toolSet.runIntent("cancel_alarm", """{"label":"gym"}""")
        assertEquals(listOf("work", "gym"), calls.map { it.arguments["label"] })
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
