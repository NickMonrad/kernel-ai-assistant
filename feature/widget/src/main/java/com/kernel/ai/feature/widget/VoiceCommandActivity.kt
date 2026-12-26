package com.kernel.ai.feature.widget

import android.Manifest
import android.content.Intent
import android.app.Activity
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.collectAsState
import android.view.HapticFeedbackConstants
import com.kernel.ai.core.voice.MicHintPolicy
import com.kernel.ai.core.voice.isSilenceError
import com.kernel.ai.core.voice.VoiceInputPreferences
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.speakRetryPrompt
import com.kernel.ai.core.voice.StartListeningCueContext
import com.kernel.ai.core.voice.StartListeningCuePlayer
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.kernel.ai.core.voice.WakeWordHandoff
import com.kernel.ai.core.permissions.recordPermissionResult
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import androidx.core.app.ActivityCompat
import com.kernel.ai.core.ui.theme.KernelAITheme
import com.kernel.ai.core.ui.voice.VoiceErrorAction
import com.kernel.ai.core.memory.prefs.ChatPreferences
import com.kernel.ai.core.memory.prefs.USE_SYSTEM_COLORS_DEFAULT
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.withVoiceRetryAttempt
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.stopListening
import com.kernel.ai.core.voice.cancelListening
import com.kernel.ai.core.voice.startListening
import com.kernel.ai.core.voice.handOffBlocksRetry
import com.kernel.ai.core.voice.latestNoticeFor
import com.kernel.ai.core.voice.logRestartCue
import com.kernel.ai.core.voice.noticesFor
import com.kernel.ai.core.voice.VoiceRecovery
import com.kernel.ai.core.voice.VoiceRefusal
import com.kernel.ai.core.voice.recoveryFor
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import com.kernel.ai.core.voice.WakeOverlayChannel
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.intent.LockedActionPolicy
import com.kernel.ai.core.voice.WAKE_OVERLAY_NOTIFICATION_ID
import com.kernel.ai.core.voice.WakeOverlayPhase
import com.kernel.ai.core.voice.AcousticEventType
import com.kernel.ai.core.voice.AcousticJournalBridge
import com.kernel.ai.core.voice.HeldTake
import com.kernel.ai.core.voice.WAKE_OVERLAY_NOTIFICATION_TIMEOUT_MS
import com.kernel.ai.core.voice.WakeOverlayState
import com.kernel.ai.core.skills.intent.LockedActionReplies
import com.kernel.ai.core.voice.VoiceSpeakRequest
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputResult
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "KernelAI"

/** Intent extra set by [WakeWordService] when it opens the overlay for a live Hey Jandal capture (#1930). */
const val EXTRA_WAKE_OVERLAY = "wake_overlay"

/** #1930: token of the live wake capture that opened the overlay; see [WakeOverlayChannel.begin]. */
const val EXTRA_WAKE_TOKEN = "wake_token"

/** #2081: set on a notification-held wake transcript delivered by tap; see [WakeWordHandoff.takeHeld]. */
const val EXTRA_WAKE_HELD = "wake_held"

/**
 * #2673: the overlay opens once to hear the answer to a held locked action's question. The first silence re-asks once
 * (#2700); a second silence, an error or a close is a no: the hold is cancelled ([LockedActionGate.answerNotHeard]).
 */
const val EXTRA_LOCKED_ANSWER = "locked_answer"

/** #2673 (L1): the one-time token [LockedAnswerToken] mints. The activity is exported, so [EXTRA_LOCKED_ANSWER] counts only with it. */
const val EXTRA_LOCKED_ANSWER_TOKEN = "locked_answer_token"

/** Saved-state key for whether this overlay hears a locked answer, so a recreated activity keeps it. */
private const val STATE_LOCKED_ANSWER = "locked_answer_state"

/** #2700 (LOW-1): saved-state key for the spent silence re-ask, so a rotation does not reset it. */
private const val STATE_LOCKED_REASKED = "locked_answer_reasked_state"

/**
 * #2673 (L1): mints and spends the one-time token for a locked-answer overlay. Only a token minted here is accepted,
 * and each token opens one overlay. [mint] is called by the assistant service when it opens the overlay.
 */
object LockedAnswerToken {
    private val random = java.security.SecureRandom()
    private var current: Long? = null

    @Synchronized
    fun mint(): Long {
        val token = random.nextLong()
        current = token
        return token
    }

    /** True once for the token [mint] last returned. Any other value, or a second spend, is false. */
    @Synchronized
    fun spend(token: Long): Boolean {
        if (current == null || current != token) return false
        current = null
        return true
    }
}

/** #2673 (L1): whether a launch asks for the locked answer with a token this process minted and has not spent. */
fun lockedAnswerAccepted(requested: Boolean, token: Long): Boolean = requested && LockedAnswerToken.spend(token)

