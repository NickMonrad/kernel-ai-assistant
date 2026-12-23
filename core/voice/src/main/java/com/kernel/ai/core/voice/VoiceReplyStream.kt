package com.kernel.ai.core.voice

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Plays one reply's waveforms. [AudioTrackVoicePcmSink] implements it over AudioTrack; tests and debug recorders fake it. */
interface VoicePcmSink {
    /** Opens and starts a track for one reply at [sampleRate]. Must release anything it allocated before it throws. */
    fun open(sampleRate: Int, pitch: Float): VoicePcmTrack

    /** Silences the track of the reply currently playing, if any. Called by the owning controller's stop(). */
    fun silenceActive()
}

interface VoicePcmTrack {
    fun write(samples: FloatArray, gain: Float, isCurrent: () -> Boolean)
    fun drain(isCurrent: () -> Boolean)
    /** Fades out what is queued in the track and drops it; used when the reply is superseded or aborted. */
    fun discard()
    /** Hardware underruns (buffer starvation) since the track was opened; 0 when the track does not report them. */
    fun underrunCount(): Int = 0
    fun release()
}

/** Focus and speaking-event side effects that belong to the controller, not the reply stream. */
interface VoiceReplyHooks {
    /** Called before the first audio of a reply. False when audio focus was refused: nothing is written (#2372). */
    fun onPlaybackStarting(generation: Long, text: String): Boolean
    fun onPlaybackEnded(generation: Long)
}

/**
 * One reply's streaming pipeline, shared by every engine. [chunker] splits the appended text into synthesis units
 * [T] lazily, in order; [synthesize] returns the waveform for one unit. Waveforms go through a channel to a single
 * track; playback starts with the first queued waveform. The channel holds one waveform at the default
 * [lookaheadAudioMs] of 0. Above 0 the producer may run ahead until the queued audio reaches that budget.
 *
 * [engine] labels log lines and error messages. [sampleRate] is the rate of every waveform [synthesize] returns.
 *
 * Failure contract: a unit that cannot be chunked, phonemized or synthesized is reported to the chunker's `onSkip`
 * or logged and skipped; the rest of the append still plays. A preparation failure is reported on the final append
 * only, so the Android TTS fallback speaks the buffered text once. Once audio is queued, no append returns
 * Unavailable, so the caller cannot restart a reply that already played. [playbackResult] reports Unavailable only
 * when playback failed before any audio was written.
 *
 * Cancellation contract: [cancel] (caller cancelled) finishes queued audio and synthesizes nothing more, like
 * Sherpa. With lookahead on, that queued audio can be up to the budget, so [cancel] lets up to [lookaheadAudioMs]
 * of audio play out. [abort] (the controller's stop, which bumps the generation first) silences the reply at once
 * and drops everything queued.
 */
