package com.kernel.ai.core.voice.kokoro

import com.kernel.ai.core.voice.VoiceOutputEngine
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2460: a refusal names memory only when memory refused the check, and names speed only for a measured slow run. */
class KokoroCheckMessageTest {
    private val engine = VoiceOutputEngine.AndroidTts

    private fun measured(rtf: Double, memory: String) = KokoroSpeedResult.Measured(
        audioSeconds = 1.0,
        synthesisSeconds = rtf,
        firstChunkSeconds = rtf,
        peakMemoryMb = null,
        runs = listOf(KokoroSpeedResult.Measured.Run(1.0, rtf, rtf)),
        medianRealTimeFactor = rtf,
        memoryDetails = memory,
    )

    @Test
    fun a_memory_refusal_says_not_enough_memory_and_never_that_the_phone_is_slow() {
        val refused = KokoroSpeedResult.Unavailable(KOKORO_LOW_MEMORY_MESSAGE, details = "MemAvailable=1216 MiB", memoryShort = true)

        val decision = decideKokoroAutoCheck(engine, engine, refused)
        val message = decision.result!!.message()

        assertTrue(message.startsWith(KOKORO_LOW_MEMORY_MESSAGE), message)
        assertTrue(message.contains("enough free memory"), message)
        assertFalse(message.contains("fast enough"), message)
        assertFalse(decision.selectKokoro)
    }

    @Test
    fun a_measured_run_over_the_limit_says_it_is_not_fast_enough_and_never_that_memory_is_short() {
        val slow = measured(rtf = 0.9, memory = "MemAvailable=3000 MiB")

        val message = decideKokoroAutoCheck(engine, engine, slow).result!!.message()

        assertTrue(message.startsWith("This phone isn't fast enough for Kokoro"), message)
        assertFalse(message.contains("memory"), message)
    }

    @Test
    fun a_measured_pass_selects_kokoro_with_no_refusal_text() {
        val decision = decideKokoroAutoCheck(engine, engine, measured(rtf = 0.5, memory = "MemAvailable=3000 MiB"))

        assertTrue(decision.selectKokoro)
        assertTrue(decision.result is KokoroAutoCheckResult.Passed)
    }
}
