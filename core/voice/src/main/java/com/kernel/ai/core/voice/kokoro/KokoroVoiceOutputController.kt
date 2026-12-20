package com.kernel.ai.core.voice.kokoro

import android.content.Context
import com.kernel.ai.core.datetime.DateTimeDisplaySettings
import com.kernel.ai.core.executorch.causedByExecuTorchLoadBusy
import com.kernel.ai.core.inference.InferenceEngine
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.util.Log
import com.kernel.ai.core.inference.NATIVE_LOAD_BUDGET_MS
import com.kernel.ai.core.inference.thermal.IdleThermalStatusSource
import com.kernel.ai.core.inference.thermal.ThermalGovernor
import com.kernel.ai.core.inference.thermal.ThermalTier
import com.kernel.ai.core.inference.thermal.ttsThreadsFor
import com.kernel.ai.core.inference.thermal.thermalLogFields
import com.kernel.ai.core.voice.AudioTrackVoicePcmSink
import com.kernel.ai.core.voice.PronunciationLexicon
import com.kernel.ai.core.voice.SpeakingStopGate
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceOutputStreamingSession
import com.kernel.ai.core.voice.VoiceOutputTrace
import com.kernel.ai.core.voice.VoicePcmSink
import com.kernel.ai.core.voice.VoiceReplyHooks
import com.kernel.ai.core.voice.VoiceReplyStream
import com.kernel.ai.core.voice.VoiceSpeakRequest
import com.kernel.ai.core.voice.nativeSynthesisBudgetMs
import com.kernel.ai.core.voice.withNativeSynthesisWatchdog
import com.kernel.ai.core.voice.withNativeSynthesisWatchdogBlocking
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Kokoro-82M (ExecuTorch) text -> phonemes -> waveform -> AudioTrack controller (#2117). Same reply and Stop
 * sequence as [com.kernel.ai.core.voice.InflectMicroVoiceOutputController] (#2106).
 *
 * A native chunk cannot be interrupted, so a stop silences queued audio at once but a new reply waits for the chunk
 * already synthesizing (up to ~4 s on the S23U).
 */
@Singleton
class KokoroVoiceOutputController internal constructor(
    @ApplicationContext private val context: Context,
    private val voiceOutputPreferences: VoiceOutputPreferences,
    private val loadMarker: KokoroLoadMarker,
    private val memoryGate: KokoroWarmUpMemoryGate,
    private val inferenceEngine: InferenceEngine,
    /** Plays each reply's waveforms: AudioTrack in production, a fake in tests (#2165). */
    private val sink: VoicePcmSink,
    /** Thermal tier read at each engine load, for the speech thread count (#2578). Tests keep the default NORMAL. */
    private val thermalTier: () -> ThermalTier = { ThermalTier.NORMAL },
) : VoiceOutputController {
    @Inject constructor(
        @ApplicationContext context: Context,
        voiceOutputPreferences: VoiceOutputPreferences,
        loadMarker: KokoroLoadMarker,
        memoryGate: KokoroWarmUpMemoryGate,
        inferenceEngine: InferenceEngine,
        thermalGovernor: ThermalGovernor = ThermalGovernor(IdleThermalStatusSource),
    ) : this(
        context,
        voiceOutputPreferences,
        loadMarker,
        memoryGate,
        inferenceEngine,
        AudioTrackVoicePcmSink(),
        { thermalGovernor.tier.value },
    )
    private val eventsFlow = MutableSharedFlow<VoiceOutputEvent>(extraBufferCapacity = Channel.UNLIMITED)
    override val events: Flow<VoiceOutputEvent> = eventsFlow.asSharedFlow()

    private val audioManager by lazy { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private val playbackGeneration = AtomicLong(0L)
    private val replyIds = AtomicLong(0L)
    /** Guards engine load, unload and chunk synthesis: a voice switch never closes an engine mid-chunk. */
    private val synthesisLock = Mutex()
    /** Serialises reply opens so stop-capture-publish happens as one step; the newest open always wins. */
    private val openLock = Mutex()

    @Volatile private var stopped = false
    @Volatile private var engine: KokoroEngine? = null
    @Volatile private var engineVoice: KokoroVoice? = null
    /** Guards [engine], [engineVoice] and the wedge state: watchdog callbacks change them outside [synthesisLock] (#2327). */
    private val stateLock = Any()
    private val wedgedState = MutableStateFlow(false)
    /** True once a native call outlived its budget (#2257). Settings shows it on the Kokoro card; Kokoro stays off. */
    val wedged: StateFlow<Boolean> = wedgedState.asStateFlow()
    /** Per-call synthesis budget (#2257), by text length and speech speed (#2509). Production uses [nativeSynthesisBudgetMs]; tests shorten it. */
    internal var synthesisBudgetMs: (Int, Float) -> Long = { chars, speed -> nativeSynthesisBudgetMs(chars, speed) }
    /** Model load budget (#2327). Production uses [NATIVE_LOAD_BUDGET_MS]; tests shorten it. */
    internal var loadBudgetMs: Long = NATIVE_LOAD_BUDGET_MS
    /** Test seams (#2327): production builds the native phonemiser and engine; tests substitute ones whose calls block. */
    internal var phonemizerFactory: (KokoroVoice) -> KokoroPhonemizer = { voice ->
        NativeKokoroPhonemizer(
            locale = voice.locale,
            lexiconFile = KokoroModelFiles.lexiconFile(context, voice),
            taggerFile = KokoroModelFiles.tagsFile(context),
        )
    }
    internal var engineFactory: (KokoroPhonemizer) -> KokoroEngine = { phonemizer ->
        val tier = thermalTier()
        val threads = kokoroTtsThreadsFor(tier)
        Log.i(TAG, "Kokoro load: tts_threads=$threads thermal=$tier")
        KokoroEngine(
            durationFile = KokoroModelFiles.durationFile(context),
            synthesizerFile = KokoroModelFiles.synthesizerFile(context),
            phonemizer = phonemizer,
            threads = threads,
        )
    }
    @Volatile private var audioFocusRequest: AudioFocusRequest? = null
    @Volatile private var latestTiming: KokoroReplyTiming? = null
    @Volatile private var latestGeneration = -1L
    private val speakingStopGate = SpeakingStopGate { eventsFlow.tryEmit(it) }
    private val activeReply = AtomicReference<KokoroReplySession?>(null)
    private val playbackScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val hooks = ControllerHooks()

    override suspend fun warmUp(): VoiceOutputResult = withContext(Dispatchers.IO) {
        val voice = voiceOutputPreferences.selectedKokoroVoice.first()
        synthesisLock.withLock { prepare(voice) }
    }

    /**
     * Fallback-chain warm-up (#2522): the same load as [warmUp], but a full load needs the tiered warm-up floor free.
     * A refusal is Unavailable with no notice, so the chain moves on to Inflect Micro, then Android TTS.
     */
    suspend fun warmUpIfHeadroom(): VoiceOutputResult = withContext(Dispatchers.IO) {
        val voice = voiceOutputPreferences.selectedKokoroVoice.first()
        synthesisLock.withLock {
            if (needsFullLoad(voice) && !memoryGate.hasHeadroom()) {
                Log.i(TAG, "Kokoro warm-up refused: low memory; falling back without notice (#2522)")
                return@withLock VoiceOutputResult.Unavailable(KOKORO_LOW_MEMORY_MESSAGE)
            }
            prepare(voice)
        }
    }

    /**
     * Warm-up for a reply (#2522): the same load as [warmUp], but gated by [prepareForReply], so a refused full load
     * falls back to another voice and emits the one-time notice. Used by the reply paths. Turn-start uses [warmUp]
     * behind `loadIfHeadroom` in KokoroBackgroundWarmUp.
     */
    suspend fun warmUpForReply(): VoiceOutputResult = withContext(Dispatchers.IO) {
        val voice = voiceOutputPreferences.selectedKokoroVoice.first()
        synthesisLock.withLock { prepareForReply(voice, timing = null, noticeAllowed = true) }
    }

    /** True when the engine for [voice] is already loaded, so a warm-up has nothing to do (#2522). */
    fun isLoadedFor(voice: KokoroVoice): Boolean = engine != null && engineVoice == voice

    /** True when the chat model is ready, so a memory refusal can name it as the cause (#2586). */
    fun isAiModelLoaded(): Boolean = inferenceEngine.isReady.value

    /** Settings "Test voice speed" (#2117): times a fixed passage without playing it. Waits behind a reply being made. */
    suspend fun measureSpeed(onRun: (run: Int, runs: Int) -> Unit = { _, _ -> }): KokoroSpeedResult = withContext(Dispatchers.IO) {
        if (!inferenceEngine.isReady.value) {
            return@withContext KokoroSpeedResult.Unavailable("Couldn't prepare the check on this phone.")
        }
        val voice = voiceOutputPreferences.selectedKokoroVoice.first()
        val cancellation = currentCoroutineContext()
        synthesisLock.withLock {
            val result = measureSpeedLocked(voice, cancellation, onRun)
            val threads = engine?.threads ?: -1
            Log.i(TAG, kokoroSpeedCheckLogLine(result, KOKORO_SELECT_MAX_MEDIAN_RTF, thermalLogFields(context) + " tts_threads=$threads"))
            result
        }
    }

    /** The memory gate, the load and the timed passes of [measureSpeed]. Caller holds [synthesisLock]. */
    private suspend fun measureSpeedLocked(
        voice: KokoroVoice,
        cancellation: CoroutineContext,
        onRun: (run: Int, runs: Int) -> Unit,
    ): KokoroSpeedResult {
        // Read before any load: the speed-fail details carry these figures whether or not a load is needed.
        val snapshot = memoryGate.snapshot()
        val details = snapshot.describe(KOKORO_LOAD_MIN_AVAILABLE_BYTES)
        Log.i(TAG, "Kokoro check memory: $details")
        // A load needs memory headroom; a check that needs no load is not blocked by it.
        if (needsFullLoad(voice) && !kokoroHasHeadroom(snapshot, KOKORO_LOAD_MIN_AVAILABLE_BYTES)) {
            return KokoroSpeedResult.Unavailable(
                message = KOKORO_LOW_MEMORY_MESSAGE,
                details = details,
                memoryShort = true,
            )
        }
        // M3 (#2578): the check measures the base thread count. At SEVERE+ it refuses: the phone is too hot to measure, and a
        // reload would load reduced. A reduced engine from the heat is released, so the load below is at the base count.
        if (!kokoroSpeedCheckCanMeasure(thermalTier())) {
            return KokoroSpeedResult.Unavailable(
                message = "Check again when the phone has cooled down.",
                details = details,
            )
        }
        if (kokoroEngineNeedsBaseReload(engine?.threads)) releaseEngine("speed-check-base-threads")
        val preparation = prepare(voice)
        val loaded = engine.takeIf { preparation == VoiceOutputResult.Spoken && engineVoice == voice }
            ?: return KokoroSpeedResult.Unavailable(
                (preparation as? VoiceOutputResult.Unavailable)?.message ?: "Kokoro engine is not initialized.",
            )
        val result = measureKokoroSpeed(
            sentences = KOKORO_SPEED_TEST_SENTENCES,
            splitText = { sentence ->
                withNativeSynthesisWatchdogBlocking("Kokoro", synthesisBudgetMs(sentence.length, KokoroEngine.SPEED), onStuck = { markWedged(loaded) }, onLateResult = { loaded.close() }) {
                    loaded.splitText(KokoroTextFrontend.phonemizerInput(sentence, voice.locale, DateTimeDisplaySettings.current().twentyFourHour), KokoroEngine.SPEED)
                }
            },
            synthesizeChunk = { chunk ->
                withNativeSynthesisWatchdogBlocking("Kokoro", synthesisBudgetMs(chunk.length, KokoroEngine.SPEED), onStuck = { markWedged(loaded) }, onLateResult = { loaded.close() }) {
                    loaded.synthesizeChunk(chunk, KokoroEngine.SPEED)
                }
            },
            sampleRate = KokoroTts.SAMPLE_RATE_HZ,
            peakMemoryMb = ::readPeakMemoryMb,
            ensureActive = { cancellation.ensureActive() },
            onRun = onRun,
        )
        return if (result is KokoroSpeedResult.Measured) result.copy(memoryDetails = details) else result
    }

    override suspend fun openStreamingSession(request: VoiceSpeakRequest): VoiceOutputStreamingSession =
        openReply(request, speakRemainder = null)

    /**
     * Streams a reply. If a chunk fails after audio has queued, the unspoken rest goes to [speakRemainder] (Inflect
     * Micro) once Kokoro's audio ends. With nothing queued, the append returns Unavailable and the caller speaks it all.
     */
    suspend fun openStreamingSessionWithRemainder(
        request: VoiceSpeakRequest,
        speakRemainder: suspend (String) -> VoiceOutputResult,
    ): VoiceOutputStreamingSession = openReply(request, speakRemainder)

    override suspend fun speak(request: VoiceSpeakRequest): VoiceOutputResult =
        speakWithRemainder(request, speakRemainder = null)

    /** Speaks [request] with Kokoro; the hand-off rule is described on [openStreamingSessionWithRemainder]. */
    suspend fun speakWithRemainder(
        request: VoiceSpeakRequest,
        speakRemainder: (suspend (String) -> VoiceOutputResult)?,
    ): VoiceOutputResult = withContext(Dispatchers.IO) {
        if (request.text.isBlank()) return@withContext VoiceOutputResult.Spoken
        val reply = openReply(request, speakRemainder)
        try {
            val appended = reply.append(request.text, isFinal = true)
            reply.awaitPlayback()
            if (appended is VoiceOutputResult.Unavailable) appended else reply.playbackResult()
        } catch (error: CancellationException) {
            // Caller cancellation finishes queued audio; only stop() silences a reply.
            reply.cancel()
            throw error
        }
    }

    /** Stops any reply still playing, then prepares a new one. Only the newest reply may emit audio. */
    private suspend fun openReply(
        request: VoiceSpeakRequest,
        speakRemainder: (suspend (String) -> VoiceOutputResult)?,
    ): KokoroReplySession = withContext(Dispatchers.IO) {
        val timing = KokoroReplyTiming(replyIds.incrementAndGet())
        timing.mark("open", "chars=${request.text.length}")
        openLock.withLock {
            stop()
            stopped = false
            val generation = playbackGeneration.get()
            val gain = voiceOutputPreferences.voiceGain.first()
            val pitch = voiceOutputPreferences.voicePitch.first()
            val speed = voiceOutputPreferences.kokoroSpeechSpeed.first()
            val voice = request.kokoroVoice ?: voiceOutputPreferences.selectedKokoroVoice.first()
            timing.mark("settingsRead", "voice=${voice.name}")
            val cached = engine != null && engineVoice == voice
            // Only a reply that can hand off (speakRemainder set) is a user reply; sample playback is not (#2522).
            val preparation = synthesisLock.withLock { prepareForReply(voice, timing, noticeAllowed = speakRemainder != null) }
            timing.mark("prepared", "cached=$cached ok=${preparation == VoiceOutputResult.Spoken}")
            val loaded = engine.takeIf { preparation == VoiceOutputResult.Spoken && engineVoice == voice }
            val unavailable = preparation as? VoiceOutputResult.Unavailable
                ?: if (loaded == null) VoiceOutputResult.Unavailable("Kokoro engine is not initialized.") else null
            // Every Kokoro-unavailable reply falls back to Inflect; log the reason so a silent fallback is diagnosable.
            unavailable?.let { Log.w(TAG, "Kokoro reply falls back: ${it.message}") }
            val handoff = KokoroHandoff()
            val stream: VoiceReplyStream<KokoroUnit> = VoiceReplyStream(
                engine = "Kokoro",
                spokenText = request.text,
                generation = generation,
                isCurrent = { isCurrent(generation) },
                unavailable = unavailable,
                // Each sentence is phonemized on its own, so a failing one leaves exactly its unspoken text (#2117).
                chunker = { text, _ ->
                    kokoroSentenceUnits(text, handoff) { sentence ->
                        val started = System.currentTimeMillis()
                        loaded?.let { chunkEngine ->
                            withNativeSynthesisWatchdogBlocking("Kokoro", synthesisBudgetMs(sentence.length, speed), onStuck = { markWedged(chunkEngine) }, onLateResult = { chunkEngine.close() }) {
                                chunkEngine.splitText(KokoroTextFrontend.phonemizerInput(sentence, voice.locale, DateTimeDisplaySettings.current().twentyFourHour), speed)
                            }
                        }.orEmpty().also {
                            val splitMs = System.currentTimeMillis() - started
                            timing.mark("split", "chars=${sentence.length} chunks=${it.size} splitMs=$splitMs")
                        }
                    }
                },
                synthesize = { unit ->
                    handoff.synthesizeOrHandOff(unit) { chunk ->
                        loaded?.let { synthesizeChunk(it, voice, chunk, generation, timing, speed) }
                    }
                },
                sink = timing.timed(sink),
                sampleRate = KokoroTts.SAMPLE_RATE_HZ,
                hooks = hooks,
                gain = gain,
                pitch = pitch,
                scope = playbackScope,
            )
            val reply = KokoroReplySession(
                stream = stream,
                handoff = handoff,
                timing = timing,
                voice = voice.name,
                isCurrent = { isCurrent(generation) },
                speakRemainder = speakRemainder,
                scope = playbackScope,
            )
            latestTiming = timing
            latestGeneration = generation
            activeReply.getAndSet(reply)?.abort()
            reply
        }
    }

    override fun stop() {
        stopped = true
        playbackGeneration.incrementAndGet()
        // Silence first: the audible cut must not wait on the reply's teardown or on the synthesis producer (#2894).
        sink.silenceActive()
        activeReply.getAndSet(null)?.abort()
        releaseAudioFocus()
    }

    /**
     * Heat path (#2579): the chunk now playing finishes and plays out, and queued and later chunks are dropped. Returns
     * false when no Kokoro reply is playing, so the caller falls back to [stop] (nothing is playing either way).
     */
    fun finishCurrentChunk(): Boolean = activeReply.get()?.finishCurrentChunk() ?: false

    /** Heat path (#2579): finishes the chunk playing, or stops at once when no Kokoro audio has started (M2). */
    override fun stopAfterCurrentChunk(): Boolean {
        if (finishCurrentChunk()) return true
        stop()
        return false
    }

    /**
     * Frees the engine (about 0.95 GB resident) under memory pressure, after a switch to another voice engine, or before
     * the pack is deleted. Runs after any chunk already synthesizing. A reply still playing finds its engine gone and
     * hands its unspoken rest to Inflect Micro.
     */
    fun unloadEngine(reason: String) {
        playbackScope.launch(Dispatchers.IO) {
            synthesisLock.withLock {
                releaseEngine(reason)
            }
        }
    }

    /**
     * Measurement only (#2522): when true, the reply-time memory refusal is skipped so a reply can force a Kokoro load.
     * Only a debug-build receiver sets it; release builds leave it false.
     */
    @Volatile var debugBypassReplyMemoryGate: Boolean = false

    /**
     * A full load (not a cached engine, not a same-locale voice swap) is the only step that needs headroom. A wedged
     * engine needs no load: [prepare] refuses at once, so its reply reports the wedge rather than the memory.
     */
    private fun needsFullLoad(voice: KokoroVoice): Boolean =
        !wedgedState.value && (engine == null || engineVoice?.locale != voice.locale)

    /**
     * Reply-time load (#2170): a full load needs [KOKORO_LOAD_MIN_AVAILABLE_BYTES] free. A refusal is Unavailable, so the
     * reply falls back to Inflect Micro, then Android TTS. Caller holds [synthesisLock].
     */
    private fun prepareForReply(voice: KokoroVoice, timing: KokoroReplyTiming?, noticeAllowed: Boolean): VoiceOutputResult {
        if (!needsFullLoad(voice)) return prepare(voice, timing)
        val snapshot = memoryGate.snapshot()
        val psi = "psiSomeAvg10=${snapshot.psiSomeAvg10 ?: "unavailable"}"
        if (debugBypassReplyMemoryGate) {
            Log.w(
                TAG,
                "Kokoro reply load: debug bypass skips the memory threshold and the lowMemory veto (#2522): " +
                    "${snapshot.describe(KOKORO_LOAD_MIN_AVAILABLE_BYTES)} $psi",
            )
            return prepare(voice, timing)
        }
        if (kokoroHasHeadroom(snapshot, KOKORO_LOAD_MIN_AVAILABLE_BYTES)) return prepare(voice, timing)
        Log.w(TAG, "Kokoro reply load refused: ${snapshot.describe(KOKORO_LOAD_MIN_AVAILABLE_BYTES)} $psi")
        if (noticeAllowed) eventsFlow.tryEmit(VoiceOutputEvent.KokoroMemoryFallback)
        return VoiceOutputResult.Unavailable(KOKORO_LOW_MEMORY_MESSAGE)
    }

    private fun isCurrent(generation: Long): Boolean = !stopped && playbackGeneration.get() == generation

    /** Returns null when the reply was superseded before or during synthesis. */
    private suspend fun synthesizeChunk(
        loaded: KokoroEngine,
        voice: KokoroVoice,
        chunk: String,
        generation: Long,
        timing: KokoroReplyTiming,
        speed: Float,
    ): FloatArray? {
        val requested = System.currentTimeMillis()
        return synthesisLock.withLock {
            // stop() bumps the generation before anything else, so a stop racing this check is caught by the next one.
            if (!isCurrent(generation)) return@withLock null
            // The engine was unloaded or swapped to another voice after this reply opened: fail the chunk so the rest
            // of the reply goes to Inflect Micro, rather than speak it with a closed engine or a different voice.
            check(engine === loaded && engineVoice == voice) { "Kokoro engine changed mid-reply" }
            val started = System.currentTimeMillis()
            withNativeSynthesisWatchdog("Kokoro", synthesisBudgetMs(chunk.length, speed), onStuck = { markWedged(loaded) }, onLateResult = { loaded.close() }) {
                loaded.synthesizeChunk(chunk, speed)
            }.takeIf { isCurrent(generation) }?.also { audio ->
                val synthMs = System.currentTimeMillis() - started
                val audioMs = audio.size * 1000L / KokoroTts.SAMPLE_RATE_HZ
                val rtf = synthMs.toDouble() / audioMs.coerceAtLeast(1L)
                timing.recordRtf(rtf)
                timing.mark(
                    "synth",
                    "chars=${chunk.length} speed=$speed ticks=${loaded.lastRawTicks} clamped=${loaded.lastTicksClamped} lockWaitMs=${started - requested} synthMs=$synthMs audioMs=$audioMs " +
                        "rtf=${"%.2f".format(Locale.ROOT, rtf)}",
                )
            }
        }
    }

    /**
     * Loads the engine for [voice] unless it is already loaded. A voice of the same locale swaps only its voice
     * embedding, so the ExecuTorch programs and phonemiser stay loaded (Emma and Daniel reloads cost 2.6-6.6 s).
     * A fresh load is primed with one throwaway chunk. Caller holds [synthesisLock].
     */
    private fun prepare(voice: KokoroVoice, timing: KokoroReplyTiming? = null): VoiceOutputResult {
        if (wedgedState.value) return VoiceOutputResult.Unavailable(KOKORO_WEDGED_MESSAGE)
        KokoroModelFiles.firstMissing(context, voice)?.let { missing ->
            return VoiceOutputResult.Unavailable(
                "Download ${missing.displayName} in Settings → Voice before selecting Kokoro.",
            )
        }
        val current = engine
        if (current != null && engineVoice == voice) return VoiceOutputResult.Spoken
        if (current != null && engineVoice?.locale == voice.locale) {
            return try {
                withNativeSynthesisWatchdogBlocking("Kokoro", loadBudgetMs, onStuck = { markWedged(current) }, onLateResult = { current.close() }) {
                    current.loadVoice(KokoroModelFiles.voiceFile(context, voice))
                }
                synchronized(stateLock) { engineVoice = voice }
                VoiceOutputResult.Spoken
            } catch (_: TimeoutException) {
                VoiceOutputResult.Unavailable(KOKORO_WEDGED_MESSAGE)
            } catch (error: Throwable) {
                releaseEngine("voice-swap-failed")
                loadFailure("Kokoro voice failed to load", error)
            }
        }
        PronunciationLexicon.ensureLoaded(context)
        releaseEngine("load-new-engine")
        // A close that outlived its budget marks the engine wedged; a second engine must not load beside it (N1).
        if (wedgedState.value) return VoiceOutputResult.Unavailable(KOKORO_WEDGED_MESSAGE)
        // A native abort here cannot be caught; the marker keeps the next launch from repeating it (#1449).
        loadMarker.loading()
        val loadStart = System.nanoTime()
        val memBefore = VoiceOutputTrace.memAvailableMiB()
        val procBefore = VoiceOutputTrace.procMem()
        // A timed-out load keeps running natively; its late release clears the marker, not the finally below (#2327).
        var abandoned = false
        try {
            val phonemizer = try {
                withNativeSynthesisWatchdogBlocking("Kokoro", loadBudgetMs, onStuck = { markWedged(null) }, onLateResult = { try { it.getOrNull()?.close() } finally { loadMarker.loaded() } }) {
                    phonemizerFactory(voice)
                }
            } catch (_: TimeoutException) {
                abandoned = true
                return VoiceOutputResult.Unavailable(KOKORO_WEDGED_MESSAGE)
            } catch (error: LinkageError) {
                return loadFailure("Kokoro native library is unavailable", error)
            } catch (error: Throwable) {
                return loadFailure("Kokoro phonemizer failed to start", error)
            }
            timing?.mark("phonemizerReady")
            val candidate = engineFactory(phonemizer)
            try {
                withNativeSynthesisWatchdogBlocking("Kokoro", loadBudgetMs, onStuck = { markWedged(candidate) }, onLateResult = { try { candidate.close() } finally { loadMarker.loaded() } }) {
                    candidate.initialize(KokoroModelFiles.voiceFile(context, voice))
                }
            } catch (_: TimeoutException) {
                abandoned = true
                return VoiceOutputResult.Unavailable(KOKORO_WEDGED_MESSAGE)
            } catch (error: Throwable) {
                // Loading two ExecuTorch programs is the memory-heavy step (#1449); fall back instead of crashing.
                candidate.close()
                if (error.causedByExecuTorchLoadBusy()) {
                    // Another native load holds the ExecuTorch lock (#2327). Nothing of this engine ran, so it is not wedged.
                    Log.w(TAG, "Kokoro load waited on another native load", error)
                    return VoiceOutputResult.Unavailable(KOKORO_LOAD_BUSY_MESSAGE)
                }
                return loadFailure("Kokoro model initialization failed", error)
            }
            timing?.mark("modelsLoaded")
            synchronized(stateLock) {
                engine = candidate
                engineVoice = voice
            }
            VoiceOutputTrace.logLoad("kokoro", memBefore, procBefore, loadStart)
            return primeInference(candidate, voice)
        } finally {
            if (!abandoned) loadMarker.loaded()
        }
    }

    /**
     * Closes the loaded engine and its phonemiser. Caller holds [synthesisLock]. The close is time-limited (#2257): a
     * phonemiser whose native call is still running blocks its close on the same monitor, so a close that outlives its
     * budget marks the engine wedged instead of holding [synthesisLock] forever (review N1).
     */
    private fun releaseEngine(reason: String) {
        val old = engine ?: return
        Log.i(TAG, "Kokoro engine unloaded: reason=$reason")
        synchronized(stateLock) {
            engine = null
            engineVoice = null
        }
        try {
            withNativeSynthesisWatchdogBlocking("Kokoro", synthesisBudgetMs(0, KokoroEngine.SPEED), onStuck = { markWedged(null) }) {
                old.close()
            }
        } catch (_: TimeoutException) {
            Log.e(TAG, "Kokoro engine close stopped responding; Kokoro is off until the app restarts")
        }
    }

    /**
     * One throwaway chunk after a fresh load: the first inference on the S23U ran about 0.45 s slower than later ones
     * (round 4), so the cost moves out of the first reply. A call past its budget marks the engine wedged and the load
     * is Unavailable (#2257). Caller holds [synthesisLock].
     */
    private fun primeInference(loaded: KokoroEngine, voice: KokoroVoice): VoiceOutputResult {
        try {
            val chunks = withNativeSynthesisWatchdogBlocking("Kokoro", synthesisBudgetMs(PRIME_TEXT.length, KokoroEngine.SPEED), onStuck = { markWedged(loaded) }, onLateResult = { loaded.close() }) {
                loaded.splitText(KokoroTextFrontend.phonemizerInput(PRIME_TEXT, voice.locale, DateTimeDisplaySettings.current().twentyFourHour), KokoroEngine.SPEED)
            }
            val chunk = chunks.first()
            withNativeSynthesisWatchdogBlocking("Kokoro", synthesisBudgetMs(chunk.length, KokoroEngine.SPEED), onStuck = { markWedged(loaded) }, onLateResult = { loaded.close() }) {
                loaded.synthesizeChunk(chunk, KokoroEngine.SPEED)
            }
        } catch (error: TimeoutException) {
            return VoiceOutputResult.Unavailable("Kokoro stopped responding during warm-up.")
        } catch (error: Throwable) {
            Log.w(TAG, "Kokoro warm-up inference failed: ${error.message}")
        }
        return VoiceOutputResult.Spoken
    }

    /**
     * Marks Kokoro unusable after a native call outlived its budget (#2257). [stuck] is the engine that call ran on, if
     * any: it stops being the current engine here, and closes once its call returns (#2327). Watchdog callbacks run on
     * the caller's thread outside [synthesisLock], so the state changes under [stateLock].
     */
    private fun markWedged(stuck: KokoroEngine?) {
        Log.e(TAG, "Kokoro native call stopped responding; Kokoro is off until the app restarts")
        synchronized(stateLock) {
            wedgedState.value = true
            if (stuck != null && engine === stuck) {
                engine = null
                engineVoice = null
            }
        }
    }

    private fun loadFailure(message: String, error: Throwable): VoiceOutputResult.Unavailable {
        Log.e(TAG, "$message", error)
        return VoiceOutputResult.Unavailable("$message: ${error.message}")
    }

    private fun requestAudioFocus() {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener { }
            .build()
        audioFocusRequest = request
        val result = audioManager.requestAudioFocus(request)
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            Log.i(TAG, "Kokoro audio focus request: granted")
        } else {
            // Playback proceeds either way (#2328); the warning keeps a denied focus visible in logcat.
            Log.w(TAG, "Kokoro audio focus request not granted: ${audioFocusResultName(result)}")
        }
    }

    private fun releaseAudioFocus() {
        audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        audioFocusRequest = null
    }

    private inner class ControllerHooks : VoiceReplyHooks {
        override fun onPlaybackStarting(generation: Long, text: String) {
            if (generation == latestGeneration) latestTiming?.playbackStarting()
            requestAudioFocus()
            VoiceOutputTrace.speakingStarted("kokoro", text)
            VoiceOutputTrace.logSpeakingStarted("kokoro", text.length)
            speakingStopGate.markStarted(generation, VoiceOutputEvent.SpeakingStarted(text))
        }

        override fun onPlaybackEnded(generation: Long) {
            // Once per reply, on every exit path including stop(). The gate pairs the stop with this reply's
            // SpeakingStarted, so a stale unwind cannot end a newer reply's speech.
            if (playbackGeneration.get() == generation) releaseAudioFocus()
            if (speakingStopGate.claimStopped(generation)) VoiceOutputTrace.logSpeakingStopped("kokoro")
        }
    }

    private companion object {
        const val TAG = "KernelAI"
        const val PRIME_TEXT = "Hello."

        fun audioFocusResultName(result: Int): String = when (result) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> "granted"
            AudioManager.AUDIOFOCUS_REQUEST_FAILED -> "failed"
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> "delayed"
            else -> "unknown($result)"
        }
    }
}

/** Kokoro's XNNPACK thread count at a thermal tier: the engine default, halved at SEVERE and above (#2578). */
internal fun kokoroTtsThreadsFor(tier: ThermalTier): Int = ttsThreadsFor(KokoroEngine.DEFAULT_THREADS, tier)

/** A speed check runs only where the engine loads at the base thread count, so the tier must not reduce it (#2578, M3). */
internal fun kokoroSpeedCheckCanMeasure(tier: ThermalTier): Boolean = kokoroTtsThreadsFor(tier) == KokoroEngine.DEFAULT_THREADS

/** True when a loaded engine runs reduced threads and the speed check must reload it at the base count (#2578, M3). */
internal fun kokoroEngineNeedsBaseReload(loadedThreads: Int?): Boolean =
    loadedThreads != null && loadedThreads != KokoroEngine.DEFAULT_THREADS