/**
 * #2700 (MED-2): whether the capture heard nothing — silence, not a real failure. The standing silence rule
 * (ChatViewModel.onSilentChatCapture) re-asks on any of these: the no-speech category, the no-category silence
 * messages the controllers emit (#2712: Sherpa's no-speech, the native speech timeout, the native no-match and
 * blank result, matched via [SILENCE_MESSAGES] so a reword cannot silently stop the re-ask), and a blank final
 * transcript. A stall, the capture deadline or any other error is a real failure and cancels at once.
 */
internal fun lockedAnswerIsSilence(event: VoiceInputEvent): Boolean = when (event) {
    is VoiceInputEvent.Error ->
        isSilenceError(event.category, event.message)
    // #2865: a promoted partial that is not a yes or no is a cut-off command, so it is silence here too.
    is VoiceInputEvent.Transcript -> event.text.isBlank() ||
        (event.fromPartial && !LockedActionPolicy.isYes(event.text) && !LockedActionPolicy.isNo(event.text))
    else -> false
}

/** #2858: longest wait for the cancel line to end before the locked-answer overlay closes. */
internal const val LOCKED_CANCEL_LINE_MAX_MS = 6_000L

/**
 * #2700 (MED-1): the hold must outlast the whole re-ask — the prompt plus a full listening window (the native
 * alert session's silence budget is 10 s) — or the second silence would find a lapsed hold and say nothing.
 */
internal const val LOCKED_ANSWER_REASK_MIN_HOLD_MS = LockedActionGate.REASK_MIN_HOLD_MS

/**
 * #2700: whether a locked-answer capture failure re-asks once instead of cancelling the hold. True only for the
 * locked-answer overlay's first silence ([lockedAnswerIsSilence]) while the hold still covers the re-ask
 * ([LOCKED_ANSWER_REASK_MIN_HOLD_MS]), with no re-ask spent yet and no asr4all hand-off note (a handed-off
 * capture must not restart the failing native recognizer). The re-ask speaks "Sorry, I didn't catch that" and
 * reopens the mic while the hold stays live. A second silence, or any other failure, cancels the hold as before
 * (#2673).
 */
internal fun lockedAnswerSilenceReAsk(
    lockedAnswer: Boolean,
    event: VoiceInputEvent,
    alreadyReAsked: Boolean,
    handedOff: Boolean,
    remainingHoldMs: Long,
): Boolean = lockedAnswer && !alreadyReAsked && !handedOff &&
    remainingHoldMs >= LOCKED_ANSWER_REASK_MIN_HOLD_MS && lockedAnswerIsSilence(event)

/**
 * Whether the overlay says "Sorry, I didn't catch that" and listens once more (#2070, #2241). Never for a locked answer, which has
 * its own rule ([lockedAnswerSilenceReAsk]), and never after a hand-off that heard words ([handedOff], #2944).
 */
internal fun overlayMayRetry(lockedAnswer: Boolean, retryAttempted: Boolean, handedOff: Boolean): Boolean =
    !lockedAnswer && !retryAttempted && !handedOff

/** #2178: set by the assistant session when it opens the wake overlay (see JandalVoiceInteractionSession). */
const val EXTRA_WAKE_ASSISTANT_LAUNCH = "wake_assistant_launch"

/** #2178: a leave hint this soon after an assistant- or keyguard-launched wake overlay does not cancel it. */
internal const val WAKE_LEAVE_HINT_GRACE_MS = 1_500L

/** #2178 policy: whether a leave hint cancels the wake overlay. Pure, so the grace window is unit-testable. */
internal fun shouldCancelWakeOverlayOnLeaveHint(elapsedSinceStartMs: Long, startedByAssistantOrKeyguard: Boolean): Boolean =
    !(startedByAssistantOrKeyguard && elapsedSinceStartMs < WAKE_LEAVE_HINT_GRACE_MS)

/** #2178: why the wake overlay closed. Logged by enum name, which JandalEvents allows. */
internal enum class WakeOverlayDismissReason { BACK, DISMISS, USER_LEAVE_HINT, USER_LEAVE_HINT_EARLY }

/** #2178: event fields for a wake overlay dismiss or an ignored leave hint: an enum, a bounded number and a boolean. */
internal fun wakeOverlayDismissFields(
    reason: WakeOverlayDismissReason,
    elapsedMs: Long,
    startedByAssistantOrKeyguard: Boolean,
): Map<String, Any> = mapOf(
    "reason" to reason,
    "elapsed_ms" to elapsedMs,
    "assistant_or_keyguard" to startedByAssistantOrKeyguard,
)


@AndroidEntryPoint
class VoiceCommandActivity : ComponentActivity() {

    @Inject lateinit var voiceInputController: VoiceInputController
    @Inject lateinit var navigator: WidgetNavigator
    @Inject lateinit var voiceInputPreferences: VoiceInputPreferences
    @Inject lateinit var startListeningCuePlayer: StartListeningCuePlayer
    /** Volume key stops Jandal's speech while the voice overlay is open (#1873). */
    @Inject lateinit var speechStopCoordinator: com.kernel.ai.core.voice.SpeechStopCoordinator
    @Inject lateinit var chatPreferences: ChatPreferences
    @Inject lateinit var voiceOutputController: VoiceOutputController
    @Inject lateinit var voiceOutputPreferences: VoiceOutputPreferences
    @Inject lateinit var heardCallForHelpGate: com.kernel.ai.core.voice.HeardCallForHelpGate
    @Inject lateinit var quickIntentRouter: dagger.Lazy<com.kernel.ai.core.skills.QuickIntentRouter>

