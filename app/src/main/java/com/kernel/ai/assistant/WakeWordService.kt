package com.kernel.ai.assistant
import com.kernel.ai.core.inference.diagnostics.WakeCategory
import com.kernel.ai.core.inference.diagnostics.WakeCaptureOutcome
import com.kernel.ai.core.inference.diagnostics.WakeDailyMeterHolder
import com.kernel.ai.core.voice.isSilenceError

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.ServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import android.util.Log
import androidx.core.content.ContextCompat
import com.kernel.ai.MainActivity
import com.kernel.ai.core.voice.AcousticEventType
import com.kernel.ai.core.voice.OwnMicCaptureSessions
import com.kernel.ai.core.voice.NO_SPEECH_WINDOW_EXHAUSTED
import com.kernel.ai.core.voice.NATIVE_NOT_READY
import com.kernel.ai.core.voice.wakeVerifierKernelModels
import com.kernel.ai.core.voice.NATIVE_STALLED
import com.kernel.ai.core.voice.withVoiceRetryAttempt
import com.kernel.ai.core.voice.PLATFORM_NOT_READY
import com.kernel.ai.core.voice.AcousticJournalBridge
import com.kernel.ai.core.voice.ForegroundAppMonitor
import com.kernel.ai.core.voice.ScreenOffPollGate
import com.kernel.ai.core.voice.runWhileUsageAccessGranted
import com.kernel.ai.core.voice.watchUsageAccess
import com.kernel.ai.core.voice.HonorCameraCoexistence
import com.kernel.ai.core.voice.UsageStatsCurrentForegroundSource
import com.kernel.ai.core.voice.UsageStatsForegroundEventSource
import com.kernel.ai.core.voice.WakeWordPreferences
import com.kernel.ai.core.voice.containsWakePhrase
import com.kernel.ai.core.voice.mayRearmAfterCamera
import com.kernel.ai.core.voice.VoiceRecorderApps
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.voice.StartListeningCueResult
import com.kernel.ai.core.voice.StartListeningCueContext
import com.kernel.ai.core.voice.logRestartCue
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.WakeWordDetector
import com.kernel.ai.core.voice.latestNoticeFor
import com.kernel.ai.core.voice.noticesFor
import com.kernel.ai.core.voice.WakeWordHandoff
import com.kernel.ai.core.voice.WakeOverlayChannel
import com.kernel.ai.core.voice.WAKE_OVERLAY_NOTIFICATION_TIMEOUT_MS
import com.kernel.ai.core.voice.WAKE_OVERLAY_CHANNEL_ID
import com.kernel.ai.core.voice.WAKE_OVERLAY_NOTIFICATION_ID
import com.kernel.ai.core.inference.download.DownloadSource
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import com.kernel.ai.core.inference.diagnostics.LifecycleOutcome
import com.kernel.ai.core.inference.download.ModelDownloadManager
import com.kernel.ai.core.voice.SherpaSttModelSpec
import com.kernel.ai.feature.widget.EXTRA_WAKE_OVERLAY
import com.kernel.ai.feature.widget.EXTRA_WAKE_HELD
import com.kernel.ai.feature.widget.EXTRA_WAKE_TOKEN
import java.io.File
import com.kernel.ai.feature.widget.VoiceCommandActivity
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.voice.HeardCallForHelpGate
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.lang.ref.WeakReference
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject
import com.kernel.ai.core.memory.usecase.EpisodicSweepActivity

internal fun transcriptEvidenceSha256(text: String): String {
    val normalized = text
        .trim()
        .lowercase(Locale.ROOT)
        .replace(Regex("\\s+"), " ")
    return MessageDigest.getInstance("SHA-256")
        .digest(normalized.toByteArray(Charsets.UTF_8))
        .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }
}

/**
 * Low-confidence wake-candidate verification wiring used by [WakeWordService]:
 * the delegated wake transcript must contain a supported Hey Jandal form.
 * `null` (no wake-verification support or transcription failure) rejects.
 */
internal suspend fun verifyWakeWindow(
    voiceInputController: VoiceInputController,
    pcm: ShortArray,
): Boolean = voiceInputController.transcribeBlocking(pcm)?.containsWakePhrase() ?: false

/**
 * #1439: names of the wake-verifier model files (Whisper tiny.en catalogue
 * entries) that are missing on device. Mirrors [SherpaSttModelSpec.requiredFileNames]
 * and the controller's models directory (`getExternalFilesDir("models")`).
 */
internal fun missingWakeVerifierModelFiles(context: Context): List<String> {
    val modelsDir = context.getExternalFilesDir("models") ?: File(context.filesDir, "models")
    return SherpaSttModelSpec.WHISPER.requiredFileNames.filter { name ->
        !File(modelsDir, name).exists()
    }
}

/** Build consistent cue-journal metadata from a playback result. */
internal fun cueMetadata(
    cueResult: StartListeningCueResult,
    context: String = "wake_word",
    isError: Boolean = false,
): Map<String, String> {
    val m = mutableMapOf(
        "context" to context,
        "policy_version" to cueResult.policyVersion,
        "stream" to (cueResult.selectedStream?.toString() ?: "unknown"),
        "current_volume" to (cueResult.currentVolume?.toString() ?: "unknown"),
        "max_volume" to (cueResult.maxVolume?.toString() ?: "unknown"),
        "route" to (cueResult.routeClassification ?: "unknown"),
    )
    if (isError) {
        m["category"] = cueResult.failureCategory ?: "unknown"
    }
    return m
}

/**
 * Play the start-listening cue for a wake-word capture attempt and record
 * truthful playback evidence. Returns the playback result for downstream use.
 */
internal fun playWakeCue(
    journal: WakeSessionJournal,
    cuePlayer: StartListeningCuePlayer,
): StartListeningCueResult {
    // A wake-word capture is a user action: it cancels a running episodic sweep at once, as a mic tap does (#2499).
    EpisodicSweepActivity.userActed()
    journal.record(
        AcousticEventType.CUE_REQUESTED,
        metadata = {
            mapOf(
                "context" to "wake_word",
                "policy_version" to "2026-07-cue-v1",
            )
        },
    )
    val cueResult = cuePlayer.playCue(StartListeningCueContext.WAKE_WORD)
    if (cueResult.started) {
        journal.record(
            AcousticEventType.CUE_PLAYBACK_STARTED,
            metadata = { cueMetadata(cueResult) },
        )
    } else {
        journal.record(
            AcousticEventType.CUE_PLAYBACK_ERROR,
            metadata = { cueMetadata(cueResult, isError = true) },
        )
    }
    return cueResult
}

/** Outcome of one bounded wake STT attempt. */
internal sealed interface WakeAttemptOutcome {
    /** Recognised and returned a transcript. */
    data class GotTranscript(val text: String) : WakeAttemptOutcome

    /**
     * Recogniser started but produced no useful result.
     * [skipRetry] suppresses the session-level retry: set for the no-speech-window-exhausted
     * case (#1433), where the command window has closed and a second attempt would only
     * re-wait; for a native recognizer that never became ready or stalled before speech with no
     * native hand-off to asr4all (#1853); and after that hand-off, where a retry would start the
     * failing native recognizer again. The journal's STT_ERROR category remains the
     * standard "stt_recognition_failed".
     * [errorMessage] is the recognizer's terminal error, shown only if no retry follows.
     */
    data class NoTranscript(
        val category: String,
        val skipRetry: Boolean = false,
        val errorMessage: String? = null,
        /** True when the recogniser heard nothing usable (real silence), not a failure (#3057). */
        val silence: Boolean = false,
    ) : WakeAttemptOutcome

    /** STT could not be started. */
    data object Unavailable : WakeAttemptOutcome
}

/**
 * Terminal error categories that end the wake session without the bounded retry. The native
 * ones mean the on-device recognizer never became ready or stalled before speech with no
 * native hand-off to asr4all. [PLATFORM_NOT_READY] is the platform recognizer that never became
 * ready; it has no fallback. A retry would wait the same way again (#1853, #2030).
 */
private val NO_RETRY_ERROR_CATEGORIES = setOf(
    NO_SPEECH_WINDOW_EXHAUSTED,
    NATIVE_STALLED,
    NATIVE_NOT_READY,
    PLATFORM_NOT_READY,
)

/**
 * #2944: whether a wake attempt that ended in a recognition error skips the bounded second attempt. A capture that
 * was handed to the offline model ([handedOff]) never starts another attempt. A stall after speech keeps the retry
 * when no hand-off happened, which is today's behaviour. The total attempts never exceed the bounded two.
 */
internal fun wakeSkipsRetryAfterError(category: String?, handedOff: Boolean): Boolean =
    handedOff || category in NO_RETRY_ERROR_CATEGORIES

/**
 * #2944: asks the controller to refresh the on-device language answer that an Automatic wake command reads.
 * Cancellation is rethrown; any other failure is logged, so it never reaches the service scope unhandled.
 */
internal suspend fun refreshWakeLocaleAnswer(voiceInputController: VoiceInputController) {
    try {
        voiceInputController.refreshLocaleAnswer()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "WakeWordService: locale answer refresh failed", e)
    }
}

/**
 * Thrown from [runWakeAttempt] when event collection fails.
 * [category] distinguishes pre-readiness ("startup_collection_failed") from
 * post-readiness ("transcript_collection_failed") failures.
 */
internal class WakeAttemptCollectionException(
    val category: String,
    cause: Throwable,
) : RuntimeException(cause)

