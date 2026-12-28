package com.kernel.ai.core.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.util.Log
import com.kernel.ai.core.voice.kokoro.KokoroVoiceOutputController
import io.mockk.Runs
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * The `streamEnd` line (#2262) that [SherpaOnnxVoiceOutputController] logs when a streamed reply ends. Drives the real
 * streaming path with a fake Sherpa engine and a stubbed AudioTrack write, and reads the logged counts and labels.
 */
class SherpaOnnxStreamEndTest {
    private val logLines = LinkedBlockingQueue<String>()
    private lateinit var audioManager: AudioManager

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.i(any<String>(), any<String>()) } answers {
            logLines.put(secondArg())
            0
        }
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { Log.isLoggable(any<String>(), any()) } returns false
        // Playback is stubbed: each chunk "plays" at once, so the reply's counts depend only on the controller.
        mockkStatic("com.kernel.ai.core.voice.AudioTrackVoicePlaybackKt")
        every { playVoicePcmOnAudioTrack(any(), any(), any(), any(), any(), any(), any()) } just Runs
    }

    @AfterEach
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun `received equals played when a reply has a pause`() = runBlocking {
        val controller = newController()
        val session = controller.openStreamingSession(VoiceSpeakRequest(text = "unused"))
        session.append("The first sentence.", isFinal = false)
        session.appendPause(1L)
        session.append("The second sentence.", isFinal = true)

        val end = awaitStreamEnd()

        assertTrue(end.contains(" received=2 played=2 "), end)
    }

    @Test
    fun `stream cancelled during a pause is labelled cancelled`() = runBlocking {
        val controller = newController()
        val firstChunkPlayed = CompletableDeferred<Unit>()
        every { playVoicePcmOnAudioTrack(any(), any(), any(), any(), any(), any(), any()) } answers {
            firstChunkPlayed.complete(Unit)
        }
        val session = controller.openStreamingSession(VoiceSpeakRequest(text = "unused"))
        session.append("The first sentence.", isFinal = false)
        // A 60 s pause parks playback in delay(); stop() then cancels it mid-suspension.
        session.appendPause(60_000L)
        withTimeout(5_000) { firstChunkPlayed.await() }
        // Let playback reach the pause delay before stop(); otherwise it is labelled "stopped" at the loop check.
        delay(500)

        controller.stop()
        val end = awaitStreamEnd()

        assertTrue(end.contains(" playEnd=cancelled "), end)
    }

    @Test
    fun `a native chunk that never returns ends streamed speech within its budget and releases audio focus`() = runBlocking {
        val release = CountDownLatch(1)
        try {
            val controller = newController(FakeOfflineTts { call -> if (call == 2) release.await() })
            controller.synthesisBudgetMs = { 300L }
            val started = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                controller.events.collect { event ->
                    when (event) {
                        is VoiceOutputEvent.SpeakingStarted -> started.complete(Unit)
                        VoiceOutputEvent.SpeakingStopped -> stopped.complete(Unit)
                        else -> Unit
                    }
                }
            }
            val session = controller.openStreamingSession(VoiceSpeakRequest(text = "unused"))
            session.append("The first sentence.", isFinal = false)
            session.append("The second sentence.", isFinal = true)

            withTimeout(5_000) { started.await() }
            // Chunk 2 blocks in native code. The watchdog must end the reply, not wait for the call.
            withTimeout(10_000) { stopped.await() }
            verify(atLeast = 1) { audioManager.abandonAudioFocusRequest(any()) }
            val end = awaitStreamEnd()
            assertTrue(end.contains(" synthEnd=failed "), end)
            collector.cancel()
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `stop during a native chunk ends the reply without counting a failed synthesis`() = runBlocking {
        val release = CountDownLatch(1)
        try {
            val controller = newController(FakeOfflineTts { call -> if (call == 1) release.await() })
            controller.synthesisBudgetMs = { 60_000L }
            val session = controller.openStreamingSession(VoiceSpeakRequest(text = "unused"))
            session.append("The first sentence.", isFinal = true)
            // Let the first chunk reach the blocked native call before stop() cancels it.
            delay(500)

            controller.stop()
            val end = awaitStreamEnd()

            assertTrue(end.contains(" synthesisFailed=false "), end)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `a reply that starts while a timed-out call still runs gets Unavailable, and Sherpa answers once the call returns`() = runBlocking {
        val tts = FakeOfflineTts { call -> if (call == 1) Thread.sleep(800L) }
        val controller = newController(tts)
        controller.synthesisBudgetMs = { 300L }

        val first = controller.openStreamingSession(VoiceSpeakRequest(text = "unused"))
        first.append("The first sentence.", isFinal = true)
        assertTrue(awaitStreamEnd().contains(" synthEnd=failed "))

        // The first call is still running and inside its stuck deadline: this reply goes to the fallback, not a second call.
        val second = controller.openStreamingSession(VoiceSpeakRequest(text = "unused"))
        assertTrue(second.append("The second sentence.", isFinal = true) is VoiceOutputResult.Unavailable)
        assertTrue(controller.getField("wedged") == false)
        assertTrue(tts.callCount == 1, "calls=${tts.callCount}")

        // Once the call returns, the next reply uses Sherpa again on the same instance.
        delay(1_000L)
        val third = controller.openStreamingSession(VoiceSpeakRequest(text = "unused"))
        third.append("The third sentence.", isFinal = true)
        val end = awaitStreamEnd()

        assertTrue(end.contains(" synthEnd=final "), end)
        assertTrue(tts.callCount == 2, "calls=${tts.callCount}")
        assertTrue(controller.getField("wedged") == false)
    }

    @Test
    fun `a call that outlives its budget but not twice it does not turn Sherpa off`() = runBlocking {
        val release = CountDownLatch(1)
        try {
            val tts = FakeOfflineTts { call -> if (call == 1) release.await() }
            val controller = newController(tts)
            controller.synthesisBudgetMs = { 400L }
            // A long chunk: its cap equals its budget. The stuck deadline is still twice the budget (#2330 review M-1).
            controller.synthesisCapMs = 400L

            val first = controller.openStreamingSession(VoiceSpeakRequest(text = "unused"))
            first.append("The first sentence.", isFinal = true)
            assertTrue(awaitStreamEnd().contains(" synthEnd=failed "))

            // 600 ms from the call's start: past the cap, short of the stuck deadline at 800 ms.
            delay(200L)
            val second = controller.openStreamingSession(VoiceSpeakRequest(text = "unused"))
            assertTrue(second.append("The second sentence.", isFinal = true) is VoiceOutputResult.Unavailable)
            assertTrue(controller.getField("wedged") == false)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `a native call still running past its stuck deadline leaves Sherpa off for the session`() = runBlocking {
        val release = CountDownLatch(1)
        try {
            val tts = FakeOfflineTts { call -> if (call == 1) release.await() }
            val controller = newController(tts)
            controller.synthesisBudgetMs = { 300L }
            // Stuck deadline = max(cap, 2 × budget) = 600 ms from the call's start.
            controller.synthesisCapMs = 600L
            val startedNs = System.nanoTime()

            val first = controller.openStreamingSession(VoiceSpeakRequest(text = "unused"))
            first.append("The first sentence.", isFinal = true)
            assertTrue(awaitStreamEnd().contains(" synthEnd=failed "))

            val second = controller.openStreamingSession(VoiceSpeakRequest(text = "unused"))
            assertTrue(second.append("The second sentence.", isFinal = true) is VoiceOutputResult.Unavailable)
            assertTrue(controller.getField("wedged") == false)

            // Past the stuck deadline the call still runs: the next reply marks Sherpa off for the session.
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
            delay((700L - elapsedMs).coerceAtLeast(0L))
            val third = controller.openStreamingSession(VoiceSpeakRequest(text = "unused"))
            assertTrue(third.append("The third sentence.", isFinal = true) is VoiceOutputResult.Unavailable)
            assertTrue(controller.getField("wedged") == true)
            assertTrue(tts.callCount == 1, "calls=${tts.callCount}")
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `warm-up during a live reply whose next chunk is synthesising reports Sherpa usable`() = runBlocking {
        val release = CountDownLatch(1)
        try {
            val tts = FakeOfflineTts { call -> if (call == 2) release.await() }
            val controller = newController(tts)
            controller.synthesisBudgetMs = { 60_000L }
            val session = controller.openStreamingSession(VoiceSpeakRequest(text = "unused"))
            session.append("The first sentence.", isFinal = false)
            session.append("The second sentence.", isFinal = true)
            awaitCallCount(tts, 2)

            // Chunk 2 is in native code. A warm-up must not refuse: Fallback's warm-up would then stop this reply (#2330).
            assertEquals(VoiceOutputResult.Spoken, controller.warmUp())
            release.countDown()

            assertTrue(awaitStreamEnd().contains(" playedToEnd=true"))
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `Fallback warm-up leaves a Sherpa reply playing while its next chunk synthesises`() = runBlocking {
        val release = CountDownLatch(1)
        val androidTts = mockk<AndroidTextToSpeechController>(relaxed = true)
        try {
            val tts = FakeOfflineTts { call -> if (call == 2) release.await() }
            val sherpa = newController(tts)
            sherpa.synthesisBudgetMs = { 60_000L }
            val fallback = fallbackOver(sherpa, androidTts)
            val session = fallback.openStreamingSession(VoiceSpeakRequest(text = "unused"))
            session.append("The first sentence.", isFinal = false)
            session.append("The second sentence.", isFinal = true)
            awaitCallCount(tts, 2)

            // The ViewModel's warm-up runs mid-reply (chat opened, quick action hand-off). It must not switch to Android TTS.
            fallback.warmUp()
            release.countDown()

            assertTrue(awaitStreamEnd().contains(" playedToEnd=true"))
            coVerify(exactly = 0) { androidTts.warmUp() }
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `warm-up through Fallback mid-reply, with the selected voice differing, does not cut the playing reply`() = runBlocking {
        val release = CountDownLatch(1)
        val androidTts = mockk<AndroidTextToSpeechController>(relaxed = true)
        try {
            val tts = FakeOfflineTts { call -> if (call == 2) release.await() }
            val sherpa = newController(tts, selected = SherpaPiperVoice.entries.last())
            sherpa.synthesisBudgetMs = { 60_000L }
            val fallback = fallbackOver(sherpa, androidTts)
            val session = fallback.openStreamingSession(VoiceSpeakRequest(text = "unused"))
            session.append("The first sentence.", isFinal = false)
            session.append("The second sentence.", isFinal = true)
            awaitCallCount(tts, 2)

            // Chunk 2 is in native code and the reply is still playing. Warm-up must keep the reply's engine and voice.
            fallback.warmUp()
            release.countDown()

            val line = awaitStreamEnd()
            assertTrue(line.contains(" played=2 "))
            assertTrue(line.contains(" playedToEnd=true"))
            assertSame(tts, sherpa.getField("ttsInstance"))
            coVerify(exactly = 0) { androidTts.warmUp() }
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `a new Sherpa reply that finds an earlier call still running goes to Android TTS`() = runBlocking {
        val release = CountDownLatch(1)
        val androidTts = mockk<AndroidTextToSpeechController>(relaxed = true)
        try {
            val tts = FakeOfflineTts { call -> if (call == 2) release.await() }
            val sherpa = newController(tts)
            sherpa.synthesisBudgetMs = { 60_000L }
            val fallback = fallbackOver(sherpa, androidTts)
            val first = fallback.openStreamingSession(VoiceSpeakRequest(text = "unused"))
            first.append("The first sentence.", isFinal = false)
            first.append("The second sentence.", isFinal = true)
            awaitCallCount(tts, 2)

            fallback.openStreamingSession(VoiceSpeakRequest(text = "next reply"))

            coVerify(exactly = 1) { androidTts.openStreamingSession(any()) }
            assertTrue(tts.maxConcurrentCalls.get() == 1, "concurrent=${tts.maxConcurrentCalls.get()}")
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `a warm-up while an Android-routed reply plays after a stop does not stop it`() = runBlocking {
        val release = CountDownLatch(1)
        val androidTts = mockk<AndroidTextToSpeechController>(relaxed = true)
        try {
            val tts = FakeOfflineTts { call -> if (call == 2) release.await() }
            val sherpa = newController(tts)
            sherpa.synthesisBudgetMs = { 60_000L }
            val fallback = fallbackOver(sherpa, androidTts)
            val first = fallback.openStreamingSession(VoiceSpeakRequest(text = "unused"))
            first.append("The first sentence.", isFinal = false)
            first.append("The second sentence.", isFinal = true)
            awaitCallCount(tts, 2)
            fallback.stop()

            // The blocked native call is still running, so the next reply is spoken by Android TTS.
            fallback.openStreamingSession(VoiceSpeakRequest(text = "next reply"))
            coVerify(exactly = 1) { androidTts.openStreamingSession(any()) }
            clearMocks(androidTts, answers = false)

            // A ViewModel warm-up while that reply plays must not switch engines and stop it (L-D).
            fallback.warmUp()

            verify(exactly = 0) { androidTts.stop() }
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `a reply after a stop never starts a second native call while the first still runs`() = runBlocking {
        val release = CountDownLatch(1)
        try {
            val tts = FakeOfflineTts { call -> if (call == 1) release.await() }
            val controller = newController(tts)
            val session = controller.openStreamingSession(VoiceSpeakRequest(text = "unused"))
            session.append("The first sentence.", isFinal = true)
            delay(300L)
            assertTrue(tts.callCount == 1, "calls=${tts.callCount}")

            // The stopped call is still in native code: a non-streaming reply must not run beside it.
            controller.stop()
            val reply = withTimeout(5_000) { controller.speak(VoiceSpeakRequest(text = "reply")) }

            assertTrue(reply is VoiceOutputResult.Unavailable, "reply=$reply")
            assertTrue(tts.maxConcurrentCalls.get() == 1, "concurrent=${tts.maxConcurrentCalls.get()}")
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `a stop claimed for a superseded reply is not delivered after the next reply starts`() = runBlocking {
        val controller = newController()
        val events = Collections.synchronizedList(mutableListOf<String>())
        val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            controller.events.collect { events += label(it) }
        }
        // Reply A decides its stop, then stalls before emitting it. Reply B starts in that window (#2326).
        val aDecidedStop = CompletableDeferred<Unit>()
        val releaseAStop = CountDownLatch(1)
        val firstStop = AtomicBoolean(true)
        mockkObject(VoiceOutputTrace)
        every { VoiceOutputTrace.logSpeakingStopped("sherpa") } answers {
            if (firstStop.getAndSet(false)) {
                aDecidedStop.complete(Unit)
                releaseAStop.await(5, TimeUnit.SECONDS)
            }
            Unit
        }
        val replyA = async(Dispatchers.IO) { controller.speak(VoiceSpeakRequest(text = "reply A")) }
        withTimeout(5_000) { aDecidedStop.await() }

        assertEquals(VoiceOutputResult.Spoken, controller.speak(VoiceSpeakRequest(text = "reply B")))
        releaseAStop.countDown()
        assertEquals(VoiceOutputResult.Spoken, withTimeout(5_000) { replyA.await() })
        collector.cancel()

        assertEquals(listOf("started:reply A", "stopped", "started:reply B", "stopped"), events.toList())
    }

    @Test
    fun `a collector that stops the reply from inside delivery neither deadlocks nor reorders events`() = runBlocking {
        val controller = newController()
        val events = Collections.synchronizedList(mutableListOf<String>())
        val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            controller.events.collect { event ->
                events += label(event)
                if (event is VoiceOutputEvent.SpeakingStarted) controller.stop()
            }
        }

        assertEquals(VoiceOutputResult.Spoken, withTimeout(5_000) { controller.speak(VoiceSpeakRequest(text = "reply")) })
        collector.cancel()

        assertEquals(listOf("started:reply", "stopped"), events.toList())
    }

    /** F2: warm-up must not switch the voice in use to the selected one; a switch would replace the engine. */
    @Test
    fun `warm-up keeps the voice in use when the selected voice differs`() = runBlocking {
        val tts = FakeOfflineTts()
        val controller = newController(tts = tts, selected = SherpaPiperVoice.entries.last())

        controller.warmUp()

        assertSame(tts, controller.getField("ttsInstance"))
        assertEquals(SherpaPiperVoice.entries.first(), controller.getField("initializedVoice"))
    }

    /** Fallback over the real Sherpa controller, with Sherpa selected and the other engines inert. */
    private fun fallbackOver(
        sherpa: SherpaOnnxVoiceOutputController,
        androidTts: AndroidTextToSpeechController,
    ): FallbackVoiceOutputController {
        val prefs = mockk<VoiceOutputPreferences>()
        every { prefs.selectedEngine } returns flowOf(VoiceOutputEngine.SherpaExperimental)
        val inflect = mockk<InflectMicroVoiceOutputController>(relaxed = true)
        val kokoro = mockk<KokoroVoiceOutputController>(relaxed = true)
        every { androidTts.events } returns emptyFlow()
        every { inflect.events } returns emptyFlow()
        every { kokoro.events } returns emptyFlow()
        return FallbackVoiceOutputController(prefs, sherpa, inflect, androidTts, kokoro)
    }

    private suspend fun awaitCallCount(tts: FakeOfflineTts, count: Int) {
        withTimeout(5_000) { while (tts.callCount < count) delay(10L) }
    }

    private fun label(event: VoiceOutputEvent): String = when (event) {
        is VoiceOutputEvent.SpeakingStarted -> "started:${event.text}"
        VoiceOutputEvent.SpeakingStopped -> "stopped"
        VoiceOutputEvent.KokoroMemoryFallback -> "kokoro-memory-fallback"
        VoiceOutputEvent.SpeakingRefused -> "refused"
    }

    private fun awaitStreamEnd(): String {
        while (true) {
            val line = logLines.poll(5, TimeUnit.SECONDS) ?: error("no streamEnd line within 5 s")
            if (line.startsWith("streamEnd")) return line
        }
    }

    @Test
    fun `refused audio focus plays no chunk and ends a streamed reply with SpeakingStopped only (#2372)`() = runBlocking {
        val controller = newController()
        every { audioManager.requestAudioFocus(any<AudioFocusRequest>()) } returns AudioManager.AUDIOFOCUS_REQUEST_FAILED
        val events = Channel<VoiceOutputEvent>(Channel.UNLIMITED)
        val collector = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { controller.events.collect { events.send(it) } }
        val session = controller.openStreamingSession(VoiceSpeakRequest(text = "unused"))
        session.append("The first sentence.", isFinal = false)
        session.append("The second sentence.", isFinal = true)

        assertEquals(VoiceOutputEvent.SpeakingRefused, withTimeout(5_000) { events.receive() })
            assertEquals(VoiceOutputEvent.SpeakingStopped, withTimeout(5_000) { events.receive() })
        assertTrue(events.tryReceive().isFailure, "a refused reply must not report anything else")
        verify(exactly = 0) { playVoicePcmOnAudioTrack(any(), any(), any(), any(), any(), any(), any()) }
        verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any()) }
        collector.cancel()
        controller.stop()
    }

    @Test
    fun `refused audio focus plays nothing on a non-streamed reply and speak still returns (#2372)`() = runBlocking {
        val controller = newController()
        every { audioManager.requestAudioFocus(any<AudioFocusRequest>()) } returns AudioManager.AUDIOFOCUS_REQUEST_FAILED
        val events = Channel<VoiceOutputEvent>(Channel.UNLIMITED)
        val collector = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { controller.events.collect { events.send(it) } }

        val result = withTimeout(5_000) { controller.speak(VoiceSpeakRequest(text = "The reply.")) }

        assertEquals(VoiceOutputResult.Spoken, result)
        assertEquals(VoiceOutputEvent.SpeakingRefused, withTimeout(5_000) { events.receive() })
            assertEquals(VoiceOutputEvent.SpeakingStopped, withTimeout(5_000) { events.receive() })
        verify(exactly = 0) { playVoicePcmOnAudioTrack(any(), any(), any(), any(), any(), any(), any()) }
        verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any()) }
        collector.cancel()
        controller.stop()
    }

    @Test
    fun `delayed audio focus is not treated as granted and plays nothing (#2372)`() = runBlocking {
        val controller = newController()
        every { audioManager.requestAudioFocus(any<AudioFocusRequest>()) } returns AudioManager.AUDIOFOCUS_REQUEST_DELAYED

        withTimeout(5_000) { controller.speak(VoiceSpeakRequest(text = "The reply.")) }

        verify(exactly = 0) { playVoicePcmOnAudioTrack(any(), any(), any(), any(), any(), any(), any()) }
        verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any()) }
        controller.stop()
    }

    @Test
    fun `granted audio focus plays a non-streamed reply and releases its focus (#2372)`() = runBlocking {
        val controller = newController()

        withTimeout(5_000) { controller.speak(VoiceSpeakRequest(text = "The reply.")) }

        verify(exactly = 1) { playVoicePcmOnAudioTrack(any(), any(), any(), any(), any(), any(), any()) }
        verify(atLeast = 1) { audioManager.abandonAudioFocusRequest(any()) }
    }

    @Test
    fun `the caller can speak again after a refused reply (#2372)`() = runBlocking {
        val controller = newController()
        every { audioManager.requestAudioFocus(any<AudioFocusRequest>()) } returnsMany listOf(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED,
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
        )

        withTimeout(5_000) { controller.speak(VoiceSpeakRequest(text = "The refused reply.")) }
        withTimeout(5_000) { controller.speak(VoiceSpeakRequest(text = "The granted reply.")) }

        verify(exactly = 1) { playVoicePcmOnAudioTrack(any(), any(), any(), any(), any(), any(), any()) }
    }

    private fun newController(
        tts: FakeOfflineTts = FakeOfflineTts(),
        selected: SherpaPiperVoice = SherpaPiperVoice.entries.first(),
    ): SherpaOnnxVoiceOutputController {
        val context = mockk<Context>(relaxed = true)
        // No lexicon asset: PronunciationLexicon falls back to an empty table, as on a missing asset.
        every { context.assets } throws IOException("no assets in unit tests")
        stubAudioFramework(context)

        val voice = SherpaPiperVoice.entries.first()
        val prefs = mockk<VoiceOutputPreferences>()
        every { prefs.sherpaSpeed } returns flowOf(0.85f)
        every { prefs.voicePitch } returns flowOf(1f)
        every { prefs.voiceGain } returns flowOf(1f)
        every { prefs.activeSpeakerId } returns flowOf(0)
        every { prefs.verboseLogging } returns flowOf(false)
        every { prefs.selectedSherpaVoice } returns flowOf(selected)

        val gate = mockk<SherpaSpeedGate>()
        coEvery { gate.voiceForSpeech() } returns voice
        coEvery { gate.measureIfUndecided(any(), any()) } returns null
        val inference = mockk<com.kernel.ai.core.inference.InferenceEngine>()
        every { inference.isGenerating } returns kotlinx.coroutines.flow.MutableStateFlow(false)
        every { inference.isReady } returns kotlinx.coroutines.flow.MutableStateFlow(true)
        val controller = SherpaOnnxVoiceOutputController(context, prefs, gate, inference)
        // Skip engine loading: mark the voice as initialised with a fake engine, so openStreamingSession
        // reaches the streaming worker.
        val initAvailable = controller.javaClass.declaredClasses
            .first { it.simpleName == "InitState" }
            .enumConstants!!
            .first { (it as Enum<*>).name == "AVAILABLE" }
        controller.setField("initState", initAvailable)
        controller.setField("initializedVoice", voice)
        controller.setField("ttsInstance", tts)
        controller.setField(
            "generateMethod",
            FakeOfflineTts::class.java.getMethod("generate", String::class.java, Int::class.javaPrimitiveType, Float::class.javaPrimitiveType),
        )
        return controller
    }

    private fun stubAudioFramework(context: Context) {
        audioManager = mockk<AudioManager>(relaxed = true)
        every { context.getSystemService(Context.AUDIO_SERVICE) } returns audioManager
        every { audioManager.requestAudioFocus(any()) } returns AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        val audioAttributes = mockk<AudioAttributes>(relaxed = true)
        val attributesBuilder = mockk<AudioAttributes.Builder>()
        every { attributesBuilder.setUsage(any()) } returns attributesBuilder
        every { attributesBuilder.setContentType(any()) } returns attributesBuilder
        every { attributesBuilder.build() } returns audioAttributes
        mockkConstructor(AudioAttributes.Builder::class)
        every { anyConstructed<AudioAttributes.Builder>().setUsage(any()) } returns attributesBuilder
        every { anyConstructed<AudioAttributes.Builder>().setContentType(any()) } returns attributesBuilder

        val focusRequest = mockk<AudioFocusRequest>(relaxed = true)
        val focusBuilder = mockk<AudioFocusRequest.Builder>()
        every { focusBuilder.setAudioAttributes(any()) } returns focusBuilder
        every { focusBuilder.setAcceptsDelayedFocusGain(any()) } returns focusBuilder
        every { focusBuilder.setWillPauseWhenDucked(any()) } returns focusBuilder
        every { focusBuilder.setOnAudioFocusChangeListener(any()) } returns focusBuilder
        every { focusBuilder.build() } returns focusRequest
        mockkConstructor(AudioFocusRequest.Builder::class)
        every { anyConstructed<AudioFocusRequest.Builder>().setAudioAttributes(any()) } returns focusBuilder
    }

    private fun Any.setField(name: String, value: Any?) {
        javaClass.getDeclaredField(name).apply { isAccessible = true }.set(this, value)
    }

    private fun Any.getField(name: String): Any? =
        javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)
}

/**
 * Stands in for Sherpa's `OfflineTts`: `generate` returns a short silent clip. [beforeCall] runs first with the 1-based
 * call number, on the native thread, so a test can make a call slow or stuck.
 */
internal class FakeOfflineTts(
    private val beforeCall: (callNumber: Int) -> Unit = {},
) {
    private val calls = AtomicInteger()
    private val inNative = AtomicInteger()

    val callCount: Int get() = calls.get()

    /** Most calls seen inside `generate` at once; one engine instance must never run two calls together (#2330). */
    val maxConcurrentCalls = AtomicInteger()

    fun generate(text: String, sid: Int, speed: Float): FakeGeneratedAudio {
        val call = calls.incrementAndGet()
        maxConcurrentCalls.accumulateAndGet(inNative.incrementAndGet(), ::maxOf)
        try {
            beforeCall(call)
        } finally {
            inNative.decrementAndGet()
        }
        return FakeGeneratedAudio(FloatArray(1_600) { 0.1f }, sampleRate = 16_000)
    }
}

/** Stands in for Sherpa's `GeneratedAudio`, read through the controller's reflection helpers. */
internal class FakeGeneratedAudio(val samples: FloatArray, val sampleRate: Int)
