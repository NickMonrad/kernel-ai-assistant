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
 * MemAvailable needed before a FLOAT32 GPU init on a MID_RANGE phone (#968). It is the total
 * availMem, not extra on top of the 2 GB floor. Evidence (S21, E-2B, Qualcomm): init saw about 3.2 GiB
 * available, and FLOAT32 init with 5 turns (2 with the screen off) was not killed. The lowest
 * MemAvailable was 1006 MiB at engine ready, and PSS was about 0.5-0.65 GB above the default precision.
 * The FLAGSHIP gate ([float32MinAvailMemBytes]) is 3.6 GiB, which the S21 never reaches, so FLOAT32
 * never engaged there. 2.8 GiB sits below the S21's measured 3.2 GiB, which still leaves about 1.0 GiB
 * after FLOAT32 init. This is a measured threshold, not a theoretical one, so re-check it if
 * MID_RANGE devices with less headroom show OOM kills. Source: #968.
 * Revert: set this to `FLOAT32_MIN_AVAIL_FLAGSHIP_BYTES` (3.6 GiB, the same as FLAGSHIP), which
 * keeps FLOAT32 off the S21 class again.
 */
internal val MID_RANGE_FLOAT32_MIN_AVAIL_MEM_BYTES: Long = (2.8 * 1024 * 1024 * 1024).toLong()

/** Total MemAvailable needed for a FLOAT32 GPU init on FLAGSHIP and other tiers. Unchanged. */
internal val FLOAT32_MIN_AVAIL_FLAGSHIP_BYTES: Long = MIN_AVAIL_MEM_FOR_GPU_BYTES + FLOAT32_EXTRA_AVAIL_MEM_BYTES

/**
 * Total MemAvailable needed for a FLOAT32 GPU init on [tier] (#968). MID_RANGE uses
 * [MID_RANGE_FLOAT32_MIN_AVAIL_MEM_BYTES]; every other tier keeps the FLAGSHIP value. Below it, the
 * GPU runs at default precision, not on the CPU (see [planGpuAttempts]).
 */
internal fun float32MinAvailMemBytes(tier: HardwareTier): Long = when (tier) {
    HardwareTier.MID_RANGE -> MID_RANGE_FLOAT32_MIN_AVAIL_MEM_BYTES
    else -> FLOAT32_MIN_AVAIL_FLAGSHIP_BYTES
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
 * Fixed [EngineInitReason] for the attempt that produced the engine (#2392). [ramGated] means the
 * default precision comes from the total-RAM gate ([FLOAT32_MIN_TOTAL_RAM_BYTES]), not from an SoC or tier choice.
 */
internal fun EngineAttempt.initReason(ramGated: Boolean): EngineInitReason = when (reason) {
    "requested", "float32" -> EngineInitReason.NORMAL
    "default precision" -> if (ramGated) EngineInitReason.RAM_GATE else EngineInitReason.NORMAL
    "float32 memory short" -> EngineInitReason.MEMORY_SHORT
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
): List<EngineAttempt> {
    if (requested == BackendType.CPU) return listOf(EngineAttempt(BackendType.CPU, null, "requested"))
    val cpu = EngineAttempt(BackendType.CPU, null, "cpu fallback")
    val gpu = planGpuAttempts(availMem, gpuPreferred, float32MinAvailMem)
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
 * the GPU attempts fail (see [planEngineAttempts]).
 */
internal fun planGpuAttempts(
    availMem: Long,
    gpuPreferred: ActivationDataType?,
    float32MinAvailMem: Long = FLOAT32_MIN_AVAIL_FLAGSHIP_BYTES,
): List<EngineAttempt> {
    if (availMem < MIN_AVAIL_MEM_FOR_GPU_BYTES) return emptyList()
    if (gpuPreferred == null) return listOf(EngineAttempt(BackendType.GPU, null, "default precision"))
    if (availMem < float32MinAvailMem) {
        return listOf(EngineAttempt(BackendType.GPU, null, "float32 memory short"))
    }
    return listOf(
        EngineAttempt(BackendType.GPU, gpuPreferred, "float32"),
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
