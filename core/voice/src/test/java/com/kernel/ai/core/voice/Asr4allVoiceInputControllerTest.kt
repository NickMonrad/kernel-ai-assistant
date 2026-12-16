package com.kernel.ai.core.voice

import android.content.Context
import android.media.AudioManager
import android.media.AudioRecord
import com.kernel.ai.core.executorch.ExecuTorchLoadBusyException
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.inference.terms.TERMS_NOT_ACCEPTED_VOICE_MESSAGE
import com.kernel.ai.core.voice.asr4all.Asr4AllEngine
import com.kernel.ai.core.voice.asr4all.Asr4AllSize
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/**
 * Deterministic controller tests for the asr4all capture lifecycle. The recorder returns frames
 * at [amplitude] until stopped; the engine is a relaxed mock whose calls are appended to [log].
 * Every wait is a latch or semaphore released by the code under test; there are no sleeps.
 */
class Asr4allVoiceInputControllerTest {
    /** Generous join bound for the lifecycle tests: a healthy join must not be given up under CI load. Only the give-up test passes a shorter one. */
    private val defaultCaptureJoinTimeoutMs = 30_000L

    private val log = CopyOnWriteArrayList<String>()
    private val engines = CopyOnWriteArrayList<Asr4AllEngine>()
    private val micOpens = java.util.concurrent.atomic.AtomicInteger(0)
    private val micReleases = java.util.concurrent.atomic.AtomicInteger(0)
    private val focusRequests = java.util.concurrent.atomic.AtomicInteger(0)
    private val focusAbandons = java.util.concurrent.atomic.AtomicInteger(0)
    private val micReleasedSignal = Semaphore(0)
    private val focusAbandonedSignal = Semaphore(0)
    @Volatile private var firstFrame = CountDownLatch(1)
    @Volatile private var openFails = false
    @Volatile private var openBusy = false
    @Volatile private var amplitude: Short = 8000
    /** Amplitude by 1-based read count, for tests where the reader runs ahead of the engine. Overrides [amplitude]. */
    @Volatile private var amplitudeForRead: ((Int) -> Int)? = null
    private val readCount = java.util.concurrent.atomic.AtomicInteger(0)
    /** Test-only: reads after this count return -1, as AudioRecord does when the mic reader stops mid-capture. */
    @Volatile private var readFailsAfter: Int? = null
    /** Test-only: the reader stays at most this many chunks ahead of the engine. Pre-roll drops its oldest chunks before attach, so an unbounded reader could drop the lead-in. */
    @Volatile private var readAhead: Int? = null
    /** Set once the engine finishes: the consumer is done, so the reader must not wait on it any longer. */
    @Volatile private var finished = false
    @Volatile private var renderGate: CountDownLatch? = null
    private val renderStarted = CountDownLatch(1)
    /** Partial text per acceptAudio call (1-based index); the default reports "Final" on every chunk. */
    @Volatile private var partialForCall: ((Int) -> String)? = null
    /** Text finish() returns for the utterance; empty means nothing was decoded. */
    @Volatile private var finalText = "Final text."
    /** Set to block engine construction until the test releases it. */
    @Volatile private var engineGate: CountDownLatch? = null
    /** Test-only: each read blocks on this latch. Holding it keeps a capture live; an unheld reader outruns the engine and reaches its 1 s silence endpoint (10 chunks) within microseconds. */
    @Volatile private var readGate: CountDownLatch? = null
    /** Test-only: when true the recorder reports RECORDING and its stop() releases [readGate], so a held reader ends only via a supersede halt. */
    @Volatile private var stopOpensReadGate = false
    private val engineEntered = CountDownLatch(1)
    /** Test-only: holds focus abandonment after it is entered, so a teardown can be parked mid-release. */
    @Volatile private var abandonGate: CountDownLatch? = null
    private val abandonEntered = CountDownLatch(1)
    /** Focus events in call order; "abandon-done" is recorded only after the abandon returns. */
    private val focusOrder = java.util.concurrent.ConcurrentLinkedQueue<String>()
    @Volatile private var tier = HardwareTier.FLAGSHIP
    private val storedSize = MutableStateFlow(Asr4AllSize.M)
    private val openLog = CopyOnWriteArrayList<Pair<Asr4AllSize, Int>>()
    /** acceptAudio calls across every engine this test opened: one per capture chunk. */
    private val acceptCalls = java.util.concurrent.atomic.AtomicInteger(0)

    private fun onFocusRequest(): Int {
        focusRequests.incrementAndGet()
        focusOrder += "request"
        return 1
    }

    private fun onFocusAbandon(): Int {
        abandonEntered.countDown()
        abandonGate?.await(5, TimeUnit.SECONDS)
        focusAbandons.incrementAndGet()
        focusOrder += "abandon-done"
        focusAbandonedSignal.release()
        return 1
    }

    /** Stand-in for the Silero detector: speech is any sample at or above 0.02 of full scale. Silero runs in [SileroVadTest]. */
    private val amplitudeDetector = SpeechDetector { pcm, n -> (0 until n).any { kotlin.math.abs(pcm[it].toInt()) >= 655 } }

    private fun controller(
        captureJoinTimeoutMs: Long = defaultCaptureJoinTimeoutMs,
        termsAccepted: Boolean = true,
        captureWallLimitMs: Long = 30_000L,
        cueGuardMs: Long = 0L,
        vadDetector: SpeechDetector? = amplitudeDetector,
        loadJoinWaitMs: Long = LOAD_JOIN_WAIT_MS,
    ): Asr4allVoiceInputController {
        var opened = 0
        val context = mockk<Context>(relaxed = true)
        every { context.getSystemService(AudioManager::class.java) } returns mockk<AudioManager>(relaxed = true) {
            every { requestAudioFocus(any<android.media.AudioFocusRequest>()) } answers { onFocusRequest() }
            every { abandonAudioFocusRequest(any()) } answers { onFocusAbandon() }
            // Unit tests report SDK_INT below O, so the controller takes the legacy overloads.
            every { requestAudioFocus(any<AudioManager.OnAudioFocusChangeListener>(), any(), any()) } answers { onFocusRequest() }
            every { abandonAudioFocus(any()) } answers { onFocusAbandon() }
        }
        val prefs = mockk<VoiceInputPreferences>(relaxed = true) {
            every { asr4allSize } returns storedSize
        }
        val detector = mockk<HardwareProfileDetector>(relaxed = true) {
            every { profile.tier } answers { tier }
        }
        return Asr4allVoiceInputController(context, prefs, detector, captureJoinTimeoutMs, captureWallLimitMs, cueGuardMs, { termsAccepted }, loadJoinWaitMs).apply {
            availableForTest = { true }
            micGrantedForTest = true
            recorderForTest = { recorder() }
            speechDetectorForTest = { vadDetector }
            engineOpenForTest = { size, threads ->
                engineEntered.countDown()
                engineGate?.await(5, TimeUnit.SECONDS)
                if (openBusy) throw com.kernel.ai.core.voice.asr4all.Asr4AllRuntimeException("encoder load failed", ExecuTorchLoadBusyException("held"))
                if (openFails) error("bad model file")
                opened++
                openLog += size to threads
                val index = opened
                newEngine(index).also { engines += it; log += "open#$index" }
            }
            releaseFencedForTest = null
        }
    }

