package com.kernel.ai.core.inference.thermal

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Speech-synthesis thread count per thermal tier (#2578). Pure arithmetic, so no device is needed. */
class TtsThreadsTest {
    @Test
    fun `NONE and MODERATE keep the base thread count`() {
        assertEquals(4, ttsThreadsFor(4, ThermalTier.NORMAL))
        assertEquals(4, ttsThreadsFor(4, ThermalTier.MODERATE))
    }

    @Test
    fun `SEVERE and CRITICAL halve the base thread count`() {
        assertEquals(2, ttsThreadsFor(4, ThermalTier.SEVERE))
        assertEquals(2, ttsThreadsFor(4, ThermalTier.CRITICAL))
    }

    @Test
    fun `the reduced count never drops below one thread`() {
        assertEquals(1, ttsThreadsFor(1, ThermalTier.SEVERE))
        assertEquals(1, ttsThreadsFor(1, ThermalTier.CRITICAL))
        assertEquals(1, ttsThreadsFor(2, ThermalTier.SEVERE))
    }
}
