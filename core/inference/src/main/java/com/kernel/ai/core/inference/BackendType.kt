package com.kernel.ai.core.inference

import android.content.Context
import com.google.ai.edge.litertlm.ActivationDataType
import com.google.ai.edge.litertlm.Backend
import com.kernel.ai.core.inference.hardware.HardwareTier

enum class BackendType {
    /** Force CPU execution with XNNPACK delegate. */
    CPU,

    /** GPU via OpenCL delegate. Requires libOpenCL.so on the device. */
    GPU,

    /** Qualcomm Hexagon NPU via QNN delegate. Requires nativeLibraryDir. */
    NPU,

    /** Resolved by [HardwareProfileDetector]: GPU for FLAGSHIP/MID_RANGE, CPU for LOW_POWER. */
    AUTO;
}

fun BackendType.toBackend(context: Context): Backend = when (this) {
    BackendType.CPU -> Backend.CPU(numOfThreads = 4)
    BackendType.GPU -> Backend.GPU()
    BackendType.NPU -> Backend.NPU(nativeLibraryDir = context.applicationInfo.nativeLibraryDir)
    BackendType.AUTO -> Backend.GPU() // AUTO is resolved before calling toBackend
}

/**
 * Activation precision for GPU engines on Qualcomm FLAGSHIP SoCs (#1765). FLOAT32 stops the Adreno
 * digit/word corruption seen with the FP16 default (upstream LiteRT-LM #4001, #4749) at roughly
 * +2 GB GL mtrack on the S23U (#2130, #2392).
 */
private val GPU_ACTIVATION_DATA_TYPE: ActivationDataType = ActivationDataType.FLOAT32

/**
 * Lowercased SoC manufacturers whose FLAGSHIP GPUs can get [GPU_ACTIVATION_DATA_TYPE] (S23U and
 * Honor Magic8 Pro, both Qualcomm). Revert: make this `emptySet()`, which restores the LiteRT
 * default everywhere.
 */
private val FLOAT32_SOC_MANUFACTURERS = setOf("qualcomm", "qti")

/**
 * Total RAM needed for FLOAT32 activations (#2392). The S23U reports MemTotal 11_309_736 kB (10.8 GiB)
 * and takes the default precision, which keeps about 1.4 GB more MemAvailable with Gemma loaded. 16 GB
 * phones (Honor) stay on FLOAT32. Total RAM rather than MemAvailable keeps the precision fixed for each
 * phone across launches. Revert: set this to 0.
 */
internal const val FLOAT32_MIN_TOTAL_RAM_BYTES = 14L * 1024 * 1024 * 1024

/**
 * Activation precision for an engine on this backend. GPU on a Qualcomm FLAGSHIP SoC with at least
 * [FLOAT32_MIN_TOTAL_RAM_BYTES] gets FLOAT32. Other GPUs (e.g. Exynos/Mali, MID_RANGE Qualcomm,
 * unknown manufacturer, below 14 GiB) and CPU/NPU return null, the LiteRT default.
 */
fun BackendType.activationDataType(
    socManufacturer: String,
    tier: HardwareTier,
    totalRamBytes: Long,
): ActivationDataType? =
    when (this) {
        BackendType.GPU ->
            if (socManufacturer.trim().lowercase() in FLOAT32_SOC_MANUFACTURERS &&
                tier == HardwareTier.FLAGSHIP &&
                totalRamBytes >= FLOAT32_MIN_TOTAL_RAM_BYTES
            ) {
                GPU_ACTIVATION_DATA_TYPE
            } else {
                null
            }
        BackendType.CPU, BackendType.NPU, BackendType.AUTO -> null
    }
