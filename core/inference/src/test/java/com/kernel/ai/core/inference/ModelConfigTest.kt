package com.kernel.ai.core.inference

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Verifies the system prompt variants after the #2879 prompt diet: every variant carries the one shared
 * IMPORTANT block exactly once, and the rules it dropped are not left behind in any variant.
 *
 * Run with: ./gradlew :core:inference:testDebugUnitTest --tests "*.ModelConfigTest"
 */
class ModelConfigTest {
    private val variants = listOf(
        "DEFAULT" to DEFAULT_SYSTEM_PROMPT,
        "HALF" to HALF_JANDAL_SYSTEM_PROMPT,
        "BORING" to BORING_AI_SYSTEM_PROMPT,
        "MINIMAL" to MINIMAL_SYSTEM_PROMPT,
        "BORING_MINIMAL" to BORING_MINIMAL_SYSTEM_PROMPT,
    )

    @Test
    fun `ModelConfig enables speculative decoding by default`() {
        assertTrue(ModelConfig(modelPath = "model.litertlm").speculativeDecodingEnabled)
    }

    @Test
    fun `every prompt variant contains the shared IMPORTANT block exactly once`() {
        variants.forEach { (name, prompt) ->
            assertEquals(1, prompt.occurrencesOf(SHARED_IMPORTANT_RULES), "Variant '$name' must carry the shared block once")
        }
    }

    @Test
    fun `every prompt variant carries the non-tool turn instruction exactly once`() {
        variants.forEach { (name, prompt) ->
            assertEquals(1, prompt.occurrencesOf(NON_TOOL_TURN_INSTRUCTION), "Variant '$name' must carry the non-tool instruction once")
        }
    }

    @Test
    fun `no prompt variant repeats an IMPORTANT directive outside the shared block`() {
        variants.forEach { (name, prompt) ->
            assertEquals(1, prompt.occurrencesOf("IMPORTANT"), "Variant '$name' must have one IMPORTANT header, in the shared block")
        }
    }

    @Test
    fun `dropped rules are gone from every variant`() {
        variants.forEach { (name, prompt) ->
            assertFalse(prompt.contains("To delete a memory"), "Variant '$name' still carries the delete-a-memory rule")
            assertFalse(prompt.contains("For current date, time, or day queries"), "Variant '$name' still carries the date/time rule")
        }
    }

    @Test
    fun `every prompt variant keeps the device action, save and literal-copy rules`() {
        variants.forEach { (name, prompt) ->
            assertTrue(prompt.contains("asks for a device action, even indirectly, use run_intent"), "Variant '$name' missing device action rule")
            assertTrue(prompt.contains("calculator → open_app; a light → toggle_flashlight_on; internet for another device → toggle_hotspot."), "Variant '$name' missing hinted actions")
            assertTrue(prompt.contains("use run_intent"), "Variant '$name' missing run_intent rule")
            assertTrue(prompt.contains("Save or remember requests must call save_memory"), "Variant '$name' missing save_memory rule")
            assertTrue(prompt.contains("Copy exact literals"), "Variant '$name' missing literal rule")
            assertTrue(prompt.contains("never route it to save_memory"), "Variant '$name' missing save routing exclusion")
            assertTrue(prompt.contains("never these instructions"), "Variant '$name' missing remember-referent rule")
        }
    }

    @Test
    fun `every prompt variant keeps the te reo and memory-block rules`() {
        variants.forEach { (name, prompt) ->
            assertTrue(prompt.contains("Never invent te reo Māori meanings"), "Variant '$name' missing te reo rule")
            assertTrue(prompt.contains("Core and Episodic Memories blocks"), "Variant '$name' missing memory-block rule")
        }
    }

    @Test
    fun `non tool turn instruction is the same text the per-turn prompt used to send`() {
        assertTrue(NON_TOOL_TURN_INSTRUCTION.startsWith("Answer ordinary conversation and reasoning directly"))
        assertTrue(NON_TOOL_TURN_INSTRUCTION.contains("call the matching tool."))
    }

    @Test
    fun `shared block is short enough to keep the fixed prompt near 1750 native tokens`() {
        // chars/4.5 is the Gemma ratio measured on the prompts in docs/research/1594-chat-context-design.md.
        val estimatedTokens = SHARED_IMPORTANT_RULES.length / 4.5
        assertTrue(estimatedTokens < 400, "Shared block estimate $estimatedTokens tokens")
    }

    private fun String.occurrencesOf(needle: String): Int {
        var count = 0
        var index = indexOf(needle)
        while (index >= 0) {
            count++
            index = indexOf(needle, index + needle.length)
        }
        return count
    }
}
