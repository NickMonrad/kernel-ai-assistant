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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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

/**
 * What one warm-up produced.
 * - [NotReady]: nothing could be measured (pack missing, engine would not load). Nothing is stored and nothing counts.
 * - [Failed]: the engine ran but timed out, threw, or returned no audio. Stored as a failed (slow) decision.
 * - [Measured]: one RTF per warm-up sentence.
 */
sealed interface SpeedGateWarmUp {
    object NotReady : SpeedGateWarmUp
    object Failed : SpeedGateWarmUp
    data class Measured(val rtfs: List<Double>) : SpeedGateWarmUp
}

/**
 * The gate's stored decision: the high voice's median synthesis RTF, taken on [versionCode] with the high voice pack in the
 * state [packStamp] identifies. A null [medianRtf] records a measurement that timed out, threw or produced no audio. It counts
 * as slow, so the medium voice is used without measuring again. It is reused until the app updates or the high voice pack
 * changes, when the next idle reply measures again.
 */
data class SherpaSpeedGateResult(val versionCode: Long, val medianRtf: Double?, val packStamp: String) {
    val slow: Boolean get() = medianRtf == null || medianRtf > SHERPA_SLOW_MEDIAN_RTF

    fun toStorage(): String =
        "versionCode=$versionCode;pack=$packStamp;medianRtf=${medianRtf ?: FAILED_STORAGE}"

