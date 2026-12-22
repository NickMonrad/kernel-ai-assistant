package com.kernel.ai.core.skills.natives

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SaveMemoryContentGuardTest {
    @Test
    fun `a leading pronoun with an earlier sentence in the same memory is not unresolved (#2951)`() {
        assertNull(clarificationPromptForSaveMemory("It is only a test fact. My test gate code is 1357", "Nick"))
    }

    @Test
    fun `a single sentence that starts with a pronoun still asks for clarification`() {
        assertEquals(
            "What would you like me to remember?",
            clarificationPromptForSaveMemory("It is only a test fact", "Nick"),
        )
    }

    @Test
    fun `asks for clarification on unresolved anaphora paraphrase`() {
        assertEquals(
            "What would you like me to remember?",
            clarificationPromptForSaveMemory("Nick wants to remember that this is important.", "Nick"),
        )
    }

    @Test
    fun `asks recipe specific clarification for short recipe label`() {
        assertEquals(
            "Do you want me to remember the full recipe, or a specific fact about it?",
            clarificationPromptForSaveMemory("the pancakes recipe", "Nick"),
        )
    }

    @Test
    fun `asks recipe specific clarification for issue 937 repro labels`() {
        // The two garbage saves reported in #937: "Save this recipe to memory" and
        // "Save the pancakes recipe to memory" reached save_memory with these contents.
        assertEquals(
            "Do you want me to remember the full recipe, or a specific fact about it?",
            clarificationPromptForSaveMemory("recipe to memory", "Nick"),
        )
        assertEquals(
            "Do you want me to remember the full recipe, or a specific fact about it?",
            clarificationPromptForSaveMemory("pancakes recipe", "Nick"),
        )
    }

    @Test
    fun `allows concrete personal facts through`() {
        assertNull(clarificationPromptForSaveMemory("Nick prefers dark mode", "Nick"))
    }

    @Test
    fun `asks for clarification on blank content`() {
        assertEquals(
            "What would you like me to remember?",
            clarificationPromptForSaveMemory("   ", "Nick"),
        )
    }
}
