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
 * Honor Magic8 Pro, both Qualcomm). Revert FLAGSHIP only: make this `emptySet()`, which removes
 * FLOAT32 from FLAGSHIP GPUs. It does not touch the MID_RANGE rule. To revert MID_RANGE, delete its
 * `HardwareTier.MID_RANGE` branch in [activationDataType].
 */
private val FLOAT32_SOC_MANUFACTURERS = setOf("qualcomm", "qti")

/**
 * Total RAM needed for FLOAT32 activations (#2392). It equals the FLAGSHIP tier floor, and
 * [HardwareTier.fromRamBytes] reads the same MemTotal, so this gate passes exactly when the tier is
 * FLAGSHIP. The precision plan therefore matches main (#2130). The S23U (MemTotal 11,309,736 kB,
 * 10.8 GiB) and 16 GB Honor-class phones keep FLOAT32.
 * Revert (10-14 GiB phones back to default precision): set this to `14L * 1024 * 1024 * 1024`. Setting
 * it to 0 or 10 GiB changes nothing, because the tier floor already applies.
 * The 14 GiB gate (6 Dec) was for memory headroom, not quality. The 6 Dec S23U digit runs at the 8000
 * window gave FLOAT32 9/9 exact and default precision 0/9 exact (8 corrupt).
 */
internal const val FLOAT32_MIN_TOTAL_RAM_BYTES = 10L * 1024 * 1024 * 1024

/**
 * Activation precision for an engine on this backend.
 *
 * GPU on a Qualcomm FLAGSHIP SoC with at least [FLOAT32_MIN_TOTAL_RAM_BYTES] gets FLOAT32 (#1765,
 * #2392). GPU on a MID_RANGE tier gets FLOAT32 on any SoC manufacturer (#968). Measured on the S21
 * (Exynos 2100, Mali, soc_manufacturer=Samsung, E-2B): FP16 stored 0/10 numbers exactly and restated 0/5,
 * while FLOAT32 got 10/10 and 5/5, at about 2x the time to first token. Adreno, MediaTek and Tensor
 * MID_RANGE phones are unmeasured; FLAGSHIP Adreno shows the same FP16 corruption (#2395). The engine
 * init planner then applies the MID_RANGE headroom gate ([MID_RANGE_FLOAT32_MIN_AVAIL_MEM_BYTES]) and
 * falls back to default precision on the GPU when memory is short, and for a locked reload, a spoken request or "Hey Jandal" on ([reducedPrecisionReason]). Revert the MID_RANGE rule: delete
 * the `HardwareTier.MID_RANGE` branch below, which restores the LiteRT default on MID_RANGE GPUs.
 *
 * LOW_POWER, CPU, NPU and AUTO return null, the LiteRT default. FLAGSHIP GPUs that are not Qualcomm,
 * or below 10 GiB, also return null.
 */
fun BackendType.activationDataType(
    socManufacturer: String,
    tier: HardwareTier,
    totalRamBytes: Long,
): ActivationDataType? =
    when (this) {
        BackendType.GPU ->
            when {
                tier == HardwareTier.MID_RANGE -> GPU_ACTIVATION_DATA_TYPE
                socManufacturer.trim().lowercase() in FLOAT32_SOC_MANUFACTURERS &&
                    tier == HardwareTier.FLAGSHIP &&
                    totalRamBytes >= FLOAT32_MIN_TOTAL_RAM_BYTES -> GPU_ACTIVATION_DATA_TYPE
                else -> null
            }
        BackendType.CPU, BackendType.NPU, BackendType.AUTO -> null
    }