    private fun recorder(): AudioRecord {
        micOpens.incrementAndGet()
        focusOrder += "mic-open"
        return mockk(relaxed = true) {
            every { state } returns AudioRecord.STATE_INITIALIZED
            every { release() } answers { micReleases.incrementAndGet(); micReleasedSignal.release() }
            every { recordingState } answers { if (stopOpensReadGate) AudioRecord.RECORDSTATE_RECORDING else AudioRecord.RECORDSTATE_STOPPED }
            every { stop() } answers { if (stopOpensReadGate) readGate?.countDown() }
            every { read(any<ShortArray>(), any(), any()) } answers {
                val buf = firstArg<ShortArray>()
                val read = readCount.incrementAndGet()
                if (readFailsAfter?.let { read > it } == true) return@answers -1
                readAhead?.let { ahead -> while (read - acceptCalls.get() > ahead && !finished) Thread.sleep(1) }
                buf.fill(amplitudeForRead?.invoke(read)?.toShort() ?: amplitude)
                firstFrame.countDown()
                readGate?.await()
                buf.size
            }
        }
    }

    private fun newEngine(index: Int): Asr4AllEngine = mockk<Asr4AllEngine>(relaxed = true).also { e ->
        var calls = 0
        every { e.acceptAudio(any(), any(), any()) } answers {
            calls++
            acceptCalls.incrementAndGet()
            partialForCall?.invoke(calls) ?: "Final"
        }
        every { e.reset() } answers { log += "reset#$index" }
        every { e.finish() } answers {
            finished = true
            renderGate?.let { renderStarted.countDown(); it.await(5, TimeUnit.SECONDS) }
            log += "finish#$index"
            finalText
        }
        every { e.close() } answers { log += "close#$index" }
    }

    /** Collects events into a snapshot-able list and signals each ListeningStopped. */
    private class Collected(controllerEvents: Flow<VoiceInputEvent>, scope: CoroutineScope) {
        val events = CopyOnWriteArrayList<VoiceInputEvent>()
        val stopped = Semaphore(0)
        // UNDISPATCHED: subscribe before any start, because the event flow has no replay.
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            controllerEvents.collect {
                events += it
                if (it is VoiceInputEvent.ListeningStopped) stopped.release()
            }
        }

        fun transcripts(): List<String> = events.filterIsInstance<VoiceInputEvent.Transcript>().map { it.text }
        fun started(): Int = events.count { it is VoiceInputEvent.ListeningStarted }
        fun stoppedCount(): Int = events.count { it is VoiceInputEvent.ListeningStopped }

