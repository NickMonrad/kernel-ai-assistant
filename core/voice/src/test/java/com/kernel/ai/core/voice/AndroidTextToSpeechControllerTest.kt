package com.kernel.ai.core.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.slot
import io.mockk.unmockkConstructor
import io.mockk.verify
import java.lang.management.ManagementFactory
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Focused tests for #1463: Android TTS recovery when the configured default engine is
 * stale/unavailable. The real [TextToSpeech] constructor is replaced with the controller's
 * local seam ([TextToSpeechFactory]); the fake instances control init statuses and report
 * installed engines from [TextToSpeech.getEngines], so discovery is fully controlled.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AndroidTextToSpeechControllerTest {

    private val dispatcher = StandardTestDispatcher()
    private val context = mockk<Context>(relaxed = true)
    private lateinit var audioManager: AudioManager

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        stubFrameworkBuilders()
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkConstructor(AudioFocusRequest.Builder::class)
        unmockkConstructor(AudioAttributes.Builder::class)
    }

    /**
     * Fires the init listener synchronously so tests control per-attempt init status.
     * [installedEngines] controls what the created instance reports from
     * [TextToSpeech.getEngines] — the discovery source for the recovery path.
     */
    private class FakeTtsFactory(
        private val initStatuses: List<Int> = listOf(TextToSpeech.SUCCESS),
        private val defaultEnginePackage: String? = null,
        private val installedEngines: List<TextToSpeech.EngineInfo> = emptyList(),
        private val languageStatuses: Map<Locale, Int> = emptyMap(),
        private val speakResults: List<Int> = listOf(0),
        private val languageStatus: ((engineIndex: Int, locale: Locale) -> Int?)? = null,
        private val engineBound: (engineIndex: Int) -> Boolean = { true },
        private val deferInit: Boolean = false,
    ) : TextToSpeechFactory {
        val created = mutableListOf<TextToSpeech>()
        val packages = mutableListOf<String?>()
        val pendingInits = mutableListOf<() -> Unit>()

        override fun create(listener: TextToSpeech.OnInitListener, enginePackage: String?): TextToSpeech {
            val engineIndex = created.size
            val engine = mockk<TextToSpeech>(relaxed = true)
            if (defaultEnginePackage != null) {
                every { engine.defaultEngine } returns defaultEnginePackage
            }
            every { engine.engines } returns installedEngines
            if (engineBound(engineIndex)) {
                every { engine.voices } returns emptySet()
            } else {
                every { engine.voices } returns null
            }
            every { engine.isLanguageAvailable(any()) } answers {
                languageStatus?.invoke(engineIndex, args[0] as Locale)
                    ?: languageStatuses[args[0] as Locale]
                    ?: TextToSpeech.LANG_AVAILABLE
            }
            val result = speakResults.getOrElse(engineIndex) { speakResults.last() }
            every { engine.speak(any(), any(), any(), any()) } returns result
            created += engine
            packages += enginePackage
            // repeat the last configured status for any additional attempts
            val status = initStatuses.getOrElse(created.size - 1) { initStatuses.last() }
            val fireInit = { listener.onInit(status) }
            if (deferInit) pendingInits += fireInit else fireInit()
            return engine
        }

        /** Fires the init callbacks held back by [deferInit], so a warm-up can finish while the test is suspended. */
        fun completeInit() {
            val held = pendingInits.toList()
            pendingInits.clear()
            held.forEach { it() }
        }
    }

    private fun engineInfo(name: String): TextToSpeech.EngineInfo =
        TextToSpeech.EngineInfo().apply { this.name = name }

    private fun buildController(
        factory: FakeTtsFactory = FakeTtsFactory(),
    ): Pair<AndroidTextToSpeechController, FakeTtsFactory> {
        val controller = AndroidTextToSpeechController(context, factory)
        return controller to factory
    }

    /**
     * Real Android fluent builders (AudioAttributes.Builder, AudioFocusRequest.Builder)
     * return null from every method under the JVM unit-test stub, so their fluent chains
     * would NPE. Intercept construction and route each chain onto a fully stubbed builder
     * mock instead.
     */
    private fun stubFrameworkBuilders() {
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
        every { anyConstructed<AudioFocusRequest.Builder>().setAcceptsDelayedFocusGain(any()) } returns focusBuilder
        every { anyConstructed<AudioFocusRequest.Builder>().setWillPauseWhenDucked(any()) } returns focusBuilder
        every { anyConstructed<AudioFocusRequest.Builder>().setOnAudioFocusChangeListener(any()) } returns focusBuilder
    }

    @Test
    fun `valid default engine initialises without discovery or explicit-engine retry`() =
        runTest(dispatcher) {
            val (controller, factory) = buildController()

            val result = controller.warmUp()

            assertEquals(VoiceOutputResult.Spoken, result)
            // normal default-engine constructor only; no engine discovery, no retry
            assertEquals(1, factory.created.size)
            assertNull(factory.packages[0])
            verify(exactly = 0) { factory.created[0].getEngines() }
            verify(exactly = 0) { factory.created[0].shutdown() }
        }

    @Test
    fun `stale default engine shuts down failed instance then retries installed engine`() =
        runTest(dispatcher) {
            val (controller, factory) = buildController(
                factory = FakeTtsFactory(
                    initStatuses = listOf(TextToSpeech.ERROR, TextToSpeech.SUCCESS),
                    installedEngines = listOf(engineInfo("com.google.android.tts")),
                ),
            )

            val result = controller.warmUp()

            assertEquals(VoiceOutputResult.Spoken, result)
            // default attempt (null package) failed, discovery ran, then one explicit retry
            assertEquals(2, factory.created.size)
            assertEquals(listOf(null, "com.google.android.tts"), factory.packages)
            verify { factory.created[0].getEngines() }
            verify { factory.created[0].shutdown() }
            verify(exactly = 0) { factory.created[1].shutdown() }
        }

    @Test
    fun `recovery skips the failed default package when it is still listed as installed`() =
        runTest(dispatcher) {
            val (controller, factory) = buildController(
                factory = FakeTtsFactory(
                    initStatuses = listOf(TextToSpeech.ERROR, TextToSpeech.SUCCESS),
                    defaultEnginePackage = "com.example.broken",
                    installedEngines = listOf(
                        engineInfo("com.example.broken"),
                        engineInfo("com.google.android.tts"),
                    ),
                ),
            )

            val result = controller.warmUp()

            assertEquals(VoiceOutputResult.Spoken, result)
            assertEquals(listOf(null, "com.google.android.tts"), factory.packages)
            verify { factory.created[0].shutdown() }
        }

    @Test
    fun `warmUp after successful fallback reuses the recovered engine`() =
        runTest(dispatcher) {
            val (controller, factory) = buildController(
                factory = FakeTtsFactory(
                    initStatuses = listOf(TextToSpeech.ERROR, TextToSpeech.SUCCESS),
                    installedEngines = listOf(engineInfo("com.google.android.tts")),
                ),
            )

            val first = controller.warmUp()
            val second = controller.warmUp()

            assertEquals(VoiceOutputResult.Spoken, first)
            assertEquals(VoiceOutputResult.Spoken, second)
            // default attempt + one recovery retry, and no recreation on the second warmUp
            assertEquals(2, factory.created.size)
            verify(exactly = 1) { factory.created[0].getEngines() }
            verify(exactly = 0) { factory.created[1].shutdown() }
        }

    @Test
    fun `no usable engine returns Unavailable and leaves clean state for later retry`() =
        runTest(dispatcher) {
            val (controller, factory) = buildController(
                factory = FakeTtsFactory(
                    initStatuses = listOf(TextToSpeech.ERROR, TextToSpeech.ERROR),
                    installedEngines = listOf(engineInfo("com.google.android.tts")),
                ),
            )

            val first = controller.warmUp()
            val second = controller.warmUp()

            assertTrue(first is VoiceOutputResult.Unavailable)
            assertTrue(second is VoiceOutputResult.Unavailable)
            // the second warmUp re-attempts from scratch (default + recovery): no stale
            // instance is reused and no unresolved init deferred blocks a later caller
            assertEquals(4, factory.created.size)
            factory.created.forEach { verify { it.shutdown() } }
        }

    @Test
    fun `no installed engines means no retry attempt`() = runTest(dispatcher) {
        val (controller, factory) = buildController(
            factory = FakeTtsFactory(initStatuses = listOf(TextToSpeech.ERROR)),
        )

        val result = controller.warmUp()

        assertTrue(result is VoiceOutputResult.Unavailable)
        // discovery ran (getEngines on the failed default instance) but found nothing
        assertEquals(1, factory.created.size)
        verify { factory.created[0].getEngines() }
        verify { factory.created[0].shutdown() }
    }

    @Test
    fun `built-in voice speaks the respelling but the written text is kept (#2274)`() = runTest(dispatcher) {
        PronunciationLexicon.install(
            listOf(PronunciationLexicon.Entry("Kia ora", "Kee-ora", verify = false, engine = PronunciationLexicon.Engine.ANDROID)),
        )
        try {
            val (controller, factory) = buildController(
                factory = FakeTtsFactory(
                    initStatuses = listOf(TextToSpeech.SUCCESS),
                    installedEngines = listOf(engineInfo("com.google.android.tts")),
                ),
            )

            val result = controller.speak(VoiceSpeakRequest(text = "Kia ora", locale = Locale.US))

            assertEquals(VoiceOutputResult.Spoken, result)
            verify { factory.created.single().speak("Kee-ora", TextToSpeech.QUEUE_FLUSH, any(), any()) }
        } finally {
            PronunciationLexicon.install(emptyList())
        }
    }

    @Test
    fun `speak uses the recovered engine after fallback`() = runTest(dispatcher) {
        val (controller, factory) = buildController(
            factory = FakeTtsFactory(
                initStatuses = listOf(TextToSpeech.ERROR, TextToSpeech.SUCCESS),
                installedEngines = listOf(engineInfo("com.google.android.tts")),
            ),
        )

        val result = controller.speak(VoiceSpeakRequest(text = "hello", locale = Locale.US))

        assertEquals(VoiceOutputResult.Spoken, result)
        val recovered = factory.created[1]
        verify { recovered.speak("hello", TextToSpeech.QUEUE_FLUSH, any(), any()) }
        verify(exactly = 0) { factory.created[0].speak(any(), any(), any(), any()) }
    }

    @Test
    fun `refused audio focus speaks nothing, ends the reply with SpeakingStopped and releases no focus (#2372)`() =
        runTest(dispatcher) {
            val (controller, factory) = buildController()
            every { audioManager.requestAudioFocus(any()) } returns AudioManager.AUDIOFOCUS_REQUEST_FAILED
            val events = mutableListOf<VoiceOutputEvent>()
            backgroundScope.launch { controller.events.collect { events += it } }
            runCurrent()

            val result = controller.speak(VoiceSpeakRequest(text = "hello", locale = Locale.US))
            runCurrent()

            assertEquals(VoiceOutputResult.Spoken, result)
            verify(exactly = 0) { factory.created.single().speak(any(), any(), any(), any()) }
            assertEquals(listOf<VoiceOutputEvent>(VoiceOutputEvent.SpeakingRefused, VoiceOutputEvent.SpeakingStopped), events)
            verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any()) }
        }

    @Test
    fun `delayed audio focus is not treated as granted and speaks nothing (#2372)`() = runTest(dispatcher) {
        val (controller, factory) = buildController()
        every { audioManager.requestAudioFocus(any()) } returns AudioManager.AUDIOFOCUS_REQUEST_DELAYED

        controller.speak(VoiceSpeakRequest(text = "hello", locale = Locale.US))
        runCurrent()

        verify(exactly = 0) { factory.created.single().speak(any(), any(), any(), any()) }
        verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any()) }
    }

    @Test
    fun `granted audio focus speaks the reply (#2372)`() = runTest(dispatcher) {
        val (controller, factory) = buildController()

        controller.speak(VoiceSpeakRequest(text = "hello", locale = Locale.US))
        runCurrent()

        verify(exactly = 1) { factory.created.single().speak("hello", any(), any(), any()) }
    }

    @Test
    fun `the caller can speak again after a refused reply (#2372)`() = runTest(dispatcher) {
        val (controller, factory) = buildController()
        every { audioManager.requestAudioFocus(any()) } returnsMany listOf(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED,
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
        )

        assertEquals(
            VoiceOutputResult.Spoken,
            controller.speak(VoiceSpeakRequest(text = "refused", locale = Locale.US)),
        )
        runCurrent()
        assertEquals(
            VoiceOutputResult.Spoken,
            controller.speak(VoiceSpeakRequest(text = "granted", locale = Locale.US)),
        )
        runCurrent()

        verify(exactly = 0) { factory.created.single().speak("refused", any(), any(), any()) }
        verify(exactly = 1) { factory.created.single().speak("granted", any(), any(), any()) }
    }

    @Test
    fun `streaming session uses the recovered engine after fallback`() = runTest(dispatcher) {
        val (controller, factory) = buildController(
            factory = FakeTtsFactory(
                initStatuses = listOf(TextToSpeech.ERROR, TextToSpeech.SUCCESS),
                installedEngines = listOf(engineInfo("com.google.android.tts")),
            ),
        )

        val session = controller.openStreamingSession(
            VoiceSpeakRequest(text = "", locale = Locale.US),
        )
        val result = session.append("streamed reply", isFinal = true)

        assertEquals(VoiceOutputResult.Spoken, result)
        val recovered = factory.created[1]
        verify { recovered.speak("streamed reply", TextToSpeech.QUEUE_FLUSH, any(), any()) }
        verify(exactly = 0) { factory.created[0].speak(any(), any(), any(), any()) }
    }

    @Test
    fun `stale session final append leaves the current playback timeout armed`() = runTest(dispatcher) {
        val (controller, _) = buildController()
        val events = mutableListOf<VoiceOutputEvent>()
        backgroundScope.launch { controller.events.collect { events += it } }
        runCurrent()

        val stale = controller.openStreamingSession(VoiceSpeakRequest(text = "", locale = Locale.US))
        stale.append("stale chunk", isFinal = false)
        // A newer reply supersedes the stale session; its utterance never reports completion.
        controller.speak(VoiceSpeakRequest(text = "current reply", locale = Locale.US))
        // The superseded session closes with an empty final append; it must not disarm the newer timeout.
        stale.append("", isFinal = true)

        advanceTimeBy(playbackWatchdogDelayMs("current reply".length) + 1)
        runCurrent()

        assertEquals(listOf<VoiceOutputEvent>(VoiceOutputEvent.SpeakingStopped), events)
    }

    @Test
    fun `streamed reply longer than the playback timeout is not force-stopped while callbacks arrive`() =
        runTest(dispatcher) {
            val (controller, factory) = buildController()
            val events = mutableListOf<VoiceOutputEvent>()
            backgroundScope.launch { controller.events.collect { events += it } }
            runCurrent()

            // 12 chunks at 5 s of speech each: 60 s of audio, twice PLAYBACK_TIMEOUT_MS.
            val session = controller.openStreamingSession(VoiceSpeakRequest(text = "", locale = Locale.US))
            repeat(12) { index ->
                session.append("Sentence ${index + 1} of a long streamed reply.", isFinal = index == 11)
            }
            runCurrent()

            val engine = factory.created.single()
            val listener = slot<UtteranceProgressListener>()
            verify { engine.setOnUtteranceProgressListener(capture(listener)) }
            val ids = mutableListOf<String>()
            verify(exactly = 12) { engine.speak(any(), any(), any(), capture(ids)) }
            ids.forEachIndexed { index, id ->
                advanceTimeBy(5_000)
                listener.captured.onStart(id)
                advanceTimeBy(5_000)
                listener.captured.onDone(id)
                runCurrent()
                val stops = events.count { it == VoiceOutputEvent.SpeakingStopped }
                assertEquals(if (index == ids.lastIndex) 1 else 0, stops, "SpeakingStopped count after utterance ${index + 1}")
            }
        }

    @Test
    fun `a silent engine forces SpeakingStopped exactly when its safety-net window elapses`() = runTest(dispatcher) {
        val (controller, _) = buildController()
        val events = mutableListOf<VoiceOutputEvent>()
        backgroundScope.launch { controller.events.collect { events += it } }
        runCurrent()

        controller.speak(VoiceSpeakRequest(text = "hello", locale = Locale.US))
        runCurrent()
        advanceTimeBy(playbackWatchdogDelayMs("hello".length) - 1)
        runCurrent()
        assertEquals(emptyList<VoiceOutputEvent>(), events)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf<VoiceOutputEvent>(VoiceOutputEvent.SpeakingStopped), events)
    }

    @Test
    fun `some callbacks then silence forces SpeakingStopped one window after the last callback`() =
        runTest(dispatcher) {
            val (controller, factory) = buildController()
            val events = mutableListOf<VoiceOutputEvent>()
            backgroundScope.launch { controller.events.collect { events += it } }
            runCurrent()

            val secondText = "Second chunk of the reply, somewhat longer than the first one."
            val session = controller.openStreamingSession(VoiceSpeakRequest(text = "", locale = Locale.US))
            session.append("First sentence.", isFinal = false)
            session.append(secondText, isFinal = false)
            session.append("Third.", isFinal = true)
            runCurrent()

            val engine = factory.created.single()
            val listener = slot<UtteranceProgressListener>()
            verify { engine.setOnUtteranceProgressListener(capture(listener)) }
            val ids = mutableListOf<String>()
            verify(exactly = 3) { engine.speak(any(), any(), any(), capture(ids)) }

            listener.captured.onStart(ids[0])
            advanceTimeBy(1_000)
            listener.captured.onDone(ids[0])
            runCurrent()
            listener.captured.onStart(ids[1])
            runCurrent()
            assertEquals(0, events.count { it == VoiceOutputEvent.SpeakingStopped })

            // The engine then goes silent: the window is sized from the utterance now speaking.
            advanceTimeBy(playbackWatchdogDelayMs(secondText.length) - 1)
            runCurrent()
            assertEquals(0, events.count { it == VoiceOutputEvent.SpeakingStopped })

            advanceTimeBy(1)
            runCurrent()
            assertEquals(1, events.count { it == VoiceOutputEvent.SpeakingStopped })
        }

    @Test
    fun `safety-net window is capped so a very long silent utterance is released at 180 seconds`() =
        runTest(dispatcher) {
            val (controller, _) = buildController()
            val events = mutableListOf<VoiceOutputEvent>()
            backgroundScope.launch { controller.events.collect { events += it } }
            runCurrent()

            // 5000 characters: uncapped window would be 30 s + 1000 s.
            controller.speak(VoiceSpeakRequest(text = "word ".repeat(1000).trim(), locale = Locale.US))
            runCurrent()
            advanceTimeBy(PLAYBACK_TIMEOUT_MAX_MS - 1)
            runCurrent()
            assertEquals(emptyList<VoiceOutputEvent>(), events)

            advanceTimeBy(1)
            runCurrent()
            assertEquals(listOf<VoiceOutputEvent>(VoiceOutputEvent.SpeakingStopped), events)
        }

    @Test
    fun `stop mid-window cancels the old safety net so the next reply gets its own window`() = runTest(dispatcher) {
        val (controller, _) = buildController()
        val events = mutableListOf<VoiceOutputEvent>()
        backgroundScope.launch { controller.events.collect { events += it } }
        runCurrent()

        controller.speak(VoiceSpeakRequest(text = "first reply", locale = Locale.US))
        runCurrent()
        advanceTimeBy(playbackWatchdogDelayMs("first reply".length) - 1_000)
        runCurrent()
        controller.stop()
        runCurrent()
        assertEquals(1, events.count { it == VoiceOutputEvent.SpeakingStopped })

        controller.speak(VoiceSpeakRequest(text = "second", locale = Locale.US))
        runCurrent()
        // Past the first reply's original deadline: the old timer must not stop the second reply.
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(1, events.count { it == VoiceOutputEvent.SpeakingStopped })

        advanceTimeBy(playbackWatchdogDelayMs("second".length) - 2_000 - 1)
        runCurrent()
        assertEquals(1, events.count { it == VoiceOutputEvent.SpeakingStopped })

        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, events.count { it == VoiceOutputEvent.SpeakingStopped })
    }

    @Test
    fun `a stop issued before the next speak does not end the next reply`() = runTest(dispatcher) {
        val (controller, factory) = buildController()
        val events = mutableListOf<VoiceOutputEvent>()
        backgroundScope.launch { controller.events.collect { events += it } }
        runCurrent()

        controller.speak(VoiceSpeakRequest(text = "first reply", locale = Locale.US))
        runCurrent()
        controller.stop()
        // Undispatched: the next speak registers its reply before any work queued by stop() can run.
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            controller.speak(VoiceSpeakRequest(text = "second reply", locale = Locale.US, awaitPlayback = true))
        }
        runCurrent()

        val engine = factory.created.single()
        val listener = slot<UtteranceProgressListener>()
        verify { engine.setOnUtteranceProgressListener(capture(listener)) }
        val ids = mutableListOf<String>()
        verify { engine.speak(any(), any(), any(), capture(ids)) }
        assertEquals(2, ids.size)
        assertEquals(1, events.count { it == VoiceOutputEvent.SpeakingStopped })
        assertEquals(false, second.isCompleted)

        listener.captured.onDone(ids[1])
        runCurrent()
        assertEquals(VoiceOutputResult.Spoken, second.await())
        assertEquals(2, events.count { it == VoiceOutputEvent.SpeakingStopped })
    }

    @Test
    fun `a collector that stops the controller during delivery keeps order and does not deadlock`() = runTest(dispatcher) {
        val (controller, factory) = buildController()
        val events = mutableListOf<VoiceOutputEvent>()
        backgroundScope.launch(Dispatchers.Unconfined) {
            controller.events.collect { event ->
                events += event
                if (event is VoiceOutputEvent.SpeakingStarted) controller.stop()
            }
        }
        runCurrent()

        controller.speak(VoiceSpeakRequest(text = "first reply", locale = Locale.US))
        runCurrent()
        val engine = factory.created.single()
        val listener = slot<UtteranceProgressListener>()
        verify { engine.setOnUtteranceProgressListener(capture(listener)) }
        val ids = mutableListOf<String>()
        verify { engine.speak(any(), any(), any(), capture(ids)) }

        listener.captured.onStart(ids[0])

        assertEquals(2, events.size)
        assertTrue(events[0] is VoiceOutputEvent.SpeakingStarted)
        assertEquals(VoiceOutputEvent.SpeakingStopped, events[1])
    }

    @Test
    fun `a stop from a thread holding a lock the collector takes does not deadlock delivery`() = runTest(dispatcher) {
        val (controller, factory) = buildController()
        val lock = Any()
        val events = Collections.synchronizedList(mutableListOf<VoiceOutputEvent>())
        val collectorEntered = CountDownLatch(1)
        backgroundScope.launch(Dispatchers.Unconfined) {
            controller.events.collect { event ->
                events += event
                if (event is VoiceOutputEvent.SpeakingStarted) {
                    collectorEntered.countDown()
                    synchronized(lock) { }
                }
            }
        }
        runCurrent()

        controller.speak(VoiceSpeakRequest(text = "first reply", locale = Locale.US))
        runCurrent()
        val engine = factory.created.single()
        val listener = slot<UtteranceProgressListener>()
        verify { engine.setOnUtteranceProgressListener(capture(listener)) }
        val ids = mutableListOf<String>()
        verify { engine.speak(any(), any(), any(), capture(ids)) }

        // Real threads: the caller holds [lock] and stops; the emitter is inside the collector, waiting for [lock].
        val callerHoldsLock = CountDownLatch(1)
        val caller = daemonThread {
            synchronized(lock) {
                callerHoldsLock.countDown()
                collectorEntered.await(5, TimeUnit.SECONDS)
                controller.stop()
            }
        }
        val emitter = daemonThread { listener.captured.onStart(ids[0]) }
        caller.start()
        assertTrue(callerHoldsLock.await(5, TimeUnit.SECONDS))
        emitter.start()
        caller.join(5_000)
        emitter.join(5_000)

        if (caller.isAlive || emitter.isAlive) {
            val mx = ManagementFactory.getThreadMXBean()
            val deadlocked = mx.findDeadlockedThreads()?.let { ids -> mx.getThreadInfo(ids).map { it.threadName } }
            fail<Unit>("delivery deadlocked: callerAlive=${caller.isAlive} emitterAlive=${emitter.isAlive} threads=$deadlocked")
        }
        assertEquals(2, events.size)
        assertTrue(events[0] is VoiceOutputEvent.SpeakingStarted)
        assertEquals(VoiceOutputEvent.SpeakingStopped, events[1])
    }

    private fun daemonThread(block: () -> Unit): Thread = Thread { block() }.apply { isDaemon = true }

    @Test
    fun `a stop during warm-up means none of that reply is spoken`() = runTest(dispatcher) {
        val factory = FakeTtsFactory(deferInit = true)
        val (controller, _) = buildController(factory)
        val events = mutableListOf<VoiceOutputEvent>()
        backgroundScope.launch { controller.events.collect { events += it } }
        runCurrent()

        val stopped = async {
            controller.speak(VoiceSpeakRequest(text = "stopped reply", locale = Locale.US, awaitPlayback = true))
        }
        runCurrent() // suspended until the engine initialises
        controller.stop()
        factory.completeInit()
        runCurrent()

        assertEquals(VoiceOutputResult.Spoken, stopped.await())
        verify(exactly = 0) { audioManager.requestAudioFocus(any()) }
        assertEquals(1, events.count { it == VoiceOutputEvent.SpeakingStopped })
        val next = async {
            controller.speak(VoiceSpeakRequest(text = "next reply", locale = Locale.US, awaitPlayback = true))
        }
        runCurrent()
        verify(exactly = 1) { audioManager.requestAudioFocus(any()) }
        val engine = factory.created.single()
        val texts = mutableListOf<CharSequence>()
        val ids = mutableListOf<String>()
        verify { engine.speak(capture(texts), any(), any(), capture(ids)) }
        assertEquals(listOf<CharSequence>("next reply"), texts)

        val listener = slot<UtteranceProgressListener>()
        verify { engine.setOnUtteranceProgressListener(capture(listener)) }
        listener.captured.onDone(ids.single())
        runCurrent()
        assertEquals(VoiceOutputResult.Spoken, next.await())
        assertEquals(2, events.count { it == VoiceOutputEvent.SpeakingStopped })
    }

    @Test
    fun `a stop during a streamed reply's warm-up means none of its chunks are spoken`() = runTest(dispatcher) {
        val factory = FakeTtsFactory(deferInit = true)
        val (controller, _) = buildController(factory)
        val events = mutableListOf<VoiceOutputEvent>()
        backgroundScope.launch { controller.events.collect { events += it } }
        runCurrent()

        val session = controller.openStreamingSession(VoiceSpeakRequest(text = "streamed reply", locale = Locale.US))
        val chunk = async { session.append("first sentence.", isFinal = true) }
        runCurrent() // suspended until the engine initialises
        controller.stop()
        factory.completeInit()
        runCurrent()

        assertEquals(VoiceOutputResult.Spoken, chunk.await())
        assertEquals(1, events.count { it == VoiceOutputEvent.SpeakingStopped })
        val engine = factory.created.single()
        verify(exactly = 0) { engine.speak(any(), any(), any(), any()) }
        verify(exactly = 0) { audioManager.requestAudioFocus(any()) }

        val next = async { controller.speak(VoiceSpeakRequest(text = "next reply", locale = Locale.US)) }
        runCurrent()
        assertEquals(VoiceOutputResult.Spoken, next.await())
        val texts = mutableListOf<CharSequence>()
        verify { engine.speak(capture(texts), any(), any(), any()) }
        assertEquals(listOf<CharSequence>("next reply"), texts)
    }

    @Test
    fun `a stop mid-stream suppresses later chunks with one SpeakingStopped and a later speak still plays`() =
        runTest(dispatcher) {
            val (controller, factory) = buildController()
            val events = mutableListOf<VoiceOutputEvent>()
            backgroundScope.launch { controller.events.collect { events += it } }
            runCurrent()

            val session = controller.openStreamingSession(VoiceSpeakRequest(text = "", locale = Locale.US))
            session.append("first sentence.", isFinal = false)
            runCurrent()
            val engine = factory.created.single()
            val listener = slot<UtteranceProgressListener>()
            verify { engine.setOnUtteranceProgressListener(capture(listener)) }
            val ids = mutableListOf<String>()
            verify { engine.speak(any(), any(), any(), capture(ids)) }
            listener.captured.onStart(ids.single())
            runCurrent()

            controller.stop()
            session.append("second sentence.", isFinal = true)
            runCurrent()
            verify(exactly = 1) { engine.speak(any(), any(), any(), any()) }
            assertEquals(1, events.count { it == VoiceOutputEvent.SpeakingStopped })

            controller.stop()
            runCurrent()
            assertEquals(1, events.count { it == VoiceOutputEvent.SpeakingStopped })

            controller.speak(VoiceSpeakRequest(text = "next reply", locale = Locale.US))
            runCurrent()
            verify(exactly = 2) { engine.speak(any(), any(), any(), any()) }
        }

    @Test
    fun `a stop between streamed open and its first append does not silence the stream`() = runTest(dispatcher) {
        val (controller, factory) = buildController()
        val events = mutableListOf<VoiceOutputEvent>()
        backgroundScope.launch { controller.events.collect { events += it } }
        runCurrent()

        val session = controller.openStreamingSession(VoiceSpeakRequest(text = "", locale = Locale.US))
        controller.stop() // ends replies issued before it; this stream takes its token at its first append
        val chunk = async { session.append("first sentence.", isFinal = true) }
        runCurrent()
        assertEquals(VoiceOutputResult.Spoken, chunk.await())
        assertEquals(0, events.count { it == VoiceOutputEvent.SpeakingStopped })

        val engine = factory.created.single()
        val texts = mutableListOf<CharSequence>()
        val ids = mutableListOf<String>()
        verify { engine.speak(capture(texts), any(), any(), capture(ids)) }
        assertEquals(listOf<CharSequence>("first sentence."), texts)

        val listener = slot<UtteranceProgressListener>()
        verify { engine.setOnUtteranceProgressListener(capture(listener)) }
        listener.captured.onDone(ids.single())
        runCurrent()
        assertEquals(listOf<VoiceOutputEvent>(VoiceOutputEvent.SpeakingStopped), events)
    }

    @Test
    fun `a collector that stops again on SpeakingStopped emits one SpeakingStopped and returns`() = runTest(dispatcher) {
        val (controller, factory) = buildController()
        val events = mutableListOf<VoiceOutputEvent>()
        backgroundScope.launch(Dispatchers.Unconfined) {
            controller.events.collect { event ->
                events += event
                if (event == VoiceOutputEvent.SpeakingStopped) controller.stop()
            }
        }
        runCurrent()

        controller.speak(VoiceSpeakRequest(text = "only reply", locale = Locale.US))
        runCurrent()
        val engine = factory.created.single()
        val listener = slot<UtteranceProgressListener>()
        verify { engine.setOnUtteranceProgressListener(capture(listener)) }
        val ids = mutableListOf<String>()
        verify { engine.speak(any(), any(), any(), capture(ids)) }

        listener.captured.onDone(ids.single())

        assertEquals(listOf<VoiceOutputEvent>(VoiceOutputEvent.SpeakingStopped), events)
    }

    @Test
    fun `a single long utterance is not stopped while its engine is still speaking`() = runTest(dispatcher) {
        val (controller, factory) = buildController()
        val events = mutableListOf<VoiceOutputEvent>()
        backgroundScope.launch { controller.events.collect { events += it } }
        runCurrent()

        // about 1000 characters: roughly a minute of speech with no progress callback until onDone
        controller.speak(VoiceSpeakRequest(text = "word ".repeat(200).trim(), locale = Locale.US))
        runCurrent()
        val engine = factory.created.single()
        val listener = slot<UtteranceProgressListener>()
        verify { engine.setOnUtteranceProgressListener(capture(listener)) }
        val ids = mutableListOf<String>()
        verify { engine.speak(any(), any(), any(), capture(ids)) }

        listener.captured.onStart(ids.single())
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(0, events.count { it == VoiceOutputEvent.SpeakingStopped })

        listener.captured.onDone(ids.single())
        runCurrent()
        assertEquals(1, events.count { it == VoiceOutputEvent.SpeakingStopped })
    }

    @Test
    fun `speak with awaitPlayback returns only after its utterance reports done`() = runTest(dispatcher) {
        val (controller, factory) = buildController()
        runCurrent()

        val spoken = async {
            controller.speak(VoiceSpeakRequest(text = "Hello there.", locale = Locale.US, awaitPlayback = true))
        }
        runCurrent()
        val engine = factory.created.single()
        val listener = slot<UtteranceProgressListener>()
        verify { engine.setOnUtteranceProgressListener(capture(listener)) }
        val ids = mutableListOf<String>()
        verify { engine.speak(any(), any(), any(), capture(ids)) }

        runCurrent()
        assertEquals(false, spoken.isCompleted)

        listener.captured.onDone(ids.single())
        runCurrent()
        assertEquals(VoiceOutputResult.Spoken, spoken.await())
    }

    @Test
    fun `speak with awaitPlayback also returns when its utterance errors`() = runTest(dispatcher) {
        val (controller, factory) = buildController()
        runCurrent()

        val spoken = async {
            controller.speak(VoiceSpeakRequest(text = "Hello there.", locale = Locale.US, awaitPlayback = true))
        }
        runCurrent()
        val engine = factory.created.single()
        val listener = slot<UtteranceProgressListener>()
        verify { engine.setOnUtteranceProgressListener(capture(listener)) }
        val ids = mutableListOf<String>()
        verify { engine.speak(any(), any(), any(), capture(ids)) }

        listener.captured.onError(ids.single(), -1)
        runCurrent()
        assertTrue(spoken.isCompleted)
    }

    @Test
    fun `trace logs each streamed chunk with its own text when it starts`() = runTest(dispatcher) {
        val traced = mutableListOf<String>()
        VoiceOutputTrace.enabled = true
        VoiceOutputTrace.sink = { traced += it }
        try {
            val (controller, factory) = buildController()
            val session = controller.openStreamingSession(VoiceSpeakRequest(text = "", locale = Locale.US))
            session.append("First sentence.", isFinal = false)
            session.append("Second sentence.", isFinal = true)
            val engine = factory.created.last()
            val listener = slot<UtteranceProgressListener>()
            verify { engine.setOnUtteranceProgressListener(capture(listener)) }
            val ids = mutableListOf<String>()
            verify { engine.speak(any(), any(), any(), capture(ids)) }
            ids.forEach { listener.captured.onStart(it) }
            assertEquals(
                listOf(
                    "speaking_started engine=android_tts chars=15 part=1/1 text=First sentence.",
                    "speaking_started engine=android_tts chars=16 part=1/1 text=Second sentence.",
                ),
                traced,
            )
        } finally {
            VoiceOutputTrace.enabled = false
            VoiceOutputTrace.sink = null
        }
    }

    @Test
    fun `SpeakingStarted is logged once for a multi-chunk reply`() = runTest(dispatcher) {
        val started = mutableListOf<String>()
        VoiceOutputTrace.startSink = { started += it }
        try {
            val (controller, factory) = buildController()
            val session = controller.openStreamingSession(VoiceSpeakRequest(text = "", locale = Locale.US))
            session.append("First sentence.", isFinal = false)
            session.append("Second sentence.", isFinal = false)
            session.append("Third sentence.", isFinal = true)
            val engine = factory.created.last()
            val listener = slot<UtteranceProgressListener>()
            verify { engine.setOnUtteranceProgressListener(capture(listener)) }
            val ids = mutableListOf<String>()
            verify { engine.speak(any(), any(), any(), capture(ids)) }
            ids.forEach { listener.captured.onStart(it) }
            assertEquals(1, started.size, "one SpeakingStarted per reply: $started")
            assertTrue(started.single().startsWith("SpeakingStarted engine=android_tts chars=15 epochMs="))
        } finally {
            VoiceOutputTrace.startSink = null
        }
    }

    @Test
    fun `speak falls back from unavailable regional locale to available language locale`() =
        runTest(dispatcher) {
            val (controller, factory) = buildController(
                factory = FakeTtsFactory(
                    languageStatuses = mapOf(
                        Locale.forLanguageTag("en-AU") to TextToSpeech.LANG_NOT_SUPPORTED,
                        Locale.ENGLISH to TextToSpeech.LANG_AVAILABLE,
                    ),
                ),
            )

            val result = controller.speak(
                VoiceSpeakRequest(
                    text = "hello",
                    locale = Locale.forLanguageTag("en-AU"),
                ),
            )

            assertEquals(VoiceOutputResult.Spoken, result)
            verify { factory.created.single().language = Locale.ENGLISH }
            verify { factory.created.single().speak("hello", TextToSpeech.QUEUE_FLUSH, any(), any()) }
        }

    @Test
    fun `concurrent callers await init callback before using the engine`() = runTest(dispatcher) {
        var initListener: TextToSpeech.OnInitListener? = null
        val engine = mockk<TextToSpeech>(relaxed = true)
        every { engine.isLanguageAvailable(any()) } returns TextToSpeech.LANG_AVAILABLE
        every { engine.speak(any(), any(), any(), any()) } returns 0
        val controller = AndroidTextToSpeechController(
            context,
            TextToSpeechFactory { listener, _ ->
                initListener = listener
                engine
            },
        )
        var warmUpResult: VoiceOutputResult? = null
        var speakResult: VoiceOutputResult? = null

        launch { warmUpResult = controller.warmUp() }
        runCurrent()
        launch {
            speakResult = controller.speak(
                VoiceSpeakRequest(text = "synthetic test phrase", locale = Locale.US),
            )
        }
        runCurrent()

        assertNull(warmUpResult)
        assertNull(speakResult)
        verify(exactly = 0) { engine.isLanguageAvailable(any()) }
        verify(exactly = 0) { engine.speak(any(), any(), any(), any()) }

        initListener?.onInit(TextToSpeech.SUCCESS)
        runCurrent()

        assertEquals(VoiceOutputResult.Spoken, warmUpResult)
        assertEquals(VoiceOutputResult.Spoken, speakResult)
        verify(exactly = 1) { engine.isLanguageAvailable(any()) }
        verify(exactly = 1) { engine.speak("synthetic test phrase", any(), any(), any()) }
    }

    @Test
    fun `cancelling init owner does not cancel concurrent waiter`() = runTest(dispatcher) {
        val engine = mockk<TextToSpeech>(relaxed = true)
        val controller = AndroidTextToSpeechController(
            context,
            TextToSpeechFactory { _, _ -> engine },
        )
        var waiterResult: VoiceOutputResult? = null
        var waiterFailure: java.util.concurrent.CancellationException? = null

        val initializer = launch { controller.warmUp() }
        runCurrent()
        val waiter = launch {
            try {
                waiterResult = controller.warmUp()
            } catch (failure: java.util.concurrent.CancellationException) {
                waiterFailure = failure
            }
        }
        runCurrent()

        initializer.cancel()
        runCurrent()

        assertTrue(initializer.isCancelled)
        assertTrue(waiter.isCompleted)
        assertNull(waiterFailure)
        assertTrue(waiterResult is VoiceOutputResult.Unavailable)
        verify { engine.shutdown() }
    }

    @Test
    fun `ambiguous locale failure reinitializes once then speaks on recovered engine`() =
        runTest(dispatcher) {
            val (controller, factory) = buildController(
                factory = FakeTtsFactory(
                    languageStatus = { index, _ ->
                        if (index == 0) TextToSpeech.LANG_MISSING_DATA else TextToSpeech.LANG_AVAILABLE
                    },
                ),
            )

            val result = controller.speak(
                VoiceSpeakRequest(text = "synthetic test phrase", locale = Locale.US),
            )

            assertEquals(VoiceOutputResult.Spoken, result)
            assertEquals(2, factory.created.size)
            verify { factory.created[0].shutdown() }
            verify(exactly = 0) { factory.created[0].speak(any(), any(), any(), any()) }
            verify(exactly = 1) {
                factory.created[1].speak("synthetic test phrase", any(), any(), any())
            }
        }

    @Test
    fun `ambiguous locale failure stops after one unsuccessful recovery`() = runTest(dispatcher) {
        val (controller, factory) = buildController(
            factory = FakeTtsFactory(
                languageStatus = { _, _ -> TextToSpeech.LANG_MISSING_DATA },
            ),
        )

        val result = controller.speak(
            VoiceSpeakRequest(text = "synthetic test phrase", locale = Locale.US),
        )

        assertTrue(result is VoiceOutputResult.Unavailable)
        assertEquals(2, factory.created.size)
        factory.created.forEach { engine ->
            verify(exactly = 0) { engine.speak(any(), any(), any(), any()) }
        }
    }

    @Test
    fun `speak error performs one bounded engine recovery and retry`() = runTest(dispatcher) {
        val (controller, factory) = buildController(
            factory = FakeTtsFactory(speakResults = listOf(TextToSpeech.ERROR, 0)),
        )

        val result = controller.speak(
            VoiceSpeakRequest(text = "synthetic test phrase", locale = Locale.US),
        )

        assertEquals(VoiceOutputResult.Spoken, result)
        assertEquals(2, factory.created.size)
        verify(exactly = 1) { factory.created[0].speak(any(), any(), any(), any()) }
        verify(exactly = 1) {
            factory.created[1].speak("synthetic test phrase", any(), any(), any())
        }
    }

    @Test
    fun `definite unsupported locale does not trigger engine recovery`() = runTest(dispatcher) {
        val (controller, factory) = buildController(
            factory = FakeTtsFactory(
                languageStatus = { _, _ -> TextToSpeech.LANG_NOT_SUPPORTED },
            ),
        )

        val result = controller.speak(
            VoiceSpeakRequest(
                text = "synthetic test phrase",
                locale = Locale.forLanguageTag("en-AU"),
            ),
        )

        assertTrue(result is VoiceOutputResult.Unavailable)
        assertTrue((result as VoiceOutputResult.Unavailable).message.contains("not supported"))
        assertEquals(1, factory.created.size)
    }

    @Test
    fun `unbound engine NOT_SUPPORTED is not treated as definitely unsupported`() = runTest(dispatcher) {
        val (controller, factory) = buildController(
            factory = FakeTtsFactory(
                languageStatus = { engineIndex, _ ->
                    if (engineIndex == 0) TextToSpeech.LANG_NOT_SUPPORTED else TextToSpeech.LANG_AVAILABLE
                },
                engineBound = { engineIndex -> engineIndex != 0 },
            ),
        )

        val result = controller.speak(
            VoiceSpeakRequest(
                text = "synthetic test phrase",
                locale = Locale.forLanguageTag("en-AU"),
            ),
        )

        assertEquals(VoiceOutputResult.Spoken, result)
        assertEquals(2, factory.created.size)
        verify(exactly = 1) { factory.created[1].speak("synthetic test phrase", any(), any(), any()) }
    }

    @Test
    fun `unbound engine NOT_SUPPORTED stays unverified after one bounded recovery`() = runTest(dispatcher) {
        val (controller, factory) = buildController(
            factory = FakeTtsFactory(
                languageStatus = { _, _ -> TextToSpeech.LANG_NOT_SUPPORTED },
                engineBound = { false },
            ),
        )

        val result = controller.speak(
            VoiceSpeakRequest(
                text = "synthetic test phrase",
                locale = Locale.forLanguageTag("en-AU"),
            ),
        )

        assertTrue(result is VoiceOutputResult.Unavailable)
        assertTrue((result as VoiceOutputResult.Unavailable).message.contains("could not verify"))
        assertEquals(2, factory.created.size)
        factory.created.forEach { engine ->
            verify(exactly = 0) { engine.speak(any(), any(), any(), any()) }
        }
    }

    @Test
    fun `speak error recovery is not retried indefinitely`() = runTest(dispatcher) {
        val (controller, factory) = buildController(
            factory = FakeTtsFactory(
                speakResults = listOf(TextToSpeech.ERROR, TextToSpeech.ERROR),
            ),
        )

        val result = controller.speak(
            VoiceSpeakRequest(text = "synthetic test phrase", locale = Locale.US),
        )

        assertTrue(result is VoiceOutputResult.Unavailable)
        assertEquals(2, factory.created.size)
        factory.created.forEach { engine ->
            verify(exactly = 1) { engine.speak(any(), any(), any(), any()) }
        }
    }

    @Test
    fun `locale missing data is not reported as definitely unsupported`() = runTest(dispatcher) {
        val (controller, factory) = buildController(
            factory = FakeTtsFactory(
                languageStatus = { _, _ -> TextToSpeech.LANG_MISSING_DATA },
            ),
        )

        val result = controller.speak(
            VoiceSpeakRequest(
                text = "synthetic test phrase",
                locale = Locale.forLanguageTag("en-AU"),
            ),
        )

        assertTrue(result is VoiceOutputResult.Unavailable)
        assertTrue((result as VoiceOutputResult.Unavailable).message.contains("connection and installed voice data"))
        assertEquals(2, factory.created.size)
    }
}
