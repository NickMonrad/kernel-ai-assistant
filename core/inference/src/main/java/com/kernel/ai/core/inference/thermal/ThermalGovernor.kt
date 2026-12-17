package com.kernel.ai.core.inference.thermal

import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest

/**
 * Heat tiers the app backs off at (#2324). NORMAL covers thermal status none and light. MODERATE is logged only. SEVERE
 * turns off early speech synthesis and defers background work. CRITICAL ends an active reply.
 */
enum class ThermalTier { NORMAL, MODERATE, SEVERE, CRITICAL }

/** Maps a `PowerManager` thermal status to its tier. EMERGENCY and SHUTDOWN are CRITICAL. */
fun thermalTierFor(status: Int): ThermalTier = when {
    status >= PowerManager.THERMAL_STATUS_CRITICAL -> ThermalTier.CRITICAL
    status == PowerManager.THERMAL_STATUS_SEVERE -> ThermalTier.SEVERE
    status == PowerManager.THERMAL_STATUS_MODERATE -> ThermalTier.MODERATE
    else -> ThermalTier.NORMAL
}

/**
 * Thread count for a speech-synthesis engine at a thermal tier (#2578). At SEVERE and above it is half the base count,
 * never below 1, so the engine draws less sustained load while the SoC throttles. Read at engine load, not mid-session.
 */
fun ttsThreadsFor(baseThreads: Int, tier: ThermalTier): Int =
    if (tier >= ThermalTier.SEVERE) (baseThreads / 2).coerceAtLeast(1) else baseThreads

/** How long a falling status must hold before the tier steps down (#2324). */
const val THERMAL_COOL_DOWN_MS = 30_000L

/**
 * Turns the device thermal status into a [ThermalTier] (#2324). A tier rises at once. It falls only after the status has
 * stayed below it for [coolDownMs], so a phone that hovers at a boundary does not flap between tiers. Each change is logged.
 */
class ThermalGovernor(
    private val source: ThermalStatusSource,
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val coolDownMs: Long = THERMAL_COOL_DOWN_MS,
    private val log: (String) -> Unit = { Log.i(TAG, it) },
) {
    private val _tier = MutableStateFlow(ThermalTier.NORMAL)
    val tier: StateFlow<ThermalTier> = _tier.asStateFlow()

    /** When the status first dropped below the current tier, or null when the tier is not cooling. Guarded by this. */
    private var coolingSince: Long? = null

    /** Applies one status reading at the current clock time. */
    @Synchronized
    fun onStatus(status: Int) {
        val raw = thermalTierFor(status)
        val current = _tier.value
        if (raw >= current) {
            coolingSince = null
            if (raw != current) transition(current, raw, status)
            return
        }
        val now = clockMs()
        val since = coolingSince ?: now.also { coolingSince = it }
        if (now - since >= coolDownMs) {
            coolingSince = null
            transition(current, raw, status)
        }
    }

    /**
     * Follows the source until cancelled. A falling status is re-checked after the cool-down, because no further status
     * change may arrive to end it.
     */
    suspend fun observe() {
        source.status.collectLatest { status ->
            onStatus(status)
            while (_tier.value > thermalTierFor(status)) {
                delay(coolDownMs)
                onStatus(status)
            }
        }
    }

    private fun transition(from: ThermalTier, to: ThermalTier, status: Int) {
        _tier.value = to
        log("Thermal tier $from -> $to (status=$status)")
    }

    private companion object {
        const val TAG = "KernelAI"
    }
}
