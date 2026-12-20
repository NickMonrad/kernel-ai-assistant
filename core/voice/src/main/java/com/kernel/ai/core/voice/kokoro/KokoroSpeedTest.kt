package com.kernel.ai.core.voice.kokoro

import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException

/** Result of Settings "Test voice speed" (#2117). Measured runs never play audio. */
sealed interface KokoroSpeedResult {
    /**
     * [realTimeFactor] is synthesis time ÷ audio length: 1.0 means audio is made exactly as fast as it plays.
     * [firstChunkSeconds] is time from the start of the run to the first chunk being ready.
     * [peakMemoryMb] is the process VmHWM after the run, or null when /proc is unreadable.
     * [memoryDetails] is the free-memory figures the check read before it ran; null when no check ran.
     */
    data class Measured(
        val audioSeconds: Double,
        val synthesisSeconds: Double,
        val firstChunkSeconds: Double,
        val peakMemoryMb: Long?,
        val runs: List<Run> = emptyList(),
        val medianRealTimeFactor: Double = synthesisSeconds / audioSeconds,
        val medianFirstChunkSeconds: Double = firstChunkSeconds,
        val stoppedEarly: Boolean = false,
        val memoryDetails: String? = null,
        /** True when the median sat just over the limit and one more pass was made before deciding (#2460). */
        val remeasured: Boolean = false,
        /** Discarded warm-up pass's RTF, logged only (#2460). */
        val warmUpRealTimeFactor: Double? = null,
    ) : KokoroSpeedResult {
        data class Run(
            val audioSeconds: Double,
            val synthesisSeconds: Double,
            val firstChunkSeconds: Double,
        ) {
            val realTimeFactor: Double get() = synthesisSeconds / audioSeconds
        }

        val realTimeFactor: Double get() = medianRealTimeFactor

        /** Shared by every engine's speed gate (Kokoro #2117, Inflect #2494): the median must be at or under [maxRtf]. */
        fun allowsWithin(maxRtf: Double): Boolean = medianRealTimeFactor <= maxRtf
        val allowsKokoro: Boolean get() = allowsWithin(KOKORO_SELECT_MAX_MEDIAN_RTF)
    }
    /**
     * [memoryShort]: no load was attempted because of free memory; [details] are the numbers the gate read.
     * [timedOut]: the check did not finish within its bound (#2840); no speed verdict.
     */
    data class Unavailable(
        val message: String,
        val details: String? = null,
        val memoryShort: Boolean = false,
        val timedOut: Boolean = false,
    ) : KokoroSpeedResult
}

/**
 * Kokoro is selected only when the median real-time factor is at or under this (#2117). Raised from 0.70 to 0.75 (#2522):
 * the S23U's own run-to-run noise (0.68 to 0.72) straddled 0.70.
 */
const val KOKORO_SELECT_MAX_MEDIAN_RTF = 0.75
const val KOKORO_SPEED_TEST_RUNS = 3

/** Width of the re-measure band above the limit (#2460). A median in (limit, limit + band] gets one more pass. */
const val KOKORO_REMEASURE_BAND = 0.08

/**
 * True when [medianRtf] is over [maxRtf] but within [KOKORO_REMEASURE_BAND] of it, so one more pass could change the
 * verdict (#2460). With the 0.75 limit the band is 0.75 to 0.83 (#2522). The upper edge gets a small epsilon: 0.70 + 0.08
 * is 0.7799999... in doubles, which would otherwise drop a median of exactly 0.78 out of the band.
 */
internal fun kokoroNeedsRemeasure(medianRtf: Double, maxRtf: Double): Boolean =
    medianRtf > maxRtf && medianRtf <= maxRtf + KOKORO_REMEASURE_BAND + KOKORO_REMEASURE_EDGE_EPSILON

private const val KOKORO_REMEASURE_EDGE_EPSILON = 1e-9

/**
 * One logcat line per speed check (#2460): every timed pass, the median, the threshold, the verdict, and the memory the
 * gate read ([KokoroSpeedResult.Measured.memoryDetails] or [KokoroSpeedResult.Unavailable.details]), and the thermal
 * status [thermal] (`thermalLogFields`, #2594) so a heat slowdown reads apart from a memory one. [label] names the engine
 * ("Kokoro check:" or "Inflect check:").
 */
