package com.kernel.ai.core.voice

import android.app.AppOpsManager
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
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

/** #2221: the AppOps listener is registered before the grant is read, so a change in between is not missed. */
class UsageAccessWatchTest {

    private val pkg = "ai.jandal.test"

    @Test
    fun `the listener is registered before the grant is read`() {
        val calls = mutableListOf<String>()
        val granted = MutableStateFlow(false)
        watchUsageAccessWith(
            granted = granted,
            packageName = pkg,
            startWatching = { calls += "watch" },
            stopWatching = { calls += "unwatch" },
            readGranted = { calls += "read"; true },
        )

        assertEquals(listOf("watch", "read"), calls)
        assertTrue(granted.value)
    }

    @Test
    fun `a grant change after registration updates the state for this package only`() {
        var listener: AppOpsManager.OnOpChangedListener? = null
        var grantedNow = false
        var reads = 0
        val granted = MutableStateFlow(false)
        watchUsageAccessWith(
            granted = granted,
            packageName = pkg,
            startWatching = { listener = it },
            stopWatching = {},
            readGranted = { reads++; grantedNow },
        )
        assertEquals(1, reads)

        grantedNow = true
        listener!!.onOpChanged(AppOpsManager.OPSTR_GET_USAGE_STATS, "other.package")
        assertEquals(1, reads)
        assertFalse(granted.value)

        listener!!.onOpChanged(AppOpsManager.OPSTR_GET_USAGE_STATS, pkg)
        assertEquals(2, reads)
        assertTrue(granted.value)
    }

    @Test
    fun `stopping the watch unregisters the listener that was registered`() {
        var registered: AppOpsManager.OnOpChangedListener? = null
        var unregistered: AppOpsManager.OnOpChangedListener? = null
        val stop = watchUsageAccessWith(
            granted = MutableStateFlow(false),
            packageName = pkg,
            startWatching = { registered = it },
            stopWatching = { unregistered = it },
            readGranted = { false },
        )
        stop()

        assertEquals(registered, unregistered)
    }
}
