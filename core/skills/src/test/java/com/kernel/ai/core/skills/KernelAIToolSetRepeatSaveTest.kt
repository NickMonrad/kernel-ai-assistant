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
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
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

    private fun gate(saved: List<Pair<String, String>> = emptyList()) = FramedTurnGate(
        mockk<IntentContractRegistry>(relaxed = true),
        handOffText = "x",
        readOnly = false,
        savedThisTurn = saved,
    )

    /** Chat order (H1): the clause saved before the model turn, then the reset runs just before generation. */
    @Test
    fun `a clause save of the same fact is not stored again by the model in the same turn`() = runTest {
        val clauseGate = gate(listOf("save_memory" to "my gate code is 7719"))
        toolSet.resetTurnState("Remember my gate code is 7719. I've fallen.")
        val result = toolSet.withFramedTurnGate(clauseGate) { toolSet.saveMemory("Nick's gate code is 7719") }

        assertEquals(FramedTurnGate.ALREADY_SAVED, result["result"])
        assertNull(toolSet.terminalToolName(), "a repeat is not a terminal failure")
        coVerifyTimes(0)
    }

    @Test
    fun `a repeat in the same generation, with closing punctuation changed, is answered as already saved`() = runTest {
        val turnGate = gate()
        toolSet.resetTurnState("Remember my gate code is 7719.")
        toolSet.withFramedTurnGate(turnGate) {
            toolSet.saveMemory("my gate code is 7719")
            toolSet.saveMemory("My gate code is 7719.")
        }

        coVerifyTimes(1)
        assertFalse(toolSet.terminalToolFailed(), "a repeat is not a terminal failure")
    }

    @Test
    fun `a different fact after a save goes through`() = runTest {
        val turnGate = gate(listOf("save_memory" to "my gate code is 7719"))
        toolSet.resetTurnState("Remember my shed code is 3302.")
        val second = toolSet.withFramedTurnGate(turnGate) { toolSet.saveMemory("my shed code is 3302") }

        assertEquals("✓ Saved.", second["result"])
        coVerifyTimes(1)
    }

    @Test
    fun `a failed save is not recorded, so the same fact can be tried again`() = runTest {
        coEvery { skill.execute(any()) } returnsMany listOf(
            SkillResult.Failure("save_memory", "The memory store is full."),
            SkillResult.Success("✓ Saved."),
        )
        val turnGate = gate()
        toolSet.resetTurnState("Remember my gate code is 7719.")
        val retry = toolSet.withFramedTurnGate(turnGate) {
            toolSet.saveMemory("my gate code is 7719")
            toolSet.saveMemory("my gate code is 7719")
        }

        assertEquals("✓ Saved.", retry["result"])
        coVerifyTimes(2)
    }

    @Test
    fun `a repeated date or to-do is recognised from the gate, not from the tool set`() {
        val turnGate = gate(listOf("save_important_date" to "birthday 4 May"))
        assertTrue(turnGate.isRepeat("save_important_date", "Mum's birthday 4 May"))
        assertFalse(turnGate.isRepeat("add_to_list", "birthday 4 May"))
    }

    private fun coVerifyTimes(n: Int) {
        coVerify(exactly = n) { skill.execute(any()) }
    }
}
