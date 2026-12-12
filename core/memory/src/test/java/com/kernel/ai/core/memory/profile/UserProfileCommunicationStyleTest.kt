package com.kernel.ai.core.memory.profile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Documents where a communication-style answer from the intro chat (#2530) lands. The parser is not changed here:
 * these tests record the current placement, so a change shows up in this file.
 */
class UserProfileCommunicationStyleTest {

    @Test
    fun `a bare brief and casual answer lands in facts, not rules, under the regex fallback`() {
        // Known gap: the regex pass has no pattern for a bare style answer, so it files the whole line as a fact.
        // The LLM extraction is the path that should put a communication style under rules.
        val parsed = UserProfileParser.parse("Brief and casual, please.")
        assertEquals(emptyList<String>(), parsed.rules)
        assertEquals(listOf("Brief and casual, please"), parsed.facts)
    }

    @Test
    fun `a style answer phrased as a preference becomes a rule`() {
        val parsed = UserProfileParser.parse("I prefer brief and casual answers.")
        assertTrue(parsed.rules.any { it.contains("brief and casual answers") })
    }
}
