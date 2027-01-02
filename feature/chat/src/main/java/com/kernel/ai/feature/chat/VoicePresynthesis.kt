package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.skills.ForgetWording
import com.kernel.ai.core.skills.natives.SECRET_NOT_SAVED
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
    /** True at thermal status SEVERE or above (#2324). No chunk is queued while it holds; the rest is spoken on confirmation. */
    private val isSevere: () -> Boolean = { false },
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

    /** Set per turn: the user asked for a data change, so a claim of one in the streamed text ends holding (#2864). */
    private var userAskedForDataChange = false
    private var statesBirthday = false
    private var followsAction = false
    private var message = ""
    private var forgetAsked = ForgetWording.Asked.NO
    private var removalAsked = RemovalAsked.NO

    /** Set per turn: the words of a memory really stored before the model's reply, so a claim of that save is true (#2956). */
    private var savedMemory: String? = null

    /** Set per turn: what is said before the reply (#3167). The confirmed speech starts with it too. */
    private var lead = ""

    /** Length of the streamed text at the last chunk scan. */
    private var scannedLength = 0

    /**
     * Set when a released hold that was still playing is discarded. Its stop arrives later as a SpeakingStopped that
     * belongs to no reply; [consumeStaleStop] takes it so it cannot end the reply that is current by then.
     */
    private var staleStopPending = false

    /** True while the hold's first chunk has been released to play. */
    val isReleased: Boolean get() = hold?.released == true

    /** Starts a new turn. A hold from an earlier turn is discarded, and this turn may hold once. */
    fun startTurn(
        userAskedForDataChange: Boolean = false,
        savedMemory: String? = null,
        forgetAsked: ForgetWording.Asked = ForgetWording.Asked.NO,
        removalAsked: RemovalAsked = RemovalAsked.NO,
        lead: String = "",
        statesBirthday: Boolean = false,
        followsAction: Boolean = false,
        message: String = "",
    ) {
        discard()
        attempted = false
        disabled = BuildConfig.DEBUG && !StreamedSpeechDebugSwitch.enabled
        scannedLength = 0
        this.userAskedForDataChange = userAskedForDataChange
        this.savedMemory = savedMemory
        this.forgetAsked = forgetAsked
        this.removalAsked = removalAsked
        this.lead = lead
        this.statesBirthday = statesBirthday
        this.followsAction = followsAction
        this.message = message
    }

    /**
     * Called with the reply text streamed so far. Queues each newly complete chunk, and releases the held session once
     * its first chunk is queued. A tool call, a reply containing a raw special-token or thinking marker, or text the
     * final reply would reject as a raw tool call or a fabricated confirmation ends holding for the turn.
     */
    fun onStreamedText(text: String, eligible: Boolean, toolCalled: Boolean) {
        if (disabled || isSevere()) return
        if (toolCalled || text.contains("<|") || text.contains("<think") || text.contains("<thought") ||
            SPECIAL_MARKUP.containsMatchIn(text)) {
            disableForTurn()
            return
        }
        if (!eligible || !hasNewSentenceEnd(text)) return
        scannedLength = text.length
        val chunks = streamedSpeechChunks(if (lead.isBlank()) text else "$lead $text")
        if (chunks.isEmpty()) return
        // The final reply runs the same checks before it is spoken. The raw-call and confirmation checks match substrings,
        // so a match in this prefix also matches the whole reply. The data-change claim is matched per sentence, so a
        // later sentence can still reject the turn: the reply is then spoken unstreamed, with the honest reply.
        if (looksLikeRawToolCall(text) || looksLikeToolConfirmation(text, savedMemory) ||
            unexecutedDataChange(text, userAskedForDataChange, savedMemory, forgetAsked, removalAsked, followsAction) != null || withoutSaveDenials(text, savedMemory) != text ||
                SECRET_NOT_SAVED.substringBefore('.') in text || (statesBirthday && claimsToNote(text)) || (savedMemory == null && claimsKept(text, message))
        ) {
            disableForTurn()
            return
        }
        val current = hold ?: run {
            // A hold that was discarded or taken this turn is not restarted from later tokens.
            if (attempted) return
            startHold()
        }
        if (current.sent.isEmpty() && BuildConfig.DEBUG) {
            Log.d(TAG, "firstStreamedChunk epochMs=${System.currentTimeMillis()} chars=${chunks.first().length}")
        }
        // #3187: a line that came late stands before words that were spoken, so the reply is spoken from its start.
        if (chunks.take(current.sent.size) != current.sent) return disableForTurn()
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
        markStaleStop(session, dropped.released)
        scope.launch { runCatching { session.cancel() } }
    }

    /**
     * Drops the hold during the heat drain (#2579). A released session that is still playing is not cancelled: its chunk
     * finishes and the drain ends it. Any other hold is discarded as [discard] does.
     */
    fun discardKeepingPlayback() {
        val dropped = hold ?: return
        val session = dropped.session
        if (session == null || !dropped.released) return discard()
        hold = null
        dropped.discarded = true
        dropped.chunks.close()
        markStaleStop(session, released = true)
    }

    /** Returns true once for the late SpeakingStopped of a released hold dropped by [discard]. */
    fun consumeStaleStop(): Boolean {
        val stale = staleStopPending
        staleStopPending = false
        return stale
    }

    /**
     * Cancels a session the turn no longer speaks. A released session that is still playing leaves a late stop that
     * [consumeStaleStop] takes, so every released cancel goes through here (#2265).
     */
    private suspend fun cancelDropped(session: VoiceOutputStreamingSession, released: Boolean) {
        markStaleStop(session, released)
        session.cancel()
    }

    /** ChunkedSpeech cancels a taken session whose streamed chunks the confirmed reply does not start with. */
    suspend fun cancelTaken(session: VoiceOutputStreamingSession) = cancelDropped(session, released = true)

    private fun markStaleStop(session: VoiceOutputStreamingSession, released: Boolean) {
        if (released && session.playbackStarted && !session.playbackEnded) staleStopPending = true
    }

    /**
     * Gives the turn's hold to the confirmed reply once its queued chunks are in. Null when there is none, or when it
     * cannot play. The caller owns the returned session and must close it with a final append, or cancel it. When the
     * held playback already ended (it failed, or it was stopped elsewhere), the session is null: the confirmed reply
     * speaks the text after the queued chunks on a new session.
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
            withContext(NonCancellable) { runCatching { taken.session?.let { cancelDropped(it, taken.released) } } }
            throw e
        }
        val session = taken.session ?: return null
        if (taken.failed || !taken.released) {
            cancelDropped(session, taken.released)
            return null
        }
        if (session.playbackEnded) {
            cancelDropped(session, released = true)
            Log.w(TAG, "Held speech ended before the reply was confirmed; speaking the rest of the reply")
            return PresynthesisedSpeech(session = null, streamedChunks = taken.sent.toList())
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
        private val SPECIAL_MARKUP = Regex("<[a-z]+_[a-z_]*>")
    }
}

/** Debug builds only (N4): `enabled = false` turns streamed speech off, so a before/after run compares on one build. */
object StreamedSpeechDebugSwitch {
    @Volatile
    var enabled: Boolean = true
}