/**
 * Execute one bounded wake-word STT attempt.
 *
 * Creates a temporary buffered collector before calling [startListening] so
 * events emitted synchronously before the call returns are not lost.
 * Plays the cue only after [VoiceInputEvent.ListeningStarted].
 * The collectors and channel are always cleaned up in [finally].
 * [onError] is called for non-fatal user-facing messages: a start failure, and every
 * controller note for this capture (#1853 native hand-off to asr4all). A terminal recognition error is
 * returned in [WakeAttemptOutcome.NoTranscript.errorMessage] instead, so the session shows it
 * only when no retry follows.
 *
 * [cutCallCommand] gives the command for a call for help in words that may be cut off, or null (#2877).
 *
 * Throws [WakeAttemptCollectionException] when event collection fails,
 * distinguishing pre-readiness from post-readiness failures.
 * Does NOT convert [CancellationException].
 */
internal suspend fun runWakeAttempt(
    voiceInputController: VoiceInputController,
    journal: WakeSessionJournal,
    cuePlayer: StartListeningCuePlayer,
    attempt: Int,
    onError: (String) -> Unit = {},
    onWakeEvent: (VoiceInputEvent) -> Unit = {},
    onCaptureReady: () -> Unit = {},
    onCaptureStarted: (Long) -> Unit = {},
    cutCallCommand: (String) -> String? = { null },
): WakeAttemptOutcome = coroutineScope {
    val attemptEvents = Channel<VoiceInputEvent>(Channel.BUFFERED)
    val collectorJob = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            voiceInputController.events.collect(attemptEvents::send)
            attemptEvents.close()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            attemptEvents.close(e)
        }
    }
    var noticeJob: Job? = null
    try {
        var reachedReadiness = false
        try {
            journal.record(
                AcousticEventType.STT_START_REQUESTED,
                metadata = { mapOf("attempt" to attempt.toString()) },
            )
            // #2944: attempt 2 is the request's retry, so a stall in it ends with the error and never hands off.
            val startResult = withVoiceRetryAttempt(retry = attempt > 1) {
                voiceInputController.startListening(VoiceCaptureMode.AlertCommand)
            }
            if (startResult !is VoiceInputStartResult.Started) {
                journal.record(
                    AcousticEventType.STT_ERROR,
                    metadata = { mapOf("category" to "stt_unavailable") },
                )
                (startResult as? VoiceInputStartResult.Unavailable)?.message?.let { msg ->
                    if (msg.isNotBlank()) onError(msg)
                }
                return@coroutineScope WakeAttemptOutcome.Unavailable
            }

            val captureSessionId = startResult.captureSessionId
            onCaptureStarted(captureSessionId)
            // #1853/#1866: notes for this capture (a native hand-off to asr4all) are shown at once. The
            // latest note is replayed, so one posted during startListening is not lost.
            noticeJob = launch(start = CoroutineStart.UNDISPATCHED) {
                voiceInputController.noticesFor(captureSessionId).collect { onError(it) }
            }
            suspend fun awaitEvent(
                isTerminal: (VoiceInputEvent) -> Boolean,
            ): VoiceInputEvent {
                while (true) {
                    val result = attemptEvents.receiveCatching()
                    val event = result.getOrNull()
                    if (event == null) {
                        val cause = result.exceptionOrNull()
                        if (cause is CancellationException) throw cause
                        throw cause ?: IllegalStateException(
                            "Voice event stream completed before a terminal event",
                        )
                    }
                    if (!event.isWakeSessionEvent(captureSessionId)) continue
                    onWakeEvent(event)
                    when (event) {
                        is VoiceInputEvent.SpeechDetected -> journal.record(
                            AcousticEventType.STT_SPEECH_DETECTED,
                        )
                        is VoiceInputEvent.PartialTranscript -> journal.record(
                            AcousticEventType.STT_PARTIAL,
                            metadata = { mapOf("length" to event.text.length.toString()) },
                        )
                        else -> Unit
                    }
                    if (isTerminal(event)) return event
                }
            }

            val startupEvent = awaitEvent {
                it is VoiceInputEvent.ListeningStarted ||
                    it is VoiceInputEvent.Transcript ||
                    it is VoiceInputEvent.Error ||
                    it is VoiceInputEvent.ListeningStopped
            }

            if (startupEvent is VoiceInputEvent.ListeningStarted) {
                reachedReadiness = true
                journal.record(AcousticEventType.STT_READY)
            }

            val terminalEvent = when (startupEvent) {
                is VoiceInputEvent.ListeningStarted -> {
                    playWakeCue(journal, cuePlayer)
                    // #1930: the overlay launches only after the mic-ready cue has played.
                    onCaptureReady()
                    // #2944: after a stall after speech the offline model takes over and reports readiness again. Its
                    // cue plays once more, so the user knows to repeat.
                    // #3017: a recognizer restarted after silence reports readiness again too, and its cue also plays
                    // once more. The two are counted apart: a restarted recognizer can still stall after speech.
                    var readyAgainCueDone = false
                    var restartCueDone = false
                    var terminal: VoiceInputEvent = awaitEvent {
                        it is VoiceInputEvent.Transcript ||
                            it is VoiceInputEvent.Error ||
                            it is VoiceInputEvent.ListeningStopped ||
                            it is VoiceInputEvent.ListeningStarted
                    }
                    while (terminal is VoiceInputEvent.ListeningStarted) {
                        val ready = terminal
                        val cueDone = if (ready.afterSilenceRestart) restartCueDone else readyAgainCueDone
                        if (!cueDone) {
                            if (ready.afterSilenceRestart) restartCueDone = true else readyAgainCueDone = true
                            ready.logRestartCue(playWakeCue(journal, cuePlayer))
                        }
                        terminal = awaitEvent {
                            it is VoiceInputEvent.Transcript ||
                                it is VoiceInputEvent.Error ||
                                it is VoiceInputEvent.ListeningStopped ||
                                it is VoiceInputEvent.ListeningStarted
                        }
                    }
                    terminal
                }
                else -> startupEvent
            }

            // #2877: a call for help in the words of a failed capture is used like a transcript, so it is not asked for twice.
            val text = (terminalEvent as? VoiceInputEvent.Transcript)?.text
                ?: (terminalEvent as? VoiceInputEvent.Error)?.heardText?.let(cutCallCommand)
            if (!text.isNullOrBlank()) {
                journal.record(
                    AcousticEventType.STT_FINAL,
                    metadata = {
                        mapOf(
                            "length" to text.length.toString(),
                            "normalized_transcript_sha256" to transcriptEvidenceSha256(text),
                        )
                    },
                )
                WakeAttemptOutcome.GotTranscript(text)
            } else if (terminalEvent is VoiceInputEvent.Error) {
                journal.record(
                    AcousticEventType.STT_ERROR,
                    metadata = { mapOf("category" to "stt_recognition_failed") },
                )
                // The hand-off note is posted before the replacement recognizer's events, so it
                // is already in the controller's replay cache here.
                val handedOff = voiceInputController.latestNoticeFor(captureSessionId) != null
                // #1433: when the first session's no-speech window is fully exhausted
                // (in-place refreshes spent and the platform still heard nothing), the
                // command window has closed — a second attempt would only re-wait.
                // Genuine failures (any other error) still use the bounded retry.
                WakeAttemptOutcome.NoTranscript(
                    "stt_recognition_failed",
                    skipRetry = wakeSkipsRetryAfterError(terminalEvent.category, handedOff),
                    errorMessage = terminalEvent.message.takeIf { it.isNotBlank() },
                    // #3127: error 7 after recognised words is not silence.
                    silence = terminalEvent.heardText == null && isSilenceError(terminalEvent.category, terminalEvent.message),
                )
            } else {
                WakeAttemptOutcome.NoTranscript(
                    "stt_stopped_without_result",
                    skipRetry = voiceInputController.latestNoticeFor(captureSessionId) != null,
                    // #3057: a stop the controller made itself (cancelled) is not user silence.
                    silence = (terminalEvent as? VoiceInputEvent.ListeningStopped)?.cancelled != true,
                )
            }
        } catch (e: WakeAttemptCollectionException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val category = if (reachedReadiness) "transcript_collection_failed" else "startup_collection_failed"
            throw WakeAttemptCollectionException(category, e)
        }
    } finally {
        noticeJob?.cancel()
        collectorJob.cancelAndJoin()
        attemptEvents.cancel()
    }
}

/**
 * Result of a bounded wake capture session (max 2 attempts).
 */
internal data class WakeSessionCaptureResult(
    val transcript: String?,
    val cancellationCategory: String,
    /** True when the last attempt ended in silence (#3057). */
    val silence: Boolean = false,
)

/**
 * Bounded wake-word STT capture session with retry.
 *
 * Runs up to 2 attempts via [runAttempt], stopping at the first transcript.
 * Returns the transcript (if any) and the final cancellation category.
 * [onFinalError] receives the terminal recognition error of the last attempt, once, when the
 * session ends without a transcript; an error that is followed by a retry is not shown.
 *
 * Throws [WakeAttemptCollectionException] from individual attempts.
 * Does NOT convert [CancellationException].
 */
internal suspend fun runWakeCaptureSession(
    onFinalError: (String) -> Unit = {},
    runAttempt: suspend (attempt: Int) -> WakeAttemptOutcome,
): WakeSessionCaptureResult {
    var transcript: String? = null
    var cancellationCategory = "stt_no_final_result"
    var silence = false
    for (attempt in 1..2) {
        val outcome = try {
            runAttempt(attempt)
        } catch (e: WakeAttemptCollectionException) {
            cancellationCategory = e.category
            silence = false
            break
        }
        when (outcome) {
            is WakeAttemptOutcome.GotTranscript -> {
                transcript = outcome.text
                break
            }
            is WakeAttemptOutcome.NoTranscript -> {
                cancellationCategory = outcome.category
                silence = outcome.silence
                if (attempt < 2 && !outcome.skipRetry) continue
                outcome.errorMessage?.let(onFinalError)
                break
            }
            is WakeAttemptOutcome.Unavailable -> {
                cancellationCategory = "stt_unavailable"
                silence = false
                break
            }
        }
    }
    return WakeSessionCaptureResult(transcript, cancellationCategory, silence)
}
/** How a wake capture ended, for the daily summary (#3057): speech, real silence, or any other end. */
internal fun wakeCaptureOutcome(
    transcript: String?,
    silence: Boolean,
    interrupted: Boolean = false,
): WakeCaptureOutcome = when {
    transcript != null -> WakeCaptureOutcome.SPEECH
    interrupted -> WakeCaptureOutcome.OTHER
    silence -> WakeCaptureOutcome.NO_SPEECH
    else -> WakeCaptureOutcome.OTHER
}

