package com.kernel.ai.core.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import com.kernel.ai.core.inference.diagnostics.TtsFailure
import com.kernel.ai.core.inference.diagnostics.TtsEngineKind
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Safety-net window for a TTS engine that never calls back. Armed when the final chunk is queued and re-armed on
 * every utterance callback, so it measures silence rather than reply length.
 */
internal const val PLAYBACK_TIMEOUT_MS = 30_000L

/** Extra safety-net window per character of the next pending utterance: 200 ms is about 5 chars/s, well below speech. */
internal const val PLAYBACK_TIMEOUT_MS_PER_CHAR = 200L

/**
 * Upper bound on the safety-net window. Keeps a silent engine's timeout inside the 5-minute speech hold
 * (InferenceGenerationService), so the timeout, not the hold cap, releases a stuck playback.
 */
internal const val PLAYBACK_TIMEOUT_MAX_MS = 180_000L

/** Safety-net window for an utterance of [textLength] characters, capped at [PLAYBACK_TIMEOUT_MAX_MS]. */
internal fun playbackWatchdogDelayMs(textLength: Int): Long =
    minOf(PLAYBACK_TIMEOUT_MS + textLength * PLAYBACK_TIMEOUT_MS_PER_CHAR, PLAYBACK_TIMEOUT_MAX_MS)

private const val TAG = "KernelAI"
/** The sentinel a refused chunk returns from the speak lock; the engine returns only SUCCESS or ERROR (#2372). */
private const val FOCUS_REFUSED = -2

/**
 * Test seam for [AndroidTextToSpeechController]: creates a [TextToSpeech] instance using
 * either the configured default engine (`enginePackage == null`) or an explicit engine
 * package (the recovery path).
 */
internal fun interface TextToSpeechFactory {
    fun create(listener: TextToSpeech.OnInitListener, enginePackage: String?): TextToSpeech
}

