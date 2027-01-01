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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3326: in a message that asks for an alarm to move, the model can't leave the user with two alarms or with none. */
class KernelAIToolSetAlarmChangeTest {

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
        coEvery { runIntentSkill.execute(capture(calls)) } answers { SkillResult.Success("Done.") }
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

    private fun ran(message: String, intentName: String, json: String): Map<String, String>? {
        calls.clear()
        toolSet.resetTurnState(userMessage = message)
        toolSet.runIntent(intentName, json)
        return calls.singleOrNull()?.arguments
    }

    @Test
    fun `setting or cancelling becomes moving`() = runTest {
        val message = "Could you maybe shift my 6am alarm a touch, say 8am?"
        assertEquals(mapOf("intent_name" to "change_alarm", "old_time" to "6:00", "time" to "08:00"), ran(message, "set_alarm", """{"time":"08:00"}"""))
        assertEquals(mapOf("intent_name" to "change_alarm", "old_time" to "6:00"), ran(message, "cancel_alarm", """{"time":"06:00"}"""))
        assertEquals("change_alarm", ran(message, "change_alarm", """{"time":"08:00","old_time":"06:00"}""")?.get("intent_name"))
    }

    @Test
    fun `other alarm requests run as they were`() = runTest {
        assertEquals("set_alarm", ran("set another alarm for 8am", "set_alarm", """{"time":"08:00"}""")?.get("intent_name"))
        assertEquals("cancel_alarm", ran("cancel my 6am alarm", "cancel_alarm", """{"time":"06:00"}""")?.get("intent_name"))
    }

    @Test
    fun `an alarm that nobody asked to move stays`() = runTest {
        assertEquals(null, ran("what's the weather tomorrow", "change_alarm", """{"time":"08:00"}"""))
        assertEquals(null, ran("don't change my alarm to 8am", "change_alarm", """{"time":"08:00"}"""))
        assertTrue(toolSet.clockStoppedInTurn())
    }
}
