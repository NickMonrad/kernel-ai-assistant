package com.kernel.ai.core.voice

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.yield
import kotlin.concurrent.thread
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Android native to asr4all hand-off through [SelectableVoiceInputController] (#1853): the
 * hand-off itself, the speech-progress and session gates, failure surfacing, and the races
 * between a hand-off and stop or a newer start. Runs on a test Main dispatcher with virtual time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SelectableVoiceInputHandoffTest {
    // Unconfined: startListening and collectors run eagerly, so a test's emits can't race a suspended start.
    private val dispatcher = UnconfinedTestDispatcher()
    private val voiceInputPreferences: VoiceInputPreferences = mockk()
    private val selectedEngine = MutableStateFlow(VoiceInputEngine.AndroidNative)
    private val native: NativeAndroidVoiceInputController = mockk()
    private val sherpa: SherpaOnnxVoiceInputController = mockk()
    private val recognitionSupport: AndroidNativeRecognitionSupport = mockk()
    private val nativeEvents = MutableSharedFlow<VoiceInputEvent>(extraBufferCapacity = 64)
    private val asr4allEvents = MutableSharedFlow<VoiceInputEvent>(extraBufferCapacity = 64)
    private val asr4all: Asr4allVoiceInputController = mockk()
    private val sherpaEvents = MutableSharedFlow<VoiceInputEvent>(extraBufferCapacity = 64)
    private val mode = VoiceCaptureMode.AlertCommand

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { voiceInputPreferences.selectedEngine } returns selectedEngine
        every { voiceInputPreferences.allowOnlineSpeechFallback } returns MutableStateFlow(false)
        every { voiceInputPreferences.allowsSherpaRuntime() } returns true
        every { native.events } returns nativeEvents
        every { asr4all.events } returns asr4allEvents
        every { native.stopListeningForSession(any()) } just runs
        every { native.cancelListeningForSession(any()) } just runs
        every { asr4all.stopListeningForSession(any()) } just runs
        every { asr4all.cancelListeningForSession(any()) } just runs
        every { native.stopListening() } just runs
        every { asr4all.stopListening() } just runs
        every { asr4all.supersedeCapture() } just runs
        coEvery { asr4all.releaseEngine() } just runs
        coEvery { asr4all.isAvailable() } returns true
        every { sherpa.events } returns sherpaEvents
        every { sherpa.stopListeningForSession(any()) } just runs
        every { sherpa.cancelListeningForSession(any()) } just runs
        every { sherpa.stopListening() } just runs
        coEvery { sherpa.isSpecAvailable(any()) } returns true
        coEvery { sherpa.startListening(any(), any(), any()) } coAnswers {
            thirdArg<(Long) -> Unit>().invoke(2L)
            VoiceInputStartResult.Started(2L)
        }
        coEvery { native.startListening(any(), any(), any(), any()) } coAnswers {
            thirdArg<(Long) -> Unit>().invoke(1L)
            VoiceInputStartResult.Started(1L)
        }
        coEvery { asr4all.startListening(any(), any(), any()) } coAnswers {
            thirdArg<(Long) -> Unit>().invoke(2L)
            VoiceInputStartResult.Started(2L)
        }
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun controller(heardCallForHelpGate: HeardCallForHelpGate = HeardCallForHelpGate()) = SelectableVoiceInputController(
        voiceInputPreferences = voiceInputPreferences,
        nativeAndroidVoiceInputController = native,
        sherpaOnnxVoiceInputController = sherpa,
        asr4allVoiceInputController = asr4all,
        androidNativeRecognitionSupport = recognitionSupport,
        sttGlossary = SttGlossary.fromJson("""{"entries":[]}"""),
        heardCallForHelpGate = heardCallForHelpGate,
    )

    private fun TestScope.eventsOf(c: SelectableVoiceInputController): MutableList<VoiceInputEvent> {
        val seen = mutableListOf<VoiceInputEvent>()
        backgroundScope.launch { c.events.collect { seen += it } }
        return seen
    }

    private fun TestScope.noticesOf(c: SelectableVoiceInputController): MutableList<VoiceNotice> {
        val notices = mutableListOf<VoiceNotice>()
        backgroundScope.launch { c.notices.collect { notices += it } }
        return notices
    }

    /** asr4all start that emits readiness while starting, as the real controller does. */
    private fun asr4allStartsAs(id: Long) {
        coEvery { asr4all.startListening(any(), any(), any()) } coAnswers {
            thirdArg<(Long) -> Unit>().invoke(id)
            asr4allEvents.emit(VoiceInputEvent.ListeningStarted(mode, id))
            VoiceInputStartResult.Started(id)
        }
    }

    /** asr4all start that never finishes loading; records whether it was cancelled. */
    private fun asr4allLoadHangs(): CompletableDeferred<Boolean> {
        val cancelled = CompletableDeferred<Boolean>()
        coEvery { asr4all.startListening(any(), any(), any()) } coAnswers {
            thirdArg<(Long) -> Unit>().invoke(2L)
            try {
                awaitCancellation()
            } catch (e: CancellationException) {
                cancelled.complete(true)
                throw e
            }
        }
        return cancelled
    }
    /**
     * Simulates an asr4all start whose caller unwinds before NonCancellable mic teardown emits
     * the terminal. A second start can then prove the old terminal cannot clear its owner.
     */
    private fun asr4allLoadHangsUntilTerminal(): Pair<CompletableDeferred<Boolean>, CompletableDeferred<Unit>> {
        val cancelled = CompletableDeferred<Boolean>()
        val allowTerminal = CompletableDeferred<Unit>()
        var sessionId = 1L
        coEvery { asr4all.startListening(any(), any(), any()) } coAnswers {
            val id = ++sessionId
            thirdArg<(Long) -> Unit>().invoke(id)
            if (id == 2L) {
                try {
                    awaitCancellation()
                } catch (e: CancellationException) {
                    cancelled.complete(true)
                    withContext(NonCancellable) {
                        allowTerminal.await()
                        asr4allEvents.emit(VoiceInputEvent.ListeningStopped(mode, id, cancelled = true))
                    }
                    throw e
                }
            } else {
                asr4allEvents.emit(VoiceInputEvent.ListeningStarted(mode, id))
                VoiceInputStartResult.Started(id)
            }
        }
        return cancelled to allowTerminal
    }

    private fun stalled(id: Long) =
        VoiceInputEvent.Error(mode, "Android speech stalled", captureSessionId = id, category = NATIVE_STALLED)

    private fun notReady(id: Long) =
        VoiceInputEvent.Error(mode, "Didn't start", captureSessionId = id, category = NATIVE_NOT_READY)

    @Test
    fun `stall after readiness hands off, keeps the cue single and re-stamps asr4all events`() = runTest(dispatcher) {
        asr4allStartsAs(2L)
        val c = controller()
        val seen = eventsOf(c)
        val notices = noticesOf(c)

        assertEquals(VoiceInputStartResult.Started(1L), c.startListening(mode))
        nativeEvents.emit(VoiceInputEvent.ListeningStarted(mode, 1L))
        nativeEvents.emit(stalled(1L))
        nativeEvents.emit(VoiceInputEvent.ListeningStopped(mode, 1L))
        advanceUntilIdle()
        asr4allEvents.emit(VoiceInputEvent.Transcript(mode, "hello", captureSessionId = 2L))
        advanceUntilIdle()

        // Native readiness once; asr4all readiness suppressed; native error and stop dropped.
        assertEquals(
            listOf(
                VoiceInputEvent.ListeningStarted(mode, 1L),
                VoiceInputEvent.Transcript(mode, "hello", captureSessionId = 1L),
            ),
            seen,
        )
        verify(exactly = 1) { native.stopListening() }
        assertEquals(listOf(VoiceNotice(1L, ASR4ALL_STALL_NOTICE)), notices)
    }

    @Test
    fun `native that never became ready hands off and asr4all readiness plays the cue`() = runTest(dispatcher) {
        asr4allStartsAs(2L)
        val c = controller()
        val seen = eventsOf(c)
        val notices = noticesOf(c)

        c.startListening(mode)
        nativeEvents.emit(notReady(1L))
        advanceUntilIdle()

        assertEquals(listOf(VoiceInputEvent.ListeningStarted(mode, 1L)), seen)
        assertEquals(listOf(VoiceNotice(1L, ASR4ALL_START_NOTICE)), notices)
    }

    @Test
    fun `stall before readiness with the offline model ready hands off and asks the user to repeat (#2944)`() =
        runTest(dispatcher) {
            asr4allStartsAs(2L)
            val c = controller()
            val seen = eventsOf(c)
            val notices = noticesOf(c)

            c.startListening(mode)
            nativeEvents.emit(stalled(1L))
            advanceUntilIdle()

            coVerify(exactly = 1) { asr4all.startListening(mode, any(), any()) }
            assertEquals(listOf(VoiceNotice(1L, ASR4ALL_STALL_NOTICE)), notices)
            assertFalse(seen.contains(stalled(1L)))
        }

    @Test
    fun `stall with the offline model not ready is surfaced and starts no asr4all (#2944)`() = runTest(dispatcher) {
        coEvery { asr4all.isAvailable() } returns false
        val c = controller()
        val seen = eventsOf(c)
        val notices = noticesOf(c)

        c.startListening(mode)
        nativeEvents.emit(stalled(1L))
        advanceUntilIdle()

        assertTrue(seen.contains(stalled(1L)))
        assertEquals(emptyList<VoiceNotice>(), notices)
        coVerify(exactly = 0) { asr4all.startListening(any(), any(), any()) }
    }

    /** Stall after speech: the user spoke and no result came (#2944). Category set by the native controller. */
    private fun afterSpeechStall(id: Long) =
        VoiceInputEvent.Error(
            mode,
            "Android speech recognition stopped responding before it returned a result.",
            captureSessionId = id,
            category = NATIVE_STALLED_AFTER_SPEECH,
        )

    // #2944 owner decision: release builds also hand a pre-speech stall to the offline model when it is ready.
    @Test
    fun `release stall before speech hands off to the offline model when it is ready (#2944)`() = runTest(dispatcher) {
        every { voiceInputPreferences.allowsSherpaRuntime() } returns false
        asr4allStartsAs(2L)
        val c = controller()
        val seen = eventsOf(c)
        val notices = noticesOf(c)

        c.startListening(mode)
        nativeEvents.emit(stalled(1L))
        advanceUntilIdle()

        coVerify(exactly = 1) { asr4all.startListening(mode, any(), any()) }
        assertEquals(listOf(VoiceNotice(1L, ASR4ALL_STALL_NOTICE)), notices)
        assertFalse(seen.contains(stalled(1L)))
    }

    @Test
    fun `release stall before speech is surfaced when the offline model is not ready (#2944)`() = runTest(dispatcher) {
        every { voiceInputPreferences.allowsSherpaRuntime() } returns false
        coEvery { asr4all.isAvailable() } returns false
        val c = controller()
        val seen = eventsOf(c)

        c.startListening(mode)
        nativeEvents.emit(stalled(1L))
        advanceUntilIdle()

        assertTrue(seen.contains(stalled(1L)))
        coVerify(exactly = 0) { asr4all.startListening(any(), any(), any()) }
    }

    // #2944 owner decision: a stall after speech hands off to the offline model when it is ready, with "Please say that again".
    @Test
    fun `stall after speech hands off to the offline model and asks the user to repeat (#2944)`() = runTest(dispatcher) {
        asr4allStartsAs(2L)
        val c = controller()
        val seen = eventsOf(c)
        val notices = noticesOf(c)

        c.startListening(mode)
        nativeEvents.emit(VoiceInputEvent.SpeechDetected(mode, 1L))
        nativeEvents.emit(afterSpeechStall(1L))
        advanceUntilIdle()

        coVerify(exactly = 1) { asr4all.startListening(mode, any(), any()) }
        assertEquals(listOf(VoiceNotice(1L, ASR4ALL_STALL_NOTICE)), notices)
        assertFalse(seen.contains(afterSpeechStall(1L)))
    }

    /** One capture that stalls after [heard]: the errors the screen gets, and how often the offline recogniser starts. */
    private suspend fun TestScope.stallAfter(heard: String?, gate: HeardCallForHelpGate, offlineStarts: Int): List<VoiceInputEvent> {
        asr4allStartsAs(2L)
        val c = controller(gate)
        val seen = eventsOf(c)
        c.startListening(mode)
        nativeEvents.emit(VoiceInputEvent.SpeechDetected(mode, 1L))
        nativeEvents.emit(afterSpeechStall(1L).copy(heardText = heard))
        advanceUntilIdle()
        coVerify(exactly = offlineStarts) { asr4all.startListening(any(), any(), any()) }
        return seen.filterIsInstance<VoiceInputEvent.Error>()
    }

    private val callForHelp = { heard: String, sessionId: Long -> heard == "call 111" && sessionId == 1L }

    @Test
    fun `a call for help in the words of a stall goes to the screen and not to the offline recogniser (#2877)`() = runTest(dispatcher) {
        val gate = HeardCallForHelpGate().apply { register("screen", callForHelp) }

        assertEquals(listOf(afterSpeechStall(1L).copy(heardText = "call 111")), stallAfter("call 111", gate, offlineStarts = 0))
    }

    @Test
    fun `other words of a stall still go on with the offline recogniser (#2877)`() = runTest(dispatcher) {
        val gate = HeardCallForHelpGate().apply { register("screen", callForHelp) }

        assertEquals(emptyList<VoiceInputEvent>(), stallAfter("Check the test", gate, offlineStarts = 1))
    }

    @Test
    fun `without the offline model only a call for help keeps its words (#2877)`() = runTest(dispatcher) {
        coEvery { asr4all.isAvailable() } returns false
        val gate = HeardCallForHelpGate().apply { register("screen", callForHelp) }

        assertEquals(listOf(afterSpeechStall(1L).copy(heardText = "call 111")), stallAfter("call 111", gate, offlineStarts = 0))
        assertEquals(listOf(afterSpeechStall(1L)), stallAfter("call mum", gate, offlineStarts = 0))
    }

    @Test
    fun `error 7 keeps its words, whatever they are (#2877, #3127)`() = runTest(dispatcher) {
        val c = controller()
        val seen = eventsOf(c)
        val noMatch = VoiceInputEvent.Error(mode, SILENCE_MESSAGE_NATIVE_NO_MATCH, captureSessionId = 1L, heardText = "call mum")
        c.startListening(mode)
        nativeEvents.emit(noMatch)
        advanceUntilIdle()

        assertTrue(seen.contains(noMatch))
    }

    @Test
    fun `a stall without words does not ask the gate (#2877)`() = runTest(dispatcher) {
        val gate = HeardCallForHelpGate().apply { register("screen") { _, _ -> true } }

        assertEquals(emptyList<VoiceInputEvent>(), stallAfter(null, gate, offlineStarts = 1))
    }

    @Test
    fun `without a screen that is still there the hand-off goes on (#2877)`() = runTest(dispatcher) {
        val gate = HeardCallForHelpGate().apply {
            register("screen", callForHelp)
            unregister("screen")
        }

        assertEquals(emptyList<VoiceInputEvent>(), stallAfter("call 111", gate, offlineStarts = 1))
    }

    @Test
    fun `the free-text mark reaches the native capture through the selector (#2877)`() = runTest(dispatcher) {
        val marks = mutableListOf<Boolean>()
        coEvery { native.startListening(any(), any(), any(), any()) } coAnswers {
            marks += kotlin.coroutines.coroutineContext[FreeTextAnswer] != null
            thirdArg<(Long) -> Unit>().invoke(1L)
            VoiceInputStartResult.Started(1L)
        }
        val c = controller()

        withFreeTextAnswer(freeText = true) { c.startListening(VoiceCaptureMode.SlotReply) }
        withFreeTextAnswer(freeText = false) { c.startListening(VoiceCaptureMode.SlotReply) }

        assertEquals(listOf(true, false), marks)
    }

    @Test
    fun `stall after speech with the offline model not ready is surfaced with no offline start (#2944)`() =
        runTest(dispatcher) {
            coEvery { asr4all.isAvailable() } returns false
            val c = controller()
            val seen = eventsOf(c)
            val notices = noticesOf(c)

            c.startListening(mode)
            nativeEvents.emit(VoiceInputEvent.SpeechDetected(mode, 1L))
            nativeEvents.emit(afterSpeechStall(1L))
            advanceUntilIdle()

            assertTrue(seen.contains(afterSpeechStall(1L)))
            assertEquals(emptyList<VoiceNotice>(), notices)
            coVerify(exactly = 0) { asr4all.startListening(any(), any(), any()) }
        }

    @Test
    fun `pre-speech stall after speech progress keeps the pre-speech rule and is surfaced (#2944)`() =
        runTest(dispatcher) {
            val c = controller()
            val seen = eventsOf(c)

            c.startListening(mode)
            nativeEvents.emit(VoiceInputEvent.SpeechDetected(mode, 1L))
            nativeEvents.emit(stalled(1L))
            advanceUntilIdle()

            assertTrue(seen.contains(stalled(1L)))
            coVerify(exactly = 0) { asr4all.startListening(any(), any(), any()) }
        }

    @Test
    fun `a recognizer-reported error after speech is never handed off (#2944)`() = runTest(dispatcher) {
        asr4allStartsAs(2L)
        val c = controller()
        val seen = eventsOf(c)

        c.startListening(mode)
        nativeEvents.emit(VoiceInputEvent.SpeechDetected(mode, 1L))
        val noMatch = VoiceInputEvent.Error(mode, "No match", captureSessionId = 1L, category = null)
        nativeEvents.emit(noMatch)
        advanceUntilIdle()

        assertTrue(seen.contains(noMatch))
        coVerify(exactly = 0) { asr4all.startListening(any(), any(), any()) }
    }

    @Test
    fun `the offline model's own stall is surfaced and never handed back to native (#2944)`() = runTest(dispatcher) {
        asr4allStartsAs(2L)
        val c = controller()
        val seen = eventsOf(c)

        c.startListening(mode)
        nativeEvents.emit(afterSpeechStall(1L))
        advanceUntilIdle()
        val offlineStall = VoiceInputEvent.Error(mode, "offline stalled", captureSessionId = 2L, category = NATIVE_STALLED)
        asr4allEvents.emit(offlineStall)
        advanceUntilIdle()

        assertTrue(seen.contains(VoiceInputEvent.Error(mode, "offline stalled", captureSessionId = 1L, category = NATIVE_STALLED)))
        coVerify(exactly = 1) { asr4all.startListening(any(), any(), any()) }
        coVerify(exactly = 1) { native.startListening(any(), any(), any(), any()) }
    }

    @Test
    fun `a late native result after the hand-off is ignored so no command runs twice (#2944)`() = runTest(dispatcher) {
        asr4allStartsAs(2L)
        val c = controller()
        val seen = eventsOf(c)

        c.startListening(mode)
        nativeEvents.emit(afterSpeechStall(1L))
        advanceUntilIdle()
        nativeEvents.emit(VoiceInputEvent.Transcript(mode, "late native text", captureSessionId = 1L))
        advanceUntilIdle()

        assertFalse(seen.any { it is VoiceInputEvent.Transcript && it.text == "late native text" })
    }

    /**
     * asr4all start that returns first, and whose readiness is emitted afterwards. On a device, asr4all opens the mic and
     * emits ListeningStarted before the model load ends, and the hand-off holds those events until the load ends. So the
     * readiness that reaches the screens comes after the load, which this helper models.
     */
    private fun asr4allStartsSilently(id: Long) {
        coEvery { asr4all.startListening(any(), any(), any()) } coAnswers {
            thirdArg<(Long) -> Unit>().invoke(id)
            VoiceInputStartResult.Started(id)
        }
    }

    @Test
    fun `after a stall after speech the offline model's readiness reaches consumers so the UI shows Listening again (#2944)`() =
        runTest(dispatcher) {
            asr4allStartsSilently(2L)
            val c = controller()
            val seen = eventsOf(c)

            c.startListening(mode)
            nativeEvents.emit(VoiceInputEvent.ListeningStarted(mode, 1L))
            nativeEvents.emit(VoiceInputEvent.SpeechDetected(mode, 1L))
            nativeEvents.emit(VoiceInputEvent.SpeechEnded(mode, 1L))
            nativeEvents.emit(afterSpeechStall(1L))
            advanceUntilIdle()
            asr4allEvents.emit(VoiceInputEvent.ListeningStarted(mode, 2L))
            advanceUntilIdle()

            assertEquals(
                listOf(
                    VoiceInputEvent.ListeningStarted(mode, 1L),
                    VoiceInputEvent.SpeechDetected(mode, 1L),
                    VoiceInputEvent.SpeechEnded(mode, 1L),
                    VoiceInputEvent.ListeningStarted(mode, 1L),
                ),
                seen,
            )
        }

    @Test
    fun `cancel while the offline model loads after a stall after speech starts nothing (#2944)`() = runTest(dispatcher) {
        val cancelled = asr4allLoadHangs()
        val c = controller()
        val seen = eventsOf(c)
        val notices = noticesOf(c)

        c.startListening(mode)
        nativeEvents.emit(VoiceInputEvent.ListeningStarted(mode, 1L))
        nativeEvents.emit(VoiceInputEvent.SpeechDetected(mode, 1L))
        nativeEvents.emit(afterSpeechStall(1L))
        advanceUntilIdle()
        c.stopListening()
        advanceUntilIdle()

        assertTrue(cancelled.await())
        assertEquals(emptyList<VoiceNotice>(), notices)
        assertEquals(1, seen.count { it is VoiceInputEvent.ListeningStarted })
        assertFalse(seen.any { it is VoiceInputEvent.Error })
    }

    // #2944: the hand-off is the request's one retry. A retry start never hands off, so a request listens at most twice.
    @Test
    fun `a retry start that stalls after speech ends with the error and starts no offline model (#2944)`() =
        runTest(dispatcher) {
            asr4allStartsAs(2L)
            val c = controller()
            val seen = eventsOf(c)

            withVoiceRetryAttempt(retry = true) { c.startListening(mode) }
            nativeEvents.emit(VoiceInputEvent.SpeechDetected(mode, 1L))
            nativeEvents.emit(afterSpeechStall(1L))
            advanceUntilIdle()

            assertTrue(seen.contains(afterSpeechStall(1L)))
            coVerify(exactly = 0) { asr4all.startListening(any(), any(), any()) }
        }

    @Test
    fun `a retry start that stalls before speech ends with the error and starts no offline model (#2944)`() =
        runTest(dispatcher) {
            asr4allStartsAs(2L)
            val c = controller()
            val seen = eventsOf(c)

            withVoiceRetryAttempt(retry = true) { c.startListening(mode) }
            nativeEvents.emit(stalled(1L))
            advanceUntilIdle()

            assertTrue(seen.contains(stalled(1L)))
            coVerify(exactly = 0) { asr4all.startListening(any(), any(), any()) }
        }

    @Test
    fun `the retry marker ends with its start, so the next first listen may still hand off (#2944)`() = runTest(dispatcher) {
        asr4allStartsAs(2L)
        val c = controller()

        withVoiceRetryAttempt(retry = true) { c.startListening(mode) }
        nativeEvents.emit(VoiceInputEvent.ListeningStopped(mode, 1L))
        advanceUntilIdle()
        c.startListening(mode)
        nativeEvents.emit(afterSpeechStall(1L))
        advanceUntilIdle()

        coVerify(exactly = 1) { asr4all.startListening(any(), any(), any()) }
    }

    @Test
    fun `cancel during a stall after speech starts no offline model (#2944)`() = runTest(dispatcher) {
        asr4allStartsAs(2L)
        val c = controller()

        c.startListening(mode)
        nativeEvents.emit(VoiceInputEvent.SpeechDetected(mode, 1L))
        c.stopListening()
        nativeEvents.emit(afterSpeechStall(1L))
        advanceUntilIdle()

        coVerify(exactly = 0) { asr4all.startListening(any(), any(), any()) }
    }

    @Test
    fun `failed hand-off surfaces the native error and stop, and leaves native active`() = runTest(dispatcher) {
        coEvery { asr4all.startListening(any(), any(), any()) } returns VoiceInputStartResult.Unavailable("no model")
        val c = controller()
        val seen = eventsOf(c)
        val notices = noticesOf(c)

        c.startListening(mode)
        nativeEvents.emit(stalled(1L))
        nativeEvents.emit(VoiceInputEvent.ListeningStopped(mode, 1L))
        advanceUntilIdle()

        assertEquals(listOf(stalled(1L), VoiceInputEvent.ListeningStopped(mode, 1L)), seen)
        assertTrue(notices.isEmpty())
    }

    @Test
    fun `exception inside the hand-off still delivers the native error`() = runTest(dispatcher) {
        coEvery { asr4all.isAvailable() } throws IllegalStateException("storage gone")
        val c = controller()
        val seen = eventsOf(c)

        c.startListening(mode)
        nativeEvents.emit(stalled(1L))
        nativeEvents.emit(VoiceInputEvent.ListeningStopped(mode, 1L))
        advanceUntilIdle()

        assertEquals(listOf(stalled(1L), VoiceInputEvent.ListeningStopped(mode, 1L)), seen)
    }

    @Test
    fun `exception while tearing native down still delivers the native error`() = runTest(dispatcher) {
        val c = controller()
        val seen = eventsOf(c)
        c.startListening(mode)
        every { native.stopListening() } throws IllegalStateException("binder died")

        nativeEvents.emit(stalled(1L))
        advanceUntilIdle()

        assertEquals(listOf(stalled(1L)), seen)
        coVerify(exactly = 0) { asr4all.startListening(any(), any(), any()) }
    }

    @Test
    fun `stop during the teardown settle never starts asr4all`() = runTest(dispatcher) {
        val c = controller()
        val seen = eventsOf(c)
        val notices = noticesOf(c)

        c.startListening(mode)
        nativeEvents.emit(stalled(1L))
        advanceTimeBy(NATIVE_TEARDOWN_SETTLE_MS / 2)
        c.stopListening(1L)
        advanceUntilIdle()

        coVerify(exactly = 0) { asr4all.startListening(any(), any(), any()) }
        assertTrue(seen.none { it is VoiceInputEvent.Error })
        assertTrue(notices.isEmpty())
    }

    @Test
    fun `stop from another thread during the asr4all load cancels the load`() = runTest(dispatcher) {
        val loadCancelled = asr4allLoadHangs()
        val c = controller()
        val seen = eventsOf(c)
        val notices = noticesOf(c)

        c.startListening(mode)
        nativeEvents.emit(stalled(1L))
        advanceUntilIdle() // the hand-off is now waiting on the asr4all load

        thread(name = "not-main") { c.cancelListening(1L) }.join()
        advanceUntilIdle()

        assertTrue(loadCancelled.isCompleted)
        assertTrue(seen.none { it is VoiceInputEvent.Error })
        assertTrue(notices.isEmpty())
        // A cancelled in-flight asr4all admission retires through its own matched terminal.
        asr4allEvents.emit(VoiceInputEvent.ListeningStopped(mode, 2L, cancelled = true))
        advanceUntilIdle()
        assertEquals(
            listOf(VoiceInputEvent.ListeningStopped(mode, 1L, cancelled = true)),
            seen,
        )
    }

    @Test
    fun `handoff admission stays owned through scoped stop until asr4all releases mic and focus`() =
        runTest(dispatcher) {
            val c = controller()
            val seen = eventsOf(c)
            val release = CompletableDeferred<Unit>()
            val order = mutableListOf<String>()
            val scopedStops = mutableListOf<Long>()
            val nativeStops = mutableListOf<Long>()
            var releaseScheduled = false

            fun requestAsr4allRelease() {
                if (releaseScheduled) return
                releaseScheduled = true
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    release.await()
                    order += "mic-released"
                    order += "focus-released"
                    asr4allEvents.emit(
                        VoiceInputEvent.ListeningStopped(mode, 2L, cancelled = true),
                    )
                }
            }

            every { native.stopListeningForSession(any()) } answers {
                nativeStops += firstArg<Long>()
            }
            every { asr4all.stopListeningForSession(any()) } answers {
                scopedStops += firstArg<Long>()
                requestAsr4allRelease()
            }
            coEvery { asr4all.startListening(any(), any(), any()) } coAnswers {
                thirdArg<(Long) -> Unit>().invoke(2L)
                asr4allEvents.emit(VoiceInputEvent.ListeningStarted(mode, 2L))
                c.stopListening(1L)
                nativeEvents.emit(VoiceInputEvent.ListeningStopped(mode, 1L))
                VoiceInputStartResult.Started(2L)
            }

            c.startListening(mode)
            nativeEvents.emit(stalled(1L))
            advanceTimeBy(NATIVE_TEARDOWN_SETTLE_MS)
            advanceUntilIdle()

            assertEquals(listOf(2L), scopedStops)
            assertTrue(nativeStops.isEmpty())
            assertTrue(c.captureActivity.value)
            assertTrue(seen.none { it is VoiceInputEvent.ListeningStopped })

            release.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("mic-released", "focus-released"), order)
            assertEquals(
                listOf(VoiceInputEvent.ListeningStopped(mode, 1L, cancelled = true)),
                seen.filterIsInstance<VoiceInputEvent.ListeningStopped>(),
            )
            assertFalse(c.captureActivity.value)
        }

    @Test
    fun `stop after asr4all started but before the hand-off commits stops asr4all`() = runTest(dispatcher) {
        val c = controller()
        val notices = noticesOf(c)
        val seen = eventsOf(c)
        every { asr4all.cancelListeningForSession(2L) } answers {
            asr4allEvents.tryEmit(VoiceInputEvent.ListeningStopped(mode, 2L, cancelled = true))
        }
        coEvery { asr4all.startListening(any(), any(), any()) } coAnswers {
            thirdArg<(Long) -> Unit>().invoke(2L)
            c.stopListening(1L) // lands after asr4all opened the microphone
            VoiceInputStartResult.Started(2L)
        }

        c.startListening(mode)
        nativeEvents.emit(stalled(1L))
        advanceUntilIdle()

        coVerify { asr4all.cancelListeningForSession(2L) }
        verify(exactly = 1) { asr4all.stopListeningForSession(2L) }
        verify(exactly = 0) { asr4all.stopListening() }
        assertEquals(
            listOf(VoiceInputEvent.ListeningStopped(mode, 1L, cancelled = true)),
            seen.filterIsInstance<VoiceInputEvent.ListeningStopped>(),
        )
        assertTrue(notices.isEmpty())
    }

    @Test
    fun `newer start supersedes a hand-off in flight without deadlock`() = runTest(dispatcher) {
        val loadCancelled = asr4allLoadHangs()
        val c = controller()
        every { asr4all.stopListeningForSession(2L) } answers {
            asr4allEvents.tryEmit(VoiceInputEvent.ListeningStopped(mode, 2L, cancelled = true))
        }
        val notices = noticesOf(c)
        val seen = eventsOf(c)

        c.startListening(mode)
        nativeEvents.emit(stalled(1L))
        advanceUntilIdle()

        coEvery { native.startListening(any(), any(), any(), any()) } coAnswers {
            thirdArg<(Long) -> Unit>().invoke(3L)
            VoiceInputStartResult.Started(3L)
        }
        val second = async { c.startListening(mode) }
        advanceUntilIdle()

        assertEquals(VoiceInputStartResult.Started(3L), second.await())
        assertTrue(loadCancelled.isCompleted)
        assertTrue(notices.isEmpty())
        assertTrue(seen.none { it is VoiceInputEvent.Error })
    }

    @Test
    fun `stale native error from an earlier session is never handed off`() = runTest(dispatcher) {
        val c = controller()
        every { native.stopListeningForSession(1L) } answers {
            nativeEvents.tryEmit(VoiceInputEvent.ListeningStopped(mode, 1L))
        }
        val seen = eventsOf(c)

        c.startListening(mode)
        coEvery { native.startListening(any(), any(), any(), any()) } coAnswers {
            thirdArg<(Long) -> Unit>().invoke(3L)
            VoiceInputStartResult.Started(3L)
        }
        c.startListening(mode)
        nativeEvents.emit(stalled(1L))
        advanceUntilIdle()

        assertEquals(
            listOf(VoiceInputEvent.ListeningStopped(mode, 1L, cancelled = true)),
            seen.filterIsInstance<VoiceInputEvent.ListeningStopped>(),
        )
        assertTrue(seen.none { it is VoiceInputEvent.Error })
        coVerify(exactly = 0) { asr4all.startListening(any(), any(), any()) }
        verify(exactly = 0) { native.stopListening() }
    }

    @Test
    fun `native start failure falls back at start, routes asr4all readiness and replays the note`() =
        runTest(dispatcher) {
            coEvery { native.startListening(any(), any(), any(), any()) } returns VoiceInputStartResult.Unavailable("no service")
            asr4allStartsAs(2L)
            val c = controller()
            val seen = eventsOf(c)

            assertEquals(VoiceInputStartResult.Started(2L), c.startListening(mode))
            advanceUntilIdle()

            assertEquals(listOf(VoiceInputEvent.ListeningStarted(mode, 2L)), seen)
            // Subscribed only after the start returned: the replayed note is still delivered.
            assertEquals(ASR4ALL_START_NOTICE, c.noticesFor(2L).first())
            assertEquals(ASR4ALL_START_NOTICE, c.latestNoticeFor(2L))
        }

    @Test
    fun `native cancelled stop from a failed start is held until asr4all settles`() =
        runTest(dispatcher) {
            coEvery { native.startListening(any(), any(), any(), any()) } coAnswers {
                thirdArg<(Long) -> Unit>().invoke(101L)
                nativeEvents.emit(VoiceInputEvent.ListeningStopped(mode, 101L, cancelled = true))
                VoiceInputStartResult.Unavailable("native failed")
            }
            asr4allStartsAs(202L)
            val c = controller()
            val seen = eventsOf(c)

            assertEquals(VoiceInputStartResult.Started(202L), c.startListening(mode))
            advanceUntilIdle()

            // Consumers treat any cancelled stop as ending the capture: the superseded native stop must not reach them.
            assertEquals(listOf(VoiceInputEvent.ListeningStarted(mode, 202L)), seen)
        }

    @Test
    fun `late native cancelled stop after asr4all takes over is never emitted`() =
        runTest(dispatcher) {
            coEvery { native.startListening(any(), any(), any(), any()) } coAnswers {
                thirdArg<(Long) -> Unit>().invoke(101L)
                VoiceInputStartResult.Unavailable("native failed")
            }
            asr4allStartsAs(202L)
            val c = controller()
            val seen = eventsOf(c)

            assertEquals(VoiceInputStartResult.Started(202L), c.startListening(mode))
            nativeEvents.emit(VoiceInputEvent.ListeningStopped(mode, 101L, cancelled = true))
            advanceUntilIdle()

            assertEquals(listOf(VoiceInputEvent.ListeningStarted(mode, 202L)), seen)
        }

    @Test
    fun `a previous capture whose backend never settles is retired so the next start proceeds`() =
        runTest(dispatcher) {
            val c = controller()
            assertEquals(VoiceInputStartResult.Started(1L), c.startListening(mode))
            coEvery { native.startListening(any(), any(), any(), any()) } coAnswers {
                thirdArg<(Long) -> Unit>().invoke(2L)
                VoiceInputStartResult.Started(2L)
            }

            // Session 1's backend never emits its terminal, so its teardown never completes.
            val second = async { c.startListening(mode) }
            advanceTimeBy(BACKEND_TEARDOWN_TIMEOUT_MS - 1)
            runCurrent()
            assertFalse(second.isCompleted)
            advanceTimeBy(1)
            runCurrent()

            assertTrue(second.isCompleted, "the next start must not wait on a wedged backend forever")
            assertEquals(VoiceInputStartResult.Started(2L), second.await())
        }

    @Test
    fun `a wedged asr4all after a native hand-off is retired by owner so the next start proceeds`() =
        runTest(dispatcher) {
            asr4allStartsAs(2L)
            val c = controller()
            val seen = eventsOf(c)
            assertEquals(VoiceInputStartResult.Started(1L), c.startListening(mode))
            nativeEvents.emit(VoiceInputEvent.ListeningStarted(mode, 1L))
            nativeEvents.emit(stalled(1L))
            nativeEvents.emit(VoiceInputEvent.ListeningStopped(mode, 1L))
            advanceUntilIdle()
            // The hand-off re-keys the admission under owner 1 with backend id 2. asr4all never settles.
            coEvery { native.startListening(any(), any(), any(), any()) } coAnswers {
                thirdArg<(Long) -> Unit>().invoke(3L)
                VoiceInputStartResult.Started(3L)
            }

            val second = async { c.startListening(mode) }
            advanceTimeBy(BACKEND_TEARDOWN_TIMEOUT_MS - 1)
            runCurrent()
            assertFalse(second.isCompleted)
            advanceTimeBy(1)
            runCurrent()

            // Pre-fix, retirement looked up backend id 2 and found nothing, so the loop waited again.
            assertTrue(second.isCompleted, "a wedged hand-off backend must be retired after one bounded wait")
            assertTrue(second.await() is VoiceInputStartResult.Started)
            // The synthetic stop is keyed by owner 1, not by the asr4all backend id 2.
            assertEquals(
                listOf(VoiceInputEvent.ListeningStopped(mode, 1L, cancelled = true)),
                seen.filterIsInstance<VoiceInputEvent.ListeningStopped>(),
            )
            // The late asr4all terminal for backend id 2 is dropped with its retired admission.
            asr4allEvents.emit(VoiceInputEvent.ListeningStopped(mode, 2L))
            advanceUntilIdle()
            assertEquals(
                listOf(VoiceInputEvent.ListeningStopped(mode, 1L, cancelled = true)),
                seen.filterIsInstance<VoiceInputEvent.ListeningStopped>(),
            )
        }

    @Test
    fun `a wedged hand-off retirement stops mic arbitration under the backend id that started the capture`() =
        runTest(dispatcher) {
            asr4allStartsAs(2L)
            val c = controller()
            val lifecycle = mutableListOf<VoiceInputEvent>()
            backgroundScope.launch { c.micLifecycleEvents.collect { lifecycle += it } }
            assertEquals(VoiceInputStartResult.Started(1L), c.startListening(mode))
            nativeEvents.emit(VoiceInputEvent.ListeningStarted(mode, 1L))
            nativeEvents.emit(stalled(1L))
            nativeEvents.emit(VoiceInputEvent.ListeningStopped(mode, 1L))
            advanceUntilIdle()
            coEvery { native.startListening(any(), any(), any(), any()) } coAnswers {
                thirdArg<(Long) -> Unit>().invoke(3L)
                VoiceInputStartResult.Started(3L)
            }

            val second = async { c.startListening(mode) }
            advanceTimeBy(BACKEND_TEARDOWN_TIMEOUT_MS)
            runCurrent()
            advanceUntilIdle()

            assertTrue(second.isCompleted)
            // The asr4all Started reported backend id 2, which is the id the wake gate holds as its owner.
            // The synthetic stop must name id 2; owner id 1 would never release the gate.
            assertEquals(VoiceInputEvent.ListeningStopped(mode, 2L, cancelled = true), lifecycle.last())
        }

    @Test
    fun `a retired wedged capture gets one synthetic cancelled stop and its late terminal is dropped`() =
        runTest(dispatcher) {
            val c = controller()
            val seen = eventsOf(c)
            assertEquals(VoiceInputStartResult.Started(1L), c.startListening(mode))
            nativeEvents.emit(VoiceInputEvent.ListeningStarted(mode, 1L))
            coEvery { native.startListening(any(), any(), any(), any()) } coAnswers {
                thirdArg<(Long) -> Unit>().invoke(2L)
                VoiceInputStartResult.Started(2L)
            }

            // Session 1 never emits its terminal. Retirement must tell consumers it ended.
            val second = async { c.startListening(mode) }
            advanceTimeBy(BACKEND_TEARDOWN_TIMEOUT_MS)
            runCurrent()
            assertTrue(second.isCompleted)
            assertEquals(
                listOf(VoiceInputEvent.ListeningStopped(mode, 1L, cancelled = true)),
                seen.filterIsInstance<VoiceInputEvent.ListeningStopped>(),
            )

            // The backend's late, uncancelled terminal must not duplicate the stop.
            nativeEvents.emit(VoiceInputEvent.ListeningStopped(mode, 1L))
            advanceUntilIdle()
            assertEquals(
                listOf(VoiceInputEvent.ListeningStopped(mode, 1L, cancelled = true)),
                seen.filterIsInstance<VoiceInputEvent.ListeningStopped>(),
            )
        }

    @Test
    fun `a backend terminal that lands at the wedge timeout retires the admission without a synthetic stop`() =
        runTest(dispatcher) {
            val c = controller()
            val seen = eventsOf(c)
            assertEquals(VoiceInputStartResult.Started(1L), c.startListening(mode))
            nativeEvents.emit(VoiceInputEvent.ListeningStarted(mode, 1L))
            coEvery { native.startListening(any(), any(), any(), any()) } coAnswers {
                thirdArg<(Long) -> Unit>().invoke(2L)
                VoiceInputStartResult.Started(2L)
            }
            // The wedged backend's terminal lands just after its timeout. It retires the admission
            // first, so the timed-out retirement finds nothing and must not emit a second stop.
            c.beforeWedgedRetireForTest = {
                nativeEvents.emit(VoiceInputEvent.ListeningStopped(mode, 1L))
                // Routing is asynchronous: wait until the terminal has retired owner 1, so the timed-out retirement runs second.
                c.awaitCaptureTeardown(1L)
            }

            val second = async { c.startListening(mode) }
            advanceTimeBy(BACKEND_TEARDOWN_TIMEOUT_MS)
            runCurrent()
            advanceUntilIdle()

            assertTrue(second.isCompleted)
            assertEquals(
                listOf(VoiceInputEvent.ListeningStopped(mode, 1L, cancelled = true)),
                seen.filterIsInstance<VoiceInputEvent.ListeningStopped>(),
            )
        }

    @Test
    fun `a throw from the native start releases its held terminal and the fallback slot`() = runTest(dispatcher) {
        val c = controller()
        val seen = eventsOf(c)
        coEvery { native.startListening(any(), any(), any(), any()) } coAnswers {
            thirdArg<(Long) -> Unit>().invoke(1L)
            // The native stop is held while the fallback would decide; the throw must not strand it.
            nativeEvents.emit(VoiceInputEvent.ListeningStopped(mode, 1L, cancelled = true))
            throw IllegalStateException("binder died")
        }

        val failure = runCatching { c.startListening(mode) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException, "the native throw must reach the caller")
        advanceUntilIdle()
        assertEquals(
            listOf(VoiceInputEvent.ListeningStopped(mode, 1L, cancelled = true)),
            seen.filterIsInstance<VoiceInputEvent.ListeningStopped>(),
        )
    }

    @Test
    fun `caller cancel during native fallback releases the held native terminal`() = runTest(dispatcher) {
        val cancelledLoad = asr4allLoadHangs()
        val c = controller()
        val seen = eventsOf(c)
        coEvery { native.startListening(any(), any(), any(), any()) } coAnswers {
            thirdArg<(Long) -> Unit>().invoke(1L)
            // The native stop is held while the asr4all fallback decides.
            nativeEvents.emit(VoiceInputEvent.ListeningStopped(mode, 1L, cancelled = true))
            VoiceInputStartResult.Unavailable("Android speech unavailable")
        }

        val start = async { c.startListening(mode) }
        advanceUntilIdle()
        assertTrue(seen.none { it is VoiceInputEvent.ListeningStopped }, "the native stop stays held mid-fallback")
        start.cancel()
        advanceUntilIdle()

        assertTrue(cancelledLoad.await())
        assertEquals(
            listOf(VoiceInputEvent.ListeningStopped(mode, 1L, cancelled = true)),
            seen.filterIsInstance<VoiceInputEvent.ListeningStopped>(),
        )
    }

    @Test
    fun `a newer start supersedes a native fallback still loading asr4all`() = runTest(dispatcher) {
        val loadCancelled = asr4allLoadHangs()
        val c = controller()
        every { asr4all.stopListeningForSession(2L) } answers {
            asr4allEvents.tryEmit(VoiceInputEvent.ListeningStopped(mode, 2L, cancelled = true))
        }
        var nativeCalls = 0
        coEvery { native.startListening(any(), any(), any(), any()) } coAnswers {
            if (++nativeCalls == 1) {
                thirdArg<(Long) -> Unit>().invoke(1L)
                nativeEvents.emit(VoiceInputEvent.ListeningStopped(mode, 1L, cancelled = true))
                VoiceInputStartResult.Unavailable("Android speech unavailable")
            } else {
                thirdArg<(Long) -> Unit>().invoke(3L)
                VoiceInputStartResult.Started(3L)
            }
        }

        val first = async { c.startListening(mode) }
        advanceUntilIdle()
        val second = async { c.startListening(mode) }
        advanceUntilIdle()

        assertTrue(loadCancelled.isCompleted, "the superseded asr4all load must be cancelled")
        assertEquals(VoiceInputStartResult.Cancelled(2L), first.await())
        assertEquals(VoiceInputStartResult.Started(3L), second.await())
    }

    @Test
    fun `native fallback admits the native session then the asr4all session in order`() = runTest(dispatcher) {
        asr4allStartsAs(202L)
        val c = controller()
        coEvery { native.startListening(any(), any(), any(), any()) } coAnswers {
            thirdArg<(Long) -> Unit>().invoke(101L)
            VoiceInputStartResult.Unavailable("Android speech unavailable")
        }

        val admitted = mutableListOf<Long>()
        assertEquals(VoiceInputStartResult.Started(202L), c.startListening(mode) { admitted += it })
        assertEquals(listOf(101L, 202L), admitted)
    }

    @Test
    fun `native reservation failure keeps capture activity fenced while asr4all fallback is pending`() =
        runTest(dispatcher) {
            coEvery { native.startListening(any(), any(), any(), any()) } coAnswers {
                thirdArg<(Long) -> Unit>().invoke(101L)
                nativeEvents.emit(VoiceInputEvent.ListeningStopped(mode, 101L, cancelled = true))
                VoiceInputStartResult.Unavailable("native unavailable")
            }
            val fallbackAdmission = CompletableDeferred<Unit>()
            coEvery { asr4all.startListening(any(), any(), any()) } coAnswers {
                fallbackAdmission.await()
                thirdArg<(Long) -> Unit>().invoke(202L)
                VoiceInputStartResult.Started(202L)
            }
            val c = controller()
            val activity = mutableListOf<Boolean>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                c.captureActivity.collect { activity += it }
            }
            advanceUntilIdle()
            val start = async { c.startListening(mode) }
            advanceUntilIdle()

            assertEquals(listOf(false, true), activity)
            assertTrue(c.captureActivity.value)
            fallbackAdmission.complete(Unit)
            assertEquals(VoiceInputStartResult.Started(202L), start.await())
            advanceUntilIdle()
            assertEquals(listOf(false, true), activity)
            asr4allEvents.emit(VoiceInputEvent.ListeningStopped(mode, 202L))
            advanceUntilIdle()

            assertEquals(listOf(false, true, false), activity)
        }

    @Test
    fun `unavailable fallback routes both post-cleanup terminals and retires admissions`() = runTest(dispatcher) {
        coEvery { native.startListening(any(), any(), any(), any()) } coAnswers {
            thirdArg<(Long) -> Unit>().invoke(101L)
            nativeEvents.emit(VoiceInputEvent.ListeningStopped(mode, 101L, cancelled = true))
            VoiceInputStartResult.Unavailable("native failed")
        }
        coEvery { asr4all.startListening(any(), any(), any()) } coAnswers {
            thirdArg<(Long) -> Unit>().invoke(202L)
            asr4allEvents.emit(VoiceInputEvent.ListeningStopped(mode, 202L, cancelled = true))
            VoiceInputStartResult.Unavailable("mic unavailable")
        }
        val c = controller()
        val seen = eventsOf(c)

        assertEquals(VoiceInputStartResult.Unavailable("native failed"), c.startListening(mode))
        advanceUntilIdle()

        assertEquals(
            listOf(
                VoiceInputEvent.ListeningStopped(mode, 101L, cancelled = true),
                VoiceInputEvent.ListeningStopped(mode, 202L, cancelled = true),
            ),
            seen.filterIsInstance<VoiceInputEvent.ListeningStopped>(),
        )
        assertFalse(c.captureActivity.value)
        assertFalse(c.hasCaptureOrStart())
    }

    @Test
    fun `same asr4all replacement retires the remapped fallback owner and keeps the new owner`() =
        runTest(dispatcher) {
            asr4allStartsAs(2L)
            val c = controller()
            val seen = eventsOf(c)

            assertEquals(VoiceInputStartResult.Started(1L), c.startListening(mode))
            nativeEvents.emit(notReady(1L))
            advanceUntilIdle()
            selectedEngine.value = VoiceInputEngine.Asr4all
            every { asr4all.stopListeningForSession(2L) } answers {
                asr4allEvents.tryEmit(VoiceInputEvent.ListeningStopped(mode, 2L))
            }
            asr4allStartsAs(3L)

            assertEquals(VoiceInputStartResult.Started(3L), c.startListening(mode))
            // UnconfinedTestDispatcher queues each collector hop (asr4all -> pipeline -> seen);
            // suspending lets the queued hops run before the snapshot is read.
            repeat(3) { yield() }
            advanceUntilIdle()

            assertTrue(seen.contains(VoiceInputEvent.ListeningStopped(mode, 1L, cancelled = true)))
            assertTrue(seen.contains(VoiceInputEvent.ListeningStarted(mode, 3L)))
            assertTrue(c.captureActivity.value)
            assertTrue(c.hasCaptureOrStart())
        }

    @Test
    fun `caller cancellation leaves activity until gated teardown terminal then clears it`() = runTest(dispatcher) {
        coEvery { native.startListening(any(), any(), any(), any()) } returns VoiceInputStartResult.Unavailable("no service")
        val (loadCancelled, allowTerminal) = asr4allLoadHangsUntilTerminal()
        val c = controller()
        val seen = eventsOf(c)

        val start = async { c.startListening(mode) }
        advanceUntilIdle()
        start.cancel() // no selector stop; the child performs its terminal cleanup later
        advanceUntilIdle()

        assertTrue(loadCancelled.isCompleted)
        assertTrue(start.isCancelled)
        assertTrue(c.captureActivity.value)
        assertTrue(c.hasCaptureOrStart())
        assertTrue(seen.none { it is VoiceInputEvent.ListeningStopped })

        allowTerminal.complete(Unit)
        advanceUntilIdle()

        assertEquals(
            listOf(VoiceInputEvent.ListeningStopped(mode, 2L, cancelled = true)),
            seen.filterIsInstance<VoiceInputEvent.ListeningStopped>(),
        )
        assertFalse(c.captureActivity.value)
        assertFalse(c.hasCaptureOrStart())
    }

    @Test
    fun `late cancelled terminal from unwound start does not clear replacement owner`() = runTest(dispatcher) {
        coEvery { native.startListening(any(), any(), any(), any()) } returns VoiceInputStartResult.Unavailable("no service")
        val (loadCancelled, allowTerminal) = asr4allLoadHangsUntilTerminal()
        val c = controller()
        val seen = eventsOf(c)

        val abandoned = async { c.startListening(mode) }
        advanceUntilIdle()
        abandoned.cancel()
        advanceUntilIdle()
        assertTrue(loadCancelled.isCompleted)
        assertTrue(abandoned.isCancelled)

        val replacement = async { c.startListening(mode) }
        // The late terminal arrives inside the teardown bound, so the replacement must still be waiting for it.
        advanceTimeBy(BACKEND_TEARDOWN_TIMEOUT_MS - 1)
        runCurrent()
        assertFalse(replacement.isCompleted)
        assertTrue(c.captureActivity.value)

        allowTerminal.complete(Unit)
        advanceUntilIdle()

        assertEquals(VoiceInputStartResult.Started(3L), replacement.await())
        assertEquals(
            listOf(VoiceInputEvent.ListeningStopped(mode, 2L, cancelled = true)),
            seen.filterIsInstance<VoiceInputEvent.ListeningStopped>(),
        )
        assertTrue(seen.contains(VoiceInputEvent.ListeningStarted(mode, 3L)))
        assertTrue(c.captureActivity.value)
        assertTrue(c.hasCaptureOrStart())
    }

    @Test
    fun `terminal before off-main start continuation clears empty generation fence`() = runTest(dispatcher) {
        selectedEngine.value = VoiceInputEngine.SherpaParaformer
        val c = controller()
        val seen = eventsOf(c)
        coEvery { sherpa.startListening(any(), any(), any()) } coAnswers {
            thirdArg<(Long) -> Unit>().invoke(44L)
            sherpaEvents.emit(VoiceInputEvent.ListeningStopped(mode, 44L, cancelled = true))
            VoiceInputStartResult.Started(44L)
        }

        val callerDispatcher = StandardTestDispatcher(testScheduler)
        val start = async(callerDispatcher) { c.startListening(mode) }
        runCurrent()

        assertEquals(VoiceInputStartResult.Started(44L), start.await())
        assertEquals(
            listOf(VoiceInputEvent.ListeningStopped(mode, 44L, cancelled = true)),
            seen.filterIsInstance<VoiceInputEvent.ListeningStopped>(),
        )
        assertFalse(c.captureActivity.value)
        assertFalse(c.hasCaptureOrStart())
    }

    @Test
    fun `stop during start-time asr4all load returns admitted cancellation without ghost start`() = runTest(dispatcher) {
        coEvery { native.startListening(any(), any(), any(), any()) } returns VoiceInputStartResult.Unavailable("no service")
        val loadCancelled = asr4allLoadHangs()
        every { asr4all.cancelListeningForSession(2L) } answers {
            asr4allEvents.tryEmit(VoiceInputEvent.ListeningStopped(mode, 2L, cancelled = true))
        }
        val c = controller()
        val seen = eventsOf(c)

        val start = async { c.startListening(mode) }
        advanceUntilIdle()
        c.stopListening()
        advanceUntilIdle()

        assertEquals(VoiceInputStartResult.Cancelled(2L), start.await())
        assertTrue(loadCancelled.isCompleted)
        assertEquals(listOf(VoiceInputEvent.ListeningStopped(mode, 2L, cancelled = true)), seen)
        io.mockk.verify(exactly = 1) { asr4all.cancelListeningForSession(2L) }
    }

    @Test
    fun `voice event flow never drops or reorders events behind a slow collector`() = runTest(dispatcher) {
        val flow = voiceEventFlow()
        val gate = CompletableDeferred<Unit>()
        val received = mutableListOf<String>()
        backgroundScope.launch {
            flow.collect {
                gate.await()
                received += (it as VoiceInputEvent.PartialTranscript).text
            }
        }

        val accepted = (0 until 1_000).map { flow.tryEmit(VoiceInputEvent.PartialTranscript(mode, "$it", 1L)) }
        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue(accepted.all { it })
        assertEquals((0 until 1_000).map { it.toString() }, received)
    }

    @Test
    fun `a replaced native session's close reaches mic arbitration but not the chat after a hand-off (#2027)`() = runTest(dispatcher) {
        // The native start fails, then asr4all takes over. Native's ListeningStopped for its replaced
        // session arrives after the switch, so the chat stream drops it as stale; mic arbitration must still see it.
        coEvery { native.startListening(any(), any(), any(), any()) } returns VoiceInputStartResult.Unavailable("native failed")
        coEvery { asr4all.startListening(any(), any(), any()) } coAnswers {
            nativeEvents.emit(VoiceInputEvent.ListeningRequested(mode, 1L))
            nativeEvents.emit(VoiceInputEvent.ListeningStopped(mode, 1L))
            asr4allEvents.emit(VoiceInputEvent.ListeningStarted(mode, 2L))
            VoiceInputStartResult.Started(2L)
        }
        val c = controller()
        val chat = eventsOf(c)
        val micLifecycle = mutableListOf<VoiceInputEvent>()
        backgroundScope.launch { c.micLifecycleEvents.collect { micLifecycle += it } }
        runCurrent()

        c.startListening(mode)
        runCurrent()

        assertEquals(
            listOf(
                VoiceInputEvent.ListeningRequested(mode, 1L),
                VoiceInputEvent.ListeningStopped(mode, 1L),
            ),
            micLifecycle.filter { it.captureSessionId == 1L },
        )
        assertTrue(chat.none { it is VoiceInputEvent.ListeningStopped && it.captureSessionId == 1L })
    }
}
