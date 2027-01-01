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

    /** The change verb belongs to something else: a car, a bus, a shift. */
    @Test
    fun `a message about moving something else still sets its alarm`() = runTest {
        val messages = listOf(
            "I need to move my car in the morning, set an alarm for 8am",
            "I have to bring Mum to the airport at 5, set my alarm for 4am",
            "I need to change buses at 8, can you set an alarm for 7:50am",
            "I need to update my timesheet, set an alarm for 4pm",
            "I've got to shift house on Saturday, set an alarm for 7am",
            "I have to bring the washing in, set an alarm for 3pm",
            "I need to edit my essay tonight, set an alarm for 7pm",
            "we have to push the boat out early, set an alarm for 5am",
            "I need to reschedule the dentist, set an alarm for 9am",
            "I have to adjust the sprinkler at six, set an alarm for 5:55pm",
            "I want to change the sheets this morning, set an alarm for 10am",
            "I need to move the trampoline before the wind, set an alarm for 6am",
            "my flight got moved to 6am, set an alarm for 4am",
            "they changed my shift, set an alarm for 5am",
            "my shift changes tomorrow, set an alarm for 6am",
            "work moved my start time, so set my alarm for 6am",
            "I have to change trains at Britomart, wake me with an alarm at 7am",
            "I need to bring a plate tomorrow, add an alarm for 9am",
            "I have to push the bins out, put an alarm on for 7am",
            "I need to switch the hot water on, set an alarm for 5pm",
            "can you set an alarm for 8am so I can move my car",
            "set an alarm for 8am, I have to move my car",
            "set an alarm for 6am because I have to shift house",
            "set an alarm for 4am to bring Dad to the airport",
            "set my alarm for 7am, I need to change the cat litter",
            "set an alarm for 3pm to update the spreadsheet",
            "set an alarm for 9am so I can change the bandage",
            "I need to delay dinner so set an alarm for 7pm",
            "I had to postpone my run, set an alarm for 6am",
            "I want to change my routine, please set an alarm for 5:30am",
            "let's change things up and set an alarm for 6am",
            "time to make a change, set an alarm for 6am",
            "I need to change my tyres at 9 and need an alarm set for 8am",
            "I'm moving house tomorrow, set an alarm for 6am",
        )
        // Depending on the time and day of the run, the day check may hold the call and ask. It must never become a move.
        val moved = messages.filter {
            ran(it, "set_alarm", """{"time":"08:00"}""")?.get("intent_name") == "change_alarm" ||
                toolSet.alarmChangeFromMessage("set_alarm", mapOf("time" to "08:00")) != null
        }
        assertEquals(emptyList<String>(), moved)
    }

    @Test
    fun `a message about moving something else still cancels its alarm`() = runTest {
        val messages = listOf(
            "I have to move house tomorrow, so turn off my alarm",
            "my shift got moved so cancel my 6am alarm",
            "they moved my meeting, cancel my 7am alarm",
            "work changed my roster, turn off my 5am alarm",
            "my flight was pushed back, turn off my 4am alarm",
            "I don't need to move the car now, cancel my 8am alarm",
            "I need to change my plans, cancel the alarm",
            "I'm going to postpone the gym, stop my 6am alarm",
            "I had to reschedule the dentist, delete my 9am alarm",
            "Dad will bring the bread, cancel my alarm",
            "I'll shift the trailer tonight, turn off the morning alarm",
            "we moved the barbecue inside, switch off my 5pm alarm",
            "I want to change my sleep pattern, turn off my alarm",
            "turn off my alarm, I need to move to the couch",
            "cancel my 6am alarm, they moved my shift",
            "stop the alarm, I have to change the baby",
        )
        assertEquals(emptyList<String>(), messages.filter { ran(it, "cancel_alarm", """{"time":"06:00"}""")?.get("intent_name") != "cancel_alarm" })
    }

    @Test
    fun `words near an alarm are no request to move it`() {
        val messages = listOf(
            "I need to move my car",
            "change the channel",
            "change buses at 8",
            "move my car to the garage at 8",
            "update my calendar for 8am",
            "bring me my alarm clock",
            "I need to change my car alarm battery",
            "bring the kids in when the alarm goes",
            "did they change the fire alarm code",
            "move the couch away from the alarm panel",
            "push the button to stop the alarm",
            "update the app so the alarm works",
            "switch my 7am alarm off", "switch the alarm on", "shift the bed near the alarm clock",
            "change the song after my alarm goes off",
        )
        assertEquals(emptyList<String>(), messages.filter(AlarmChange::asksForChange))
    }

    @Test
    fun `the alarm itself is what moves, in other words`() {
        val messages = listOf(
            "could you maybe shift the alarm a touch, say 8am", "I reckon we move my alarm to 8am", "maybe shift my 6 a.m. alarm a touch", "change my alarm to wake me at 8", "is it possible to push back my gym alarm to 8am",
            "I slept badly so change my 6am alarm to 8am", "would you mind moving on and change the wake up alarm to 8am",
        )
        assertEquals(emptyList<String>(), messages.filterNot(AlarmChange::asksForChange))
    }

    @Test
    fun `an alarm that nobody asked to move stays`() = runTest {
        assertEquals(null, ran("what's the weather tomorrow", "change_alarm", """{"time":"08:00"}"""))
        assertEquals(null, ran("don't change my alarm to 8am", "change_alarm", """{"time":"08:00"}"""))
        assertTrue(toolSet.clockStoppedInTurn())
    }
}
