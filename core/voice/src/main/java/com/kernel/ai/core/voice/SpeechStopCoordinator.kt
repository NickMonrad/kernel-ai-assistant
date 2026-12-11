package com.kernel.ai.core.voice

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Tracks whether Jandal is currently speaking and provides the single user-initiated stop path
 * (#1873) used by the volume-key session and the media session Stop control.
 *
 * [isSpeaking] mirrors [VoiceOutputEvent.SpeakingStarted]/[VoiceOutputEvent.SpeakingStopped].
 * [requestStop] acts while speaking, or while a reply is accepted but its audio has not started yet (#2250).
 * When a screen collects [stopRequests] it owns the stop
 * (it must also stop output and update its UI state); with no collector, [requestStop] calls
 * [VoiceOutputController.stop] directly.
 */
@Singleton
class SpeechStopCoordinator @Inject constructor(
    private val voiceOutputController: VoiceOutputController,
) {
    private val speaking = MutableStateFlow(false)
    private val lock = Any()
    val isSpeaking: StateFlow<Boolean> = speaking.asStateFlow()

    private val speechStartCount = MutableStateFlow(0)

    /** Forwarded speech starts so far. Every start changes it, so every start re-arms the hold (#2327). */
    val speechStarts: StateFlow<Int> = speechStartCount.asStateFlow()

    private val stopEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits once per accepted stop request while a screen is collecting. */
    val stopRequests: SharedFlow<Unit> = stopEvents.asSharedFlow()

    /** Starts mirroring controller events into this coordinator on [scope]. */
    fun observe(scope: CoroutineScope): Job = scope.launch {
        voiceOutputController.events.collect { event -> onEvent(event) }
    }

    internal fun onEvent(event: VoiceOutputEvent) {
        // A notice is not speech: it must not end or start a session (#2522).
        if (event == VoiceOutputEvent.KokoroMemoryFallback) return
        synchronized(lock) {
            val started = event is VoiceOutputEvent.SpeakingStarted
            // Count before the flag: a collector that sees one write must not open, then re-arm (#2327 review).
            if (started) speechStartCount.value += 1
            speaking.value = started
        }
    }

    /**
     * Stops current speech. Returns false (and does nothing) when Jandal is neither speaking nor accepting a reply,
     * so the caller can let the key or action fall through. Reads the controller's accepted state directly: a mirror
     * updated by a collector lagged a key press on a cold start (#2250).
     */
    fun requestStop(): Boolean {
        synchronized(lock) {
            if (!speaking.value && !voiceOutputController.replyAccepted.value) return false
            speaking.value = false
        }
        if (stopEvents.subscriptionCount.value == 0) {
            voiceOutputController.stopFor(SpeechStopReason.USER)
        } else {
            stopEvents.tryEmit(Unit)
        }
        return true
    }
}
