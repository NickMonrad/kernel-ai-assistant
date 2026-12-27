package com.kernel.ai

import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.InferenceGenerationService
import com.kernel.ai.core.inference.hardware.HardwareProfile
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.voice.HeldWakeTranscript
import com.kernel.ai.core.voice.SpeechStopCoordinator
import com.kernel.ai.core.voice.WakeOverlayChannel
import com.kernel.ai.core.voice.WakeWordHandoff
import com.kernel.ai.core.voice.voiceSpeedCheckLock
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
        val alarm: BackgroundReleaseAlarm,
        val backend: MutableStateFlow<BackendType?>,
    )

    private val delayMs = LOW_POWER_BACKGROUND_RELEASE_DELAY_MS

    /** Time the coroutine timer did not count: the process was frozen or the CPU slept (#3264). */
    private var cpuSleptMs = 0L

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
        backend: MutableStateFlow<BackendType?>,
    ): InferenceEngine =
        mockk<InferenceEngine>(relaxed = true).also {
            every { it.isReady } returns ready
            every { it.isGenerating } returns generating
            every { it.isHeld } returns held // #2692: a multi-call job between its model calls
            every { it.releaseForMemoryPressure() } answers { ready.value = false }
            every { it.activeBackend } returns backend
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
        val backend = MutableStateFlow<BackendType?>(BackendType.GPU)
        val engine = engine(ready, generating, held, backend)
        val alarm = mockk<BackgroundReleaseAlarm>(relaxed = true)
        val coordinator = BackgroundEngineReleaseCoordinator(detector(tier), engine, speech(speaking), alarm)
        coordinator.elapsedRealtime = { testScheduler.currentTime + cpuSleptMs }
        val foreground = MutableStateFlow(true)
        coordinator.foreground = foreground
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        coordinator.scope = scope
        coordinator.start()
        return Handle(coordinator, engine, foreground, ready, generating, held, scope, alarm, backend)
    }

    // ── Tier-dependent delay (#2674) ──────────────────────────────────────────

    @Test
    fun `LOW_POWER keeps the prompt delay and the other tiers share one longer delay`() {
        assertEquals(10_000L, backgroundReleaseDelayMs(HardwareTier.LOW_POWER))
        assertEquals(60_000L, backgroundReleaseDelayMs(HardwareTier.MID_RANGE))
        assertEquals(60_000L, backgroundReleaseDelayMs(HardwareTier.FLAGSHIP))
    }

    // ── Guard rule (#2674) ────────────────────────────────────────────────────

    @Test
    fun `each active turn, speech or voice handoff blocks the release`() {
        assertTrue(backgroundReleaseBlocked(isGenerating = true, isSpeaking = false, voiceTurnPending = false))
        assertTrue(backgroundReleaseBlocked(isGenerating = false, isSpeaking = true, voiceTurnPending = false))
        assertTrue(backgroundReleaseBlocked(isGenerating = false, isSpeaking = false, voiceTurnPending = true))
        assertTrue(
            backgroundReleaseBlocked(
                isGenerating = false,
                isSpeaking = false,
                voiceTurnPending = false,
                speedCheckRunning = true,
            ),
        )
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

    // ── Every tier (#3264) ────────────────────────────────────────────────────

    /** Runs [block] with a coordinator for each tier that uses [BACKGROUND_RELEASE_DELAY_MS]. */
    private fun onLargerTiers(block: suspend TestScope.(Handle) -> Unit) =
        listOf(HardwareTier.MID_RANGE, HardwareTier.FLAGSHIP).forEach { tier ->
            runTest {
                val h = start(tier)
                try {
                    block(h)
                } finally {
                    h.scope.cancel()
                }
            }
        }

    /** The engine survives the last ms of a full delay that starts now, and is released at its end. */
    private fun TestScope.assertReleasedAfterFullDelay(h: Handle) {
        runCurrent()
        advanceTimeBy(BACKGROUND_RELEASE_DELAY_MS - 1)
        runCurrent()
        verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
        advanceTimeBy(1)
        runCurrent()
        verify(exactly = 1) { h.engine.releaseForMemoryPressure() }
    }

    @Test
    fun `MID_RANGE and FLAGSHIP release after the longer delay`() = onLargerTiers { h ->
        h.foreground.value = false
        assertReleasedAfterFullDelay(h)
    }

    @Test
    fun `MID_RANGE and FLAGSHIP keep the engine when the user is back in time`() = onLargerTiers { h ->
        h.foreground.value = false
        advanceTimeBy(BACKGROUND_RELEASE_DELAY_MS - 1)
        h.foreground.value = true
        advanceTimeBy(3 * BACKGROUND_RELEASE_DELAY_MS)
        verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
        verify { h.alarm.cancel() }
    }

    @Test
    fun `MID_RANGE and FLAGSHIP wait for a reply and start the delay again when it ends`() = onLargerTiers { h ->
        h.generating.value = true
        h.foreground.value = false
        advanceTimeBy(3 * BACKGROUND_RELEASE_DELAY_MS)
        h.generating.value = false
        assertReleasedAfterFullDelay(h)
    }

    @Test
    fun `a model load in the background is not touched and the delay starts when it is ready`() = onLargerTiers { h ->
        h.ready.value = false
        h.foreground.value = false
        advanceTimeBy(3 * BACKGROUND_RELEASE_DELAY_MS)
        h.ready.value = true
        assertReleasedAfterFullDelay(h)
    }

    @Test
    fun `a Hey Jandal capture with no activity on screen blocks the release`() = onLargerTiers { h ->
        h.foreground.value = false
        advanceTimeBy(BACKGROUND_RELEASE_DELAY_MS - 500) // the capture starts between two polls, just before the release
        WakeOverlayChannel.begin()
        try {
            advanceTimeBy(3 * BACKGROUND_RELEASE_DELAY_MS)
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
        } finally {
            WakeOverlayChannel.end()
        }
        advanceTimeBy(BACKGROUND_RELEASE_RECHECK_MS + BACKGROUND_RELEASE_DELAY_MS)
        runCurrent()
        verify(exactly = 1) { h.engine.releaseForMemoryPressure() }
    }

    @Test
    fun `a Hey Jandal transcript held for a tap blocks the release`() = onLargerTiers { h ->
        WakeWordHandoff.hold(HeldWakeTranscript(wakeToken = 1L, text = "question", heldAtMs = 0L))
        try {
            h.foreground.value = false
            advanceTimeBy(3 * BACKGROUND_RELEASE_DELAY_MS)
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
        } finally {
            WakeWordHandoff.dropAll()
        }
    }

    @Test
    fun `a voice speed check blocks the release`() = onLargerTiers { h ->
        voiceSpeedCheckLock.withLock {
            h.foreground.value = false
            advanceTimeBy(3 * BACKGROUND_RELEASE_DELAY_MS)
            verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
        }
        advanceTimeBy(BACKGROUND_RELEASE_RECHECK_MS + BACKGROUND_RELEASE_DELAY_MS)
        runCurrent()
        verify(exactly = 1) { h.engine.releaseForMemoryPressure() }
    }

    @Test
    fun `a blocker the poll never sees delays the release but does not lose it`() = onLargerTiers { h ->
        h.foreground.value = false
        runCurrent()
        // Polls run at whole seconds. The lock is held only around the moment the delay ends, between two polls.
        advanceTimeBy(500)
        h.generating.value = true
        runCurrent()
        h.generating.value = false
        runCurrent() // the delay now ends at 60.5 s
        advanceTimeBy(BACKGROUND_RELEASE_DELAY_MS - 100)
        voiceSpeedCheckLock.withLock {
            advanceTimeBy(200)
            runCurrent()
        }
        verify(exactly = 0) { h.engine.releaseForMemoryPressure() }

        advanceTimeBy(BACKGROUND_RELEASE_DELAY_MS)
        runCurrent()
        verify(exactly = 1) { h.engine.releaseForMemoryPressure() }
    }

    // ── The summary catch-up (#3069) never delays the release (#3264) ─────────

    /** A catch-up as the app runs it: chats of [chatMs], a pause after three. Returns the number of finished chats. */
    private fun TestScope.catchUp(h: Handle, chatMs: Long, finished: MutableList<Long>) = h.scope.launch {
        while (true) {
            h.coordinator.catchUpRunning.value = true
            repeat(3) {
                if (h.coordinator.isReleaseDue || !h.ready.value) return@repeat
                h.generating.value = true
                delay(chatMs)
                h.generating.value = false
                finished += testScheduler.currentTime
            }
            h.coordinator.catchUpRunning.value = false
            delay(20_000L)
        }
    }

    @Test
    fun `leaving with a backlog frees the model on time, after the summary that is running`() = onLargerTiers { h ->
        val left = testScheduler.currentTime
        h.foreground.value = false
        advanceTimeBy(20_000L)
        val finished = mutableListOf<Long>()
        catchUp(h, chatMs = 15_000L, finished)
        // Chats end at 35, 50 and 65 s. The release is due at 60 s, so it comes at 65 s and no fourth chat starts.
        advanceTimeBy(45_000L)
        verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
        assertTrue(h.coordinator.isReleaseDue)
        runCurrent()
        verify(exactly = 1) { h.engine.releaseForMemoryPressure() }
        advanceTimeBy(5 * BACKGROUND_RELEASE_DELAY_MS)
        assertEquals(listOf(35_000L, 50_000L, 65_000L), finished.map { it - left })
    }

    @Test
    fun `in a pause of the catch-up the model is freed at the delay, and with the screen off 10 s earlier`() = onLargerTiers { h ->
        every { h.alarm.isScreenOff() } returns true
        h.foreground.value = false
        advanceTimeBy(20_000L)
        catchUp(h, chatMs = 6_000L, mutableListOf()) // three chats until 38 s, then a pause until 58 s
        advanceTimeBy(BACKGROUND_RELEASE_DELAY_MS - BACKGROUND_RELEASE_SCREEN_OFF_LEAD_MS - 20_000L)
        verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
        runCurrent()
        verify(exactly = 1) { h.engine.releaseForMemoryPressure() }
    }

    @Test
    fun `the alarm stays set while the due release waits for a summary`() = onLargerTiers { h ->
        h.coordinator.catchUpRunning.value = true
        h.generating.value = true
        h.foreground.value = false
        advanceTimeBy(BACKGROUND_RELEASE_DELAY_MS + 25_000L)
        verify(exactly = 3) { h.alarm.schedule(BACKGROUND_RELEASE_CLOSE_RECHECK_MS) }
        verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
    }

    @Test
    fun `the user coming back while the release waits for a summary keeps the model, and the catch-up goes on`() = onLargerTiers { h ->
        h.coordinator.catchUpRunning.value = true
        h.generating.value = true
        h.foreground.value = false
        advanceTimeBy(BACKGROUND_RELEASE_DELAY_MS + 5_000L)
        assertTrue(h.coordinator.isReleaseDue)
        h.foreground.value = true
        runCurrent()
        assertFalse(h.coordinator.isReleaseDue)
        h.generating.value = false
        h.coordinator.catchUpRunning.value = false
        advanceTimeBy(5 * BACKGROUND_RELEASE_DELAY_MS)
        verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
    }

    @Test
    fun `a reply that takes over from the catch-up still gets the full delay after it`() = onLargerTiers { h ->
        h.coordinator.catchUpRunning.value = true
        h.generating.value = true
        h.foreground.value = false
        advanceTimeBy(BACKGROUND_RELEASE_DELAY_MS - 5_000L)
        h.coordinator.catchUpRunning.value = false // cancelled by the user's question; the reply generates
        advanceTimeBy(BACKGROUND_RELEASE_DELAY_MS)
        verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
        h.generating.value = false
        assertReleasedAfterFullDelay(h)
    }

    // ── The alarm that thaws a frozen process (#3264) ─────────────────────────

    @Test
    fun `the alarm is set for the delay and releases when the coroutine timer stood still`() = onLargerTiers { h ->
        h.foreground.value = false
        runCurrent()
        verify(exactly = 1) { h.alarm.schedule(BACKGROUND_RELEASE_DELAY_MS) }

        cpuSleptMs = BACKGROUND_RELEASE_DELAY_MS
        val hold = launch { h.coordinator.onAlarm() }
        runCurrent()
        cpuSleptMs = 0L
        verify(exactly = 1) { h.engine.releaseForMemoryPressure() }
        assertTrue(hold.isActive) // the process stays thawed until the native close is done

        h.backend.value = null
        runCurrent()
        assertTrue(hold.isCompleted)
    }

    @Test
    fun `the alarm stays set until the native close is done, however often it is frozen`() = onLargerTiers { h ->
        h.foreground.value = false
        advanceTimeBy(BACKGROUND_RELEASE_DELAY_MS)
        runCurrent()
        verify(exactly = 1) { h.engine.releaseForMemoryPressure() }
        // Set before the release, so there is no moment without an alarm, and again by the wait for the close.
        verifyOrder {
            h.alarm.schedule(BACKGROUND_RELEASE_CLOSE_RECHECK_MS)
            h.engine.releaseForMemoryPressure()
        }
        clearMocks(h.alarm, answers = false)

        // Frozen halfway through the close: the alarm thaws the process, holds it, and the next alarm is set already.
        cpuSleptMs = BACKGROUND_RELEASE_CLOSE_RECHECK_MS
        val hold = launch { h.coordinator.onAlarm() }
        runCurrent()
        verify(exactly = 1) { h.alarm.schedule(2 * BACKGROUND_RELEASE_CLOSE_RECHECK_MS) }
        verify(exactly = 0) { h.alarm.cancel() }
        assertTrue(hold.isActive)

        h.backend.value = null
        runCurrent()
        assertTrue(hold.isCompleted)
        verify(exactly = 1) { h.alarm.cancel() }
        clearMocks(h.alarm, answers = false)
        advanceTimeBy(3 * BACKGROUND_RELEASE_DELAY_MS)
        verify(exactly = 0) { h.alarm.schedule(any()) }
        verify(exactly = 1) { h.engine.releaseForMemoryPressure() }
        cpuSleptMs = 0L
    }

    @Test
    fun `the alarm is removed when the user is back during the close, and the reloaded engine is released again`() =
        onLargerTiers { h ->
            h.foreground.value = false
            advanceTimeBy(BACKGROUND_RELEASE_DELAY_MS)
            runCurrent()
            clearMocks(h.alarm, answers = false)

            h.foreground.value = true
            runCurrent()
            verify(exactly = 1) { h.alarm.cancel() }
            h.backend.value = null // the close ends, then the chat loads the model again
            runCurrent()
            h.backend.value = BackendType.GPU
            h.ready.value = true
            advanceTimeBy(3 * BACKGROUND_RELEASE_DELAY_MS)
            verify(exactly = 0) { h.alarm.schedule(any()) }

            h.foreground.value = false
            advanceTimeBy(BACKGROUND_RELEASE_DELAY_MS)
            runCurrent()
            verify(exactly = 2) { h.engine.releaseForMemoryPressure() }
        }

    @Test
    fun `a close that never returns stops setting alarms`() = onLargerTiers { h ->
        h.foreground.value = false
        advanceTimeBy(BACKGROUND_RELEASE_DELAY_MS + (BACKGROUND_RELEASE_CLOSE_ALARMS + 1) * BACKGROUND_RELEASE_DELAY_MS)
        clearMocks(h.alarm, answers = false)
        advanceTimeBy(10 * BACKGROUND_RELEASE_DELAY_MS)
        verify(exactly = 0) { h.alarm.schedule(any()) }
    }

    @Test
    fun `with the screen off the release starts 10 s earlier`() = onLargerTiers { h ->
        every { h.alarm.isScreenOff() } returns true
        h.foreground.value = false
        runCurrent()
        advanceTimeBy(BACKGROUND_RELEASE_DELAY_MS - BACKGROUND_RELEASE_SCREEN_OFF_LEAD_MS - 1)
        verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
        advanceTimeBy(1)
        runCurrent()
        verify(exactly = 1) { h.engine.releaseForMemoryPressure() }
    }

    @Test
    fun `an alarm left over from an earlier wait does not release early`() = onLargerTiers { h ->
        h.foreground.value = false
        runCurrent()
        advanceTimeBy(BACKGROUND_RELEASE_DELAY_MS / 2)
        val hold = launch { h.coordinator.onAlarm() }
        runCurrent()
        verify(exactly = 0) { h.engine.releaseForMemoryPressure() }

        advanceTimeBy(BACKGROUND_RELEASE_ALARM_HOLD_MS)
        runCurrent()
        assertTrue(hold.isCompleted) // the hold is bounded
    }

    @Test
    fun `an alarm that arrives after the user is back does not release`() = onLargerTiers { h ->
        h.foreground.value = false
        runCurrent()
        cpuSleptMs = BACKGROUND_RELEASE_DELAY_MS
        h.foreground.value = true
        val hold = launch { h.coordinator.onAlarm() }
        runCurrent()
        cpuSleptMs = 0L
        verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
        assertTrue(hold.isCompleted)
    }

    @Test
    fun `the alarm stays set while a reply runs, so a frozen reply can go on`() = onLargerTiers { h ->
        h.generating.value = true
        h.foreground.value = false
        advanceTimeBy(2 * BACKGROUND_RELEASE_DELAY_MS + 1)
        verify(exactly = 3) { h.alarm.schedule(BACKGROUND_RELEASE_DELAY_MS) }
        verify(exactly = 0) { h.engine.releaseForMemoryPressure() }
    }

    @Test
    fun `no alarm is set in the foreground`() = onLargerTiers { h ->
        advanceTimeBy(3 * BACKGROUND_RELEASE_DELAY_MS)
        verify(exactly = 0) { h.alarm.schedule(any()) }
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
