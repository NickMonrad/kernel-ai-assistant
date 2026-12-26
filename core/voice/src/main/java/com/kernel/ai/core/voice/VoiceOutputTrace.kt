package com.kernel.ai.core.voice

import android.util.Log

/**
 * Counts playback starvation for one reply from an audio clock model: each waveform plays for its own length after
 * the later of its arrival and the end of the previous waveform. A waveform that arrives after the previous one would
 * have finished is a gap. Arrivals inside [THRESHOLD_NANOS] are scheduling jitter and are not counted.
 */
internal class PlaybackGapMeter(private val sampleRate: Int) {
    private var playedUntil = 0L
    /** End of the audio played so far on the model in [onWaveform]; the next chunk's gap starts here. */
    val playedUntilNanos: Long get() = playedUntil
    var chunks = 0
        private set
    var gaps = 0
        private set
    var maxGapNanos = 0L
        private set
    var totalGapNanos = 0L
        private set

    /** Records one waveform that arrived at [arrivalNanos]. Returns the gap before it, 0 when none was counted. */
    fun onWaveform(arrivalNanos: Long, sampleCount: Int): Long {
        var gap = 0L
        if (chunks > 0 && arrivalNanos - playedUntil >= THRESHOLD_NANOS) {
            gap = arrivalNanos - playedUntil
            gaps++
            totalGapNanos += gap
            if (gap > maxGapNanos) maxGapNanos = gap
        }
        val start = maxOf(arrivalNanos, playedUntil)
        playedUntil = start + sampleCount.toLong() * NANOS_PER_SECOND / sampleRate
        chunks++
        return gap
    }

    companion object {
        const val THRESHOLD_NANOS = 20_000_000L
        private const val NANOS_PER_SECOND = 1_000_000_000L
    }
}

/**
 * Trace of what each voice output engine starts speaking, and when.
 *
 * The `speaking_started` lines are debug-only: they are written only when [enabled] is set
 * (debug builds) and the `KernelAI_TTS` log property is on. The epoch-stamped `SpeakingStarted`
 * line from [logSpeakingStarted] carries no text and is always logged.
 *
 * Used by the #1736 showcase capture runner, which reads `adb logcat -s KernelAI_TTS` to
 * regenerate Jandal's spoken replies with the same voice and place them at the moment
 * playback started (Android does not let other apps record USAGE_ASSISTANT audio).
 *
 * One line per chunk, logged when that chunk starts playing, so a streamed reply gives one
 * line per sentence with its own start time. Both gates must be open for the text lines:
 * - [enabled], which the app sets only in debug builds;
 * - the log property, which only the capture runner sets
 *   (`adb shell setprop log.tag.KernelAI_TTS DEBUG`). An ordinary debug build therefore never
 *   writes spoken text to logcat, so it can't end up in a shared diagnostic export.
 */
object VoiceOutputTrace {
    const val TAG = "KernelAI_TTS"

    /** logcat drops the tail of entries over ~4 KB; longer text is split into numbered parts. */
    internal const val MAX_TEXT_PER_LINE = 3000

    @Volatile
    var enabled: Boolean = false

    /** Test seam; production writes to logcat. */
    @Volatile
    internal var sink: ((String) -> Unit)? = null

    /** Test seam for [logSpeakingStarted]; production writes to logcat. */
    @Volatile
    internal var startSink: ((String) -> Unit)? = null

    /**
     * `speaking_started engine=<e> chars=<n> part=<i>/<k> text=<text>`, where `chars` is the
     * length of the whole (whitespace-collapsed) text and the parts join back to it.
     */
    internal fun lines(engine: String, text: String): List<String> {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        val parts = if (clean.isEmpty()) listOf("") else clean.chunked(MAX_TEXT_PER_LINE)
        return parts.mapIndexed { i, part ->
            "speaking_started engine=$engine chars=${clean.length} part=${i + 1}/${parts.size} text=$part"
        }
    }

    fun speakingStarted(engine: String, text: String) {
        if (!enabled) return
        val testSink = sink
        if (testSink != null) {
            lines(engine, text).forEach(testSink)
        } else if (Log.isLoggable(TAG, Log.DEBUG)) {
            lines(engine, text).forEach { Log.d(TAG, it) }
        }
    }

    /**
     * Epoch-stamped `KernelAI` log at the moment playback starts (#1872). Carries only the engine
     * and character count, never the text, so it is safe in ordinary logs and measurable with
     * `adb logcat -v epoch -s KernelAI`.
     */
    fun logSpeakingStarted(engine: String, chars: Int) {
        val line = "SpeakingStarted engine=$engine chars=$chars epochMs=${System.currentTimeMillis()}"
        val testSink = startSink
        if (testSink != null) testSink(line) else Log.i("KernelAI", line)
    }

    /** MemAvailable in MiB, read the same way as the reply-time gate. Null when /proc/meminfo is unreadable. */
    fun memAvailableMiB(): Long? = runCatching {
        java.io.File("/proc/meminfo").useLines { lines ->
            lines.firstOrNull { it.startsWith("MemAvailable:") }
                ?.split(Regex("\\s+"))?.getOrNull(1)?.toLongOrNull()
        }
    }.getOrNull()?.div(1024L)

    /** Process resident set (VmRSS) and peak (VmHWM) in MiB from /proc/self/status. Null fields when unreadable. */
    data class ProcMem(val rssMb: Long?, val hwmMb: Long?)

