package com.kernel.ai.core.skills

import dagger.Lazy
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

// #2463 — after an unknown-intent hint in a turn, open_app Settings must not launch Settings.
class KernelAIToolSetSettingsAfterHintTest {

    private lateinit var registry: SkillRegistry
    private lateinit var toolSet: KernelAIToolSet
    private lateinit var runIntent: Skill

    @BeforeEach
    fun setUp() {
        registry = mockk()
        runIntent = mockk()
        every { runIntent.name } returns "run_intent"
        coEvery { runIntent.execute(any()) } returns SkillResult.DirectReply("Opening app")
        every { registry.get("run_intent") } returns runIntent
        toolSet = KernelAIToolSet(
            object : Lazy<SkillRegistry> {
                override fun get(): SkillRegistry = registry
            },
        )
    }

    @Test
    fun `open_app Settings after an unknown-intent hint in the same turn is refused with an honest reply`() = runTest {
        toolSet.resetTurnState("turn my phone into a wifi spot")
        val hint = toolSet.runIntent("toggle_wifi_hotspot_now", "{}")
        assertEquals("error", hint["status"])

        val result = toolSet.runIntent("open_app", """{"app_name":"Settings"}""")

        assertEquals("error", result["status"])
        assertEquals(KernelAIToolSet.SETTINGS_AFTER_HINT_REPLY, result["error"])
        assertFalse(toolSet.actionRanInTurn())
        assertTrue(toolSet.terminalToolIsNoAction())
        coVerify(exactly = 0) { runIntent.execute(match { it.arguments["intent_name"] == "open_app" }) }
    }

    @Test
    fun `open_app Settings with no prior hint still opens Settings`() = runTest {
        toolSet.resetTurnState("open settings")
        val call = slot<SkillCall>()
        coEvery { runIntent.execute(capture(call)) } returns SkillResult.DirectReply("Opening Settings")

        val result = toolSet.runIntent("open_app", """{"app_name":"Settings"}""")

        assertEquals("Opening Settings", result["result"])
        assertEquals("open_app", call.captured.arguments["intent_name"])
        assertEquals("Settings", call.captured.arguments["app_name"])
    }

    @Test
    fun `open_app for another app after an unknown-intent hint is not blocked`() = runTest {
        toolSet.resetTurnState("play some music")
        toolSet.runIntent("toggle_wifi_hotspot_now", "{}")
        val call = slot<SkillCall>()
        coEvery { runIntent.execute(capture(call)) } returns SkillResult.DirectReply("Opening Spotify")

        val result = toolSet.runIntent("open_app", """{"app_name":"Spotify"}""")

        assertEquals("Opening Spotify", result["result"])
        assertEquals("Spotify", call.captured.arguments["app_name"])
    }

    @Test
    fun `the Settings guard resets on the next turn`() = runTest {
        toolSet.resetTurnState("turn my phone into a wifi spot")
        toolSet.runIntent("toggle_wifi_hotspot_now", "{}")
        assertEquals(KernelAIToolSet.SETTINGS_AFTER_HINT_REPLY,
            toolSet.runIntent("open_app", """{"app_name":"Settings"}""")["error"])

        toolSet.resetTurnState("open settings")
        val call = slot<SkillCall>()
        coEvery { runIntent.execute(capture(call)) } returns SkillResult.DirectReply("Opening Settings")

        val result = toolSet.runIntent("open_app", """{"app_name":"Settings"}""")

        assertNotEquals(KernelAIToolSet.SETTINGS_AFTER_HINT_REPLY, result["error"])
        assertEquals("Opening Settings", result["result"])
        assertEquals("open_app", call.captured.arguments["intent_name"])
    }

    @Test
    fun `Settings targets match the app name, the settings app and the settings package`() {
        listOf(
            "Settings", "settings", " Settings ", "settings app", "Settings app", "com.android.settings",
            "Setting", "android.settings", "settings,", "Settings:", "settingsapp",
        ).forEach { assertTrue(KernelAIToolSet.isSettingsAppTarget(it), it) }
        listOf("Spotify", "Wi-Fi settings", "Bluetooth settings", "", null)
            .forEach { assertFalse(KernelAIToolSet.isSettingsAppTarget(it), it.toString()) }
    }

    @Test
    fun `the Settings guard survives resetAttemptState within the same turn`() = runTest {
        toolSet.resetTurnState("turn my phone into a wifi spot")
        toolSet.runIntent("toggle_wifi_hotspot_now", "{}")
        toolSet.resetAttemptState()

        val result = toolSet.runIntent("open_app", """{"app_name":"Settings"}""")

        assertEquals(KernelAIToolSet.SETTINGS_AFTER_HINT_REPLY, result["error"])
        coVerify(exactly = 0) { runIntent.execute(match { it.arguments["intent_name"] == "open_app" }) }
    }

    @Test
    fun `a refused Settings open is a failed terminal result with the honest reply`() = runTest {
        toolSet.resetTurnState("turn my phone into a wifi spot")
        toolSet.runIntent("toggle_wifi_hotspot_now", "{}")

        toolSet.runIntent("open_app", """{"app_name":"Settings"}""")

        assertTrue(toolSet.terminalToolFailed())
        assertTrue(toolSet.terminalToolIsNoAction())
        assertEquals(KernelAIToolSet.SETTINGS_AFTER_HINT_REPLY, toolSet.terminalToolResult())
    }

    @Test
    fun `an earlier successful action still counts as ran after a hint and a refused Settings open`() = runTest {
        toolSet.resetTurnState("set an alarm for 7 then open settings")
        toolSet.runIntent("set_alarm", "{}")
        assertTrue(toolSet.actionRanInTurn())
        toolSet.runIntent("stopwatch_stats", "{}")

        toolSet.runIntent("open_app", """{"app_name":"Settings"}""")

        assertTrue(toolSet.actionRanInTurn())
    }
}