        fun awaitStops(count: Int) {
            assertTrue(stopped.tryAcquire(count, 30, TimeUnit.SECONDS), "capture did not stop")
        }
    }

    private fun startedId(result: VoiceInputStartResult): Long =
        (result as VoiceInputStartResult.Started).captureSessionId

    @Test
    fun `explicit stop finalizes the utterance once and emits its transcript`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        try {
            firstFrame = CountDownLatch(1)
            c.startListening(VoiceCaptureMode.Command)
            assertTrue(firstFrame.await(5, TimeUnit.SECONDS))

            c.stopListening()
            collected.awaitStops(1)

            assertEquals(listOf("Final text"), collected.transcripts())
            assertEquals(1, log.count { it == "finish#1" })
            assertFalse(log.contains("close#1"))
        } finally {
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `without accepted terms the downloaded weights read as missing and nothing opens`() = runBlocking(Dispatchers.IO) {
        val c = controller(termsAccepted = false)
        assertFalse(c.isAvailable())
        val refusal = c.startListening(VoiceCaptureMode.Command)
        val unavailable = refusal as VoiceInputStartResult.Unavailable
        assertEquals(TERMS_NOT_ACCEPTED_VOICE_MESSAGE, unavailable.message)
        assertEquals(VoiceRecovery.ACCEPT_TERMS, unavailable.recovery)
        assertTrue(openLog.isEmpty())
        assertEquals(0, micOpens.get())
    }

    @Test
    fun `the Terms block holds whether or not the weights are on disk`() = runBlocking(Dispatchers.IO) {
        assertTrue(controller(termsAccepted = false).apply { availableForTest = { true } }.isBlockedByTerms())
        assertTrue(controller(termsAccepted = false).apply { availableForTest = { false } }.isBlockedByTerms())
        assertFalse(controller(termsAccepted = true).apply { availableForTest = { true } }.isBlockedByTerms())
        assertFalse(controller(termsAccepted = true).apply { availableForTest = { false } }.isBlockedByTerms())
    }

    @Test
    fun `no weights and unaccepted terms refuse the start with the Terms message and nothing opens`() = runBlocking(Dispatchers.IO) {
        val c = controller(termsAccepted = false).apply { availableForTest = { false } }
        assertTrue(c.isBlockedByTerms())
        val unavailable = c.startListening(VoiceCaptureMode.Command) as VoiceInputStartResult.Unavailable
        assertEquals(TERMS_NOT_ACCEPTED_VOICE_MESSAGE, unavailable.message)
        assertEquals(VoiceRecovery.ACCEPT_TERMS, unavailable.recovery)
        assertEquals(0, micOpens.get())
        assertTrue(openLog.isEmpty())
    }

    @Test
    fun `release supersedes a capture with no transcript and closes before the next open`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        try {
            // Holds the reader after its first chunk, so the capture stays live until the release. An unheld reader
            // outruns the engine and reaches its 1 s silence endpoint (10 chunks) within microseconds, so it could end and emit
            // its transcript before the test releases it.
            val hold = CountDownLatch(1)
            readGate = hold
            c.releaseFencedForTest = { hold.countDown() }
            val first = startedId(c.startListening(VoiceCaptureMode.Command))
            assertTrue(firstFrame.await(5, TimeUnit.SECONDS))

            c.releaseEngine()
            collected.awaitStops(1)
            assertEquals(emptyList<String>(), collected.transcripts())
            assertEquals(0, log.count { it == "finish#1" })
            assertEquals(1, log.count { it == "close#1" })

            firstFrame = CountDownLatch(1)
            val nextHold = CountDownLatch(1)
            readGate = nextHold
            c.releaseFencedForTest = { nextHold.countDown() }
            val second = startedId(c.startListening(VoiceCaptureMode.Command))
            assertNotEquals(first, second)
            assertTrue(log.indexOf("close#1") < log.indexOf("open#2"))
            assertTrue(firstFrame.await(5, TimeUnit.SECONDS))
            c.releaseEngine()
            collected.awaitStops(1)
        } finally {
            readGate?.countDown() // releases a reader still held by a failing assertion
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `a release that lands during the final render drops the transcript`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        try {
            // finish() blocks until the gate opens, so the release lands during the final render.
            val gate = CountDownLatch(1)
            renderGate = gate
            val fenced = CountDownLatch(1)
            c.releaseFencedForTest = { fenced.countDown() }
            firstFrame = CountDownLatch(1)
            c.startListening(VoiceCaptureMode.Command)
            assertTrue(firstFrame.await(5, TimeUnit.SECONDS))
            assertTrue(renderStarted.await(5, TimeUnit.SECONDS))

            // Release fences the capture while the render is blocked; the result must be dropped.
            val release = launch { c.releaseEngine() }
            assertTrue(fenced.await(5, TimeUnit.SECONDS))
            gate.countDown()
            release.join()
            collected.awaitStops(1)

            assertEquals(emptyList<String>(), collected.transcripts())
            assertEquals(1, log.count { it == "close#1" })
        } finally {
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `restart after an explicit stop reuses the engine with a fresh session`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        try {
            firstFrame = CountDownLatch(1)
            val first = startedId(c.startListening(VoiceCaptureMode.Command))
            assertTrue(firstFrame.await(5, TimeUnit.SECONDS))
            c.stopListening()
            collected.awaitStops(1)

            firstFrame = CountDownLatch(1)
            val second = startedId(c.startListening(VoiceCaptureMode.Command))
            assertTrue(firstFrame.await(5, TimeUnit.SECONDS))
            c.stopListening()
            collected.awaitStops(1)

            assertNotEquals(first, second)
            assertEquals(1, engines.size)
            assertEquals(2, log.count { it == "finish#1" })
            assertEquals(2, collected.transcripts().size)
            assertFalse(log.contains("close#1"))
        } finally {
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `release with an idle engine closes it once and is idempotent`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        c.prewarm()

        c.releaseEngine()
        c.releaseEngine()

        assertEquals(listOf("open#1", "close#1"), log.toList())
    }

    @Test
    fun `a failing engine open returns unavailable from start and prewarm does not throw`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        openFails = true

        c.prewarm()
        val result = c.startListening(VoiceCaptureMode.Command)

        assertTrue(result is VoiceInputStartResult.Unavailable)
        assertEquals(emptyList<String>(), log.toList())
        assertTrue(micReleasedSignal.tryAcquire(micOpens.get(), 5, TimeUnit.SECONDS), "failed open must release the mic")
        assertTrue(focusAbandonedSignal.tryAcquire(focusRequests.get(), 5, TimeUnit.SECONDS), "failed open must abandon focus")
        assertEquals(micOpens.get(), micReleases.get())
        assertEquals(focusRequests.get(), focusAbandons.get())
    }

    @Test
    fun `a load that waits on another native load reports a hung load and not a broken model (#2327)`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        openBusy = true
        val mark = exportMark()

        val result = c.startListening(VoiceCaptureMode.Command)

        assertEquals(
            "Offline speech model did not finish loading. Restart the app.",
            (result as? VoiceInputStartResult.Unavailable)?.message,
            "result=$result",
        )
        val events = exportedAfter(mark)
        assertTrue(events.any { "CAPTURE_TIMEOUT" in it }, "busy load must record a hung load: $events")
        assertTrue(events.none { "MODEL_UNAVAILABLE" in it }, "busy load must not blame the model: $events")
    }

    @Test
    fun `a start behind a native load past its wait refuses before the mic opens (#2327)`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        c.busyPastWaitForTest = { true }
        val mark = exportMark()

        val result = c.startListening(VoiceCaptureMode.Command)

        assertEquals(
            "Offline speech model did not finish loading. Restart the app.",
            (result as? VoiceInputStartResult.Unavailable)?.message,
            "result=$result",
        )
        assertEquals(0, micOpens.get(), "the mic must not open behind a stuck native load")
        assertTrue(exportedAfter(mark).any { "CAPTURE_TIMEOUT" in it }, "busy-past-wait start must record a hung load")
    }

    @Test
    fun `a stop during a cold model load releases mic and focus before the load ends and emits no transcript`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        val gate = CountDownLatch(1)
        engineGate = gate
        try {
            val start = async { c.startListening(VoiceCaptureMode.Command) }
            assertTrue(engineEntered.await(5, TimeUnit.SECONDS))
            assertEquals(1, micOpens.get(), "the mic opens before the model loads")

            c.stopListening()
            // Handshake: the reader must release the mic and focus while the load is still blocked.
            assertTrue(micReleasedSignal.tryAcquire(1, 5, TimeUnit.SECONDS), "stop must release the mic during the load")
            assertTrue(focusAbandonedSignal.tryAcquire(1, 5, TimeUnit.SECONDS), "stop must abandon focus during the load")
            assertEquals(0, log.count { it == "open#1" }, "the load has not finished")

            gate.countDown()
            val startResult = start.await()
            collected.awaitStops(1)
            assertTrue(startResult is VoiceInputStartResult.Cancelled)
            assertEquals(
                (startResult as VoiceInputStartResult.Cancelled).captureSessionId,
                collected.events.filterIsInstance<VoiceInputEvent.ListeningStopped>().single().captureSessionId,
            )
            assertEquals(emptyList<String>(), collected.transcripts())
            assertEquals(0, log.count { it == "finish#1" })
            assertTrue(
                collected.events.filterIsInstance<VoiceInputEvent.ListeningStopped>().single().cancelled,
                "a stop during the cold load has no final, so its terminal must be cancelled",
            )
            assertEquals(1, collected.started())

            // A new route takes focus only after the old one is abandoned.
            // Held: the second route's capture must stay live while focus and mic are asserted.
            val secondHold = CountDownLatch(1)
            readGate = secondHold
            c.releaseFencedForTest = { secondHold.countDown() }
            firstFrame = CountDownLatch(1)
            startedId(c.startListening(VoiceCaptureMode.Command))
            assertTrue(firstFrame.await(5, TimeUnit.SECONDS))
            assertEquals(2, focusRequests.get())
            assertEquals(1, focusAbandons.get())
            c.releaseEngine()
        } finally {
            engineGate = null
            readGate?.countDown()
            collected.job.cancel()
            scope.cancel()
        }
    }
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    fun `deselection releases a cold mic immediately and stale release does not block reselection`() =
        runBlocking(Dispatchers.IO) {
            Dispatchers.setMain(UnconfinedTestDispatcher())
            val gate = CountDownLatch(1)
            engineGate = gate
            // #2664: hold the reader on readGate and make stop() its only release, so the mic is freed only by the
            // supersede's halt — which sets discard first. The micReleasedSignal handshake therefore proves the
            // supersede ran, and the stale start returns Cancelled at its attach check instead of racing the gate release.
            stopOpensReadGate = true
            readGate = CountDownLatch(1)
            val selectedEngine = MutableStateFlow(VoiceInputEngine.Asr4all)
            val preferences = mockk<VoiceInputPreferences>()
            every { preferences.selectedEngine } returns selectedEngine
            every { preferences.allowOnlineSpeechFallback } returns MutableStateFlow(false)
            val native = mockk<NativeAndroidVoiceInputController>(relaxed = true)
            val sherpa = mockk<SherpaOnnxVoiceInputController>(relaxed = true)
            every { native.events } returns emptyFlow()
            every { sherpa.events } returns emptyFlow()
            val asr = controller()
            val selector = SelectableVoiceInputController(
                voiceInputPreferences = preferences,
                nativeAndroidVoiceInputController = native,
                sherpaOnnxVoiceInputController = sherpa,
                asr4allVoiceInputController = asr,
                androidNativeRecognitionSupport = mockk(relaxed = true),
                sttGlossary = SttGlossary.fromJson("""{"entries":[]}"""),
            )
            try {
                val oldStart = async { selector.startListening(VoiceCaptureMode.Command) }
                assertTrue(engineEntered.await(5, TimeUnit.SECONDS), "cold engine load must be entered")
                assertEquals(1, micOpens.get())

                selectedEngine.value = VoiceInputEngine.AndroidNative
                assertTrue(
                    micReleasedSignal.tryAcquire(1, 5, TimeUnit.SECONDS),
                    "deselection must discard the old mic without waiting for the cold engine load",
                )
                assertEquals(0, log.count { it == "open#1" }, "the engine remains gated")

                selectedEngine.value = VoiceInputEngine.Asr4all
                val replacementStart = async { selector.startListening(VoiceCaptureMode.Command) }
                gate.countDown()

                assertTrue(oldStart.await() is VoiceInputStartResult.Cancelled)
                val replacement = replacementStart.await()
                assertTrue(replacement is VoiceInputStartResult.Started)
                assertEquals(2, micOpens.get(), "the reselected capture opens after the old reader exits")
                assertTrue(focusOrder.contains("abandon-done"), "the discarded route must abandon its focus")
                assertTrue(focusOrder.indexOf("abandon-done") < focusOrder.lastIndexOf("mic-open"))
                selector.cancelListening((replacement as VoiceInputStartResult.Started).captureSessionId)
                asr.releaseEngine()
            } finally {
                stopOpensReadGate = false
                readGate = null
                gate.countDown()
                engineGate = null
                Dispatchers.resetMain()
            }
        }

    @Test
    fun `a new route opens focus and mic only after a blocked teardown abandons the old focus`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val release = CountDownLatch(1)
        abandonGate = release
        try {
            // Each route's reader is held after its first chunk, so a capture the test does not end stays live
            // instead of reaching its silence endpoint and abandoning focus on its own.
            val firstHold = CountDownLatch(1)
            readGate = firstHold
            firstFrame = CountDownLatch(1)
            startedId(c.startListening(VoiceCaptureMode.Command))
            assertTrue(firstFrame.await(5, TimeUnit.SECONDS))
            c.stopListening()
            // The held reader wakes on the closed buffer; its teardown then reaches the blocked abandon.
            firstHold.countDown()
            assertTrue(abandonEntered.await(5, TimeUnit.SECONDS), "teardown must reach focus abandonment")
            // Overlap: the new route runs eagerly up to its first suspension while the old teardown is held.
            val secondHold = CountDownLatch(1)
            readGate = secondHold
            c.releaseFencedForTest = { secondHold.countDown() }
            firstFrame = CountDownLatch(1)
            val start = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                val overlap = c.startListening(VoiceCaptureMode.Command)
                assertTrue(overlap is VoiceInputStartResult.Started, "overlapping start must open after the old abandon: $overlap")
            }
            assertEquals(1, focusRequests.get(), "no second focus request while the old abandon is held")
            assertEquals(1, micOpens.get(), "no second recorder open while the old abandon is held")
            release.countDown()
            start.join()
            assertTrue(firstFrame.await(5, TimeUnit.SECONDS))
            val events = focusOrder.toList()
            val abandonAt = events.indexOf("abandon-done")
            assertTrue(abandonAt >= 0, "old abandon must complete")
            val before = events.take(abandonAt)
            val after = events.drop(abandonAt + 1)
            assertEquals(1, before.count { it == "request" }, "only the first route requests focus before the abandon")
            assertEquals(1, before.count { it == "mic-open" }, "only the first route opens the recorder before the abandon")
            assertEquals(2, after.size, "exactly the new route's request and open follow the abandon: $events")
            assertTrue(after.containsAll(listOf("request", "mic-open")), "new route must request focus and open after abandon: $events")
            c.releaseEngine()
        } finally {
            release.countDown()
            readGate?.countDown()
            abandonGate = null
        }
    }

    @Test
    fun `a teardown still held past the join bound is given up and the new start is unavailable`() = runBlocking(Dispatchers.IO) {
        val c = controller(captureJoinTimeoutMs = 200)
        val release = CountDownLatch(1)
        abandonGate = release
        try {
            firstFrame = CountDownLatch(1)
            startedId(c.startListening(VoiceCaptureMode.Command))
            assertTrue(firstFrame.await(5, TimeUnit.SECONDS))
            val stop = launch { c.stopListening() }
            assertTrue(abandonEntered.await(5, TimeUnit.SECONDS), "teardown must reach focus abandonment")
            val result = c.startListening(VoiceCaptureMode.Command)
            assertTrue(result is VoiceInputStartResult.Unavailable, "a teardown held past the bound must be given up, got $result")
            assertEquals(1, focusRequests.get(), "the given-up route must not request focus")
            release.countDown()
            stop.join()
        } finally {
            release.countDown()
            abandonGate = null
        }
    }

    @Test
    fun `withEngineReleased gives up on a capture held past the bound and runs nothing`() = runBlocking(Dispatchers.IO) {
        val c = controller(captureJoinTimeoutMs = 200)
        val gate = CountDownLatch(1)
        readGate = gate
        try {
            firstFrame = CountDownLatch(1)
            startedId(c.startListening(VoiceCaptureMode.Command))
            assertTrue(firstFrame.await(5, TimeUnit.SECONDS))
            var ran = false
            val released = c.withEngineReleased { ran = true }
            assertTrue(released == null, "a reader still parked past the bound must not be released, got $released")
            assertTrue(!ran, "the block must not run while the capture is live")
        } finally {
            gate.countDown()
            readGate = null
        }
    }

    @Test
    fun `withEngineReleasedIfIdle refuses a live capture and leaves it recording`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        // Holding the reader keeps the capture live; without it the fake source can end the capture on its own.
        val gate = CountDownLatch(1)
        readGate = gate
        try {
            firstFrame = CountDownLatch(1)
            startedId(c.startListening(VoiceCaptureMode.Command))
            assertTrue(firstFrame.await(5, TimeUnit.SECONDS))
            var ran = false
            // Bounded: a release that superseded the capture would return here at once; one that waited would hang.
            val released = withTimeout(5_000) { c.withEngineReleasedIfIdle { ran = true } }
            assertTrue(released == null, "a live capture must be refused, got $released")
            assertFalse(ran, "the block must not run while the capture is live")
            assertTrue(c.hasActiveCapture(), "the refused release must leave the capture running")
        } finally {
            gate.countDown()
            readGate = null
            c.stopListening()
        }
    }

    @Test
    fun `awaitCaptureIdle returns only after the live capture has ended`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val gate = CountDownLatch(1)
        readGate = gate
        try {
            firstFrame = CountDownLatch(1)
            startedId(c.startListening(VoiceCaptureMode.Command))
            assertTrue(firstFrame.await(5, TimeUnit.SECONDS))
            val idle = async { c.awaitCaptureIdle() }
            // The reader is held on [gate], so the capture is live and the waiter must still be parked.
            assertFalse(idle.isCompleted, "must not return while the capture is live")
            gate.countDown()
            c.stopListening()
            withTimeout(5_000) { idle.await() }
            assertFalse(c.hasActiveCapture())
        } finally {
            gate.countDown()
            readGate = null
            c.stopListening()
        }
    }

    @Test
    fun `prewarm returns without waiting for a live capture and opens no engine`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        firstFrame = CountDownLatch(1)
        // Held: the capture must stay live while prewarm is asked to wait for it; an unheld reader can reach its silence endpoint first.
        val hold = CountDownLatch(1)
        readGate = hold
        try {
            startedId(c.startListening(VoiceCaptureMode.Command))
            assertTrue(firstFrame.await(5, TimeUnit.SECONDS))
            val opened = log.count { it.startsWith("open#") }
            // Bounded: a prewarm that waited for the live capture to end would never return here.
            val warmed = withTimeout(5_000) { c.prewarmIfCurrent { true } }
            assertFalse(warmed)
            assertEquals(opened, log.count { it.startsWith("open#") })
        } finally {
            c.stopListening()
            readGate?.countDown()
        }
    }

    @Test
    fun `a start waits for an exclusive engine release and opens nothing during it`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        c.prewarm()
        val inside = CountDownLatch(1)
        val leave = CountDownLatch(1)
        val exclusive = launch {
            c.withEngineReleased {
                log += "exclusive-enter"
                inside.countDown()
                leave.await(5, TimeUnit.SECONDS)
                log += "exclusive-exit"
            }
        }
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        val start = launch { c.startListening(VoiceCaptureMode.Command) }
        leave.countDown()
        exclusive.join()
        start.join()

        assertTrue(log.indexOf("exclusive-exit") < log.indexOf("open#2"), "log=$log")
        assertEquals(1, log.count { it == "exclusive-enter" })
        c.releaseEngine()
    }

    @Test
    fun `silence with no decoded text ends as no-speech without a transcript`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        try {
            partialForCall = { "" }
            amplitude = 0 // silence: no chunk is speech, so the engine never runs
            finalText = ""
            firstFrame = CountDownLatch(1)
            c.startListening(VoiceCaptureMode.Command)
            collected.awaitStops(1)

            assertEquals(emptyList<String>(), collected.transcripts())
            val error = collected.events.filterIsInstance<VoiceInputEvent.Error>().single()
            assertEquals(NO_SPEECH_WINDOW_EXHAUSTED, error.category)
            assertEquals("No speech heard. Try again.", error.message)
        } finally {
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `a trailing period from the recogniser is stripped before the transcript is emitted`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        try {
            partialForCall = { "Set a timer." }
            finalText = "Set a timer."
            firstFrame = CountDownLatch(1)
            c.startListening(VoiceCaptureMode.Command)
            collected.awaitStops(1)

            assertEquals(listOf("Set a timer"), collected.transcripts())
        } finally {
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `mic reader stopping mid-capture is retryable and not reported as no speech`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        try {
            partialForCall = { "" }
            finalText = ""
            readFailsAfter = 3
            firstFrame = CountDownLatch(1)
            c.startListening(VoiceCaptureMode.Command)
            collected.awaitStops(1)

            assertEquals(emptyList<String>(), collected.transcripts())
            val error = collected.events.filterIsInstance<VoiceInputEvent.Error>().single()
            assertNull(error.category)
            assertEquals("Microphone stopped. Try again.", error.message)
        } finally {
            collected.job.cancel()
            scope.cancel()
        }
    }

    /** Records a mark in the diagnostics export; [exportedAfter] returns the lines written after it. */
    private fun exportMark(): Long {
        JandalEvents.install(java.io.File.createTempFile("jandal-asr4all", ".log"))
        val mark = System.nanoTime() % 999_999_999L
        JandalEvents.record("test", "mark", "id" to mark)
        return mark
    }

    private fun exportedAfter(mark: Long): List<String> {
        JandalEvents.awaitWritesForTest()
        val exported = JandalEvents.exportLines()
        return exported.drop(exported.indexOfLast { " test mark " in it && "id=$mark" in it } + 1)
    }

    @Test
    fun `a mic end after text was heard is a microphone failure and exports MIC_UNAVAILABLE`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        try {
            partialForCall = { "heard" }
            finalText = ""
            readFailsAfter = 3
            firstFrame = CountDownLatch(1)
            val mark = exportMark()
            c.startListening(VoiceCaptureMode.Command)
            collected.awaitStops(1)

            assertEquals(emptyList<String>(), collected.transcripts())
            val error = collected.events.filterIsInstance<VoiceInputEvent.Error>().single()
            assertNull(error.category)
            assertEquals("Microphone stopped. Try again.", error.message)
            assertTrue(exportedAfter(mark).any { " voice stt_error " in it && "category=MIC_UNAVAILABLE" in it })
            // A read error ends speech without an endpoint; the end-of-speech clock still closes so the decode is timed.
            assertTrue(exportedAfter(mark).any { " voice stt_decode_done " in it && "endpointed=false" in it })
        } finally {
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `an utterance that endpoints after text was heard and finalises empty is not a microphone failure`() =
        runBlocking(Dispatchers.IO) {
            val c = controller()
            val scope = CoroutineScope(Dispatchers.IO)
            val collected = Collected(c.events, scope)
            try {
                partialForCall = { "heard" }
                // Quiet lead-in, then speech at reads 31..40, then silence: the gate needs a quiet floor to classify speech.
                amplitudeForRead = { read -> if (read in 31..40) 8000 else 0 }
                finalText = ""
                firstFrame = CountDownLatch(1)
                val mark = exportMark()
                c.startListening(VoiceCaptureMode.Command)
                collected.awaitStops(1)

                assertEquals(emptyList<String>(), collected.transcripts())
                assertEquals(1, log.count { it == "finish#1" })
                val error = collected.events.filterIsInstance<VoiceInputEvent.Error>().single()
                assertNull(error.category)
                assertEquals("Didn't catch that. Try again.", error.message)
                assertTrue(exportedAfter(mark).any { " voice stt_error " in it && "category=EMPTY_FINAL" in it })
                assertFalse(exportedAfter(mark).any { " voice stt_error " in it && "category=MIC_UNAVAILABLE" in it })
            } finally {
                collected.job.cancel()
                scope.cancel()
            }
        }

    @Test
    fun `a start cue inside the guard does not arm the endpoint, so a silent start reports no speech`() =
        runBlocking(Dispatchers.IO) {
            val c = controller(cueGuardMs = START_CUE_GUARD_MS)
            val scope = CoroutineScope(Dispatchers.IO)
            val collected = Collected(c.events, scope)
            try {
                // A 300 ms burst at reads 3..5 (200-500 ms) stands in for the cue's speech-like tail. It starts inside the guard.
                partialForCall = { "" }
                amplitudeForRead = { read -> if (read in 3..5) 8000 else 0 }
                finalText = ""
                c.startListening(VoiceCaptureMode.Command)
                collected.awaitStops(1)
                val error = collected.events.filterIsInstance<VoiceInputEvent.Error>().single()
                assertEquals("No speech heard. Try again.", error.message)
            } finally {
                collected.job.cancel()
                scope.cancel()
            }
        }

    @Test
    fun `speech that starts after the cue guard still arms the endpoint`() =
        runBlocking(Dispatchers.IO) {
            val c = controller(cueGuardMs = START_CUE_GUARD_MS)
            val scope = CoroutineScope(Dispatchers.IO)
            val collected = Collected(c.events, scope)
            try {
                // The same 300 ms burst at reads 6..8 (600-900 ms) is past the guard: it arms, then ends on silence.
                partialForCall = { "heard" }
                amplitudeForRead = { read -> if (read in 6..8) 8000 else 0 }
                finalText = ""
                c.startListening(VoiceCaptureMode.Command)
                collected.awaitStops(1)
                val error = collected.events.filterIsInstance<VoiceInputEvent.Error>().single()
                assertEquals("Didn't catch that. Try again.", error.message)
            } finally {
                collected.job.cancel()
                scope.cancel()
            }
        }

    @Test
    fun `a capture stalled in the mic read ends at the wall limit with a watchdog error and no transcript`() =
        runBlocking(Dispatchers.IO) {
            // A parked read holds the reader join, so the stall ends after this short join bound, not the 30 s default.
            val c = controller(captureWallLimitMs = 300L, captureJoinTimeoutMs = 200L)
            val scope = CoroutineScope(Dispatchers.IO)
            val collected = Collected(c.events, scope)
            val hold = CountDownLatch(1)
            try {
                // The reader parks in its first read and never returns: nothing reaches the endpointer or the engine.
                readGate = hold
                finalText = "" // the engine finishes with nothing: the stall is the only outcome to observe
                c.startListening(VoiceCaptureMode.Command)
                withTimeoutOrNull(10_000) {
                    while (collected.events.none { it is VoiceInputEvent.Error }) delay(10)
                }
                assertTrue(collected.events.any { it is VoiceInputEvent.Error }, "no error; events=${collected.events} log=$log")
                val error = collected.events.filterIsInstance<VoiceInputEvent.Error>().single()
                assertEquals("Voice input took too long. Try again.", error.message)
                hold.countDown() // releases the parked reader so the capture can finish and emit its stop
                collected.awaitStops(1)
                assertEquals(emptyList<String>(), collected.transcripts())
            } finally {
                hold.countDown()
                collected.job.cancel()
                scope.cancel()
            }
        }

    @Test
    fun `a cold load that never returns ends at the wall limit with a deadline error and one stop`() =
        runBlocking(Dispatchers.IO) {
            // The model load is held past the wall limit: the deadline must end the session without waiting for the load.
            val c = controller(captureWallLimitMs = 300L, captureJoinTimeoutMs = 200L)
            val scope = CoroutineScope(Dispatchers.IO)
            val collected = Collected(c.events, scope)
            val gate = CountDownLatch(1)
            engineGate = gate
            try {
                val start = async { c.startListening(VoiceCaptureMode.Command) }
                assertTrue(engineEntered.await(5, TimeUnit.SECONDS))
                collected.awaitStops(1)
                val error = collected.events.filterIsInstance<VoiceInputEvent.Error>().single()
                assertEquals("Voice input took too long. Try again.", error.message)
                assertEquals(CAPTURE_DEADLINE_CATEGORY, error.category)
                assertTrue(collected.events.filterIsInstance<VoiceInputEvent.ListeningStopped>().single().cancelled)

                gate.countDown()
                start.await()
                assertEquals(1, collected.events.filterIsInstance<VoiceInputEvent.ListeningStopped>().size)
                assertEquals(emptyList<String>(), collected.transcripts())
                assertEquals(0, log.count { it == "finish#1" })
            } finally {
                gate.countDown()
                engineGate = null
                collected.job.cancel()
                scope.cancel()
            }
        }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun `a second tap after a model load that never finishes gets an error within the join bound`() =
        runBlocking(Dispatchers.IO) {
            // The ViewModel cancels the first start when the second tap arrives. The load stays held for the whole test.
            val c = controller(loadJoinWaitMs = 300L)
            val scope = CoroutineScope(Dispatchers.IO)
            val collected = Collected(c.events, scope)
            val gate = CountDownLatch(1)
            engineGate = gate
            try {
                val first = launch { c.startListening(VoiceCaptureMode.Command) }
                assertTrue(engineEntered.await(5, TimeUnit.SECONDS))
                first.cancel()
                first.join()
                val second = withTimeout(10_000) { c.startListening(VoiceCaptureMode.Command) }
                assertEquals(
                    "Offline speech model is still loading. Try again in a moment.",
                    (second as? VoiceInputStartResult.Unavailable)?.message,
                    "second tap result=$second",
                )
                collected.awaitStops(2)
                assertEquals(2, collected.stoppedCount())
                assertEquals(emptyList<String>(), collected.transcripts())
            } finally {
                gate.countDown()
                engineGate = null
                collected.job.cancel()
                scope.cancel()
            }
        }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun `a second tap after the wall limit released a hung load gets the restart error and opens no mic`() =
        runBlocking(Dispatchers.IO) {
            // No cancel here: the first start is released by the wall limit. By the second tap the load is older than the wall limit.
            val c = controller(captureWallLimitMs = 300L, captureJoinTimeoutMs = 200L, loadJoinWaitMs = 300L)
            val scope = CoroutineScope(Dispatchers.IO)
            val collected = Collected(c.events, scope)
            val gate = CountDownLatch(1)
            engineGate = gate
            try {
                val first = async { c.startListening(VoiceCaptureMode.Command) }
                assertTrue(engineEntered.await(5, TimeUnit.SECONDS))
                val firstResult = withTimeout(10_000) { first.await() }
                assertEquals(
                    "Voice input took too long. Try again.",
                    (firstResult as? VoiceInputStartResult.Unavailable)?.message,
                    "first start result=$firstResult",
                )
                collected.awaitStops(1)
                val opensBefore = micOpens.get()
                val second = withTimeout(10_000) { c.startListening(VoiceCaptureMode.Command) }
                assertEquals(
                    "Offline speech model did not finish loading. Restart the app.",
                    (second as? VoiceInputStartResult.Unavailable)?.message,
                    "second tap result=$second",
                )
                assertEquals(opensBefore, micOpens.get(), "a hung load must not open the mic")
                assertEquals(1, collected.events.count { it is VoiceInputEvent.ListeningRequested }, "the second tap must not announce a session")
                assertEquals(1, collected.stoppedCount())
                assertEquals(1, collected.events.filterIsInstance<VoiceInputEvent.Error>().size, "only the first tap reports the deadline")
                assertEquals(emptyList<String>(), collected.transcripts())
            } finally {
                gate.countDown()
                engineGate = null
                collected.job.cancel()
                scope.cancel()
            }
        }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun `a release during a load that finishes within the join bound closes the engine`() = runBlocking(Dispatchers.IO) {
        // loadJoinWaitMs is short, so prewarm returns while the load still runs and the release meets a live load.
        val c = controller(captureJoinTimeoutMs = 2_000L, loadJoinWaitMs = 100L)
        val gate = CountDownLatch(1)
        engineGate = gate
        try {
            c.prewarm()
            assertTrue(engineEntered.await(5, TimeUnit.SECONDS))
            val release = async { c.withEngineReleased { log += "deleted" } }
            delay(300)
            gate.countDown()
            assertNotNull(withTimeout(5_000) { release.await() }, "a release that waits out a load finishing in time must run")
            val opened = log.indexOf("open#1")
            val closed = log.indexOf("close#1")
            val deleted = log.indexOf("deleted")
            assertTrue(opened >= 0 && closed > opened && deleted > closed, "open, then close, then the block: $log")
        } finally {
            gate.countDown()
            engineGate = null
        }
    }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun `after a hung load is released the next tap starts and the engine opens once`() = runBlocking(Dispatchers.IO) {
        val c = controller(loadJoinWaitMs = 300L)
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        val gate = CountDownLatch(1)
        engineGate = gate
        try {
            val first = launch { c.startListening(VoiceCaptureMode.Command) }
            assertTrue(engineEntered.await(5, TimeUnit.SECONDS))
            first.cancel()
            first.join()
            val second = withTimeout(10_000) { c.startListening(VoiceCaptureMode.Command) }
            assertEquals(
                "Offline speech model is still loading. Try again in a moment.",
                (second as? VoiceInputStartResult.Unavailable)?.message,
                "second tap result=$second",
            )
            collected.awaitStops(2)
            // The load returns now; the next tap must start on that same engine.
            gate.countDown()
            val third = withTimeout(10_000) { c.startListening(VoiceCaptureMode.Command) }
            startedId(third)
            assertEquals(1, log.count { it.startsWith("open#") }, "the engine must open once: $log")
            c.stopListening()
        } finally {
            gate.countDown()
            engineGate = null
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `a capture at the 20 s cap with text heard and an empty final is not a microphone failure`() =
        runBlocking(Dispatchers.IO) {
            val c = controller()
            val scope = CoroutineScope(Dispatchers.IO)
            val collected = Collected(c.events, scope)
            try {
                partialForCall = { "heard" }
                finalText = ""
                // Continuous speech keeps the endpoint from firing, so only the cap can end the capture.
                amplitudeForRead = { 8000 }
                readAhead = 4
                firstFrame = CountDownLatch(1)
                val mark = exportMark()
                c.startListening(VoiceCaptureMode.Command)
                collected.awaitStops(1)

                // 20 s of 100 ms chunks, counted on captured audio by the reader.
                assertEquals(200, acceptCalls.get())
                assertEquals(1, log.count { it == "finish#1" })
                assertEquals(emptyList<String>(), collected.transcripts())
                val error = collected.events.filterIsInstance<VoiceInputEvent.Error>().single()
                assertNull(error.category)
                assertEquals("Didn't catch that. Try again.", error.message)
                assertTrue(exportedAfter(mark).any { " voice stt_error " in it && "category=EMPTY_FINAL" in it })
                assertFalse(exportedAfter(mark).any { " voice stt_error " in it && "category=MIC_UNAVAILABLE" in it })
            } finally {
                collected.job.cancel()
                scope.cancel()
            }
        }

    @Test
    fun `a final result decided before a supersede is emitted after it, tagged with the superseded session`() =
        runBlocking(Dispatchers.IO) {
            val c = controller()
            val scope = CoroutineScope(Dispatchers.IO)
            val collected = Collected(c.events, scope)
            try {
                // The supersede lands between the job's discard check and its emit. Consumers drop it by sessionId (#2039).
                c.beforeFinalEmitForTest = { c.supersedeCapture() }
                firstFrame = CountDownLatch(1)
                val first = startedId(c.startListening(VoiceCaptureMode.Command))
                assertTrue(firstFrame.await(5, TimeUnit.SECONDS))

                c.stopListening()
                collected.awaitStops(1)

                val transcript = collected.events.filterIsInstance<VoiceInputEvent.Transcript>().single()
                assertEquals("Final text", transcript.text)
                assertEquals(first, transcript.captureSessionId)
            } finally {
                c.beforeFinalEmitForTest = null
                collected.job.cancel()
                scope.cancel()
            }
        }

    @Test
    fun `a stop before the mic opens never opens the mic, plays the cue or emits ListeningStarted`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        var admittedId: Long? = null
        try {
            // The stop lands after the call started but before the mic-open decision.
            val result = c.startListening(
                VoiceCaptureMode.Command,
                isWanted = {
                    c.stopListening()
                    true
                },
                onSession = { admittedId = it },
            )

            assertTrue(result is VoiceInputStartResult.Cancelled)
            assertEquals(null, (result as VoiceInputStartResult.Cancelled).captureSessionId)
            assertEquals(null, admittedId, "no admission callback before the mic opens")
            assertEquals(0, micOpens.get(), "stop before mic must not open the mic")
            assertEquals(0, focusRequests.get(), "stop before mic must not request focus")
            assertEquals(0, collected.started(), "no ListeningStarted before the mic opens")
            assertTrue(collected.events.none { it is VoiceInputEvent.ListeningStopped }, "never-admitted captures emit no terminal")
        } finally {
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `ListeningRequested is announced before the mic opens and each announced session ends in one ListeningStopped`() =
        runBlocking(Dispatchers.IO) {
            val c = controller()
            val order = CopyOnWriteArrayList<String>()
            val stopped = Semaphore(0)
            // Unconfined: the collector runs inside the emitting call, so `order` is in emission order.
            val scope = CoroutineScope(Dispatchers.Unconfined)
            val collect = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                c.events.collect {
                    when (it) {
                        is VoiceInputEvent.ListeningRequested -> order += "requested#${it.captureSessionId}"
                        is VoiceInputEvent.ListeningStarted -> order += "started#${it.captureSessionId}"
                        is VoiceInputEvent.ListeningStopped -> {
                            order += "stopped#${it.captureSessionId}"
                            stopped.release()
                        }
                        else -> Unit
                    }
                }
            }
            c.recorderForTest = {
                order += "mic-open"
                recorder()
            }
            try {
                firstFrame = CountDownLatch(1)
                val id = startedId(c.startListening(VoiceCaptureMode.Command))
                assertTrue(firstFrame.await(5, TimeUnit.SECONDS))
                c.stopListening()
                assertTrue(stopped.tryAcquire(5, TimeUnit.SECONDS), "capture did not stop")
                assertEquals(
                    listOf("requested#$id", "mic-open", "started#$id", "stopped#$id"),
                    order.toList(),
                )

                order.clear()
                c.recorderForTest = {
                    order += "mic-attempt"
                    null
                }
                val failed = c.startListening(VoiceCaptureMode.Command)
                assertTrue(failed is VoiceInputStartResult.Unavailable)
                val failedId = order.first().removePrefix("requested#")
                assertEquals(
                    listOf("requested#$failedId", "mic-attempt", "stopped#$failedId"),
                    order.toList(),
                )
            } finally {
                collect.cancel()
                scope.cancel()
            }
        }

    @Test
    fun `a caller cancelled while the engine loads releases the mic, focus and emits ListeningStopped`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        try {
            engineGate = CountDownLatch(1)
            val caller = launch { c.startListening(VoiceCaptureMode.Command) }
            assertTrue(engineEntered.await(5, TimeUnit.SECONDS))
            assertEquals(1, micOpens.get(), "mic opens before the engine loads")

            caller.cancel()
            // Teardown must finish while the native open is still blocked: the gate opens last.
            assertTrue(micReleasedSignal.tryAcquire(1, 5, TimeUnit.SECONDS), "cancelled start must release the mic before the engine loads")
            assertTrue(focusAbandonedSignal.tryAcquire(1, 5, TimeUnit.SECONDS), "cancelled start must abandon focus before the engine loads")
            collected.awaitStops(1)
            engineGate!!.countDown()
            caller.join()

            assertEquals(1, micReleases.get())
            assertEquals(focusRequests.get(), focusAbandons.get())
            // Sherpa order: the cue opens with the mic, before the engine loads; cancel closes that pair.
            assertEquals(1, collected.started(), "ListeningStarted fires at mic open")
            assertEquals(1, collected.stoppedCount(), "cancel must pair it with ListeningStopped")
        } finally {
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun `a failed load still reports the stop when the caller is cancelled while the reader drains`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        val gate = CountDownLatch(1)
        try {
            openFails = true
            readGate = gate
            val loadOpen = CountDownLatch(1)
            engineGate = loadOpen
            val joinReached = CountDownLatch(1)
            c.beforeFailedLoadJoinForTest = { joinReached.countDown() }
            val caller = launch { c.startListening(VoiceCaptureMode.Command) }
            assertTrue(engineEntered.await(5, TimeUnit.SECONDS))
            // The load is held until the reader is parked in read; a load that failed first would
            // close the buffer before the reader starts, so no frame would ever be read.
            assertTrue(firstFrame.await(5, TimeUnit.SECONDS))
            loadOpen.countDown()
            // The load fails; the seam fires just before the caller joins the reader, which stays parked in read.
            assertTrue(joinReached.await(5, TimeUnit.SECONDS))
            caller.cancel()
            gate.countDown()
            caller.join()

            collected.awaitStops(1)
            assertEquals(1, collected.stoppedCount(), "a cancelled caller must still report the stop")
        } finally {
            gate.countDown() // release the untimed reader wait so a failing assertion cannot hang the suite
            engineGate = null
            readGate = null
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun `a stop during the engine load joins the reader before the cancelled stop is reported`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        val gate = CountDownLatch(1)
        val loadOpen = CountDownLatch(1)
        val joinReached = CountDownLatch(1)
        try {
            engineGate = loadOpen
            readGate = gate
            c.beforeCancelledStopJoinForTest = { joinReached.countDown() }
            var result: VoiceInputStartResult? = null
            val caller = launch { result = c.startListening(VoiceCaptureMode.Command) }
            assertTrue(engineEntered.await(5, TimeUnit.SECONDS))
            // The reader must be parked in read before the stop, or it would exit without reading.
            assertTrue(firstFrame.await(5, TimeUnit.SECONDS))
            c.stopListening()
            loadOpen.countDown()
            assertTrue(joinReached.await(5, TimeUnit.SECONDS))
            assertEquals(0, micReleases.get(), "the reader is still parked in read")
            // Bounded absence check: the gate stays closed, so a stop reported now would arrive inside this window.
            assertFalse(collected.stopped.tryAcquire(1, TimeUnit.SECONDS), "no stop before the reader drains")
            gate.countDown()
            caller.join()

            assertTrue(result is VoiceInputStartResult.Cancelled)
            assertEquals(1, micReleases.get(), "the reader releases the mic before the stop is reported")
            collected.awaitStops(1)
            assertEquals(1, collected.stoppedCount())
        } finally {
            gate.countDown() // release the untimed reader wait so a failing assertion cannot hang the suite
            engineGate = null
            readGate = null
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `silence after decoded text endpoints the utterance and emits the final`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        try {
            amplitudeForRead = { read -> if (read in 2..4) 8000 else 0 } // chunk 1 is the quiet reference
            partialForCall = { "Final" }
            readAhead = 2
            firstFrame = CountDownLatch(1)
            c.startListening(VoiceCaptureMode.Command)
            collected.awaitStops(1)
            readAhead = null

            assertEquals(listOf("Final text"), collected.transcripts())
            assertTrue(collected.events.any { it is VoiceInputEvent.SpeechDetected })
            assertEquals(1, log.count { it == "finish#1" })
        } finally {
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `steady hiss below the speech threshold never detects speech and ends as no speech`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        try {
            // About 1% of full scale: under the detector threshold, so no chunk is speech and no speech is detected.
            amplitude = 300
            partialForCall = { "" } // the engine hears nothing in the hiss, so no text counts as speech
            finalText = "" // the engine decodes nothing, so finish() has no text
            firstFrame = CountDownLatch(1)
            c.startListening(VoiceCaptureMode.Command)
            collected.awaitStops(1)

            assertTrue(collected.events.none { it is VoiceInputEvent.SpeechDetected })
            assertEquals(emptyList<String>(), collected.transcripts())
        } finally {
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `endpoint and decode-complete events journal the reason and the captured audio length`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        try {
            // Quiet lead-in, speech at reads 11..20, then silence to the 700 ms endpoint.
            amplitudeForRead = { read -> if (read in 11..20) 8000 else 0 }
            partialForCall = { "Final" }
            firstFrame = CountDownLatch(1)
            val mark = exportMark()
            c.startListening(VoiceCaptureMode.Command)
            collected.awaitStops(1)

            val lines = exportedAfter(mark)
            // 27 reads at 100 ms (10 quiet, 10 speech, 7 silence): the endpoint at read 27 journals 2700 ms.
            assertTrue(lines.any { " voice stt_endpoint " in it && "reason=VAD" in it && "audio_ms=2700" in it })
            assertTrue(lines.any { " voice stt_decode_done " in it && "endpointed=true" in it })
        } finally {
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `load-time silence is bounded and the utterance endpoints on silence after speech`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        try {
            // 50 chunks of silence (the engine load), 10 of speech, then silence until the 700 ms endpoint.
            amplitudeForRead = { read -> if (read in 51..60) 8000 else 0 }
            partialForCall = { "Final" }
            firstFrame = CountDownLatch(1)
            val mark = exportMark()
            c.startListening(VoiceCaptureMode.Command)
            collected.awaitStops(1)

            // Speech at 5.1-6.0 s of captured audio, then 700 ms of silence: the VAD endpoint falls near 6.8 s.
            val endpoint = exportedAfter(mark).filter { " voice stt_endpoint " in it && "reason=VAD" in it }
            assertEquals(1, endpoint.size, "one VAD endpoint: ${exportedAfter(mark)}")
            val audioMs = Regex("audio_ms=(\\d+)").find(endpoint.single())!!.groupValues[1].toInt()
            assertTrue(audioMs in 6_500..7_200, "endpoint at ${audioMs} ms")
            assertEquals(listOf("Final text"), collected.transcripts())
        } finally {
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `a missing Silero model asks for a restart, journals MODEL_UNAVAILABLE and never opens the mic`() =
        runBlocking(Dispatchers.IO) {
            val c = controller(vadDetector = null)
            val mark = exportMark()

            val result = c.startListening(VoiceCaptureMode.Command)

            assertEquals(
                "Voice detection could not start. Restart the app; if it keeps failing, reinstall it.",
                (result as VoiceInputStartResult.Unavailable).message,
            )
            assertEquals(0, micOpens.get())
            assertTrue(exportedAfter(mark).any { " voice stt_error " in it && "category=MODEL_UNAVAILABLE" in it })
        }

    @Test
    fun `a Silero exception ends the capture as a detection failure, not a microphone failure`() = runBlocking(Dispatchers.IO) {
        val c = controller(vadDetector = SpeechDetector { _, _ -> throw IllegalStateException("onnx session closed") })
        partialForCall = { "" }
        finalText = ""
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        val mark = exportMark()
        try {
            assertTrue(c.startListening(VoiceCaptureMode.Command) is VoiceInputStartResult.Started)
            collected.awaitStops(1)
            // The consumer emits the Error after the stop, so wait for it rather than the stop.
            val gotError = kotlinx.coroutines.withTimeoutOrNull(10_000) { while (collected.events.none { it is VoiceInputEvent.Error }) kotlinx.coroutines.delay(10) }
            assertTrue(gotError != null, "no Error event; events=${collected.events}")

            assertEquals(
                listOf("Voice detection failed. Try again."),
                collected.events.filterIsInstance<VoiceInputEvent.Error>().map { it.message },
            )
            val journal = exportedAfter(mark)
            assertTrue(journal.any { " voice stt_error " in it && "category=VAD_UNAVAILABLE" in it }, "journal: $journal")
            assertTrue(journal.none { "category=MIC_UNAVAILABLE" in it }, "journal: $journal")
        } finally {
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `a microphone open that throws reports one cancelled stop and abandons focus`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        try {
            c.recorderForTest = { throw SecurityException("microphone permission revoked") }
            assertTrue(c.startListening(VoiceCaptureMode.Command) is VoiceInputStartResult.Unavailable)
            collected.awaitStops(1)

            assertEquals(
                listOf(true),
                collected.events.filterIsInstance<VoiceInputEvent.ListeningStopped>().map { it.cancelled },
            )
            assertEquals(focusRequests.get(), focusAbandons.get(), "every focus request must be abandoned")
        } finally {
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `live partials emit each changed partial once and the final after silence`() = runBlocking(Dispatchers.IO) {
        val c = controller()
        val scope = CoroutineScope(Dispatchers.IO)
        val collected = Collected(c.events, scope)
        try {
            partialForCall = { calls -> if (calls <= 2) "weather" else "Weather, 42." }
            // Quiet lead-in, then speech at reads 11..20, then silence to the 700 ms endpoint. The engine only sees
            // speech-classified audio, so the speech must be above a quiet floor for the gate to classify it.
            amplitudeForRead = { read -> if (read in 11..20) 8000 else 0 }
            finalText = "Weather, 42."
            firstFrame = CountDownLatch(1)
            c.startListening(VoiceCaptureMode.Command)
            collected.awaitStops(1)

            val partials = collected.events.filterIsInstance<VoiceInputEvent.PartialTranscript>()
            assertEquals(listOf("weather", "Weather, 42."), partials.map { it.text })
            assertEquals(listOf("Weather, 42"), collected.transcripts())
            assertEquals(1, log.count { it == "finish#1" })
        } finally {
            collected.job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `open takes size and thread count from the stored size and tier and reopens when they change`() =
        runBlocking(Dispatchers.IO) {
            val c = controller()
            tier = HardwareTier.LOW_POWER
            storedSize.value = Asr4AllSize.L
            c.prewarm()
            assertEquals(listOf(Asr4AllSize.M to 2), openLog.toList(), "L is not offered on LOW_POWER; M with 2 threads")

            tier = HardwareTier.FLAGSHIP
            c.prewarm()
            assertEquals(listOf(Asr4AllSize.M to 2, Asr4AllSize.L to 4), openLog.toList())
            assertTrue(log.indexOf("close#1") < log.indexOf("open#2"), "the old engine closes before the reopen")
            c.releaseEngine()
        }
}
