package com.kernel.ai.core.voice

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

private const val SPEED_GATE_TAG = "SherpaSpeedGate"

/** Median synthesis RTF of the high voice above which the device counts as slow (#2267). */
internal const val SHERPA_SLOW_MEDIAN_RTF = 0.8

/** The default voice on a slow device: the medium Jenny Dioco pack. The high voice (Cori) stays the default elsewhere. */
internal val SHERPA_SLOW_DEFAULT_VOICE: SherpaPiperVoice = SherpaPiperVoice.JennyDioco

/** The high voice the gate measures. */
internal val SHERPA_SPEED_GATE_VOICE: SherpaPiperVoice = SherpaPiperVoice.CoriHigh

/** Fixed warm-up text, so every device measures the same sentences. Each is synthesised once, not played. */
internal val SHERPA_SPEED_GATE_WARM_UP_SENTENCES: List<String> = listOf(
    "Good morning, here is a short check of how quickly this phone can speak a reply.",
    "The weather today is mild, with light winds from the south and a chance of showers this afternoon.",
    "Thanks for waiting, the answer is ready, and I will keep talking until the whole sentence is finished.",
)

/**
 * Longest the speed gate waits for its warm-up. A synthesis that never returns cannot hold the measurement past this (#2267).
 */
internal const val SHERPA_SPEED_GATE_MEASURE_TIMEOUT_MS = 30_000L

/** Interrupted warm-ups (the engine could not run, or a sentence was cut short) before the gate stores a failed decision (#2370). */
internal const val SHERPA_SPEED_GATE_MAX_INTERRUPTIONS = 3

/**
 * The gate's stored decision: the high voice's median synthesis RTF, taken on [versionCode]. A null [medianRtf] records a
 * measurement that timed out or threw. It counts as slow, so the medium voice is used without measuring again. It is
 * reused until the app updates, when the next speech measures again.
 */
data class SherpaSpeedGateResult(val versionCode: Long, val medianRtf: Double?) {
    val slow: Boolean get() = medianRtf == null || medianRtf > SHERPA_SLOW_MEDIAN_RTF

    fun toStorage(): String = "versionCode=$versionCode;medianRtf=${medianRtf ?: FAILED_STORAGE}"

    companion object {
        private const val FAILED_STORAGE = "failed"

        fun fromStorage(value: String?): SherpaSpeedGateResult? {
            if (value == null) return null
            val fields = value.split(";").associate { part ->
                val (key, raw) = part.split("=", limit = 2).let { it[0] to it.getOrNull(1) }
                key to raw
            }
            val versionCode = fields["versionCode"]?.toLongOrNull() ?: return null
            val raw = fields["medianRtf"] ?: return null
            if (raw == FAILED_STORAGE) return SherpaSpeedGateResult(versionCode, null)
            val medianRtf = raw.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
            return SherpaSpeedGateResult(versionCode, medianRtf)
        }
    }
}

/** Median of the finite, non-negative RTFs, or null when none were measured. */
internal fun sherpaSpeedGateMedian(rtfs: List<Double>): Double? {
    val sorted = rtfs.filter { it.isFinite() && it >= 0.0 }.sorted()
    if (sorted.isEmpty()) return null
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
}

/**
 * The voice a reply uses without a per-request override. A user's explicit choice always wins. Without a stored decision
 * the medium voice is the safe default, once its pack is on disk (#2370). A stored decision picks the medium voice on a
 * slow device, and the high voice otherwise. Release builds only offer voices marked releaseVisible, so the medium voice
 * falls back to the high voice there until it is release-visible.
 */
internal fun sherpaVoiceFor(
    explicit: SherpaPiperVoice?,
    decision: SherpaSpeedGateResult?,
    mediumDownloaded: Boolean,
    isReleaseBuild: Boolean,
): SherpaPiperVoice {
    if (explicit != null) return explicit
    val wantsMedium = mediumDownloaded && (decision == null || decision.slow)
    return VoiceOutputPreferences.resolveReleaseBuildVoice(
        if (wantsMedium) SHERPA_SLOW_DEFAULT_VOICE else SHERPA_SPEED_GATE_VOICE,
        isReleaseBuild = isReleaseBuild,
    )
}

/**
 * Measures the high voice once per app version, off the speech path, and picks the default voice from the result (#2267,
 * #2370).
 *
 * [voiceForSpeech] never measures and never waits on a measurement. [measureIfUndecided] is the only measuring entry point;
 * the controller calls it in the background after a reply, and it does nothing when a decision is stored or an explicit
 * voice is chosen. A timed-out or failed measurement stores a failed decision (slow), so it is not run again this version.
 * An empty warm-up (the engine could not run, or a sentence was cut short) is an interruption: it stores nothing and is retried
 * after the next reply, up to [SHERPA_SPEED_GATE_MAX_INTERRUPTIONS] times per version.
 */
