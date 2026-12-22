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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #2956 review item 1: a repeat save in a turn is answered to the model only. The terminal result (which the chat shows in
 * place of the reply) is not a failure, and a different fact is still saved.
 */
class KernelAIToolSetRepeatSaveTest {

    private lateinit var registry: SkillRegistry
    private lateinit var toolSet: KernelAIToolSet
    private lateinit var skill: Skill

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0
        registry = mockk()
        skill = mockk()
        every { skill.name } returns "save_memory"
        coEvery { skill.execute(any()) } returns SkillResult.Success("✓ Saved.")
        every { registry.get("save_memory") } returns skill
        toolSet = KernelAIToolSet(object : Lazy<SkillRegistry> { override fun get(): SkillRegistry = registry })
        toolSet.resetTurnState("Remember my gate code is 7719. I've fallen.")
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    @Test
    fun `the same fact again is answered as already saved, with no failed terminal result`() = runTest {
        toolSet.saveMemory("my gate code is 7719")
        val repeat = toolSet.saveMemory("my gate code is 7719")

        assertEquals(FramedTurnGate.ALREADY_SAVED, repeat["result"])
        assertFalse(toolSet.terminalToolFailed(), "the reply the user sees must not be replaced by a tool failure")
        assertTrue(toolSet.terminalToolSucceeded())

        coVerifyOnce()
    }

    @Test
    fun `a save already stored by a clause is answered the same way`() = runTest {
        toolSet.noteTurnSave("save_memory", "my gate code is 7719")
        val repeat = toolSet.saveMemory("My gate code is 7719")

        assertEquals(FramedTurnGate.ALREADY_SAVED, repeat["result"])
        assertFalse(toolSet.terminalToolFailed())
        coVerifyNever()
    }

    @Test
    fun `a different fact after a save goes through`() = runTest {
        toolSet.saveMemory("my gate code is 7719")
        val second = toolSet.saveMemory("my shed code is 3302")

        assertEquals("✓ Saved.", second["result"])
        coVerifyTimes(2)
    }

    @Test
    fun `a failed save is not recorded, so the same fact can be tried again`() = runTest {
        coEvery { skill.execute(any()) } returnsMany listOf(
            SkillResult.Failure("save_memory", "The memory store is full."),
            SkillResult.Success("✓ Saved."),
        )
        toolSet.saveMemory("my gate code is 7719")
        val retry = toolSet.saveMemory("my gate code is 7719")

        assertEquals("✓ Saved.", retry["result"])
        coVerifyTimes(2)
    }

    private fun coVerifyOnce() = coVerifyTimes(1)
    private fun coVerifyNever() = coVerifyTimes(0)
    private fun coVerifyTimes(n: Int) {
        coVerify(exactly = n) { skill.execute(any()) }
    }
}