    private val speechStopKeys by lazy {
        com.kernel.ai.core.voice.SpeechStopKeyTracker(speechStopCoordinator::requestStop)
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (speechStopKeys.onKeyDown(keyCode, event.repeatCount)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (speechStopKeys.onKeyUp(keyCode)) return true
        return super.onKeyUp(keyCode, event)
    }

    /** Cancellable job for the 400 ms prefilled-transcript navigation delay. */
    private var prefilledNavJob: Job? = null
    /** Observer of [WakeOverlayChannel] while a Hey Jandal overlay is shown (#1930). */
    private var wakeOverlayJob: Job? = null
    private var wakeTranscriptJob: Job? = null
    /** True when launched as a Hey Jandal wake overlay (#1930); decides cancel-on-destroy. */
    private var wakeIntentSeen = false
    private var cancelledVoiceStart = false
    /** Token of the wake capture this overlay belongs to (#1930). */
    private var wakeToken = 0L
    /** #2178: when the wake overlay opened, and whether it opened from an assistant session or over the keyguard. */
    private var wakeStartedAtMs = 0L
    private var wakeStartedByAssistantOrKeyguard = false
    private var voiceStartAttemptId = 0L
    /** #2673: this overlay hears the answer to a held locked action; [lockedAnswerRouted] once a transcript went on. */
    private var lockedAnswer = false
    private var lockedAnswerRouted = false

    /** #2700 (LOW-1): the locked-answer mic has spent its one silence re-ask; saved so a rotation keeps it spent. */
    private var lockedAnswerReasked = false
    private var ownedCaptureSessionId: Long? = null
    /** Back closes a wake overlay as X does; enabled only while a wake overlay is shown. */
    private val wakeBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = dismissWakeOverlay(WakeOverlayDismissReason.BACK)
    }

