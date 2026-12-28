package com.kernel.ai.core.skills

import android.util.Log
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #2956: a memory is stored once per turn, on the native tool path and on the text path. Every test uses the chat's order. */
class KernelAIToolSetRepeatSaveTest {

    private val skill: Skill = mockk()
    private val registry: SkillRegistry = mockk()
    private val toolSet = KernelAIToolSet { registry }

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0
        every { skill.name } returns "save_memory"
        every { skill.schema } returns SkillSchema()
        every { registry.get("save_memory") } returns skill
        coEvery { skill.execute(any()) } returns SkillResult.Success("Saved.")
    }

    @AfterEach
    fun tearDown() = unmockkStatic(Log::class)

    /** The clause stored [saved], the gate is built, then resetTurnState runs just before the generation. */
    private fun gateAfter(vararg saved: String): FramedTurnGate {
        val gate = FramedTurnGate(
            IntentContractRegistry(),
            readOnly = false,
            ranIntents = if (saved.isEmpty()) emptySet() else setOf("save_memory"),
            savedMemories = saved.toList(),
            userName = "Kiri",
        )
        toolSet.resetTurnState("Remember my gate code is 7719. I've fallen.")
        return gate
    }

    private fun runs(n: Int) = coVerify(exactly = n) { skill.execute(any()) }

    @Test
    fun `a repeat of the clause save is not stored and leaves no tool result to show instead of the reply`() = runTest {
        val result = toolSet.withFramedTurnGate(gateAfter("my gate code is 7719. I've fallen")) {
            toolSet.saveMemory("Kiri's gate code is 7719")
        }
        assertEquals(FramedTurnGate.ALREADY_SAVED, result["result"])
        assertNull(toolSet.terminalToolName())
        runs(0)
    }

    @Test
    fun `a second fact is stored, and its own repeat is not`() = runTest {
        toolSet.withFramedTurnGate(gateAfter("I'm allergic to nuts")) {
            toolSet.saveMemory("I'm on blood thinners")
            toolSet.saveMemory("Kiri is on blood thinners.")
        }
        runs(1)
    }

    @Test
    fun `a failed save or a clarifying question is not a stored fact`() = runTest {
        for (first in listOf(SkillResult.Failure("save_memory", "Full."), SkillResult.DirectReply("Which recipe?"))) {
            coEvery { skill.execute(any()) } returnsMany listOf(first, SkillResult.Success("Saved."))
            val gate = gateAfter()
            toolSet.withFramedTurnGate(gate) {
                toolSet.saveMemory("the pancakes recipe")
                assertEquals(false, gate.memorySaved, "$first")
                toolSet.saveMemory("the pancakes recipe")
            }
            assertTrue(gate.memorySaved, "$first")
        }
        runs(4)
    }

    @Test
    fun `the text path stores a fact once too, and shares the turn with the native path`() = runTest {
        val gate = gateAfter("my gate code is 7719")
        val executor = SkillExecutor(registry)
        fun call(content: String) = """{"name":"save_memory","arguments":{"content":"$content"}}"""
        val repeat = executor.execute(call("my gate code is 7719"), gate)
        assertTrue(repeat is SkillResult.Success, "$repeat")
        runs(0)
        executor.execute(call("my shed code is 3302"), gate)
        runs(1)
        assertTrue(gate.isRepeatSave("my shed code is 3302"))
    }
}
