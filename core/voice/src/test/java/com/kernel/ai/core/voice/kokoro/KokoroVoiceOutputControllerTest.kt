package com.kernel.ai.core.voice.kokoro

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.util.Log
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.download.localFile
import com.kernel.ai.core.voice.PronunciationLexicon
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceOutputStreamingSession
import com.kernel.ai.core.voice.VoicePcmSink
import com.kernel.ai.core.voice.VoicePcmTrack
import com.kernel.ai.core.voice.VoiceSpeakRequest
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Records what the controller asks of its player. Once a track is open, its [VoicePcmTrack.drain] returns when
 * [releaseDrain] is counted down, and [silenceActive] counts it down too: a silenced track ends at once, an unsilenced
 * one waits for the test. Before any track opens, [silenceActive] leaves the drain alone.
 */
private class FakeSink : VoicePcmSink {
    val opened = CountDownLatch(1)
    val firstWrite = CountDownLatch(1)
    val drainStarted = CountDownLatch(1)
    val releaseDrain = CountDownLatch(1)
    val drained = CountDownLatch(1)
    val silenceCalls = AtomicInteger()
    val writes = AtomicInteger()
    val discarded = AtomicBoolean(false)

    @Volatile
    private var trackOpen = false

    override fun open(sampleRate: Int, pitch: Float): VoicePcmTrack {
        trackOpen = true
        opened.countDown()
        return object : VoicePcmTrack {
            // Like AudioTrackVoicePcmSink, a write stops once the reply is no longer current.
            override fun write(samples: FloatArray, gain: Float, isCurrent: () -> Boolean) {
                if (!isCurrent()) return
                writes.incrementAndGet()
                firstWrite.countDown()
            }

            override fun drain(isCurrent: () -> Boolean) {
                drainStarted.countDown()
                releaseDrain.await(5, TimeUnit.SECONDS)
                drained.countDown()
            }

            override fun discard() {
                discarded.set(true)
            }

            override fun release() = Unit
        }
    }

    override fun silenceActive() {
        silenceCalls.incrementAndGet()
        if (trackOpen) releaseDrain.countDown()
    }
}

/** Phonemises every text to one token pair, so Kokoro's text path runs without the native phonemiser. */
private class FakePhonemizer : KokoroPhonemizer {
    override fun phonemize(text: String): PhonemizedText = PhonemizedText("a.", intArrayOf(0, text.length, 0, 1))

    override fun close() = Unit
}

/** Phonemises every text to a long token run, so Kokoro splits one reply into several synthesis chunks. */
private class LongPhonemizer : KokoroPhonemizer {
    override fun phonemize(text: String): PhonemizedText =
        PhonemizedText("a".repeat(LONG_PHONEMES), intArrayOf(0, text.length, 0, 1))

    override fun close() = Unit

    private companion object {
        const val LONG_PHONEMES = 400
    }
}

/**
 * Engine whose native calls are replaced: loading counts, and every chunk returns a fixed waveform. Synthesis call
 * [blockFromCall] onward blocks until [blockRelease] is counted down. Call 1 is the warm-up prime, so tests that gate
 * the reply's own chunks use 2.
 */
private class FakeEngine(phonemizer: KokoroPhonemizer, modelsDir: File) : KokoroEngine(
    durationFile = File(modelsDir, "duration.pte"),
    synthesizerFile = File(modelsDir, "synth.pte"),
    phonemizer = phonemizer,
) {
    val initializations = AtomicInteger()
    val synthesisCalls = AtomicInteger()
    /** The speed each chunk was synthesized at, in call order (#2509). */
    val speeds = CopyOnWriteArrayList<Float>()
    /** The speed each [splitText] call received, in call order (#2509). */
    val splitSpeeds = CopyOnWriteArrayList<Float>()
    val blockRelease = CountDownLatch(1)
    val blockEntered = CountDownLatch(1)
    val blockReturned = CountDownLatch(1)

    @Volatile
    var blockFromCall = Int.MAX_VALUE

    /** When set, [initialize] blocks until [initRelease] is counted down, to hold a reply in its warm-up. */
    @Volatile
    var blockInitialize = false
    val initEntered = CountDownLatch(1)
    val initRelease = CountDownLatch(1)

    override fun initialize(voiceFile: File) {
        initializations.incrementAndGet()
        if (blockInitialize) {
            initEntered.countDown()
            initRelease.await(5, TimeUnit.SECONDS)
        }
    }

    override fun splitText(phonemizerInput: String, speed: Float): List<String> {
        splitSpeeds.add(speed)
        return super.splitText(phonemizerInput, speed)
    }

    override fun synthesizeChunk(chunk: String, speed: Float): FloatArray {
        speeds.add(speed)
        val call = synthesisCalls.incrementAndGet()
        if (call >= blockFromCall) {
            blockEntered.countDown()
            blockRelease.await(5, TimeUnit.SECONDS)
            blockReturned.countDown()
        }
        return FloatArray(WAVEFORM_SAMPLES)
    }

    override fun close() = Unit

    private companion object {
        const val WAVEFORM_SAMPLES = 2_400
    }
}