internal fun kokoroSpeedCheckLogLine(result: KokoroSpeedResult, maxRtf: Double, thermal: String, label: String = "Kokoro check:"): String = when (result) {
    is KokoroSpeedResult.Measured -> {
        val passes = result.runs.joinToString(separator = ",", prefix = "[", postfix = "]") { String.format(Locale.ROOT, "%.3f", it.realTimeFactor) }
        val verdict = if (result.allowsWithin(maxRtf)) "pass" else "too_slow"
        String.format(
            Locale.ROOT,
            "%s warmUp=%s passes=%s median=%.3f threshold=%.2f remeasured=%b stoppedEarly=%b verdict=%s memory=[%s] %s",
            label,
            result.warmUpRealTimeFactor?.let { String.format(Locale.ROOT, "%.3f", it) } ?: "none",
            passes,
            result.medianRealTimeFactor,
            maxRtf,
            result.remeasured,
            result.stoppedEarly,
            verdict,
            result.memoryDetails.orEmpty(),
            thermal,
        )
    }
    is KokoroSpeedResult.Unavailable ->
        "$label unavailable memoryShort=${result.memoryShort} message=\"${result.message}\" memory=[${result.details.orEmpty()}] $thermal"
}

internal fun aggregateKokoroSpeedRuns(
    runs: List<KokoroSpeedResult.Measured.Run>,
    peakMemoryMb: Long?,
    engineName: String = "Kokoro",
): KokoroSpeedResult {
    if (runs.isEmpty()) return KokoroSpeedResult.Unavailable("$engineName produced no audio for the speed test.")
    fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2
    }
    val medianRtf = median(runs.map { it.realTimeFactor })
    val medianFirstChunk = median(runs.map { it.firstChunkSeconds })
    return KokoroSpeedResult.Measured(
        audioSeconds = runs.map { it.audioSeconds }.average(),
        synthesisSeconds = runs.map { it.synthesisSeconds }.average(),
        firstChunkSeconds = medianFirstChunk,
        peakMemoryMb = peakMemoryMb,
        runs = runs,
        medianRealTimeFactor = medianRtf,
        medianFirstChunkSeconds = medianFirstChunk,
    )
}

/** Fixed passage, one sentence per entry: a reply is phonemised one sentence at a time, so the test is too. */
internal val KOKORO_SPEED_TEST_SENTENCES: List<String> = listOf(
    "Jandal reads replies aloud on this phone.",
    "Speech should keep pace with the words, so the first sentence starts quickly and the rest follows without a gap.",
    "Longer replies are split into sentences, and each sentence is made while the previous one plays.",
)

/**
 * Makes [KOKORO_SPEED_TEST_RUNS] passes over [sentences], phonemising and synthesising each sentence on its own as a
 * reply does; phonemising counts as making audio. [ensureActive] runs before every chunk, so leaving Settings stops the
 * test after the chunk in progress. A failure of any kind, including a native OutOfMemoryError, becomes Unavailable.
 * Clock and engine calls are injected so the timing logic is testable without ExecuTorch.
 */