    /** Compiled once: /proc/self/status lines look like `VmRSS:    12345 kB`. */
    private val PROC_STATUS_KB = Regex("^(VmRSS|VmHWM):\\s+(\\d+) kB", RegexOption.MULTILINE)

    fun procMem(): ProcMem = runCatching {
        var rss: Long? = null
        var hwm: Long? = null
        for (match in PROC_STATUS_KB.findAll(java.io.File("/proc/self/status").readText())) {
            val mb = match.groupValues[2].toLong() / 1024L
            if (match.groupValues[1] == "VmRSS") rss = mb else hwm = mb
        }
        ProcMem(rss, hwm)
    }.getOrDefault(ProcMem(null, null))

    /**
     * First audio, split in two: [firstSentenceMs] is request to the first complete sentence text, and the
     * sentence-to-PCM part is the difference. Null when the sentence time was not recorded.
     */
    internal fun firstAudioLine(
        engine: String,
        elapsedMs: Long,
        firstSentenceMs: Long?,
        proc: ProcMem,
        chunkSynthMs: Long? = null,
        chunkAudioMs: Long? = null,
    ): String =
        "TTS first audio engine=$engine ms=$elapsedMs firstSentenceMs=${firstSentenceMs ?: "?"} " +
            "sentenceToPcmMs=${firstSentenceMs?.let { elapsedMs - it } ?: "?"} " +
            "chunkSynthMs=${chunkSynthMs ?: "?"} chunkAudioMs=${chunkAudioMs ?: "?"} " +
            "rssMb=${proc.rssMb ?: "?"} hwmMb=${proc.hwmMb ?: "?"}"

    /** One starvation of the playback track: the next PCM was not ready when the previous one finished. */
    internal fun gapLine(engine: String, gapMs: Long): String = "TTS gap engine=$engine gapMs=$gapMs"

    /**
     * One line per reply, after its playback ends. `chunks` counts waveforms the playback loop received for the track
     * (not synthesis calls). `gaps` counts starvations of at least [PlaybackGapMeter.THRESHOLD_NANOS]. `underruns` is the hardware
     * track's own underrun count (0 when the track does not report one).
     */
    internal fun replySummaryLine(
        engine: String,
        chunks: Int,
        gaps: Int,
        maxGapMs: Long,
        totalGapMs: Long,
        underruns: Int,
    ): String =
        "TTS reply engine=$engine chunks=$chunks gaps=$gaps maxGapMs=$maxGapMs totalGapMs=$totalGapMs underruns=$underruns"

    internal fun loadLine(
        engine: String,
        memBefore: Long?,
        memAfter: Long?,
        procBefore: ProcMem,
        procAfter: ProcMem,
        elapsedMs: Long,
    ): String =
        "TTS load engine=$engine memAvailBefore=${memBefore ?: "?"} memAvailAfter=${memAfter ?: "?"} " +
            "rssBeforeMb=${procBefore.rssMb ?: "?"} rssAfterMb=${procAfter.rssMb ?: "?"} " +
            "hwmBeforeMb=${procBefore.hwmMb ?: "?"} hwmAfterMb=${procAfter.hwmMb ?: "?"} ms=$elapsedMs"

    /**
     * Time from the reply's request to its first PCM write, with process memory at that moment. [firstSentenceAtNanos]
     * is when the first complete sentence text was ready (0 when not recorded). Engine id is lowercase.
     */
    fun logFirstAudio(
        engine: String,
        requestedAtNanos: Long,
        firstSentenceAtNanos: Long,
        chunkSynthMs: Long? = null,
        chunkAudioMs: Long? = null,
    ) {
        val elapsedMs = (System.nanoTime() - requestedAtNanos) / 1_000_000L
        val sentenceMs = firstSentenceAtNanos.takeIf { it > 0L }?.let { (it - requestedAtNanos) / 1_000_000L }
        Log.i("KernelAI", firstAudioLine(engine, elapsedMs, sentenceMs, procMem(), chunkSynthMs, chunkAudioMs))
    }

    fun logGap(engine: String, gapNanos: Long) {
        Log.i("KernelAI", gapLine(engine, gapNanos / 1_000_000L))
    }

    internal fun logReplySummary(engine: String, meter: PlaybackGapMeter, underruns: Int) {
        Log.i(
            "KernelAI",
            replySummaryLine(
                engine,
                meter.chunks,
                meter.gaps,
                meter.maxGapNanos / 1_000_000L,
                meter.totalGapNanos / 1_000_000L,
                underruns,
            ),
        )
    }

    /** Engine load: MemAvailable and process memory before (read by the caller) and after, plus load time. */
    fun logLoad(engine: String, memBefore: Long?, procBefore: ProcMem, loadStartNanos: Long) {
        Log.i(
            "KernelAI",
            loadLine(
                engine,
                memBefore,
                memAvailableMiB(),
                procBefore,
                procMem(),
                (System.nanoTime() - loadStartNanos) / 1_000_000L,
            ),
        )
    }

    /** Epoch-stamped `KernelAI` log when playback stops (#2241). Engine name only, never text. */
    fun logSpeakingStopped(engine: String) {
        val line = "SpeakingStopped engine=$engine epochMs=${System.currentTimeMillis()}"
        val testSink = startSink
        if (testSink != null) testSink(line) else Log.i("KernelAI", line)
    }
}