class KokoroVoiceOutputControllerTest {
    @TempDir
    lateinit var modelsDir: File

    private val context: Context = mockk()
    private val audioManager: AudioManager = mockk(relaxed = true)
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk()
    private val loadMarker: KokoroLoadMarker = mockk(relaxed = true)
    private val memoryGate: KokoroWarmUpMemoryGate = mockk()
    private val inferenceEngine: InferenceEngine = mockk()
    private val engines = mutableListOf<FakeEngine>()

    @BeforeEach
    fun setup() {
        every { context.getExternalFilesDir("models") } returns modelsDir
        every { context.getSystemService(any<String>()) } returns audioManager
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { voiceOutputPreferences.voiceGain } returns flowOf(1f)
        every { voiceOutputPreferences.voicePitch } returns flowOf(1f)
        every { voiceOutputPreferences.kokoroSpeechSpeed } returns flowOf(1f)
        every { voiceOutputPreferences.selectedKokoroVoice } returns flowOf(KokoroVoice.EMMA)
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(false, 4L * GIB, 4L * GIB)
        every { audioManager.requestAudioFocus(any<AudioFocusRequest>()) } returns AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        // Focus is requested through AudioFocusRequest.Builder, whose stubbed setters return null in JVM tests.
        mockkConstructor(AudioFocusRequest.Builder::class)
        every { anyConstructed<AudioFocusRequest.Builder>().setAudioAttributes(any()) } answers { self as AudioFocusRequest.Builder }
        every { anyConstructed<AudioFocusRequest.Builder>().setAcceptsDelayedFocusGain(any()) } answers { self as AudioFocusRequest.Builder }
        every { anyConstructed<AudioFocusRequest.Builder>().setWillPauseWhenDucked(any()) } answers { self as AudioFocusRequest.Builder }
        every { anyConstructed<AudioFocusRequest.Builder>().setOnAudioFocusChangeListener(any()) } answers { self as AudioFocusRequest.Builder }
        every { anyConstructed<AudioFocusRequest.Builder>().build() } returns mockk<AudioFocusRequest>()
        // The focus request also builds AudioAttributes; its stubbed setters return null too.
        mockkConstructor(AudioAttributes.Builder::class)
        every { anyConstructed<AudioAttributes.Builder>().setUsage(any()) } answers { self as AudioAttributes.Builder }
        every { anyConstructed<AudioAttributes.Builder>().setContentType(any()) } answers { self as AudioAttributes.Builder }
        every { anyConstructed<AudioAttributes.Builder>().build() } returns mockk<AudioAttributes>()
        mockkStatic(Log::class)
        KokoroModelFiles.allFiles().forEach { model ->
            model.localFile(context).apply { parentFile?.mkdirs(); writeText("x") }
        }
        // Lexicon is loaded: the tests do not read the bundled asset.
        PronunciationLexicon.install(emptyList())
    }

    @AfterEach
    fun teardown() {
        unmockkAll()
    }

    private fun controller(sink: VoicePcmSink): KokoroVoiceOutputController =
        KokoroVoiceOutputController(context, voiceOutputPreferences, loadMarker, memoryGate, inferenceEngine, sink).apply {
            phonemizerFactory = { FakePhonemizer() }
            engineFactory = { phonemizer -> FakeEngine(phonemizer, modelsDir).also { engines += it } }
            synthesisBudgetMs = { _, _ -> 5_000L }
            loadBudgetMs = 5_000L
        }

