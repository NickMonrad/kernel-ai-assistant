package com.kernel.ai.core.voice

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.PowerManager
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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

/**
 * Median synthesis RTF of the high voice above which the device counts as slow (#2267).
 * Set between the measured fast and slow phones: the S23U measured 0.50 to 0.51 (three clean runs), the S21 0.71 to 0.73.
 * The 0.96 S23U figure came from a Gemma load competing for the CPU and is not a device speed (#2267 comments).
 */
internal const val SHERPA_SLOW_MEDIAN_RTF = 0.6

/**
 * Applies the speed gate decision (#2267, Build 14). On, a slow phone defaults to the medium voice when its pack is on disk,
 * and a fast phone keeps the high voice. Off, the gate only measures and logs (shadow mode) and the high voice is used.
 */
const val SHERPA_SPEED_GATE_APPLY_DECISION = true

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
 * Longest the speed gate waits for its warm-up, engine load included. Each native sentence gets only the time left
 * (see measureWarmUpRtfs), so the warm-up returns at this bound. A native call that outlives its own budget keeps the CPU
 * until it returns; the watchdog bounds how long the warm-up waits for it, not the CPU (#2267).
 */
internal const val SHERPA_SPEED_GATE_MEASURE_TIMEOUT_MS = 30_000L

/** Idle time the gate needs before it measures: busy must stay false this long after the last reply or load (#2267). */
internal const val SHERPA_SPEED_GATE_SETTLE_MS = 15_000L

/** Discarded measurements allowed per process; after that the gate stops measuring until the next app start (#2267). */
internal const val SHERPA_SPEED_GATE_MAX_DISCARDED_ATTEMPTS = 3

/**
 * What one warm-up produced.
 * - [NotReady]: nothing could be measured (pack missing, engine would not load, or contention stopped it). Nothing is stored.
 * - [Failed]: the engine ran but timed out, threw, or returned no audio.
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
 * The voice a reply uses without a per-request override. A user's explicit choice always wins. With [applyDecision] off the
 * gate never changes the voice: the high voice is used (shadow mode, #2267). With it on, the medium voice is the safe default
 * while no decision is stored and its pack is on disk (#2370), and a slow decision picks it. Release builds only offer voices
 * marked releaseVisible; Jenny (Dioco) is release-visible under the owner decision of 13 Dec 2026, so release builds pick it
 * the same way as debug builds. If the medium voice is ever hidden again, the release guards fall back to the high voice.
 */
internal fun sherpaVoiceFor(
    explicit: SherpaPiperVoice?,
    decision: SherpaSpeedGateResult?,
    mediumDownloaded: Boolean,
    isReleaseBuild: Boolean,
    applyDecision: Boolean,
): SherpaPiperVoice {
    if (explicit != null) return explicit
    val wantsMedium = applyDecision && mediumDownloaded && (decision == null || decision.slow)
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
 * It waits until the engine and the reply path have been idle for [settleMs], checks the device is not hot, runs the warm-up,
 * and discards the result if anything became busy while it ran: a contended RTF is not a device speed. A decision, fast or
 * slow, is stored only when two consecutive idle measurements agree; on disagreement the newer result replaces the candidate.
 */
@Singleton
class SherpaSpeedGate(
    private val readExplicitVoice: suspend () -> SherpaPiperVoice?,
    private val readDecision: suspend () -> SherpaSpeedGateResult?,
    private val saveDecision: suspend (SherpaSpeedGateResult) -> Unit,
    private val readCandidate: suspend () -> SherpaSpeedGateResult?,
    private val saveCandidate: suspend (SherpaSpeedGateResult?) -> Unit,
    private val versionCode: () -> Long,
    private val packStamp: () -> String,
    private val mediumDownloaded: () -> Boolean,
    private val isMediumDownloadSuppressed: suspend () -> Boolean,
    private val recordMediumDownloadRequested: suspend () -> Unit,
    private val requestMediumDownload: () -> Unit,
    private val thermalStatus: () -> Int,
    private val isReleaseBuild: Boolean,
    private val applyDecision: Boolean = SHERPA_SPEED_GATE_APPLY_DECISION,
    private val settleMs: Long = SHERPA_SPEED_GATE_SETTLE_MS,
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
        readCandidate = voiceOutputPreferences::sherpaSpeedGateCandidate,
        saveCandidate = voiceOutputPreferences::setSherpaSpeedGateCandidate,
        versionCode = { context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode },
        packStamp = { SHERPA_SPEED_GATE_VOICE.installStamp(context) },
        mediumDownloaded = { SHERPA_SLOW_DEFAULT_VOICE.isDownloaded(context) },
        isMediumDownloadSuppressed = voiceOutputPreferences::isMediumDownloadSuppressed,
        recordMediumDownloadRequested = voiceOutputPreferences::recordMediumDownloadRequested,
        requestMediumDownload = { downloads.get().startDownload(SHERPA_SLOW_DEFAULT_VOICE) },
        thermalStatus = { context.getSystemService(PowerManager::class.java).currentThermalStatus },
        isReleaseBuild = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0,
    )

    private val measuring = AtomicBoolean(false)
    private val downloadRequested = AtomicBoolean(false)
    private val discardedAttempts = AtomicInteger(0)

    /**
     * Voice for a reply. Returns at once. With [applyDecision] on it is the medium voice when no decision is stored and its
     * pack is on disk, else the high voice (#2370). A slow decision requests the medium pack once per process, unless the user
     * removed it (#2370).
     */
    suspend fun voiceForSpeech(): SherpaPiperVoice {
        val explicit = readExplicitVoice()
        if (explicit != null) return explicit
        val decision = readDecision()
        val mediumReady = mediumDownloaded()
        if (applyDecision && decision?.slow == true && !mediumReady && canRequestMediumDownload() &&
            downloadRequested.compareAndSet(false, true)
        ) {
            recordMediumDownloadRequested()
            requestMediumDownload()
        }
        return sherpaVoiceFor(
            explicit = null,
            decision = decision,
            mediumDownloaded = mediumReady,
            isReleaseBuild = isReleaseBuild,
            applyDecision = applyDecision,
        )
    }

    private suspend fun canRequestMediumDownload(): Boolean =
        (!isReleaseBuild || SHERPA_SLOW_DEFAULT_VOICE.releaseVisible) && !isMediumDownloadSuppressed()

    /**
     * Measures the high voice when no decision is stored for this version and pack, and no explicit voice is chosen.
     * [busy] is true while the engine is not ready, a reply is active, or the model generates. The gate waits until [busy] has
     * stayed false for [settleMs], skips the measurement while the device is hot, and stores only if [busy] stayed false for
     * the whole measurement. [measure] gets a `shouldContinue` check it must consult before each sentence; false means
     * contention, and the warm-up returns NotReady. Single-flight: a call while one runs returns null at once. At most
     * [SHERPA_SPEED_GATE_MAX_DISCARDED_ATTEMPTS] contended measurements are made per process. Returns the stored decision,
     * or null when nothing was stored.
     */
    suspend fun measureIfUndecided(
        busy: Flow<Boolean>,
        measure: suspend (shouldContinue: () -> Boolean) -> SpeedGateWarmUp,
    ): SherpaSpeedGateResult? {
        if (!measuring.compareAndSet(false, true)) return null
        try {
            if (alreadyDecided()) return null
            if (isReleaseBuild && !SHERPA_SLOW_DEFAULT_VOICE.releaseVisible) return null
            if (discardedAttempts.get() >= SHERPA_SPEED_GATE_MAX_DISCARDED_ATTEMPTS) return null
            awaitSettled(busy)
            // A voice picked or a decision stored during the wait settles it: no measurement (#2370).
            if (alreadyDecided()) return null
            if (thermalStatus() >= PowerManager.THERMAL_STATUS_MODERATE) {
                Log.i(SPEED_GATE_TAG, "Speed gate: device is hot; measuring later")
                return null
            }
            return measureWhileIdle(busy, measure)
        } finally {
            measuring.set(false)
        }
    }

    /** Returns once [busy] has been false for [settleMs] in a row, so a measurement never starts inside a reply or a load (#2267). */
    private suspend fun awaitSettled(busy: Flow<Boolean>) {
        do {
            busy.first { !it }
        } while (withTimeoutOrNull(settleMs) { busy.first { it } } != null)
    }

    /** A voice picked by the user, or a decision already stored for this version and pack, means no measurement (#2370). */
    private suspend fun alreadyDecided(): Boolean = readExplicitVoice() != null || readDecision() != null

    private suspend fun measureWhileIdle(
        busy: Flow<Boolean>,
        measure: suspend (shouldContinue: () -> Boolean) -> SpeedGateWarmUp,
    ): SherpaSpeedGateResult? =
        coroutineScope {
            val contended = AtomicBoolean(false)
            val watch: Job = launch(start = CoroutineStart.UNDISPATCHED) {
                busy.first { it }
                contended.set(true)
            }
            try {
                val pack = packStamp()
                val outcome = try {
                    withTimeoutOrNull(SHERPA_SPEED_GATE_MEASURE_TIMEOUT_MS) { measure { !contended.get() } }
                        ?: SpeedGateWarmUp.Failed
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(SPEED_GATE_TAG, "Speed gate warm-up threw", e)
                    SpeedGateWarmUp.Failed
                }
                if (contended.get() || busy.first()) {
                    discardedAttempts.incrementAndGet()
                    Log.i(SPEED_GATE_TAG, "Speed gate: reply overlapped the warm-up; result discarded, will measure again")
                    return@coroutineScope null
                }
                store(outcome, pack)
            } finally {
                watch.cancel()
            }
        }

    private suspend fun store(outcome: SpeedGateWarmUp, pack: String): SherpaSpeedGateResult? {
        val result = when (outcome) {
            SpeedGateWarmUp.NotReady -> {
                Log.i(SPEED_GATE_TAG, "Speed gate: high voice not ready; nothing measured")
                return null
            }
            SpeedGateWarmUp.Failed -> {
                Log.w(SPEED_GATE_TAG, "Speed gate: warm-up failed")
                SherpaSpeedGateResult(versionCode = versionCode(), medianRtf = null, packStamp = pack)
            }
            is SpeedGateWarmUp.Measured -> {
                val median = sherpaSpeedGateMedian(outcome.rtfs)
                val result = SherpaSpeedGateResult(versionCode = versionCode(), medianRtf = median, packStamp = pack)
                Log.i(
                    SPEED_GATE_TAG,
                    "Speed gate: ${SHERPA_SPEED_GATE_VOICE.displayName} " +
                        "medianRtf=${median?.let { "%.2f".format(java.util.Locale.ROOT, it) } ?: "none"} " +
                        "slow=${result.slow} applied=$applyDecision",
                )
                result
            }
        }
        return record(result)
    }

    /**
     * Stores a decision only when two consecutive idle measurements of the same version and pack agree, fast or slow, so one
     * loaded or hot window cannot pick a voice (#2267). On disagreement the newer result replaces the candidate. A confirmed
     * slow decision keeps the minimum of the two medians; a confirmed fast decision keeps the maximum.
     */
    private suspend fun record(result: SherpaSpeedGateResult): SherpaSpeedGateResult? {
        val earlier = readCandidate()?.takeIf {
            it.versionCode == result.versionCode && it.packStamp == result.packStamp
        }
        if (earlier == null || earlier.slow != result.slow) {
            saveCandidate(result)
            Log.i(SPEED_GATE_TAG, "Speed gate: result held (slow=${result.slow}); the next idle measurement decides")
            return null
        }
        val medians = listOfNotNull(earlier.medianRtf, result.medianRtf)
        val confirmed = SherpaSpeedGateResult(
            versionCode = result.versionCode,
            medianRtf = if (result.slow) medians.minOrNull() else medians.maxOrNull(),
            packStamp = result.packStamp,
        )
        saveCandidate(null)
        saveDecision(confirmed)
        return confirmed
    }
}
