package com.kernel.ai.core.voice

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** #2108: the recorder watcher runs only while Usage Access is granted, and waits on the grant instead of polling it. */
class VoiceRecorderWatchTest {

    @Test
    fun `the monitor does not run until Usage Access is granted`() = runTest {
        val granted = MutableStateFlow(false)
        var runs = 0
        val job = launch { runWhileUsageAccessGranted(granted) { runs += 1; awaitCancellation() } }

        runCurrent()
        assertEquals(0, runs)

        granted.value = true
        runCurrent()
        assertEquals(1, runs)
        job.cancel()
    }

    @Test
    fun `a revoke ends the monitor and a new grant starts it again`() = runTest {
        val granted = MutableStateFlow(true)
        var runs = 0
        val job = launch {
            runWhileUsageAccessGranted(granted) {
                runs += 1
                granted.first { !it }
            }
        }

        runCurrent()
        assertEquals(1, runs)

        granted.value = false
        runCurrent()
        granted.value = true
        runCurrent()
        assertEquals(2, runs)
        job.cancel()
    }
}
