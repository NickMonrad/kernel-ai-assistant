package com.kernel.ai.core.inference

import com.google.ai.edge.litertlm.ActivationDataType
import com.kernel.ai.core.inference.diagnostics.EngineInitReason
import com.kernel.ai.core.inference.hardware.HardwareTier
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Absolute MemAvailable floor before any GPU or NPU engine init. Catches 4-6 GB devices. */
internal const val MIN_AVAIL_MEM_FOR_GPU_BYTES = 2L * 1024 * 1024 * 1024

/**
 * Extra MemAvailable required on top of [MIN_AVAIL_MEM_FOR_GPU_BYTES] before a FLOAT32 GPU init is
 * attempted (#2137, follow-up of #2130). It gates init only, not steady state. The S23U READY events
 * at the 7000 window show 1,350-1,736 MB MemAvailable after init (`mem_after_mb`). Precision is gated
 * by total RAM (see [FLOAT32_MIN_TOTAL_RAM_BYTES]), not by this margin.
 */
internal const val FLOAT32_EXTRA_AVAIL_MEM_BYTES = 1_600L * 1024 * 1024

/**
 * ActivityManager.availMem needed before a FLOAT32 GPU init on a MID_RANGE phone (#968). This is the
 * same figure [getAvailableMemoryBytes] reads for the gate. It is not `/proc/meminfo` MemAvailable,
 * which the READY event logs as `mem_before_mb`.
 *
 * Measured on the S21 (Exynos 2100, Mali, soc_manufacturer=Samsung, E-2B). Three cold launches (force-stop,
 * relaunch, one typed turn) read availMem at engine init: 3,395 MiB, 3,970 MiB and 4,142 MiB. The
 * lowest reading is 3.32 GiB, so the gate (3.2 GiB) leaves a measured margin of about 0.12 GiB
 * (about 118 MiB) on the worst launch. The gate is the lowest reading minus 0.1 GiB, rounded down to
 * 0.1 GiB, and never below 3.0 GiB. FLOAT32 init on that device was not killed in a 5-turn run
 * (2 with the screen off). Source: #968.
 *
 * The FLAGSHIP gate ([float32MinAvailMemBytes]) stays at 3.6 GiB. Raising this value is a tighten,
 * not a revert: it sends more launches to default precision (reason "float32 memory short").
 * Revert the MID_RANGE rule itself by deleting the `HardwareTier.MID_RANGE` branch in
 * `BackendType.activationDataType()`. Setting this constant to [FLOAT32_MIN_AVAIL_FLAGSHIP_BYTES]
 * only makes the gate stricter; it does not turn FLOAT32 off on MID_RANGE.
 */
internal val MID_RANGE_FLOAT32_MIN_AVAIL_MEM_BYTES: Long = (3.2 * 1024 * 1024 * 1024).toLong()

/** Total availMem needed for a FLOAT32 GPU init on FLAGSHIP and other tiers. Unchanged. */
internal val FLOAT32_MIN_AVAIL_FLAGSHIP_BYTES: Long = MIN_AVAIL_MEM_FOR_GPU_BYTES + FLOAT32_EXTRA_AVAIL_MEM_BYTES

/**
 * Total availMem needed for a FLOAT32 GPU init on [tier] (#968). MID_RANGE uses
 * [MID_RANGE_FLOAT32_MIN_AVAIL_MEM_BYTES]; every other tier keeps the FLAGSHIP value. Below it, the
 * GPU runs at default precision, not on the CPU (see [planGpuAttempts]).
 */
internal fun float32MinAvailMemBytes(tier: HardwareTier): Long = when (tier) {
    HardwareTier.MID_RANGE -> MID_RANGE_FLOAT32_MIN_AVAIL_MEM_BYTES
    else -> FLOAT32_MIN_AVAIL_FLAGSHIP_BYTES
}