internal fun finalizeWakeSession(
    journal: WakeSessionJournal,
    completed: Boolean,
    cancellationCategory: String,
) {
    if (completed) {
        journal.complete()
    } else {
        journal.cancel(cancellationCategory)
    }
}

/** Outcome of one wake-command handoff (session + routing). */
internal data class WakeCommandHandoffResult(
    val completed: Boolean,
    val cancellationCategory: String,
)

/**
 * Execute the full wake-command handoff for one confirmed activation.
 *
 * #1433 ordering contract:
 * 1. The wake detector is stopped FIRST, and its strengthened `stop()` returns only
 *    after the detection loop has terminated and released its AudioRecord — so
 *    attempt-1 live STT capture is never requested while the detector still owns
 *    the microphone.
 * 2. `VOICE_SESSION_STARTED` is recorded only after that release.
 * 3. The first STT attempt must reach readiness; the alert-session silence budget
 *    (see `NativeAndroidVoiceInputController.ALERT_SESSION_SILENCE_TIMEOUT_MS`)
 *    keeps the session open across the cue-to-command handoff so the runner's
 *    command is captured in attempt 1 and no retry is needed on the normal path.
 *
 * The bounded retry still runs for genuine post-readiness recognition failures, but never when
 * [capturePermitted] reports that the microphone was taken away in the meantime (#1502).
 * On cancellation the active recognizer is stopped so no microphone owner or
 * recognizer is left behind.  [rearmDetector] is invoked exactly once, after the
 * session is terminal (including on cancellation, matching the previous service
 * behaviour).  Throws [CancellationException].
 */
internal suspend fun runWakeCommandHandoff(
    wakeWordDetector: WakeWordDetector,
    voiceInputController: VoiceInputController,
    cuePlayer: StartListeningCuePlayer,
    generationId: Long,
    sessionId: Long,
    onError: (String) -> Unit = {},
    routeTranscript: suspend (String) -> Boolean,
    onSessionTerminal: () -> Unit,
    journal: WakeSessionJournal? = null,
    capturePermitted: () -> Boolean = { true },
    onWakeEvent: (VoiceInputEvent) -> Unit = {},
    onCaptureReady: () -> Unit = {},
    onCaptureStarted: (Long) -> Unit = {},
    cutCallCommand: (String) -> String? = { null },
    isCancelled: () -> Boolean = { false },
    onCaptureEnded: (Long, WakeCaptureOutcome) -> Unit = { id, outcome -> WakeDailyMeterHolder.captureEnded(id, outcome) },
): WakeCommandHandoffResult {
    // #1433: a confirmed wake activation must not request live STT capture until the
    // wake detector has completed microphone-resource release.
    wakeWordDetector.stop()

    val sessionJournal = journal ?: WakeSessionJournal(generationId, sessionId)
    sessionJournal.start()
    var completed = false
    var cancellationCategory = "stt_no_final_result"
    var heard: String? = null
    var silence = false

    try {
        val sessionResult = runWakeCaptureSession(onFinalError = onError) { attempt ->
            // #1502: the microphone can be yielded mid-session (Honor Camera taking the
            // foreground). Starting another attempt would take it straight back and block
            // camera recording again, so the retry loop is closed instead.
            if (!capturePermitted()) {
                throw WakeAttemptCollectionException(
                    category = "wake_capture_suspended",
                    cause = IllegalStateException("wake capture suspended before attempt $attempt"),
                )
            }
            runWakeAttempt(
                voiceInputController = voiceInputController,
                journal = sessionJournal,
                cuePlayer = cuePlayer,
                attempt = attempt,
                onError = onError,
                onWakeEvent = onWakeEvent,
                onCaptureReady = onCaptureReady,
                onCaptureStarted = onCaptureStarted,
                cutCallCommand = cutCallCommand,
            )
        }

        cancellationCategory = sessionResult.cancellationCategory
        val transcript = sessionResult.transcript
        heard = transcript
        silence = sessionResult.silence

        if (transcript != null && isCancelled()) {
            // #1930: the user closed the overlay after capture; the command must not run.
            cancellationCategory = "wake_overlay_cancelled"
        } else if (transcript != null) {
            // #2081: the overlay took the transcript (handed_off), or it is held for a tap (held_for_tap).
            val handedOff = routeTranscript(transcript)
            sessionJournal.record(
                AcousticEventType.COMMAND_ROUTING_RESULT,
                metadata = { mapOf("outcome" to if (handedOff) "handed_off" else "held_for_tap") },
            )
            // #2081: a held transcript is not a completed command; it may still expire untapped.
            completed = handedOff
            if (!handedOff) cancellationCategory = "held_for_tap"
        }
    } catch (e: WakeAttemptCollectionException) {
        cancellationCategory = e.category
        Log.w(TAG, "WakeWordService: collection ${e.category} (attempt)", e)
    } catch (e: CancellationException) {
        cancellationCategory = "session_cancelled"
        // No microphone owner or recognizer may survive a cancelled handoff.
        voiceInputController.stopListening()
        throw e
    } catch (e: Exception) {
        cancellationCategory = "session_failed"
        Log.e(TAG, "WakeWordService: wake session failed", e)
    } finally {
        // #3057: how this capture ended, for the daily Hey Jandal summary. A user cancel
        // or a lost mic (camera or another app) is interruption, not a false wake.
        val interrupted = isCancelled() || !capturePermitted()
        onCaptureEnded(generationId, wakeCaptureOutcome(heard, silence, interrupted))
        finalizeWakeSession(sessionJournal, completed, cancellationCategory)
        onSessionTerminal()
    }
    return WakeCommandHandoffResult(completed, cancellationCategory)
}

/**
 * #1930: runs one Hey Jandal capture with its overlay. [openOverlay] runs once, after the mic-ready
 * cue, with this capture's token. [WakeOverlayChannel.requestCancel] with that token cancels the
 * handoff; its cancellation path stops the recognizer and re-arms the detector exactly once.
 */
internal suspend fun runWakeOverlayHandoff(
    wakeWordDetector: WakeWordDetector,
    voiceInputController: VoiceInputController,
    cuePlayer: StartListeningCuePlayer,
    generationId: Long,
    sessionId: Long,
    onError: (String) -> Unit,
    routeTranscript: suspend (String) -> Boolean,
    onSessionTerminal: () -> Unit,
    capturePermitted: () -> Boolean,
    openOverlay: (token: Long) -> Unit,
    onCaptureStarted: (Long) -> Unit = {},
    cutCallCommand: (String) -> String? = { null },
): Unit = coroutineScope {
    val token = WakeOverlayChannel.begin()
    var overlayRequested = false
    val handoff = launch {
        runWakeCommandHandoff(
            wakeWordDetector = wakeWordDetector,
            voiceInputController = voiceInputController,
            cuePlayer = cuePlayer,
            generationId = generationId,
            sessionId = sessionId,
            onError = onError,
            routeTranscript = routeTranscript,
            onSessionTerminal = {
                WakeOverlayChannel.end()
                onSessionTerminal()
            },
            capturePermitted = capturePermitted,
            onWakeEvent = WakeOverlayChannel::onEvent,
            onCaptureStarted = onCaptureStarted,
            cutCallCommand = cutCallCommand,
            onCaptureReady = {
                if (!overlayRequested) {
                    overlayRequested = true
                    openOverlay(token)
                }
            },
            isCancelled = { WakeOverlayChannel.isCancelRequested(token) },
        )
    }
    val cancelWatcher = launch {
        WakeOverlayChannel.awaitCancelRequest(token)
        handoff.cancel()
    }
    handoff.invokeOnCompletion { cancelWatcher.cancel() }
}
private const val TAG = "KernelAI"
private const val CHANNEL_ID = "kernel_wake_word"
private const val NOTIFICATION_ID = 9_500
private const val PAUSED_NOTICE_NOTIFICATION_ID = 9_502
private const val LEGACY_WAKE_OVERLAY_CHANNEL_ID = "kernel_wake_overlay"

/** How the Hey Jandal overlay opens after a wake (#2081). */
internal enum class WakeOverlayRoute { DIRECT_ACTIVITY, ASSISTANT_SESSION, TAP_NOTIFICATION }

/**
 * Picks the overlay route for a wake (#2081). The direct start needs an interactive, unlocked device
 * AND a Jandal window already visible: with no visible window the start is a background launch that
 * Android blocks, so the wake takes the same route as a locked device. A locked or backgrounded device
 * uses the assistant session when Jandal holds the assistant role, and otherwise a tap-to-open
 * notification. A transcript the overlay does not take is held for a tap.
 */
internal fun chooseWakeOverlayRoute(
    interactive: Boolean,
    keyguardLocked: Boolean,
    jandalVisible: Boolean,
    assistantSessionAvailable: Boolean,
): WakeOverlayRoute = when {
    interactive && !keyguardLocked && jandalVisible -> WakeOverlayRoute.DIRECT_ACTIVITY
    assistantSessionAvailable -> WakeOverlayRoute.ASSISTANT_SESSION
    else -> WakeOverlayRoute.TAP_NOTIFICATION
}


