package com.kernel.ai.core.skills

import dagger.Lazy
import com.kernel.ai.core.skills.natives.UnknownIntentReplies
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

// #2424 — an unknown run_intent name gets a model-facing hint, not a guess and not the user-facing reply.
class KernelAIToolSetUnknownIntentHintTest {

    private lateinit var registry: SkillRegistry
    private lateinit var toolSet: KernelAIToolSet
    private lateinit var runIntent: Skill

    @BeforeEach
    fun setUp() {
        registry = mockk()
        runIntent = mockk()
        every { runIntent.name } returns "run_intent"
        coEvery { runIntent.execute(any()) } returns SkillResult.DirectReply("ok")
        every { registry.get("run_intent") } returns runIntent
        toolSet = KernelAIToolSet(
            object : Lazy<SkillRegistry> {
                override fun get(): SkillRegistry = registry
            },
        )
    }

    @Test
    fun `unknown intent returns the load_skill hint with the closest valid names`() = runTest {
        val result = toolSet.runIntent("toggle_bluetoth", "{}")

        assertEquals("error", result["status"])
        val error = result["error"].orEmpty()
        assertTrue(error.startsWith("unknown intent 'toggle_bluetoth'"), error)
        assertTrue(error.contains("call load_skill(skill_name=\"run_intent\")"), error)
        assertTrue(error.contains("Closest valid names: toggle_bluetooth"), error)
        coVerify(exactly = 0) { runIntent.execute(any()) }
    }

    @Test
    fun `near miss toggle_wifi_hotspot suggests toggle_hotspot first`() {
        val suggestions = KernelAIToolSet.closestRunIntentNames("toggle_wifi_hotspot")

        assertEquals("toggle_hotspot", suggestions.first())
        assertTrue(suggestions.size <= 3)
    }

    @Test
    fun `hotspot hallucinations resolve to toggle_hotspot without a hint`() = runTest {
        listOf("toggle_wifi_hotspot", "toggle_mobile_hotspot", "toggle_system_hotspot").forEach { invented ->
            val call = slot<SkillCall>()
            coEvery { runIntent.execute(capture(call)) } returns SkillResult.DirectReply("hotspot")

            val result = toolSet.runIntent(invented, "{}")

            assertEquals("hotspot", result["result"], invented)
            assertEquals("toggle_hotspot", call.captured.arguments["intent_name"], invented)
        }
    }

    @Test
    fun `valid intent is dispatched unchanged with no hint`() = runTest {
        val call = slot<SkillCall>()
        coEvery { runIntent.execute(capture(call)) } returns SkillResult.DirectReply("Stopwatch is not running")

        val result = toolSet.runIntent("get_stopwatch_status", "{}")

        assertEquals("Stopwatch is not running", result["result"])
        assertEquals("get_stopwatch_status", call.captured.arguments["intent_name"])
        assertFalse(KernelAIToolSet.isUnknownRunIntentName("get_stopwatch_status"))
        // Excluded names are still handled by the handler, so they are not unknown either.
        assertFalse(KernelAIToolSet.isUnknownRunIntentName("get_weather"))
    }

    @Test
    fun `handler aliases and separator variants are not treated as unknown`() = runTest {
        // get_list dispatches to get_list_items through the handler's own alias, so no hint.
        assertFalse(KernelAIToolSet.isUnknownRunIntentName("get_list"))
        assertFalse(KernelAIToolSet.isUnknownRunIntentName("getlistitems"))

        val call = slot<SkillCall>()
        coEvery { runIntent.execute(capture(call)) } returns SkillResult.DirectReply("items")

        assertEquals("items", toolSet.runIntent("get_list", "{}")["result"])
        assertEquals("get_list", call.captured.arguments["intent_name"])
    }

    @Test
    fun `suggestions keep the leading verb so opposite or write actions are never offered`() {
        listOf("stop_timer", "get_volume", "clear_list").forEach { invented ->
            assertTrue(KernelAIToolSet.closestRunIntentNames(invented).isEmpty(), invented)
        }
    }

