package com.kernel.ai.core.skills

import android.util.Log
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.permissions.requiredReply
import dagger.Lazy
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #2374 — a missing capability reaches the model as the shared reply text. Calendar keys get a shorter
 * instruction because the app already shows the permission request; every other key keeps requiredReply().
 */
class KernelAIToolSetCapabilityReplyTest {

    private lateinit var registry: SkillRegistry
    private lateinit var toolSet: KernelAIToolSet

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>()) } returns 0
        every { Log.v(any<String>(), any<String>()) } returns 0
        registry = mockk()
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

    private suspend fun replyFor(key: CapabilityKey): String {
        val runIntentSkill = mockk<Skill>()
        every { runIntentSkill.name } returns "run_intent"
        coEvery { runIntentSkill.execute(any()) } returns SkillResult.CapabilityRequired(
            capabilityKey = key,
            skillName = "read_calendar_events",
        )
        every { registry.get("run_intent") } returns runIntentSkill
        toolSet.resetTurnState(userMessage = "what's on today")
        return toolSet.runIntent("read_calendar_events", "{}")["error"].orEmpty()
    }

    @Test
    fun `calendar lookup gets the no-repair-steps instruction`() = runTest {
        assertEquals(CALENDAR_INSTRUCTION, replyFor(CapabilityKey.CalendarLookup))
    }

    @Test
    fun `calendar write gets the no-repair-steps instruction`() = runTest {
        assertEquals(CALENDAR_INSTRUCTION, replyFor(CapabilityKey.CalendarWrite))
    }

    @Test
    fun `non-calendar capability keeps the shared requiredReply text`() = runTest {
        assertEquals(
            CapabilityKey.DoNotDisturbControl.requiredReply(),
            replyFor(CapabilityKey.DoNotDisturbControl),
        )
    }

    private companion object {
        const val CALENDAR_INSTRUCTION =
            "Calendar access is missing; Jandal is asking the user now. Reply in one short sentence with no settings steps."
    }
}
