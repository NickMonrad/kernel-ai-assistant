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

/** Wait after a re-ask prompt stops playing before the mic reopens, so the speaker's tail does not reach the mic (#2508). */
const val REASK_CAPTURE_DELAY_MS = 300L

/** Share of a re-ask transcript's tokens that must appear in the prompt just spoken for it to count as an echo (#2508). */
const val ECHO_TOKEN_OVERLAP_THRESHOLD = 0.6

private val TRANSCRIPT_TOKEN = Regex("[\\p{L}\\p{N}']+")

/**
 * True when [transcript] is mostly words from [prompt], the re-ask Jandal just spoke (#2508). The mic reopened after the
 * prompt can pick up the speaker, so the transcript is the prompt echoing back, not an answer. At least
 * [ECHO_TOKEN_OVERLAP_THRESHOLD] of the transcript's tokens must be prompt words that are not answer words. Answer words
 * (see [ANSWER_WORDS]) count against the echo: "evening" alone, or "sorry, evening", is an answer, while "sorry" is an echo.
 * A blank transcript is not an echo.
 */
fun isRetryPromptEcho(transcript: String, prompt: String): Boolean {
    val spoken = transcriptTokens(transcript)
    if (spoken.isEmpty()) return false
    val promptTokens = transcriptTokens(prompt).toSet()
    val shared = spoken.count { it in promptTokens && !isAnswerWord(it) }
    return shared.toDouble() / spoken.size >= ECHO_TOKEN_OVERLAP_THRESHOLD
}

private val ANSWER_WORDS = setOf(
    "morning", "afternoon", "evening", "night", "tonight", "noon", "midnight", "am", "pm",
    "today", "tomorrow", "half", "quarter", "hundred",
    "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
    "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
    "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty",
    "thirty", "forty", "fifty", "sixty",
)

/** A slot answer word: a time-of-day or am/pm option, a day name, a number word, or digits (#2508). */
private fun isAnswerWord(token: String): Boolean = token in ANSWER_WORDS || token.all { it.isDigit() }

private fun transcriptTokens(text: String): List<String> =
    TRANSCRIPT_TOKEN.findAll(text.replace('’', '\'').lowercase())
        .map { it.value.trim('\'') }
        .filter { it.isNotEmpty() }
        .toList()
