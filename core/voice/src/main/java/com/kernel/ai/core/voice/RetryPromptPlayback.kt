package com.kernel.ai.core.voice

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Longest wait for a retry prompt to report SpeakingStarted before the mic stays closed (#2241). */
const val RETRY_PROMPT_START_TIMEOUT_MS = 10_000L

/** Longest wait for a started retry prompt to report SpeakingStopped before the mic opens anyway (#2241). */
const val RETRY_PROMPT_PLAYBACK_SAFETY_MS = 15_000L

/**
 * Speaks [prompt] and returns whether the mic may reopen (#2241).
 *
 * `speak()` can return as soon as the engine has queued the prompt (Android TTS), so the mic must not
 * reopen on its return. True once the prompt reports SpeakingStarted and then SpeakingStopped. A prompt
 * that started but never stopped still releases the mic after [RETRY_PROMPT_PLAYBACK_SAFETY_MS]. False when
 * speak does not return [VoiceOutputResult.Spoken] or the prompt does not start within
 * [RETRY_PROMPT_START_TIMEOUT_MS]. A SpeakingStopped before the prompt's own start is ignored.
 *
 * Subscribes to [VoiceOutputController.events] before speaking, so a fast start is not missed.
 */
suspend fun VoiceOutputController.speakRetryPrompt(prompt: String): Boolean = coroutineScope {
    val started = CompletableDeferred<Unit>()
    val stopped = CompletableDeferred<Unit>()
    val listener = launch(start = CoroutineStart.UNDISPATCHED) {
        events.collect { event ->
            when (event) {
                is VoiceOutputEvent.SpeakingStarted ->
                    if (event.text == prompt || event.text == SpeechCardText.speakable(prompt)) started.complete(Unit)
                VoiceOutputEvent.SpeakingStopped -> if (started.isCompleted) stopped.complete(Unit)
            }
        }
    }
    try {
        if (speak(VoiceSpeakRequest(prompt)) !is VoiceOutputResult.Spoken) return@coroutineScope false
        if (withTimeoutOrNull(RETRY_PROMPT_START_TIMEOUT_MS) { started.await() } == null) return@coroutineScope false
        withTimeoutOrNull(RETRY_PROMPT_PLAYBACK_SAFETY_MS) { stopped.await() }
        true
    } finally {
        listener.cancel()
    }
}
