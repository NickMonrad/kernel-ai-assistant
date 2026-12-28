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
        launchIdleSweep(backgroundScope, gate, MutableSharedFlow(), sweep = { runs++; true })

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
        launchIdleSweep(backgroundScope, gate, MutableSharedFlow(), sweep = { runs++; true })

        advanceTimeBy(EPISODIC_SWEEP_IDLE_MS)
        runCurrent()
        advanceTimeBy(10 * EPISODIC_SWEEP_IDLE_MS)
        runCurrent()

        assertEquals(1, runs)
    }

    @Test
    fun `a user action cancels a running sweep, and with the gate still open the interrupted catch-up starts again after the idle pause`() = runTest {
        val gate = MutableStateFlow(false)
        val actions = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        var started = 0
        var finished = 0
        launchIdleSweep(backgroundScope, gate, actions, sweep = {
            started++
            delay(60_000)
            finished++
            true
        })

        gate.value = true
        advanceTimeBy(EPISODIC_SWEEP_IDLE_MS)
        runCurrent()
        assertEquals(1, started)

        actions.tryEmit(Unit)
        runCurrent()
        assertEquals(1, started)
        advanceTimeBy(EPISODIC_SWEEP_IDLE_MS)
        runCurrent()
        assertEquals(2, started)
        assertEquals(0, finished)
    }

    @Test
    fun `a user action after a finished catch-up does not run it again`() = runTest {
        val gate = MutableStateFlow(false)
        val actions = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        var started = 0
        launchIdleSweep(backgroundScope, gate, actions, sweep = { started++; true })

        gate.value = true
        advanceTimeBy(EPISODIC_SWEEP_IDLE_MS)
        runCurrent()
        assertEquals(1, started)

        actions.tryEmit(Unit)
        advanceTimeBy(10 * EPISODIC_SWEEP_IDLE_MS)
        runCurrent()
        assertEquals(1, started)
    }

    @Test
    fun `a failing sweep is logged and the trigger runs again on the next open gate`() = runTest {
        val gate = MutableStateFlow(false)
        var calls = 0
        launchIdleSweep(backgroundScope, gate, MutableSharedFlow(), sweep = {
            calls++
            if (calls == 1) error("database went away")
            true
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
    fun `a batch that does not finish is followed by another after the idle pause, until the catch-up is caught up`() = runTest {
        val results = ArrayDeque(listOf(CatchUpBatch(3, CatchUpResult.MoreToDo, 2), CatchUpBatch(2, CatchUpResult.CaughtUp, 0)))
        var calls = 0

        val state = CatchUpState()
        sweepUntilCaughtUp(state = state, maxRuns = { null }, running = {}) {
            calls++
            results.removeFirst()
        }

        assertEquals(2, calls)
        assertEquals(5, state.runs.get())
        assertEquals(EPISODIC_SWEEP_IDLE_MS, currentTime)
    }

    @Test
    fun `a deferred batch is retried after the idle pause and is not taken as a finished catch-up`() = runTest {
        val results = ArrayDeque(listOf(CatchUpBatch(0, CatchUpResult.Deferred, 4), CatchUpBatch(1, CatchUpResult.CaughtUp, 0)))
        var calls = 0

        val state = CatchUpState()
        sweepUntilCaughtUp(state = state, maxRuns = { null }, running = {}) {
            calls++
            results.removeFirst()
        }

        assertEquals(2, calls)
        assertEquals(1, state.runs.get())
        assertEquals(EPISODIC_SWEEP_IDLE_MS, currentTime)
    }

    @Test
    fun `the sweep's own running flag is true only inside a batch, so the idle pauses do not count as its generation`() = runTest {
        val results = ArrayDeque(listOf(CatchUpBatch(3, CatchUpResult.MoreToDo, 1), CatchUpBatch(1, CatchUpResult.CaughtUp, 0)))
        val flags = mutableListOf<Boolean>()

        sweepUntilCaughtUp(state = CatchUpState(), maxRuns = { null }, running = { flags += it }) { results.removeFirst() }

        assertEquals(listOf(true, false, true, false), flags)
    }

    @Test
    fun `an unplugged phone's run cap ends the catch-up and logs where the rest waits`() = runTest {
        val lines = mutableListOf<String>()
        val previous = CatchUpLog.sink
        CatchUpLog.sink = { lines += it }
        try {
            var remaining = 20
            val state = CatchUpState()
        sweepUntilCaughtUp(state = state, maxRuns = { 12 }, running = {}) { budget ->
                val generated = minOf(3, budget!!, remaining)
                remaining -= generated
                CatchUpBatch(generated, if (budget - generated == 0) CatchUpResult.CapReached else CatchUpResult.MoreToDo, remaining)
            }

            assertEquals(12, state.runs.get())
            assertEquals(listOf("Episodic sweep stopped at the battery cap of 12 runs: 8 chats wait for the next catch-up"), lines)
        } finally {
            CatchUpLog.sink = previous
        }
    }

    @Test
    fun `a charging phone has no run cap, so the catch-up runs until every chat is tried`() = runTest {
        var remaining = 20
        val state = CatchUpState()
        sweepUntilCaughtUp(state = state, maxRuns = { null }, running = {}) { budget ->
            assertEquals(null, budget)
            val generated = minOf(3, remaining)
            remaining -= generated
            CatchUpBatch(generated, if (remaining == 0) CatchUpResult.CaughtUp else CatchUpResult.MoreToDo, remaining)
        }

        assertEquals(20, state.runs.get())
    }

    @Test
    fun `a batch under its limit that ends with caught up stops the loop with no pause`() = runTest {
        var calls = 0

        sweepUntilCaughtUp(state = CatchUpState(), maxRuns = { null }, running = {}) {
            calls++
            CatchUpBatch(1, CatchUpResult.CaughtUp, 0)
        }

        assertEquals(1, calls)
        assertEquals(0L, currentTime)
    }

    @Test
    fun `a gate held by heat stops the catch-up before its next batch, and the hold has a reason`() = runTest {
        val gate = MutableStateFlow(true)
        var batches = 0
        launchIdleSweep(backgroundScope, gate, MutableSharedFlow(), sweep = {
            sweepUntilCaughtUp(state = CatchUpState(), maxRuns = { null }, running = {}) {
                batches++
                CatchUpBatch(3, CatchUpResult.MoreToDo, 9)
            }
            true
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

    /** A catch-up batch that makes one run per call: with a budget of [budget] runs left it ends at the cap. */
    private fun oneRunPerBatch(budget: Int?) = CatchUpBatch(
        generated = minOf(1, budget ?: 1),
        result = if (budget != null && budget <= 1) CatchUpResult.CapReached else CatchUpResult.MoreToDo,
        waiting = 0,
    )

    @Test
    fun `a user action restart keeps the battery run count, so the cap is not given back`() = runTest {
        val gate = MutableStateFlow(false)
        val actions = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val catchUp = CatchUpState()
        launchIdleSweep(backgroundScope, gate, actions, sweep = {
            sweepUntilCaughtUp(catchUp, maxRuns = { 12 }, running = {}) { budget -> oneRunPerBatch(budget) } == CatchUpResult.CaughtUp
        })

        gate.value = true
        // Twelve one-run batches, each after the 20 s pause but the first.
        advanceTimeBy(12 * EPISODIC_SWEEP_IDLE_MS)
        runCurrent()
        assertEquals(12, catchUp.runs.get())

        actions.tryEmit(Unit)
        advanceTimeBy(10 * EPISODIC_SWEEP_IDLE_MS)
        runCurrent()

        assertEquals(12, catchUp.runs.get())
    }

    @Test
    fun `plugging in after the cap resumes the owed catch-up, and nothing listens to the charger while none is owed`() = runTest {
        val gate = MutableStateFlow(false)
        val charging = MutableSharedFlow<Boolean>(replay = 1)
        var sweeps = 0
        var capped = true
        val catchUp = CatchUpState()
        launchIdleSweep(backgroundScope, gate, MutableSharedFlow(), charging = charging, sweep = {
            sweeps++
            sweepUntilCaughtUp(catchUp, maxRuns = { if (capped) 0 else null }, running = {}) { budget ->
                if (capped) CatchUpBatch(0, CatchUpResult.CapReached, 0) else CatchUpBatch(0, CatchUpResult.CaughtUp, 0)
            } == CatchUpResult.CaughtUp
        })
        assertEquals(0, charging.subscriptionCount.value)

        gate.value = true
        advanceTimeBy(EPISODIC_SWEEP_IDLE_MS)
        runCurrent()
        assertEquals(1, sweeps)
        assertEquals(1, charging.subscriptionCount.value)

        // Still capped and unplugged: the catch-up stays owed, and the charger listener stays up.
        advanceTimeBy(10 * EPISODIC_SWEEP_IDLE_MS)
        runCurrent()
        assertEquals(1, sweeps)

        capped = false
        charging.emit(true)
        advanceTimeBy(EPISODIC_SWEEP_IDLE_MS)
        runCurrent()
        assertEquals(2, sweeps)
        // Finished: nothing is owed, so the listener is gone and a later plug-in does nothing.
        assertEquals(0, charging.subscriptionCount.value)
        charging.emit(false)
        charging.emit(true)
        advanceTimeBy(10 * EPISODIC_SWEEP_IDLE_MS)
        runCurrent()
        assertEquals(2, sweeps)
    }

    @Test
    fun `a plug-in or user action with the gate closed does not start an owed catch-up`() = runTest {
        val gate = MutableStateFlow(true)
        val actions = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val charging = MutableSharedFlow<Boolean>(replay = 1)
        var sweeps = 0
        launchIdleSweep(backgroundScope, gate, actions, charging = charging, sweep = {
            sweeps++
            false
        })
        advanceTimeBy(EPISODIC_SWEEP_IDLE_MS)
        runCurrent()
        assertEquals(1, sweeps)

        // The phone heats up: the gate closes. The catch-up is still owed, but nothing may start it with the gate closed.
        gate.value = false
        runCurrent()
        charging.emit(true)
        actions.tryEmit(Unit)
        advanceTimeBy(10 * EPISODIC_SWEEP_IDLE_MS)
        runCurrent()

        assertEquals(1, sweeps)
    }
}