    @Test
    fun `warm-up loads the engine once and a second warm-up reuses it`() = runBlocking {
        val controller = controller(FakeSink())

        val first = withTimeout(10_000) { controller.warmUp() }
        val second = withTimeout(10_000) { controller.warmUp() }

        assertEquals(VoiceOutputResult.Spoken, first)
        assertEquals(VoiceOutputResult.Spoken, second)
        assertEquals(1, engines.single().initializations.get())
    }

    @Test
    fun `the Settings speech speed reaches the Kokoro reply chunks (#2509)`() = runBlocking {
        every { voiceOutputPreferences.kokoroSpeechSpeed } returns flowOf(1.3f)
        val controller = controller(FakeSink())

        val result = withTimeout(10_000) { controller.speak(VoiceSpeakRequest(text = "Hello there. How are you today?")) }

        assertEquals(VoiceOutputResult.Spoken, result)
        val engine = engines.single()
        // Two sentences give two reply chunks after the warm-up prime, so the reply path is exercised more than once.
        assertTrue(engine.speeds.size >= 3, "expected prime plus two reply chunks, got ${engine.speeds}")
        assertTrue(engine.splitSpeeds.drop(1).isNotEmpty() && engine.splitSpeeds.drop(1).all { it == 1.3f }) {
            "reply splitText speeds: ${engine.splitSpeeds}"
        }
        // The warm-up prime runs at the default speed and is the only chunk at 1.0; every reply chunk is at 1.3.
        assertEquals(1.0f, engine.speeds.first())
        assertEquals(1, engine.speeds.count { it == 1.0f })
        assertTrue(engine.speeds.drop(1).all { it == 1.3f }) { "reply chunk speeds: ${engine.speeds}" }
    }

    @Test
    fun `the speed check measures at 1_0 whatever the Settings speech speed is (#2509)`() = runBlocking {
        every { voiceOutputPreferences.kokoroSpeechSpeed } returns flowOf(1.3f)
        val controller = controller(FakeSink())

        withTimeout(10_000) { controller.measureSpeed() }

        assertTrue(engines.single().speeds.isNotEmpty())
        assertTrue(engines.single().speeds.all { it == 1.0f })
    }

    @Test
    fun `a reply warm-up with the engine already loaded skips the memory gate`() = runBlocking {
        val controller = controller(FakeSink())
        assertEquals(VoiceOutputResult.Spoken, withTimeout(10_000) { controller.warmUpForReply() })
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(false, 1L * GIB, 1L * GIB)

        val second = withTimeout(10_000) { controller.warmUpForReply() }

        assertEquals(VoiceOutputResult.Spoken, second)
        assertTrue(controller.isLoadedFor(KokoroVoice.EMMA))
        assertEquals(1, engines.single().initializations.get())
        verify(exactly = 1) { memoryGate.snapshot() }
    }

    @Test
    fun `warmUpIfHeadroom with the engine already loaded skips the headroom check`() = runBlocking {
        val controller = controller(FakeSink())
        assertEquals(VoiceOutputResult.Spoken, withTimeout(10_000) { controller.warmUpForReply() })
        every { memoryGate.hasHeadroom(any()) } returns false

        val second = withTimeout(10_000) { controller.warmUpIfHeadroom() }

        assertEquals(VoiceOutputResult.Spoken, second)
        assertEquals(1, engines.single().initializations.get())
        verify(exactly = 0) { memoryGate.hasHeadroom(any()) }
    }

    @Test
    fun `stopAfterCurrentChunk with no Kokoro audio started stops the reply and returns false (kk_no_stop_when_silent)`() = runBlocking {
        val sink = FakeSink()
        val controller = controller(sink)
        controller.openStreamingSession(VoiceSpeakRequest(text = "Hello there.")) // no append: nothing is audible yet
        val silencedBefore = sink.silenceCalls.get()

        assertFalse(controller.stopAfterCurrentChunk())
        assertEquals(silencedBefore + 1, sink.silenceCalls.get(), "a silent reply must still be stopped")
    }

