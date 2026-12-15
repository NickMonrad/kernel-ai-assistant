package com.kernel.ai.core.voice

import android.os.PowerManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SherpaSpeedGateTest {

    private class Harness(
        var explicit: SherpaPiperVoice? = null,
        var stored: SherpaSpeedGateResult? = null,
        var candidate: SherpaSpeedGateResult? = null,
        val mediumDownloaded: Boolean = true,
        val isRelease: Boolean = false,
        val versionCode: Long = 42L,
        val pack: String = "pack-1",
        val suppressed: Boolean = false,
        val applyDecision: Boolean = true,
        val settleMs: Long = 0L,
    ) {
        val busy = MutableStateFlow(false)
        var thermal = 0
        var measureCalls = 0
        var downloadRequests = 0
        var downloadRecords = 0

        /** Mirrors the preferences read: a record counts only for this version and this pack. */
        fun gate() = SherpaSpeedGate(
            readExplicitVoice = { explicit },
            readDecision = { stored?.takeIf { it.versionCode == versionCode && it.packStamp == pack } },
            saveDecision = { stored = it },
            readCandidate = { candidate?.takeIf { it.versionCode == versionCode && it.packStamp == pack } },
            saveCandidate = { candidate = it },
            versionCode = { versionCode },
            packStamp = { pack },
            mediumDownloaded = { mediumDownloaded },
            isMediumDownloadSuppressed = { suppressed },
            recordMediumDownloadRequested = { downloadRecords++ },
            requestMediumDownload = { downloadRequests++ },
            thermalStatus = { thermal },
            isReleaseBuild = isRelease,
            applyDecision = applyDecision,
            settleMs = settleMs,
        )

        fun measuring(rtfs: List<Double>): suspend (() -> Boolean) -> SpeedGateWarmUp = {
            measureCalls++
            SpeedGateWarmUp.Measured(rtfs)
        }
    }

    @Test
    fun `slow high-voice median picks the medium voice after a second slow measurement`() = runBlocking {
        val harness = Harness()

        harness.gate().measureIfUndecided(harness.busy, harness.measuring(listOf(1.0, 1.4, 0.9)))
        assertNull(harness.stored)
        // A fresh gate reads the persisted candidate, as after a restart.
        harness.gate().measureIfUndecided(harness.busy, harness.measuring(listOf(1.1, 1.3, 1.2)))

        assertEquals(SherpaPiperVoice.JennyDioco, harness.gate().voiceForSpeech())
        assertEquals(1.0, harness.stored?.medianRtf)
        assertNull(harness.candidate)
    }

    @Test
    fun `a slow measurement followed by a fast one holds the fast result and stores nothing`() = runBlocking {
        val harness = Harness()
        val gate = harness.gate()

        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(1.2, 1.2, 1.2)))
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.3, 0.3, 0.3)))

        // Disagreement: the newer fast result replaces the slow candidate; no decision is stored.
        assertNull(harness.stored)
        assertEquals(false, harness.candidate?.slow)
        // Undecided with the medium pack on disk: the medium voice is the safe default.
        assertEquals(SherpaPiperVoice.JennyDioco, gate.voiceForSpeech())
    }

    @Test
    fun `fast then two slow measurements store the slow decision`() = runBlocking {
        val harness = Harness()
        val gate = harness.gate()

        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.3, 0.3, 0.3)))
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(1.2, 1.2, 1.2)))
        assertNull(harness.stored)
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(1.3, 1.3, 1.3)))

        assertEquals(true, harness.stored?.slow)
        assertEquals(1.2, harness.stored?.medianRtf)
        assertEquals(SherpaPiperVoice.JennyDioco, gate.voiceForSpeech())
    }

    @Test
    fun `slow then two fast measurements store the fast decision`() = runBlocking {
        val harness = Harness()
        val gate = harness.gate()

        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(1.2, 1.2, 1.2)))
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.3, 0.3, 0.3)))
        assertNull(harness.stored)
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.4, 0.4, 0.4)))

        assertEquals(false, harness.stored?.slow)
        assertEquals(0.4, harness.stored?.medianRtf)
        assertEquals(SherpaPiperVoice.CoriHigh, gate.voiceForSpeech())
    }

    @Test
    fun `fast high-voice median keeps the high voice`() = runBlocking {
        val harness = Harness()
        val gate = harness.gate()

        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.3, 0.4, 0.35)))
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.3, 0.3, 0.3)))

        assertEquals(SherpaPiperVoice.CoriHigh, gate.voiceForSpeech())
        assertEquals(false, harness.stored?.slow)
    }

    @Test
    fun `median exactly at the threshold is not slow`() = runBlocking {
        val harness = Harness()
        val gate = harness.gate()

        val atThreshold = SHERPA_SLOW_MEDIAN_RTF
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(atThreshold, atThreshold, atThreshold)))
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(atThreshold, atThreshold, atThreshold)))

        assertEquals(SherpaPiperVoice.CoriHigh, gate.voiceForSpeech())
    }

    @Test
    fun `S21 measured slow median defaults to the medium voice`() = runBlocking {
        val harness = Harness()
        val gate = harness.gate()

        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.70, 0.71, 0.73)))
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.71, 0.72, 0.73)))

        assertEquals(true, harness.stored?.slow)
        assertEquals(SherpaPiperVoice.JennyDioco, gate.voiceForSpeech())
    }

    @Test
    fun `S23U clean fast median keeps the high voice`() = runBlocking {
        val harness = Harness()
        val gate = harness.gate()

        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.50, 0.51, 0.51)))
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.50, 0.51, 0.51)))

        assertEquals(false, harness.stored?.slow)
        assertEquals(SherpaPiperVoice.CoriHigh, gate.voiceForSpeech())
    }

    @Test
    fun `explicit user voice wins over a stored slow decision`() {
        val slow = SherpaSpeedGateResult(versionCode = 42L, medianRtf = 0.71, packStamp = "pack-1")

        assertEquals(
            SherpaPiperVoice.CoriHigh,
            sherpaVoiceFor(
                SherpaPiperVoice.CoriHigh, slow, mediumDownloaded = true, isReleaseBuild = false, applyDecision = true,
            ),
        )
        assertEquals(
            SherpaPiperVoice.CoriHigh,
            sherpaVoiceFor(
                SherpaPiperVoice.CoriHigh, null, mediumDownloaded = true, isReleaseBuild = false, applyDecision = true,
            ),
        )
    }

    @Test
    fun `production default applies the decision with slow medium and fast high`() = runBlocking {
        val slowHarness = Harness()
        val slowGate = SherpaSpeedGate(
            readExplicitVoice = { null },
            readDecision = { slowHarness.stored },
            saveDecision = { slowHarness.stored = it },
            readCandidate = { slowHarness.candidate },
            saveCandidate = { slowHarness.candidate = it },
            versionCode = { 42L },
            packStamp = { "pack-1" },
            mediumDownloaded = { true },
            isMediumDownloadSuppressed = { false },
            recordMediumDownloadRequested = {},
            requestMediumDownload = {},
            thermalStatus = { 0 },
            isReleaseBuild = false,
            settleMs = 0L,
        )
        slowGate.measureIfUndecided(slowHarness.busy, slowHarness.measuring(listOf(0.71, 0.71, 0.71)))
        slowGate.measureIfUndecided(slowHarness.busy, slowHarness.measuring(listOf(0.71, 0.71, 0.71)))
        assertEquals(SherpaPiperVoice.JennyDioco, slowGate.voiceForSpeech())

        val fastHarness = Harness()
        val fastGate = SherpaSpeedGate(
            readExplicitVoice = { null },
            readDecision = { fastHarness.stored },
            saveDecision = { fastHarness.stored = it },
            readCandidate = { fastHarness.candidate },
            saveCandidate = { fastHarness.candidate = it },
            versionCode = { 42L },
            packStamp = { "pack-1" },
            mediumDownloaded = { true },
            isMediumDownloadSuppressed = { false },
            recordMediumDownloadRequested = {},
            requestMediumDownload = {},
            thermalStatus = { 0 },
            isReleaseBuild = false,
            settleMs = 0L,
        )
        fastGate.measureIfUndecided(fastHarness.busy, fastHarness.measuring(listOf(0.51, 0.51, 0.51)))
        fastGate.measureIfUndecided(fastHarness.busy, fastHarness.measuring(listOf(0.51, 0.51, 0.51)))
        assertEquals(SherpaPiperVoice.CoriHigh, fastGate.voiceForSpeech())
    }

    @Test
    fun `slow decision with the medium pack missing keeps the high voice`() {
        val slow = SherpaSpeedGateResult(versionCode = 42L, medianRtf = 0.71, packStamp = "pack-1")

        assertEquals(
            SherpaPiperVoice.CoriHigh,
            sherpaVoiceFor(null, slow, mediumDownloaded = false, isReleaseBuild = false, applyDecision = true),
        )
    }

    @Test
    fun `first speech with no stored decision returns at once with medium even while a measurement never returns`() =
        runTest {
            val harness = Harness()
            val gate = harness.gate()
            backgroundScope.launch { gate.measureIfUndecided(harness.busy) { awaitCancellation() } }
            runCurrent()

            // Without the off-path design this call would wait on the measurement and withTimeout would fail the test.
            val voice = withTimeout(1_000L) { gate.voiceForSpeech() }

            assertEquals(SherpaPiperVoice.JennyDioco, voice)
            assertNull(harness.stored)
        }

    @Test
    fun `undecided phone without the medium pack speaks with the high voice`() = runBlocking {
        val harness = Harness(mediumDownloaded = false)

        assertEquals(SherpaPiperVoice.CoriHigh, harness.gate().voiceForSpeech())
    }

    @Test
    fun `a measurement that later stores fast switches the next reply to the high voice`() = runBlocking {
        val harness = Harness()
        val gate = harness.gate()
        assertEquals(SherpaPiperVoice.JennyDioco, gate.voiceForSpeech())

        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.3, 0.3, 0.3)))
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.4, 0.4, 0.4)))

        assertEquals(SherpaPiperVoice.CoriHigh, gate.voiceForSpeech())
    }

    @Test
    fun `shadow mode keeps the high voice for an undecided phone with the medium pack on disk`() = runBlocking {
        val harness = Harness(applyDecision = false)

        assertEquals(SherpaPiperVoice.CoriHigh, harness.gate().voiceForSpeech())
    }

    @Test
    fun `shadow mode measures and stores a slow decision but keeps the high voice and never requests the medium pack`() =
        runBlocking {
            val harness = Harness(mediumDownloaded = false, applyDecision = false)
            val gate = harness.gate()

            gate.measureIfUndecided(harness.busy, harness.measuring(listOf(1.2, 1.2, 1.2)))
            gate.measureIfUndecided(harness.busy, harness.measuring(listOf(1.2, 1.2, 1.2)))

            assertTrue(harness.stored?.slow == true)
            assertEquals(SherpaPiperVoice.CoriHigh, gate.voiceForSpeech())
            assertEquals(0, harness.downloadRequests)
            assertEquals(0, harness.downloadRecords)
        }

    @Test
    fun `explicit user choice wins over a slow measurement and is never measured`() = runBlocking {
        val harness = Harness(explicit = SherpaPiperVoice.CoriHigh)
        val gate = harness.gate()

        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(2.0, 2.0, 2.0)))

        assertEquals(SherpaPiperVoice.CoriHigh, gate.voiceForSpeech())
        assertEquals(0, harness.measureCalls)
    }

    @Test
    fun `explicit medium choice is kept on a fast device`() = runBlocking {
        val harness = Harness(explicit = SherpaPiperVoice.JennyDioco)
        val gate = harness.gate()

        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.2, 0.2, 0.2)))

        assertEquals(SherpaPiperVoice.JennyDioco, gate.voiceForSpeech())
    }

    @Test
    fun `stored decision is reused without measuring again`() = runBlocking {
        val harness = Harness()
        val gate = harness.gate()

        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.1, 0.1, 0.1)))
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.2, 0.2, 0.2)))
        // The fast decision is stored; a later slow reading is not measured again.
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(1.5, 1.5, 1.5)))

        assertEquals(2, harness.measureCalls)
        assertEquals(SherpaPiperVoice.CoriHigh, gate.voiceForSpeech())
    }

    @Test
    fun `decision from an earlier app version is measured again`() = runBlocking {
        val harness = Harness(stored = SherpaSpeedGateResult(versionCode = 41L, medianRtf = 2.0, packStamp = "pack-1"))
        val gate = harness.gate()

        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.3, 0.3, 0.3)))
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.3, 0.3, 0.3)))

        assertEquals(2, harness.measureCalls)
        assertEquals(SherpaPiperVoice.CoriHigh, gate.voiceForSpeech())
        assertEquals(42L, harness.stored?.versionCode)
    }

    @Test
    fun `decision for a changed high voice pack is measured again`() = runBlocking {
        val harness = Harness(
            stored = SherpaSpeedGateResult(versionCode = 42L, medianRtf = 2.0, packStamp = "old-pack"),
            pack = "new-pack",
        )
        val gate = harness.gate()

        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.3, 0.3, 0.3)))
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.3, 0.3, 0.3)))

        assertEquals(2, harness.measureCalls)
        assertEquals("new-pack", harness.stored?.packStamp)
        assertEquals(SherpaPiperVoice.CoriHigh, gate.voiceForSpeech())
    }

    @Test
    fun `slow device keeps the high voice until the medium pack is on disk and requests it once`() = runBlocking {
        val harness = Harness(mediumDownloaded = false)
        val gate = harness.gate()

        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(1.2, 1.2, 1.2)))
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(1.2, 1.2, 1.2)))
        val first = gate.voiceForSpeech()
        val second = gate.voiceForSpeech()

        assertEquals(SherpaPiperVoice.CoriHigh, first)
        assertEquals(SherpaPiperVoice.CoriHigh, second)
        assertEquals(1, harness.downloadRequests)
        assertEquals(1, harness.downloadRecords)
    }

    @Test
    fun `a medium pack the user removed is not requested again`() = runBlocking {
        val harness = Harness(mediumDownloaded = false, suppressed = true)
        val gate = harness.gate()
        harness.stored = SherpaSpeedGateResult(versionCode = 42L, medianRtf = 1.2, packStamp = "pack-1")

        assertEquals(SherpaPiperVoice.CoriHigh, gate.voiceForSpeech())
        assertEquals(0, harness.downloadRequests)
        assertEquals(0, harness.downloadRecords)
    }

    @Test
    fun `release build measures and selects Jenny on a slow decision when its pack is on disk`() = runBlocking {
        val harness = Harness(isRelease = true, mediumDownloaded = true)
        val gate = harness.gate()

        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(1.2, 1.2, 1.2)))
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(1.2, 1.2, 1.2)))

        assertEquals(2, harness.measureCalls)
        assertEquals(SherpaPiperVoice.JennyDioco, gate.voiceForSpeech())
        assertEquals(0, harness.downloadRequests)
    }

    @Test
    fun `release build with a slow decision and no Jenny pack requests it once and keeps Cori until then`() = runBlocking {
        val harness = Harness(isRelease = true, mediumDownloaded = false)
        val gate = harness.gate()

        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(1.2, 1.2, 1.2)))
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(1.2, 1.2, 1.2)))

        assertEquals(SherpaPiperVoice.CoriHigh, gate.voiceForSpeech())
        assertEquals(1, harness.downloadRequests)
    }

    @Test
    fun `a measurement that never returns is bounded, stores a failure after a second, and is not measured again`() = runTest {
        val harness = Harness()
        val gate = harness.gate()

        // Without a bound this call never returns; withTimeout fails the test at the bound plus slack.
        withTimeout(2 * SHERPA_SPEED_GATE_MEASURE_TIMEOUT_MS + 5_000L) {
            gate.measureIfUndecided(harness.busy) { awaitCancellation() }
            gate.measureIfUndecided(harness.busy) { awaitCancellation() }
        }

        assertTrue(harness.stored?.slow == true)
        assertNull(harness.stored?.medianRtf)
        assertEquals(SherpaPiperVoice.JennyDioco, gate.voiceForSpeech())
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.1)))
        assertEquals(0, harness.measureCalls)
    }

    @Test
    fun `measurement error stores a failure after a second and is not measured again`() = runBlocking {
        val harness = Harness()
        val gate = harness.gate()

        gate.measureIfUndecided(harness.busy) { throw IllegalStateException("synthesis failed") }
        assertNull(harness.stored)
        gate.measureIfUndecided(harness.busy) { throw IllegalStateException("synthesis failed") }

        assertTrue(harness.stored?.slow == true)
        assertEquals(SherpaPiperVoice.JennyDioco, gate.voiceForSpeech())
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.1)))
        assertEquals(0, harness.measureCalls)
    }

    @Test
    fun `not-ready engine stores nothing and is measured again on the next call`() = runBlocking {
        val harness = Harness()
        val gate = harness.gate()

        gate.measureIfUndecided(harness.busy) { SpeedGateWarmUp.NotReady }
        assertNull(harness.stored)
        assertNull(harness.candidate)
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(1.3, 1.3, 1.3)))
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(1.3, 1.3, 1.3)))

        assertEquals(SherpaPiperVoice.JennyDioco, gate.voiceForSpeech())
        assertEquals(2, harness.measureCalls)
    }

    @Test
    fun `a warm-up that starts while busy waits for idle before it measures`() = runBlocking {
        val harness = Harness()
        val gate = harness.gate()
        harness.busy.value = true

        val job = launch { gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.3, 0.3, 0.3))) }
        yield()
        assertEquals(0, harness.measureCalls)

        harness.busy.value = false
        job.join()

        assertEquals(1, harness.measureCalls)
        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.4, 0.4, 0.4)))
        assertEquals(2, harness.measureCalls)
        assertEquals(SherpaPiperVoice.CoriHigh, gate.voiceForSpeech())
    }

    @Test
    fun `a measurement waits for busy to stay false for the whole settle window`() = runTest {
        val harness = Harness(settleMs = 1_000L)
        val gate = harness.gate()
        harness.busy.value = true

        val job = launch { gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.3))) }
        runCurrent()
        harness.busy.value = false
        advanceTimeBy(900L)
        runCurrent()
        harness.busy.value = true
        advanceTimeBy(200L)
        runCurrent()
        harness.busy.value = false
        advanceTimeBy(999L)
        runCurrent()
        assertEquals(0, harness.measureCalls)

        advanceTimeBy(2L)
        job.join()

        assertEquals(1, harness.measureCalls)
    }

    @Test
    fun `a hot device is not measured and stores nothing`() = runBlocking {
        val harness = Harness().apply { thermal = PowerManager.THERMAL_STATUS_MODERATE }

        harness.gate().measureIfUndecided(harness.busy, harness.measuring(listOf(0.3, 0.3, 0.3)))

        assertEquals(0, harness.measureCalls)
        assertNull(harness.stored)
    }

    @Test
    fun `a reply that starts during the warm-up discards its result and stores nothing`() = runBlocking {
        val harness = Harness()
        val gate = harness.gate()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val measurement = async {
            gate.measureIfUndecided(harness.busy) {
                started.complete(Unit)
                release.await()
                SpeedGateWarmUp.Measured(listOf(2.0, 2.0, 2.0))
            }
        }
        started.await()
        harness.busy.value = true
        release.complete(Unit)

        assertNull(measurement.await())
        assertNull(harness.stored)
        assertNull(harness.candidate)
    }

    @Test
    fun `a contended warm-up sees shouldContinue turn false and stops after three discards per process`() = runTest {
        val harness = Harness()
        val gate = harness.gate()
        val seen = mutableListOf<() -> Boolean>()

        repeat(3) {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val measurement = async {
                gate.measureIfUndecided(harness.busy) { shouldContinue ->
                    seen += shouldContinue
                    started.complete(Unit)
                    release.await()
                    if (shouldContinue()) SpeedGateWarmUp.Measured(listOf(0.3)) else SpeedGateWarmUp.NotReady
                }
            }
            started.await()
            harness.busy.value = true
            runCurrent()
            assertFalse(seen.last()())
            release.complete(Unit)
            assertNull(measurement.await())
            harness.busy.value = false
            runCurrent()
        }

        assertNull(gate.measureIfUndecided(harness.busy) { seen += it; SpeedGateWarmUp.Measured(listOf(0.3)) })
        assertEquals(3, seen.size)
        assertNull(harness.stored)
    }

    @Test
    fun `back-to-back warm-up calls keep the in-flight measurement and still store its decision`() = runBlocking {
        val harness = Harness()
        val gate = harness.gate()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = async {
            gate.measureIfUndecided(harness.busy) {
                started.complete(Unit)
                release.await()
                SpeedGateWarmUp.Measured(listOf(0.3, 0.3, 0.3))
            }
        }
        started.await()
        // The second call is refused while the first runs, and must not cancel it.
        assertNull(gate.measureIfUndecided(harness.busy, harness.measuring(listOf(2.0, 2.0, 2.0))))
        release.complete(Unit)
        first.await()

        // The in-flight fast result is held as a candidate; a decision needs a second agreeing measurement.
        assertEquals(SherpaSpeedGateResult(versionCode = 42L, medianRtf = 0.3, packStamp = "pack-1"), harness.candidate)
        assertNull(harness.stored)
        assertEquals(0, harness.measureCalls)

        gate.measureIfUndecided(harness.busy, harness.measuring(listOf(0.4, 0.4, 0.4)))
        assertEquals(SherpaSpeedGateResult(versionCode = 42L, medianRtf = 0.4, packStamp = "pack-1"), harness.stored)
        assertEquals(SherpaPiperVoice.CoriHigh, gate.voiceForSpeech())
    }

    @Test
    fun `failed decision round-trips with its pack and counts as slow`() {
        val failed = SherpaSpeedGateResult(versionCode = 7L, medianRtf = null, packStamp = "p1")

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
    fun `stored decision round-trips and rejects malformed or legacy values`() {
        val result = SherpaSpeedGateResult(versionCode = 7L, medianRtf = 0.91, packStamp = "p1")

        assertEquals(result, SherpaSpeedGateResult.fromStorage(result.toStorage()))
        assertNull(SherpaSpeedGateResult.fromStorage("versionCode=x;pack=p1;medianRtf=0.5"))
        assertNull(SherpaSpeedGateResult.fromStorage("versionCode=7;pack=p1;medianRtf=-1.0"))
        assertNull(SherpaSpeedGateResult.fromStorage("versionCode=7;medianRtf=0.5"))
        assertNull(SherpaSpeedGateResult.fromStorage(null))
    }
}
