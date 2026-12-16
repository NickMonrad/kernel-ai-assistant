package com.kernel.ai.core.inference

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2665: the FLOAT32 kill-guard state machine. A FLOAT32 init killed by lmkd leaves the marker set;
 * the next launch plans default precision until an app update or [FLOAT32_CLEAN_LAUNCHES_BEFORE_RETRY]
 * clean default-precision launches clear the guard.
 */
class Float32KillGuardTest {

    private val markerSet = Float32KillGuardState(initStarted = true, versionCode = 42L)

    @Test
    fun `an app update clears the marker`() {
        val state = Float32KillGuardState(initStarted = true, versionCode = 42L, cleanLaunches = 2)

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
    fun `three clean default-precision launches clear the marker`() {
        var state = markerSet
        repeat(FLOAT32_CLEAN_LAUNCHES_BEFORE_RETRY - 1) {
            state = float32KillGuardOnReady(state, guardActive = true, producedFloat32 = false)
            assertTrue(state.initStarted, "the guard must stay active before $FLOAT32_CLEAN_LAUNCHES_BEFORE_RETRY clean launches")
        }
        assertEquals(FLOAT32_CLEAN_LAUNCHES_BEFORE_RETRY - 1, state.cleanLaunches)

        state = float32KillGuardOnReady(state, guardActive = true, producedFloat32 = false)

        assertEquals(Float32KillGuardState(), state, "the third clean launch clears the guard so FLOAT32 is retried")
    }

    @Test
    fun `a FLOAT32 launch that reaches READY clears the marker`() {
        val state = float32KillGuardOnReady(markerSet, guardActive = false, producedFloat32 = true)

        assertEquals(Float32KillGuardState(), state)
    }

    @Test
    fun `a handled failure clears the marker`() {
        val state = float32KillGuardOnFailure()

        assertFalse(state.initStarted)
        assertEquals(0, state.cleanLaunches)
    }

    @Test
    fun `a default launch with no guard active clears a leftover marker`() {
        // FLOAT32 failed in code and fell back to default precision: the process survived, so the
        // marker written before the FLOAT32 attempt is not a kill and must be cleared at READY.
        val state = float32KillGuardOnReady(markerSet, guardActive = false, producedFloat32 = false)

        assertEquals(Float32KillGuardState(), state)
    }
}