internal const val LOCKED_RELOAD_REASON = "locked reload"
internal const val SPOKEN_REQUEST_REASON = "spoken request"
internal const val HEY_JANDAL_ON_REASON = "hey jandal on"

/**
 * Why this load runs at default precision on an 8 GB phone, or null for FLOAT32 as usual (owner decisions 27 and 28 Dec 2026,
 * ADR 0022). It covers MID_RANGE phones below [FLOAT32_MIN_TOTAL_RAM_BYTES]: FLOAT32 needs over 1 GB more, and on the S21
 * Android often killed the app before it had answered. Numbers in those answers can be wrong.
 * - The model loads again after a release while the phone is locked (#3264).
 * - The load starts for a spoken request, the first load of a process included (#3299, [ModelConfig.spokenRequest]).
 * - "Hey Jandal" is on: every load, typed or spoken (#3299). It comes last, so the log keeps the more specific reason.
 */
internal fun reducedPrecisionReason(
    tier: HardwareTier,
    totalRamBytes: Long,
    releasedThisProcess: Boolean,
    spokenRequest: Boolean,
    heyJandalOn: Boolean,
    phoneLocked: () -> Boolean,
): String? = when {
    tier != HardwareTier.MID_RANGE || totalRamBytes >= FLOAT32_MIN_TOTAL_RAM_BYTES -> null
    releasedThisProcess && phoneLocked() -> LOCKED_RELOAD_REASON
    spokenRequest -> SPOKEN_REQUEST_REASON
    heyJandalOn -> HEY_JANDAL_ON_REASON
    else -> null
}

/**
 * One engine-init attempt. [activation] null means the LiteRT default precision. [reason] is logged
 * so the path that ran is visible in logcat.
 */
internal data class EngineAttempt(
    val backend: BackendType,
    val activation: ActivationDataType?,
    val reason: String,
)

/**
 * A debug FP16 override reports NORMAL rather than RAM_GATE by design: it is a forced default, not a RAM decision.
 *
 * Fixed [EngineInitReason] for the attempt that produced the engine (#2392). [ramGated] means the
 * default precision comes from the total-RAM gate ([FLOAT32_MIN_TOTAL_RAM_BYTES]), not from an SoC or tier choice.
 */
internal fun EngineAttempt.initReason(ramGated: Boolean): EngineInitReason = when (reason) {
    "requested", "float32", "debug_override" -> EngineInitReason.NORMAL
    "default precision" -> if (ramGated) EngineInitReason.RAM_GATE else EngineInitReason.NORMAL
    "float32 memory short" -> EngineInitReason.MEMORY_SHORT
    "float32 previous init died" -> EngineInitReason.FLOAT32_PREVIOUS_INIT_DIED
    LOCKED_RELOAD_REASON -> EngineInitReason.LOCKED_RELOAD
    SPOKEN_REQUEST_REASON -> EngineInitReason.SPOKEN_REQUEST
    HEY_JANDAL_ON_REASON -> EngineInitReason.HEY_JANDAL_ON
    "default precision after float32 failure" -> EngineInitReason.RETRY_AFTER_FLOAT32_FAILURE
    "cpu fallback" -> EngineInitReason.CPU_FALLBACK
    else -> EngineInitReason.OTHER
}

/**
 * Ordered engine-init attempts for [requested]. [gpuPreferred] is the GPU activation this device
 * asks for (see [activationDataType]); null means the default precision is the only GPU option.
 * CPU is always the final attempt unless the request is CPU itself.
 */
