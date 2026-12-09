package com.kernel.ai.core.inference.hardware

import android.util.Log
import com.kernel.ai.core.inference.BackendType

/**
 * Context size in tokens that the engine passes to LiteRT for a [requested] size.
 *
 * AUTO backend: capped to [tierCap], the model's [recommendedMaxTokensFor] value. An explicit backend is
 * not capped; that is the behaviour before #2403, and no production path sets one (ModelConfig defaults
 * to AUTO). Both paths go through [safeTokenCount].
 *
 * Settings calls this with the same inputs, so the size it displays is the size LiteRT allocates.
 */
fun effectiveContextTokens(requested: Int, tierCap: Int, backend: BackendType): Int {
    val capped = if (backend == BackendType.AUTO) minOf(requested, tierCap) else requested
    return safeTokenCount(capped)
}

/**
 * Avoids exact powers-of-2 token counts that trigger a buffer-alignment bug
 * in LiteRT's GPU `reshape::Eval` operation (observed on Adreno 740 / SM8550).
 * Nudges e.g. 4096→4000, 8192→8000 while leaving non-power-of-2 values untouched.
 */
internal fun safeTokenCount(tokens: Int): Int {
    if (tokens <= 0) return tokens
    // Check if tokens is an exact power of 2
    if (tokens and (tokens - 1) == 0) {
        val safe = (tokens * 125) / 128  // ~97.6% — e.g. 4096→4000, 8192→8000
        Log.w("LiteRtInferenceEngine",
            "Adjusted maxTokens from $tokens to $safe (avoid GPU reshape alignment bug)")
        return safe
    }
    return tokens
}