class VoiceReplyStream<T>(
    private val engine: String,
    private val spokenText: String,
    private val generation: Long,
    private val isCurrent: () -> Boolean,
    private val unavailable: VoiceOutputResult.Unavailable?,
    /** Splits [text] into units in order. Calls [onSkip] for a part it cannot prepare and yields the rest. */
    private val chunker: (text: String, onSkip: (Exception) -> Unit) -> Sequence<T>,
    /** Returns the raw waveform for one unit, or null when the reply was superseded before synthesis ran. */
    private val synthesize: suspend (T) -> FloatArray?,
    private val sink: VoicePcmSink,
    private val sampleRate: Int,
    private val hooks: VoiceReplyHooks,
    private val gain: Float,
    private val pitch: Float,
    private val scope: CoroutineScope,
    /** Monotonic clock for chunk timings and gap metering; tests substitute a fake (#2839). */
    private val clock: () -> Long = System::nanoTime,
    /** Receives each per-chunk and per-reply timing line (#2839). Production logs to KernelAI; tests capture. */
    timingLog: (String) -> Unit = { Log.i(TAG, it) },
    /**
     * How much synthesized audio may wait for playback, in ms (#2839). 0 keeps the one-slot channel, so only one chunk
     * is synthesized ahead. Above 0 the producer synthesizes until the queued audio reaches this budget. Memory is
     * bounded by it: queued PCM stays under the budget, plus one chunk held by the producer and one by playback.
     */
    private val lookaheadAudioMs: Long = 0L,
) : VoiceOutputStreamingSession {
    private val audio = Channel<QueuedChunk>(capacity = if (lookaheadAudioMs > 0L) Channel.UNLIMITED else 1)
    /** Audio (ms) enqueued for playback and not yet written to the track. Only read when [lookaheadAudioMs] > 0. */
    private val queuedAudioMs = AtomicLong(0L)
    /** Bumped on every change the producer waits on: a queue drain, or the reply closing or aborting (#2839). */
    private val lookaheadChanges = MutableStateFlow(0L)
    private val timing = ChunkTimingSummary(engine, timingLog)
    /** End of the last append on the producer; the next append's wait starts here (#2839). 0 before the first. */
    private var lastAppendEndNanos = 0L
    private var chunkIndex = 0
    private val enqueuedCount = AtomicInteger(0)
    private val playedCount = AtomicInteger(0)
    private val closed = AtomicBoolean(false)
    private val aborted = AtomicBoolean(false)
    /** Set by [finishCurrentChunk]: the playback loop writes no chunk after the one it is on. */
    private val finishing = AtomicBoolean(false)
    private val lock = Any()
    private var playback: Job? = null
    private var queuedChunks = 0
    @Volatile private var lastSynthesisError: String? = null
    @Volatile private var audioWritten = false
    private val requestedAtNanos = System.nanoTime()
    /** When the first complete sentence text was ready (its chunk was produced); 0 until then. */
    @Volatile private var firstSentenceAtNanos = 0L
    /** Synthesis time and audio length of the first chunk; -1 until it is synthesized. */
    @Volatile private var firstChunkSynthMs = -1L
    @Volatile private var firstChunkAudioMs = -1L
    @Volatile private var playbackFailure: VoiceOutputResult.Unavailable? = null
    @Volatile private var underruns = 0

    override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult = withContext(Dispatchers.IO) {
        appendText(text)
        lastAppendEndNanos = clock()
        if (!isFinal) return@withContext VoiceOutputResult.Spoken
        closeAudio()
        if (queuedChunks > 0 || !isCurrent()) return@withContext VoiceOutputResult.Spoken
        unavailable
            ?: VoiceOutputResult.Unavailable(lastSynthesisError ?: "$engine normalization produced no synthesis chunks.")
    }

    /** Caller-cancel path: finishes queued audio, synthesizes nothing more. */
    override suspend fun cancel() {
        closeAudio()
    }

    /**
     * Heat path (#2579): the chunk already written to the track finishes and plays out; queued and later chunks are
     * dropped. Returns true only once playback has started and not yet ended. A reply that has not started playing
     * returns false without changing anything, so the caller stops it instead.
     */
    fun finishCurrentChunk(): Boolean {
        if (aborted.get() || finishing.get()) return false
        val job = synchronized(lock) { playback } ?: return false
        if (job.isCompleted) return false
        finishing.set(true)
        closeAudio()
        return true
    }

    /** Stop path: cancels the channel so a blocked append or the playback loop unwinds at once. */
    fun abort() {
        aborted.set(true)
        closeAudio()
        audio.cancel()
    }

    /** Waits for playback if it was started; returns at once for a reply that never queued audio. */
    suspend fun awaitPlayback() {
        val job = synchronized(lock) { playback }
        job?.join()
    }

    /**
     * Speak-path result once playback has ended. Unavailable only when playback failed before any audio was
     * written, so the caller's Android TTS fallback cannot repeat audio that already played.
     */
    fun playbackResult(): VoiceOutputResult = playbackFailure ?: VoiceOutputResult.Spoken

    /** Per-chunk timings of this reply in playback order, for tests (#2839). */
    internal val chunkTimings: List<ChunkTiming> get() = timing.chunkTimings

    /** Hardware underruns of the reply's track, read once playback has ended; 0 when none played. */
    val playbackUnderruns: Int get() = underruns

    private fun closeAudio() {
        if (closed.compareAndSet(false, true)) audio.close()
        lookaheadChanges.update { it + 1 }
    }

    /**
     * Waits until [audioMs] more audio fits the lookahead budget. An empty queue always has room, so one chunk longer
     * than the budget still plays. Returns false when the reply closed or aborted while waiting.
     */
    private suspend fun awaitLookaheadRoom(audioMs: Long): Boolean {
        if (lookaheadAudioMs <= 0L) return true
        lookaheadChanges.first {
            closed.get() || aborted.get() || queuedAudioMs.get() == 0L || queuedAudioMs.get() + audioMs <= lookaheadAudioMs
        }
        return !closed.get() && !aborted.get()
    }

    private fun audioMsOf(samples: FloatArray): Long = samples.size * 1_000L / sampleRate

    private suspend fun appendText(text: String) {
        // A preparation failure stays silent here; the final append reports it (see append).
        if (unavailable != null || closed.get()) return
        if (!isCurrent()) {
            closeAudio()
            return
        }
        // Time the producer waited for this text from chat; charged to the first chunk it yields (#2839).
        var textWaitMs = if (lastAppendEndNanos == 0L) 0L else (clock() - lastAppendEndNanos) / 1_000_000L
        val units = chunker(text) { error -> unitFailed(error) }.iterator()
        while (!closed.get()) {
            // Starts after the previous chunk was enqueued, so a blocked send is not counted as synthesis.
            val unitStart = clock()
            if (!units.hasNext()) break
            val unit = units.next()
            if (firstSentenceAtNanos == 0L) firstSentenceAtNanos = System.nanoTime()
            if (closed.get()) return
            val chunkTextWaitMs = textWaitMs
            textWaitMs = 0L
            val synthStart = System.nanoTime()
            val waveform = try {
                synthesize(unit) ?: return
            } catch (error: CancellationException) {
                // A superseded or aborted reply unwinds quietly; a cancelled caller propagates.
                if (isCurrent()) throw error
                return
            } catch (error: Throwable) {
                unitFailed(error)
                continue
            }
            // Includes phonemising, which runs inside units.next() (#2839).
            val synthMs = (clock() - unitStart) / 1_000_000L
            if (queuedChunks == 0) {
                firstChunkSynthMs = (System.nanoTime() - synthStart) / 1_000_000L
                firstChunkAudioMs = waveform.size * 1_000L / sampleRate
            }
            val chunk = QueuedChunk(
                samples = finishChunkEdges(waveform, sampleRate),
                index = chunkIndex++,
                textWaitMs = chunkTextWaitMs,
                synthMs = synthMs,
                audioMs = waveform.size * 1_000L / sampleRate,
                queueDepth = enqueuedCount.get() - playedCount.get(),
                // Stamped just before the send: from here the chunk is ready and only waits for playback (#2839).
                readyAtNanos = clock(),
            )
            if (!awaitLookaheadRoom(audioMsOf(chunk.samples))) return
            if (!enqueue(chunk)) return
            queuedChunks++
        }
    }

    /**
     * Logs one failed unit; the reply continues with the next one. A timeout ends the whole reply (#2257): the native
     * call may still hold its engine, so each later unit would wait another full budget.
     */
    private fun unitFailed(error: Throwable) {
        lastSynthesisError = "$engine synthesis failed: ${error.message}"
        if (error is TimeoutException) {
            Log.e(TAG, "$engine chunk stopped responding; ending the reply", error)
            closeAudio()
        } else {
            Log.e(TAG, "$engine chunk failed; skipping it and continuing the reply", error)
        }
    }

    /** Sends one waveform and starts playback. False when the reply was aborted or its playback failed. */
    private suspend fun enqueue(chunk: QueuedChunk): Boolean {
        if (lookaheadAudioMs > 0L) queuedAudioMs.addAndGet(audioMsOf(chunk.samples))
        try {
            audio.send(chunk)
        } catch (error: ClosedSendChannelException) {
            return false
        } catch (error: CancellationException) {
            // The channel was cancelled by abort or a playback failure, not by the caller: the reply is closed.
            if (currentCoroutineContext().isActive) return false
            throw error
        }
        enqueuedCount.incrementAndGet()
        ensurePlayback()
        return true
    }

    private fun ensurePlayback() {
        synchronized(lock) {
            if (playback != null || aborted.get()) return
            playback = scope.launch { playAudio() }
        }
    }

    private suspend fun playAudio() {
        var track: VoicePcmTrack? = null
        val gaps = PlaybackGapMeter(sampleRate)
        try {
            for (chunk in audio) {
                playedCount.incrementAndGet()
                if (!isCurrent() || finishing.get()) break
                val waveform = chunk.samples
                val active = track ?: openTrack()?.also { track = it }
                if (active == null) {
                    // Audio focus refused: nothing will play. End the reply now, so a producer waiting for lookahead room
                    // stops and the rest is not synthesized (#2372).
                    closeAudio()
                    audio.cancel()
                    break
                }
                val arrival = clock()
                // Ready before the audio already queued ran out: the producer was not late, so a gap here is playback.
                val readyBeforeGapStart = chunk.readyAtNanos <= gaps.playedUntilNanos
                val gap = gaps.onWaveform(arrival, waveform.size)
                if (gap > 0L) VoiceOutputTrace.logGap(engine.lowercase(), gap)
                val chunkTiming = ChunkTiming(
                    index = chunk.index,
                    textWaitMs = chunk.textWaitMs,
                    synthMs = chunk.synthMs,
                    audioMs = chunk.audioMs,
                    queueDepth = chunk.queueDepth,
                    queuedMs = (arrival - chunk.readyAtNanos) / 1_000_000L,
                    gapMs = gap / 1_000_000L,
                    readyBeforeGapStart = readyBeforeGapStart,
                )
                // Logged before the write: AudioTrack.write blocks until the whole chunk is queued, so a time taken after
                // it counts the chunk's own playback length as delay.
                if (!audioWritten) {
                    VoiceOutputTrace.logFirstAudio(
                        engine.lowercase(),
                        requestedAtNanos,
                        firstSentenceAtNanos,
                        chunkSynthMs = firstChunkSynthMs.takeIf { it >= 0L },
                        chunkAudioMs = firstChunkAudioMs.takeIf { it >= 0L },
                    )
                }
                active.write(waveform, gain, isCurrent)
                audioWritten = true
                if (lookaheadAudioMs > 0L) {
                    queuedAudioMs.addAndGet(-audioMsOf(waveform))
                    lookaheadChanges.update { it + 1 }
                }
                // Logged after the write, off the playback path: the line itself must not delay the next chunk (#2839).
                timing.record(chunkTiming)
            }
            track?.let { active ->
                if (isCurrent()) active.drain(isCurrent) else active.discard()
            }
        } catch (error: CancellationException) {
            track?.discard()
            throw error
        } catch (error: Exception) {
            Log.e(TAG, "$engine playback failed; the rest of this reply is dropped", error)
            if (!audioWritten) playbackFailure = VoiceOutputResult.Unavailable("$engine playback failed: ${error.message}")
            track?.discard()
            audio.cancel()
        } finally {
            track?.let { active ->
                underruns = active.underrunCount()
                active.release()
            }
            if (gaps.chunks > 0) VoiceOutputTrace.logReplySummary(engine.lowercase(), gaps, underruns)
            timing.logSummary()
            // Playback is over: wake a producer waiting for lookahead room so it stops (#2839).
            if (lookaheadAudioMs > 0L) closeAudio()
            hooks.onPlaybackEnded(generation)
        }
    }

    /** The track for this reply, or null when the hooks refuse playback (audio focus, #2372). */
    private fun openTrack(): VoicePcmTrack? {
        if (!hooks.onPlaybackStarting(generation, spokenText)) return null
        return sink.open(sampleRate, pitch)
    }

    private companion object {
        const val TAG = "KernelAI"
    }
}

