package com.kernel.ai.assistant

import com.kernel.ai.core.voice.AcousticEventType
import com.kernel.ai.core.inference.diagnostics.WakeCaptureOutcome
import com.kernel.ai.core.voice.NO_SPEECH_WINDOW_EXHAUSTED
import com.kernel.ai.core.voice.SILENCE_MESSAGE_NATIVE_BLANK_RESULT
import kotlinx.coroutines.test.TestScope
import com.kernel.ai.core.voice.PLATFORM_NOT_READY
import com.kernel.ai.core.voice.StartListeningCueContext
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.voice.StartListeningCueResult
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.WakeWordDetector
import com.kernel.ai.core.voice.WakeOverlayChannel
import com.kernel.ai.core.voice.WakeOverlayPhase
import com.kernel.ai.core.voice.WakeOverlayState
import io.mockk.every
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Deterministic tests for the #1433 wake-command handoff
 * ([WakeWordService.runWakeCommandHandoff]).
 *
 * Physical evidence (S21 + S23U diagnostic matrix): the first STT attempt always
 * reached readiness, then the app's 2.5 s alert-session silence watchdog expired it
 * before the runner's command arrived (7.4-9.0 s after readiness), making a retry
 * session the de-facto normal path.  The corrected handoff (1) releases the wake
 * detector's microphone before attempt-1 STT start, and (2) keeps the first session
 * open across the cue-to-command handoff.  The retry remains only for genuine
 * post-readiness failures.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WakeCommandHandoffTest {

    // ── Fakes ────────────────────────────────────────────────────────────────

    private class OrderingDetector(private val sharedOrder: MutableList<String>) : WakeWordDetector {
        override val isAvailable: Boolean get() = true
        var released = false

        override fun start(
            generationId: Long,
            onDetected: () -> Unit,
            verifyWindow: ((ShortArray) -> Boolean)?,
        ) {
            sharedOrder += "detector-start"
        }

        override fun stop() {
            sharedOrder += "detector-stop"
            // The strengthened stop() contract: microphone ownership is released
            // before stop() returns.
            released = true
        }
    }

    /** Detector that runs the wake callback on a real thread, like the real one. */
    private class ThreadedDetector : WakeWordDetector {
        override val isAvailable: Boolean get() = true
        @Volatile var released = false
        private var thread: Thread? = null

        override fun start(
            generationId: Long,
            onDetected: () -> Unit,
            verifyWindow: ((ShortArray) -> Boolean)?,
        ) {
            thread = Thread {
                onDetected()
                released = true
            }.also { it.start() }
        }

        override fun stop() {
            // Same contract as OnnxWakeWordDetector.stop() (#1433): return only after
            // the detection thread terminated (mic released), bounded, no self-join.
            val t = thread
            if (t != null && t !== Thread.currentThread() && t.isAlive) {
                t.join(2_000L)
            }
        }

        fun joinThread() = thread?.join(2_000)
    }

    private class RecordingController(
        private val detectorReleased: () -> Boolean,
        private val startResults: MutableList<VoiceInputStartResult>,
        private val sharedOrder: MutableList<String>,
    ) : VoiceInputController {
        private val eventChannel = Channel<VoiceInputEvent>(Channel.UNLIMITED)
        override val events: Flow<VoiceInputEvent> = eventChannel.receiveAsFlow()

        val startCalls = mutableListOf<Long>()
        val releasedWhenStarted = mutableListOf<Boolean>()
        var stopCalls = 0

        override suspend fun startListening(mode: VoiceCaptureMode): VoiceInputStartResult {
            val result = startResults.removeAt(0) as VoiceInputStartResult.Started
            sharedOrder += "stt-start-${result.captureSessionId}"
            startCalls += result.captureSessionId
            releasedWhenStarted += detectorReleased()
            return result
        }

        override fun stopListening() {
            stopCalls++
            sharedOrder += "stt-stop"
        }

        suspend fun emit(event: VoiceInputEvent) {
            eventChannel.send(event)
        }
    }

    private fun cuePlayer(): StartListeningCuePlayer =
        mockk<StartListeningCuePlayer>().apply {
            every { playCue(StartListeningCueContext.WAKE_WORD) } returns
                StartListeningCueResult(started = true, context = StartListeningCueContext.WAKE_WORD)
        }

    private fun journal(
        events: MutableList<Pair<String, Long>>,
    ) = WakeSessionJournal(
        generationId = 7L,
        sessionId = 9L,
        emit = { type, g, s, _ -> events += type to s },
    )

    // ── Ordering: detector release before attempt-1 STT start ─────────────────

    @Test
    fun `attempt-1 STT start is ordered after detector microphone release`() = runTest {
        val order = mutableListOf<String>()
        val detector = OrderingDetector(order)
        val controller = RecordingController(
            detectorReleased = { detector.released },
            startResults = mutableListOf(VoiceInputStartResult.Started(1L)),
            sharedOrder = order,
        )
        val journalEvents = mutableListOf<Pair<String, Long>>()
        var rearmCount = 0
        var routedCount = 0

        val job = launch {
            runWakeCommandHandoff(
                wakeWordDetector = detector,
                voiceInputController = controller,
                cuePlayer = cuePlayer(),
                generationId = 7L,
                sessionId = 9L,
                journal = journal(journalEvents),
                routeTranscript = { routedCount++; true },
                onSessionTerminal = { rearmCount++ },
            )
        }
        runCurrent()

        // The detector is stopped before any live STT startup.
        assertEquals("detector-stop", order.first())
        assertTrue(
            order.indexOf("detector-stop") < order.indexOf("stt-start-1"),
            "detector stop must precede attempt-1 STT start",
        )

        // Attempt 1 reaches readiness and captures the command.
        controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 1L))
        controller.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.AlertCommand, "what time is it", captureSessionId = 1L))
        runCurrent()
        job.join()

        assertEquals(listOf(1L), controller.startCalls, "exactly one capture session on the normal path")
        assertEquals(listOf(true), controller.releasedWhenStarted, "mic released before STT start")
        assertEquals(1, routedCount)
        assertEquals(1, rearmCount, "detector re-arms exactly once after the session")

        // Journal correlation and ordering (all events in the original generation/session).
        val recorded = journalEvents.map { it.first }
        assertTrue(journalEvents.all { it.second == 9L }, "all events stay in the wake session")
        assertTrue(
            recorded.indexOf(AcousticEventType.VOICE_SESSION_STARTED) <
                recorded.indexOf(AcousticEventType.STT_START_REQUESTED),
        )
        assertTrue(
            recorded.indexOf(AcousticEventType.STT_START_REQUESTED) <
                recorded.indexOf(AcousticEventType.STT_READY),
        )
        assertTrue(
            recorded.indexOf(AcousticEventType.STT_READY) <
                recorded.indexOf(AcousticEventType.CUE_REQUESTED),
            "cue must be requested only after STT_READY",
        )
        assertTrue(
            recorded.indexOf(AcousticEventType.STT_FINAL) <
                recorded.indexOf(AcousticEventType.COMMAND_ROUTING_RESULT),
        )
        assertTrue(
            recorded.indexOf(AcousticEventType.COMMAND_ROUTING_RESULT) <
                recorded.indexOf(AcousticEventType.SESSION_COMPLETED),
        )
        assertFalse(recorded.contains(AcousticEventType.STT_ERROR))
    }

    @Test
    fun `handoff stop joins the detecting thread and completes without deadlock`() = runTest {
        val detector = ThreadedDetector()
        val controller = RecordingController(
            detectorReleased = { detector.released },
            startResults = mutableListOf(VoiceInputStartResult.Started(1L)),
            sharedOrder = mutableListOf(),
        )
        var rearmCount = 0
        var handoffJob: Job? = null
        val callbackRan = CountDownLatch(1)

        // The detection callback runs on the detector thread (as in production) and
        // launches the handoff asynchronously; the handoff's stop() joins that thread.
        detector.start(generationId = 7L, onDetected = {
            handoffJob = launch {
                runWakeCommandHandoff(
                    wakeWordDetector = detector,
                    voiceInputController = controller,
                    cuePlayer = cuePlayer(),
                    generationId = 7L,
                    sessionId = 9L,
                    routeTranscript = { true },
                    onSessionTerminal = { rearmCount++ },
                )
            }
            callbackRan.countDown()
        }, verifyWindow = null)
        assertTrue(
            callbackRan.await(2, TimeUnit.SECONDS),
            "detection callback must have launched the handoff",
        )

        controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 1L))
        controller.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.AlertCommand, "what time is it", captureSessionId = 1L))
        runCurrent()
        handoffJob?.join()
        detector.joinThread()

        assertEquals(listOf(true), controller.releasedWhenStarted)
        assertEquals(listOf(1L), controller.startCalls)
        assertEquals(1, rearmCount)
    }

    // ── Normal path: attempt 1 succeeds, no retry ────────────────────────────

    @Test
    fun `successful first attempt does not start attempt 2`() = runTest {
        val order = mutableListOf<String>()
        val detector = OrderingDetector(order)
        val controller = RecordingController(
            detectorReleased = { detector.released },
            startResults = mutableListOf(VoiceInputStartResult.Started(1L)),
            sharedOrder = order,
        )
        val journalEvents = mutableListOf<Pair<String, Long>>()
        var rearmCount = 0

        val job = launch {
            runWakeCommandHandoff(
                wakeWordDetector = detector,
                voiceInputController = controller,
                cuePlayer = cuePlayer(),
                generationId = 7L,
                sessionId = 9L,
                journal = journal(journalEvents),
                routeTranscript = { true },
                onSessionTerminal = { rearmCount++ },
            )
        }
        runCurrent()
        controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 1L))
        controller.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.AlertCommand, "what time is it", captureSessionId = 1L))
        runCurrent()
        job.join()

        assertEquals(listOf(1L), controller.startCalls)
        val attempts = journalEvents.filter { it.first == AcousticEventType.STT_START_REQUESTED }
        assertEquals(1, attempts.size, "no attempt 2 on the normal path")
        assertEquals(1, rearmCount)
    }

    @Test
    fun `foreign-mode events are ignored by the wake session`() = runTest {
        val order = mutableListOf<String>()
        val detector = OrderingDetector(order)
        val controller = RecordingController(
            detectorReleased = { detector.released },
            startResults = mutableListOf(VoiceInputStartResult.Started(1L)),
            sharedOrder = order,
        )
        val journalEvents = mutableListOf<Pair<String, Long>>()
        var routedCount = 0

        val job = launch {
            runWakeCommandHandoff(
                wakeWordDetector = detector,
                voiceInputController = controller,
                cuePlayer = cuePlayer(),
                generationId = 7L,
                sessionId = 9L,
                journal = journal(journalEvents),
                routeTranscript = { routedCount++; true },
                onSessionTerminal = {},
            )
        }
        runCurrent()
        // A non-alert session event with the same capture session id must not satisfy
        // the wake session's readiness wait.
        controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.Command, captureSessionId = 1L))
        controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 1L))
        controller.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.AlertCommand, "what time is it", captureSessionId = 1L))
        runCurrent()
        job.join()

        assertEquals(listOf(1L), controller.startCalls)
        assertEquals(1, routedCount)
    }

    // ── Retry remains available for genuine failures ─────────────────────────

    @Test
    fun `genuine post-readiness recognition failure still uses the bounded retry`() = runTest {
        val order = mutableListOf<String>()
        val detector = OrderingDetector(order)
        val controller = RecordingController(
            detectorReleased = { detector.released },
            startResults = mutableListOf(
                VoiceInputStartResult.Started(1L),
                VoiceInputStartResult.Started(2L),
            ),
            sharedOrder = order,
        )
        val journalEvents = mutableListOf<Pair<String, Long>>()
        var routedCount = 0

        val job = launch {
            runWakeCommandHandoff(
                wakeWordDetector = detector,
                voiceInputController = controller,
                cuePlayer = cuePlayer(),
                generationId = 7L,
                sessionId = 9L,
                journal = journal(journalEvents),
                routeTranscript = { routedCount++; true },
                onSessionTerminal = {},
            )
        }
        runCurrent()
        // Attempt 1 reaches readiness then fails for a genuine recognition reason.
        controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 1L))
        controller.emit(VoiceInputEvent.Error(VoiceCaptureMode.AlertCommand, "audio input problem", captureSessionId = 1L))
        runCurrent()
        // Attempt 2 starts only after attempt 1 is terminal, then captures the command.
        controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 2L))
        controller.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.AlertCommand, "what time is it", captureSessionId = 2L))
        runCurrent()
        job.join()

        assertEquals(listOf(1L, 2L), controller.startCalls, "retry runs after a genuine post-readiness failure")
        assertEquals(1, routedCount)
        val recorded = journalEvents.map { it.first }
        assertTrue(recorded.contains(AcousticEventType.STT_ERROR))
    }

    @Test
    fun `obsolete attempt-1 callback cannot terminate attempt 2`() = runTest {
        val order = mutableListOf<String>()
        val detector = OrderingDetector(order)
        val controller = RecordingController(
            detectorReleased = { detector.released },
            startResults = mutableListOf(
                VoiceInputStartResult.Started(1L),
                VoiceInputStartResult.Started(2L),
            ),
            sharedOrder = order,
        )
        var routedCount = 0

        val job = launch {
            runWakeCommandHandoff(
                wakeWordDetector = detector,
                voiceInputController = controller,
                cuePlayer = cuePlayer(),
                generationId = 7L,
                sessionId = 9L,
                routeTranscript = { routedCount++; true },
                onSessionTerminal = {},
            )
        }
        runCurrent()
        controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 1L))
        controller.emit(VoiceInputEvent.Error(VoiceCaptureMode.AlertCommand, "first attempt failed", captureSessionId = 1L))
        runCurrent()
        controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 2L))
        // A stale error from attempt 1's session arrives while attempt 2 is live.
        controller.emit(VoiceInputEvent.Error(VoiceCaptureMode.AlertCommand, "stale", captureSessionId = 1L))
        controller.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.AlertCommand, "what time is it", captureSessionId = 2L))
        runCurrent()
        job.join()

        assertEquals(listOf(1L, 2L), controller.startCalls)
        assertEquals(1, routedCount, "stale attempt-1 error must not terminate attempt 2")
    }

    // ── Cancellation, re-arm and no leftover recognizer ──────────────────────

    @Test
    fun `cancellation during handoff stops the recognizer and re-arms exactly once`() = runTest {
        val order = mutableListOf<String>()
        val detector = OrderingDetector(order)
        val controller = RecordingController(
            detectorReleased = { detector.released },
            startResults = mutableListOf(VoiceInputStartResult.Started(1L)),
            sharedOrder = order,
        )
        val journalEvents = mutableListOf<Pair<String, Long>>()
        var rearmCount = 0

        val job = launch {
            runWakeCommandHandoff(
                wakeWordDetector = detector,
                voiceInputController = controller,
                cuePlayer = cuePlayer(),
                generationId = 7L,
                sessionId = 9L,
                journal = journal(journalEvents),
                routeTranscript = { true },
                onSessionTerminal = { rearmCount++ },
            )
        }
        runCurrent()

        job.cancel()
        runCurrent()

        assertEquals(1, controller.stopCalls, "no recognizer may survive a cancelled handoff")
        assertEquals(1, rearmCount, "re-arm happens once even on cancellation")
        assertTrue(
            journalEvents.map { it.first }.contains(AcousticEventType.SESSION_CANCELLED),
        )
        assertFalse(job.isActive)
    }

    @Test
    fun `closing the overlay during attempt 1 starts no retry and routes nothing`() = runTest {
        val order = mutableListOf<String>()
        val detector = OrderingDetector(order)
        val controller = RecordingController(
            detectorReleased = { detector.released },
            startResults = mutableListOf(
                VoiceInputStartResult.Started(1L),
                VoiceInputStartResult.Started(2L),
            ),
            sharedOrder = order,
        )
        var routed = false
        var rearmCount = 0

        val job = launch {
            runWakeCommandHandoff(
                wakeWordDetector = detector,
                voiceInputController = controller,
                cuePlayer = cuePlayer(),
                generationId = 7L,
                sessionId = 9L,
                journal = journal(mutableListOf()),
                routeTranscript = { routed = true; true },
                onSessionTerminal = { rearmCount++ },
            )
        }
        runCurrent()
        controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 1L))
        runCurrent()

        // The user closes the overlay mid-capture: the service cancels the handoff job.
        job.cancel()
        runCurrent()
        // A stop from attempt 1 after cancellation would otherwise trigger the retry.
        controller.emit(VoiceInputEvent.Error(VoiceCaptureMode.AlertCommand, "recognition failed", captureSessionId = 1L))
        runCurrent()

        assertEquals(listOf(1L), controller.startCalls, "closing the overlay must not start attempt 2")
        assertFalse(routed)
        assertEquals(1, rearmCount, "re-arm happens exactly once")
        assertEquals(1, controller.stopCalls, "the recognizer is stopped on cancel")
    }

    @Test
    fun `a transcript captured after the overlay was closed is not routed`() = runTest {
        val order = mutableListOf<String>()
        val detector = OrderingDetector(order)
        val controller = RecordingController(
            detectorReleased = { detector.released },
            startResults = mutableListOf(VoiceInputStartResult.Started(1L)),
            sharedOrder = order,
        )
        var routed = false
        var rearmCount = 0
        var closed = false

        val job = launch {
            runWakeCommandHandoff(
                wakeWordDetector = detector,
                voiceInputController = controller,
                cuePlayer = cuePlayer(),
                generationId = 7L,
                sessionId = 9L,
                journal = journal(mutableListOf()),
                routeTranscript = { routed = true; true },
                onSessionTerminal = { rearmCount++ },
                isCancelled = { closed },
            )
        }
        runCurrent()
        controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 1L))
        runCurrent()

        closed = true
        controller.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.AlertCommand, "what time is it", captureSessionId = 1L))
        runCurrent()
        job.join()

        assertEquals(listOf(1L), controller.startCalls)
        assertFalse(routed, "a command must not run after the user closed the overlay")
        assertEquals(1, rearmCount)
    }

    @Test
    fun `no-speech-exhausted first attempt skips the pointless retry`() = runTest {
        // #1433: when the first session's full no-speech window elapsed (in-place
        // refreshes spent, still no speech), the command window has closed — the
        // session-level retry must not run and the detector re-arms promptly.
        val order = mutableListOf<String>()
        val detector = OrderingDetector(order)
        val controller = RecordingController(
            detectorReleased = { detector.released },
            startResults = mutableListOf(VoiceInputStartResult.Started(1L)),
            sharedOrder = order,
        )
        val journalEvents = mutableListOf<Pair<String, Long>>()
        var rearmCount = 0

        val job = launch {
            runWakeCommandHandoff(
                wakeWordDetector = detector,
                voiceInputController = controller,
                cuePlayer = cuePlayer(),
                generationId = 7L,
                sessionId = 9L,
                journal = journal(journalEvents),
                routeTranscript = { true },
                onSessionTerminal = { rearmCount++ },
            )
        }
        runCurrent()
        controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 1L))
        controller.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.AlertCommand,
                message = "no speech",
                captureSessionId = 1L,
                category = NO_SPEECH_WINDOW_EXHAUSTED,
            ),
        )
        runCurrent()
        job.join()

        assertEquals(listOf(1L), controller.startCalls, "no retry after the exhausted no-speech window")
        assertEquals(1, rearmCount)
        val recorded = journalEvents.map { it.first }
        assertTrue(recorded.contains(AcousticEventType.STT_ERROR))
        assertTrue(recorded.contains(AcousticEventType.SESSION_CANCELLED))
        assertEquals(1, recorded.count { it == AcousticEventType.STT_START_REQUESTED })
    }

    @Test
    fun `platform not-ready first attempt skips the retry (#2030)`() = runTest {
        val order = mutableListOf<String>()
        val detector = OrderingDetector(order)
        val controller = RecordingController(
            detectorReleased = { detector.released },
            startResults = mutableListOf(
                VoiceInputStartResult.Started(1L),
                VoiceInputStartResult.Started(2L),
            ),
            sharedOrder = order,
        )
        val journalEvents = mutableListOf<Pair<String, Long>>()
        var rearmCount = 0

        val job = launch {
            runWakeCommandHandoff(
                wakeWordDetector = detector,
                voiceInputController = controller,
                cuePlayer = cuePlayer(),
                generationId = 7L,
                sessionId = 9L,
                journal = journal(journalEvents),
                routeTranscript = { true },
                onSessionTerminal = { rearmCount++ },
            )
        }
        runCurrent()
        controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 1L))
        controller.emit(
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.AlertCommand,
                message = "Speech recognition didn't start. Please try again.",
                captureSessionId = 1L,
                category = PLATFORM_NOT_READY,
            ),
        )
        runCurrent()
        job.cancel()
        job.join()

        assertEquals(listOf(1L), controller.startCalls, "no retry after a platform recognizer that never became ready")
        assertEquals(1, journalEvents.count { it.first == AcousticEventType.STT_START_REQUESTED })
        assertEquals(1, rearmCount)
    }

    @Test
    fun `each attempt's capture id is reported to the hand-off (#2030)`() = runTest {
        val order = mutableListOf<String>()
        val detector = OrderingDetector(order)
        val controller = RecordingController(
            detectorReleased = { detector.released },
            startResults = mutableListOf(
                VoiceInputStartResult.Started(1L),
                VoiceInputStartResult.Started(2L),
            ),
            sharedOrder = order,
        )
        val startedIds = mutableListOf<Long>()

        val job = launch {
            runWakeCommandHandoff(
                wakeWordDetector = detector,
                voiceInputController = controller,
                cuePlayer = cuePlayer(),
                generationId = 7L,
                sessionId = 9L,
                routeTranscript = { true },
                onSessionTerminal = {},
                onCaptureStarted = { startedIds += it },
            )
        }
        runCurrent()
        controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 1L))
        controller.emit(VoiceInputEvent.Error(VoiceCaptureMode.AlertCommand, "first attempt failed", captureSessionId = 1L))
        runCurrent()
        controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 2L))
        controller.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.AlertCommand, "what time is it", captureSessionId = 2L))
        runCurrent()
        job.join()

        assertEquals(listOf(1L, 2L), startedIds)
    }

    @Test
    fun `wake overlay launches only after the mic-ready cue has played`() = runTest {
        val order = mutableListOf<String>()
        val detector = OrderingDetector(order)
        val controller = RecordingController(
            detectorReleased = { detector.released },
            startResults = mutableListOf(VoiceInputStartResult.Started(1L)),
            sharedOrder = order,
        )
        val cue = mockk<StartListeningCuePlayer>().apply {
            every { playCue(StartListeningCueContext.WAKE_WORD) } answers {
                order += "cue"
                StartListeningCueResult(started = true, context = StartListeningCueContext.WAKE_WORD)
            }
        }

        val job = launch {
            runWakeCommandHandoff(
                wakeWordDetector = detector,
                voiceInputController = controller,
                cuePlayer = cue,
                generationId = 7L,
                sessionId = 9L,
                journal = journal(mutableListOf()),
                routeTranscript = { order += "route"; true },
                onSessionTerminal = { },
                onCaptureReady = { order += "overlay" },
            )
        }
        runCurrent()
        assertFalse(order.contains("overlay"), "no overlay before the capture is ready")

        controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 1L))
        runCurrent()
        controller.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.AlertCommand, "what time is it", captureSessionId = 1L))
        runCurrent()
        job.join()

        assertEquals(
            listOf("cue", "overlay", "route"),
            order.filter { it == "cue" || it == "overlay" || it == "route" },
            "the cue must play before the overlay launches",
        )
    }

    @Test
    fun `closing the overlay while the capture is live stops the recognizer and routes nothing`() = runTest {
        val order = mutableListOf<String>()
        val detector = OrderingDetector(order)
        val controller = RecordingController(
            detectorReleased = { detector.released },
            startResults = mutableListOf(VoiceInputStartResult.Started(1L)),
            sharedOrder = order,
        )
        var overlayToken = -1L
        var routed = false
        var rearmCount = 0

        val job = launch {
            runWakeOverlayHandoff(
                wakeWordDetector = detector,
                voiceInputController = controller,
                cuePlayer = cuePlayer(),
                generationId = 7L,
                sessionId = 9L,
                routeTranscript = { routed = true; true },
                onError = { },
                onSessionTerminal = { rearmCount++ },
                capturePermitted = { true },
                openOverlay = { overlayToken = it },
            )
        }
        runCurrent()
        controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 1L))
        runCurrent()
        assertTrue(overlayToken >= 0L, "the overlay opens once the mic-ready cue has played")
        assertEquals(WakeOverlayState.Active(WakeOverlayPhase.Listening, ""), WakeOverlayChannel.state.value)

        WakeOverlayChannel.requestCancel(overlayToken)
        runCurrent()
        job.join()

        assertEquals(listOf(1L), controller.startCalls, "no second startListening after the cancel")
        assertEquals(1, controller.stopCalls, "the recognizer is stopped exactly once")
        assertFalse(routed, "a cancelled capture must not route a command")
        assertEquals(1, rearmCount, "the detector re-arms exactly once")
        assertEquals(WakeOverlayState.Ended(routed = false), WakeOverlayChannel.state.value)
    }

    @Test
    fun `wake overlay is never launched when the capture is cancelled before it is ready`() = runTest {
        val order = mutableListOf<String>()
        val detector = OrderingDetector(order)
        val controller = RecordingController(
            detectorReleased = { detector.released },
            startResults = mutableListOf(VoiceInputStartResult.Started(1L)),
            sharedOrder = order,
        )
        var overlayLaunches = 0

        val job = launch {
            runWakeCommandHandoff(
                wakeWordDetector = detector,
                voiceInputController = controller,
                cuePlayer = cuePlayer(),
                generationId = 7L,
                sessionId = 9L,
                journal = journal(mutableListOf()),
                routeTranscript = { true },
                onSessionTerminal = { },
                onCaptureReady = { overlayLaunches++ },
            )
        }
        runCurrent()
        job.cancel()
        runCurrent()

        assertEquals(0, overlayLaunches, "no overlay for a capture that never became ready")
    }

    @Test
    fun `each confirmed activation produces exactly one voice session`() = runTest {
        // Two sequential confirmed activations each run one capture session and one re-arm.
        for (activation in 1..2) {
            val order = mutableListOf<String>()
            val detector = OrderingDetector(order)
            val controller = RecordingController(
                detectorReleased = { detector.released },
                startResults = mutableListOf(VoiceInputStartResult.Started(activation.toLong())),
                sharedOrder = order,
            )
            var rearmCount = 0

            val job = launch {
                runWakeCommandHandoff(
                    wakeWordDetector = detector,
                    voiceInputController = controller,
                    cuePlayer = cuePlayer(),
                    generationId = 7L,
                    sessionId = activation.toLong(),
                    routeTranscript = { true },
                    onSessionTerminal = { rearmCount++ },
                )
            }
            runCurrent()
            controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = activation.toLong()))
            controller.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.AlertCommand, "what time is it", captureSessionId = activation.toLong()))
            runCurrent()
            job.join()

            assertEquals(listOf(activation.toLong()), controller.startCalls)
            assertEquals(1, rearmCount)
        }
    }

    // ── #1502: a yielded microphone closes the retry loop ─────────────────────

    @Test
    fun `no retry attempt is started once the microphone was yielded`() = runTest {
        val order = mutableListOf<String>()
        val detector = OrderingDetector(order)
        val controller = RecordingController(
            detectorReleased = { detector.released },
            startResults = mutableListOf(
                VoiceInputStartResult.Started(1L),
                // Present so a retry would be observable as a second capture session.
                VoiceInputStartResult.Started(2L),
            ),
            sharedOrder = order,
        )
        val journalEvents = mutableListOf<Pair<String, Long>>()
        var capturePermitted = true
        var rearmCount = 0

        val job = launch {
            runWakeCommandHandoff(
                wakeWordDetector = detector,
                voiceInputController = controller,
                cuePlayer = cuePlayer(),
                generationId = 7L,
                sessionId = 9L,
                journal = journal(journalEvents),
                routeTranscript = { true },
                onSessionTerminal = { rearmCount++ },
                capturePermitted = { capturePermitted },
            )
        }
        runCurrent()

        // Attempt 1 reaches readiness, then fails without a transcript — normally a retry.
        controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = 1L))
        controller.emit(VoiceInputEvent.Error(VoiceCaptureMode.AlertCommand, "recognition failed", captureSessionId = 1L))
        // The Honor Camera takes the microphone while that attempt is still open.
        capturePermitted = false
        runCurrent()
        job.join()

        assertEquals(
            listOf(1L),
            controller.startCalls,
            "the retry must not take the microphone back from the camera",
        )
        assertEquals(1, rearmCount, "the terminal handoff is still reported exactly once")
    }

    // ── #3057: how a capture ended, as the daily summary counts it ───────────

    /** Runs one handoff. Each entry is the error for one attempt; attempt n uses capture id n. */
    private suspend fun TestScope.captureOutcomeFor(
        errorFor: List<(Long) -> VoiceInputEvent>,
        cancelled: Boolean = false,
        permitted: () -> Boolean = { true },
    ): WakeCaptureOutcome {
        val order = mutableListOf<String>()
        val detector = OrderingDetector(order)
        val controller = RecordingController(
            detectorReleased = { detector.released },
            startResults = errorFor.indices.map { VoiceInputStartResult.Started(it + 1L) }.toMutableList(),
            sharedOrder = order,
        )
        val outcomes = mutableListOf<WakeCaptureOutcome>()
        val job = launch {
            runWakeCommandHandoff(
                wakeWordDetector = detector,
                voiceInputController = controller,
                cuePlayer = cuePlayer(),
                generationId = 7L,
                sessionId = 9L,
                journal = journal(mutableListOf()),
                routeTranscript = { true },
                onSessionTerminal = {},
                isCancelled = { cancelled },
                capturePermitted = permitted,
                onCaptureEnded = { _, outcome -> outcomes += outcome },
            )
        }
        runCurrent()
        errorFor.forEachIndexed { index, error ->
            val id = index + 1L
            controller.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, captureSessionId = id))
            controller.emit(error(id))
            runCurrent()
        }
        job.join()
        return outcomes.single()
    }

    @Test
    fun `silence reported with a category ends as no speech`() = runTest {
        val outcome = captureOutcomeFor(
            listOf { id ->
                VoiceInputEvent.Error(
                    mode = VoiceCaptureMode.AlertCommand,
                    message = "no speech",
                    captureSessionId = id,
                    category = NO_SPEECH_WINDOW_EXHAUSTED,
                )
            },
        )
        assertEquals(WakeCaptureOutcome.NO_SPEECH, outcome)
    }

    @Test
    fun `silence reported with only a message ends as no speech`() = runTest {
        // Sherpa and the native recogniser report silence as a message, with no category.
        val outcome = captureOutcomeFor(
            listOf(
                { id -> VoiceInputEvent.Error(VoiceCaptureMode.AlertCommand, SILENCE_MESSAGE_NATIVE_BLANK_RESULT, captureSessionId = id) },
                { id -> VoiceInputEvent.Error(VoiceCaptureMode.AlertCommand, SILENCE_MESSAGE_NATIVE_BLANK_RESULT, captureSessionId = id) },
            ),
        )
        assertEquals(WakeCaptureOutcome.NO_SPEECH, outcome)
    }

    @Test
    fun `#3127 error 7 after recognised words ends as other, not as no speech`() = runTest {
        val noMatch: (Long) -> VoiceInputEvent = { id ->
            VoiceInputEvent.Error(
                mode = VoiceCaptureMode.AlertCommand,
                message = SILENCE_MESSAGE_NATIVE_BLANK_RESULT,
                captureSessionId = id,
                heardText = "what time",
            )
        }
        assertEquals(WakeCaptureOutcome.OTHER, captureOutcomeFor(listOf(noMatch, noMatch)))
    }

    @Test
    fun `a real recognition failure ends as other, not as silence`() = runTest {
        val outcome = captureOutcomeFor(
            listOf(
                { id -> VoiceInputEvent.Error(VoiceCaptureMode.AlertCommand, "recognition failed", captureSessionId = id) },
                { id -> VoiceInputEvent.Error(VoiceCaptureMode.AlertCommand, "recognition failed", captureSessionId = id) },
            ),
        )
        assertEquals(WakeCaptureOutcome.OTHER, outcome)
    }

    @Test
    fun `stopped without a result after the user cancelled the overlay ends as other`() = runTest {
        val outcome = captureOutcomeFor(
            listOf(
                { id -> VoiceInputEvent.ListeningStopped(VoiceCaptureMode.AlertCommand, captureSessionId = id) },
                { id -> VoiceInputEvent.ListeningStopped(VoiceCaptureMode.AlertCommand, captureSessionId = id) },
            ),
            cancelled = true,
        )
        assertEquals(WakeCaptureOutcome.OTHER, outcome)
    }

    @Test
    fun `stopped without a result and not cancelled ends as no speech`() = runTest {
        val outcome = captureOutcomeFor(
            listOf(
                { id -> VoiceInputEvent.ListeningStopped(VoiceCaptureMode.AlertCommand, captureSessionId = id) },
                { id -> VoiceInputEvent.ListeningStopped(VoiceCaptureMode.AlertCommand, captureSessionId = id) },
            ),
        )
        assertEquals(WakeCaptureOutcome.NO_SPEECH, outcome)
    }

    @Test
    fun `stopped without a result because the mic was taken mid-capture ends as other`() = runTest {
        // Camera or another app takes the mic while the capture is live: it is no longer permitted when it ends.
        var permitted = true
        val outcome = captureOutcomeFor(
            listOf(
                { id ->
                    permitted = false
                    VoiceInputEvent.ListeningStopped(VoiceCaptureMode.AlertCommand, captureSessionId = id)
                },
            ),
            permitted = { permitted },
        )
        assertEquals(WakeCaptureOutcome.OTHER, outcome)
    }

    @Test
    fun `a controller stop that was cancelled by the controller ends as other`() = runTest {
        // A ListeningStopped with cancelled = true means the capture was superseded or its engine released.
        val outcome = captureOutcomeFor(
            listOf(
                { id -> VoiceInputEvent.ListeningStopped(VoiceCaptureMode.AlertCommand, captureSessionId = id, cancelled = true) },
                { id -> VoiceInputEvent.ListeningStopped(VoiceCaptureMode.AlertCommand, captureSessionId = id, cancelled = true) },
            ),
        )
        assertEquals(WakeCaptureOutcome.OTHER, outcome)
    }
}
