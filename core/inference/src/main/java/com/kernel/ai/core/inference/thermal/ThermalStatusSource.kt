package com.kernel.ai.core.inference.thermal

import android.content.Context
import android.os.PowerManager
import java.util.Locale
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** The device thermal status (`PowerManager.THERMAL_STATUS_*`, 0 = none to 6 = shutdown), updated when it changes (#2324). */
interface ThermalStatusSource {
    val status: StateFlow<Int>
}

/** A source that always reports no heat. Used where no device status is wired, such as tests. */
object IdleThermalStatusSource : ThermalStatusSource {
    override val status: StateFlow<Int> = MutableStateFlow(PowerManager.THERMAL_STATUS_NONE)
}

/** Headroom forecast window in seconds for the turn log (#2324). */
private const val HEADROOM_FORECAST_SECONDS = 10

/**
 * Thermal status, tier and headroom for a log line, read now (#2324). Headroom is NaN where the device does not forecast.
 * Never throws: a log line must not fail a turn.
 */
fun thermalLogFields(context: Context): String = runCatching {
    val power = context.getSystemService(PowerManager::class.java)
    val status = power?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
    val headroom = power?.getThermalHeadroom(HEADROOM_FORECAST_SECONDS) ?: Float.NaN
    "thermal=$status tier=${thermalTierFor(status)} headroom=${String.format(Locale.ROOT, "%.2f", headroom)}"
}.getOrDefault("thermal=unknown")

/** Reads `PowerManager` thermal status and listens for changes. Process-lifetime, so it is never unregistered (#2324). */
@Singleton
class PowerManagerThermalStatusSource @Inject constructor(
    @ApplicationContext context: Context,
) : ThermalStatusSource {
    private val current: MutableStateFlow<Int>
    override val status: StateFlow<Int> get() = current

    init {
        val power = context.getSystemService(PowerManager::class.java)
        current = MutableStateFlow(power?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE)
        // A listener that cannot register leaves the status at its first reading; the app keeps running.
        runCatching {
            power?.addThermalStatusListener(context.mainExecutor) { status -> current.value = status }
        }
    }
}