/** One synthesised chunk waiting for playback, with the producer-side timings [ChunkTimingSummary] logs (#2839). */
private class QueuedChunk(
    val samples: FloatArray,
    val index: Int,
    val textWaitMs: Long,
    val synthMs: Long,
    val audioMs: Long,
    val queueDepth: Int,
    val readyAtNanos: Long,
)

private const val CHUNK_EDGE_FADE_MS = 5
private const val CHUNK_TAIL_PAD_MS = 50

/**
 * Finishes one synthesized chunk for joining (#2096): appends [CHUNK_TAIL_PAD_MS] of silence, then fades the head
 * in over [CHUNK_EDGE_FADE_MS]. The tail is never faded: the model's last samples can be speech (a chunk that ends
 * without trailing silence), and fading them clipped the final phoneme decay. Returns a new array; the runner's
 * output stays unprocessed.
 */
internal fun finishChunkEdges(samples: FloatArray, sampleRate: Int): FloatArray {
    val padded = samples.copyOf(samples.size + sampleRate * CHUNK_TAIL_PAD_MS / 1000)
    val fadeFrames = minOf(padded.size / 2, sampleRate * CHUNK_EDGE_FADE_MS / 1000)
    for (index in 0 until fadeFrames) padded[index] *= index.toFloat() / fadeFrames
    return padded
}
