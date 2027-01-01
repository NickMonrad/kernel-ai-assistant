package com.kernel.ai.core.voice

import android.content.Context
import android.media.AudioManager
import android.util.Log
import com.kernel.ai.core.datetime.DateTimeDisplaySettings
import com.kernel.ai.core.inference.NATIVE_LOAD_BUDGET_MS
import com.kernel.ai.core.inference.thermal.thermalLogFields
import com.kernel.ai.core.voice.kokoro.KokoroSpeedResult
import com.kernel.ai.core.voice.kokoro.kokoroSpeedCheckLogLine
import com.kernel.ai.core.voice.kokoro.KokoroWarmUpMemoryGate
import com.kernel.ai.core.voice.kokoro.KOKORO_SPEED_TEST_SENTENCES
import com.kernel.ai.core.voice.kokoro.KokoroEngine
import com.kernel.ai.core.voice.kokoro.kokoroHasHeadroom
import com.kernel.ai.core.voice.kokoro.measureKokoroSpeed
import com.kernel.ai.core.voice.kokoro.readPeakMemoryMb
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext

internal const val INFLECT_WEDGED_MESSAGE = "Inflect stopped responding; it stays off until the app restarts."
/**
 * Audio the Inflect producer may synthesize ahead of playback (#2839). Chunks are 6-8 s long, so 12 s holds about two.
 * Under memory pressure a long chunk can take longer to synthesize than the short ones before it play; this budget lets
 * synthesis start it early. Worst-case PCM at 24 kHz float, 4 bytes a sample: the budget is about 1.15 MB. That count
 * includes the chunk being written, since it leaves the count only when its write returns. One more chunk the producer
 * holds while it waits for room, adds up to about 1.5 MB. About 2.7 MB in all, at most.
 */
internal const val INFLECT_LOOKAHEAD_AUDIO_MS = 12_000L

