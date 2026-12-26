package com.kernel.ai.core.voice

import android.util.Log
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import com.kernel.ai.core.inference.diagnostics.TtsFailure
import com.kernel.ai.core.voice.kokoro.KokoroVoiceOutputController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "KernelAI"

/**
 * Fallback/selector [VoiceOutputController] that respects [VoiceOutputPreferences].
 *
 * - [VoiceOutputEngine.AndroidTts] routes directly to [AndroidTextToSpeechController].
 * - [VoiceOutputEngine.SherpaExperimental] tries [SherpaOnnxVoiceOutputController] first, but
 *   still falls back to Android TTS if Sherpa assets/runtime are missing or if synthesis fails.
 * - [VoiceOutputEngine.KokoroExperimental] tries [KokoroVoiceOutputController] first, then Inflect Micro, then Android TTS.
 * - [VoiceOutputEngine.InflectMicroExperimental] tries the Inflect controller first, but
 *   still falls back to Android TTS if the model/frontend/runtime is unavailable.
 * Events are forwarded from the backend that owns the current speech; see [forward].
 */
@Singleton
class FallbackVoiceOutputController @Inject constructor(
    private val voiceOutputPreferences: VoiceOutputPreferences,
    private val sherpa: SherpaOnnxVoiceOutputController,
    private val inflect: InflectMicroVoiceOutputController,
    private val androidTts: AndroidTextToSpeechController,
    private val kokoro: KokoroVoiceOutputController,
) : VoiceOutputController, StopReasonAwareVoiceOutput {
    private val activeController = MutableStateFlow<VoiceOutputController>(androidTts)
    /** Set when a streamed reply opens, until its audio stops or it fails before any audio (#2250). Written under [forwardLock]. */
    private val accepted = MutableStateFlow(false)
    /** Bumped by every user stop, so a streamed open that a user stop overlapped can tell it was stopped (#2250). */
    private val stopGeneration = AtomicLong(0)
    /** Replies accepted so far; a reply's accept token is the count it got. Guarded by [forwardLock]. */
    private var acceptCount = 0L
    /** Accept token of the reply whose SpeakingStarted was forwarded last. Guarded by [forwardLock]. */
    private var startedAccept = 0L
    @Volatile private var liveStream: RecordedStreamingSession? = null
    /** Engines with a speak attempt in progress, and how many. A stop they emit is held until the attempts return (#2295). Guarded by [forwardLock]. */
    private val speakAttempts = mutableMapOf<VoiceOutputController, Int>()
    /** Engines whose speech owner emitted SpeakingStopped during an attempt; decided when the attempt returns. Guarded by [forwardLock]. */
    private val heldStops = mutableSetOf<VoiceOutputController>()
    /** Engines whose running attempts were released by an explicit stop: their stops are forwarded at once. Guarded by [forwardLock]. */
    private val releasedAttempts = mutableSetOf<VoiceOutputController>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Forwards engine events with no dispatch hop, so the upstream is subscribed before any speech starts (#2241). */
    private val eventsScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, error ->
            Log.e(TAG, "Voice output event forwarding failed", error)
        },
    )

    /**
     * Events of the engine that owns the speech (#2239). Each engine is collected for the controller's lifetime, so a
     * switch never cancels the subscription that is about to receive the outgoing engine's SpeakingStopped.
     */
    private val forwardedEvents = MutableSharedFlow<VoiceOutputEvent>(extraBufferCapacity = Channel.UNLIMITED)
    override val events: Flow<VoiceOutputEvent> = forwardedEvents.asSharedFlow()

    /** Makes [forward]'s decide-then-emit step atomic, so an outgoing stop cannot be emitted after a newer start. */
    private val forwardLock = Any()

    /** Engine whose forwarded SpeakingStarted is still owed a SpeakingStopped. Guarded by [forwardLock]. */
    private var speechOwner: VoiceOutputController? = null

    init {
        for (controller in listOf(sherpa, kokoro, inflect, androidTts)) {
            eventsScope.launch {
                controller.events.collect { event -> forward(controller, event) }
            }
        }
    }

    /**
     * Decides by speech ownership, not by which engine is active when the event is delivered. A playback unwinds on its
     * own thread, so an outgoing engine's SpeakingStopped usually arrives after [activate] has switched the engine.
     * - A start is forwarded from the active engine, which then owns the speech.
     * - A stop is forwarded from the active engine or from the owner, and clears the owner.
     * - A stop from the owner during a speak attempt is held until the attempt returns (see [speakAttempt], #2295),
     *   unless an explicit stop released that attempt (see [stopWith]).
     * - Any other stop is dropped: a superseded engine's stop, or a stop for a start that was never forwarded.
     */
    private fun forward(controller: VoiceOutputController, event: VoiceOutputEvent) {
        synchronized(forwardLock) {
            val isActive = controller === activeController.value
            when (event) {
                is VoiceOutputEvent.SpeakingStarted -> if (isActive) {
                    // A stop still held for this engine ends the reply that this start supersedes (#2295).
                    if (heldStops.remove(controller)) emitStopped()
                    speechOwner = controller
                    startedAccept = acceptCount
                    forwardedEvents.tryEmit(event)
                }

                VoiceOutputEvent.SpeakingStopped -> if (isActive || controller === speechOwner) {
                    if (controller === speechOwner && controller in speakAttempts && controller !in releasedAttempts) {
                        heldStops += controller
                    } else {
                        speechOwner = null
                        emitStopped()
                    }
                }

                // A refused reply never reports SpeakingStarted. Marking it started here lets its stop clear the volume-key
                // acceptance (#2372).
                VoiceOutputEvent.SpeakingRefused -> if (isActive || controller === speechOwner) {
                    speechOwner = controller
                    startedAccept = acceptCount
                    forwardedEvents.tryEmit(event)
                }

                // A notice, not speech: it changes no ownership, so it is passed on only from the active engine (#2522).
                VoiceOutputEvent.KokoroMemoryFallback -> if (isActive) forwardedEvents.tryEmit(event)
            }
        }
    }

    /**
     * A stop that ends the reply also ends its acceptance, so a volume key after it falls through to the system (#2250).
     * A stop that ends an earlier reply leaves a newer accepted reply alone: it ends only if no reply was accepted since
     * the reply that started last. Guarded by [forwardLock].
     */
    private fun emitStopped() {
        if (acceptCount == startedAccept) accepted.value = false
        forwardedEvents.tryEmit(VoiceOutputEvent.SpeakingStopped)
    }

    /** Accepts a streamed reply and returns its token: the number of replies accepted so far (#2250). */
    private fun accept(): Long = synchronized(forwardLock) {
        acceptCount++
        accepted.value = true
        acceptCount
    }

    /** Ends a reply's acceptance, unless a reply accepted after it has been accepted since (#2250). */
    private fun clearAccepted(token: Long) = synchronized(forwardLock) {
        if (acceptCount == token) accepted.value = false
    }

    override val replyAccepted: StateFlow<Boolean> = accepted.asStateFlow()

    override suspend fun warmUp(): VoiceOutputResult = when (voiceOutputPreferences.selectedEngine.first()) {
        VoiceOutputEngine.AndroidTts -> warmUpAndroidTts()
        VoiceOutputEngine.SherpaExperimental -> warmUpSherpaOrFallback()
        VoiceOutputEngine.KokoroExperimental -> warmUpKokoroOrFallback()
        VoiceOutputEngine.InflectMicroExperimental -> warmUpInflectOrFallback()
    }

    override suspend fun speak(request: VoiceSpeakRequest): VoiceOutputResult {
        // A one-shot reply is not accepted: a stop during its warm-up is not honoured, so the volume press must fall through (#2250).
        // A one-shot reply (slot prompt, widget) replaces a streamed one that is still playing.
        endLiveStream(SpeakEndReason.REPLACED)
        // Clear the replaced streamed reply's acceptance: Android, Kokoro and Inflect never clear it themselves (L4).
        synchronized(forwardLock) { accepted.value = false }
        val engine = voiceOutputPreferences.selectedEngine.first()
        JandalEvents.record("tts", "engine_select", "engine" to engine)
        return when (engine) {
            VoiceOutputEngine.AndroidTts -> {
                activate(androidTts)
                androidTts.speak(request)
            }

            VoiceOutputEngine.SherpaExperimental -> recordedSpeak(engine, request) { speakWithSherpaFallback(request) }
            VoiceOutputEngine.KokoroExperimental -> recordedSpeak(engine, request) { speakWithKokoroFallback(request) }
            VoiceOutputEngine.InflectMicroExperimental -> recordedSpeak(engine, request) { speakWithInflectFallback(request) }
        }
    }

    /**
     * Records engine-level speak start/end for the non-Android engines (#1870). The Android path
     * records its own events in [AndroidTextToSpeechController]. Only the engine enum, a length
     * and Booleans are logged; the text is never recorded.
     */
    private suspend inline fun recordedSpeak(
        engine: VoiceOutputEngine,
        request: VoiceSpeakRequest,
        speak: () -> VoiceOutputResult,
    ): VoiceOutputResult {
        JandalEvents.record("tts", "speak_start", "engine" to engine, "chars" to request.text.trim().length)
        val result = speak()
        val spoken = result is VoiceOutputResult.Spoken
        if (!spoken) JandalEvents.record("tts", "speak_failed", "engine" to engine, "category" to TtsFailure.UNAVAILABLE)
        JandalEvents.record("tts", "speak_end", "engine" to engine, "spoken" to spoken)
        return result
    }

    override suspend fun openStreamingSession(request: VoiceSpeakRequest): VoiceOutputStreamingSession {
        // Read before accepting, so a stop that lands in between still counts as overlapping this open (#2250).
        val generation = stopGeneration.get()
        val token = accept()
        val session = try {
            openEngineStreamingSession(request)
        } catch (error: Throwable) {
            clearAccepted(token)
            throw error
        }
        // A user stop during warm-up found nothing to cancel yet (#2250). The session has played nothing: its text is only appended later.
        if (stopGeneration.get() != generation) {
            clearAccepted(token)
            session.cancel()
            return StoppedStreamingSession
        }
        return AcceptedStreamingSession(session, token)
    }

    /** Stands in for a streamed reply that a stop cancelled while its engine was still opening: the text is dropped. */
    private object StoppedStreamingSession : VoiceOutputStreamingSession {
        override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult = VoiceOutputResult.Spoken
        // Its text never plays, so the session is already ended and never started.
        override val playbackEnded: Boolean get() = true
        override val playbackStarted: Boolean get() = false
    }

    private suspend fun openEngineStreamingSession(request: VoiceSpeakRequest): VoiceOutputStreamingSession {
        val engine = voiceOutputPreferences.selectedEngine.first()
        JandalEvents.record("tts", "engine_select", "engine" to engine)
        return when (engine) {
            VoiceOutputEngine.AndroidTts -> {
                activate(androidTts)
                androidTts.openStreamingSession(request)
            }

            VoiceOutputEngine.SherpaExperimental -> openSherpaStreamingSessionOrFallback(request, engine)
            VoiceOutputEngine.KokoroExperimental -> openKokoroStreamingSessionOrFallback(request, engine)
            VoiceOutputEngine.InflectMicroExperimental -> openInflectStreamingSessionOrFallback(request, engine)
        }
    }

    /** #1923: Sherpa pre-synthesis only; Kokoro and other engines confirm on the normal path. */
    override suspend fun openPreSynthesisedSession(request: VoiceSpeakRequest): VoiceOutputStreamingSession? {
        val engine = voiceOutputPreferences.selectedEngine.first()
        if (engine != VoiceOutputEngine.SherpaExperimental) return null
        if (sherpa.readyForNewReply() is VoiceOutputResult.Unavailable) return null
        activate(sherpa)
        val held = recordedStreamSession(engine, sherpa, sherpa.openPreSynthesisedSession(request))
        return PresynthesisedStreamingSession(held)
    }

    override fun stop() = stopWith(SpeakEndReason.STOPPED)

    /** Kokoro and Sherpa finish their chunk in place (#2579). Any other case is a full stop, as before. */
    override fun stopAfterCurrentChunk(): Boolean {
        if (kokoro.stopAfterCurrentChunk() || sherpa.stopAfterCurrentChunk()) return true
        stop()
        return false
    }

    override fun stop(reason: SpeechStopReason) = stopWith(reason.toEndReason())

    private fun stopWith(reason: SpeakEndReason) {
        synchronized(forwardLock) { accepted.value = false }
        // Only a user stop cancels a streamed open. A plain stop must not drop an unrelated reply that is still warming up (#2250).
        if (reason == SpeakEndReason.STOPPED_BY_USER) stopGeneration.incrementAndGet()
        endLiveStream(reason)
        // An explicit stop has no hand-off to wait for, so the running attempts stop holding their engine's stops (#2295).
        synchronized(forwardLock) { releasedAttempts += speakAttempts.keys }
        sherpa.stop()
        kokoro.stop()
        inflect.stop()
        androidTts.stop()
    }

    private suspend fun warmUpAndroidTts(): VoiceOutputResult {
        activate(androidTts)
        return androidTts.warmUp()
    }

    private suspend fun warmUpSherpaOrFallback(): VoiceOutputResult {
        val sherpaResult = sherpa.warmUp()
        return if (sherpaResult !is VoiceOutputResult.Unavailable) {
            // L-D: a reply in progress keeps its engine. Activating Sherpa here would stop an Android-routed reply mid-sentence.
            // The next reply's own path (speak, openStreamingSession, openPreSynthesisedSession) activates its engine.
            if (!accepted.value) {
                Log.i(TAG, "Sherpa-ONNX TTS selected as active voice output backend.")
                activate(sherpa)
            }
            sherpaResult
        } else {
            Log.i(
                TAG,
                "Sherpa-ONNX TTS unavailable (${sherpaResult.message}); routing to Android TTS fallback.",
            )
            recordFallback(VoiceOutputEngine.SherpaExperimental)
            activate(androidTts)
            androidTts.warmUp()
        }
    }

    private suspend fun warmUpKokoroOrFallback(): VoiceOutputResult {
        // Memory-checked (#2522): a low-memory refusal here falls back without a notice, and never loads Kokoro unchecked.
        val result = kokoro.warmUpIfHeadroom()
        if (result !is VoiceOutputResult.Unavailable) {
            activate(kokoro)
            return result
        }
        val inflectResult = inflect.warmUp()
        if (inflectResult !is VoiceOutputResult.Unavailable) {
            activate(inflect)
            return inflectResult
        }
        activate(androidTts)
        return androidTts.warmUp()
    }

    private suspend fun speakWithKokoroFallback(request: VoiceSpeakRequest): VoiceOutputResult {
        // Kokoro is activated before its gated load: a refusal's memory notice is forwarded only from the active engine (#2522).
        activate(kokoro)
        val result = kokoro.warmUpForReply()
        if (result is VoiceOutputResult.Unavailable) {
            Log.i(
                TAG,
                "Kokoro TTS unavailable (${result.message}); routing one-shot speech to Inflect Micro fallback.",
            )
        }
        if (result !is VoiceOutputResult.Unavailable) {
            activate(kokoro)
            var handedOff = false
            val handOff = HandOff()
            val spoken = speakAttempt(kokoro, handOff) {
                kokoro.speakWithRemainder(request) { text ->
                    handedOff = true
                    recordFallback(VoiceOutputEngine.KokoroExperimental, VoiceOutputEngine.InflectMicroExperimental)
                    speakWithInflectOrAndroid(request.copy(text = text))
                        .also { handOff.spoken = it !is VoiceOutputResult.Unavailable }
                }
            }
            // Once Kokoro has played audio, a hand-off's result stands: speaking the whole reply again would repeat it.
            if (handedOff || spoken !is VoiceOutputResult.Unavailable) return spoken
        }
        recordFallback(VoiceOutputEngine.KokoroExperimental, VoiceOutputEngine.InflectMicroExperimental)
        return speakWithInflectOrAndroid(request)
    }

    /**
     * Speaks with Inflect Micro, and with Android TTS only when Inflect Micro is unavailable too (#2117). The Inflect
     * attempt holds its stops and records a hand-off to Android TTS that spoke (#2295).
     */
    private suspend fun speakWithInflectOrAndroid(request: VoiceSpeakRequest): VoiceOutputResult {
        val handOff = HandOff()
        return speakAttempt(inflect, handOff) {
            val inflectResult = inflect.prepareForReply()
            if (inflectResult !is VoiceOutputResult.Unavailable) {
                activate(inflect)
                val spoken = inflect.speak(request)
                if (spoken !is VoiceOutputResult.Unavailable) return@speakAttempt spoken
            }
            recordFallback(VoiceOutputEngine.InflectMicroExperimental)
            activate(androidTts)
            val androidResult = androidTts.warmUp()
            if (androidResult is VoiceOutputResult.Unavailable) return@speakAttempt androidResult
            androidTts.speak(request).also { handOff.spoken = it !is VoiceOutputResult.Unavailable }
        }
    }

    private suspend fun openKokoroStreamingSessionOrFallback(
        request: VoiceSpeakRequest,
        engine: VoiceOutputEngine,
    ): VoiceOutputStreamingSession {
        // Activated before the gated load, as in speakWithKokoroFallback, so the refusal notice is forwarded (#2522).
        activate(kokoro)
        val result = kokoro.warmUpForReply()
        if (result !is VoiceOutputResult.Unavailable) {
            var handedOff = false
            val handOff = HandOff()
            val kokoroSession = recordedStreamSession(
                engine,
                kokoro,
                kokoro.openStreamingSessionWithRemainder(request) { text ->
                    handedOff = true
                    recordFallback(VoiceOutputEngine.KokoroExperimental, VoiceOutputEngine.InflectMicroExperimental)
                    speakWithInflectOrAndroid(request.copy(text = text))
                        .also { handOff.spoken = it !is VoiceOutputResult.Unavailable }
                },
            )
            return kokoroStreamWithInflectFallback(request, kokoroSession, handOff) { handedOff }
        }
        Log.i(
            TAG,
            "Kokoro TTS unavailable (${result.message}); routing streaming session to Inflect Micro fallback.",
        )
        recordFallback(VoiceOutputEngine.KokoroExperimental, VoiceOutputEngine.InflectMicroExperimental)
        return openInflectStreamingSessionOrFallback(request, VoiceOutputEngine.InflectMicroExperimental)
    }

    /**
     * Kokoro reports a reply it could not start only on the final append, and only when none of its audio was queued
     * (VoiceReplyStream). Its buffered text is then unplayed: Inflect Micro speaks it whole, and Android TTS is used only
     * if Inflect Micro is unavailable too (#2117). A chunk that fails after audio has queued hands the rest of the reply
     * to Inflect Micro inside the Kokoro session, so this wrapper never re-speaks it.
     */
    private fun kokoroStreamWithInflectFallback(
        request: VoiceSpeakRequest,
        kokoroSession: VoiceOutputStreamingSession,
        handOff: HandOff,
        handedOff: () -> Boolean,
    ): VoiceOutputStreamingSession = object : VoiceOutputStreamingSession {
        private val buffer = StreamedReplyBuffer()
        private var isClosed = false

        override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
            if (isClosed) return VoiceOutputResult.Spoken
            buffer.add(text)
            if (!isFinal) return kokoroSession.append(text, isFinal = false)

            isClosed = true
            val kokoroResult = speakAttempt(kokoro, handOff) { kokoroSession.append(text, isFinal = true) }
            if (kokoroResult !is VoiceOutputResult.Unavailable) return kokoroResult
            // A hand-off already spoke the rest of the reply through Inflect Micro: never re-speak it whole.
            if (handedOff()) return kokoroResult
            val finalText = buffer.text()
            if (finalText.isBlank()) return kokoroResult
            Log.w(TAG, "Kokoro streaming synthesis failed (${kokoroResult.message}); routing to Inflect Micro fallback.")
            recordFallback(VoiceOutputEngine.KokoroExperimental, VoiceOutputEngine.InflectMicroExperimental)
            return speakWithInflectOrAndroid(request.copy(text = finalText))
        }

        override suspend fun appendPause(durationMs: Long) {
            if (!isClosed) kokoroSession.appendPause(durationMs)
        }

        override suspend fun cancel() {
            if (isClosed) return
            isClosed = true
            // Cancellation must not start speaking the buffered text (same rule as the Inflect streaming session).
            kokoroSession.cancel()
        }
    }

    private suspend fun speakWithSherpaFallback(request: VoiceSpeakRequest): VoiceOutputResult {
        val handOff = HandOff()
        return speakAttempt(sherpa, handOff) {
            val warmUpResult = sherpa.readyForNewReply()
            if (warmUpResult !is VoiceOutputResult.Unavailable) {
                activate(sherpa)
                val sherpaResult = sherpa.speak(request)
                if (sherpaResult !is VoiceOutputResult.Unavailable) {
                    return@speakAttempt sherpaResult
                }
                Log.w(
                    TAG,
                    "Sherpa-ONNX TTS speak failed (${sherpaResult.message}); routing to Android TTS fallback.",
                )
            } else {
                Log.i(
                    TAG,
                    "Sherpa-ONNX TTS unavailable (${warmUpResult.message}); routing to Android TTS fallback.",
                )
            }

            recordFallback(VoiceOutputEngine.SherpaExperimental)
            activate(androidTts)
            val androidWarmUpResult = androidTts.warmUp()
            if (androidWarmUpResult is VoiceOutputResult.Unavailable) {
                return@speakAttempt androidWarmUpResult
            }
            androidTts.speak(request).also { handOff.spoken = it !is VoiceOutputResult.Unavailable }
        }
    }

    private suspend fun warmUpInflectOrFallback(): VoiceOutputResult {
        val inflectResult = inflect.warmUp()
        return if (inflectResult !is VoiceOutputResult.Unavailable) {
            Log.i(TAG, "Inflect Micro TTS selected as active voice output backend.")
            activate(inflect)
            inflectResult
        } else {
            Log.i(
                TAG,
                "Inflect Micro TTS unavailable (${inflectResult.message}); routing to Android TTS fallback.",
            )
            recordFallback(VoiceOutputEngine.InflectMicroExperimental)
            activate(androidTts)
            androidTts.warmUp()
        }
    }

    private suspend fun speakWithInflectFallback(request: VoiceSpeakRequest): VoiceOutputResult {
        val handOff = HandOff()
        return speakAttempt(inflect, handOff) {
            val warmUpResult = inflect.prepareForReply()
            if (warmUpResult !is VoiceOutputResult.Unavailable) {
                activate(inflect)
                val inflectResult = inflect.speak(request)
                if (inflectResult !is VoiceOutputResult.Unavailable) return@speakAttempt inflectResult
                Log.w(
                    TAG,
                    "Inflect Micro TTS speak failed (${inflectResult.message}); routing to Android TTS fallback.",
                )
            } else {
                Log.i(
                    TAG,
                    "Inflect Micro TTS unavailable (${warmUpResult.message}); routing to Android TTS fallback.",
                )
            }
            recordFallback(VoiceOutputEngine.InflectMicroExperimental)
            activate(androidTts)
            val androidWarmUpResult = androidTts.warmUp()
            if (androidWarmUpResult is VoiceOutputResult.Unavailable) return@speakAttempt androidWarmUpResult
            androidTts.speak(request).also { handOff.spoken = it !is VoiceOutputResult.Unavailable }
        }
    }

    private suspend fun openInflectStreamingSessionOrFallback(
        request: VoiceSpeakRequest,
        engine: VoiceOutputEngine,
    ): VoiceOutputStreamingSession {
        val warmUpResult = inflect.prepareForReply()
        if (warmUpResult !is VoiceOutputResult.Unavailable) {
            activate(inflect)
            val inflectSession = recordedStreamSession(engine, inflect, inflect.openStreamingSession(request))
            return object : VoiceOutputStreamingSession {
                private val buffer = StreamedReplyBuffer()
                private var isClosed = false
                private val handOff = HandOff()

                override suspend fun append(
                    text: String,
                    isFinal: Boolean,
                ): VoiceOutputResult {
                    if (isClosed) return VoiceOutputResult.Spoken
                    buffer.add(text)
                    if (!isFinal) return inflectSession.append(text, isFinal = false)

                    isClosed = true
                    return speakAttempt(inflect, handOff) {
                        val inflectResult = inflectSession.append(text, isFinal = true)
                        if (inflectResult !is VoiceOutputResult.Unavailable) return@speakAttempt inflectResult

                        val finalText = buffer.text()
                        if (finalText.isBlank()) return@speakAttempt inflectResult
                        Log.w(
                            TAG,
                            "Inflect Micro TTS streaming synthesis failed (${inflectResult.message}); " +
                                "routing to Android TTS fallback.",
                        )
                        recordFallback(VoiceOutputEngine.InflectMicroExperimental)
                        activate(androidTts)
                        val androidWarmUpResult = androidTts.warmUp()
                        if (androidWarmUpResult is VoiceOutputResult.Unavailable) {
                            return@speakAttempt androidWarmUpResult
                        }
                        androidTts.speak(request.copy(text = finalText))
                            .also { handOff.spoken = it !is VoiceOutputResult.Unavailable }
                    }
                }

                override suspend fun appendPause(durationMs: Long) {
                    if (!isClosed) inflectSession.appendPause(durationMs)
                }

                override suspend fun cancel() {
                    if (isClosed) return
                    isClosed = true
                    // Close the inner session without the Android TTS fallback — cancellation
                    // must not start speaking the buffered text.
                    inflectSession.cancel()
                }
            }
        }
        Log.i(
            TAG,
            "Inflect Micro TTS unavailable (${warmUpResult.message}); routing streaming session to Android TTS fallback.",
        )
        recordFallback(VoiceOutputEngine.InflectMicroExperimental)
        activate(androidTts)
        val androidWarmUpResult = androidTts.warmUp()
        return if (androidWarmUpResult is VoiceOutputResult.Unavailable) {
            object : VoiceOutputStreamingSession {
                override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult =
                    androidWarmUpResult
            }
        } else {
            androidTts.openStreamingSession(request)
        }
    }

    private suspend fun openSherpaStreamingSessionOrFallback(
        request: VoiceSpeakRequest,
        engine: VoiceOutputEngine,
    ): VoiceOutputStreamingSession {
        val warmUpResult = sherpa.readyForNewReply()
        if (warmUpResult !is VoiceOutputResult.Unavailable) {
            activate(sherpa)
            return recordedStreamSession(engine, sherpa, sherpa.openStreamingSession(request))
        }

        Log.i(
            TAG,
            "Sherpa-ONNX TTS unavailable (${warmUpResult.message}); routing streaming session to Android TTS fallback.",
        )
        recordFallback(VoiceOutputEngine.SherpaExperimental)
        activate(androidTts)
        val androidWarmUpResult = androidTts.warmUp()
        return if (androidWarmUpResult is VoiceOutputResult.Unavailable) {
            object : VoiceOutputStreamingSession {
                override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult =
                    androidWarmUpResult
            }
        } else {
            androidTts.openStreamingSession(request)
        }
    }

    /** Joins streamed sentence chunks for a fallback speak. Chunks arrive without a separator. */
    private class StreamedReplyBuffer {
        private val buffered = StringBuilder()

        fun add(chunk: String) {
            if (chunk.isBlank()) return
            // One space between sentences, so the fallback does not read "degrees.Today's" as one run.
            if (buffered.isNotEmpty() && !buffered.last().isWhitespace() && !chunk.first().isWhitespace()) {
                buffered.append(' ')
            }
            buffered.append(chunk)
        }

        fun text(): String = buffered.toString().trim()
    }

    /** Records streaming speak start, final append and cancel for a non-Android engine (#1870). */
    private fun recordedStreamSession(
        engine: VoiceOutputEngine,
        controller: VoiceOutputController,
        delegate: VoiceOutputStreamingSession,
    ): VoiceOutputStreamingSession {
        liveStream?.abandon(SpeakEndReason.REPLACED)
        JandalEvents.record("tts", "speak_start", "engine" to engine, "streaming" to true)
        return RecordedStreamingSession(engine, delegate, controller.events, scope).also { liveStream = it }
    }

    /**
     * Records a fallback from [from] to [to] (Android TTS unless stated), so the export shows which engine failed and why
     * (#1870). A Kokoro hand-over to Inflect Micro is recorded too: otherwise a wedged Kokoro leaves only a log line (#2327).
     */
    private fun recordFallback(from: VoiceOutputEngine, to: VoiceOutputEngine = VoiceOutputEngine.AndroidTts) {
        JandalEvents.record("tts", "fallback", "from" to from, "to" to to, "reason" to TtsFailure.UNAVAILABLE)
    }

    /** Whether a speak attempt handed the rest of its reply to another engine that spoke it (#2295). */
    private class HandOff {
        var spoken = false
    }

    /**
     * Runs one speak attempt on [controller], which may hand the rest of the reply to another engine via [handOff]. A
     * SpeakingStopped that [controller] emits during the attempt is held, because it may be the outgoing engine of a
     * hand-off rather than the end of the reply; [endSpeakAttempt] decides it when the attempt returns (#2295).
     */
    private suspend fun speakAttempt(
        controller: VoiceOutputController,
        handOff: HandOff = HandOff(),
        attempt: suspend () -> VoiceOutputResult,
    ): VoiceOutputResult {
        synchronized(forwardLock) { speakAttempts.merge(controller, 1, Int::plus) }
        try {
            return attempt()
        } finally {
            endSpeakAttempt(controller, handedOff = handOff.spoken)
        }
    }

    /**
     * Once the last attempt on [controller] returns, its held stop is forwarded unless another engine spoke the rest of
     * the reply ([handedOff]), and a stop for a reply that already moved on to another owner is dropped.
     */
    private fun endSpeakAttempt(controller: VoiceOutputController, handedOff: Boolean) {
        synchronized(forwardLock) {
            val remaining = checkNotNull(speakAttempts[controller]) - 1
            if (remaining > 0) {
                speakAttempts[controller] = remaining
                return
            }
            speakAttempts.remove(controller)
            releasedAttempts.remove(controller)
            if (!heldStops.remove(controller) || speechOwner !== controller) return
            speechOwner = null
            if (!handedOff) emitStopped()
        }
    }

    private fun activate(controller: VoiceOutputController) {
        if (controller !== sherpa && controller !== kokoro) endLiveStream(SpeakEndReason.REPLACED)
        // Stop the outgoing engines; their SpeakingStopped is forwarded by speech ownership (see [forward], #2239).
        stopInactiveControllers(controller)
        activeController.value = controller
    }

    /** Ends the live streamed reply's `speak_end` with [reason] before its playback is torn down. */
    private fun endLiveStream(reason: SpeakEndReason) {
        liveStream?.abandon(reason)
        liveStream = null
    }

    /**
     * Keeps a streamed reply accepted until its audio stops (#2250). A failed append, or a final append with no text
     * to say, clears it at once: no SpeakingStopped follows. A session the controller records directly (Sherpa) clears it
     * when its playback ends ([RecordedStreamingSession.ended]). Any other reply that plays nothing is cleared by the next
     * stop, so one volume press after it is swallowed.
     */
    private inner class AcceptedStreamingSession(
        private val delegate: VoiceOutputStreamingSession,
        private val token: Long,
        alreadyQueuedText: Boolean = false,
    ) : VoiceOutputStreamingSession {
        private var sawText = alreadyQueuedText

        init {
            (delegate as? RecordedStreamingSession)?.let { recorded ->
                scope.launch { recorded.ended.await(); clearAccepted(token) }
            }
        }

        override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
            if (text.isNotBlank()) sawText = true
            val result = delegate.append(text, isFinal)
            if (result is VoiceOutputResult.Unavailable || (isFinal && !sawText)) clearAccepted(token)
            return result
        }

        override suspend fun appendPause(durationMs: Long) = delegate.appendPause(durationMs)

        override val playbackEnded: Boolean get() = delegate.playbackEnded
        override val playbackStarted: Boolean get() = delegate.playbackStarted

        override suspend fun release(request: VoiceSpeakRequest): Boolean = delegate.release(request)

        override suspend fun cancel() {
            clearAccepted(token)
            delegate.cancel()
        }
    }

    /**
     * A held Sherpa reply (#1923, #2265). It is not accepted while held: nothing has played. [release] accepts it
     * from the release that starts its playback until its audio stops, so a volume press in the window before the
     * first audio stops it (#2250). A user stop during the release does not accept it.
     */
    private inner class PresynthesisedStreamingSession(
        private val delegate: VoiceOutputStreamingSession,
    ) : VoiceOutputStreamingSession {
        private var accepted: AcceptedStreamingSession? = null

        override val playbackEnded: Boolean get() = delegate.playbackEnded
        override val playbackStarted: Boolean get() = delegate.playbackStarted

        override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult =
            accepted?.append(text, isFinal) ?: delegate.append(text, isFinal)

        override suspend fun appendPause(durationMs: Long) = (accepted ?: delegate).appendPause(durationMs)

        override suspend fun release(request: VoiceSpeakRequest): Boolean {
            val generation = stopGeneration.get()
            if (!delegate.release(request)) return false
            if (stopGeneration.get() == generation) {
                accepted = AcceptedStreamingSession(delegate, accept(), alreadyQueuedText = true)
            }
            return true
        }

        override suspend fun cancel() {
            val session = accepted
            if (session != null) session.cancel() else delegate.cancel()
        }
    }

    /**
     * Ends the streaming speak event exactly once, when playback ends rather than when the last chunk is
     * queued (#1942), with a [SpeakEndReason]:
     * - an engine that reports its outcome ([ReportsStreamPlaybackOutcome], Sherpa) decides COMPLETED,
     *   ERROR, or STOPPED (a stop that did not come through this controller, e.g. the Settings sample);
     * - other engines end at their SpeakingStarted/SpeakingStopped pair;
     * - a stop, a new reply or an engine switch through this controller ends it first, with its own reason.
     */
    private class RecordedStreamingSession(
        private val engine: VoiceOutputEngine,
        private val delegate: VoiceOutputStreamingSession,
        controllerEvents: Flow<VoiceOutputEvent>,
        scope: CoroutineScope,
    ) : VoiceOutputStreamingSession {
        private val open = AtomicBoolean(true)
        private val outcome = (delegate as? ReportsStreamPlaybackOutcome)?.playbackOutcome

        /** Completes when this event ends, which also ends the acceptance of the reply that opened it (#2250). */
        val ended = CompletableDeferred<Unit>()

        override val playbackEnded: Boolean get() = delegate.playbackEnded
        override val playbackStarted: Boolean get() = delegate.playbackStarted

        /**
         * Watches this session's playback; started before any chunk is queued so no event is missed.
         * Nullable: an outcome that is already complete ends the event before the field is assigned.
         */
        private val playbackWatcher: Job? = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (outcome != null) {
                when (outcome.await()) {
                    StreamPlaybackOutcome.COMPLETED -> end(spoken = true, reason = SpeakEndReason.COMPLETED)
                    StreamPlaybackOutcome.CANCELLED -> end(spoken = false, reason = SpeakEndReason.STOPPED)
                    StreamPlaybackOutcome.FAILED -> fail()
                }
                return@launch
            }
            var started = false
            var refused = false
            controllerEvents.first { event ->
                if (event is VoiceOutputEvent.SpeakingStarted) started = true
                if (!started && event is VoiceOutputEvent.SpeakingRefused) refused = true
                refused || (started && event is VoiceOutputEvent.SpeakingStopped)
            }
            // A refused reply played nothing: it ends now, without waiting for a start that will not come (#2372).
            if (refused) end(spoken = false, reason = SpeakEndReason.STOPPED)
            else end(spoken = true, reason = SpeakEndReason.COMPLETED)
        }

        override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
            val result = delegate.append(text, isFinal)
            if (isFinal && result !is VoiceOutputResult.Spoken) fail()
            return result
        }

        override suspend fun appendPause(durationMs: Long) = delegate.appendPause(durationMs)

        override suspend fun release(request: VoiceSpeakRequest): Boolean = delegate.release(request)

        override suspend fun cancel() {
            delegate.cancel()
            // An outcome-reporting engine keeps playing what was queued; its outcome ends the event.
            if (outcome == null) abandon(SpeakEndReason.STOPPED)
        }

        /** Playback is being torn down (stop, new reply, engine switch), so the event ends now. */
        fun abandon(reason: SpeakEndReason) {
            end(spoken = false, reason = reason)
        }

        private fun fail() {
            if (!open.get()) return
            JandalEvents.record("tts", "speak_failed", "engine" to engine, "category" to TtsFailure.UNAVAILABLE)
            end(spoken = false, reason = SpeakEndReason.ERROR)
        }

        private fun end(spoken: Boolean, reason: SpeakEndReason) {
            if (open.compareAndSet(true, false)) {
                JandalEvents.record("tts", "speak_end", "engine" to engine, "spoken" to spoken, "reason" to reason)
            }
            playbackWatcher?.cancel()
            ended.complete(Unit)
        }
    }

    /**
     * Why a streamed speak ended; logged as `reason=` on `speak_end`. Passed as the enum itself: the event
     * log keeps enum constants and redacts every string. `focus_loss` from #1942 is not a reason: no voice
     * stops on audio-focus loss (Sherpa's focus listener is empty), so it cannot happen.
     */
    private enum class SpeakEndReason {
        COMPLETED,
        STOPPED_BY_USER,
        INTERRUPTED_BACKGROUND,
        /** A new reply, a one-shot speak() or an engine switch replaced it. */
        REPLACED,
        /** A stop with no recorded reason. */
        STOPPED,
        ERROR,
    }

    private fun SpeechStopReason.toEndReason(): SpeakEndReason = when (this) {
        SpeechStopReason.USER -> SpeakEndReason.STOPPED_BY_USER
        SpeechStopReason.BACKGROUND -> SpeakEndReason.INTERRUPTED_BACKGROUND
        SpeechStopReason.NEW_REPLY -> SpeakEndReason.REPLACED
    }

    private fun stopInactiveControllers(active: VoiceOutputController) {
        if (active !== sherpa) sherpa.stop()
        if (active !== kokoro) kokoro.stop()
        if (active !== inflect) inflect.stop()
        if (active !== androidTts) androidTts.stop()
    }
}
