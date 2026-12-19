package com.kernel.ai.speech

import android.content.Context
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import com.kernel.ai.R
import com.kernel.ai.core.inference.InferenceGenerationService
import com.kernel.ai.core.voice.SpeechStopCoordinator
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Exposes system media Stop controls only while Jandal is speaking (#1873).
 *
 * While [SpeechStopCoordinator.isSpeaking] is true a [MediaSession] is active. Its PlaybackState
 * advertises ACTION_STOP plus a "Stop" custom action, and its callbacks route Stop, Pause and the
 * custom action to [SpeechStopCoordinator.requestStop]. The Stop card is a MediaStyle notification
 * bound to that session: System UI draws it in the shade. Shade display is verified on S23U only for
 * the fallback-notify path, where the manager posts the card itself after a denied foreground start.
 * The card posted by [SpeechPlaybackService] after promotion is unverified on device. Lock-screen
 * display is not verified: the S21 lock-screen check failed (PR #1913).
 *
 * Foreground scheduling (#1959, #2000): [open] promotes [SpeechPlaybackService] (mediaPlayback), which posts the
 * card as ID 1873 while it runs. If the OS denies the background start, the manager posts the same card itself
 * so the shade control still exists. Exactly one party posts ID 1873 in either case ([SpeechStopCard]).
 * [close] stops the service, deferred until promotion if the start is still pending. The session and
 * card are released when speech ends. While speech plays it holds the generation service promoted, so speech that
 * runs after the screen turns off keeps foreground priority (#2000). That hold is bounded by a cap in InferenceGenerationService.
 */
@Singleton
class SpeechStopSessionManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val coordinator: SpeechStopCoordinator,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var session: MediaSession? = null
    private val card = speechStopCard(context)
    private val lifecycle = SpeechStopSessionLifecycle(open = ::open, rearm = ::rearm, close = ::close)

    fun start(scope: CoroutineScope): Job {
        coordinator.observe(scope)
        return scope.launch(Dispatchers.Main) {
            speechStates(coordinator.isSpeaking, coordinator.speechStarts)
                .collect { (speaking, starts) -> lifecycle.onSpeechState(speaking, starts) }
        }
    }

    /** Pairs the speaking flag with the forwarded start count; each start changes the count, so each re-arms the hold (#2327). */
    internal fun speechStates(speaking: Flow<Boolean>, starts: Flow<Int>): Flow<Pair<Boolean, Int>> =
        combine(speaking, starts) { isSpeaking, count -> isSpeaking to count }

    internal fun open() {
        InferenceGenerationService.setSpeechHeld(context, true)
        val mediaSession = createSession()
        session = mediaSession
        card.show(mediaSession.sessionToken)
    }

    /** A speech start while speech is open re-arms the hold, so its cap runs from that start (#2327). */
    internal fun rearm() {
        InferenceGenerationService.setSpeechHeld(context, true)
    }

    /** Makes the media session that carries the Stop controls. An internal var so the wiring test can set it on this instance; a spy would not reach the lifecycle's bound [open]. */
    @VisibleForTesting
    internal var createSession: () -> MediaSession = ::buildSession

    private fun buildSession(): MediaSession = MediaSession(context, SESSION_TAG).apply {
            setCallback(
                object : MediaSession.Callback() {
                    override fun onStop() {
                        coordinator.requestStop()
                    }

                    override fun onPause() {
                        coordinator.requestStop()
                    }

                    override fun onCustomAction(action: String, extras: Bundle?) {
                        if (action == ACTION_STOP_CUSTOM) coordinator.requestStop()
                    }
                },
                mainHandler,
            )
            // Volume keys reach a session only when playback is remote (#2841): with local playback the system
            // adjusts the stream and never calls the session, so the key stopped speech only with the screen on
            // (Activity onKeyDown). A relative provider receives volume up and down with the screen off too.
            setPlaybackToRemote(
                object : VolumeProvider(VolumeProvider.VOLUME_CONTROL_RELATIVE, VOLUME_MAX, VOLUME_MAX / 2) {
                    override fun onAdjustVolume(direction: Int) {
                        onVolumeAdjust(direction)
                    }
                },
            )
            setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, context.getString(R.string.speech_stop_title))
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, context.getString(R.string.app_name))
                    .build(),
            )
            setPlaybackState(
                PlaybackState.Builder()
                    .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                    .setActions(PlaybackState.ACTION_STOP or PlaybackState.ACTION_PAUSE)
                    .addCustomAction(
                        PlaybackState.CustomAction.Builder(
                            ACTION_STOP_CUSTOM,
                            context.getString(R.string.speech_stop_action),
                            R.drawable.ic_speech_stop,
                        ).build(),
                    )
                    .build(),
            )
            isActive = true
        }

    internal fun close() {
        InferenceGenerationService.setSpeechHeld(context, false)
        session?.run {
            isActive = false
            release()
        }
        session = null
        card.hide()
    }

    /** A volume up or down stops speech (#2841). Direction 0 is a no-op adjust and is ignored. Returns true when speech was stopped. */
    @VisibleForTesting
    internal fun onVolumeAdjust(direction: Int): Boolean = direction != 0 && coordinator.requestStop()

    private companion object {
        const val SESSION_TAG = "JandalSpeech"
        const val ACTION_STOP_CUSTOM = "com.kernel.ai.speech.STOP_SPEECH"
        const val VOLUME_MAX = 100
    }
}

/**
 * Opens the session when speech starts and closes it when speech stops. Each further speech start while speech is open
 * calls [rearm], so the speech hold's cap runs from the latest start (#2327).
 */
internal class SpeechStopSessionLifecycle(
    private val open: () -> Unit,
    private val rearm: () -> Unit,
    private val close: () -> Unit,
) {
    private var isOpen = false
    private var lastStartCount = 0

    /** [startCount] counts speech starts; it changes only on a start, so a stop never looks like one. */
    fun onSpeechState(speaking: Boolean, startCount: Int) {
        if (!speaking) {
            if (isOpen) {
                isOpen = false
                close()
            }
        } else if (!isOpen) {
            isOpen = true
            open()
        } else if (startCount != lastStartCount) {
            rearm()
        }
        lastStartCount = startCount
    }
}