@Singleton
class AndroidTextToSpeechController @Inject constructor(
    @ApplicationContext private val context: Context,
) : VoiceOutputController {

    private var ttsFactory: TextToSpeechFactory = TextToSpeechFactory { listener, enginePackage ->
        if (enginePackage == null) {
            TextToSpeech(context, listener)
        } else {
            TextToSpeech(context, listener, enginePackage)
        }
    }

    /**
     * Package the implicit default-engine attempt targeted, captured from
     * [TextToSpeech.getDefaultEngine] so the recovery path never retries the engine that
     * just failed. The recovery path never reads or writes the device's global
     * `Settings.Secure.TTS_DEFAULT_SYNTH` value.
     */
    private var defaultEnginePackage: String? = null

    /**
     * Installed engines captured from the default-engine attempt via
     * [TextToSpeech.getEngines] (SDK 35+ exposes engine enumeration as an instance API;
     * it reads the package manager, independent of init success). Used only by the
     * recovery path in [selectFallbackEngine].
     */
    private var installedEngines: List<TextToSpeech.EngineInfo>? = null

    internal constructor(
        context: Context,
        ttsFactory: TextToSpeechFactory,
    ) : this(context) {
        this.ttsFactory = ttsFactory
    }

    private data class ActivePlayback(
        val token: Long,
        val utteranceIds: MutableSet<String> = mutableSetOf(),
        var firstChunkText: String? = null,
        var finalChunkQueued: Boolean = false,
        var startLogged: Boolean = false,
        /** Audio focus was refused for this reply: none of its chunks play, and it ends at its final chunk (#2372). */
        var focusRefused: Boolean = false,
        /**
         * Completed when this playback leaves [activePlayback], after its SpeakingStopped has been emitted (#2313).
         * Awaited by speak(awaitPlayback = true) (#2295).
         */
        val finished: CompletableDeferred<Unit> = CompletableDeferred(),
    )

    private data class ActiveUtterance(
        val playbackToken: Long,
        val text: String,
    )

    /** A decided event and, for an event that ends a playback, the [ActivePlayback.finished] to complete after emission. */
    private class PendingEvent(val event: VoiceOutputEvent, val finished: CompletableDeferred<Unit>? = null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _events = MutableSharedFlow<VoiceOutputEvent>(extraBufferCapacity = Channel.UNLIMITED)
    override val events: Flow<VoiceOutputEvent> = _events.asSharedFlow()
    /**
     * Guards playback state, [pendingEvents] and [draining]. Never held across binder IPC or event emission.
     * Lock order: [engineLock] before [playbackLock]. No lock is held while events are emitted.
     */
    private val playbackLock = Any()
    /** Orders engine speak/stop calls with the playback decisions they belong to (#2313). Never taken by a TTS callback. */
    private val engineLock = Any()
    /** Decided events not yet emitted, in decision order. Guarded by [playbackLock]. */
    private val pendingEvents = ArrayDeque<PendingEvent>()
    /** True while one thread emits [pendingEvents], so events leave in decision order. Guarded by [playbackLock]. */
    private var draining = false
    private val activeUtterances = mutableMapOf<String, ActiveUtterance>()
    private val audioManager by lazy {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    private data class ReadyEngine(
        val instance: TextToSpeech,
        val enginePackage: String?,
    )

    private data class LocaleResolution(
        val locale: Locale?,
        val statuses: List<Int>,
        // Only meaningful when locale == null; getVoices() is null when the engine is unbound.
        val engineBound: Boolean = false,
    ) {
        // An unbound engine answers LANG_NOT_SUPPORTED for every locale, so that status is
        // evidence of a missing voice only when the engine is bound.
        val definitelyUnsupported: Boolean
            get() = locale == null && engineBound && statuses.isNotEmpty() &&
                statuses.all { it == TextToSpeech.LANG_NOT_SUPPORTED }
    }

    @Volatile
    private var textToSpeech: TextToSpeech? = null

    @Volatile
    private var activeEnginePackage: String? = null

    /** Shares the complete default-engine/fallback sequence, not just OnInit callback status. */
    @Volatile
    private var initializationDeferred: CompletableDeferred<ReadyEngine?>? = null

    @Volatile
    private var nextPlaybackToken: Long = 0L

    /**
     * Safety net for a TTS engine that never calls back. Armed when the final chunk is queued and re-armed on every
     * utterance callback (see [schedulePlaybackTimeoutFor]). Cancelled on natural completion ([SpeakingStopped]
     * emitted) or when [stop] is called.
     */
    @Volatile
    private var playbackTimeoutJob: Job? = null

    /**
     * Bumped by every cancel and arm, under [playbackLock]. A timer job that wakes with a stale generation was
     * cancelled or superseded, so it must not act even if its delay had already elapsed.
     */
    private var playbackTimeoutGeneration: Long = 0L

    /**
     * Highest playback token issued when [stop] last ran. A reply whose token is at or below it was stopped, so its
     * text is never recorded, focused or spoken (#2325). Written under [engineLock] and [playbackLock]; read under either.
     */
    private var stoppedThroughToken: Long = 0L

    @Volatile
    private var activePlayback: ActivePlayback? = null

    /** Audio focus for speech; a refused request plays nothing (#2372). */
    private val audioFocus by lazy { VoiceOutputAudioFocus({ audioManager }, TAG, "Android TTS") }

    override suspend fun warmUp(): VoiceOutputResult {
        return if (ensureReady() != null) {
            VoiceOutputResult.Spoken
        } else {
            VoiceOutputResult.Unavailable("Text-to-speech is unavailable on this device.")
        }
    }

    override suspend fun speak(request: VoiceSpeakRequest): VoiceOutputResult {
        val text = SpeechCardText.speakable(request.text).trim()
        if (text.isBlank()) return VoiceOutputResult.Spoken
        JandalEvents.record("tts", "speak_start", "chars" to text.length)
        val (playback, superseded) = synchronized(playbackLock) {
            // Issued and made current under one lock, so a stop() cannot land between the two (#2325).
            val previous = activePlayback
            val created = ActivePlayback(token = nextPlaybackToken())
            activePlayback = created
            created to previous
        }
        val playbackToken = playback.token
        // A new speech supersedes one still playing. Completed outside the lock: a waiter may resume inline.
        superseded?.finished?.complete(Unit)
        val result = enqueuePlaybackChunk(
            playbackToken = playbackToken,
            text = text,
            locale = request.locale,
            utteranceId = request.utteranceId,
            queueMode = TextToSpeech.QUEUE_FLUSH,
            isFinal = true,
        )
        if (result is VoiceOutputResult.Spoken) {
            schedulePlaybackTimeoutFor(playbackToken)
        }
        if (request.awaitPlayback && result is VoiceOutputResult.Spoken) playback.finished.await()
        return result
    }

    override suspend fun openStreamingSession(
        request: VoiceSpeakRequest,
    ): VoiceOutputStreamingSession {
        JandalEvents.record("tts", "speak_start", "streaming" to true)
        return object : VoiceOutputStreamingSession {
            // Issued at the first non-blank append, under playbackLock, not at open: a stop between open and that
            // append ends replies issued before it, not this stream (#2325).
            private var streamToken: Long? = null
            private var hasQueuedChunk = false
            private var isClosed = false

            override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
                if (isClosed) return VoiceOutputResult.Spoken

                val normalized = SpeechCardText.speakable(text)
                if (normalized.isBlank()) {
                    if (isFinal) {
                        isClosed = true
                        val token = synchronized(playbackLock) {
                            streamToken?.also { token ->
                                activePlayback?.takeIf { it.token == token }?.finalChunkQueued = true
                            }
                        } ?: return VoiceOutputResult.Spoken
                        completePlaybackIfDrained(token)
                        schedulePlaybackTimeoutFor(token)
                    }
                    return VoiceOutputResult.Spoken
                }

                // A reply that a stop already ended never takes over the current playback (#2325). The token is
                // issued here, so a stop() before this append does not mark the stream.
                val (playbackToken, superseded) = synchronized(playbackLock) {
                    val token = streamToken ?: nextPlaybackToken().also { streamToken = it }
                    val playback = activePlayback
                    if (playback?.token == token || isStopped(token)) {
                        token to null
                    } else {
                        activePlayback = ActivePlayback(token = token)
                        token to playback
                    }
                }
                superseded?.finished?.complete(Unit)
                val result = enqueuePlaybackChunk(
                    playbackToken = playbackToken,
                    text = normalized,
                    locale = request.locale,
                    utteranceId = null,
                    queueMode = if (hasQueuedChunk) TextToSpeech.QUEUE_ADD else TextToSpeech.QUEUE_FLUSH,
                    isFinal = isFinal,
                )
                if (result is VoiceOutputResult.Spoken) {
                    hasQueuedChunk = true
                    if (isFinal) {
                        isClosed = true
                        schedulePlaybackTimeoutFor(playbackToken)
                    }
                }
                return result
            }
        }
    }

    override fun stop() {
        var stopped: ActivePlayback? = null
        synchronized(engineLock) {
            // Decided now, against the reply playing at this call, so a speak() that follows cannot be ended by it (#2313).
            synchronized(playbackLock) {
                cancelPlaybackTimeout()
                // Replies issued so far are stopped; a speak() or stream opened after this stop is not (#2325).
                stoppedThroughToken = nextPlaybackToken
                val hadPlayback = activePlayback != null || activeUtterances.isNotEmpty()
                stopped = activePlayback
                activePlayback = null
                activeUtterances.clear()
                if (hadPlayback) {
                    VoiceOutputTrace.logSpeakingStopped("android_tts")
                    pendingEvents += PendingEvent(VoiceOutputEvent.SpeakingStopped, stopped?.finished)
                }
            }
            // Under engineLock, so a speak() cannot record and enqueue its reply between this decision and the stop.
            textToSpeech?.stop()
            audioFocus.release()
        }
        deliverPendingEvents()
    }

    private suspend fun enqueuePlaybackChunk(
        playbackToken: Long,
        text: String,
        locale: Locale,
        utteranceId: String?,
        queueMode: Int,
        isFinal: Boolean,
        allowRecovery: Boolean = true,
    ): VoiceOutputResult {
        fun unavailable(message: String): VoiceOutputResult {
            if (isFinal) {
                synchronized(playbackLock) {
                    activePlayback
                        ?.takeIf { it.token == playbackToken }
                        ?.finalChunkQueued = true
                }
                completePlaybackIfDrained(playbackToken)
            }
            JandalEvents.record("tts", "speak_failed", "category" to TtsFailure.UNAVAILABLE)
            return VoiceOutputResult.Unavailable(message)
        }

        var engine = ensureReady()
            ?: return unavailable("Text-to-speech is unavailable on this device.")
        var localeResolution = resolveAvailableLocale(engine, locale)
        logLocaleResolution(locale, localeResolution, "initial")
        if (localeResolution.locale == null && !localeResolution.definitelyUnsupported && allowRecovery) {
            val recovered = reinitializeAfterFailure(engine, "locale_unverified")
            if (recovered != null) {
                engine = recovered
                localeResolution = resolveAvailableLocale(engine, locale)
                logLocaleResolution(locale, localeResolution, "after_recovery")
            }
        }

        val resolvedLocale = localeResolution.locale
        if (resolvedLocale == null) {
            val message = if (localeResolution.definitelyUnsupported) {
                "Text-to-speech voice for ${locale.toLanguageTag()} is not supported by the installed engine."
            } else {
                "Text-to-speech could not verify ${locale.toLanguageTag()}; check the TTS engine connection and installed voice data."
            }
            return unavailable(message)
        }

        engine.language = resolvedLocale
        // Only the speech respells (#2274). The written text above is what events, traces and the chat keep.
        // The asset read is I/O: done off the caller's thread, once. Order and stop checks below are unchanged.
        if (!PronunciationLexicon.isLoaded()) {
            withContext(Dispatchers.IO) { PronunciationLexicon.ensureLoaded(context) }
        }
        val spokenText = PronunciationLexicon.apply(text, PronunciationLexicon.Engine.ANDROID)
        val resolvedUtteranceId = utteranceId ?: "kernel-voice-${System.nanoTime()}"
        // Checked, focused, recorded and spoken under engineLock: a stop decided before this point ends the reply (#2325).
        val result = synchronized(engineLock) {
            if (isStopped(playbackToken)) return VoiceOutputResult.Spoken
            if (!chunkMayPlay(playbackToken, isFinal)) return@synchronized FOCUS_REFUSED
            synchronized(playbackLock) {
                val playback = activePlayback?.takeIf { it.token == playbackToken }
                    ?: ActivePlayback(token = playbackToken).also { activePlayback = it }
                playback.utteranceIds += resolvedUtteranceId
                if (playback.firstChunkText == null) {
                    playback.firstChunkText = text
                }
                if (isFinal) {
                    playback.finalChunkQueued = true
                }
                activeUtterances[resolvedUtteranceId] = ActiveUtterance(
                    playbackToken = playbackToken,
                    text = text,
                )
            }
            engine.speak(
                spokenText,
                queueMode,
                Bundle(),
                resolvedUtteranceId,
            )
        }
        if (result == FOCUS_REFUSED) {
            // Nothing was spoken, so the reply ends now if this was its last chunk; the text stays in chat (#2372).
            completePlaybackIfDrained(playbackToken)
            return VoiceOutputResult.Spoken
        }
        if (result != TextToSpeech.ERROR) return VoiceOutputResult.Spoken

        synchronized(playbackLock) {
            activeUtterances.remove(resolvedUtteranceId)
            activePlayback
                ?.takeIf { it.token == playbackToken }
                ?.utteranceIds
                ?.remove(resolvedUtteranceId)
        }
        Log.w(TAG, "AndroidTextToSpeechController: speak failed with ERROR; attempting bounded engine recovery.")
        audioFocus.release()
        if (allowRecovery) {
            val recovered = reinitializeAfterFailure(engine, "speak_error")
            if (recovered != null) {
                val retry = enqueuePlaybackChunk(
                    playbackToken = playbackToken,
                    text = text,
                    locale = locale,
                    utteranceId = utteranceId,
                    queueMode = queueMode,
                    isFinal = isFinal,
                    allowRecovery = false,
                )
                if (retry is VoiceOutputResult.Unavailable) completePlaybackIfDrained(playbackToken)
                return retry
            }
        }
        completePlaybackIfDrained(playbackToken)
        JandalEvents.record("tts", "speak_failed", "category" to TtsFailure.ENGINE_START)
        return VoiceOutputResult.Unavailable("Text-to-speech could not start speech. Check the TTS engine and try again.")
    }

    private fun resolveAvailableLocale(
        engine: TextToSpeech,
        requested: Locale,
    ): LocaleResolution {
        val languageFallback = requested.language
            .takeIf { it.isNotBlank() }
            ?.let(Locale::forLanguageTag)
        val candidates = sequenceOf(
            requested,
            languageFallback,
            if (requested.language == Locale.ENGLISH.language) Locale.US else null,
            Locale.getDefault(),
        ).filterNotNull().distinct()
        val statuses = mutableListOf<Int>()
        candidates.forEach { candidate ->
            val status = runCatching { engine.isLanguageAvailable(candidate) }
                .onFailure { error ->
                    Log.w(
                        TAG,
                        "AndroidTextToSpeechController: locale check failed for ${candidate.toLanguageTag()} " +
                            "with ${error.javaClass.simpleName}.",
                    )
                }
                .getOrElse { Int.MIN_VALUE }
            statuses += status
            if (status >= TextToSpeech.LANG_AVAILABLE) {
                return LocaleResolution(locale = candidate, statuses = statuses)
            }
        }
        return LocaleResolution(locale = null, statuses = statuses, engineBound = isEngineBound(engine))
    }

    // getVoices() returns null when the TextToSpeech service is not bound. A query failure counts as unbound.
    private fun isEngineBound(engine: TextToSpeech): Boolean =
        runCatching { engine.voices }.getOrNull() != null

    private fun logLocaleResolution(
        requested: Locale,
        resolution: LocaleResolution,
        phase: String,
    ) {
        if (resolution.locale != null) return
        val enginePackage = activeEnginePackage ?: defaultEnginePackage ?: "default"
        Log.w(
            TAG,
            "AndroidTextToSpeechController: locale unresolved phase=$phase engine=$enginePackage " +
                "requested=${requested.toLanguageTag()} statuses=${resolution.statuses.joinToString(",")} engineBound=${resolution.engineBound}.",
        )
    }

    private suspend fun ensureReady(
        reinitialize: Boolean = false,
        failedEngine: TextToSpeech? = null,
    ): TextToSpeech? = withContext(Dispatchers.Main.immediate) {
        initializationDeferred?.let { return@withContext it.await()?.instance }
        if (!reinitialize) {
            textToSpeech?.let { return@withContext it }
        } else if (failedEngine != null && textToSpeech !== failedEngine) {
            // Another caller already replaced the failed engine; use the current ready instance.
            return@withContext textToSpeech
        }

        val currentEngine = textToSpeech
        val preferredPackage = activeEnginePackage
        if (reinitialize && synchronized(playbackLock) { activeUtterances.isNotEmpty() }) {
            Log.w(TAG, "AndroidTextToSpeechController: deferring recovery while another utterance is active.")
            return@withContext currentEngine
        }
        if (reinitialize) {
            textToSpeech = null
            activeEnginePackage = null
            currentEngine?.shutdown()
            Log.w(
                TAG,
                "AndroidTextToSpeechController: reinitializing TTS engine after a bounded runtime failure.",
            )
        }

        val deferred = CompletableDeferred<ReadyEngine?>()
        initializationDeferred = deferred
        try {
            val ready = if (reinitialize && preferredPackage != null) {
                initializeEngine(preferredPackage)
            } else {
                initializeDefaultWithFallback()
            }
            if (ready != null) {
                textToSpeech = ready.instance
                activeEnginePackage = ready.enginePackage
            }
            deferred.complete(ready)
            ready?.instance
        } catch (cancelled: CancellationException) {
            // This deferred is shared with concurrent callers; complete it without propagating
            // the initiating caller's cancellation to those waiters.
            deferred.complete(null)
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "AndroidTextToSpeechController: engine initialization failed (${error.javaClass.simpleName}).")
            deferred.complete(null)
            null
        } finally {
            if (initializationDeferred === deferred) initializationDeferred = null
        }
    }

    private suspend fun initializeDefaultWithFallback(): ReadyEngine? {
        // Normal path (#1463): use Android's configured default engine, exactly as before.
        initializeEngine(enginePackage = null)?.let { return it }

        // Recovery path (#1463): the configured default engine is stale or missing. Pick an
        // actually installed engine (never the one that just failed) and retry once with the
        // explicit-engine constructor. The device's global TTS default is never modified.
        val fallbackPackage = selectFallbackEngine()
        if (fallbackPackage == null) {
            Log.w(
                TAG,
                "AndroidTextToSpeechController: default TTS engine unavailable and no installed " +
                    "engine found for recovery; reporting Unavailable.",
            )
            return null
        }
        Log.i(
            TAG,
            "AndroidTextToSpeechController: default TTS engine unavailable; retrying with " +
                "installed engine package $fallbackPackage.",
        )
        return initializeEngine(enginePackage = fallbackPackage)
    }

    /**
     * Uses the platform's installed-engine order and skips the default package that failed
     * initialization. The global TTS default is never read or changed.
     */
    private fun selectFallbackEngine(): String? =
        (installedEngines ?: emptyList())
            .asSequence()
            .map { it.name }
            .filter { enginePackage -> enginePackage != null && enginePackage != defaultEnginePackage }
            .firstOrNull()

    private suspend fun initializeEngine(enginePackage: String?): ReadyEngine? {
        val deferred = CompletableDeferred<Int>()
        val engine = ttsFactory.create(
            listener = { status ->
                if (!deferred.isCompleted) deferred.complete(status)
            },
            enginePackage = enginePackage,
        )
        engine.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        engine.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    synchronized(playbackLock) {
                        val resolvedUtteranceId = utteranceId ?: return@synchronized
                        val meta = activeUtterances[resolvedUtteranceId] ?: return@synchronized
                        val playback = activePlayback?.takeIf { it.token == meta.playbackToken } ?: return@synchronized
                        val firstStart = !playback.startLogged
                        playback.startLogged = true
                        schedulePlaybackTimeoutFor(meta.playbackToken)
                        // Decided under playbackLock; delivered after it is released, in decision order (#2313).
                        // The trace wants the chunk that is starting now, not the first one.
                        VoiceOutputTrace.speakingStarted("android_tts", meta.text)
                        if (firstStart) VoiceOutputTrace.logSpeakingStarted("android_tts", meta.text.length)
                        pendingEvents += PendingEvent(VoiceOutputEvent.SpeakingStarted(playback.firstChunkText ?: meta.text))
                    }
                    deliverPendingEvents()
                }

                override fun onDone(utteranceId: String?) {
                    onUtteranceFinished(utteranceId)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    onUtteranceFinished(utteranceId)
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    JandalEvents.record("tts", "utterance_error", "code" to errorCode)
                    onUtteranceFinished(utteranceId)
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    onUtteranceFinished(utteranceId)
                }
            }
        )
        val status = try {
            deferred.await()
        } catch (cancelled: CancellationException) {
            engine.shutdown()
            throw cancelled
        }
        if (status == TextToSpeech.SUCCESS) {
            JandalEvents.record(
                "tts", "engine_init", "ready" to true,
                "engine" to (if (enginePackage == "com.google.android.tts") TtsEngineKind.GOOGLE else TtsEngineKind.OTHER),
            )
            return ReadyEngine(instance = engine, enginePackage = enginePackage)
        }

        Log.w(
            TAG,
            "AndroidTextToSpeechController: TTS initialization callback failed with status=$status.",
        )
        if (enginePackage == null) {
            // Preserve #1463: capture the failing default and installed engines for fallback.
            defaultEnginePackage = engine.defaultEngine
            installedEngines = engine.engines
        }
        engine.shutdown()
        JandalEvents.record("tts", "engine_init", "ready" to false)
        return null
    }

    private suspend fun reinitializeAfterFailure(
        failedEngine: TextToSpeech,
        reason: String,
    ): TextToSpeech? {
        Log.w(TAG, "AndroidTextToSpeechController: bounded recovery requested reason=$reason.")
        return ensureReady(reinitialize = true, failedEngine = failedEngine)
    }

    private fun onUtteranceFinished(utteranceId: String?) {
        val playbackToken = synchronized(playbackLock) {
            val resolvedUtteranceId = utteranceId ?: return@synchronized null
            val meta = activeUtterances.remove(resolvedUtteranceId) ?: return@synchronized null
            activePlayback
                ?.takeIf { it.token == meta.playbackToken }
                ?.utteranceIds
                ?.remove(resolvedUtteranceId)
            meta.playbackToken
        } ?: return
        completePlaybackIfDrained(playbackToken)
        // Progress: re-arm the safety net for the next pending utterance. A no-op once the playback has ended.
        schedulePlaybackTimeoutFor(playbackToken)
    }

    /**
     * Whether a chunk of this reply may play. Focus is requested once per reply, and a refusal holds for the rest of it:
     * a refused chunk records that, and a final one also marks the reply's final chunk queued, so the reply can end
     * (#2372). Caller holds [engineLock], so the decision and the speak that follows cannot be separated by a stop.
     */
    private fun chunkMayPlay(playbackToken: Long, isFinal: Boolean): Boolean = synchronized(playbackLock) {
        val existing = activePlayback?.takeIf { it.token == playbackToken }
        if (existing?.focusRefused != true && audioFocus.request()) return@synchronized true
        val playback = existing ?: ActivePlayback(token = playbackToken).also { activePlayback = it }
        playback.focusRefused = true
        if (isFinal) playback.finalChunkQueued = true
        false
    }

    private fun completePlaybackIfDrained(playbackToken: Long) {
        synchronized(playbackLock) {
            val playback = activePlayback?.takeIf { it.token == playbackToken } ?: return@synchronized null
            if (!playback.finalChunkQueued || playback.utteranceIds.isNotEmpty()) return@synchronized null
            activePlayback = null
            cancelPlaybackTimeout()
            if (playback.focusRefused) pendingEvents += PendingEvent(VoiceOutputEvent.SpeakingRefused)
            VoiceOutputTrace.logSpeakingStopped("android_tts")
            pendingEvents += PendingEvent(VoiceOutputEvent.SpeakingStopped, playback.finished)
            playback
        } ?: return
        audioFocus.release()
        deliverPendingEvents()
        JandalEvents.record("tts", "speak_end")
    }

    private fun nextPlaybackToken(): Long = synchronized(playbackLock) {
        nextPlaybackToken += 1L
        nextPlaybackToken
    }

    /** True when a stop has already ended the reply that owns [playbackToken]. Caller holds [engineLock] or [playbackLock]. */
    private fun isStopped(playbackToken: Long): Boolean = playbackToken <= stoppedThroughToken

    /**
     * Emits decided events in decision order. At most one thread drains at a time: a caller that finds a drain in
     * progress returns, and the draining thread emits its event. No lock is held while [_events] delivers, so a
     * collector may call back into this controller. [stop] can therefore return before its SpeakingStopped is emitted;
     * [ActivePlayback.finished] still completes only after emission.
     */
    private fun deliverPendingEvents() {
        synchronized(playbackLock) {
            if (draining) return
            draining = true
        }
        try {
            while (true) {
                val next = synchronized(playbackLock) {
                    pendingEvents.removeFirstOrNull() ?: run {
                        draining = false
                        null
                    }
                } ?: return
                _events.tryEmit(next.event)
                next.finished?.complete(Unit)
            }
        } catch (t: Throwable) {
            synchronized(playbackLock) { draining = false }
            throw t
        }
    }

    /**
     * Arms the safety net for the playback that owns [playbackToken]. It arms only once the final chunk is queued
     * and utterances are still pending, and only while [playbackToken] still owns [activePlayback]: a stale session
     * (superseded by a newer speak/stream) must not arm or cancel the newer playback's timer.
     *
     * The window is [playbackWatchdogDelayMs] for the next pending utterance. Each utterance callback re-arms it for
     * the utterance now next in line, so a long reply that keeps reporting progress is never stopped.
     */
    private fun schedulePlaybackTimeoutFor(playbackToken: Long) {
        synchronized(playbackLock) {
            val playback = activePlayback?.takeIf { it.token == playbackToken } ?: return
            if (!playback.finalChunkQueued || playback.utteranceIds.isEmpty()) return
            val nextTextLength = activeUtterances.values
                .firstOrNull { it.playbackToken == playbackToken }
                ?.text?.length ?: 0
            schedulePlaybackTimeout(playbackToken, playbackWatchdogDelayMs(nextTextLength))
        }
    }

    /**
     * Cancels the armed safety net and arms one for [playbackToken] that forces [VoiceOutputEvent.SpeakingStopped]
     * after [delayMs]. Caller holds [playbackLock]. When it wakes it acts only if no cancel or arm has happened since
     * (generation) and the same playback still owns [activePlayback] (token).
     */
    private fun schedulePlaybackTimeout(playbackToken: Long, delayMs: Long) {
        cancelPlaybackTimeout()
        val generation = playbackTimeoutGeneration
        playbackTimeoutJob = scope.launch {
            delay(delayMs)
            val timedOut = synchronized(playbackLock) {
                if (generation != playbackTimeoutGeneration) return@synchronized false
                val pb = activePlayback?.takeIf { it.token == playbackToken } ?: return@synchronized false
                if (pb.finalChunkQueued && pb.utteranceIds.isNotEmpty()) {
                    Log.w(
                        TAG,
                        "AndroidTextToSpeechController: playback timeout — $delayMs ms without utterance " +
                            "callbacks, ${pb.utteranceIds.size} pending utterance(s) — forcing SpeakingStopped",
                    )
                    activePlayback = null
                    activeUtterances.clear()
                    // Decided under playbackLock; emitted below, outside it (#2313).
                    VoiceOutputTrace.logSpeakingStopped("android_tts")
                    pendingEvents += PendingEvent(VoiceOutputEvent.SpeakingStopped, pb.finished)
                    true
                } else {
                    false
                }
            }
            if (timedOut) {
                audioFocus.release()
                deliverPendingEvents()
            }
        }
    }

    /**
     * Cancels the armed safety net, if any, and invalidates a timer job that is already waking.
     * Caller holds [playbackLock].
     */
    private fun cancelPlaybackTimeout() {
        playbackTimeoutJob?.cancel()
        playbackTimeoutJob = null
        playbackTimeoutGeneration += 1L
    }
}
