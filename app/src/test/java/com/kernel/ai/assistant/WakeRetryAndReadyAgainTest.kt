package com.kernel.ai.assistant

import com.kernel.ai.core.voice.StartListeningCueContext
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.voice.StartListeningCueResult
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceRetryAttempt
import com.kernel.ai.core.voice.NATIVE_STALLED_AFTER_SPEECH
import kotlinx.coroutines.async
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.coroutineContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2944: the wake attempt's retry marker and the cue replayed on the offline model's second readiness. Each request
 * listens at most twice: attempt 2 is marked as the retry, and a stall in it ends with the error.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WakeRetryAndReadyAgainTest {
    private class FakeWakeVoice : VoiceInputController {
        val bus = MutableSharedFlow<VoiceInputEvent>(extraBufferCapacity = 64)
        val retryFlags = mutableListOf<Boolean>()
        override val events: Flow<VoiceInputEvent> get() = bus

        override suspend fun startListening(mode: VoiceCaptureMode): VoiceInputStartResult {
            retryFlags += coroutineContext[VoiceRetryAttempt] != null
            return VoiceInputStartResult.Started(1L)
        }

        override fun stopListening() = Unit
    }

    private class CueCounter : StartListeningCuePlayer {
        var plays = 0

        override fun playCue(context: StartListeningCueContext): StartListeningCueResult {
            plays++
            return StartListeningCueResult(started = true, context = context)
        }
    }

    private fun journal() = WakeSessionJournal(1L, 42L, emit = { _, _, _, _ -> })

    @Test
    fun `attempt 1 is a first listen and attempt 2 is marked as the retry (#2944)`() = runTest(UnconfinedTestDispatcher()) {
        val voice = FakeWakeVoice()
        val cue = CueCounter()
        val first = async { runWakeAttempt(voice, journal(), cue, attempt = 1) }
        voice.bus.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, 1L))
        voice.bus.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.AlertCommand, "what time", captureSessionId = 1L))
        first.await()

        val second = async { runWakeAttempt(voice, journal(), cue, attempt = 2) }
        voice.bus.emit(VoiceInputEvent.ListeningStarted(VoiceCaptureMode.AlertCommand, 1L))
        voice.bus.emit(VoiceInputEvent.Transcript(VoiceCaptureMode.AlertCommand, "what time", captureSessionId = 1L))
        second.await()

        assertEquals(listOf(false, true), voice.retryFlags)
    }

    @Test
    fun `after a stall after speech the cue plays once more on the offline model's readiness, and only once (#2944)`() =
        runTest(UnconfinedTestDispatcher()) {
            val voice = FakeWakeVoice()
            val cue = CueCounter()
            val attempt = async { runWakeAttempt(voice, journal(), cue, attempt = 1) }
            val mode = VoiceCaptureMode.AlertCommand
            voice.bus.emit(VoiceInputEvent.ListeningStarted(mode, 1L))
            voice.bus.emit(VoiceInputEvent.SpeechDetected(mode, 1L))
            voice.bus.emit(VoiceInputEvent.SpeechEnded(mode, 1L))
            voice.bus.emit(VoiceInputEvent.ListeningStarted(mode, 1L))
            voice.bus.emit(VoiceInputEvent.ListeningStarted(mode, 1L))
            voice.bus.emit(VoiceInputEvent.Transcript(mode, "what time", captureSessionId = 1L))
            val outcome = attempt.await()

            assertEquals(2, cue.plays)
            assertTrue(outcome is WakeAttemptOutcome.GotTranscript)
        }

    @Test
    fun `a restart cue does not use up the offline model's cue after a later stall (#3017)`() =
        runTest(UnconfinedTestDispatcher()) {
            val voice = FakeWakeVoice()
            val cue = CueCounter()
            val mode = VoiceCaptureMode.AlertCommand
            val attempt = async { runWakeAttempt(voice, journal(), cue, attempt = 1) }
            voice.bus.emit(VoiceInputEvent.ListeningStarted(mode, 1L))
            voice.bus.emit(VoiceInputEvent.ListeningStarted(mode, 1L, afterSilenceRestart = true))
            voice.bus.emit(VoiceInputEvent.SpeechDetected(mode, 1L))
            voice.bus.emit(VoiceInputEvent.ListeningStarted(mode, 1L))
            voice.bus.emit(VoiceInputEvent.Transcript(mode, "what time", captureSessionId = 1L))
            attempt.await()

            assertEquals(3, cue.plays)
        }

    @Test
    fun `a retry that stalls after speech ends with the normal error and no further listen (#2944)`() =
        runTest(UnconfinedTestDispatcher()) {
            val voice = FakeWakeVoice()
            val cue = CueCounter()
            val mode = VoiceCaptureMode.AlertCommand
            val attempt = async { runWakeAttempt(voice, journal(), cue, attempt = 2) }
            voice.bus.emit(VoiceInputEvent.ListeningStarted(mode, 1L))
            voice.bus.emit(VoiceInputEvent.SpeechDetected(mode, 1L))
            voice.bus.emit(
                VoiceInputEvent.Error(
                    mode,
                    "Android speech recognition stopped responding before it returned a result.",
                    captureSessionId = 1L,
                    category = NATIVE_STALLED_AFTER_SPEECH,
                ),
            )
            val outcome = attempt.await()

            assertEquals(listOf(true), voice.retryFlags)
            assertEquals(1, cue.plays)
            assertTrue(outcome is WakeAttemptOutcome.NoTranscript)
        }

    /** One wake capture that fails after [heard]; only "call the police" is a call for help. */
    private suspend fun kotlinx.coroutines.CoroutineScope.failedAfter(heard: String?, category: String?): WakeAttemptOutcome {
        val voice = FakeWakeVoice()
        val mode = VoiceCaptureMode.AlertCommand
        val attempt = async {
            runWakeAttempt(voice, journal(), CueCounter(), attempt = 1, cutCallCommand = { if (it == "call the police") "call 111" else null })
        }
        voice.bus.emit(VoiceInputEvent.ListeningStarted(mode, 1L))
        voice.bus.emit(VoiceInputEvent.Error(mode, "No result.", captureSessionId = 1L, category = category, heardText = heard))
        return attempt.await()
    }

    @Test
    fun `a call for help in the words of a failed wake capture is used, not asked for again (#2877)`() =
        runTest(UnconfinedTestDispatcher()) {
            for (category in listOf(NATIVE_STALLED_AFTER_SPEECH, null)) {
                assertEquals(WakeAttemptOutcome.GotTranscript("call 111"), failedAfter("call the police", category))
                assertTrue(failedAfter("call mum", category) is WakeAttemptOutcome.NoTranscript)
                assertTrue(failedAfter(null, category) is WakeAttemptOutcome.NoTranscript)
            }
        }
}
