package com.kernel.ai.core.inference

import com.google.ai.edge.litertlm.ActivationDataType
import com.kernel.ai.core.inference.diagnostics.EngineInitReason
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
    "requested", "float32", "debug_override" -> EngineInitReason.NORMAL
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
    debugOverride: Boolean = false,
): List<EngineAttempt> {
    if (requested == BackendType.CPU) return listOf(EngineAttempt(BackendType.CPU, null, "requested"))
    val cpu = EngineAttempt(BackendType.CPU, null, "cpu fallback")
    val gpu = planGpuAttempts(availMem, gpuPreferred, debugOverride)
    // Below the absolute floor GPU is skipped, and NPU is skipped with it (unchanged behaviour).
    if (gpu.isEmpty()) return listOf(cpu)
    val npu = if (requested == BackendType.NPU) {
        listOf(EngineAttempt(BackendType.NPU, null, "requested"))
    } else {
        emptyList()
    }
    return npu + gpu + cpu
}

internal fun planGpuAttempts(
    availMem: Long,
    gpuPreferred: ActivationDataType?,
    debugOverride: Boolean = false,
): List<EngineAttempt> {
    if (availMem < MIN_AVAIL_MEM_FOR_GPU_BYTES) return emptyList()
    if (gpuPreferred == null) {
        return listOf(EngineAttempt(BackendType.GPU, null, if (debugOverride) "debug_override" else "default precision"))
    }
    // A debug override (#968) skips the FLOAT32 headroom check so the forced precision really runs on
    // a 7 GB phone. The absolute GPU floor above still applies, and a failed init falls back as usual.
    if (!debugOverride && availMem < MIN_AVAIL_MEM_FOR_GPU_BYTES + FLOAT32_EXTRA_AVAIL_MEM_BYTES) {
        return listOf(EngineAttempt(BackendType.GPU, null, "float32 memory short"))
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