internal fun measureKokoroSpeed(
    sentences: List<String>,
    splitText: (String) -> List<String>,
    synthesizeChunk: (String) -> FloatArray,
    sampleRate: Int,
    peakMemoryMb: () -> Long?,
    ensureActive: () -> Unit = {},
    runs: Int = KOKORO_SPEED_TEST_RUNS,
    selectMaxRtf: Double = KOKORO_SELECT_MAX_MEDIAN_RTF,
    onRun: (run: Int, runs: Int) -> Unit = { _, _ -> },
    nanoTime: () -> Long = System::nanoTime,
    engineName: String = "Kokoro",
): KokoroSpeedResult {
    val measured = ArrayList<KokoroSpeedResult.Measured.Run>(runs + 1)
    var stoppedEarly = false
    var warmUpRtf: Double? = null
    var remeasured = false
    try {
        // One pass before the timed ones, discarded: it pays the first-run costs that would skew pass 1 (#2460).
        // Reported as run 0 so the progress line can say "Warming up" rather than count it as a timed pass.
        onRun(0, runs)
        val warmUp = timeOneSpeedRun(sentences, splitText, synthesizeChunk, sampleRate, ensureActive, nanoTime)
            ?: return KokoroSpeedResult.Unavailable("$engineName produced no audio for the speed test.")
        warmUpRtf = warmUp.realTimeFactor
        for (pass in 1..runs) {
            onRun(pass, runs)
            measured += timeOneSpeedRun(sentences, splitText, synthesizeChunk, sampleRate, ensureActive, nanoTime)
                ?: return KokoroSpeedResult.Unavailable("$engineName produced no audio for the speed test.")
            // Two runs both over the limit put the median of three over it too, so a third pass cannot change the verdict.
            if (pass == 2 && runs > 2 && measured.all { it.realTimeFactor > selectMaxRtf }) {
                stoppedEarly = true
                break
            }
        }
        // Re-measure (#2460): a one-sided second chance. Only a median over the limit but within
        // KOKORO_REMEASURE_BAND of it gets one more timed pass, and the verdict then uses every timed run. It never
        // re-runs a pass that passed, and it does not apply to a median above the band. It also covers an early stop:
        // two runs can average into the band, and the extra pass is then the third run.
        val median = aggregateKokoroSpeedRuns(measured, peakMemoryMb = null, engineName = engineName)
        if (median is KokoroSpeedResult.Measured && kokoroNeedsRemeasure(median.medianRealTimeFactor, selectMaxRtf)) {
            val extra = measured.size + 1
            onRun(extra, extra)
            measured += timeOneSpeedRun(sentences, splitText, synthesizeChunk, sampleRate, ensureActive, nanoTime)
                ?: return KokoroSpeedResult.Unavailable("$engineName produced no audio for the speed test.")
            remeasured = true
            stoppedEarly = false
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        return KokoroSpeedResult.Unavailable("$engineName speed test failed: ${error.message}")
    }
    val result = aggregateKokoroSpeedRuns(measured, peakMemoryMb(), engineName)
    return if (result is KokoroSpeedResult.Measured) {
        result.copy(stoppedEarly = stoppedEarly, remeasured = remeasured, warmUpRealTimeFactor = warmUpRtf)
    } else {
        result
    }
}

/** One pass over [sentences]; null when the pass produced no samples. */
private fun timeOneSpeedRun(
    sentences: List<String>,
    splitText: (String) -> List<String>,
    synthesizeChunk: (String) -> FloatArray,
    sampleRate: Int,
    ensureActive: () -> Unit,
    nanoTime: () -> Long,
): KokoroSpeedResult.Measured.Run? {
    val start = nanoTime()
    var firstChunkNanos = -1L
    var samples = 0L
    sentences.forEach { sentence ->
        splitText(sentence).forEach { chunk ->
            ensureActive()
            samples += synthesizeChunk(chunk).size
            if (firstChunkNanos < 0L) firstChunkNanos = nanoTime() - start
        }
    }
    val elapsedNanos = nanoTime() - start
    if (samples == 0L) return null
    return KokoroSpeedResult.Measured.Run(
        audioSeconds = samples.toDouble() / sampleRate,
        synthesisSeconds = elapsedNanos / NANOS_PER_SECOND,
        firstChunkSeconds = firstChunkNanos / NANOS_PER_SECOND,
    )
}

/** Reads VmHWM (peak resident set, kB) from a /proc/self/status body. */
internal fun parseVmHwmMb(status: String): Long? {
    val kilobytes = status.lineSequence()
        .firstOrNull { it.startsWith("VmHWM:") }
        ?.substringAfter(':')
        ?.trim()
        ?.substringBefore(' ')
        ?.toLongOrNull()
        ?: return null
    return kilobytes / KB_PER_MB
}

internal fun readPeakMemoryMb(): Long? = try {
    parseVmHwmMb(File("/proc/self/status").readText())
} catch (_: IOException) {
    null
}

private const val NANOS_PER_SECOND = 1_000_000_000.0
private const val KB_PER_MB = 1024L
