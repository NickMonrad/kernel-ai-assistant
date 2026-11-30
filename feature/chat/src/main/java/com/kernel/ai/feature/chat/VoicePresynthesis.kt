package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceOutputStreamingSession
import com.kernel.ai.core.voice.VoiceSpeakRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Speaks a voice reply while it streams (#1923, #2265). Each sentence-sized chunk of the streamed text is queued in one
 * held session as soon as it is complete, and the session is released once its first chunk is queued, so playback
 * starts before the reply has finished generating. [take] hands the queued chunks to the confirmed reply, which queues
 * only the rest. One hold per turn: a tool call, a retry, a stop or a new turn cancels it, which also stops speech it
 * already started.
 * Main-thread only: every call comes from ChatViewModel on Main.immediate. [take] clears the hold before it suspends,
 * so a discard from another path cannot race it.
 */
internal class VoicePresynthesis(
    private val controller: VoiceOutputController,
    private val scope: CoroutineScope,
) {
    private class Hold {
        /** Chunks in order, read by the worker that queues them in [session]. Closed when the hold ends. */
        val chunks = Channel<String>(Channel.UNLIMITED)

        /** Every chunk sent so far, in order; [take] returns them to the confirmed reply. */
        val sent = mutableListOf<String>()
        var session: VoiceOutputStreamingSession? = null
        var worker: Job? = null
        var released = false
        var discarded = false
        var failed = false
    }

    private var hold: Hold? = null
    private var attempted = false
    private var disabled = false

    /** Length of the streamed text at the last chunk scan. */
    private var scannedLength = 0

    /** Starts a new turn. A hold from an earlier turn is discarded, and this turn may hold once. */
    fun startTurn() {
        discard()
        attempted = false
        disabled = false
        scannedLength = 0
    }

    /**
     * Called with the reply text streamed so far. Queues each newly complete chunk, and releases the held session once
     * its first chunk is queued. A tool call, or a reply containing a raw special-token marker, ends holding for the turn.
     */
    fun onStreamedText(text: String, eligible: Boolean, toolCalled: Boolean) {
        if (disabled) return
        if (toolCalled || text.contains("<|")) {
            disableForTurn()
            return
        }
        if (!eligible || !hasNewSentenceEnd(text)) return
        scannedLength = text.length
        val chunks = streamedSpeechChunks(text)
        if (chunks.isEmpty()) return
        val current = hold ?: run {
            // A hold that was discarded or taken this turn is not restarted from later tokens.
            if (attempted) return
            startHold()
        }
        for (chunk in chunks.drop(current.sent.size)) {
            current.sent += chunk
            current.chunks.trySend(chunk)
        }
    }

    /** The reply will be generated again (a retry pass), so the streamed sentences no longer match what is spoken. */
    fun retry() = disableForTurn()

    /** Drops the hold: the reply is not spoken as streamed (a tool call, a stop, or a new turn). */
    fun discard() {
        val dropped = hold ?: return
        hold = null
        dropped.discarded = true
        dropped.chunks.close()
        // A session still opening is cancelled by its worker once it opens.
        val session = dropped.session ?: return
        scope.launch { runCatching { session.cancel() } }
    }

    /**
     * Gives the turn's hold to the confirmed reply once its queued chunks are in. Null when there is none, or when it
     * cannot play. The caller owns the returned session and must close it with a final append, or cancel it.
     */
    suspend fun take(): PresynthesisedSpeech? {
        val taken = hold ?: return null
        hold = null
        disabled = true
        taken.chunks.close()
        try {
            taken.worker?.join()
        } catch (e: CancellationException) {
            taken.discarded = true
            withContext(NonCancellable) { runCatching { taken.session?.cancel() } }
            throw e
        }
        val session = taken.session ?: return null
        if (taken.failed) {
            session.cancel()
            return null
        }
        return PresynthesisedSpeech(session, taken.sent.toList())
    }

    private fun startHold(): Hold {
        val started = Hold()
        hold = started
        attempted = true
        started.worker = scope.launch {
            try {
                // The blank open request is only the handle: release supplies the text SpeakingStarted reports.
                val session = controller.openPreSynthesisedSession(VoiceSpeakRequest(text = ""))
                if (session == null) {
                    started.failed = true
                    return@launch
                }
                started.session = session
                if (started.discarded) {
                    session.cancel()
                    return@launch
                }
                for (chunk in started.chunks) {
                    if (started.discarded) break
                    if (session.append(chunk, isFinal = false) is VoiceOutputResult.Unavailable) {
                        started.failed = true
                        break
                    }
                    if (!started.released) {
                        // Early release: the first sentence plays while the rest of the reply is still generating.
                        started.released = session.release(VoiceSpeakRequest(text = chunk))
                        if (!started.released) {
                            started.failed = true
                            break
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                started.failed = true
                Log.w(TAG, "Pre-synthesis failed; the reply is spoken on confirmation", e)
            }
        }
        return started
    }

    /** A chunk can only complete at a sentence or line end, so rescan only when one arrived since the last scan. */
    private fun hasNewSentenceEnd(text: String): Boolean {
        val from = minOf((scannedLength - 2).coerceAtLeast(0), text.length)
        return text.substring(from).any { it in SENTENCE_ENDS }
    }

    private fun disableForTurn() {
        discard()
        disabled = true
    }

    private companion object {
        const val TAG = "VoicePresynthesis"
        const val SENTENCE_ENDS = ".!?\n"
    }
}
