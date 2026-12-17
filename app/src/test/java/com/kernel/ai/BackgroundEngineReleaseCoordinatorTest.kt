package com.kernel.ai

import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.InferenceGenerationService
import com.kernel.ai.core.inference.hardware.HardwareProfile
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.voice.SpeechStopCoordinator
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BackgroundEngineReleaseCoordinatorTest {

    /** A started coordinator plus the handles a test toggles and verifies. */
    private class Handle(
        val coordinator: BackgroundEngineReleaseCoordinator,
        val engine: InferenceEngine,
        val foreground: MutableStateFlow<Boolean>,
        val ready: MutableStateFlow<Boolean>,
        val generating: MutableStateFlow<Boolean>,
        val held: MutableStateFlow<Boolean>,
        val scope: CoroutineScope,
    )

    private val delayMs = LOW_POWER_BACKGROUND_RELEASE_DELAY_MS

    private fun profile(tier: HardwareTier) = HardwareProfile(
        tier = tier,
        totalRamBytes = 4L * 1024 * 1024 * 1024,
        socManufacturer = "samsung",
        socModel = "Exynos 2100",
        recommendedBackend = BackendType.CPU,
    )

    private fun detector(tier: HardwareTier): HardwareProfileDetector =
        mockk<HardwareProfileDetector>().also { every { it.profile } returns profile(tier) }

    /**
     * Engine fake: a release clears [ready], as the real engine does, so a test can reload it by setting
     * [ready] back to true.
     */
    private fun engine(
        ready: MutableStateFlow<Boolean>,
        generating: MutableStateFlow<Boolean>,
        held: MutableStateFlow<Boolean>,
    ): InferenceEngine =
        mockk<InferenceEngine>(relaxed = true).also {
            every { it.isReady } returns ready
            every { it.isGenerating } returns generating
            every { it.isHeld } returns held // #2692: a multi-call job between its model calls
            every { it.releaseForMemoryPressure() } answers { ready.value = false }
        }

    private fun speech(speaking: MutableStateFlow<Boolean>): SpeechStopCoordinator =
        mockk<SpeechStopCoordinator>(relaxed = true).also { every { it.isSpeaking } returns speaking }

    /**
     * Starts a coordinator on an explicit [StandardTestDispatcher] scope. [backgroundScope] is not
     * usable here: kotlinx-coroutines-test's `advanceUntilIdle()` does not run its jobs. Background states
     * poll the voice handoff forever, so tests in those states advance virtual time explicitly and cancel
     * the scope in `finally`.
     */
    private fun TestScope.start(
        tier: HardwareTier,
        generating: MutableStateFlow<Boolean> = MutableStateFlow(false),
        speaking: MutableStateFlow<Boolean> = MutableStateFlow(false),
        held: MutableStateFlow<Boolean> = MutableStateFlow(false),
    ): Handle {
        val ready = MutableStateFlow(true)
        val engine = engine(ready, generating, held)
        val coordinator = BackgroundEngineReleaseCoordinator(detector(tier), engine, speech(speaking))
        val foreground = MutableStateFlow(true)
        coordinator.foreground = foreground
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        coordinator.scope = scope
        coordinator.start()
        return Handle(coordinator, engine, foreground, ready, generating, held, scope)
    }

    // ── Tier-dependent delay (#2674) ──────────────────────────────────────────

    @Test
    fun `LOW_POWER gets the prompt background release delay`() {
        assertEquals(LOW_POWER_BACKGROUND_RELEASE_DELAY_MS, lowPowerBackgroundReleaseDelayMs(HardwareTier.LOW_POWER))
    }

    @Test
    fun `FLAGSHIP and MID_RANGE keep the memory-pressure path only`() {
        assertNull(lowPowerBackgroundReleaseDelayMs(HardwareTier.FLAGSHIP))
        assertNull(lowPowerBackgroundReleaseDelayMs(HardwareTier.MID_RANGE))
    }

    // ── Guard rule (#2674) ────────────────────────────────────────────────────

    @Test
    fun `each active turn, speech or voice handoff blocks the release`() {
        assertTrue(backgroundReleaseBlocked(isGenerating = true, isSpeaking = false, voiceTurnPending = false))
        assertTrue(backgroundReleaseBlocked(isGenerating = false, isSpeaking = true, voiceTurnPending = false))
        assertTrue(backgroundReleaseBlocked(isGenerating = false, isSpeaking = false, voiceTurnPending = true))
        assertFalse(backgroundReleaseBlocked(isGenerating = false, isSpeaking = false, voiceTurnPending = false))
    }

    // ── Coordinator behaviour (#2674) ─────────────────────────────────────────

    @Test
    fun `not released at delay minus 1 ms, released at delay`() = runTest {
        val h = start(HardwareTier.LOW_POWER)
        try {
            runCurrent()
            h.foreground.value = false
            runCurrent()
            advanceTimeBy(delayMs - 1)
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }

            advanceTimeBy(1)
            runCurrent()
            verify(exactly = 1) { h.engine.releaseForMemoryPressure() }
        } finally {
            h.scope.cancel()
        }
    }

    // ── Multi-call job hold (#2692) ───────────────────────────────────────────

    @Test
    fun `a release requested mid-plan waits until the plan ends, then runs`() = runTest {
        // A meal plan holds the engine across its sequential model calls. The app is backgrounded mid-plan.
        val h = start(HardwareTier.LOW_POWER, held = MutableStateFlow(true))
        try {
            h.foreground.value = false
            advanceTimeBy(2 * delayMs) // bounded: the held job must block the release for the whole window
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }

            h.held.value = false // the plan ends
            runCurrent()
            advanceTimeBy(delayMs - 1)
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }

            advanceTimeBy(1)
            runCurrent()
            verify(exactly = 1) { h.engine.releaseForMemoryPressure() }
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `a hold that starts during the background delay cancels the pending release`() = runTest {
        val h = start(HardwareTier.LOW_POWER)
        try {
            h.foreground.value = false
            advanceTimeBy(delayMs / 2)
            h.held.value = true
            advanceTimeBy(2 * delayMs)
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }

            h.held.value = false
            runCurrent()
            advanceTimeBy(delayMs - 1)
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }

            advanceTimeBy(1)
            runCurrent()
            verify(exactly = 1) { h.engine.releaseForMemoryPressure() }
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `FLAGSHIP does not release on background`() = runTest {
        val h = start(HardwareTier.FLAGSHIP)
        try {
            h.foreground.value = false
            advanceTimeBy(2 * delayMs) // bounded, so a broken gate fails here instead of hanging in advanceUntilIdle
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `MID_RANGE does not release on background`() = runTest {
        val h = start(HardwareTier.MID_RANGE)
        try {
            h.foreground.value = false
            advanceTimeBy(2 * delayMs) // bounded, so a broken gate fails here instead of hanging in advanceUntilIdle
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `returning to the foreground within the delay cancels the release`() = runTest {
        val h = start(HardwareTier.LOW_POWER)
        try {
            h.foreground.value = false
            advanceTimeBy(delayMs - 1_000)
            h.foreground.value = true
            advanceTimeBy(2 * delayMs)
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `foreground return at the delay boundary does not release`() = runTest {
        val h = start(HardwareTier.LOW_POWER)
        try {
            h.foreground.value = false
            runCurrent()
            advanceTimeBy(delayMs)
            // The delay wakeup and the foreground change land at the same virtual instant. The live re-read
            // must still see the foreground and skip the release, whichever runs first.
            h.foreground.value = true
            runCurrent()
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `background to foreground to background releases once, delay after the second change`() = runTest {
        val h = start(HardwareTier.LOW_POWER)
        try {
            h.foreground.value = false
            runCurrent()
            advanceTimeBy(1_000)
            h.foreground.value = true
            runCurrent()
            advanceTimeBy(1_000)
            h.foreground.value = false
            runCurrent()

            advanceTimeBy(delayMs - 1)
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }

            advanceTimeBy(1)
            runCurrent()
            verify(exactly = 1) { h.engine.releaseForMemoryPressure() }
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `engine reloaded while still backgrounded is released again after the delay`() = runTest {
        val h = start(HardwareTier.LOW_POWER)
        try {
            h.foreground.value = false
            runCurrent()
            advanceTimeBy(delayMs)
            runCurrent()
            verify(exactly = 1) { h.engine.releaseForMemoryPressure() }

            // Something reloads the engine while the app stays in the background.
            h.ready.value = true
            runCurrent()
            advanceTimeBy(delayMs)
            runCurrent()
            verify(exactly = 2) { h.engine.releaseForMemoryPressure() }
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `no release while a reply is generating and releases once it ends`() = runTest {
        val generating = MutableStateFlow(true)
        val h = start(HardwareTier.LOW_POWER, generating = generating)
        try {
            h.foreground.value = false
            advanceTimeBy(2 * delayMs) // past the delay and several rechecks; still generating
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }

            generating.value = false
            runCurrent()
            advanceTimeBy(delayMs)
            runCurrent()
            verify(exactly = 1) { h.engine.releaseForMemoryPressure() }
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `no release while a reply is speaking and releases once speech ends`() = runTest {
        val speaking = MutableStateFlow(true)
        val h = start(HardwareTier.LOW_POWER, speaking = speaking)
        try {
            h.foreground.value = false
            advanceTimeBy(2 * delayMs)
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }

            speaking.value = false
            runCurrent()
            advanceTimeBy(delayMs)
            runCurrent()
            verify(exactly = 1) { h.engine.releaseForMemoryPressure() }
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `no release while a voice turn holds the generation service and releases once it ends`() = runTest {
        mockkObject(InferenceGenerationService.Companion)
        try {
            every { InferenceGenerationService.isVoiceHandoffPending() } returns true
            val h = start(HardwareTier.LOW_POWER)
            try {
                h.foreground.value = false
                advanceTimeBy(2 * delayMs)
                verify(exactly = 0) { h.engine.releaseForMemoryPressure() }

                every { InferenceGenerationService.isVoiceHandoffPending() } returns false
                advanceTimeBy(BACKGROUND_RELEASE_RECHECK_MS) // the next handoff poll sees the hold end
                advanceTimeBy(delayMs)
                runCurrent()
                verify(exactly = 1) { h.engine.releaseForMemoryPressure() }
            } finally {
                h.scope.cancel()
            }
        } finally {
            unmockkObject(InferenceGenerationService.Companion)
        }
    }

    @Test
    fun `returning to the foreground while blocked cancels the release`() = runTest {
        val generating = MutableStateFlow(true)
        val h = start(HardwareTier.LOW_POWER, generating = generating)
        try {
            h.foreground.value = false
            advanceTimeBy(2 * delayMs)
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }

            h.foreground.value = true
            generating.value = false
            advanceTimeBy(2 * delayMs)
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `a second start call does not start a second release loop`() = runTest {
        // A fake that does NOT clear ready: a second collector would then also call release at the delay, so
        // exactly one call at the delay proves a single loop. (A fake that clears ready hides a second loop.)
        val h = start(HardwareTier.LOW_POWER)
        every { h.engine.releaseForMemoryPressure() } answers { /* stays ready */ }
        try {
            h.coordinator.start()
            h.foreground.value = false
            runCurrent()
            advanceTimeBy(delayMs)
            runCurrent()
            verify(exactly = 1) { h.engine.releaseForMemoryPressure() }
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `a release that leaves the engine ready is retried until it lands`() = runTest {
        val h = start(HardwareTier.LOW_POWER)
        // The first call is skipped (as when the generation mutex is held): the engine stays ready.
        var calls = 0
        every { h.engine.releaseForMemoryPressure() } answers {
            calls++
            if (calls >= 2) h.ready.value = false
        }
        try {
            h.foreground.value = false
            advanceTimeBy(delayMs)
            runCurrent()
            verify(exactly = 1) { h.engine.releaseForMemoryPressure() }

            advanceTimeBy(BACKGROUND_RELEASE_RECHECK_MS)
            runCurrent()
            verify(exactly = 2) { h.engine.releaseForMemoryPressure() }

            advanceTimeBy(2 * delayMs)
            verify(exactly = 2) { h.engine.releaseForMemoryPressure() } // released: no further attempts
        } finally {
            h.scope.cancel()
        }
    }
}