    @Test
    fun `stop silences the reply that is playing, discards its track, and releases focus`() = runBlocking {
        val sink = FakeSink()
        val controller = controller(sink)
        val session = controller.openStreamingSession(VoiceSpeakRequest(text = "Hello there.")) as KokoroReplySession
        session.append("Hello there.", isFinal = false)
        assertTrue(sink.opened.await(5, TimeUnit.SECONDS), "playback did not start")

        val silencedBeforeStop = sink.silenceCalls.get()
        controller.stop()

        assertEquals(silencedBeforeStop + 1, sink.silenceCalls.get())
        withTimeout(5_000) { session.awaitPlayback() }
        assertTrue(sink.discarded.get(), "stop must discard the playing track")
        verify(atLeast = 1) { audioManager.abandonAudioFocusRequest(any()) }
    }

    @Test
    fun `stop during synthesis ends the reply and writes no audio after the stop`() = runBlocking {
        val sink = FakeSink()
        val controller = controller(sink).apply {
            engineFactory = { phonemizer -> FakeEngine(phonemizer, modelsDir).also { it.blockFromCall = 2; engines += it } }
        }
        // The warm-up prime runs inside openStreamingSession, before the gate on the reply's own chunk applies.
        val session = controller.openStreamingSession(VoiceSpeakRequest(text = "Hello there.")) as KokoroReplySession
        val engine = engines.single()
        val appending = launch(Dispatchers.Default) { session.append("Hello there.", isFinal = false) }
        assertTrue(engine.blockEntered.await(5, TimeUnit.SECONDS), "the reply's chunk did not reach synthesis")
        assertEquals(1L, engine.blockReturned.count, "synthesis returned before stop")

        controller.stop()
        engine.blockRelease.countDown()
        withTimeout(5_000) { appending.join(); session.awaitPlayback() }

        assertEquals(0, sink.writes.get(), "audio was written after stop")
        assertEquals(1L, sink.opened.count, "a track opened after stop")
        verify(exactly = 0) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        assertFalse(controller.wedged.value)
    }

    @Test
    fun `stop racing the next chunk writes no further audio and synthesizes no further chunk`() = runBlocking {
        val sink = FakeSink()
        val enginePublished = CompletableDeferred<FakeEngine>()
        val controller = controller(sink).apply {
            phonemizerFactory = { LongPhonemizer() }
            engineFactory = { phonemizer ->
                FakeEngine(phonemizer, modelsDir).also {
                    // Call 1 is the prime, call 2 the first chunk (it plays), call 3 the second chunk, held in flight.
                    it.blockFromCall = 3
                    engines += it
                    enginePublished.complete(it)
                }
            }
        }
        val caller = launch(Dispatchers.Default) { controller.speak(VoiceSpeakRequest(text = "One. Two. Three. Four.")) }
        val engine = withTimeout(5_000) { enginePublished.await() }
        assertTrue(sink.firstWrite.await(5, TimeUnit.SECONDS), "the first chunk was not queued before the stop")
        assertTrue(engine.blockEntered.await(5, TimeUnit.SECONDS), "the second chunk did not reach synthesis")
        val writesAtStop = sink.writes.get()

        controller.stop()
        engine.blockRelease.countDown()
        withTimeout(5_000) { caller.join() }

        assertEquals(3, engine.synthesisCalls.get(), "a chunk was synthesized after the stop")
        assertEquals(writesAtStop, sink.writes.get(), "audio was written after the stop")
        assertFalse(controller.wedged.value)
    }

    @Test
    fun `stop during a reply's warm-up keeps the reply silent, opens no track and requests no focus`() = runBlocking {
        val sink = FakeSink()
        val enginePublished = CompletableDeferred<FakeEngine>()
        val controller = controller(sink).apply {
            engineFactory = { phonemizer ->
                FakeEngine(phonemizer, modelsDir).also {
                    it.blockInitialize = true
                    engines += it
                    enginePublished.complete(it)
                }
            }
        }
        val opened = CompletableDeferred<VoiceOutputStreamingSession>()
        val opening = launch(Dispatchers.Default) {
            opened.complete(controller.openStreamingSession(VoiceSpeakRequest(text = "Hello there.")))
        }
        val engine = withTimeout(5_000) { enginePublished.await() }
        assertTrue(engine.initEntered.await(5, TimeUnit.SECONDS), "the engine did not reach its warm-up")

        controller.stop()
        engine.initRelease.countDown()
        withTimeout(5_000) { opening.join() }
        val reply = opened.await() as KokoroReplySession
        withTimeout(5_000) { reply.append("Hello there.", isFinal = true); reply.awaitPlayback() }

        assertEquals(1L, sink.opened.count, "a track opened for a reply stopped during warm-up")
        assertEquals(0, sink.writes.get(), "audio was written for a reply stopped during warm-up")
        verify(exactly = 0) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
    }

