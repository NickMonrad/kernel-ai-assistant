package com.kernel.ai.core.voice

import com.kernel.ai.core.inference.thermal.ThermalTier
import com.kernel.ai.core.voice.kokoro.KokoroEngine
import com.kernel.ai.core.voice.kokoro.kokoroEngineNeedsBaseReload
import com.kernel.ai.core.voice.kokoro.kokoroSpeedCheckCanMeasure
import com.kernel.ai.core.voice.kokoro.kokoroTtsThreadsFor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Thread count each speech engine loads with, per thermal tier (#2578). The loaders are pure functions of the tier. */
class ThermalTtsThreadsTest {
    @Test
    fun `Kokoro loads with its default thread count at NONE and MODERATE`() {
        assertEquals(KokoroEngine.DEFAULT_THREADS, kokoroTtsThreadsFor(ThermalTier.NORMAL))
        assertEquals(KokoroEngine.DEFAULT_THREADS, kokoroTtsThreadsFor(ThermalTier.MODERATE))
        assertEquals(4, kokoroTtsThreadsFor(ThermalTier.NORMAL))
    }

    @Test
    fun `Kokoro loads with half its threads at SEVERE and CRITICAL`() {
        assertEquals(2, kokoroTtsThreadsFor(ThermalTier.SEVERE))
        assertEquals(2, kokoroTtsThreadsFor(ThermalTier.CRITICAL))
    }

    @Test
    fun `Sherpa Piper loads with four threads at NONE and MODERATE`() {
        assertEquals(PIPER_NUM_THREADS, sherpaTtsThreadsFor(ThermalTier.NORMAL))
        assertEquals(PIPER_NUM_THREADS, sherpaTtsThreadsFor(ThermalTier.MODERATE))
        assertEquals(4, sherpaTtsThreadsFor(ThermalTier.NORMAL))
    }

    @Test
    fun `Sherpa Piper loads with half its threads at SEVERE and CRITICAL`() {
        assertEquals(2, sherpaTtsThreadsFor(ThermalTier.SEVERE))
        assertEquals(2, sherpaTtsThreadsFor(ThermalTier.CRITICAL))
    }

    @Test
    fun `Kokoro speed check measures only where the tier keeps the base thread count (M3)`() {
        assertTrue(kokoroSpeedCheckCanMeasure(ThermalTier.NORMAL))
        assertTrue(kokoroSpeedCheckCanMeasure(ThermalTier.MODERATE))
        assertFalse(kokoroSpeedCheckCanMeasure(ThermalTier.SEVERE))
        assertFalse(kokoroSpeedCheckCanMeasure(ThermalTier.CRITICAL))
    }

    @Test
    fun `a Kokoro engine loaded with reduced threads is reloaded by the speed check (M3)`() {
        assertTrue(kokoroEngineNeedsBaseReload(2))
        assertFalse(kokoroEngineNeedsBaseReload(KokoroEngine.DEFAULT_THREADS))
        assertFalse(kokoroEngineNeedsBaseReload(null))
    }

    @Test
    fun `the Sherpa speed check loads at the base thread count at every tier (M3)`() {
        assertEquals(PIPER_NUM_THREADS, sherpaSpeedCheckTtsThreads())
        assertEquals(4, sherpaSpeedCheckTtsThreads())
    }
}
