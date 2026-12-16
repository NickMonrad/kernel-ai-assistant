package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.skills.SpeechPause
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputStreamingSession
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceSpeakRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal const val VOICE_FIRST_CHUNK_MIN_LENGTH = 40

internal const val VOICE_MIN_CHUNK_LENGTH = 72
internal const val VOICE_MIN_FINAL_CHUNK_LENGTH = 20

/**
 * Minimum length of the first chunk after a [SpeechPause]. The part before the pause is usually one short
 * sentence, so the next chunk is kept to about one sentence too: it is synthesised while the short part and
 * the pause play, and a longer chunk would not be ready in time (#1942).
 */
internal const val VOICE_AFTER_PAUSE_CHUNK_MIN_LENGTH = VOICE_MIN_FINAL_CHUNK_LENGTH

internal const val VOICE_TIMING_TAG = "VoiceTiming"

internal fun logFirstChunkQueued(chars: Int) {
    if (BuildConfig.DEBUG) Log.d(VOICE_TIMING_TAG, "firstChunkQueued epochMs=${System.currentTimeMillis()} chars=$chars")
}

/**
 * Entry point for the debug build's speech probe (`SpeechProbeReceiver`, #1942): speaks [text] through the
 * production chunked path. Not for app code, which calls [speakInSentenceChunks] inside this module.
 */
suspend fun speakForDebugSpeechProbe(controller: VoiceOutputController, text: String): VoiceOutputResult =
    speakInSentenceChunks(controller, text)

private suspend fun cancelHeldSession(session: VoiceOutputStreamingSession) = session.cancel()

/**
 * Speaks [text] through a streaming session, one sentence-sized chunk at a time, so the first
 * chunk starts playing while the next is synthesised. Slow local voices (Piper/Cori) otherwise
 * synthesise a whole multi-sentence reply before any sound plays.
 *
 * The text is normalised before chunking, so a list marker such as "3." that a newline left behind
 * does not end a chunk. Returns once the chunks are queued, not when playback ends; callers that
 * need to know when speech finishes listen for [com.kernel.ai.core.voice.VoiceOutputEvent.SpeakingStopped].
 *
 * Splits at sentence ends only (never at a comma or word boundary), so a chunk is never cut mid-sentence.
 * A short first chunk lets playback start while the
 * rest is synthesised (#1872). A tail under ~20 characters ("Thanks.") would be a separate, barely audible chunk,
 * so it is folded into the previous chunk. A [SpeechPause.MARKER] always ends a chunk and becomes
 * [SpeechPause.DURATION_MS] of silence.
 *
 * [presynthesised] holds the chunks the stream queued before this reply was confirmed (#1923, #2265). When the reply
 * starts with them, they are not queued again and only the rest is. When it does not, the held session is cancelled
 * and the reply is spoken from the start: audio already played cannot be recalled.
 * [dropHeld] cancels a released session the reply stops speaking. The ViewModel passes VoicePresynthesis.cancelTaken,
 * which flags the late stop of a session that was still playing.
 */
