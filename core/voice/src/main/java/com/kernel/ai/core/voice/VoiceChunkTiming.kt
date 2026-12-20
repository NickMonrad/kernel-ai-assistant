package com.kernel.ai.core.voice

import android.util.Log

/** A playback gap at least this long is attributed to its cause in the reply summary (#2839). */
internal const val CHUNK_GAP_CAUSE_THRESHOLD_MS = 500L

internal enum class GapCause {
    /** The producer waited for chat text before this chunk. */
    TEXT,
    /** The producer's synthesis (including phonemising) was the slow step. */
    SYNTHESIS,
    /** The chunk was ready, or the producer's timings do not explain the gap: the consumer (playback) stalled. */
    PLAYBACK,
}

/**
 * Attributes a playback gap before a chunk (#2839). Inputs:
 * - [readyBeforeGapStart]: the chunk was ready before playback ran out of audio, so the producer was not late: PLAYBACK;
 * - [unexplained] = gap - (text wait + synthesis). PLAYBACK only when it is the largest of the three terms, so the
 *   gap is charged to the consumer only when the producer's own work explains less than the other terms;
 * - otherwise the larger producer step is the cause; a tie goes to synthesis, the step the producer controls.
 * On Inflect, speech starts after the reply is complete, so [textWaitMs] is ~0 there (#2839).
 */
internal fun attributeGap(gapMs: Long, textWaitMs: Long, synthMs: Long, readyBeforeGapStart: Boolean): GapCause {
    if (readyBeforeGapStart) return GapCause.PLAYBACK
    val unexplained = gapMs - (textWaitMs + synthMs)
    return when {
        unexplained > textWaitMs && unexplained > synthMs -> GapCause.PLAYBACK
        textWaitMs > synthMs -> GapCause.TEXT
        else -> GapCause.SYNTHESIS
    }
}

/** Producer-side timings of one chunk, plus what the consumer saw when it arrived (#2839). */
internal data class ChunkTiming(
    val index: Int,
    val textWaitMs: Long,
    val synthMs: Long,
    val audioMs: Long,
    val queueDepth: Int,
    /** Time the ready chunk sat in the channel before playback received it. */
    val queuedMs: Long,
    val gapMs: Long,
    val readyBeforeGapStart: Boolean,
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
                "synthMs=${timing.synthMs} audioMs=${timing.audioMs} depth=${timing.queueDepth} " +
                "queuedMs=${timing.queuedMs} gapMs=${timing.gapMs}",
        )
    }

    fun causeOf(timing: ChunkTiming): GapCause = attributeGap(
        gapMs = timing.gapMs,
        textWaitMs = timing.textWaitMs,
        synthMs = timing.synthMs,
        readyBeforeGapStart = timing.readyBeforeGapStart,
    )

    /** Reply summary: maxima, and the cause of each gap at or over the threshold. */
    fun summaryLine(): String {
        val maxText = records.maxOfOrNull { it.textWaitMs } ?: 0L
        val maxSynth = records.maxOfOrNull { it.synthMs } ?: 0L
        val slow = records
            .filter { it.gapMs >= CHUNK_GAP_CAUSE_THRESHOLD_MS }
            .joinToString(",") { "idx=${it.index}:gapMs=${it.gapMs}:${causeOf(it).name.lowercase()}" }
        return "${engine.lowercase()} reply chunks=${records.size} maxTextWaitMs=$maxText maxSynthMs=$maxSynth " +
            "slowGaps=[$slow]"
    }

    fun logSummary() {
        if (records.isNotEmpty()) log(summaryLine())
    }

    private companion object {
        const val TAG = "KernelAI"
    }
}
