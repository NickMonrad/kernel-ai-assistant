package com.kernel.ai.core.inference.hardware

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.core.inference.download.KernelModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "HardwareProfileDetector"

/**
 * FLAGSHIP context caps in tokens, per conversation model. Measured on the S23U, FP32 GPU (#2392
 * evidence, 9 Dec). E-4B at 7000: 5.83 GB GPU, 1.5-1.65 GB free, clean. E-4B at 8000: 6.25 GB GPU,
 * 1.2-1.3 GB free, overflow. E-2B at 8000: 2.57 GB GPU, 4.2-4.4 GB free. Nothing above 8000 is measured.
 * 7000 and 8000 are not powers of 2 (see safeTokenCount).
 */
internal const val FLAGSHIP_E4B_MAX_TOKENS = 7_000
internal const val FLAGSHIP_E2B_MAX_TOKENS = 8_000

/**
 * LOW_POWER cap in tokens (#2426, owner decision 10 Dec). 4000 is the Settings slider minimum. The old 1000
 * could not hold a model-routed turn: the fixed prompt alone is about 2400 tokens and RESPONSE_RESERVE is 1024.
 * Not measured on a real phone under 6 GB. The S21 proxy run (forced LOW_POWER, E-2B on CPU) is the only evidence.
 */
internal const val LOW_POWER_MAX_TOKENS = 4_000

/**
 * Default LiteRT `maxNumTokens` per tier and model (see [recommendedMaxTokensFor]).
 *
 * LOW_POWER = 4000 (#2426). MID_RANGE = 7000 (#1961). Budget (the app's 3 chars/token estimator under-counts LiteRT's real tokens by
 * ~1.4x on S21 and ~1.7x on S23U, measured on a numeric-heavy chat (figures, currency, a markdown table);
 *   prose not measured. See ContextWindowManager.conservativeTokenEstimate):
 * - fixed prompt floor 2400 (FixedPromptTokenBudget), or 2612 measured on S21
 *   (minimal system 876 + native tool declarations 1736)
 * - current prompt incl. tool-use rules 1631 (measured on S21)
 * - RESPONSE_RESERVE 1024
 * - largest full load_skill envelope 1507 (run_intent instructions, JSON-escaped)
 * 2612 + 1631 + 1024 + 1507 = 6774. 7000 leaves 226 tokens. A 4000 limit gives load_skill a
 * budget of 0 (so LOW_POWER's 4000 cap is short of load_skill room, #2426). The 3072 limit fails LiteRT prefill (3382 tokens, S21). 7000 is not a power of
 * 2 (see safeTokenCount).
 *
 * History (#684): 9143816b raised MID_RANGE 2000 → 4000. 809d4f62 cut it to 3072 after Samsung's
 * LMKD killed the foreground app on the S21 at PSS 2.75 GB with MemFree below ~200 MB.
 *
 * Soak at 7000 (#1961, S21, docs/evidence/1961/s21-e2b-soak.md): 9 turns plus two load_skill
 * probes. lmkd killed the app at 02:02:07 (oom_score_adj 100, low watermark breached, swap low)
 * after a camera launch moved it to the background. Not a foreground kill, but the same
 * mechanism as #684. The value was NOT changed; the decision is open.
 */
fun recommendedMaxTokensFor(tier: HardwareTier, model: KernelModel?): Int = when (tier) {
    HardwareTier.FLAGSHIP -> when (model) {
        KernelModel.GEMMA_4_E2B -> FLAGSHIP_E2B_MAX_TOKENS
        // E-4B is the lower measured cap. Any other model, or none, gets it too.
        else -> FLAGSHIP_E4B_MAX_TOKENS
    }
    HardwareTier.MID_RANGE -> 7000
    HardwareTier.LOW_POWER -> LOW_POWER_MAX_TOKENS
}

/**
 * Debug-only tier override file, under `filesDir` (#2426). Written with `run-as` on a debug build (recipe in
 * `.docs/agents/debugging.md`). Forcing LOW_POWER on a phone that is really FLAGSHIP or MID_RANGE has side effects:
 * - CPU backend (no GPU);
 * - E-2B becomes the required conversation model, so it must be downloaded;
 * - AndroidTts becomes the default voice output (VoiceOutputEngine.defaultForTier);
 * - Asr4allSizeSwitcher sweeps the ASR size L files when the stored size is L (L is not offered on LOW_POWER);
 * - the thinking default is off (defaultSettings).
 * Remove the file and restore the stored ASR size after a test.
 */
internal const val DEBUG_FORCE_TIER_FILE = "debug_force_hardware_tier"

/**
 * Returns the tier named in [file] (e.g. `LOW_POWER`) only when [debuggable] is true. Release builds are not
 * debuggable, so the file is ignored there. Blank or unknown names return null.
 */
internal fun debugForcedTier(debuggable: Boolean, file: File): HardwareTier? {
    if (!debuggable || !file.isFile) return null
    val name = runCatching { file.readText().trim() }.getOrNull() ?: return null
    return HardwareTier.entries.firstOrNull { it.name == name }
}

/**
 * Detects hardware capabilities at startup and returns an immutable [HardwareProfile].
 *
 * Detection logic:
 * 1. Query total physical RAM via [ActivityManager.MemoryInfo].
 * 2. Read [Build.SOC_MANUFACTURER] / [Build.SOC_MODEL] (API 31+).
 * 3. Map RAM to a [HardwareTier] and select the recommended [BackendType].
 *
 * Backend selection: FLAGSHIP and MID_RANGE devices use GPU (OpenCL). LOW_POWER uses CPU.
 * NPU is not used as the default — see [LiteRtInferenceEngine] for explicit-NPU handling.
 *
 * The [profile] property is computed once on first access and cached — subsequent reads
 * return the same [HardwareProfile] instance.
 */