internal suspend fun speakInSentenceChunks(
    controller: VoiceOutputController,
    text: String,
    presynthesised: PresynthesisedSpeech? = null,
    dropHeld: suspend (VoiceOutputStreamingSession) -> Unit = ::cancelHeldSession,
): VoiceOutputResult {
    val plan = planSpeech(text)
    var session = presynthesised?.session
    val held = session
    val streamed = presynthesised?.streamedChunks.orEmpty()
    var steps = plan.steps
    var exit = "done"
    if (streamed.isNotEmpty()) {
        val rest = stepsAfterStreamed(plan.steps, streamed)
        if (rest != null) {
            steps = rest
        } else {
            Log.w(VOICE_TIMING_TAG, "streamed revised chunks=${streamed.size}")
            exit = "revised"
            session?.let { dropHeld(it) }
            session = null
        }
    }

    var pausePending = false
    var appended = 0
    var result: VoiceOutputResult = VoiceOutputResult.Spoken
    try {
        for (step in steps) {
            when (step) {
                SpeechStep.Pause -> {
                    val current = session
                    if (current != null) current.appendPause(SpeechPause.DURATION_MS) else pausePending = true
                }
                is SpeechStep.Chunk -> {
                    val current = session ?: controller
                        .openStreamingSession(VoiceSpeakRequest(text = plan.spokenText))
                        .also {
                            session = it
                            if (pausePending) {
                                it.appendPause(SpeechPause.DURATION_MS)
                                pausePending = false
                            }
                        }
                    if (appended == 0 && streamed.isEmpty()) logFirstChunkQueued(step.text.length)
                    appended++
                    result = current.append(step.text, isFinal = step.isFinal)
                    if (result is VoiceOutputResult.Unavailable) {
                        exit = "unavailable"
                        // Close the session so the engine finishes what it already queued and still
                        // reports SpeakingStopped; otherwise listeners wait for a final chunk forever.
                        if (!step.isFinal) current.append("", isFinal = true)
                        return result
                    }
                }
            }
        }
        return result
    } catch (e: CancellationException) {
        exit = "cancelled"
        // Close the streaming session so the controller doesn't wait forever for a final
        // chunk (stuck Speaking state / unclosed chunk channel).
        withContext(NonCancellable) {
            runCatching {
                val current = session
                if (current != null && current === held) dropHeld(current) else current?.cancel()
            }
        }
        throw e
        } finally {
            if (BuildConfig.DEBUG) Log.d(VOICE_TIMING_TAG, "chunkLoopEnd appended=$appended exit=$exit")
        }
    }

/**
 * The first chunk [planSpeech] would queue for [text] (#2651): the heat start rule speaks exactly this, so the
 * cut matches the chunker's cut and never splits a number, price or markdown. Falls back to [text] when the
 * plan has no chunk, which cannot happen for non-blank text.
 */
internal fun firstSpeechChunk(text: String): String =
    planSpeech(text).steps.firstOrNull { it is SpeechStep.Chunk }?.let { (it as SpeechStep.Chunk).text } ?: text

/** One queued step of a planned reply: a chunk of speech, or the silence after a [SpeechPause.MARKER]. */
internal sealed interface SpeechStep {
    data class Chunk(val text: String, val isFinal: Boolean) : SpeechStep
    data object Pause : SpeechStep
}

/** A reply cut into steps. [spokenText] is the reply's normalised text, the request a session opens with. */
private class SpeechPlan(val spokenText: String, val steps: List<SpeechStep>)

/**
 * Cuts [text] into the chunks [speakInSentenceChunks] queues, in order. The cut depends only on the text, so the
 * steps of a confirmed reply can be compared with the chunks a stream already queued.
 */
private fun planSpeech(text: String): SpeechPlan {
    val segments = text.split(SpeechPause.MARKER).map(::normalizeChatTextForSpeech).filter { it.isNotBlank() }
    val steps = mutableListOf<SpeechStep>()
    var isFirst = true
    segments.forEachIndexed { index, segment ->
        val buffer = StringBuilder(segment)
        var isFirstInSegment = true
        while (buffer.isNotBlank()) {
            val minLength = when {
                isFirst -> VOICE_FIRST_CHUNK_MIN_LENGTH
                isFirstInSegment -> VOICE_AFTER_PAUSE_CHUNK_MIN_LENGTH
                else -> VOICE_MIN_CHUNK_LENGTH
            }
            var chunk = popNextStreamingSpeechChunk(
                buffer = buffer,
                minChunkLength = minLength,
                preferredChunkLength = Int.MAX_VALUE,
                force = buffer.length < minLength,
            ) ?: break
            // The whole segment is known here, so a short tail is final and is folded into this chunk.
            val tail = buffer.toString().trim()
            if (tail.isNotEmpty() && tail.length < VOICE_MIN_FINAL_CHUNK_LENGTH) {
                buffer.setLength(0)
                chunk = "$chunk ${finalizeChatTextForSpeech(tail)}"
            }
            steps += SpeechStep.Chunk(chunk, isFinal = false)
            isFirst = false
            isFirstInSegment = false
        }
        // Residual text that didn't form a clean chunk boundary.
        if (buffer.isNotBlank()) {
            val residual = finalizeChatTextForSpeech(buffer.toString())
            if (residual.isNotBlank()) steps += SpeechStep.Chunk(residual, isFinal = false)
            isFirst = false
        }
        if (index != segments.lastIndex) steps += SpeechStep.Pause
    }
    // Nothing to say still closes the session, so it reports SpeakingStopped.
    val lastChunk = steps.indexOfLast { it is SpeechStep.Chunk }
    if (lastChunk < 0) {
        steps += SpeechStep.Chunk("", isFinal = true)
    } else {
        steps[lastChunk] = (steps[lastChunk] as SpeechStep.Chunk).copy(isFinal = true)
    }
    return SpeechPlan(spokenText = segments.joinToString(" "), steps = steps)
}

