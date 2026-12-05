package com.kernel.ai.core.voice

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SherpaSpeedGateTest {

    private class Harness(
        var explicit: SherpaPiperVoice? = null,
        var stored: SherpaSpeedGateResult? = null,
        val mediumDownloaded: Boolean = true,
        val isRelease: Boolean = false,
        val versionCode: Long = 42L,
    ) {
        var measureCalls = 0
        var downloadRequests = 0

        fun gate() = SherpaSpeedGate(
            readExplicitVoice = { explicit },
            readDecision = { stored?.takeIf { it.versionCode == versionCode } },
            saveDecision = { stored = it },
            versionCode = { versionCode },
            mediumDownloaded = { mediumDownloaded },
            requestMediumDownload = { downloadRequests++ },
            isReleaseBuild = isRelease,
        )

        fun measuring(rtfs: List<Double>): suspend () -> List<Double> = {
            measureCalls++
            rtfs
        }
    }

    @Test
    fun `slow high-voice median picks the medium voice`() = runBlocking {
        val harness = Harness()

        val voice = harness.gate().voiceForSpeech(harness.measuring(listOf(1.0, 1.4, 0.9)))

        assertEquals(SherpaPiperVoice.JennyDioco, voice)
        assertEquals(1.0, harness.stored?.medianRtf)
    }

    @Test
    fun `fast high-voice median keeps the high voice`() = runBlocking {
        val harness = Harness()

        val voice = harness.gate().voiceForSpeech(harness.measuring(listOf(0.3, 0.4, 0.35)))

        assertEquals(SherpaPiperVoice.CoriHigh, voice)
        assertEquals(false, harness.stored?.slow)
    }

    @Test
    fun `median exactly at the threshold is not slow`() = runBlocking {
        val harness = Harness()

        val voice = harness.gate().voiceForSpeech(harness.measuring(listOf(0.8, 0.8, 0.8)))
        assertEquals(SherpaPiperVoice.CoriHigh, voice)
    }

    @Test
    fun `explicit user choice wins over a slow measurement and is never measured`() = runBlocking {
        val harness = Harness(explicit = SherpaPiperVoice.CoriHigh)

        val voice = harness.gate().voiceForSpeech(harness.measuring(listOf(2.0, 2.0, 2.0)))

        assertEquals(SherpaPiperVoice.CoriHigh, voice)
        assertEquals(0, harness.measureCalls)
    }

    @Test
    fun `explicit medium choice is kept on a fast device`() = runBlocking {
        val harness = Harness(explicit = SherpaPiperVoice.JennyDioco)

        val voice = harness.gate().voiceForSpeech(harness.measuring(listOf(0.2, 0.2, 0.2)))

        assertEquals(SherpaPiperVoice.JennyDioco, voice)
    }

    @Test
    fun `stored decision is reused without measuring again`() = runBlocking {
        val harness = Harness()
        val gate = harness.gate()

        gate.voiceForSpeech(harness.measuring(listOf(1.5, 1.5, 1.5)))
        val second = gate.voiceForSpeech(harness.measuring(listOf(0.1, 0.1, 0.1)))

        assertEquals(1, harness.measureCalls)
        assertEquals(SherpaPiperVoice.JennyDioco, second)
    }

    @Test
    fun `decision from an earlier app version is measured again`() = runBlocking {
        val harness = Harness(stored = SherpaSpeedGateResult(versionCode = 41L, medianRtf = 2.0))

        val voice = harness.gate().voiceForSpeech(harness.measuring(listOf(0.3, 0.3, 0.3)))

        assertEquals(1, harness.measureCalls)
        assertEquals(SherpaPiperVoice.CoriHigh, voice)
        assertEquals(42L, harness.stored?.versionCode)
    }

    @Test
    fun `slow device keeps the high voice until the medium pack is on disk and requests it once`() = runBlocking {
        val harness = Harness(mediumDownloaded = false)
        val gate = harness.gate()

        val first = gate.voiceForSpeech(harness.measuring(listOf(1.2, 1.2, 1.2)))
        val second = gate.voiceForSpeech(harness.measuring(listOf(1.2, 1.2, 1.2)))

        assertEquals(SherpaPiperVoice.CoriHigh, first)
        assertEquals(SherpaPiperVoice.CoriHigh, second)
        assertEquals(1, harness.downloadRequests)
    }

    @Test
    fun `release build never defaults to the medium voice that is not release-visible`() = runBlocking {
        val harness = Harness(isRelease = true)

        val voice = harness.gate().voiceForSpeech(harness.measuring(listOf(1.2, 1.2, 1.2)))

        assertEquals(SherpaPiperVoice.CoriHigh, voice)
        assertEquals(0, harness.downloadRequests)
    }

    @Test
    fun `failed measurement stores nothing and measures again on the next reply`() = runBlocking {
        val harness = Harness()
        val gate = harness.gate()

        val first = gate.voiceForSpeech(harness.measuring(emptyList()))
        assertNull(harness.stored)
        val second = gate.voiceForSpeech(harness.measuring(listOf(1.3, 1.3, 1.3)))

        assertEquals(SherpaPiperVoice.CoriHigh, first)
        assertEquals(SherpaPiperVoice.JennyDioco, second)
        assertEquals(2, harness.measureCalls)
    }

    @Test
    fun `a warm-up that never returns is bounded and first speech falls back to the medium voice`() = runTest {
        val harness = Harness()
        val gate = harness.gate()

        // Without a bound this call never returns; withTimeout fails the test at the bound plus slack.
        val first = withTimeout(SHERPA_SPEED_GATE_MEASURE_TIMEOUT_MS + 5_000L) {
            gate.voiceForSpeech { awaitCancellation() }
        }

        assertEquals(SherpaPiperVoice.JennyDioco, first)
        assertTrue(harness.stored?.slow == true)
        val second = gate.voiceForSpeech(harness.measuring(listOf(0.1)))
        assertEquals(SherpaPiperVoice.JennyDioco, second)
        assertEquals(0, harness.measureCalls)
    }

    @Test
    fun `warm-up error stores a failure and falls back to the medium voice without measuring again`() = runBlocking {
        val harness = Harness()
        val gate = harness.gate()

        val first = gate.voiceForSpeech { throw IllegalStateException("synthesis failed") }

        assertEquals(SherpaPiperVoice.JennyDioco, first)
        assertTrue(harness.stored?.slow == true)
        assertEquals(SherpaPiperVoice.JennyDioco, gate.voiceForSpeech(harness.measuring(listOf(0.1))))
        assertEquals(0, harness.measureCalls)
    }

    @Test
    fun `failed decision round-trips and counts as slow`() {
        val failed = SherpaSpeedGateResult(versionCode = 7L, medianRtf = null)

        assertEquals(failed, SherpaSpeedGateResult.fromStorage(failed.toStorage()))
        assertTrue(failed.slow)
    }

    @Test
    fun `median takes the middle value, or the mean of the two middle values`() {
        assertEquals(0.9, sherpaSpeedGateMedian(listOf(1.5, 0.9, 0.2)))
        assertEquals(1.0, sherpaSpeedGateMedian(listOf(0.5, 1.5)))
        assertNull(sherpaSpeedGateMedian(emptyList()))
        assertNull(sherpaSpeedGateMedian(listOf(Double.NaN)))
    }

    @Test
    fun `stored decision round-trips and rejects malformed values`() {
        val result = SherpaSpeedGateResult(versionCode = 7L, medianRtf = 0.91)

        assertEquals(result, SherpaSpeedGateResult.fromStorage(result.toStorage()))
        assertNull(SherpaSpeedGateResult.fromStorage("versionCode=x;medianRtf=0.5"))
        assertNull(SherpaSpeedGateResult.fromStorage("versionCode=7;medianRtf=-1.0"))
        assertNull(SherpaSpeedGateResult.fromStorage(null))
    }
}
