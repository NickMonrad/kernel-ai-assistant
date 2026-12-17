package com.kernel.ai.core.inference

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2665: the FLOAT32 kill-guard state machine. A FLOAT32 init killed by lmkd leaves the marker set;
 * the next launch plans default precision until an app update, or enough clean default-precision
 * launches (L1 back-off) clear the guard.
 */
class Float32KillGuardTest {

    private val markerSet = Float32KillGuardState(initStarted = true, versionCode = 42L)

    @Test
    fun `an app update clears the marker and the back-off`() {
        val state = Float32KillGuardState(initStarted = true, versionCode = 42L, cleanLaunches = 2, retries = 1)

        assertEquals(Float32KillGuardState(), float32KillGuardForVersion(state, 43L))
    }

    @Test
    fun `the same version keeps the marker and the counter`() {
        val state = Float32KillGuardState(initStarted = true, versionCode = 42L, cleanLaunches = 1)

        assertEquals(state, float32KillGuardForVersion(state, 42L))
    }

    @Test
    fun `no marker stays clear across versions`() {
        assertEquals(Float32KillGuardState(), float32KillGuardForVersion(Float32KillGuardState(), 43L))
    }

    @Test
    fun `an app update clears the back-off state even without the marker`() {
        // L-b: a guard already cleared by the counter still carries back-off state; an app update
        // must reset it so the new version starts from a clean slate.
        val state = Float32KillGuardState(initStarted = false, versionCode = 42L, cleanLaunches = 0, retries = 1)

        assertEquals(Float32KillGuardState(), float32KillGuardForVersion(state, 43L))
    }

    @Test
    fun `a handled failure clears the marker but keeps the back-off retries`() {
        // L2: the back-off survives a handled failure, so a launch that keeps failing FLOAT32
        // does not reset it.
        val state = Float32KillGuardState(initStarted = true, versionCode = 42L, cleanLaunches = 2, retries = 1)

        val result = float32KillGuardOnFailure(state)

        assertFalse(result.initStarted)
        assertEquals(0, result.cleanLaunches)
        assertEquals(1, result.retries)
        assertEquals(42L, result.versionCode)
    }

    @Test
    fun `a release before the proof clears the marker but keeps the back-off retries`() {
        // L1: release/shutdown cancels the survival timer before the M3 proof completes; a later
        // cached-process kill is not an FP32-init kill, so the marker clears but the back-off stays.
        val state = Float32KillGuardState(initStarted = true, versionCode = 42L, cleanLaunches = 0, retries = 1)

        val result = float32KillGuardOnRelease(state)

        assertFalse(result.initStarted)
        assertEquals(1, result.retries)
    }

    @Test
    fun `the clean launch threshold doubles per retry and caps at 24`() {
        assertEquals(3, float32CleanLaunchThreshold(0))
        assertEquals(6, float32CleanLaunchThreshold(1))
        assertEquals(12, float32CleanLaunchThreshold(2))
        assertEquals(24, float32CleanLaunchThreshold(3))
        assertEquals(24, float32CleanLaunchThreshold(4))
        assertEquals(24, float32CleanLaunchThreshold(10))
        // coerceIn(0, 5): a negative retries cannot underflow the shift.
        assertEquals(3, float32CleanLaunchThreshold(-1))
    }

    @Test
    fun `three clean launches clear the guard and increment the back-off retries`() {
        var state = markerSet
        repeat(FLOAT32_CLEAN_LAUNCHES_BEFORE_RETRY - 1) {
            state = float32KillGuardOnReady(state, countCleanLaunch = true)
            assertTrue(state.initStarted, "the guard must stay active before $FLOAT32_CLEAN_LAUNCHES_BEFORE_RETRY clean launches")
        }
        assertEquals(FLOAT32_CLEAN_LAUNCHES_BEFORE_RETRY - 1, state.cleanLaunches)

        state = float32KillGuardOnReady(state, countCleanLaunch = true)

        assertFalse(state.initStarted, "the third clean launch clears the guard so FLOAT32 is retried")
        assertEquals(0, state.cleanLaunches)
        assertEquals(1, state.retries, "L1: each guard clear increments the back-off")
    }

    @Test
    fun `the back-off doubles the clean launches needed after a guard clear`() {
        // retries=1: the threshold is 6, so three more clean launches are not enough.
        var state = markerSet.copy(retries = 1)
        repeat(3) { state = float32KillGuardOnReady(state, countCleanLaunch = true) }
        assertTrue(state.initStarted)
        assertEquals(3, state.cleanLaunches)

        repeat(3) { state = float32KillGuardOnReady(state, countCleanLaunch = true) }
        assertFalse(state.initStarted)
        assertEquals(2, state.retries)
    }

    @Test
    fun `a READY that does not count a clean launch leaves the state alone`() {
        // M2: a mid-session re-init must not count again.
        val state = markerSet.copy(cleanLaunches = 1)

        assertEquals(state, float32KillGuardOnReady(state, countCleanLaunch = false))
    }
}