/** #1502: monitor cadence validated on the Honor BKQ-N49 (well below the measured detection need). */
internal const val HONOR_CAMERA_POLL_INTERVAL_MS = 2_000L

/** #2108: cadence of the voice-recorder foreground watch. A recorder must release the mic before its record press. */
internal const val RECORDER_FOREGROUND_POLL_INTERVAL_MS = 1_000L

/** #2108: how long the first wake arm waits for the voice-recorder watcher's first report before it arms anyway. */
internal const val RECORDER_FIRST_REPORT_TIMEOUT_MS = 5_000L

/**
 * #1502: release every Jandal-owned microphone capture so the Honor Camera can record.
 *
 * The suspension latch is set *before* any capture is released: every re-arm path (voice-session
 * event, wake-command handoff terminal, debug resume hook) checks that latch, so none of them can
 * take the microphone back while the release is still in flight. On BKQ-N49 the wake detector is
 * not the only Jandal-owned capture that can block the camera — a session left over from a
 * wake→STT flow holds one too, hence [releaseVoiceCapture].
 *
 * Both releases are attempted even when one of them throws: a single failing release must not
 * leave the other capture holding the microphone. The first failure is re-thrown so the caller can
 * retry the whole release on its next attempt.
 */
internal fun releaseWakeCaptureForCamera(
    suspendLatch: () -> Unit,
    releaseWakeDetector: () -> Unit,
    releaseVoiceCapture: () -> Unit,
) {
    suspendLatch()
    var failure: Exception? = null
    fun attempt(release: () -> Unit) {
        try {
            release()
        } catch (e: Exception) {
            Log.w(TAG, "WakeWordService: releasing a microphone capture failed", e)
            val first = failure
            if (first == null) failure = e else first.addSuppressed(e)
        }
    }
    attempt(releaseWakeDetector)
    attempt(releaseVoiceCapture)
    failure?.let { throw it }
}

/**
 * #1502: release Jandal's captures, then stop the wake service — but only once they were released.
 *
 * Stopping the service cancels the scope the camera monitor runs in, and that monitor owns the
 * only retry cadence for this cleanup. Stopping after a *failed* release therefore destroys the one
 * mechanism that can hand a capture back: on BKQ-N49 a recognizer-held capture would keep blocking
 * the camera while nothing was left to release it. The failure propagates instead, so the monitor
 * stays alive and repeats the whole release — latch, wake detector, voice capture — on its next
 * tick. Only a completed release stops the service.
 */
internal fun releaseWakeCaptureThenStop(
    suspendLatch: () -> Unit,
    releaseWakeDetector: () -> Unit,
    releaseVoiceCapture: () -> Unit,
    stopService: () -> Unit,
) {
    releaseWakeCaptureForCamera(suspendLatch, releaseWakeDetector, releaseVoiceCapture)
    stopService()
}

/**
 * Promote the service to the microphone foreground state without allowing Android's
 * while-in-use eligibility failure to escape the service start callback.
 *
 * The callback is deliberately limited to the [startForeground] call site so unrelated
 * service defects are not suppressed. The caller decides how to stop and diagnose a
 * rejected start.
 */
internal fun tryPromoteToMicrophoneForeground(
    promote: () -> Unit,
    onRejected: (Exception) -> Unit,
): Boolean {
    return try {
        promote()
        true
    } catch (error: SecurityException) {
        onRejected(error)
        false
    } catch (error: ServiceStartNotAllowedException) {
        onRejected(error)
        false
    }
}

/**
 * #2379: on API 34+ Android refuses a microphone foreground start from the background, including BOOT_COMPLETED and a
 * process start with no visible activity. Such a start waits for [MainActivity.onResume] instead.
 */
internal fun shouldDeferWakeStartUntilVisible(sdkInt: Int, appVisible: Boolean, serviceRunning: Boolean): Boolean =
    sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !appVisible && !serviceRunning

/**
 * Foreground service that keeps [WakeWordDetector] running continuously.
 *
 * Started when "Listen for Hey Jandal" is enabled in Settings → Voice.
 *
 * **Mic arbitration:** [WakeWordDetector] holds a raw [android.media.AudioRecord] continuously.
 * To avoid blocking [android.speech.SpeechRecognizer] when the widget, Side key, or any other
 * caller opens a voice session, this service observes [VoiceInputController.events]:
 * - [VoiceInputEvent.ListeningRequested] (native, before the recognizer exists) or
 *   [VoiceInputEvent.ListeningStarted] → stop the detector (release AudioRecord); #2027
 * - [VoiceInputEvent.ListeningStopped] → re-arm the detector
 *
 * This handles every caller (widget, assistant session, chat) automatically with no
 * explicit coordination required from those callers.
 *
 * On wake word detection:
 * 1. Plays the start-listening cue
 * 2. Starts STT via [VoiceInputController] on [VoiceCaptureMode.AlertCommand]
 * 3. Opens the Hey Jandal overlay (#2081), which takes the transcript through [WakeOverlayChannel]
 *    and shows the same listening overlay as the long-press flow, then routes to ActionsScreen.
 *
 * **Security:** [VoiceCommandActivity] is exported=true (required for assistant eligibility).
 * To prevent external apps from injecting arbitrary transcripts, [pendingWakeWordTranscript]
 * is set in this service's process memory immediately before [startActivity]. The activity
 * reads and clears it, and only trusts the extra when the in-process value matches.
 * External callers cannot access this JVM field.
 *
 * If [WakeWordDetector.isAvailable] is false (model not yet trained, see #984),
 * the service posts a notification explaining this and stops itself.
 */
@AndroidEntryPoint
class WakeWordService : Service() {

    @Inject lateinit var wakeWordDetector: WakeWordDetector
    @Inject lateinit var voiceInputController: VoiceInputController
    @Inject lateinit var cuePlayer: StartListeningCuePlayer
    @Inject lateinit var modelDownloadManager: ModelDownloadManager
    @Inject lateinit var wakeWordPreferences: WakeWordPreferences
    @Inject lateinit var heardCallForHelpGate: HeardCallForHelpGate
    /** Lazy: the router is built only when a capture fails after words (#2877). */
    @Inject lateinit var quickIntentRouter: dagger.Lazy<QuickIntentRouter>
    /** The latest wake capture; the call-for-help check answers for no other (#2877). */
    @Volatile private var wakeCaptureId = 0L
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var eventCollectorJob: Job? = null

    /** #1502: exactly one Honor-camera foreground monitor per service lifetime. */
    private var cameraMonitorJob: Job? = null
    /** #2108: exactly one voice-recorder foreground monitor per service lifetime. Not Honor-gated; it needs Usage Access. */
    private var recorderMonitorJob: Job? = null

    /**
     * #1502: latch set while Jandal must not hold the microphone (Honor Camera foreground, or the
     * camera-coexistence capability was lost). Re-arm paths refuse to take the microphone while it
     * is set, so a camera-suspension cannot be undone by a concurrent voice-session event.
     */
    @Volatile private var isWakeCaptureSuspended = false

    /** True while a Jandal voice session (push-to-talk, assistant, widget) owns the microphone. */
    @Volatile private var isVoiceSessionActive = false

    /** Last text pushed to the ongoing notification; avoids redundant updates on every re-arm. */
    @Volatile private var notificationText = NOTIFICATION_TEXT_LISTENING
    /** The user's "Pause Hey Jandal" choice from the notification (#2109); see [WakeUserPause]. */
    private val userPause = WakeUserPause()

    /** True while [handleDetection] owns a live STT session; suppresses the observer's re-arm. */
    @Volatile private var isHandlingDetection = false
    /** Releases and re-arms the mic once per voice session (#2027); see [WakeMicYieldGate]. */
    private val micGate = WakeMicYieldGate(
        releaseMic = {
            Log.i(TAG, "WakeWordService: yielding mic to voice session")
            wakeWordDetector.stop()
        },
        rearmMic = { rearmDetectorLocked() },
        // The wake handoff owns the session and re-arms on its own terminal event.
        rearmAllowed = { !isHandlingDetection },
        // #2178: the in-app capture's end drops any SILENCED back-off it caused, so the wake mic re-arms at once.
        onOwnSessionEnded = { contentionGate.onOwnVoiceCaptureEnded() },
        onStaleStop = { owner, stop -> JandalEvents.record("wake", "mic_stop_ignored", "owner" to owner, "stop" to stop) },
    )

    /** Serialises voice events and recording-client updates, since both start and stop the detector (#2108). */
    private val micLock = Mutex()

    /** Set first in [onDestroy]; a re-arm that started on the worker checks it again after its start (see [armUnlessDestroyed]). */
    @Volatile private var serviceDestroyed = false

    /** Audio-framework events from [recordingCallback] and [audioModeListener], consumed in order by [contentionEventsJob]. */
    private val contentionEvents = Channel<MicContentionEvent>(Channel.UNLIMITED)
    private var contentionEventsJob: Job? = null
    @Volatile private var recordingCallbackRegistered = false