    private val requestMicPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        recordPermissionResult(
            Manifest.permission.RECORD_AUDIO,
            granted,
            shouldShowRationale = !granted && ActivityCompat.shouldShowRequestPermissionRationale(
                this,
                Manifest.permission.RECORD_AUDIO,
            ),
        )
        JandalEvents.record("permission", "record_audio", "granted" to granted)
        if (granted) startVoiceSession() else finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, wakeBackCallback)
        heardCallForHelpGate.register(this) { heard, sessionId ->
            sessionId == ownedCaptureSessionId && quickIntentRouter.get().cutCallCommand(heard) != null
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)

        if (handleHeldTranscriptIntent(intent)) return
        if (intent.getBooleanExtra(EXTRA_WAKE_OVERLAY, false)) {
            // #1930: a wake intent whose capture already ended must not fall through to a new session.
            if (!handleWakeOverlayIntent(intent)) finish()
            return
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            // Permission missing — request it and return. The activity must not fall through
            // to startVoiceSession() until the permission result callback returns granted;
            // startVoiceSession() is called from the callback on grant, or finish() on deny.
            requestMicPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }

        lockedAnswer = if (savedInstanceState != null) {
            savedInstanceState.getBoolean(STATE_LOCKED_ANSWER, false)
        } else {
            lockedAnswerAccepted(
                requested = intent.getBooleanExtra(EXTRA_LOCKED_ANSWER, false),
                token = intent.getLongExtra(EXTRA_LOCKED_ANSWER_TOKEN, 0L),
            )
        }
        lockedAnswerReasked = savedInstanceState?.getBoolean(STATE_LOCKED_REASKED, false) ?: false
        // The question was spoken with the screen possibly off: the answer overlay turns it on, as a wake overlay does.
        if (lockedAnswer) setTurnScreenOn(true)
        startVoiceSession()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_LOCKED_ANSWER, lockedAnswer)
        outState.putBoolean(STATE_LOCKED_REASKED, lockedAnswerReasked)
    }

    /**
     * `launchMode="singleTask"`: a second wake-word trigger while this activity is
     * already running is delivered here, not to a fresh [onCreate]. Handle it identically.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!handleHeldTranscriptIntent(intent)) handleWakeOverlayIntent(intent)
        // Non-live wake intents and OS assistant re-triggers (no wake overlay extra) are ignored;
        // the existing voice session or overlay is still valid.
    }


    /**
     * #1930: a Hey Jandal wake opens this overlay while [WakeWordService] captures speech. Only a
     * live capture (matching token, [WakeOverlayState.Active]) may open it, so an external caller
     * cannot show a listening overlay with no capture behind it. Returns false and does nothing
     * otherwise, leaving the intent to the normal flow.
     */
    internal fun handleWakeOverlayIntent(intent: Intent): Boolean {
        if (!intent.getBooleanExtra(EXTRA_WAKE_OVERLAY, false)) return false
        val token = intent.getLongExtra(EXTRA_WAKE_TOKEN, 0L)
        if (!WakeOverlayChannel.isLive(token)) return false
        wakeIntentSeen = true
        wakeToken = token
        wakeStartedAtMs = SystemClock.elapsedRealtime()
        wakeStartedByAssistantOrKeyguard = intent.getBooleanExtra(EXTRA_WAKE_ASSISTANT_LAUNCH, false) ||
            getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        // #1930: a wake-launched overlay turns the screen on so it is visible with the screen off.
        setTurnScreenOn(true)
        WakeOverlayChannel.attachOverlay(token)
        startWakeOverlay()
        return true
    }

    /**
     * #2081: delivers a transcript held for a tap on the overlay notification. Returns true when the intent is
     * a held delivery. A transcript held past its window, or already delivered, is not routed: the overlay closes.
     */
    internal fun handleHeldTranscriptIntent(intent: Intent): Boolean {
        if (!intent.getBooleanExtra(EXTRA_WAKE_HELD, false)) return false
        getSystemService(NotificationManager::class.java).cancel(WAKE_OVERLAY_NOTIFICATION_ID)
        val heldToken = intent.getLongExtra(EXTRA_WAKE_TOKEN, 0L)
        when (val take = WakeWordHandoff.takeHeld(
            heldToken,
            SystemClock.elapsedRealtime(),
            WAKE_OVERLAY_NOTIFICATION_TIMEOUT_MS,
        )) {
            is HeldTake.Delivered -> {
                Log.i(TAG, "VoiceCommandActivity: delivered held wake transcript (token=$heldToken)")
                AcousticJournalBridge.record(
                    type = AcousticEventType.COMMAND_ROUTING_RESULT,
                    metadata = { mapOf("outcome" to "handed_off", "category" to "held_delivered_on_tap") },
                )
                routePrefilledTranscript(take.text)
            }
            is HeldTake.Expired -> {
                Log.w(TAG, "VoiceCommandActivity: held wake command expired before the tap (token=$heldToken)")
                AcousticJournalBridge.record(
                    type = AcousticEventType.COMMAND_ROUTING_RESULT,
                    metadata = { mapOf("outcome" to "failed", "category" to "held_expired_undelivered") },
                )
                finish()
            }
            HeldTake.Absent -> finish()
        }
        return true
    }

    /**
     * Renders [WakeOverlayChannel] state: Listening, live partials, then Processing. The capture is
     * owned by [WakeWordService], so its timing and mic-ready cue are unchanged and this activity
     * never calls startListening. Closes when the capture ends without a routed transcript.
     */
    private fun startWakeOverlay() {
        wakeOverlayJob?.cancel()
        getSystemService(NotificationManager::class.java).cancel(WAKE_OVERLAY_NOTIFICATION_ID)
        wakeBackCallback.isEnabled = true
        var phase by mutableStateOf(VoiceCommandPhase.Listening)
        var partialText by mutableStateOf("")
        var dismissEnabled by mutableStateOf(false)
        setContent {
            val useSystemColors = chatPreferences.useSystemColors
                .collectAsState(initial = USE_SYSTEM_COLORS_DEFAULT).value
            KernelAITheme(dynamicColor = useSystemColors) {
                LaunchedEffect(Unit) {
                    delay(800)
                    dismissEnabled = true
                }
                VoiceCommandOverlay(
                    phase = phase,
                    partialText = partialText,
                    failed = false,
                    hintVisible = false,
                    inputLevel = voiceInputController.inputLevel.collectAsState(),
                    dismissEnabled = dismissEnabled,
                    onDismiss = { dismissWakeOverlay(WakeOverlayDismissReason.DISMISS) },
                )
            }
        }
        wakeOverlayJob = lifecycleScope.launch {
            WakeOverlayChannel.state.collect { state ->
                when (state) {
                    is WakeOverlayState.Active -> {
                        phase = when (state.phase) {
                            WakeOverlayPhase.Listening -> VoiceCommandPhase.Listening
                            WakeOverlayPhase.Processing -> VoiceCommandPhase.Processing
                        }
                        partialText = state.partialText
                    }
                    is WakeOverlayState.Ended -> when {
                        isFinishing -> Unit
                        // Not routed: the capture ended with no transcript, so the overlay closes.
                        // Routed: the transcript job below owns the overlay from here.
                        !state.routed -> finish()
                        else -> Unit
                    }
                    WakeOverlayState.Idle -> Unit
                }
            }
        }
        wakeTranscriptJob?.cancel()
        wakeTranscriptJob = lifecycleScope.launch {
            // The overlay hands over the transcript once its capture ends; routing then replaces the capture UI.
            val transcript = WakeOverlayChannel.awaitTranscript(wakeToken)
            wakeOverlayJob?.cancel()
            wakeOverlayJob = null
            routePrefilledTranscript(transcript)
        }
    }

    /** #1930: Home or an app switch closes the wake overlay and cancels its live capture. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (wakeOverlayJob?.isActive != true) return
        val elapsedMs = SystemClock.elapsedRealtime() - wakeStartedAtMs
        if (shouldCancelWakeOverlayOnLeaveHint(elapsedMs, wakeStartedByAssistantOrKeyguard)) {
            dismissWakeOverlay(WakeOverlayDismissReason.USER_LEAVE_HINT)
        } else {
            // #2178: a leave hint during an assistant- or keyguard-launched overlay's own start does not close it.
            JandalEvents.record(
                "wake",
                "overlay_dismiss_ignored",
                wakeOverlayDismissFields(WakeOverlayDismissReason.USER_LEAVE_HINT_EARLY, elapsedMs, wakeStartedByAssistantOrKeyguard),
            )
            Log.i(TAG, "VoiceCommandActivity: ignored leave hint ${elapsedMs}ms after wake overlay start (reason=USER_LEAVE_HINT_EARLY)")
        }
    }

    /**
     * #1930: X, backdrop, Back and Home cancel the live capture before finishing, so a transcript
     * that arrives before onDestroy runs cannot be routed. onDestroy stays as a backstop.
     */
    private fun dismissWakeOverlay(reason: WakeOverlayDismissReason) {
        // #2178: records which path closed the overlay and how long after its start (see wakeOverlayDismissFields).
        JandalEvents.record(
            "wake",
            "overlay_dismiss",
            wakeOverlayDismissFields(reason, SystemClock.elapsedRealtime() - wakeStartedAtMs, wakeStartedByAssistantOrKeyguard),
        )
        // A transcript offered but not yet routed must not run once the user closed the overlay (#2081).
        wakeTranscriptJob?.cancel()
        if (wakeIntentSeen) WakeOverlayChannel.requestCancel(wakeToken)
        finish()
    }

    /**
     * Wake word path: show the recognised transcript in the overlay card for 400 ms
     * so the user can see what was heard, then call [WidgetNavigator.navigateToActions]
     * to open the ActionsScreen result card with voice TTS reply.
     */
    internal fun routePrefilledTranscript(transcript: String) {
        setContent {
            val useSystemColors = chatPreferences.useSystemColors
                .collectAsState(initial = USE_SYSTEM_COLORS_DEFAULT).value
            KernelAITheme(dynamicColor = useSystemColors) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding(),
                ) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 16.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
                        tonalElevation = 8.dp,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Mic,
                                contentDescription = null,
                                modifier = Modifier.size(28.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = transcript,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
        prefilledNavJob = lifecycleScope.launch {
            try {
                delay(400) // brief flash so user sees what was heard
                if (!isFinishing) {
                    navigator.navigateToActions(this@VoiceCommandActivity, transcript, isVoice = true)
                }
                finish()
            } catch (e: CancellationException) {
                // Superseded by a newer trigger — do NOT finish the activity here.
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "VoiceCommandActivity: failed to route prefilled transcript", e)
                finish()
            }
        }

    }

    /** Start cue, played when the recognizer reports Listening (#1850), not when the overlay opens. */
    private fun playStartCue(ready: VoiceInputEvent.ListeningStarted) {
        // The shared 100 ms cue every capture path plays; the endpoint start guard is sized for it.
        ready.logRestartCue(startListeningCuePlayer.playCue(StartListeningCueContext.FOREGROUND))
    }

    private fun startVoiceSession() {
        cancelledVoiceStart = false
        var dismissEnabled by mutableStateOf(false)
        var partialText by mutableStateOf("")
        var phase by mutableStateOf(VoiceCommandPhase.Starting)
        var hintVisible by mutableStateOf(false)
        var failed by mutableStateOf(false)
        var refusal by mutableStateOf<VoiceRefusal?>(null)

        setContent {
            val useSystemColors = chatPreferences.useSystemColors
                .collectAsState(initial = USE_SYSTEM_COLORS_DEFAULT).value
            KernelAITheme(dynamicColor = useSystemColors) {
                // Unlock backdrop tap-to-dismiss after 800ms. Prevents accidental
                // dismiss when the overlay appears mid-screen-wake (Side key path)
                // before the user is ready. The card's X button is always active.
                LaunchedEffect(Unit) {
                    delay(800)
                    dismissEnabled = true
                }
                val inputLevel = voiceInputController.inputLevel.collectAsState()

                VoiceCommandOverlay(
                    phase = phase,
                    partialText = partialText,
                    failed = failed,
                    hintVisible = hintVisible,
                    inputLevel = inputLevel,
                    dismissEnabled = dismissEnabled,
                    onDismiss = { finish() },
                    voiceRecovery = recoveryFor(partialText, refusal),
                    onOpenVoiceSettings = { openVoiceSettingsTerms() },
                )
            }
        }

        lifecycleScope.launch {
            // #1850: shared first-use counter with chat; the hint stops after MicHintPolicy.MAX_HINT_USES taps.
            hintVisible = MicHintPolicy.shouldShowHint(voiceInputPreferences.recordMicUseStarted())
        }
        var retryAttempted = false
        var attemptId = ++voiceStartAttemptId
        ownedCaptureSessionId = null
        var noticeJob: Job? = null
        lifecycleScope.launch {
            suspend fun showUnavailableAndFinish(message: String, recovery: VoiceRecovery? = null) {
                val errorText = message.ifBlank { "Voice commands are unavailable right now." }
                Log.w(TAG, "VoiceCommandActivity: voice unavailable — $errorText")
                failed = true
                partialText = errorText
                // A refusal with a fix stays up so the user can open Settings › Voice (#2049).
                if (recovery != null) {
                    refusal = VoiceRefusal(errorText, recovery)
                    return
                }
                delay(2_000)
                if (!isFinishing) finish()
            }

            // #1853/#1866: notes for this capture (a native hand-off to asr4all) are shown as a toast, so
            // they stay visible if the overlay navigates or finishes.
            fun bindCapture(sessionId: Long, ownerAttempt: Long) {
                if (ownerAttempt != voiceStartAttemptId) return
                noticeJob?.cancel()
                ownedCaptureSessionId = sessionId
                noticeJob = launch {
                    voiceInputController.noticesFor(sessionId).collect { note ->
                        if (ownerAttempt == voiceStartAttemptId && ownedCaptureSessionId == sessionId) {
                            Toast.makeText(this@VoiceCommandActivity, note, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }

            /**
             * #2700: speak the re-ask prompt, then reopen the mic — the retry the overlay already used for errors
             * (#2070/#2241), now also the locked-answer mic's one silence re-ask. [fallbackMessage] is shown if the
             * prompt never plays.
             */
            fun reAskWithPrompt(fallbackMessage: String) {
                partialText = ""
                ownedCaptureSessionId = null
                attemptId = ++voiceStartAttemptId
                val retryAttempt = attemptId
                lifecycleScope.launch {
                    // #2070: speak the re-prompt, then reopen the mic. Off when spoken responses are off.
                    // #2241: the mic reopens only after the re-prompt has started and stopped; a prompt
                    // that never plays leaves the mic closed and the error on screen.
                    val promptPlayed = !voiceOutputPreferences.spokenResponsesEnabled.first() ||
                        voiceOutputController.speakRetryPrompt("Sorry, I didn't catch that. Please try again.")
                    if (!promptPlayed) {
                        if (retryAttempt == voiceStartAttemptId) showUnavailableAndFinish(fallbackMessage)
                        return@launch
                    }
                    if (retryAttempt != voiceStartAttemptId) return@launch
                    // #2944: the re-ask is the request's second listen; a stall in it ends with the error.
                    when (val result = withVoiceRetryAttempt(retry = true) {
                        voiceInputController.startListening(
                            mode = VoiceCaptureMode.AlertCommand,
                            onSessionAdmitted = { bindCapture(it, retryAttempt) },
                            shortAnswer = lockedAnswer,
                        )
                    }) {
                        is VoiceInputStartResult.Started -> Unit
                        is VoiceInputStartResult.Unavailable -> if (retryAttempt == voiceStartAttemptId) {
                            showUnavailableAndFinish(result.message, result.recovery)
                        }
                        is VoiceInputStartResult.Cancelled -> if (retryAttempt == voiceStartAttemptId) {
                            cancelledVoiceStart = true
                            finish()
                        }
                    }
                }
            }

            val eventCollectorJob = launch(start = CoroutineStart.UNDISPATCHED) {
                voiceInputController.events.collect { event ->
                    // #2858: while the cancel line speaks, the recognizer's ListeningStopped or a late Error must not close the overlay.
                    if (!cancelLine.mayCloseOn()) return@collect
                    if (ownedCaptureSessionId == null || event.captureSessionId != ownedCaptureSessionId) return@collect
                    when (event) {
                        is VoiceInputEvent.PartialTranscript -> {
                            partialText = event.text
                        }
                        is VoiceInputEvent.Transcript -> {
                            val transcript = event.text
                            Log.d(TAG, "VoiceCommandActivity: final transcriptLen=${transcript.length}")
                            if (transcript.isNotBlank() && !isFinishing && !(event.fromPartial && lockedAnswerIsSilence(event))) {
                                lockedAnswerRouted = true
                                navigator.navigateToActions(this@VoiceCommandActivity, transcript, isVoice = true)
                                finish()
                            } else if (
                                lockedAnswer && lockedAnswerSilenceReAsk(
                                    lockedAnswer, event, lockedAnswerReasked,
                                    ownedCaptureSessionId?.let { voiceInputController.latestNoticeFor(it) } != null,
                                    LockedActionGate.remainingHoldMs(),
                                )
                            ) {
                                // #2700 (MED-2): a blank final transcript is silence too — re-ask once with the prompt.
                                lockedAnswerReasked = true
                                reAskWithPrompt("I didn't catch anything.")
                            } else if (overlayMayRetry(lockedAnswer, retryAttempted, handedOff = voiceInputController.latestNoticeFor(event.captureSessionId) != null)) {
                                retryAttempted = true
                                partialText = ""
                                ownedCaptureSessionId = null
                                attemptId = ++voiceStartAttemptId
                                phase = VoiceCommandPhase.Starting
                                Log.d(TAG, "VoiceCommandActivity: blank transcript — retrying")
                                val retryAttempt = attemptId
                                // #2944: the blank-transcript retry is the request's second listen.
                                when (val result = withVoiceRetryAttempt(retry = true) {
                                    voiceInputController.startListening(
                                        mode = VoiceCaptureMode.AlertCommand,
                                        onSessionAdmitted = { bindCapture(it, retryAttempt) },
                                        shortAnswer = lockedAnswer,
                                    )
                                }) {
                                    is VoiceInputStartResult.Started -> Unit
                                    is VoiceInputStartResult.Unavailable -> if (retryAttempt == voiceStartAttemptId) {
                                        showUnavailableAndFinish(result.message, result.recovery)
                                    }
                                    is VoiceInputStartResult.Cancelled -> if (retryAttempt == voiceStartAttemptId) {
                                        cancelledVoiceStart = true
                                        finish()
                                    }
                                }
                            } else {
                                finish()
                            }
                        }
                        is VoiceInputEvent.ListeningStarted -> {
                            phase = phaseAfter(phase, event)
                            // #1850: haptic once per recognizer Listening event, not on recomposition.
                            playStartCue(event)
                            window.decorView.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        }
                        is VoiceInputEvent.SpeechEnded -> phase = phaseAfter(phase, event)
                        is VoiceInputEvent.ListeningStopped -> {
                            noticeJob?.cancel()
                            ownedCaptureSessionId = null
                            cancelledVoiceStart = event.cancelled
                            finish()
                        }
                        is VoiceInputEvent.Error -> {
                            phase = phaseAfter(phase, event)
                            Log.w(TAG, "VoiceCommandActivity: voice error — ${event.message}")
                            // #2877: a call for help in the words goes on like a transcript, so it is not asked for twice.
                            val helpCommand = event.heardText?.let { quickIntentRouter.get().cutCallCommand(it) }
                            if (helpCommand != null) {
                                if (!isFinishing) {
                                    lockedAnswerRouted = true
                                    navigator.navigateToActions(this@VoiceCommandActivity, helpCommand, isVoice = true)
                                    finish()
                                }
                                return@collect
                            }
                            // #2700: the locked-answer mic re-asks once after silence; a second silence cancels the hold.
                            val handedOff = ownedCaptureSessionId?.let { voiceInputController.latestNoticeFor(it) } != null
                            val reAsk = lockedAnswerSilenceReAsk(
                                lockedAnswer, event, lockedAnswerReasked, handedOff, LockedActionGate.remainingHoldMs(),
                            )
                            if (reAsk) {
                                lockedAnswerReasked = true
                                Log.d(TAG, "VoiceCommandActivity: locked-answer silence — re-asking once")
                                reAskWithPrompt(event.message)
                            } else if (overlayMayRetry(lockedAnswer, retryAttempted, handedOff = voiceInputController.handOffBlocksRetry(event))) {
                                retryAttempted = true
                                Log.d(TAG, "VoiceCommandActivity: retrying after error")
                                reAskWithPrompt(event.message)
                            } else if (lockedAnswer && lockedAnswerIsSilence(event)) {
                                // #2700 (LOW-2): the second silence cancels at once; the 2 s error card would only
                                // delay the cancel line. #2858: the line is spoken here before the overlay closes.
                                cancelLockedAnswerWithLine()
                            } else {
                                showUnavailableAndFinish(event.message)
                            }
                        }
                        else -> Unit
                    }
                }
            }

            val initialAttempt = attemptId
            when (
                val startResult = voiceInputController.startListening(
                    mode = VoiceCaptureMode.AlertCommand,
                    onSessionAdmitted = { sessionId -> bindCapture(sessionId, initialAttempt) },
                    shortAnswer = lockedAnswer,
                )
            ) {
                is VoiceInputStartResult.Started -> Unit
                is VoiceInputStartResult.Unavailable -> {
                    if (initialAttempt == voiceStartAttemptId) {
                        eventCollectorJob.cancel()
                        showUnavailableAndFinish(startResult.message, startResult.recovery)
                    }
                }
                is VoiceInputStartResult.Cancelled -> if (initialAttempt == voiceStartAttemptId) {
                    cancelledVoiceStart = true
                    eventCollectorJob.cancel()
                    finish()
                }
            }
        }
    }

    /** #2858: the locked-answer cancel line's speech and the close decision it controls. */
    private val cancelLine = LockedCancelLine()

    /**
     * #2858: the second silence on the locked-answer mic. The hold is cancelled and the chat shows the cancel line without
     * speaking it. This activity speaks the line and closes only after it has ended (bounded by
     * [LOCKED_CANCEL_LINE_MAX_MS]), so nothing in the chat's lifecycle, which follows the overlay closing, can cut it.
     */
    private fun cancelLockedAnswerWithLine() {
        val cancelled = LockedActionGate.answerNotHeard(overlaySpeaksCancel = true)
        // Stop taking this capture: nothing else may close the overlay while the line speaks.
        ownedCaptureSessionId = null
        cancelLine.begin()
        lifecycleScope.launch {
            if (cancelled && voiceOutputPreferences.spokenResponsesEnabled.first()) {
                // One bound over speak and the line's end. Android TTS speak returns only after playback.
                val spokenInFull = withTimeoutOrNull(LOCKED_CANCEL_LINE_MAX_MS) {
                    // Subscribed before speak, so the line's own start and end cannot be missed.
                    val ended = async(start = CoroutineStart.UNDISPATCHED) {
                        voiceOutputController.events.first { cancelLine.onVoiceOutput(it) }
                    }
                    val result = voiceOutputController.speak(VoiceSpeakRequest(LockedActionReplies.CANCELLED))
                    if (result !is VoiceOutputResult.Spoken) {
                        // The chat shows the line but does not speak it when the overlay speaks it, so a refused line is not heard.
                        Log.w(TAG, "VoiceCommandActivity: cancel line not spoken — $result")
                        ended.cancel()
                        return@withTimeoutOrNull false
                    }
                    ended.await()
                    true
                }
                if (spokenInFull == null) Log.w(TAG, "VoiceCommandActivity: cancel line did not end within the bound")
            }
            finish()
        }
    }

    override fun onDestroy() {
        heardCallForHelpGate.unregister(this)
        val ownerSessionId = ownedCaptureSessionId
        ownedCaptureSessionId = null
        voiceStartAttemptId++
        if (wakeIntentSeen) WakeOverlayChannel.detachOverlay(wakeToken)
        // #2673: the answer mic closed without an answer (silence, error, or closed by the user): that is a no.
        if (lockedAnswer && !lockedAnswerRouted && !isChangingConfigurations) LockedActionGate.answerNotHeard()
        super.onDestroy()
        // #1930: the dismiss paths cancel a wake capture explicitly. onDestroy must not: an OEM stop
        // (noHistory) during a live session would cancel it (#2081, Honor). Configuration changes keep it.
        if (!wakeIntentSeen && !cancelledVoiceStart) {
            ownerSessionId?.let(voiceInputController::cancelListening)
        }
    }
}

/** Route the refusal's action opens. Must equal KernelNavHost's ROUTE_VOICE_TERMS (pinned by ExternalNavigationRouteTest). */
const val VOICE_SETTINGS_TERMS_ROUTE = "settings/voice?scrollTo=true"

/** Opens MainActivity at Settings › Voice Terms and closes the overlay (#2049). */
private fun Activity.openVoiceSettingsTerms() {
    startActivity(Intent().apply {
        component = ComponentName(packageName, "com.kernel.ai.MainActivity")
        putExtra("navigation_route", VOICE_SETTINGS_TERMS_ROUTE)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    })
    finish()
}
/**
 * Live voice overlay card shared by the widget mic, the assistant session and the Hey Jandal wake
 * overlay (#1930). The backdrop dismisses once [dismissEnabled]; the card's X always dismisses.
 */
@Composable
private fun VoiceCommandOverlay(
    phase: VoiceCommandPhase,
    partialText: String,
    failed: Boolean,
    hintVisible: Boolean,
    inputLevel: State<Float>,
    dismissEnabled: Boolean,
    onDismiss: () -> Unit,
    voiceRecovery: VoiceRecovery? = null,
    onOpenVoiceSettings: () -> Unit = {},
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(enabled = dismissEnabled) { onDismiss() },
        )

        Surface(
            onClick = {},  // consume taps so backdrop doesn't fire
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
            tonalElevation = 8.dp,
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val infiniteTransition = rememberInfiniteTransition(label = "mic_pulse")
                    val pulse by infiniteTransition.animateFloat(
                        initialValue = 1f,
                        targetValue = 1.25f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(600, easing = LinearEasing),
                            repeatMode = RepeatMode.Reverse,
                        ),
                        label = "mic_scale",
                    )
                    val ringColor = MaterialTheme.colorScheme.primary
                    Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        // #1850: accent ring driven by the live capture level; drawn only while Listening.
                        if (phase == VoiceCommandPhase.Listening) {
                            Canvas(modifier = Modifier.matchParentSize()) {
                                drawCircle(
                                    color = ringColor.copy(alpha = 0.35f),
                                    radius = size.minDimension / 2f * (0.6f + 0.4f * inputLevel.value),
                                )
                            }
                        }
                        if (phase == VoiceCommandPhase.Starting && !failed) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.dp,
                                color = ringColor,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Mic,
                                contentDescription = "Listening",
                                modifier = Modifier
                                    .size(28.dp)
                                    .scale(if (phase == VoiceCommandPhase.Listening) pulse else 1f),
                                tint = ringColor,
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    val (mainText, caption) = voiceOverlayLabels(phase, partialText, failed)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = mainText,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        caption?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Cancel",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (voiceRecovery != null) {
                    VoiceErrorAction(onClick = onOpenVoiceSettings)
                }
                if (hintVisible && phase == VoiceCommandPhase.Listening) {
                    Text(
                        text = "Your words are being captured.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