/**
 * The steps still to queue once the stream has queued [streamed] chunks, which are the reply's first chunks in order.
 * Null when the reply does not start with them. The last streamed chunk may be the start of a longer planned chunk
 * (a short final sentence was folded in), so only its remainder is queued. A final step is kept even when it is empty,
 * so the session still closes.
 */
private fun stepsAfterStreamed(steps: List<SpeechStep>, streamed: List<String>): List<SpeechStep>? {
    // The streamed chunks come from the reply's first segment, which is the leading run of chunk steps.
    val head = steps.takeWhile { it is SpeechStep.Chunk }.map { it as SpeechStep.Chunk }
    if (streamed.size > head.size) return null
    for (index in streamed.indices) {
        val planned = head[index].text
        val matches = if (index < streamed.lastIndex) planned == streamed[index] else planned.startsWith(streamed[index])
        if (!matches) return null
    }
    val rest = mutableListOf<SpeechStep>()
    var skipped = 0
    for (step in steps) {
        if (step is SpeechStep.Chunk && skipped < streamed.size) {
            val remainder = step.text.substring(streamed[skipped].length).trim()
            skipped++
            if (remainder.isNotEmpty() || step.isFinal) rest += SpeechStep.Chunk(remainder, step.isFinal)
        } else {
            rest += step
        }
    }
    return rest
}

/**
 * Chunks of a streamed reply already queued in [session] before the reply was confirmed (#1923, #2265). They are the
 * reply's first chunks, in order. [session] is null when the held playback had already ended; the rest of the reply
 * then plays on a new session.
 */
internal class PresynthesisedSpeech(
    val session: VoiceOutputStreamingSession?,
    val streamedChunks: List<String>,
)

/**
 * The sentence chunks [speakInSentenceChunks] cuts from the streamed [prefix] of a reply, in order (#2265). A chunk
 * is returned only when it ends inside the prefix. A sentence end at the very end of the prefix can still change once
 * more text arrives ("3." may become "3.14"), so it waits. Text after a [SpeechPause.MARKER] is left to the confirmed
 * reply. The confirmed reply can still differ from the prefix, so the caller checks each chunk when it is confirmed.
 */
internal fun streamedSpeechChunks(prefix: String): List<String> {
    val buffer = StringBuilder(normalizeChatTextForSpeech(prefix.substringBefore(SpeechPause.MARKER)))
    val chunks = mutableListOf<String>()
    while (true) {
        val minLength = if (chunks.isEmpty()) VOICE_FIRST_CHUNK_MIN_LENGTH else VOICE_MIN_CHUNK_LENGTH
        val chunk = popNextStreamingSpeechChunk(
            buffer = buffer,
            minChunkLength = minLength,
            preferredChunkLength = Int.MAX_VALUE,
            force = false,
        ) ?: break
        if (buffer.isEmpty()) break
        chunks += chunk
    }
    return chunks
}