internal fun planEngineAttempts(
    requested: BackendType,
    availMem: Long,
    gpuPreferred: ActivationDataType?,
    float32MinAvailMem: Long = FLOAT32_MIN_AVAIL_FLAGSHIP_BYTES,
    debugOverride: Boolean = false,
    float32PreviousInitDied: Boolean = false,
    reducedPrecisionReason: String? = null,
): List<EngineAttempt> {
    if (requested == BackendType.CPU) return listOf(EngineAttempt(BackendType.CPU, null, "requested"))
    val cpu = EngineAttempt(BackendType.CPU, null, "cpu fallback")
    val gpu = planGpuAttempts(
        availMem, gpuPreferred, float32MinAvailMem, debugOverride, float32PreviousInitDied, reducedPrecisionReason,
    )
    // Below the absolute floor GPU is skipped, and NPU is skipped with it (unchanged behaviour).
    if (gpu.isEmpty()) return listOf(cpu)
    val npu = if (requested == BackendType.NPU) {
        listOf(EngineAttempt(BackendType.NPU, null, "requested"))
    } else {
        emptyList()
    }
    return npu + gpu + cpu
}

/**
 * GPU attempts for [availMem]. Below [float32MinAvailMem] the FLOAT32 attempt is dropped and the GPU
 * runs at default precision (reason "float32 memory short"), not on the CPU. The CPU only comes after
 * the GPU attempts fail (see [planEngineAttempts]). A debug override (#968) skips the tier gate, so
 * forced FLOAT32 really runs below it; the absolute GPU floor and the fallback still apply.
 *
 * [float32PreviousInitDied] is the #2665 kill guard: the previous FLOAT32 init never reached READY
 * (a possible lmkd kill), so this launch plans default precision only (reason "float32 previous
 * init died"). The debug override (#2641) wins over the guard: a forced precision is an explicit
 * developer choice, so the guard never downgrades it. A launch below [float32MinAvailMem] is
 * memory-short anyway, so the memory-short reason wins and the guarded launch does not count
 * toward the clean-launch retry (L-a).
 *
 * [reducedPrecisionReason] (see the function of that name) plans default precision only, with that reason. It comes before the kill
 * guard, so such a load does not count toward the clean-launch retry either. The debug override wins over it.
 */
internal fun planGpuAttempts(
    availMem: Long,
    gpuPreferred: ActivationDataType?,
    float32MinAvailMem: Long = FLOAT32_MIN_AVAIL_FLAGSHIP_BYTES,
    debugOverride: Boolean = false,
    float32PreviousInitDied: Boolean = false,
    reducedPrecisionReason: String? = null,
): List<EngineAttempt> {
    if (availMem < MIN_AVAIL_MEM_FOR_GPU_BYTES) return emptyList()
    if (gpuPreferred == null) {
        return listOf(EngineAttempt(BackendType.GPU, null, if (debugOverride) "debug_override" else "default precision"))
    }
    if (!debugOverride && availMem < float32MinAvailMem) {
        return listOf(EngineAttempt(BackendType.GPU, null, "float32 memory short"))
    }
    if (!debugOverride && reducedPrecisionReason != null) {
        return listOf(EngineAttempt(BackendType.GPU, null, reducedPrecisionReason))
    }
    if (!debugOverride && float32PreviousInitDied) {
        return listOf(EngineAttempt(BackendType.GPU, null, "float32 previous init died"))
    }
    return listOf(
        EngineAttempt(BackendType.GPU, gpuPreferred, if (debugOverride) "debug_override" else "float32"),
        EngineAttempt(BackendType.GPU, null, "default precision after float32 failure"),
    )
}

/**
 * Runs [init] for each attempt in order and returns the first success with its attempt. A failed
 * attempt (including a per-attempt timeout) moves on to the next one. Cancellation of the caller
 * propagates. When every attempt fails, the last failure is rethrown.
 */
internal suspend fun <T : Any> runEngineAttempts(
    attempts: List<EngineAttempt>,
    init: suspend (EngineAttempt) -> T,
): Pair<EngineAttempt, T> {
    var lastFailure: Exception? = null
    for (attempt in attempts) {
        try {
            return attempt to init(attempt)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            lastFailure = e
        }
    }
    throw lastFailure ?: IllegalArgumentException("no engine attempts planned")
}
