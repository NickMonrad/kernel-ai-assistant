package com.kernel.ai.core.voice

import com.kernel.ai.core.inference.NATIVE_LOAD_BUDGET_MS
import com.kernel.ai.core.voice.kokoro.KokoroSpeedResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Inflect speed-check decisions (#2494): a pass selects Inflect, a failure or refusal falls back as before. */
class InflectMicroSpeedCheckTest {

    /** A measured run whose real-time factor is [rtf] (synthesis time over audio length). */
    private fun measured(rtf: Double): KokoroSpeedResult.Measured = KokoroSpeedResult.Measured(
        audioSeconds = 10.0,
        synthesisSeconds = 10.0 * rtf,
        firstChunkSeconds = 0.2,
        peakMemoryMb = 1_000L,
    )

    @Test
    fun `a median under the Inflect threshold passes and selects Inflect`() {
        val result = measured(INFLECT_SELECT_MAX_MEDIAN_RTF - 0.1)

        assertTrue(inflectCheckPasses(result))
        assertEquals(
            VoiceOutputEngine.InflectMicroExperimental,
            engineAfterInflectCheck(result, previous = VoiceOutputEngine.SherpaExperimental),
        )
    }

    @Test
    fun `a median exactly at the threshold still passes`() {
        assertTrue(inflectCheckPasses(measured(INFLECT_SELECT_MAX_MEDIAN_RTF)))
    }

    @Test
    fun `a median over the threshold fails and keeps the previous engine`() {
        val result = measured(INFLECT_SELECT_MAX_MEDIAN_RTF + 0.01)

        assertFalse(inflectCheckPasses(result))
        assertEquals(
            VoiceOutputEngine.SherpaExperimental,
            engineAfterInflectCheck(result, previous = VoiceOutputEngine.SherpaExperimental),
        )
    }

    @Test
    fun `a refused check for memory keeps the previous engine`() {
        val refused = KokoroSpeedResult.Unavailable(
            message = inflectLowMemoryMessage(),
            details = "MemAvailable=900 MiB",
            memoryShort = true,
        )

        assertFalse(inflectCheckPasses(refused))
        assertEquals(
            VoiceOutputEngine.AndroidTts,
            engineAfterInflectCheck(refused, previous = VoiceOutputEngine.AndroidTts),
        )
    }

    @Test
    fun `a check that cannot run keeps the previous engine`() {
        val cannotRun = KokoroSpeedResult.Unavailable("Inflect runner is not initialized.")

        assertEquals(
            VoiceOutputEngine.SherpaExperimental,
            engineAfterInflectCheck(cannotRun, previous = VoiceOutputEngine.SherpaExperimental),
        )
    }

    @Test
    fun `refusal copy names Inflect Micro and keeps the Kokoro sentence shape`() {
        assertEquals(
            "This phone isn't fast enough for Inflect Micro; replies would stutter. Staying on Piper.",
            inflectTooSlowMessage("Piper"),
        )
        assertEquals(
            "This phone doesn't have enough free memory for Inflect Micro right now.",
            inflectLowMemoryMessage(),
        )
    }

    @Test
    fun `the check bound covers two cold loads plus margin (#2840)`() {
        assertTrue(INFLECT_CHECK_TIMEOUT_MS > 2 * NATIVE_LOAD_BUDGET_MS)
    }

    @Test
    fun `a timed-out check is recognised and is not a speed verdict (#2840)`() {
        val timedOut = KokoroSpeedResult.Unavailable(INFLECT_CHECK_TIMED_OUT_MESSAGE)

        assertTrue(isInflectCheckTimeout(timedOut))
        assertFalse(isInflectMemoryRefusal(timedOut))
        assertFalse(isInflectCheckTimeout(KokoroSpeedResult.Unavailable(INFLECT_NO_CHAT_MODEL_MESSAGE)))
    }
}
