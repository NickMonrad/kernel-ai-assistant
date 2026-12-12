package com.kernel.ai.core.inference

import com.google.ai.edge.litertlm.ActivationDataType
import java.io.File

/** File under filesDir that holds the debug activation precision override (#968). */
internal const val DEBUG_ACTIVATION_PRECISION_FILE = "debug_activation_precision"

/** Debug-only GPU activation precision choice (#968). [AUTO] keeps [activationDataType] unchanged. */
internal enum class DebugActivationPrecision { AUTO, FP16, FP32 }

/**
 * Returns the precision named in [file] (`AUTO`, `FP16` or `FP32`) only when [debuggable] is true.
 * Release builds are not debuggable, so the file is ignored there. Missing, blank or unknown names
 * return null, which means no override.
 */
internal fun debugActivationPrecision(debuggable: Boolean, file: File): DebugActivationPrecision? {
    if (!debuggable || !file.isFile) return null
    val name = runCatching { file.readText().trim() }.getOrNull() ?: return null
    return DebugActivationPrecision.entries.firstOrNull { it.name == name }
}

/**
 * GPU activation precision to use for an engine init. Null override or [DebugActivationPrecision.AUTO]
 * returns [autoPreferred] (today's logic). FP16 returns null (LiteRT default). FP32 returns FLOAT32 on
 * any GPU, regardless of SoC or RAM.
 */
internal fun resolveGpuActivation(
    override: DebugActivationPrecision?,
    autoPreferred: ActivationDataType?,
): ActivationDataType? = when (override) {
    null, DebugActivationPrecision.AUTO -> autoPreferred
    DebugActivationPrecision.FP16 -> null
    DebugActivationPrecision.FP32 -> ActivationDataType.FLOAT32
}
