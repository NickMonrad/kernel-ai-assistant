package com.kernel.ai.core.voice

import android.content.Context
import com.kernel.ai.core.voice.kokoro.KokoroSpeedResult
import com.kernel.ai.core.voice.kokoro.kokoroSpeedCheckKey

/**
 * Inflect Micro is offered on any arm64 phone (#2494) and is selected only after the same speed and memory check Kokoro
 * uses (#2117, #2174). The thresholds are set from the measured runs on the Moto g54 (8 GB) with Gemma loaded.
 */
const val INFLECT_SELECT_MAX_MEDIAN_RTF = 0.50

/** Free memory a check needs before Inflect loads: Inflect's ~1.0 GB VmHWM plus margin for the resident chat model. */
internal const val INFLECT_LOAD_MIN_AVAILABLE_BYTES = 1_280L * 1024 * 1024

/** Shown when the speed check fails on RTF. Kokoro's copy with the engine name, so the sentence structure matches. */
fun inflectTooSlowMessage(stayingOn: String): String =
    "This phone isn't fast enough for Inflect Micro; replies would stutter. Staying on $stayingOn."

/** Shown when the check is refused for memory. Kokoro's copy with the engine name. */
fun inflectLowMemoryMessage(): String =
    "This phone doesn't have enough free memory for Inflect Micro right now."

/** Version label of the Inflect pass key; bump it when the graph files change. */
internal const val INFLECT_SPEED_PACK_VERSION = "inflect-micro-v2"

/** The key a passing Inflect check is stored under: app build, graph version and threshold (as the Kokoro pass). */
fun inflectSpeedCheckKey(context: Context): String = kokoroSpeedCheckKey(
    versionCode = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode,
    packVersion = INFLECT_SPEED_PACK_VERSION,
    maxMedianRtf = INFLECT_SELECT_MAX_MEDIAN_RTF,
)

/** True only for a measured run whose median is at or under the Inflect threshold. */
fun inflectCheckPasses(result: KokoroSpeedResult): Boolean =
    result is KokoroSpeedResult.Measured && result.allowsWithin(INFLECT_SELECT_MAX_MEDIAN_RTF)

/**
 * The engine the user ends up on after an Inflect check. A pass selects Inflect; a failed or refused check keeps the
 * engine that was selected before the tap, so the fall-back is the same as today.
 */
fun engineAfterInflectCheck(result: KokoroSpeedResult, previous: VoiceOutputEngine): VoiceOutputEngine =
    if (inflectCheckPasses(result)) VoiceOutputEngine.InflectMicroExperimental else previous

/** Shown when Inflect is used before a passing check on this build; the reply falls back as it does today. */
const val INFLECT_CHECK_REQUIRED_MESSAGE = "Check Inflect Micro's speed in Settings → Voice before using it."