    @Test
    fun `a new reply supersedes the old one mid-chunk and the old reply writes nothing further`() = runBlocking {
        val sink = FakeSink()
        val enginePublished = CompletableDeferred<FakeEngine>()
        val controller = controller(sink).apply {
            phonemizerFactory = { LongPhonemizer() }
            engineFactory = { phonemizer ->
                FakeEngine(phonemizer, modelsDir).also {
                    // Call 1 is the prime, call 2 the old reply's first chunk (it plays), call 3 its second, held in flight.
                    it.blockFromCall = 3
                    engines += it
                    enginePublished.complete(it)
                }
            }
        }
        val oldReply = controller.openStreamingSession(VoiceSpeakRequest(text = "One. Two. Three. Four.")) as KokoroReplySession
        val engine = withTimeout(5_000) { enginePublished.await() }
        val appending = launch(Dispatchers.Default) { oldReply.append("One. Two. Three. Four.", isFinal = true) }
        assertTrue(sink.firstWrite.await(5, TimeUnit.SECONDS), "the old reply's first chunk was not queued")
        assertTrue(engine.blockEntered.await(5, TimeUnit.SECONDS), "the old reply's second chunk did not reach synthesis")
        val writesBeforeNewReply = sink.writes.get()

        // The new open stops the old reply at once (stop() silences the sink), then waits for the old chunk in flight
        // on synthesisLock. Release the chunk only after that silence is recorded, so the order does not depend on timing.
        val silencedBefore = sink.silenceCalls.get()
        val opening = launch(Dispatchers.Default) { controller.openStreamingSession(VoiceSpeakRequest(text = "Other.")) }
        withTimeout(5_000) { while (sink.silenceCalls.get() == silencedBefore) delay(10) }
        engine.blockRelease.countDown()
        withTimeout(5_000) { opening.join(); appending.join(); oldReply.awaitPlayback() }

        assertEquals(writesBeforeNewReply, sink.writes.get(), "the superseded reply wrote audio after the new reply opened")
    }

    @Test
    fun `cancelling the caller finishes the queued audio and does not silence the reply`() = runBlocking {
        val sink = FakeSink()
        val controller = controller(sink)
        val caller = launch(Dispatchers.Default) { controller.speak(VoiceSpeakRequest(text = "Hello there.")) }
        assertTrue(sink.firstWrite.await(5, TimeUnit.SECONDS), "no audio was queued")
        assertTrue(sink.drainStarted.await(5, TimeUnit.SECONDS), "playback did not reach its drain")

        val silencedBeforeCancel = sink.silenceCalls.get()
        caller.cancel()
        caller.join()
        assertTrue(caller.isCancelled, "the caller was not cancelled")
        sink.releaseDrain.countDown()

        assertTrue(sink.drained.await(5, TimeUnit.SECONDS), "queued audio was not drained after the cancel")
        assertEquals(silencedBeforeCancel, sink.silenceCalls.get())
        assertFalse(sink.discarded.get(), "queued audio was discarded by a caller cancel")
    }

