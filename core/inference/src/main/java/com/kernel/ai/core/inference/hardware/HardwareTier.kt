package com.kernel.ai.core.inference.hardware

/**
 * Device capability tier used to select appropriate model sizes and backends.
 *
 * Thresholds are based on total RAM:
 * - [FLAGSHIP] ≥10 GB  → Full RAG + E-4B + GPU (OpenCL / Adreno 740), maxTokens 7000 (E-4B) / 8000 (E-2B), #2403
 * - [MID_RANGE] ≥6 GB  → E-2B + GPU, maxTokens=7000 (#1961)
 * - [LOW_POWER] <6 GB  → E-2B + CPU, maxTokens=4000 (#2426; was 1000, which could not fit a model turn)
 */
enum class HardwareTier {
    FLAGSHIP,
    MID_RANGE,
    LOW_POWER;

    companion object {
        fun fromRamBytes(totalRamBytes: Long): HardwareTier = when {
            totalRamBytes >= 10L * 1024 * 1024 * 1024 -> FLAGSHIP
            totalRamBytes >= 6L * 1024 * 1024 * 1024 -> MID_RANGE
            else -> LOW_POWER
        }
    }
}