    companion object {
        private const val FAILED_STORAGE = "failed"

        /** Null for a missing, malformed, or pre-pack-stamp record: such a record is measured again. */
        fun fromStorage(value: String?): SherpaSpeedGateResult? {
            if (value == null) return null
            val fields = value.split(";").associate { part ->
                val (key, raw) = part.split("=", limit = 2).let { it[0] to it.getOrNull(1) }
                key to raw
            }
            val versionCode = fields["versionCode"]?.toLongOrNull() ?: return null
            val pack = fields["pack"]?.takeIf { it.isNotEmpty() } ?: return null
            val raw = fields["medianRtf"] ?: return null
            if (raw == FAILED_STORAGE) return SherpaSpeedGateResult(versionCode, null, pack)
            val medianRtf = raw.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
            return SherpaSpeedGateResult(versionCode, medianRtf, pack)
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
 * Measures the high voice once per app version and pack, off the speech path, and picks the default voice from the result
 * (#2267, #2370).
 *
 * [voiceForSpeech] never measures and never waits on a measurement. [measureIfUndecided] is the only measuring entry point.
 * It waits until the engine and the reply path are idle, runs the warm-up, and discards the result if anything became busy
 * while it ran: a contended RTF is not a device speed. Only an uncontended result is stored.
 */
@Singleton
class SherpaSpeedGate(
    private val readExplicitVoice: suspend () -> SherpaPiperVoice?,
    private val readDecision: suspend () -> SherpaSpeedGateResult?,
    private val saveDecision: suspend (SherpaSpeedGateResult) -> Unit,
    private val versionCode: () -> Long,
    private val packStamp: () -> String,
    private val mediumDownloaded: () -> Boolean,
    private val isMediumDownloadSuppressed: suspend () -> Boolean,
    private val recordMediumDownloadRequested: suspend () -> Unit,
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
        packStamp = { SHERPA_SPEED_GATE_VOICE.installStamp(context) },
        mediumDownloaded = { SHERPA_SLOW_DEFAULT_VOICE.isDownloaded(context) },
        isMediumDownloadSuppressed = voiceOutputPreferences::isMediumDownloadSuppressed,
        recordMediumDownloadRequested = voiceOutputPreferences::recordMediumDownloadRequested,
        requestMediumDownload = { downloads.get().startDownload(SHERPA_SLOW_DEFAULT_VOICE) },
        isReleaseBuild = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0,
    )

    private val measuring = AtomicBoolean(false)
    private val downloadRequested = AtomicBoolean(false)

    /**
     * Voice for a reply. Returns at once: with no stored decision it is the medium voice when its pack is on disk, else the
     * high voice (#2370). A slow decision requests the medium pack once per process, unless the user deleted it (#2370).
     */
    suspend fun voiceForSpeech(): SherpaPiperVoice {
        val explicit = readExplicitVoice()
        if (explicit != null) return explicit
        val decision = readDecision()
        val mediumReady = mediumDownloaded()
        if (decision?.slow == true && !mediumReady && canRequestMediumDownload() && downloadRequested.compareAndSet(false, true)) {
            recordMediumDownloadRequested()
            requestMediumDownload()
        }
        return sherpaVoiceFor(
            explicit = null,
            decision = decision,
            mediumDownloaded = mediumReady,
            isReleaseBuild = isReleaseBuild,
        )
    }

    private suspend fun canRequestMediumDownload(): Boolean =
        (!isReleaseBuild || SHERPA_SLOW_DEFAULT_VOICE.releaseVisible) && !isMediumDownloadSuppressed()

    /**
     * Measures the high voice when no decision is stored for this version and pack, and no explicit voice is chosen.
     * [busy] is true while the engine or a reply is active. The gate waits for it to go idle, measures, and stores only if
     * [busy] stayed false for the whole measurement. Single-flight: a call while one runs returns null at once. Returns the
     * stored decision, or null when nothing was stored.
     */
    suspend fun measureIfUndecided(busy: Flow<Boolean>, measure: suspend () -> SpeedGateWarmUp): SherpaSpeedGateResult? {
        if (!measuring.compareAndSet(false, true)) return null
        try {
            if (readExplicitVoice() != null || readDecision() != null) return null
            if (isReleaseBuild && !SHERPA_SLOW_DEFAULT_VOICE.releaseVisible) return null
            busy.first { !it }
            return measureWhileIdle(busy, measure)
        } finally {
            measuring.set(false)
        }
    }

    private suspend fun measureWhileIdle(busy: Flow<Boolean>, measure: suspend () -> SpeedGateWarmUp): SherpaSpeedGateResult? =
        coroutineScope {
            val contended = AtomicBoolean(false)
            val watch: Job = launch(start = CoroutineStart.UNDISPATCHED) {
                busy.first { it }
                contended.set(true)
            }
            try {
                if (contended.get()) return@coroutineScope null
                val pack = packStamp()
                val outcome = try {
                    withTimeoutOrNull(SHERPA_SPEED_GATE_MEASURE_TIMEOUT_MS) { measure() } ?: SpeedGateWarmUp.Failed
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(SPEED_GATE_TAG, "Speed gate warm-up threw", e)
                    SpeedGateWarmUp.Failed
                }
                if (contended.get() || busy.first()) {
                    Log.i(SPEED_GATE_TAG, "Speed gate: reply overlapped the warm-up; result discarded, will measure again")
                    return@coroutineScope null
                }
                store(outcome, pack)
            } finally {
                watch.cancel()
            }
        }

    private suspend fun store(outcome: SpeedGateWarmUp, pack: String): SherpaSpeedGateResult? {
        when (outcome) {
            SpeedGateWarmUp.NotReady -> {
                Log.i(SPEED_GATE_TAG, "Speed gate: high voice not ready; nothing measured")
                return null
            }
            SpeedGateWarmUp.Failed -> return failed(pack)
            is SpeedGateWarmUp.Measured -> {
                val median = sherpaSpeedGateMedian(outcome.rtfs) ?: return failed(pack)
                val result = SherpaSpeedGateResult(versionCode = versionCode(), medianRtf = median, packStamp = pack)
                Log.i(
                    SPEED_GATE_TAG,
                    "Speed gate: ${SHERPA_SPEED_GATE_VOICE.displayName} medianRtf=${"%.2f".format(java.util.Locale.ROOT, median)} " +
                        "slow=${result.slow} default=${if (result.slow) SHERPA_SLOW_DEFAULT_VOICE.displayName else SHERPA_SPEED_GATE_VOICE.displayName}",
                )
                saveDecision(result)
                return result
            }
        }
    }

    private suspend fun failed(pack: String): SherpaSpeedGateResult {
        Log.w(SPEED_GATE_TAG, "Speed gate: warm-up failed; the medium voice is the default for this version")
        val result = SherpaSpeedGateResult(versionCode = versionCode(), medianRtf = null, packStamp = pack)
        saveDecision(result)
        return result
    }
}
