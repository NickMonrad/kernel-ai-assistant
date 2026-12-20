package com.kernel.ai.core.voice

import android.util.Log

/** A playback gap at least this long is attributed to its cause in the reply summary (#2839). */
internal const val CHUNK_GAP_CAUSE_THRESHOLD_MS = 500L

internal enum class GapCause { TEXT, SYNTHESIS }

/**
 * Attributes a gap before a chunk to the producer step that made it late (#2839). The text wait is the time the
 * producer waited for chat text; the synthesis time includes phonemising. The larger one is the cause; a tie goes
 * to synthesis, since that is the step the producer controls.
 */
internal fun attributeGap(textWaitMs: Long, synthMs: Long): GapCause =
    if (textWaitMs > synthMs) GapCause.TEXT else GapCause.SYNTHESIS

/** Producer-side timings of one chunk, plus the playback gap the meter recorded before it. */
internal data class ChunkTiming(
    val index: Int,
    val textWaitMs: Long,
    val synthMs: Long,
    val audioMs: Long,
    val queueDepth: Int,
    val gapMs: Long,
)

/**
 * Per-reply chunk timing log (#2839). Records come from the playback loop only, one reply at a time. Logs one line per
 * chunk and one summary per reply. Never logs reply text.
 */
internal class ChunkTimingSummary(
    private val engine: String,
    private val log: (String) -> Unit = { Log.i(TAG, it) },
) {
    private val records = mutableListOf<ChunkTiming>()

    /** Every chunk recorded so far, in playback order. */
    val chunkTimings: List<ChunkTiming> get() = records

    fun record(timing: ChunkTiming) {
        records += timing
        log(
            "${engine.lowercase()} chunk idx=${timing.index} textWaitMs=${timing.textWaitMs} " +
                "synthMs=${timing.synthMs} audioMs=${timing.audioMs} depth=${timing.queueDepth} gapMs=${timing.gapMs}",
        )
    }

    /** Reply summary: maxima, and the cause of each gap at or over the threshold. */
    fun summaryLine(): String {
        val maxText = records.maxOfOrNull { it.textWaitMs } ?: 0L
        val maxSynth = records.maxOfOrNull { it.synthMs } ?: 0L
        val causes = records
            .filter { it.gapMs >= CHUNK_GAP_CAUSE_THRESHOLD_MS }
            .joinToString(",") { "idx=${it.index}:gapMs=${it.gapMs}:${attributeGap(it.textWaitMs, it.synthMs).name.lowercase()}" }
        return "${engine.lowercase()} reply chunks=${records.size} maxTextWaitMs=$maxText maxSynthMs=$maxSynth " +
            "slowGaps=[${causes}]"
    }

    fun logSummary() {
        if (records.isNotEmpty()) log(summaryLine())
    }

    private companion object {
        const val TAG = "KernelAI"
    }
}
