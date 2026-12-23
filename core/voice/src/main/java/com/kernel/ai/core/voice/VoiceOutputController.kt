package com.kernel.ai.core.voice

import com.kernel.ai.core.voice.kokoro.KokoroVoice
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow

private val notAccepted: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()

data class VoiceSpeakRequest(
    val text: String,
    val locale: Locale = Locale.getDefault(),
    val utteranceId: String? = null,
    /** The Piper voice a sample speaks with, instead of the saved one; null for the saved voice (#2173). */
    val sherpaVoice: SherpaPiperVoice? = null,
    /** The Kokoro voice a sample speaks with, instead of the saved one; null for the saved voice (#2191). */
    val kokoroVoice: KokoroVoice? = null,
    /** True: speak returns only once the prompt has finished playing or failed (Android TTS, #2295). */
    val awaitPlayback: Boolean = false,
)

interface VoiceOutputStreamingSession {
    suspend fun append(text: String, isFinal: Boolean = false): VoiceOutputResult

    /**
     * Silence of [durationMs] between the text already appended and the next text (#1942), for example
     * after a reply's intro sentence. Default: no pause; engines that cannot insert silence ignore it.
     */
    suspend fun appendPause(durationMs: Long) {}

    /**
     * Closes the session after the producing coroutine was cancelled. Releases streaming
     * resources (closes chunk channels, marks the final chunk queued) without starting any
     * new playback. Default: an empty final [append], which streaming controllers treat as
     * "finish".
     */
    suspend fun cancel() {
        append("", isFinal = true)
    }

    /**
     * Starts playback of a session from [VoiceOutputController.openPreSynthesisedSession] (#1923). [request]
     * supplies the text SpeakingStarted reports: the full reply, not the blank open request. Returns false when
     * playback can no longer start (the held audio was cancelled or failed to synthesise), so the caller must
     * speak the reply another way. Default: false, for sessions that are not held.
     */
    suspend fun release(request: VoiceSpeakRequest): Boolean = false

    /**
     * True once a held session's playback has ended (it finished, failed, or was stopped), or the session was stopped
     * before it played: either way its queued text will never play. Default: false.
     */
    val playbackEnded: Boolean get() = false

    /**
     * True once a held session's first chunk has started playing. A session dropped after that still emits a late
     * SpeakingStopped; one dropped before it started emits none. Default: false.
     */
    val playbackStarted: Boolean get() = false
}

sealed interface VoiceOutputResult {
    object Spoken : VoiceOutputResult
    data class Unavailable(val message: String) : VoiceOutputResult
}

sealed interface VoiceOutputEvent {
    data class SpeakingStarted(val text: String) : VoiceOutputEvent
    object SpeakingStopped : VoiceOutputEvent

    /**
     * Audio focus was refused for this reply's audio, so this session did not play. Earlier parts of the same reply may
     * already have been heard. Emitted just before its [SpeakingStopped], with no [SpeakingStarted] before it (#2372).
     */
    object SpeakingRefused : VoiceOutputEvent

    /**
     * Kokoro's reply load was refused for lack of free memory, so this reply falls back to another voice (#2522). Emitted
     * on each refused reply (not sample playback). It carries no speech state, so no start or stop follows it; the chat
     * decides how often to show it.
     */
    object KokoroMemoryFallback : VoiceOutputEvent
}

private class BufferedVoiceOutputStreamingSession(
    private val controller: VoiceOutputController,
    private val request: VoiceSpeakRequest,
) : VoiceOutputStreamingSession {
    private val buffer = StringBuilder()
    private var isClosed = false

    override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
        if (isClosed) return VoiceOutputResult.Spoken
        if (text.isNotBlank()) {
            // Chunks arrive without a separator; join with one space so the engine does not read "degrees.Today's" as one run.
            if (buffer.isNotEmpty() && !buffer.last().isWhitespace() && !text.first().isWhitespace()) {
                buffer.append(' ')
            }
            buffer.append(text)
        }
        if (!isFinal) return VoiceOutputResult.Spoken

        isClosed = true
        val finalText = buffer.toString().trim()
        if (finalText.isBlank()) return VoiceOutputResult.Spoken
        return controller.speak(request.copy(text = finalText))
    }

    override suspend fun cancel() {
        // Cancellation must not flush the buffer into fresh playback — just discard it.
        isClosed = true
    }
}

interface VoiceOutputController {
    val events: Flow<VoiceOutputEvent> get() = emptyFlow()

    /**
     * True from the moment a reply is accepted until its audio stops or it fails before any audio plays (#2250).
     * Lets a stop request from a volume key land in the window before [VoiceOutputEvent.SpeakingStarted].
     */
    val replyAccepted: StateFlow<Boolean> get() = notAccepted

    suspend fun warmUp(): VoiceOutputResult = VoiceOutputResult.Spoken

    suspend fun speak(request: VoiceSpeakRequest): VoiceOutputResult

    suspend fun openStreamingSession(
        request: VoiceSpeakRequest = VoiceSpeakRequest(text = ""),
    ): VoiceOutputStreamingSession = BufferedVoiceOutputStreamingSession(this, request)

    /**
     * Opens a streaming session whose first chunk is synthesised before the reply is confirmed (#1923). The
     * first chunk is not played until [VoiceOutputStreamingSession.release]; [VoiceOutputStreamingSession.cancel]
     * before that discards it without emitting [VoiceOutputEvent.SpeakingStopped]. Null when this backend cannot
     * synthesise ahead, so the caller speaks on confirmation as before.
     */
    suspend fun openPreSynthesisedSession(request: VoiceSpeakRequest): VoiceOutputStreamingSession? = null

    fun stop()

    /**
     * Heat path (#2579): the chunk now playing finishes, and queued and later chunks are dropped. Returns true when a
     * reply is finishing that way, so the caller may wait for [VoiceOutputEvent.SpeakingStopped]. Engines without a
     * chunk-level stop fall back to [stop] at once, and return false.
     */
    fun stopAfterCurrentChunk(): Boolean {
        stop()
        return false
    }

    /** Suspending variant of [stop]; default delegates to [stop]. */
    suspend fun stopSpeaking() { stop() }
}
