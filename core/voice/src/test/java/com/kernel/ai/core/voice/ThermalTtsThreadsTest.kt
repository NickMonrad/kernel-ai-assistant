package com.kernel.ai.core.voice

import com.kernel.ai.core.inference.thermal.ThermalTier
import com.kernel.ai.core.voice.kokoro.KokoroEngine
import com.kernel.ai.core.voice.kokoro.kokoroTtsThreadsFor
import org.junit.jupiter.api.Assertions.assertEquals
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
}