    @Test
    fun `same-verb near misses still get suggestions`() {
        assertEquals(listOf("toggle_bluetooth"), KernelAIToolSet.closestRunIntentNames("toggle_bluetoth").take(1))
        assertEquals("toggle_hotspot", KernelAIToolSet.closestRunIntentNames("toggle_wifi_hotspot").first())
        assertEquals("send_email", KernelAIToolSet.closestRunIntentNames("send_mail").first())
        assertEquals("cancel_timer", KernelAIToolSet.closestRunIntentNames("cancel_timers").first())
        assertEquals("stop_media", KernelAIToolSet.closestRunIntentNames("stop_music").first())
    }

    @Test
    fun `an invented send_message from a hotspot request gets no misleading suggestion`() = runTest {
        // Seen on LOW_POWER (#2440): "sharing internet" became send_message. It must not suggest send_sms or send_email.
        assertTrue(KernelAIToolSet.closestRunIntentNames("send_message").isEmpty())

        val error = toolSet.runIntent("send_message", "{}")["error"].orEmpty()

        assertEquals("unknown intent 'send_message'; call load_skill(skill_name=\"run_intent\") to see the valid intent names.", error)
    }

    @Test
    fun `a hint leaves the turn as an honest failure with no terminal call`() = runTest {
        toolSet.resetTurnState("turn on the hotspot")

        toolSet.runIntent("unknown_action", "{}")

        assertFalse(toolSet.terminalToolCalledInCurrentAttempt())
        assertTrue(toolSet.terminalToolFailed())
        assertEquals(UnknownIntentReplies.replyFor("unknown_action"), toolSet.terminalToolResult())
    }

    @Test
    fun `a later valid run_intent overwrites the hint failure with success`() = runTest {
        toolSet.resetTurnState("turn on the hotspot")
        toolSet.runIntent("unknown_action", "{}")
        coEvery { runIntent.execute(any()) } returns SkillResult.DirectReply("Stopwatch is not running")

        toolSet.runIntent("get_stopwatch_status", "{}")

        assertTrue(toolSet.terminalToolCalledInCurrentAttempt())
        assertTrue(toolSet.terminalToolSucceeded())
        assertEquals("Stopwatch is not running", toolSet.terminalToolResult())
    }

    @Test
    fun `zero load_skill budget keeps the suggestions and tells the model to use one of them`() = runTest {
        toolSet.resetTurnState("turn on bluetooth")
        toolSet.setLoadSkillToolResultTokenBudget(0) {}

        val error = toolSet.runIntent("toggle_bluetoth", "{}")["error"].orEmpty()

        assertEquals("unknown intent 'toggle_bluetoth'; use one of: toggle_bluetooth.", error)
        assertFalse(error.contains("load_skill"), error)
    }

    @Test
    fun `zero load_skill budget with nothing close says no valid intent matches`() = runTest {
        toolSet.resetTurnState("do something odd")
        toolSet.setLoadSkillToolResultTokenBudget(0) {}

        val error = toolSet.runIntent("unknown_action", "{}")["error"].orEmpty()

        assertEquals("unknown intent 'unknown_action'; no valid intent matches it.", error)
    }

    @Test
    fun `no suggestion list when nothing is close`() = runTest {
        assertTrue(KernelAIToolSet.closestRunIntentNames("unknown_action").isEmpty())

        val result = toolSet.runIntent("unknown_action", "{}")

        val error = result["error"].orEmpty()
        assertTrue(error.startsWith("unknown intent 'unknown_action'"), error)
        assertFalse(error.contains("Closest valid names"), error)
    }

    @Test
    fun `second unknown name in the same turn falls through to the skill`() = runTest {
        toolSet.resetTurnState("turn on the hotspot")
        toolSet.runIntent("unknown_action", "{}")

        val second = toolSet.runIntent("unknown_action", "{}")

        assertEquals("ok", second["result"])
        coVerify(exactly = 1) { runIntent.execute(any()) }
    }

    @Test
    fun `hint is capped to one per turn again after the turn resets`() = runTest {
        toolSet.resetTurnState("first")
        toolSet.runIntent("unknown_action", "{}")
        toolSet.resetTurnState("second")

        val result = toolSet.runIntent("unknown_action", "{}")

        assertTrue(result["error"].orEmpty().startsWith("unknown intent"), result.toString())
    }
}