    @Test
    fun `cancelling the caller mid-reply synthesizes nothing more and finishes the chunk in flight`() = runBlocking {
        val sink = FakeSink()
        val enginePublished = CompletableDeferred<FakeEngine>()
        val controller = controller(sink).apply {
            phonemizerFactory = { LongPhonemizer() }
            engineFactory = { phonemizer ->
                FakeEngine(phonemizer, modelsDir).also {
                    it.blockFromCall = 2
                    engines += it
                    enginePublished.complete(it)
                }
            }
        }
        val caller = launch(Dispatchers.Default) { controller.speak(VoiceSpeakRequest(text = "One. Two. Three. Four.")) }
        val engine = withTimeout(5_000) { enginePublished.await() }
        assertTrue(engine.blockEntered.await(5, TimeUnit.SECONDS), "the reply's first chunk did not reach synthesis")

        caller.cancel()
        engine.blockRelease.countDown()
        caller.join()

        assertTrue(engine.blockReturned.await(5, TimeUnit.SECONDS), "the chunk in flight did not finish")
        assertFalse(controller.wedged.value, "the chunk in flight must not mark the engine wedged")
        // Let the producer run on after the in-flight chunk returns; a further synthesis would show up here.
        delay(300)
        // Call 1 is the prime, call 2 the chunk in flight at the cancel: nothing after it is synthesized.
        assertEquals(2, engine.synthesisCalls.get())
        assertTrue(sink.writes.get() <= 1, "more audio was queued than the chunk in flight")
    }

    @Test
    fun `the audio focus request result is logged when playback starts`() = runBlocking {
        val sink = FakeSink()
        val controller = controller(sink)
        val session = controller.openStreamingSession(VoiceSpeakRequest(text = "Hello there."))
        session.append("Hello there.", isFinal = false)
        assertTrue(sink.opened.await(5, TimeUnit.SECONDS), "playback did not start")

        verify { Log.i("KernelAI", "Kokoro audio focus request: granted") }
        controller.stop()
    }

    @Test
    fun `refused audio focus plays nothing, logs a warning and ends the reply with SpeakingStopped (#2372)`() =
        runBlocking {
            every { audioManager.requestAudioFocus(any<AudioFocusRequest>()) } returns AudioManager.AUDIOFOCUS_REQUEST_FAILED
            val sink = FakeSink()
            val controller = controller(sink)
            val events = Channel<VoiceOutputEvent>(Channel.UNLIMITED)
            val collector = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { controller.events.collect { events.send(it) } }
    
            val session = controller.openStreamingSession(VoiceSpeakRequest(text = "Hello there."))
            session.append("Hello there.", isFinal = true)

            assertEquals(VoiceOutputEvent.SpeakingRefused, withTimeout(5_000) { events.receive() })
            assertEquals(VoiceOutputEvent.SpeakingStopped, withTimeout(5_000) { events.receive() })
            assertFalse(sink.opened.await(0, TimeUnit.SECONDS), "a refused reply must not open a track")
            assertEquals(0, sink.writes.get())
            verify { Log.w("KernelAI", "Kokoro audio focus request not granted: failed") }
            verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any()) }
            collector.cancel()
            controller.stop()
        }

    @Test
    fun `delayed audio focus is not treated as granted and plays nothing (#2372)`() = runBlocking {
        every { audioManager.requestAudioFocus(any<AudioFocusRequest>()) } returns AudioManager.AUDIOFOCUS_REQUEST_DELAYED
        val sink = FakeSink()
        val controller = controller(sink)
        val session = controller.openStreamingSession(VoiceSpeakRequest(text = "Hello there.")) as KokoroReplySession
        session.append("Hello there.", isFinal = true)
        withTimeout(5_000) { session.awaitPlayback() }

        assertEquals(1L, sink.opened.count, "a delayed grant must not open a track")
        assertEquals(0, sink.writes.get())
        verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any()) }
        controller.stop()
    }

    @Test
    fun `the caller can speak again after a refused reply (#2372)`() = runBlocking {
        every { audioManager.requestAudioFocus(any<AudioFocusRequest>()) } returnsMany listOf(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED,
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
        )
        val sink = FakeSink()
        val controller = controller(sink)
        val refused = controller.openStreamingSession(VoiceSpeakRequest(text = "Refused reply.")) as KokoroReplySession
        refused.append("Refused reply.", isFinal = true)
        withTimeout(5_000) { refused.awaitPlayback() }
        assertEquals(1L, sink.opened.count)

        val granted = controller.openStreamingSession(VoiceSpeakRequest(text = "Granted reply."))
        granted.append("Granted reply.", isFinal = false)
        assertTrue(sink.opened.await(5, TimeUnit.SECONDS), "a later reply with focus granted must play")
        controller.stop()
    }

    private companion object {
        const val GIB = 1024L * 1024 * 1024
    }
}
