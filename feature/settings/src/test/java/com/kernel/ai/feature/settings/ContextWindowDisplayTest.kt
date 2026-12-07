package com.kernel.ai.feature.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Context row display for a saved size against this phone's tier cap (#2403). */
class ContextWindowDisplayTest {

    @Test
    fun `saved value within the cap shows as saved with no note`() {
        val display = contextWindowDisplay(saved = 8_000, tierCapTokens = 16_000)
        assertEquals(8_000, display.tokens)
        assertNull(display.cappedNote)
    }

    @Test
    fun `saved value equal to the cap is not reported as capped`() {
        val display = contextWindowDisplay(saved = 16_000, tierCapTokens = 16_000)
        assertEquals(16_000, display.tokens)
        assertNull(display.cappedNote)
    }

    @Test
    fun `saved value above the cap shows the effective size and names the cap`() {
        val display = contextWindowDisplay(saved = 32_000, tierCapTokens = 16_000)
        assertEquals(16_000, display.tokens)
        val note = display.cappedNote
        assertTrue(note != null && note.contains("32000") && note.contains("16000"), "note was: $note")
    }

    @Test
    fun `MID_RANGE and LOW_POWER phones see their own caps`() {
        assertEquals(7_000, contextWindowDisplay(saved = 32_000, tierCapTokens = 7_000).tokens)
        assertEquals(1_000, contextWindowDisplay(saved = 4_000, tierCapTokens = 1_000).tokens)
        assertTrue(contextWindowDisplay(saved = 4_000, tierCapTokens = 1_000).cappedNote != null)
    }

    @Test
    fun `capped note names the size the engine runs at when the cap is a power of 2`() {
        val display = contextWindowDisplay(saved = 32_000, tierCapTokens = 16_384)
        assertEquals(16_000, display.tokens)
        assertEquals("Saved 32000, capped to 16000 on this phone.", display.cappedNote)
    }
}