@Singleton
class SherpaSpeedGate(
    private val readExplicitVoice: suspend () -> SherpaPiperVoice?,
    private val readDecision: suspend () -> SherpaSpeedGateResult?,
    private val saveDecision: suspend (SherpaSpeedGateResult) -> Unit,
    private val versionCode: () -> Long,
    private val mediumDownloaded: () -> Boolean,
    private val requestMediumDownload: () -> Unit,
    private val isReleaseBuild: Boolean,
) {
    @Inject
    constructor(
        voiceOutputPreferences: VoiceOutputPreferences,
        @ApplicationContext context: Context,
        downloads: Provider<SherpaVoicePackDownloadManager>,
    ) : this(
        readExplicitVoice = voiceOutputPreferences::explicitSherpaVoice,
        readDecision = voiceOutputPreferences::sherpaSpeedGateResult,
        saveDecision = voiceOutputPreferences::setSherpaSpeedGateResult,
        versionCode = { context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode },
        mediumDownloaded = { SHERPA_SLOW_DEFAULT_VOICE.isDownloaded(context) },
        requestMediumDownload = { downloads.get().startDownload(SHERPA_SLOW_DEFAULT_VOICE) },
        isReleaseBuild = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0,
    )

    private val measuring = AtomicBoolean(false)
    private val downloadRequested = AtomicBoolean(false)

    // Interruptions counted for [interruptedVersion]. Only touched inside the measuring window, which orders the accesses.
    private var interruptions = 0
    private var interruptedVersion = -1L

    /**
     * Voice for a reply. Returns at once: with no stored decision it is the medium voice when its pack is on disk, else the
     * high voice (#2370).
     */
    suspend fun voiceForSpeech(): SherpaPiperVoice {
        val explicit = readExplicitVoice()
        if (explicit != null) return explicit
        val decision = readDecision()
        val mediumReady = mediumDownloaded()
        if (decision?.slow == true && !mediumReady && (!isReleaseBuild || SHERPA_SLOW_DEFAULT_VOICE.releaseVisible)) {
            if (downloadRequested.compareAndSet(false, true)) requestMediumDownload()
        }
        return sherpaVoiceFor(
            explicit = null,
            decision = decision,
            mediumDownloaded = mediumReady,
            isReleaseBuild = isReleaseBuild,
        )
    }

    /**
     * Measures the high voice when no decision is stored for this version and no explicit voice is chosen. [measure]
     * returns the warm-up RTFs. Single-flight: a call while one runs returns null at once. Returns the stored decision,
     * or null when nothing was stored.
     */
    suspend fun measureIfUndecided(measure: suspend () -> List<Double>): SherpaSpeedGateResult? {
        if (!measuring.compareAndSet(false, true)) return null
        try {
            if (readExplicitVoice() != null || readDecision() != null) return null
            return measureAndStore(measure)
        } finally {
            measuring.set(false)
        }
    }

    private suspend fun measureAndStore(measure: suspend () -> List<Double>): SherpaSpeedGateResult? {
        // Null: the warm-up timed out or threw. Both are recorded as slow so the measurement never runs again this version.
        val rtfs: List<Double>? = try {
            withTimeoutOrNull(SHERPA_SPEED_GATE_MEASURE_TIMEOUT_MS) { measure() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(SPEED_GATE_TAG, "Speed gate warm-up threw", e)
            null
        }
        if (rtfs == null) {
            Log.w(SPEED_GATE_TAG, "Speed gate warm-up timed out or failed; the medium voice is the default for this version")
            val failed = SherpaSpeedGateResult(versionCode = versionCode(), medianRtf = null)
            saveDecision(failed)
            return failed
        }
        val median = sherpaSpeedGateMedian(rtfs) ?: return interrupted()
        val result = SherpaSpeedGateResult(versionCode = versionCode(), medianRtf = median)
        Log.i(
            SPEED_GATE_TAG,
            "Speed gate: ${SHERPA_SPEED_GATE_VOICE.displayName} medianRtf=${"%.2f".format(java.util.Locale.ROOT, median)} " +
                "slow=${result.slow} default=${if (result.slow) SHERPA_SLOW_DEFAULT_VOICE.displayName else SHERPA_SPEED_GATE_VOICE.displayName}",
        )
        saveDecision(result)
        return result
    }

    /**
     * The warm-up produced no RTF. Each interruption is retried after the next reply; the last one of
     * [SHERPA_SPEED_GATE_MAX_INTERRUPTIONS] in a version stores a failed decision (slow), so it is not run again this version.
     */
    private suspend fun interrupted(): SherpaSpeedGateResult? {
        val version = versionCode()
        if (interruptedVersion != version) {
            interruptedVersion = version
            interruptions = 0
        }
        interruptions++
        if (interruptions < SHERPA_SPEED_GATE_MAX_INTERRUPTIONS) {
            Log.i(SPEED_GATE_TAG, "Speed gate: measurement interrupted, will retry")
            return null
        }
        Log.w(SPEED_GATE_TAG, "Speed gate: interrupted $interruptions times; the medium voice is the default for this version")
        val failed = SherpaSpeedGateResult(versionCode = version, medianRtf = null)
        saveDecision(failed)
        return failed
    }
}
