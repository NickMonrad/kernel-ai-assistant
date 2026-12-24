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
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** Issue #3053: a model call to create_calendar_event is refused unless the user's turn asked for an event. */
class KernelAIToolSetCalendarRequestTest {

    private lateinit var registry: SkillRegistry
    private lateinit var toolSet: KernelAIToolSet
    private lateinit var runIntentSkill: Skill

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>()) } returns 0
        every { Log.v(any<String>(), any<String>()) } returns 0
        registry = mockk()
        runIntentSkill = mockk()
        every { runIntentSkill.name } returns "run_intent"
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.Success("Added.")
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
    @DisplayName("a statement with a day and time creates nothing and tells the model to answer normally")
    fun statementRefused() = runTest {
        toolSet.resetTurnState(userMessage = "I start a late shift on Mondays at the warehouse.")
        val result = toolSet.runIntent("create_calendar_event", """{"title":"Late shift","date":"next monday","time":"22:00"}""")

        coVerify(exactly = 0) { runIntentSkill.execute(any()) }
        assertEquals(CalendarEventRequest.REFUSAL, result["error"])
        assertFalse(toolSet.actionRanInTurn(), "a refused create is not an action")
        assertFalse(toolSet.lastToolResult().orEmpty().contains("Added"))
    }

    @Test
    @DisplayName("a request for an event still runs the create")
    fun requestRuns() = runTest {
        toolSet.resetTurnState(userMessage = "add dentist on Tuesday at 3 to my calendar")
        val result = toolSet.runIntent("create_calendar_event", """{"title":"Dentist","date":"tuesday","time":"15:00"}""")

        coVerify(exactly = 1) { runIntentSkill.execute(any()) }
        assertFalse(result.containsKey("error"), "result: $result")
    }

    @Test
    @DisplayName("a yes to Jandal's calendar offer in the turn before runs the create")
    fun yesToOfferRuns() = runTest {
        toolSet.resetTurnState(
            userMessage = "yes",
            previousAssistantReply = "Want me to add the dentist to your calendar for Tuesday at 3?",
        )
        toolSet.runIntent("create_calendar_event", """{"title":"Dentist","date":"tuesday","time":"15:00"}""")

        coVerify(exactly = 1) { runIntentSkill.execute(any()) }
    }

    @Test
    @DisplayName("a router hand-off flag lives for its own turn only: the next turn in any chat is gated again")
    fun handOffFlagIsTurnLocal() = runTest {
        // The hand-off turn: confirmed, so the create runs even though the words alone would not ask.
        toolSet.resetTurnState(userMessage = "I start a late shift on Mondays at the warehouse.", calendarRequestConfirmed = true)
        toolSet.runIntent("create_calendar_event", """{"title":"Late shift","date":"monday","time":"22:00"}""")
        coVerify(exactly = 1) { runIntentSkill.execute(any()) }

        // That turn ends early (no generation reset of the flag): the next turn, from any chat, is gated.
        toolSet.resetTurnState(userMessage = "I start a late shift on Mondays at the warehouse.")
        val result = toolSet.runIntent("create_calendar_event", """{"title":"Late shift","date":"monday","time":"22:00"}""")

        coVerify(exactly = 1) { runIntentSkill.execute(any()) }
        assertEquals(CalendarEventRequest.REFUSAL, result["error"])
    }

    @Test
    @DisplayName("a turn with no user message refuses the create (fails closed)")
    fun noUserMessageRefuses() = runTest {
        toolSet.resetTurnState()
        val result = toolSet.runIntent("create_calendar_event", """{"title":"Dentist","date":"tuesday","time":"15:00"}""")

        coVerify(exactly = 0) { runIntentSkill.execute(any()) }
        assertTrue(result["error"] == CalendarEventRequest.REFUSAL)
    }
}
