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
import kotlinx.coroutines.test.advanceUntilIdle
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
        val engine: InferenceEngine,
        val foreground: MutableStateFlow<Boolean>,
        val scope: CoroutineScope,
    )

    private fun profile(tier: HardwareTier) = HardwareProfile(
        tier = tier,
        totalRamBytes = 4L * 1024 * 1024 * 1024,
        socManufacturer = "samsung",
        socModel = "Exynos 2100",
        recommendedBackend = BackendType.CPU,
    )

    private fun detector(tier: HardwareTier): HardwareProfileDetector =
        mockk<HardwareProfileDetector>().also { every { it.profile } returns profile(tier) }

    private fun engine(generating: MutableStateFlow<Boolean>): InferenceEngine =
        mockk<InferenceEngine>(relaxed = true).also { every { it.isGenerating } returns generating }

    private fun speech(speaking: MutableStateFlow<Boolean>): SpeechStopCoordinator =
        mockk<SpeechStopCoordinator>(relaxed = true).also { every { it.isSpeaking } returns speaking }

    /**
     * Starts a coordinator on an explicit [StandardTestDispatcher] scope. [backgroundScope] is not
     * usable here: kotlinx-coroutines-test's `advanceUntilIdle()` does not run its jobs.
     */
    private fun TestScope.start(
        tier: HardwareTier,
        generating: MutableStateFlow<Boolean> = MutableStateFlow(false),
        speaking: MutableStateFlow<Boolean> = MutableStateFlow(false),
    ): Handle {
        val engine = engine(generating)
        val coordinator = BackgroundEngineReleaseCoordinator(detector(tier), engine, speech(speaking))
        val foreground = MutableStateFlow(true)
        coordinator.foreground = foreground
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        coordinator.scope = scope
        coordinator.start()
        return Handle(engine, foreground, scope)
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
    fun `LOW_POWER releases the engine a few seconds after the app leaves the foreground`() = runTest {
        val h = start(HardwareTier.LOW_POWER)
        try {
            h.foreground.value = false
            advanceUntilIdle()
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
            advanceUntilIdle()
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
            advanceUntilIdle()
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
            advanceTimeBy(LOW_POWER_BACKGROUND_RELEASE_DELAY_MS - 1_000)
            h.foreground.value = true
            advanceUntilIdle()
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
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
            advanceTimeBy(10_000) // past the delay and several rechecks; still generating
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }

            generating.value = false
            advanceUntilIdle()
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
            advanceTimeBy(10_000)
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }

            speaking.value = false
            advanceUntilIdle()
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
                advanceTimeBy(10_000)
                verify(exactly = 0) { h.engine.releaseForMemoryPressure() }

                every { InferenceGenerationService.isVoiceHandoffPending() } returns false
                advanceUntilIdle()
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
            advanceTimeBy(10_000)
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }

            h.foreground.value = true
            generating.value = false
            advanceUntilIdle()
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
        } finally {
            h.scope.cancel()
        }
    }
}