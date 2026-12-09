package com.kernel.ai.feature.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Context row display for a saved size against one model's cap on this phone (#2403). */
class ContextWindowDisplayTest {

    @Test
    fun `saved value below the cap shows as saved with no note`() {
        val display = contextWindowDisplay(value = 4_000, capTokens = 8_000)
        assertEquals(4_000, display.tokens)
        assertNull(display.cappedNote)
    }

    @Test
    fun `saved value equal to the cap is not reported as capped`() {
        assertEquals(7_000, contextWindowDisplay(value = 7_000, capTokens = 7_000).tokens)
        assertNull(contextWindowDisplay(value = 7_000, capTokens = 7_000).cappedNote)
        assertNull(contextWindowDisplay(value = 8_000, capTokens = 8_000).cappedNote)
    }

    @Test
    fun `E-4B on FLAGSHIP shows 7000 and names the cap when saved 32000`() {
        val display = contextWindowDisplay(value = 32_000, capTokens = 7_000)
        assertEquals(7_000, display.tokens)
        assertEquals("Set to 32000, capped to 7000 on this phone.", display.cappedNote)
    }

    @Test
    fun `E-4B saved 8000 from before the per-model cap shows as capped to 7000`() {
        val display = contextWindowDisplay(value = 8_000, capTokens = 7_000)
        assertEquals(7_000, display.tokens)
        assertEquals("Set to 8000, capped to 7000 on this phone.", display.cappedNote)
    }

    @Test
    fun `E-2B on FLAGSHIP shows 8000 and names the cap when saved 32000`() {
        val display = contextWindowDisplay(value = 32_000, capTokens = 8_000)
        assertEquals(8_000, display.tokens)
        assertEquals("Set to 32000, capped to 8000 on this phone.", display.cappedNote)
    }

    @Test
    fun `MID_RANGE and LOW_POWER show their own caps`() {
        assertEquals(7_000, contextWindowDisplay(value = 32_000, capTokens = 7_000).tokens)
        assertEquals(1_000, contextWindowDisplay(value = 4_000, capTokens = 1_000).tokens)
        assertEquals("Set to 4000, capped to 1000 on this phone.", contextWindowDisplay(value = 4_000, capTokens = 1_000).cappedNote)
    }

    @Test
    fun `capped note names the size the engine runs at when the cap is a power of 2`() {
        val display = contextWindowDisplay(value = 32_000, capTokens = 4_096)
        assertEquals(4_000, display.tokens)
        assertEquals("Set to 32000, capped to 4000 on this phone.", display.cappedNote)
    }
}