/** Inflect Micro runtime text -> IPA -> ONNX -> AudioTrack controller. */
@Singleton
class InflectMicroVoiceOutputController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val voiceOutputPreferences: VoiceOutputPreferences,
    private val memoryGate: KokoroWarmUpMemoryGate,
) : VoiceOutputController {
    private val eventsFlow = MutableSharedFlow<VoiceOutputEvent>(extraBufferCapacity = Channel.UNLIMITED)
    override val events: Flow<VoiceOutputEvent> = eventsFlow.asSharedFlow()

    private val audioManager by lazy { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private val playbackGeneration = AtomicLong(0L)
    private val synthesisLock = Mutex()
    /** Serialises reply opens so stop-capture-publish happens as one step; the newest open always wins. */
    private val openLock = Mutex()

    @Volatile private var stopped = false
    @Volatile private var runner: InflectMicroOnnxRunner? = null
    @Volatile private var runnerDirectory: File? = null
    @Volatile private var frontendDataDirectory: File? = null
    /** A native call outlived its budget (#2257): that runner may still run, so Inflect stays off until the app restarts. */
    @Volatile private var runnerWedged = false
    /** The eSpeak phonemiser's call outlived its budget; [InflectPhonemizer] is shared, so Inflect stays off until restart. */
    @Volatile private var phonemizerWedged = false
    /** Model load budget (#2327). Production uses [NATIVE_LOAD_BUDGET_MS]; tests shorten it. */
    internal var loadBudgetMs: Long = NATIVE_LOAD_BUDGET_MS
    /** How long a speed check waits for the synthesis lock before it reports busy (#2840). A seam for tests. */
    internal var lockWaitMs: Long = INFLECT_LOCK_WAIT_MS
    /** Test seam: the reply synthesis watchdog budget for a chunk of [Int] phonemes at a speech speed (#2509). Production uses [nativeSynthesisBudgetMs]. */
    internal var synthesisBudgetMs: (Int, Float) -> Long = { phonemes, speed -> nativeSynthesisBudgetMs(phonemes, speed) }
    /** Test seam (#2327): production loads the ORT runner; tests substitute one whose load blocks. */
    internal var runnerFactory: (File) -> InflectMicroOnnxRunner = { InflectMicroOnnxRunner(it) }
    /** Test seam (#2501): the eSpeak phonemiser used by the load check and the priming synthesis. */
    internal var phonemizer: (String, File) -> String = { text, dataDirectory -> InflectPhonemizer.phonemize(text, dataDirectory) }
    /** Test seam (#2501 review): called with the exception a failed background prime throws. Production does nothing. */
    internal var primeFailureHook: (Exception) -> Unit = {}
    /** The runner that last finished its priming synthesis (#2501). A loaded runner is primed at most once. */
    @Volatile private var primedRunner: InflectMicroOnnxRunner? = null
    /** Audio focus for speech; a refused request plays nothing (#2372). */
    private val audioFocus by lazy { VoiceOutputAudioFocus({ audioManager }, TAG, "Inflect Micro") }
    /** The reply whose audio focus was refused; its end is reported as SpeakingStopped (#2372). */
    @Volatile private var refusedGeneration = NO_GENERATION
    private val speakingStopGate = SpeakingStopGate { eventsFlow.tryEmit(it) }
    private val activeReply = AtomicReference<VoiceReplyStream<InflectMicroTextFrontend.PhonemizedChunk>?>(null)
    private val playbackScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** The output the reply writes to; a test substitutes a recording sink (#2372). */
    internal var sink: VoicePcmSink = AudioTrackVoicePcmSink()
    private val hooks = ControllerHooks()

    /** Idle warm-up (chat open): loads Inflect and primes it once per fresh load (#2501). */
    override suspend fun warmUp(): VoiceOutputResult = withContext(Dispatchers.IO) {
        synthesisLock.withLock { prepare(primeOnLoad = true) }
    }

    /**
     * Loads Inflect for a reply without priming (#2501 review M1). A reply-triggered load must not queue a prime
     * ahead of the reply's own synthesis.
     */
    suspend fun prepareForReply(): VoiceOutputResult = withContext(Dispatchers.IO) {
        synthesisLock.withLock { prepare() }
    }

    override suspend fun openStreamingSession(request: VoiceSpeakRequest): VoiceOutputStreamingSession =
        openReply(request)

    override suspend fun speak(request: VoiceSpeakRequest): VoiceOutputResult = withContext(Dispatchers.IO) {
        if (request.text.isBlank()) return@withContext VoiceOutputResult.Spoken
        val reply = openReply(request)
        try {
            val appended = reply.append(request.text, isFinal = true)
            reply.awaitPlayback()
            if (appended is VoiceOutputResult.Unavailable) appended else reply.playbackResult()
        } catch (error: CancellationException) {
            // Caller cancellation finishes queued audio, like Sherpa; only stop() silences a reply.
            reply.cancel()
            throw error
        }
    }

    /** Stops any reply still playing, then prepares a new one. Only the newest reply may emit audio. */
    private suspend fun openReply(
        request: VoiceSpeakRequest,
    ): VoiceReplyStream<InflectMicroTextFrontend.PhonemizedChunk> = withContext(Dispatchers.IO) {
        openLock.withLock {
            stop()
            stopped = false
            val generation = playbackGeneration.get()
            val gain = voiceOutputPreferences.voiceGain.first()
            val pitch = voiceOutputPreferences.voicePitch.first()
            // The Settings speech speed (#2509) is shared with Kokoro; the speed check still measures at 1.0.
            val speed = voiceOutputPreferences.kokoroSpeechSpeed.first()
            val preparation = synthesisLock.withLock { prepare() }
            val currentRunner = runner
            val dataDirectory = frontendDataDirectory
            val unavailable = when {
                preparation is VoiceOutputResult.Unavailable -> preparation
                currentRunner == null -> VoiceOutputResult.Unavailable("Inflect runner is not initialized.")
                dataDirectory == null -> VoiceOutputResult.Unavailable("Inflect eSpeak data is unavailable.")
                else -> null
            }
            val prepared = if (unavailable == null && currentRunner != null && dataDirectory != null) {
                PreparedSynthesis(currentRunner, dataDirectory, speed)
            } else {
                null
            }
            // Only the reply's first text gets the short first chunk (#2505); later appends keep the ordinary size.
            val firstTextPending = AtomicBoolean(true)
            // L2: logs the first chunk's length once per reply, to confirm the first-chunk cap on the Speak message path.
            val firstChunkLogged = AtomicBoolean(false)
            PronunciationLexicon.ensureLoaded(context)
            val reply = VoiceReplyStream(
                engine = "Inflect",
                spokenText = request.text,
                generation = generation,
                isCurrent = { isCurrent(generation) },
                unavailable = unavailable,
                chunker = { text, onSkip ->
                    val firstChunkMaxChars = InflectMicroTextFrontend.firstSpeechChunkCap(firstTextPending, text)
                    InflectMicroTextFrontend.speechPieces(
                        text,
                        DateTimeDisplaySettings.current().twentyFourHour,
                        onSkip,
                        firstChunkMaxChars = firstChunkMaxChars,
                    ) { chunkText ->
                        if (firstChunkLogged.compareAndSet(false, true)) {
                            Log.d(TAG, "Inflect first chunk chars=${chunkText.length} cap=$firstChunkMaxChars")
                        }
                        withNativeSynthesisWatchdogBlocking("Inflect", nativeSynthesisBudgetMs(chunkText.length), onStuck = { markPhonemizerWedged() }) {
                            InflectMicroTextFrontend.phonemizeWithOverrides(chunkText) { piece ->
                                phonemizer(piece, checkNotNull(prepared).dataDirectory)
                            }
                        }
                    }
                },
                synthesize = { piece -> prepared?.let { synthesizeChunk(it, piece.phonemes, generation) } },
                sink = sink,
                sampleRate = InflectMicroOnnxRunner.SAMPLE_RATE_HZ,
                hooks = hooks,
                gain = gain,
                pitch = pitch,
                scope = playbackScope,
                lookaheadAudioMs = INFLECT_LOOKAHEAD_AUDIO_MS,
            )
            activeReply.getAndSet(reply)?.abort()
            reply
        }
    }

    override fun stop() {
        stopped = true
        playbackGeneration.incrementAndGet()
        // A speed check plays no audio, and a reply cannot synthesise while it holds synthesisLock. A stop from a reply or
        // a chat screen must not cancel the check's synthesis on the shared runner (#2840).
        synchronized(stateLock) { if (!measuring) runner?.cancel() }
        activeReply.getAndSet(null)?.abort()
        sink.silenceActive()
        audioFocus.release()
    }

    private fun isCurrent(generation: Long): Boolean = !stopped && playbackGeneration.get() == generation

    /** Guards [measuring] against [stop], so a stop and a check starting at once cannot both act (#2840). */
    private val stateLock = Any()

    /** True while [measureSpeed] holds the synthesis lock. Read by [stop] under [stateLock] (#2840). */
    private var measuring = false

    /**
     * Speed and memory check for Settings (#2494), the Inflect counterpart of Kokoro's measureSpeed. It shares the
     * measurement loop and memory gate with Kokoro and never plays audio. Runs under the synthesis lock.
     * [isAbandoned] is read before every chunk: once it is true the pass stops and the lock is released (#2840).
     */
    suspend fun measureSpeed(
        onRun: (run: Int, runs: Int) -> Unit = { _, _ -> },
        isAbandoned: () -> Boolean = { false },
    ): KokoroSpeedResult = withContext(Dispatchers.IO) {
        val cancellation = currentCoroutineContext()
        // A reply holding the synthesis lock is not waited for past lockWaitMs: the check reports busy (#2840).
        val acquired = withTimeoutOrNull(lockWaitMs) { synthesisLock.lock() } != null
        if (!acquired) {
            Log.w(TAG, "Inflect check: voice busy with a reply; gave up after ${lockWaitMs}ms")
            return@withContext KokoroSpeedResult.Unavailable(INFLECT_CHECK_TIMED_OUT_MESSAGE, timedOut = true)
        }
        try {
            synchronized(stateLock) { measuring = true }
            val result = try {
                measureSpeedLocked(cancellation, onRun, isAbandoned)
            } catch (error: CancellationException) {
                // The caller gave up at its bound: the pass stopped between chunks. Any other cancellation is real.
                if (!isAbandoned()) throw error
                KokoroSpeedResult.Unavailable(INFLECT_CHECK_TIMED_OUT_MESSAGE, timedOut = true)
            }
            Log.i(TAG, kokoroSpeedCheckLogLine(result, INFLECT_SELECT_MAX_MEDIAN_RTF, thermalLogFields(context), label = "Inflect check:"))
            result
        } finally {
            synchronized(stateLock) { measuring = false }
            synthesisLock.unlock()
        }
    }

    /** The memory gate, the load and the timed passes of [measureSpeed]. Caller holds [synthesisLock]. */
    private suspend fun measureSpeedLocked(
        cancellation: CoroutineContext,
        onRun: (run: Int, runs: Int) -> Unit,
        isAbandoned: () -> Boolean,
    ): KokoroSpeedResult {
        val snapshot = memoryGate.snapshot()
        val details = snapshot.describe(INFLECT_LOAD_MIN_AVAILABLE_BYTES)
        Log.i(TAG, "Inflect check memory: $details")
        if (!kokoroHasHeadroom(snapshot, INFLECT_LOAD_MIN_AVAILABLE_BYTES)) {
            return KokoroSpeedResult.Unavailable(
                message = inflectLowMemoryMessage(),
                details = details,
                memoryShort = true,
            )
        }
        val preparation = prepare()
        if (preparation is VoiceOutputResult.Unavailable) {
            return KokoroSpeedResult.Unavailable(preparation.message)
        }
        val currentRunner = runner ?: return KokoroSpeedResult.Unavailable("Inflect runner is not initialized.")
        val dataDirectory = frontendDataDirectory ?: return KokoroSpeedResult.Unavailable("Inflect eSpeak data is unavailable.")
        val result = measureKokoroSpeed(
            engineName = "Inflect Micro",
            sentences = KOKORO_SPEED_TEST_SENTENCES,
            splitText = { sentence ->
                InflectMicroTextFrontend.speechPieces(sentence, DateTimeDisplaySettings.current().twentyFourHour, onSkip = {}) { chunkText ->
                    InflectMicroTextFrontend.applyPhonemeOverrides(
                        withNativeSynthesisWatchdogBlocking("Inflect", nativeSynthesisBudgetMs(chunkText.length), onStuck = { markPhonemizerWedged() }) {
                            InflectPhonemizer.phonemize(chunkText, dataDirectory)
                        },
                    )
                }.map { it.phonemes }.toList()
            },
            synthesizeChunk = { phonemes ->
                currentRunner.resetCancellation()
                withNativeSynthesisWatchdogBlocking(
                    "Inflect",
                    nativeSynthesisBudgetMs(phonemes.length),
                    onStuck = { abandonRunner(currentRunner) },
                    onLateResult = { currentRunner.close() },
                ) { currentRunner.synthesize(phonemes, KokoroEngine.SPEED) }.waveform.also { primedRunner = currentRunner }
            },
            sampleRate = InflectMicroOnnxRunner.SAMPLE_RATE_HZ,
            peakMemoryMb = ::readPeakMemoryMb,
            ensureActive = {
                cancellation.ensureActive()
                if (isAbandoned()) throw CancellationException("Inflect check abandoned at the bound")
            },
            selectMaxRtf = INFLECT_SELECT_MAX_MEDIAN_RTF,
            onRun = onRun,
        )
        return if (result is KokoroSpeedResult.Measured) result.copy(memoryDetails = details) else result
    }

    /** Frees the Inflect runner a speed check loaded, when Inflect is not the selected engine (#2494). */
    suspend fun unloadEngine() = withContext(Dispatchers.IO) {
        synthesisLock.withLock {
            runner?.close()
            runner = null
            runnerDirectory = null
            primedRunner = null
        }
    }

    /** Returns null when the reply was superseded before or during synthesis. */
    internal suspend fun synthesizeChunk(prepared: PreparedSynthesis, phonemes: String, generation: Long): FloatArray? =
        synthesisLock.withLock {
            if (!isCurrent(generation)) {
                null
            } else {
                prepared.runner.resetCancellation()
                // stop() bumps the generation before cancelling, so a stop racing the reset is caught here.
                if (!isCurrent(generation)) null else {
                    val waveform = withNativeSynthesisWatchdog(
                        "Inflect",
                        synthesisBudgetMs(phonemes.length, prepared.speed),
                        onStuck = { abandonRunner(prepared.runner) },
                        onLateResult = { prepared.runner.close() },
                    ) { prepared.runner.synthesize(phonemes, speed = prepared.speed) }.waveform.also { primedRunner = prepared.runner }
                    // Debug evidence for the speech speed (#2509): one line per chunk, matched by speed in logcat.
                    Log.d(TAG, "Inflect chunk speed=${prepared.speed} audioMs=${waveform.size * 1000L / InflectMicroOnnxRunner.SAMPLE_RATE_HZ}")
                    waveform
                }
            }
        }

    /**
     * The runner's native call outlived its budget (#2257). Cancels it in case it still progresses, then drops it and
     * keeps Inflect off until the app restarts. The stuck runner closes once its call returns (#2327).
     */
    private fun abandonRunner(stuck: InflectMicroOnnxRunner) {
        Log.e(TAG, "Inflect synthesis stopped responding; Inflect stays off until the app restarts")
        stuck.cancel()
        if (runner === stuck) runner = null
        primedRunner = null
        runnerWedged = true
    }

    /** The phonemiser call outlived its budget (#2257). The eSpeak phonemiser is shared, so Inflect stays off until restart. */
    private fun markPhonemizerWedged() {
        Log.e(TAG, "Inflect phonemizer stopped responding; Inflect stays off until the app restarts")
        phonemizerWedged = true
        frontendDataDirectory = null
    }

    private suspend fun prepare(primeOnLoad: Boolean = false): VoiceOutputResult {
        if (runnerWedged || phonemizerWedged) return VoiceOutputResult.Unavailable(INFLECT_WEDGED_MESSAGE)
        val models = InflectMicroModelSpec.requiredModels
        val missingModel = models.firstOrNull { model ->
            val file = InflectMicroModelSpec.modelFile(context, model)
            !file.isFile || file.length() == 0L
        }
        if (missingModel != null) {
            return VoiceOutputResult.Unavailable(
                "Download ${missingModel.displayName} in Settings → Voice before selecting Inflect Micro.",
            )
        }
        val voice = voiceOutputPreferences.selectedSherpaVoice.first()
        if (!voice.isDownloaded(context)) {
            return VoiceOutputResult.Unavailable(
                "Download the selected Sherpa voice in Settings → Voice for Inflect eSpeak data.",
            )
        }
        val dataDirectory = File(voice.voiceDir(context), SHERPA_ESPEAK_DATA_DIR)
        if (!dataDirectory.isDirectory) {
            return VoiceOutputResult.Unavailable("Missing Sherpa eSpeak data directory.")
        }
        val modelDirectory = InflectMicroModelSpec.modelDirectory(context)
        var freshRunner: InflectMicroOnnxRunner? = null
        if (runner == null || runnerDirectory?.absolutePath != modelDirectory.absolutePath) {
            // Reply-time load gate, as Kokoro's (#2170): a full load needs free memory, or the reply falls back (#2494).
            val snapshot = memoryGate.snapshot()
            if (!kokoroHasHeadroom(snapshot, INFLECT_LOAD_MIN_AVAILABLE_BYTES)) {
                Log.w(TAG, "Inflect load refused: ${snapshot.describe(INFLECT_LOAD_MIN_AVAILABLE_BYTES)}")
                return VoiceOutputResult.Unavailable(inflectLowMemoryMessage())
            }
            runner?.close()
            // A new runner has never run, so it must be primed; clear the mark even if the factory returns the same instance.
            primedRunner = null
            val loadStart = System.nanoTime()
            val memBefore = VoiceOutputTrace.memAvailableMiB()
            val procBefore = VoiceOutputTrace.procMem()
            runner = try {
                withNativeSynthesisWatchdogBlocking(
                    "Inflect", loadBudgetMs, onStuck = { runnerWedged = true }, onLateResult = { it.getOrNull()?.close() },
                ) { runnerFactory(modelDirectory) }
            } catch (_: TimeoutException) {
                Log.e(TAG, "Inflect model load stopped responding; Inflect stays off until the app restarts")
                return VoiceOutputResult.Unavailable(INFLECT_WEDGED_MESSAGE)
            } catch (error: Exception) {
                Log.e(TAG, "Inflect model initialization failed", error)
                return VoiceOutputResult.Unavailable("Inflect model initialization failed: ${error.message}")
            }
            runnerDirectory = modelDirectory
            freshRunner = runner
            VoiceOutputTrace.logLoad("inflect", memBefore, procBefore, loadStart)
        }
        if (frontendDataDirectory?.absolutePath != dataDirectory.absolutePath) {
            try {
                // This call verifies that the installed AAR contains the narrow JNI symbol before
                // the user selects the engine; it does not synthesize or allocate model tensors.
                withNativeSynthesisWatchdogBlocking("Inflect", nativeSynthesisBudgetMs("test".length), onStuck = { markPhonemizerWedged() }) {
                    phonemizer("test", dataDirectory)
                }
            } catch (error: Exception) {
                return VoiceOutputResult.Unavailable(error.message ?: "Inflect phonemizer unavailable.")
            }
            frontendDataDirectory = dataDirectory
        }
        if (primeOnLoad) {
            // Prime any loaded runner not yet primed, not only a fresh load: a runner loaded by the speed check or a
            // reply has no priming, and a later chat warm-up must still prime it (#2501 ordering bug).
            val loaded = runner
            val needsPrime = loaded != null && loaded !== primedRunner
            Log.d(TAG, "Inflect warm-up: fresh=${freshRunner != null} needsPrime=$needsPrime")
            if (needsPrime) primeAfterLoad(loaded!!, dataDirectory)
        }
        return VoiceOutputResult.Spoken
    }

    /**
     * One silent synthesis after a fresh load (#2501), so the first reply does not pay the cold ORT and phonemiser
     * costs. It runs in the background: the load returns at once and a reply is never blocked by a failed prime.
     */
    private fun primeAfterLoad(loaded: InflectMicroOnnxRunner, dataDirectory: File) {
        playbackScope.launch {
            try {
                primeRunner(loaded, dataDirectory)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Inflect priming failed; the first reply pays the cold cost", error)
                primeFailureHook(error)
            }
        }
    }

    /** Synthesises [PRIME_TEXT] under the synthesis lock and watchdog, as a reply does; the audio is discarded. */
    private suspend fun primeRunner(loaded: InflectMicroOnnxRunner, dataDirectory: File) {
        synthesisLock.withLock {
            // Unloaded, replaced, or wedged before the lock was free: nothing to prime.
            if (loaded === primedRunner || !primeShouldRun(loaded, runner, runnerWedged, phonemizerWedged)) return@withLock
            val started = System.currentTimeMillis()
            val phonemes = InflectMicroTextFrontend.applyPhonemeOverrides(
                withNativeSynthesisWatchdog("Inflect", nativeSynthesisBudgetMs(PRIME_TEXT.length), onStuck = { markPhonemizerWedged() }) {
                    phonemizer(PRIME_TEXT, dataDirectory)
                },
            )
            loaded.resetCancellation()
            withNativeSynthesisWatchdog(
                "Inflect",
                nativeSynthesisBudgetMs(phonemes.length),
                onStuck = { abandonRunner(loaded) },
                onLateResult = { loaded.close() },
            ) { loaded.synthesize(phonemes, KokoroEngine.SPEED) }
            primedRunner = loaded
            Log.i(TAG, "Inflect priming done ms=${System.currentTimeMillis() - started}")
        }
    }

    private inner class ControllerHooks : VoiceReplyHooks {
        override fun onPlaybackStarting(generation: Long, text: String): Boolean {
            if (!audioFocus.request()) {
                refusedGeneration = generation
                return false
            }
            VoiceOutputTrace.speakingStarted("inflect", text)
            VoiceOutputTrace.logSpeakingStarted("inflect", text.length)
            speakingStopGate.markStarted(generation, VoiceOutputEvent.SpeakingStarted(text))
            return true
        }

        override fun onPlaybackEnded(generation: Long) {
            // Once per reply, on every exit path including stop(). The gate pairs the stop with this reply's
            // SpeakingStarted, so a stale unwind cannot end a newer reply's speech.
            if (playbackGeneration.get() == generation) audioFocus.release()
            if (refusedGeneration == generation) {
                refusedGeneration = NO_GENERATION
                // A refused reply that was not stopped ends with SpeakingStopped, as a played one does (#2372).
                if (playbackGeneration.get() == generation) speakingStopGate.endRefused()
                return
            }
            if (speakingStopGate.claimStopped(generation)) VoiceOutputTrace.logSpeakingStopped("inflect")
        }
    }

    private companion object {
        const val TAG = "KernelAI"
        /** Matches no playback generation, which start at 0 and only count up (#2372). */
        const val NO_GENERATION = -1L
        const val SHERPA_ESPEAK_DATA_DIR = "espeak-ng-data"
        /** The one-off priming utterance after a fresh load (#2501). */
        const val PRIME_TEXT = "Hello."
    }
}

/** True only when the runner primed is still the live one and neither native path has wedged (#2501 review L1). */
internal fun primeShouldRun(
    loaded: InflectMicroOnnxRunner,
    current: InflectMicroOnnxRunner?,
    runnerWedged: Boolean,
    phonemizerWedged: Boolean,
): Boolean = current === loaded && !runnerWedged && !phonemizerWedged

/** Pairs a reply's runner with its eSpeak data directory; exists only once prepare() has succeeded. */
internal class PreparedSynthesis(val runner: InflectMicroOnnxRunner, val dataDirectory: File, val speed: Float)