    private val recordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            contentionEvents.trySend(MicContentionEvent.Clients(configs.map { it.toMicClient() }))
        }
    }

    /** A phone call (MODE_IN_CALL) pauses the wake mic like another app's recording does (#2108). */
    private val audioModeListener = AudioManager.OnModeChangedListener { mode ->
        contentionEvents.trySend(MicContentionEvent.AudioMode(inCall = mode == AudioManager.MODE_IN_CALL))
    }

    /**
     * Pauses wake capture while another app records or Jandal's capture is silenced, and re-arms when that
     * ends (#2108). See [WakeMicContentionGate]. Yields to voice sessions through [micGate] as well.
     */
    private val contentionGate: WakeMicContentionGate = WakeMicContentionGate(
        releaseMic = { cause ->
            val reason = when (cause) {
                MicContention.OTHER_APP -> "another app is recording"
                MicContention.SILENCED -> "audio server silenced wake capture"
                MicContention.PHONE_CALL -> "phone call in progress"
                MicContention.RECORDER_FOREGROUND -> "voice recorder in foreground"
            }
            // While the user has paused, the detector is already stopped (#2109): say so rather than log a release.
            val action = if (userPause.paused) "wake mic already off (user pause)" else "releasing wake mic"
            Log.i(TAG, "WakeWordService: $reason — $action")
            // A SILENCED pause logs once per back-off run, from onSilenceRunStarted; a failed probe is not a new run.
            if (cause != MicContention.SILENCED) JandalEvents.record("wake", "mic_contention_pause", "cause" to cause)
            // A silence probe repeats every 10 to 120 s, and a release while the user has paused is expected (#2109).
            if (cause == MicContention.OTHER_APP && !userPause.paused) {
                recordServiceError(WakeCategory.MIC_CONTENDED_BY_OTHER_APP)
            }
            wakeWordDetector.stop()
            refreshNotification()
        },
        rearmMic = { rearmDetectorLocked() },
        // A voice session or wake handoff owns the mic; its own terminal event re-arms the detector.
        rearmAllowed = { !isHandlingDetection && !micGate.voiceSessionActive },
        // The wake detector's own capture and the speech-to-text recorders are Jandal's, not another app's (#2109).
        ownSessionIds = { setOfNotNull(wakeWordDetector.captureSessionId) + OwnMicCaptureSessions.snapshot() },
        clockMs = { SystemClock.elapsedRealtime() },
        scheduleRecheck = { delayMs ->
            serviceScope.launch {
                delay(delayMs)
                micLock.withLock { contentionGate.onHoldRecheck(currentMicClients()) }
            }
        },
        // #2178: each non-SILENCED pause logs its resume; a SILENCED back-off run logs once at its start and once at its end.
        onContentionResumed = { cause, source, heldMs ->
            JandalEvents.record("wake", "mic_contention_resume", "cause" to cause, "source" to source, "held_ms" to heldMs)
        },
        onSilenceRunStarted = { JandalEvents.record("wake", "mic_contention_pause", "cause" to MicContention.SILENCED) },
        onSilenceRunEnded = { end, probeCount, heldMs ->
            JandalEvents.record(
                "wake",
                "mic_contention_resume",
                "cause" to MicContention.SILENCED,
                "source" to end,
                "probe_count" to probeCount,
                "held_ms" to heldMs,
            )
        },
    )

    /** One-shot guard: verifier model provisioning is requested at most once per service lifetime. */
    @Volatile private var wakeVerifierProvisionRequested = false

    /**
     * #1439: the low-band wake verifier prefers the Whisper tiny.en catalogue model
     * (the only model that recognises the fixed wake phrase). Queue the download
     * through the existing catalogue flow when the files are missing; verification
     * rejects low-band candidates until they arrive.
     */
    private fun ensureWakeVerifierModels() {
        if (wakeVerifierProvisionRequested) return
        wakeVerifierProvisionRequested = true
        val missing = missingWakeVerifierModelFiles(this)
        if (missing.isEmpty()) return
        val models = wakeVerifierKernelModels()
        if (models.isEmpty()) {
            Log.w(TAG, "WakeWordService: wake-verifier catalogue entries missing for $missing")
            return
        }
        models.forEach { modelDownloadManager.startDownload(it, source = DownloadSource.AUTO_QUEUED) }
        Log.i(TAG, "WakeWordService: queued wake-verifier model download(s): $models")
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        instance = WeakReference(this)
        heardCallForHelpGate.register(this) { heard, sessionId ->
            sessionId == wakeCaptureId && quickIntentRouter.get().cutCallCommand(heard) != null
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // If RECORD_AUDIO is not granted, refuse to start the foreground service.
        // startForeground with foregroundServiceType=microphone requires RECORD_AUDIO
        // or FOREGROUND_SERVICE_MICROPHONE — without it Android throws SecurityException.
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "WakeWordService: RECORD_AUDIO not granted — refusing to start")
            stopSelf(startId)
            recordServiceError(WakeCategory.RECORD_AUDIO_PERMISSION_MISSING)
            return START_NOT_STICKY
        }

        // #2145: a Pause or Resume from the notification is applied before the foreground notification is built, so the
        // notification startForeground posts shows the state the user chose. A rejected promotion reverts the change.
        val setUp = eventCollectorJob?.isActive == true
        val promotion = promoteWithUserAction(
            pause = userPause,
            action = intent?.action,
            setUp = setUp,
            cameraSuspended = isWakeCaptureSuspended,
            contention = contentionGate.currentCause(),
            promote = { text ->
                startForeground(NOTIFICATION_ID, buildNotification(text))
                // Recorded only once startForeground has accepted the text, so the dedupe never trusts an unposted one.
                notificationText = text
            },
            onRejected = { error ->
                Log.w(
                    TAG,
                    "WakeWordService: microphone FGS promotion not allowed; " +
                        "will retry when the app is foreground (${error.message})",
                )
                recordServiceError(WakeCategory.MICROPHONE_FGS_START_NOT_ALLOWED)
            },
        )
        if (!promotion.promoted) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // #2379: the service is in the foreground now, so a paused notice posted before it is stale.
        cancelPausedNotice(this)

        // #2109: the notification's Pause and Resume actions arrive here, after the foreground promotion. They act
        // only on a set-up service. A Pause on a fresh instance has nothing to pause, and listening would undo it, so
        // the service stops. A Resume falls through to the normal start path.
        when (intent?.action) {
            ACTION_PAUSE -> {
                if (!setUp) {
                    Log.i(TAG, "WakeWordService: pause action on a service that is not set up — stopping")
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                if (promotion.pauseChanged) pauseByUser()
                return START_STICKY
            }
            ACTION_RESUME -> if (setUp) {
                if (promotion.pauseChanged) resumeByUser()
                return START_STICKY
            }
        }

        // #1502: on the Honor device where the camera contends for the microphone, wake capture may
        // only run with Usage Access — without it Jandal cannot learn that the camera needs the
        // microphone and would silently block video recording.
        //
        // This refusal deliberately runs *after* the foreground promotion: a service started with
        // startForegroundService() must reach startForeground() or Android kills the process with
        // ForegroundServiceDidNotStartInTimeException. The service is stopped immediately after, so
        // the ongoing notification never outlives the refusal.
        if (!HonorCameraCoexistence.isWakeCaptureAllowed(this)) {
            Log.w(
                TAG,
                "WakeWordService: Usage Access missing on ${Build.MANUFACTURER} ${Build.MODEL} " +
                    "— refusing to start wake capture",
            )
            stopSelf(startId)
            recordServiceError(WakeCategory.USAGE_ACCESS_MISSING)
            return START_NOT_STICKY
        }

        if (!wakeWordDetector.isAvailable) {
            Log.i(TAG, "WakeWordService: model not yet available (#984) — stopping")
            recordServiceError(WakeCategory.WAKE_MODEL_UNAVAILABLE)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        // Guard: if the detector and collector are already running (re-delivery of a
        // START_STICKY intent or a spurious onResume retry), do not start duplicates.
        if (eventCollectorJob?.isActive == true) {
            Log.d(TAG, "WakeWordService: already running — ignoring duplicate onStartCommand")
            return START_STICKY
        }
        JandalEvents.record("service", "wake_word", "outcome" to LifecycleOutcome.STARTED)

        Log.i(TAG, "WakeWordService: starting wake word detection")
        // #2108: observe other apps' mic clients before the first arm, so a recorder already running at
        // service start keeps the wake detector paused from the beginning.
        registerRecordingCallback()
        // #2108: Usage Access is watched through AppOps, so a grant or revoke takes effect without a poll.
        // #2221: the listener is registered before the grant is read; watchUsageAccess reads the first state itself.
        stopUsageAccessWatch = watchUsageAccess(this, usageAccessGranted)
        startWakeCapture()
        // #2944: fill the recogniser answer the wake command reads, in the background. Without this, a service
        // started with no chat open would route the first wake command from an empty cache.
        serviceScope.launch { refreshWakeLocaleAnswer(voiceInputController) }

        // Automatically yield the AudioRecord whenever another voice session is active.
        eventCollectorJob = serviceScope.launch {
            // #2027: yield on the pre-start ListeningRequested as well as ListeningStarted; re-arm on the
            // ListeningStopped of the session that owns the yield. micLifecycleEvents also carries a
            // replaced native session's close, which the gate's owner check keeps from re-arming.
            voiceInputController.micLifecycleEvents.collect { event ->
                micLock.withLock {
                    micGate.onVoiceEvent(event)
                    isVoiceSessionActive = micGate.voiceSessionActive
                }
            }
        }
        // #2108: step aside while another app records. One consumer keeps callback updates in order.
        contentionEventsJob = serviceScope.launch {
            for (event in contentionEvents) {
                micLock.withLock { contentionDispatch.dispatch(event) }
            }
        }

        startHonorCameraMonitor()
        startRecorderForegroundMonitor()

        return START_STICKY
    }

    /** #2108, #2221: applies each contention event in order and refreshes the notification after each one. */
    private val contentionDispatch = MicContentionEventDispatch(
        gate = contentionGate,
        onRecorderReport = { firstRecorderArm.onReport() },
        afterEvent = { refreshNotification() },
    )

    /** #2108: whether Usage Access is granted, kept current by an AppOps listener rather than a poll. */
    private val usageAccessGranted = MutableStateFlow(false)
    private var stopUsageAccessWatch: (() -> Unit)? = null

    /** #2108: the first wake arm after a start with Usage Access waits for the recorder watcher's first report. */
    private val firstRecorderArm = WakeFirstArmGate { rearmDetectorLocked() }

    private fun currentInCall(): Boolean = getSystemService(AudioManager::class.java)?.mode == AudioManager.MODE_IN_CALL

    override fun onDestroy() {
        serviceDestroyed = true
        instance = null
        heardCallForHelpGate.unregister(this)
        JandalEvents.record("service", "wake_word", "outcome" to LifecycleOutcome.STOPPED)
        cameraMonitorJob = null
        recorderMonitorJob = null
        unregisterRecordingCallback()
        stopUsageAccessWatch?.invoke()
        stopUsageAccessWatch = null
        wakeWordDetector.stop()
        // #2081: a transcript still held when the service dies can no longer be tapped; journal it.
        if (WakeWordHandoff.dropAll() != null) {
            cancelWakeOverlayNotification()
            AcousticJournalBridge.record(
                type = AcousticEventType.COMMAND_ROUTING_RESULT,
                metadata = { mapOf("outcome" to "failed", "category" to "held_expired_undelivered") },
            )
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Refusals and yields reach the acoustic journal (debug) and the support export (#1870). */
    private fun recordServiceError(category: WakeCategory) {
        AcousticJournalBridge.record(
            type = AcousticEventType.SERVICE_ERROR,
            metadata = { mapOf("category" to category.name.lowercase()) },
        )
        JandalEvents.record("service", "wake_error", "category" to category)
    }

    // ── Honor camera coexistence (#1502) ───────────────────────────────────────

    /**
     * #1502: take the microphone, but only once wake capture may legitimately run.
     *
     * Unaffected devices arm straight away, unless Usage Access is granted: then the recorder watcher's first report
     * arms (#2108). On the affected Honor device the camera monitor owns
     * the first arm: it establishes the current foreground package from usage aggregation and
     * reports it, so a service or process restart while the Honor Camera has already been in front
     * cannot take the microphone first and fix it on a later poll — a camera foreground for longer
     * than any event window appears in no window at all.
     */
    private fun startWakeCapture() {
        if (HonorCameraCoexistence.isAffectedDevice(this)) {
            startHonorCameraMonitor()
        } else if (usageAccessGranted.value) {
            // #2108: the recorder watcher's first report says what is in front, and that report arms. The timeout arms
            // anyway if the report never comes, so an unanswered foreground query cannot keep wake listening off.
            firstRecorderArm.expectReport()
            serviceScope.launch {
                delay(RECORDER_FIRST_REPORT_TIMEOUT_MS)
                micLock.withLock { firstRecorderArm.onTimeout() }
            }
        } else {
            requestRearm()
        }
    }

    /**
     * #1502: start the single Honor-camera foreground monitor.
     *
     * Only runs on the proven affected device (Usage Access is already verified by the refusal
     * above), inside [serviceScope] so it never blocks the main thread and is cancelled with the
     * service. Guarded so repeated `onStartCommand` deliveries cannot create a second monitor.
     */
    private fun startHonorCameraMonitor() {
        if (!HonorCameraCoexistence.isAffectedDevice(this)) return
        if (cameraMonitorJob?.isActive == true) return
        cameraMonitorJob = serviceScope.launch {
            ForegroundAppMonitor(
                source = UsageStatsForegroundEventSource(applicationContext),
                targetPackages = setOf(HonorCameraCoexistence.CAMERA_PACKAGE),
                pollIntervalMs = HONOR_CAMERA_POLL_INTERVAL_MS,
                currentForegroundPackage = UsageStatsCurrentForegroundSource(applicationContext),
                isReady = { HonorCameraCoexistence.hasUsageAccess(this@WakeWordService) },
                onTargetEntered = { suspendForHonorCamera() },
                onTargetExited = { resumeAfterHonorCamera() },
                onUnavailable = { onHonorCameraCoexistenceUnavailable() },
            ).run()
        }
    }

    /**
     * #2108: start the single voice-recorder foreground monitor. It runs on any device, not only the Honor
     * BKQ-N49. It runs while Usage Access is granted and waits on the grant otherwise; the grant is watched through
     * AppOps, not polled. When the grant is revoked, monitoring ends and waits again. Without Usage Access nothing
     * else changes: the notification Pause still works. It never stops the service.
     */
    private fun startRecorderForegroundMonitor() {
        if (recorderMonitorJob?.isActive == true) return
        recorderMonitorJob = serviceScope.launch {
            val powerManager = getSystemService(PowerManager::class.java)
            val screenOffPoll = ScreenOffPollGate()
            runWhileUsageAccessGranted(usageAccessGranted) {
                Log.i(TAG, "WakeWordService: usage access present — voice recorder watcher running")
                ForegroundAppMonitor(
                    source = UsageStatsForegroundEventSource(applicationContext),
                    targetPackages = VoiceRecorderApps.PACKAGES,
                    pollIntervalMs = RECORDER_FOREGROUND_POLL_INTERVAL_MS,
                    currentForegroundPackage = UsageStatsCurrentForegroundSource(applicationContext),
                    isReady = { usageAccessGranted.value },
                    // #2108, #2221: one foreground read when the screen turns off, then none until it is on.
                    pollingEnabled = { screenOffPoll.shouldPoll(powerManager?.isInteractive != false) },
                    onTargetEntered = { contentionEvents.trySend(MicContentionEvent.ForegroundRecorder(true)) },
                    onTargetExited = { contentionEvents.trySend(MicContentionEvent.ForegroundRecorder(false)) },
                    onUnavailable = { contentionEvents.trySend(MicContentionEvent.ForegroundRecorder(false)) },
                ).run()
                Log.i(TAG, "WakeWordService: usage access gone — voice recorder watcher waiting")
            }
        }
    }

    /**
     * #1502: the Honor Camera took the foreground — hand the microphone over before it records.
     *
     * The service and its foreground notification stay alive; only Jandal-owned captures are
     * released.
     */
    private fun suspendForHonorCamera() {
        Log.i(TAG, "WakeWordService: ${HonorCameraCoexistence.CAMERA_PACKAGE} foreground — releasing microphone")
        releaseWakeCaptureForCamera(
            suspendLatch = { isWakeCaptureSuspended = true },
            releaseWakeDetector = { wakeWordDetector.stop() },
            releaseVoiceCapture = { voiceInputController.stopListening() },
        )
        recordServiceError(WakeCategory.CAMERA_FOREGROUND_YIELD)
        refreshNotification()
    }

    /**
     * #1502: the Honor Camera left the foreground — re-arm, but only when every condition that
     * permits wake listening still holds.
     */
    private suspend fun resumeAfterHonorCamera() {
        isWakeCaptureSuspended = false
        val heyJandalEnabled = try {
            wakeWordPreferences.heyJandalEnabled.first()
        } catch (e: Exception) {
            Log.w(TAG, "WakeWordService: could not read Hey Jandal preference", e)
            true
        }
        val mayArm = mayRearmAfterCamera(
            heyJandalEnabled = heyJandalEnabled,
            recordAudioGranted = ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.RECORD_AUDIO,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED,
            captureSuspended = isWakeCaptureSuspended,
            voiceSessionActive = isVoiceSessionActive || isHandlingDetection,
            captureAllowed = HonorCameraCoexistence.isWakeCaptureAllowed(this),
        )
        if (!mayArm) {
            Log.i(TAG, "WakeWordService: camera left foreground but wake capture may not re-arm yet")
            return
        }
        Log.i(TAG, "WakeWordService: camera not foreground — arming wake capture")
        micLock.withLock { rearmDetectorLocked() }
    }

    /**
     * #1502: Usage Access was revoked while the monitor was running, so Jandal can no longer yield
     * the microphone to the camera. Release every Jandal-owned capture and then stop: listening
     * must not continue indefinitely without the capability that protects the camera.
     *
     * The stop is conditional on the release completing. A failed release is reported to the
     * monitor, which keeps this service alive and retries the whole release on its next cadence;
     * stopping here instead would cancel that retry along with the monitor and could leave a
     * capture holding the microphone with no one left to release it. Voice settings turns Hey
     * Jandal off and explains what is needed the next time it is opened.
     */
    private fun onHonorCameraCoexistenceUnavailable() {
        Log.w(TAG, "WakeWordService: Usage Access lost — releasing microphone and stopping")
        recordServiceError(WakeCategory.USAGE_ACCESS_REVOKED)
        releaseWakeCaptureThenStop(
            suspendLatch = { isWakeCaptureSuspended = true },
            releaseWakeDetector = { wakeWordDetector.stop() },
            releaseVoiceCapture = { voiceInputController.stopListening() },
            stopService = { stopSelf() },
        )
    }

    // ── Detection handoff ──────────────────────────────────────────────────────

    private fun handleDetection(generationId: Long, sessionId: Long) {
        val handoffCaptureIds = HashSet<Long>()
        serviceScope.launch {
            isHandlingDetection = true
            try {
                runWakeOverlayHandoff(
                    wakeWordDetector = wakeWordDetector,
                    voiceInputController = voiceInputController,
                    cuePlayer = cuePlayer,
                    generationId = generationId,
                    sessionId = sessionId,
                    onError = { msg -> if (msg.isNotBlank()) showWakeWordError(msg) },
                    routeTranscript = ::routeTranscript,
                    onSessionTerminal = {
                        isHandlingDetection = false
                        if (WakeWordHandoff.heldTranscript?.wakeToken != WakeOverlayChannel.currentToken()) {
                            cancelWakeOverlayNotification()
                        }
                        requestRearmAfterHandoff(handoffCaptureIds.toSet())
                        // #2944: a timed-out first check or a language change is picked up by the next wake.
                        serviceScope.launch { refreshWakeLocaleAnswer(voiceInputController) }
                    },
                    // #1502: a camera-driven yield must not be undone by the session's retry.
                    capturePermitted = { !isWakeCaptureSuspended },
                    openOverlay = ::showWakeOverlay,
                    onCaptureStarted = {
                        handoffCaptureIds += it
                        wakeCaptureId = it
                    },
                    cutCallCommand = { quickIntentRouter.get().cutCallCommand(it) },
                )
            } catch (e: CancellationException) {
                isHandlingDetection = false
                throw e
            }
        }
    }
    private fun showWakeWordError(message: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * #1930: opens the Hey Jandal overlay once the mic-ready cue has played. [token] names the live
     * capture, so the overlay's cancel applies only to it. A failed launch leaves the capture running.
     * #2081: without an interactive, unlocked device and a visible Jandal window, it opens through the
     * assistant session when Jandal is the assistant; otherwise through a tap-to-open notification.
     */
    private fun showWakeOverlay(token: Long) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val route = chooseWakeOverlayRoute(
            interactive = pm.isInteractive,
            keyguardLocked = km.isKeyguardLocked,
            jandalVisible = JandalActivityVisibility.isVisible,
            assistantSessionAvailable = JandalVoiceInteractionService.isActive,
        )
        Log.i(TAG, "WakeWordService: wake overlay route=$route token=$token")
        when (route) {
            WakeOverlayRoute.DIRECT_ACTIVITY -> try {
                startActivity(wakeOverlayIntent(token, held = false))
            } catch (e: Exception) {
                // Not fatal: the transcript is held for a tap if the overlay does not open (#2081).
                Log.w(TAG, "WakeWordService: could not open the wake overlay", e)
            }
            WakeOverlayRoute.ASSISTANT_SESSION -> {
                if (!JandalVoiceInteractionService.showWakeSession(token)) {
                    postWakeOverlayNotification(nm = nm, token = token, held = false)
                }
            }
            WakeOverlayRoute.TAP_NOTIFICATION -> postWakeOverlayNotification(nm = nm, token = token, held = false)
        }
    }

    /** The overlay activity for capture [token]; [held] delivers a transcript the overlay could not take (#2081). */
    private fun wakeOverlayIntent(token: Long, held: Boolean): Intent =
        Intent(this, VoiceCommandActivity::class.java).apply {
            putExtra(EXTRA_WAKE_OVERLAY, true)
            putExtra(EXTRA_WAKE_TOKEN, token)
            putExtra(EXTRA_WAKE_HELD, held)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    /**
     * Posts the overlay as a tap-to-open notification (#2081). A tap is user-initiated, so the start is
     * allowed with the screen off or locked. The channel is silent: the notification appears while the
     * user is speaking.
     */
    private fun postWakeOverlayNotification(nm: NotificationManager, token: Long, held: Boolean) {
        nm.deleteNotificationChannel(LEGACY_WAKE_OVERLAY_CHANNEL_ID)
        nm.createNotificationChannel(
            NotificationChannel(
                WAKE_OVERLAY_CHANNEL_ID,
                "Hey Jandal voice overlay",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Opens the Hey Jandal voice overlay after a wake word"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            },
        )
        val pending = PendingIntent.getActivity(
            this,
            token.toInt(),
            wakeOverlayIntent(token, held),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        nm.notify(
            WAKE_OVERLAY_NOTIFICATION_ID,
            Notification.Builder(this, WAKE_OVERLAY_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Hey Jandal")
                .setContentText("Tap to continue")
                .setContentIntent(pending)
                .setAutoCancel(true)
                .setTimeoutAfter(WAKE_OVERLAY_NOTIFICATION_TIMEOUT_MS)
                .build(),
        )
    }

    /** #2081: the overlay is up, or the session ended with nothing held, so its notification goes. */
    private fun cancelWakeOverlayNotification() {
        (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
            ?.cancel(WAKE_OVERLAY_NOTIFICATION_ID)
    }

    /**
     * #2081: a held transcript lives as long as its notification. If nothing taps it in time it is
     * dropped and journalled as undelivered, so no command is lost silently. The tap path checks the
     * same window against the elapsed-realtime clock, so a late timer cannot deliver a stale transcript.
     */
    private fun scheduleHeldExpiry(token: Long) {
        serviceScope.launch {
            delay(WAKE_OVERLAY_NOTIFICATION_TIMEOUT_MS)
            if (WakeWordHandoff.expireHeld(token) != null) {
                cancelWakeOverlayNotification()
                Log.w(TAG, "WakeWordService: held wake command expired without a tap (token=$token)")
                AcousticJournalBridge.record(
                    type = AcousticEventType.COMMAND_ROUTING_RESULT,
                    metadata = { mapOf("outcome" to "failed", "category" to "held_expired_undelivered") },
                )
            }
        }
    }


    // ── Other apps' microphone use (#2108) ─────────────────────────────────────

    /** Registers the recording callback and seeds the contention state from the current clients. */
    private fun registerRecordingCallback() {
        if (recordingCallbackRegistered) return
        val audioManager = getSystemService(AudioManager::class.java) ?: return
        audioManager.registerAudioRecordingCallback(recordingCallback, Handler(Looper.getMainLooper()))
        audioManager.addOnModeChangedListener(mainExecutor, audioModeListener)
        recordingCallbackRegistered = true
        // Synchronous: the detector is not armed yet, so this only sets the initial pause state.
        contentionGate.onRecordingClients(
            audioManager.activeRecordingConfigurations.map { it.toMicClient() },
        )
        contentionGate.onAudioMode(audioManager.mode == AudioManager.MODE_IN_CALL)
    }

    private fun unregisterRecordingCallback() {
        contentionEventsJob?.cancel()
        contentionEventsJob = null
        if (!recordingCallbackRegistered) return
        recordingCallbackRegistered = false
        getSystemService(AudioManager::class.java)?.let { audioManager ->
            audioManager.unregisterAudioRecordingCallback(recordingCallback)
            audioManager.removeOnModeChangedListener(audioModeListener)
        }
    }

    private fun AudioRecordingConfiguration.toMicClient() = MicRecordingClient(
        sessionId = clientAudioSessionId,
        source = clientAudioSource,
        silenced = isClientSilenced,
    )

    /** Active microphone clients now, for a re-sync outside the recording callback (#2109). */
    private fun currentMicClients(): List<MicRecordingClient> =
        getSystemService(AudioManager::class.java)?.activeRecordingConfigurations?.map { it.toMicClient() }.orEmpty()

    /**
     * Runs [block] under [micLock], queued in call order (see [launchQueuedUnder]). Callers outside the lock use this,
     * so a pause and a resume cannot race each other (#2109).
     */
    private fun launchUnderMicLock(block: () -> Unit): Job =
        serviceScope.launchQueuedUnder(micLock, Dispatchers.Default, block)

    /** Re-arms the detector from a caller outside [micLock]. The re-arm itself checks every condition (#2109). */
    private fun requestRearm() = launchUnderMicLock { rearmDetectorLocked() }

    /**
     * Re-arms from the wake hand-off's terminal event (#2030). [WakeMicYieldGate.onHandoffTerminal] decides under
     * [micLock], so a voice session that took the mic after the hand-off started keeps the detector released.
     */
    private fun requestRearmAfterHandoff(handoffCaptureIds: Set<Long>) = launchUnderMicLock {
        val rearm = micGate.onHandoffTerminal(handoffCaptureIds)
        isVoiceSessionActive = micGate.voiceSessionActive
        Log.i(
            TAG,
            "WakeWordService: hand-off terminal rearm=$rearm handling=$isHandlingDetection " +
                "voiceActive=$isVoiceSessionActive ids=$handoffCaptureIds",
        )
        if (rearm && !isHandlingDetection) rearmDetectorLocked()
    }

    /** Releases the detector from a caller outside [micLock], so a start cannot race the stop (#2109). */
    private fun requestDetectorRelease() = launchUnderMicLock { wakeWordDetector.stop() }

    /** The notification's Pause action, once [WakeUserPause] changed: release the mic until resumed (#2109). */
    private fun pauseByUser() {
        Log.i(TAG, "WakeWordService: paused by user — releasing wake mic")
        recordWakeUserPauseEvent(paused = true)
        AcousticJournalBridge.record(type = AcousticEventType.USER_PAUSED)
        requestDetectorRelease()
        refreshNotification()
    }

    /** The notification's Resume action, once [WakeUserPause] changed: re-arm at once (#2109). */
    private fun resumeByUser() {
        Log.i(TAG, "WakeWordService: resumed by user — re-arming wake word detection")
        recordWakeUserPauseEvent(paused = false)
        AcousticJournalBridge.record(type = AcousticEventType.USER_RESUMED)
        refreshNotification()
        launchUnderMicLock {
            // A silence hold is the one pause Resume overrides; a recorder on another source still keeps the mic.
            if (contentionGate.paused) {
                contentionGate.onResumeRequested(currentMicClients(), currentInCall())
            } else {
                rearmDetectorLocked()
            }
        }
    }

    /**
     * Re-arms [wakeWordDetector] with the standard callbacks. The caller holds [micLock], so the contention gate and
     * the detector change only under that lock. [WakeUserPause] is written on the main thread and read here; it is
     * volatile. A pause that lands after this check queues its release behind this re-arm, and that release stops
     * the detector (#2109). Callers outside the lock use [requestRearm].
     */
    private fun rearmDetectorLocked() {
        // #2109: the user paused Hey Jandal from the notification. Only its Resume action re-arms.
        if (userPause.paused) {
            Log.i(TAG, "WakeWordService: paused by user — not re-arming")
            return
        }
        // #2108: a recorder, a phone call or the audio server holds the mic (or our capture is silenced); WakeMicContentionGate re-arms.
        // Re-read the clients and the call state first, so a missed callback cannot keep wake paused (#2109, #2108). If the gate
        // unpauses here it re-arms through rearmMic, so this path returns without arming a second time.
        if (contentionGate.paused) {
            Log.i(TAG, "WakeWordService: wake mic contended — re-syncing before re-arm")
            contentionGate.resync(currentMicClients(), currentInCall())
            return
        }
        // #1502: a camera-driven suspension is a latch — no re-arm path may take the microphone
        // back while the Honor Camera needs it. On top of the latch, ask whether the camera owns
        // the foreground right now: that covers a session ending between the camera appearing and
        // the monitor's next poll, and a restart that lost the latch while the camera was already
        // in front (see HonorCameraCoexistence.shouldWithholdWakeCapture).
        if (isWakeCaptureSuspended || HonorCameraCoexistence.shouldWithholdWakeCapture(this)) {
            Log.i(TAG, "WakeWordService: wake capture suspended — not re-arming")
            return
        }
        ensureWakeVerifierModels()
        if (!wakeWordDetector.isAvailable) {
            recordServiceError(WakeCategory.WAKE_MODEL_UNAVAILABLE)
            return
        }
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "WakeWordService: RECORD_AUDIO not granted — not re-arming detector")
            recordServiceError(WakeCategory.RECORD_AUDIO_PERMISSION_MISSING)
            return
        }
        val generationId = AcousticJournalBridge.allocateGenerationId()
        val started = armUnlessDestroyed(
            isDestroyed = { serviceDestroyed },
            start = {
                wakeWordDetector.start(
                    generationId = generationId,
                    onDetected = {
                        val sessionId = AcousticJournalBridge.allocateSessionId()
                        AcousticJournalBridge.record(
                            type = AcousticEventType.WAKE_CALLBACK_INVOKED,
                            generationId = generationId,
                            sessionId = sessionId,
                        )
                        handleDetection(generationId, sessionId)
                    },
                    verifyWindow = { pcm ->
                        try {
                            kotlinx.coroutines.runBlocking {
                                verifyWakeWindow(voiceInputController, pcm)
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "WakeWordService: wake word verification failed", e)
                            false
                        }
                    },
                )
            },
            stop = { wakeWordDetector.stop() },
        )
        if (!started) return
        AcousticJournalBridge.record(
            type = AcousticEventType.DETECTOR_REARMED,
            generationId = generationId,
        )
        refreshNotification()
    }

    /**
     * Hands the final transcript to the overlay attached for this capture (#2081). Returns true when the
     * overlay took it. Otherwise the transcript is held for a tap on the overlay notification (returns false)
     * and expires with a journal entry if untapped, so a command is never dropped silently.
     */
    private suspend fun routeTranscript(transcript: String): Boolean {
        val token = WakeOverlayChannel.currentToken()
        return when (val result = handOffWakeTranscript(transcript, token, clock = SystemClock::elapsedRealtime)) {
            WakeTranscriptHandoffResult.Consumed -> {
                WakeOverlayChannel.markRouted()
                cancelWakeOverlayNotification()
                true
            }
            is WakeTranscriptHandoffResult.Held -> {
                Log.w(TAG, "WakeWordService: overlay did not take the transcript (${result.reason}); held for a tap (token=$token)")
                if (result.displaced != null) {
                    AcousticJournalBridge.record(
                        type = AcousticEventType.COMMAND_ROUTING_RESULT,
                        metadata = { mapOf("outcome" to "failed", "category" to "held_replaced_undelivered") },
                    )
                }
                WakeOverlayChannel.end()
                postWakeOverlayNotification(
                    nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager,
                    token = token,
                    held = true,
                )
                scheduleHeldExpiry(token)
                false
            }
        }
    }


    // ── Notification ───────────────────────────────────────────────────────────

    private fun createNotificationChannel() =
        createWakeNotificationChannel(getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)

    private fun buildNotification(text: String): Notification {
        val tapIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        // #2109: one action, Pause while listening and Resume after the user paused.
        val paused = userPause.paused
        val toggleIntent = PendingIntent.getService(
            this,
            if (paused) 2 else 1,
            Intent(this, WakeWordService::class.java).setAction(if (paused) ACTION_RESUME else ACTION_PAUSE),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val toggleAction = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(
                this,
                if (paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause,
            ),
            if (paused) "Resume" else "Pause",
            toggleIntent,
        ).build()
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Hey Jandal")
            .setContentText(text)
            .setContentIntent(tapIntent)
            .addAction(toggleAction)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun currentWakeText(): String =
        wakeNotificationText(userPause.paused, isWakeCaptureSuspended, contentionGate.currentCause())

    /**
     * #1502, #2109: keep the ongoing notification truthful about why wake is or is not listening. No-op when
     * the text is unchanged, so repeated re-arms do not churn the notification. Each state has its own text,
     * so the text is enough to detect a change, including the Pause/Resume action.
     */
    private fun refreshNotification() {
        updateNotification(currentWakeText())
    }

    private fun updateNotification(text: String) {
        if (notificationText == text) return
        notificationText = text
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    companion object {
        const val ACTION_PAUSE  = "com.kernel.ai.assistant.WAKE_PAUSE"
        const val ACTION_RESUME = "com.kernel.ai.assistant.WAKE_RESUME"

        /** #2379: a quiet notice that Hey Jandal is paused until Jandal opens. Tapping it opens Jandal. */
        private fun showPausedNotice(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            createWakeNotificationChannel(nm)
            val openApp = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
            nm.notify(
                PAUSED_NOTICE_NOTIFICATION_ID,
                Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentTitle("Hey Jandal")
                    .setContentText("Open Jandal to turn Hey Jandal back on")
                    .setContentIntent(openApp)
                    .setAutoCancel(true)
                    .build(),
            )
        }

        private fun cancelPausedNotice(context: Context) {
            context.getSystemService(NotificationManager::class.java)?.cancel(PAUSED_NOTICE_NOTIFICATION_ID)
        }

        /** The Hey Jandal channel: quiet, shared by the ongoing notification and the paused notice. */
        private fun createWakeNotificationChannel(nm: NotificationManager) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Hey Jandal", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Always-on wake word detection"
                    setShowBadge(false)
                },
            )
        }

        /**
         * In-process authorisation token for the prefilled-transcript overlay path.
         *
         * Set by [WakeWordService.routeTranscript] immediately before [startActivity];
         * read and cleared by [VoiceCommandActivity]. Because this is a JVM field,
         * external apps cannot write it — so [VoiceCommandActivity] can trust the
         * prefilled transcript only when this matches the intent extra.
         */

        /**
         * Weak reference to the running service instance.
         * Set in [onCreate], cleared in [onDestroy].
         * All callers are in the same process — no IPC needed.
         */
        private var instance: WeakReference<WakeWordService>? = null

        fun start(context: Context) {
            startWakeService(
                context = context,
                sdkInt = Build.VERSION.SDK_INT,
                appVisible = JandalActivityVisibility.isVisible,
                serviceRunning = instance?.get() != null,
                showNotice = { showPausedNotice(context) },
            )
        }

        /** [start] with its inputs passed in, so the #2379 gate can be tested without Android state. */
        internal fun startWakeService(
            context: Context,
            sdkInt: Int,
            appVisible: Boolean,
            serviceRunning: Boolean,
            showNotice: () -> Unit,
        ) {
            // Don't start if RECORD_AUDIO is not granted — startForegroundService
            // for a service with foregroundServiceType=microphone requires it.
            if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                Log.w(TAG, "WakeWordService: RECORD_AUDIO not granted — cannot start FGS")
                return
            }
            // #2379: on API 34+ a microphone service cannot start from the background (BOOT_COMPLETED, process start
            // with no visible activity). Defer it; MainActivity.onResume starts it once Jandal is visible.
            if (shouldDeferWakeStartUntilVisible(sdkInt, appVisible, serviceRunning)) {
                Log.i(TAG, "WakeWordService: Jandal not visible — deferring Hey Jandal start until it opens")
                showNotice()
                return
            }
            try {
                context.startForegroundService(Intent(context, WakeWordService::class.java))
            } catch (e: Exception) {
                // Android restricts startForegroundService() when the app is not in the
                // foreground (ForegroundServiceStartNotAllowedException on API 31+).
                // This can happen when the DataStore preference flow re-emits on restore.
                // Log and ignore — the service will be started next time the app resumes.
                Log.w(TAG, "WakeWordService: cannot start from background: ${e.message}")
            }
        }


        fun stop(context: Context) {
            cancelPausedNotice(context)
            context.stopService(Intent(context, WakeWordService::class.java))
        }

        /**
         * Release AudioRecord so another caller can open the mic.
         * Returns the release job, which completes once the detector has stopped (#2109). Null when the service
         * is not running, so there is nothing to wait for.
         */
        fun pause(context: Context): Job? {
            val svc = instance?.get() ?: return null
            Log.i("KernelAI", "WakeWordService: pausing (mic requested by external caller)")
            return svc.requestDetectorRelease()
        }

        /**
         * Re-arm wake word detection after the STT session ends.
         * No-op (safe) if the service is not running.
         */
        fun resume(context: Context) {
            instance?.get()?.let { svc ->
                Log.i("KernelAI", "WakeWordService: resuming wake word detection")
                svc.requestRearm()
            }
        }
    }
}

internal fun VoiceInputEvent.isWakeSessionEvent(captureSessionId: Long): Boolean =
    mode == VoiceCaptureMode.AlertCommand && this.captureSessionId == captureSessionId
