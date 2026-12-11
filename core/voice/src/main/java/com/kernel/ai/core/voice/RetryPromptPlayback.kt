package com.kernel.ai.core.voice

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/** Longest wait for a retry prompt to report SpeakingStarted before the mic stays closed (#2241). */
const val RETRY_PROMPT_START_TIMEOUT_MS = 10_000L

/** Longest wait for a started retry prompt to report SpeakingStopped before the mic opens anyway (#2241). */
const val RETRY_PROMPT_PLAYBACK_SAFETY_MS = 15_000L

/**
 * Speaks [prompt] and returns whether the mic may reopen (#2241).
 *
 * `speak()` can return as soon as the engine has queued the prompt (Android TTS), so the mic must not reopen on its
 * return. True once the prompt reports SpeakingStarted and then SpeakingStopped. A prompt that started but never
 * stopped still releases the mic [RETRY_PROMPT_PLAYBACK_SAFETY_MS] after it started. False when speak returns a
 * non-Spoken result before the prompt starts, or the prompt does not start within [RETRY_PROMPT_START_TIMEOUT_MS] of
 * the call. A SpeakingStopped before the prompt's own start is ignored. Speak runs in a parallel [async] (it awaits
 * playback, #2295), so a speak that blocks through playback does not delay the start window.
 *
 * Relies on [VoiceOutputController.events] being hot: a cold flow would not deliver a start emitted before
 * the listener attaches. The listener is attached before speak, so a start emitted during speak is kept.
 */
suspend fun VoiceOutputController.speakRetryPrompt(prompt: String): Boolean = coroutineScope {
    val started = CompletableDeferred<Unit>()
    val stopped = CompletableDeferred<Unit>()
    val listener = launch(start = CoroutineStart.UNDISPATCHED) {
        events.collect { event ->
            when (event) {
                is VoiceOutputEvent.SpeakingStarted ->
                    if (event.text == prompt || event.text == SpeechCardText.speakable(prompt)) {
                        if (VoiceOutputTrace.enabled) Log.d("KernelAI", "RetryPrompt speaking_started chars=${prompt.length}")
                        started.complete(Unit)
                    }
                VoiceOutputEvent.SpeakingStopped -> if (started.isCompleted) {
                    if (VoiceOutputTrace.enabled && !stopped.isCompleted) Log.d("KernelAI", "RetryPrompt speaking_done")
                    stopped.complete(Unit)
                }
            }
        }
    }
    val playback = async(start = CoroutineStart.UNDISPATCHED) {
        speak(VoiceSpeakRequest(prompt, awaitPlayback = true))
    }
    try {
        val startedInTime = withTimeoutOrNull(RETRY_PROMPT_START_TIMEOUT_MS) {
            select {
                started.onAwait { true }
                playback.onAwait { result ->
                    if (result is VoiceOutputResult.Spoken) {
                        started.await()
                        true
                    } else {
                        false
                    }
                }
            }
        }
        if (startedInTime != true) return@coroutineScope false
        if (withTimeoutOrNull(RETRY_PROMPT_PLAYBACK_SAFETY_MS) { stopped.await() } == null) stop()
        true
    } finally {
        playback.cancel()
        listener.cancel()
    }
}
