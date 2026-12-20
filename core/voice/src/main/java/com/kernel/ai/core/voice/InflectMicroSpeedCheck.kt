package com.kernel.ai.core.voice

import android.content.Context
import com.kernel.ai.core.inference.NATIVE_LOAD_BUDGET_MS
import com.kernel.ai.core.voice.kokoro.KokoroSpeedResult
import com.kernel.ai.core.voice.kokoro.kokoroSpeedCheckKey
import kotlinx.coroutines.sync.Mutex

/**
 * One speed check at a time across Kokoro and Inflect, manual or automatic (#2494): two checks would load two native
 * engines and two chat-side measurements at once, which skews both timings.
 */
val voiceSpeedCheckLock = Mutex()

/**
 * Inflect Micro is offered on any arm64 phone (#2494) and is selected only after the same speed and memory check Kokoro
 * uses (#2117, #2174). Set on its own: Kokoro's limit moved to 0.75 (#2522) and this one did not. Moto g54 (8 GB), Gemma E-2B loaded, CPU backend: median 0.58x real time
 * over three runs, so 0.70 leaves about 20% headroom. S21 (8 GB), Gemma E-2B loaded, GPU backend: median 1.24 s to first
 * audio over five replies; the Inflect load moved MemAvailable by +4 MiB.
 */
const val INFLECT_SELECT_MAX_MEDIAN_RTF = 0.70

/**
 * Upper bound on one Inflect check from tap to result (#2840). The chat model load and the Inflect load each have a
 * [NATIVE_LOAD_BUDGET_MS] budget, and the three timed passes took about 15 s on the S21 once warm. The bound is reasoned
 * from those budgets, not measured from a cold start, so it is a ceiling, not a target.
 */
const val INFLECT_CHECK_TIMEOUT_MS = 2 * NATIVE_LOAD_BUDGET_MS + 30_000L

/** Shown when the check does not finish within [INFLECT_CHECK_TIMEOUT_MS]. "Check again" is the existing retry. */
const val INFLECT_CHECK_TIMED_OUT_MESSAGE = "Couldn't check the voice speed — try again. Your voice hasn't changed."

/** Shown when the setup check times out. There is no button on the setup snackbar, so it names Settings (#2840). */
const val INFLECT_SETUP_CHECK_TIMED_OUT_MESSAGE =
    "Inflect Micro's check took too long. Your voice hasn't changed. You can check again in Settings → Voice."

/** How long a check waits for the synthesis lock before it gives up because a reply holds it (#2840). */
const val INFLECT_LOCK_WAIT_MS = 20_000L

/** Shown when the Inflect check cannot finish in time, or the voice is busy with a reply (#2840). No speed verdict. */
const val INFLECT_CHECK_BUSY_OR_TIMED_OUT_MESSAGE = "Couldn't check the voice speed — try again. Your voice hasn't changed."

/** Shown when the Inflect check is refused for want of a chat model. Names Inflect, not Kokoro. */
const val INFLECT_NO_CHAT_MODEL_MESSAGE = "Inflect Micro can't be checked until a chat model is downloaded."

/**
 * Free memory (MemAvailable) a check or cold load needs before Inflect loads, measured on the S21 with Gemma E-2B loaded.
 * The Inflect load did not lower MemAvailable (+4 MiB), so the floor is a headroom guard, not the load's own footprint.
 * Normal use on that phone read 1229 to 1640 MiB, so the earlier 1280 MiB floor would refuse a cold load at the lowest
 * reading. 1024 MiB keeps about 200 MiB above that and still refuses a phone that is genuinely short of memory.
 */
internal const val INFLECT_LOAD_MIN_AVAILABLE_BYTES = 1_024L * 1024 * 1024

/** Shown when the speed check fails on RTF. Kokoro's copy with the engine name, so the sentence structure matches. */
fun inflectTooSlowMessage(stayingOn: String): String =
    "This phone isn't fast enough for Inflect Micro; replies would stutter. Staying on $stayingOn."

/** Shown when the check is refused for memory. Kokoro's copy with the engine name. */
fun inflectLowMemoryMessage(): String =
    "This phone doesn't have enough free memory for Inflect Micro right now."

/** The key a passing Inflect check is stored under: app build, graph version and threshold (as the Kokoro pass). */
fun inflectSpeedCheckKey(context: Context): String = kokoroSpeedCheckKey(
    versionCode = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode,
    packVersion = InflectMicroModelSpec.packVersion,
    maxMedianRtf = INFLECT_SELECT_MAX_MEDIAN_RTF,
)

/** True only for a measured run whose median is at or under the Inflect threshold. */
fun inflectCheckPasses(result: KokoroSpeedResult): Boolean =
    result is KokoroSpeedResult.Measured && result.allowsWithin(INFLECT_SELECT_MAX_MEDIAN_RTF)

/**
 * True when the check was refused for free memory before any load (#2594). That is no speed verdict, so a stored Inflect
 * pass is left as it is, as Kokoro's cached pass is (#2586).
 */
fun isInflectMemoryRefusal(result: KokoroSpeedResult): Boolean =
    result is KokoroSpeedResult.Unavailable && result.memoryShort

/** True when the check hit [INFLECT_CHECK_TIMEOUT_MS] (#2840). That is no speed verdict, so a stored Inflect pass is kept. */
fun isInflectCheckTimeout(result: KokoroSpeedResult): Boolean =
    result is KokoroSpeedResult.Unavailable && result.timedOut

/**
 * The engine the user ends up on after an Inflect check. A pass selects Inflect; a failed or refused check keeps the
 * engine that was selected before the tap, so the fall-back is the same as today.
 */
fun engineAfterInflectCheck(result: KokoroSpeedResult, previous: VoiceOutputEngine): VoiceOutputEngine =
    if (inflectCheckPasses(result)) VoiceOutputEngine.InflectMicroExperimental else previous

