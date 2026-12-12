package com.kernel.ai.core.inference.thermal

import android.content.Context
import android.os.PowerManager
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
        power?.addThermalStatusListener(context.mainExecutor) { status -> current.value = status }
    }
}
