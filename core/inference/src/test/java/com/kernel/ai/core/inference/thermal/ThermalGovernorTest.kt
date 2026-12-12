package com.kernel.ai.core.inference.thermal

import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Tier policy for the device thermal status (#2324). The clock and the status are fakes, so no device is needed. */
class ThermalGovernorTest {
    private class FakeSource(initial: Int = PowerManager.THERMAL_STATUS_NONE) : ThermalStatusSource {
        override val status = MutableStateFlow(initial)
    }

    private var now = 0L
    private val logs = mutableListOf<String>()
    private val source = FakeSource()
    private val governor = ThermalGovernor(
        source = source,
        clockMs = { now },
        coolDownMs = COOL_DOWN,
        log = { logs += it },
    )

    private fun at(ms: Long, status: Int): ThermalTier {
        now = ms
        governor.onStatus(status)
        return governor.tier.value
    }

    @Test
    fun `statuses map to tiers, with EMERGENCY and SHUTDOWN treated as CRITICAL`() {
        assertEquals(ThermalTier.NORMAL, thermalTierFor(PowerManager.THERMAL_STATUS_NONE))
        assertEquals(ThermalTier.NORMAL, thermalTierFor(PowerManager.THERMAL_STATUS_LIGHT))
        assertEquals(ThermalTier.MODERATE, thermalTierFor(PowerManager.THERMAL_STATUS_MODERATE))
        assertEquals(ThermalTier.SEVERE, thermalTierFor(PowerManager.THERMAL_STATUS_SEVERE))
        assertEquals(ThermalTier.CRITICAL, thermalTierFor(PowerManager.THERMAL_STATUS_CRITICAL))
        assertEquals(ThermalTier.CRITICAL, thermalTierFor(PowerManager.THERMAL_STATUS_EMERGENCY))
        assertEquals(ThermalTier.CRITICAL, thermalTierFor(PowerManager.THERMAL_STATUS_SHUTDOWN))
    }

    @Test
    fun `a rising status raises the tier at once`() {
        assertEquals(ThermalTier.SEVERE, at(0, PowerManager.THERMAL_STATUS_SEVERE))
        assertEquals(ThermalTier.CRITICAL, at(1, PowerManager.THERMAL_STATUS_CRITICAL))
    }

    @Test
    fun `a falling status lowers the tier only after the cool-down`() {
        at(0, PowerManager.THERMAL_STATUS_SEVERE)
        assertEquals(ThermalTier.SEVERE, at(1_000, PowerManager.THERMAL_STATUS_NONE))
        assertEquals(ThermalTier.SEVERE, at(1_000 + COOL_DOWN - 1, PowerManager.THERMAL_STATUS_NONE))
        assertEquals(ThermalTier.NORMAL, at(1_000 + COOL_DOWN, PowerManager.THERMAL_STATUS_NONE))
    }

    @Test
    fun `a status that climbs back during the cool-down restarts it, so the tier does not flap`() {
        at(0, PowerManager.THERMAL_STATUS_SEVERE)
        at(1_000, PowerManager.THERMAL_STATUS_NONE)
        assertEquals(ThermalTier.SEVERE, at(2_000, PowerManager.THERMAL_STATUS_SEVERE))
        // The cool-down starts again from the next drop, not from the first one.
        assertEquals(ThermalTier.SEVERE, at(3_000, PowerManager.THERMAL_STATUS_NONE))
        assertEquals(ThermalTier.SEVERE, at(3_000 + COOL_DOWN - 1, PowerManager.THERMAL_STATUS_NONE))
        assertEquals(ThermalTier.NORMAL, at(3_000 + COOL_DOWN, PowerManager.THERMAL_STATUS_NONE))
    }

    @Test
    fun `MODERATE is a tier of its own and each change is logged`() {
        assertEquals(ThermalTier.MODERATE, at(0, PowerManager.THERMAL_STATUS_MODERATE))
        assertEquals(ThermalTier.SEVERE, at(1, PowerManager.THERMAL_STATUS_SEVERE))
        assertEquals(
            listOf(
                "Thermal tier NORMAL -> MODERATE (status=2)",
                "Thermal tier MODERATE -> SEVERE (status=3)",
            ),
            logs,
        )
    }

    @Test
    fun `observe drops the tier after the cool-down with no further status event`() = runTest {
        val status = MutableStateFlow(PowerManager.THERMAL_STATUS_SEVERE)
        val observed = ThermalGovernor(
            source = object : ThermalStatusSource {
                override val status: StateFlow<Int> = status
            },
            clockMs = { testScheduler.currentTime },
            coolDownMs = COOL_DOWN,
            log = {},
        )
        val job = launch { observed.observe() }
        runCurrent()
        assertEquals(ThermalTier.SEVERE, observed.tier.value)

        advanceTimeBy(1_000)
        status.value = PowerManager.THERMAL_STATUS_NONE
        runCurrent()
        assertEquals(ThermalTier.SEVERE, observed.tier.value)

        // No further status change arrives: only the cool-down timer can lower the tier.
        advanceTimeBy(COOL_DOWN)
        runCurrent()
        assertEquals(ThermalTier.NORMAL, observed.tier.value)
        job.cancel()
    }

    private companion object {
        const val COOL_DOWN = 30_000L
    }
}
