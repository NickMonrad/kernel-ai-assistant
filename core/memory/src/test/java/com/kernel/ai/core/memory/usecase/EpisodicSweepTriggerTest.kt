package com.kernel.ai.core.memory.usecase

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EpisodicSweepTriggerTest {

    @Test
    fun `sweep runs only after twenty seconds of an open gate, and closing the gate re-arms the wait`() = runTest {
        val gate = MutableStateFlow(false)
        var runs = 0
        launchIdleSweep(backgroundScope, gate, MutableSharedFlow(), sweep = { runs++ })

        gate.value = true
        runCurrent()
        advanceTimeBy(EPISODIC_SWEEP_IDLE_MS - 1)
        runCurrent()
        assertEquals(0, runs)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, runs)

        gate.value = false
        runCurrent()
        gate.value = true
        runCurrent()
        advanceTimeBy(EPISODIC_SWEEP_IDLE_MS - 1)
        runCurrent()
        assertEquals(1, runs)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, runs)
    }

    @Test
    fun `an open gate does not restart the sweep, so a sweep's own generation never re-arms it`() = runTest {
        val gate = MutableStateFlow(true)
        var runs = 0
        launchIdleSweep(backgroundScope, gate, MutableSharedFlow(), sweep = { runs++ })

        advanceTimeBy(EPISODIC_SWEEP_IDLE_MS)
        runCurrent()
        advanceTimeBy(10 * EPISODIC_SWEEP_IDLE_MS)
        runCurrent()

        assertEquals(1, runs)
    }

    @Test
    fun `a user action cancels a running sweep at once and the sweep waits for the gate to reopen`() = runTest {
        val gate = MutableStateFlow(false)
        val actions = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        var started = 0
        var finished = 0
        launchIdleSweep(backgroundScope, gate, actions, sweep = {
            started++
            delay(60_000)
            finished++
        })

        gate.value = true
        advanceTimeBy(EPISODIC_SWEEP_IDLE_MS)
        runCurrent()
        assertEquals(1, started)

        actions.tryEmit(Unit)
        runCurrent()
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(0, finished)
        assertEquals(1, started)

        gate.value = false
        runCurrent()
        gate.value = true
        runCurrent()
        advanceTimeBy(EPISODIC_SWEEP_IDLE_MS)
        runCurrent()
        assertEquals(2, started)
    }

    @Test
    fun `a failing sweep is logged and the trigger runs again on the next open gate`() = runTest {
        val gate = MutableStateFlow(false)
        var calls = 0
        launchIdleSweep(backgroundScope, gate, MutableSharedFlow(), sweep = {
            calls++
            if (calls == 1) error("database went away")
        })

        gate.value = true
        advanceTimeBy(EPISODIC_SWEEP_IDLE_MS)
        runCurrent()
        assertEquals(1, calls)

        gate.value = false
        runCurrent()
        gate.value = true
        runCurrent()
        advanceTimeBy(EPISODIC_SWEEP_IDLE_MS)
        runCurrent()
        assertEquals(2, calls)
    }

    @Test
    fun `gate allows a sweep only when ready, idle, cool, Battery Saver off and the chat rule holds`() {
        // Background: an open chat is allowed, because it is excluded from the sweep itself.
        assertTrue(episodicSweepAllowed(true, false, appInBackground = true, chatOpen = true, batteryTempC = 30.0, batterySaver = false))
        // Foreground with no chat screen open.
        assertTrue(episodicSweepAllowed(true, false, appInBackground = false, chatOpen = false, batteryTempC = null, batterySaver = false))
        // Foreground with a chat screen open: no sweep.
        assertFalse(episodicSweepAllowed(true, false, appInBackground = false, chatOpen = true, batteryTempC = 30.0, batterySaver = false))
        // Engine not ready, or a user generation running.
        assertFalse(episodicSweepAllowed(false, false, appInBackground = true, chatOpen = false, batteryTempC = 30.0, batterySaver = false))
        assertFalse(episodicSweepAllowed(true, true, appInBackground = true, chatOpen = false, batteryTempC = 30.0, batterySaver = false))
        // Heat: 42 °C and above skips; just under it runs.
        assertFalse(episodicSweepAllowed(true, false, appInBackground = true, chatOpen = false, batteryTempC = 42.0, batterySaver = false))
        assertTrue(episodicSweepAllowed(true, false, appInBackground = true, chatOpen = false, batteryTempC = 41.9, batterySaver = false))
        // Battery Saver on skips.
        assertFalse(episodicSweepAllowed(true, false, appInBackground = true, chatOpen = false, batteryTempC = 30.0, batterySaver = true))
        // Thermal status SEVERE (#2324) skips until the phone cools.
        assertFalse(episodicSweepAllowed(true, false, appInBackground = true, chatOpen = false, batteryTempC = 30.0, batterySaver = false, thermalSevere = true))
        assertTrue(episodicSweepAllowed(true, false, appInBackground = true, chatOpen = false, batteryTempC = 30.0, batterySaver = false, thermalSevere = false))
    }

    @Test
    fun `a batch that fills its cap is followed by another batch after the idle pause, until a batch comes in under the cap`() = runTest {
        val batches = ArrayDeque(listOf(3, 3, 2))
        var calls = 0

        sweepUntilCaughtUp(cap = 3) {
            calls++
            batches.removeFirst()
        }

        assertEquals(3, calls)
        assertEquals(2 * EPISODIC_SWEEP_IDLE_MS, currentTime)
    }

    @Test
    fun `a batch under the cap ends the catch-up with no pause`() = runTest {
        var calls = 0

        sweepUntilCaughtUp(cap = 3) {
            calls++
            1
        }

        assertEquals(1, calls)
        assertEquals(0L, currentTime)
    }

    @Test
    fun `a gate held by heat stops the catch-up before its next batch, and the hold has a reason`() = runTest {
        val gate = MutableStateFlow(true)
        var batches = 0
        launchIdleSweep(backgroundScope, gate, MutableSharedFlow(), sweep = {
            sweepUntilCaughtUp(cap = 3) {
                batches++
                3
            }
        })
        advanceTimeBy(EPISODIC_SWEEP_IDLE_MS)
        runCurrent()
        assertEquals(1, batches)

        // The phone heats up during the pause: the gate closes and the loop is cancelled.
        gate.value = false
        runCurrent()
        advanceTimeBy(10 * EPISODIC_SWEEP_IDLE_MS)
        runCurrent()

        assertEquals(1, batches)
        assertEquals(
            "phone is at SEVERE heat or above",
            episodicSweepBlockReason(
                engineReady = true, userGenerating = false, appInBackground = true, chatOpen = false,
                batteryTempC = 30.0, batterySaver = false, thermalSevere = true,
            ),
        )
    }

    @Test
    fun `block reasons name each hold and are null once every check passes`() {
        fun reason(
            ready: Boolean = true,
            busy: Boolean = false,
            background: Boolean = true,
            chatOpen: Boolean = false,
            tempC: Double? = 30.0,
            saver: Boolean = false,
            severe: Boolean = false,
        ) = episodicSweepBlockReason(ready, busy, background, chatOpen, tempC, saver, severe)

        assertEquals(null, reason())
        assertEquals("phone is at SEVERE heat or above", reason(severe = true))
        assertEquals("battery is at or above 42 C", reason(tempC = EPISODIC_SWEEP_MAX_BATTERY_C))
        assertEquals("Battery Saver is on", reason(saver = true))
        assertEquals("engine not ready", reason(ready = false))
        assertEquals("a reply is being generated", reason(busy = true))
        assertEquals("a chat is open in the foreground", reason(background = false, chatOpen = true))
        assertEquals(null, reason(background = false, chatOpen = false))
    }

    @Test
    fun `the heat skip line holds the chat id and heat level and no chat content`() {
        val line = summarySkippedForHeatLine("chat-42", "SEVERE")

        assertTrue(line.contains("chat-42"))
        assertTrue(line.contains("SEVERE"))
        assertTrue(line.startsWith("Summary skipped for chat chat-42"))
    }
}
