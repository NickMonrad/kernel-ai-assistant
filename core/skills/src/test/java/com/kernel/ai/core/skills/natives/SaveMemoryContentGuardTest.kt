package com.kernel.ai.core.skills.natives

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SaveMemoryContentGuardTest {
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
    fun `asks for clarification when the text only points at something`() {
        listOf(
            "Hold that information for me.", "Hold this information for me.", "Hold onto that for me", "hold on to that", "Hang on to this for me",
            "Hang onto it.", "Keep that for me", "Keep it", "keep those", "Please keep this info for me", "Hold on to them for me, please",
        ).forEach { assertEquals("What would you like me to remember?", clarificationPromptForSaveMemory(it.replace(",", ""), "Nick"), it) }
    }

    @Test
    fun `saves a text with real information after hold or keep`() {
        listOf(
            "Hold on to my spare key code 1234 for me", "Hold on to that blue folder until Friday", "Keep that door locked at night",
            "Keep the bins behind the shed", "Keep it under 20 degrees in the wine cupboard", "Hang on to the receipt for the heater",
            "Keep that information: the alarm code is 4821", "Hold that thought: Nick prefers tea",
        ).forEach { assertNull(clarificationPromptForSaveMemory(it, "Nick"), it) }
    }

    @Test
    fun `asks for clarification on blank content`() {
        assertEquals(
            "What would you like me to remember?",
            clarificationPromptForSaveMemory("   ", "Nick"),
        )
    }
}
