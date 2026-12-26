package com.kernel.ai.core.skills

import dagger.Lazy
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

// #2581 — the forget intents run only from chat (the user's yes or no). The model cannot reach them through run_intent.
class KernelAIToolSetChatOnlyIntentTest {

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
    fun `run_intent rejects forget_memory and confirm_forget_memory without executing them`() = runTest {
        for (intent in listOf("forget_memory", "confirm_forget_memory", "undo_forget")) {
            val result = toolSet.runIntent(intent, "{}")

            assertEquals("error", result["status"], intent)
            assertTrue(result["error"].orEmpty().contains("runs only from chat"), result["error"])
        }
        coVerify(exactly = 0) { runIntent.execute(any()) }
    }
}