@Singleton
class HardwareProfileDetector @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val _profile: HardwareProfile by lazy { buildProfile() }

    val profile: HardwareProfile get() = _profile

    private fun buildProfile(): HardwareProfile {
        val totalRam = getTotalRamBytes()
        val socManufacturer = Build.SOC_MANUFACTURER.orEmpty()
        val socModel = Build.SOC_MODEL.orEmpty()

        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val forcedTier = debugForcedTier(debuggable, File(context.filesDir, DEBUG_FORCE_TIER_FILE))
        val tier = forcedTier ?: HardwareTier.fromRamBytes(totalRam)
        if (forcedTier != null) Log.w(TAG, "Debug override: tier forced to ${tier.name} (#2426)")

        // Determine backend based on tier, but skip GPU on known-bad SoC/GPU combos.
        // Exynos 2100 (S21) is allowlisted — GPU init completes ~24s with 60s timeout guard (#684).
        val skipGpuForSoc = shouldSkipGpuForSoc(socManufacturer, socModel, tier)

        val recommendedBackend = when {
            tier == HardwareTier.FLAGSHIP && !skipGpuForSoc -> BackendType.GPU
            tier == HardwareTier.MID_RANGE && !skipGpuForSoc -> BackendType.GPU
            else -> BackendType.CPU
        }

        val profile = HardwareProfile(
            tier = tier,
            totalRamBytes = totalRam,
            socManufacturer = socManufacturer,
            socModel = socModel,
            recommendedBackend = recommendedBackend,
        )

        Log.i(
            TAG,
            "Hardware profile: tier=${tier.name}, ram=${profile.ramLabel}, " +
                "soc=$socManufacturer $socModel, " +
                "backend=$recommendedBackend",
        )

        return profile
    }

    private fun getTotalRamBytes(): Long {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)
        return memInfo.totalMem
    }

    private fun shouldSkipGpuForSoc(
        socManufacturer: String,
        socModel: String,
        tier: HardwareTier,
    ): Boolean {
        // Allowlist: specific SoCs verified to work with GPU via on-device testing.
        if (isGpuAllowlisted(socManufacturer, socModel)) {
            Log.d(TAG, "SoC $socManufacturer $socModel is GPU-allowlisted — using GPU backend")
            return false
        }
        // Otherwise, skip GPU on Mali GPU SoCs at MID_RANGE and below.
        val skip = isMaliGpuSoc(socManufacturer, socModel, tier)
        if (skip) {
            Log.w(TAG, "SoC $socManufacturer $socModel with Mali GPU on tier=${tier.name} " +
                "— forcing CPU backend to avoid GPU driver hangs (#684)")
        }
        return skip
    }
}

/**
 * Returns true when the SoC is verified to work with GPU via on-device testing.
 * These devices bypass the Mali GPU blacklist in [HardwareProfileDetector].
 *
 * Current allowlist:
 * - Exynos 2100 / S5E9845 (Samsung S21, SM-G991B): GPU init ~24s, stable with 60s timeout (#684)
 */
internal fun isGpuAllowlisted(
    socManufacturer: String,
    socModel: String,
): Boolean {
    val mfr = socManufacturer.uppercase()
    val model = socModel.uppercase().replace(" ", "")

    // Exynos 2100 (S21) — confirmed working with GPU, see #684 on-device test results.
    if (mfr.contains("SAMSUNG") && (model.contains("EXYNOS2100") || model.contains("S5E9845"))) {
        return true
    }

    return false
}

/**
 * Returns true when the SoC has a Mali GPU (Exynos, MediaTek, HiSilicon) and the
 * device tier is MID_RANGE or below. Mali OpenCL drivers are known to hang during
 * `Engine.initialize()` on LiteRT — forcing CPU avoids the hang and provides
 * a working (albeit slower) fallback (#684).
 *
 * FLAGSHIP devices (≥10 GB) with Exynos are NOT blacklisted — the S24 Ultra
 * (Exynos 2400, Xclipse GPU based on AMD RDNA 3) has a stable OpenCL driver.
 * Only MID_RANGE and LOW_POWER Mali devices are affected.
 */
internal fun isMaliGpuSoc(
    socManufacturer: String,
    socModel: String,
    tier: HardwareTier,
): Boolean {
    // Only apply to MID_RANGE and below — FLAGSHIP devices have enough
    // headroom that GPU init doesn't fail the same way.
    if (tier == HardwareTier.FLAGSHIP) return false

    val mfr = socManufacturer.uppercase()
    val model = socModel.uppercase().replace(" ", "")

    // Samsung Exynos SoCs mostly use Mali GPUs, but Exynos 2200+ use AMD Xclipse
    // (RDNA 2/3) which has a stable OpenCL driver — do NOT blacklist these.
    // Model strings: "exynos2100", "S5E9845", "Exynos 2100"
    if (mfr.contains("SAMSUNG") && (model.contains("EXYNOS") || model.contains("S5E"))) {
        // Exynos 2200 (S5E9925) and Exynos 2400 (S5E9945) = Xclipse, not Mali
        if (model.contains("2200") || model.contains("2400") ||
            model.contains("S5E9925") || model.contains("S5E9945")) {
            return false
        }
        return true
    }

    // MediaTek Dimensity SoCs use Mali GPUs
    if (mfr.contains("MEDIATEK")) {
        return true
    }

    // HiSilicon Kirin SoCs use Mali GPUs
    if (mfr.contains("HISILICON")) {
        return true
    }

    return false
}