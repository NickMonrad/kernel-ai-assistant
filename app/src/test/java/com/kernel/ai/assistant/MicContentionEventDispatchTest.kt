package com.kernel.ai.assistant

import android.media.MediaRecorder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #2221: the notification text follows the pause reason while the pause continues. The consumer refreshes the text
 * after every contention event, not only when the mic is first released.
 */
class MicContentionEventDispatchTest {

    private val other = 202
    private val mic = MediaRecorder.AudioSource.MIC

    private lateinit var gate: WakeMicContentionGate
    private lateinit var dispatch: MicContentionEventDispatch
    private val shownTexts = mutableListOf<String>()
    private var recorderReports = 0

    @BeforeEach
    fun setUp() {
        gate = WakeMicContentionGate(
            releaseMic = {},
            rearmMic = {},
            rearmAllowed = { true },
            ownSessionIds = { emptySet() },
            clockMs = { 0L },
            scheduleRecheck = {},
            onContentionResumed = { _, _, _ -> },
            onSilenceRunStarted = {},
            onSilenceRunEnded = { _, _, _ -> },
        )
        dispatch = MicContentionEventDispatch(
            gate = gate,
            onRecorderReport = { recorderReports++ },
            afterEvent = {
                shownTexts += wakeNotificationText(
                    userPaused = false,
                    cameraSuspended = false,
                    contention = gate.currentCause(),
                )
            },
        )
    }

    @Test
    fun `the text changes when the recorder goes to the background while it still records`() {
        dispatch.dispatch(MicContentionEvent.ForegroundRecorder(true))
        dispatch.dispatch(MicContentionEvent.Clients(listOf(MicRecordingClient(other, mic, silenced = false))))
        dispatch.dispatch(MicContentionEvent.ForegroundRecorder(false))

        assertEquals(
            listOf(
                NOTIFICATION_TEXT_RECORDER_OPEN,
                NOTIFICATION_TEXT_RECORDER_OPEN,
                NOTIFICATION_TEXT_OTHER_APP_RECORDING,
            ),
            shownTexts,
        )
    }

    @Test
    fun `a call that overlaps another app's recording shows the other-app text once the call ends`() {
        dispatch.dispatch(MicContentionEvent.AudioMode(inCall = true))
        dispatch.dispatch(MicContentionEvent.Clients(listOf(MicRecordingClient(other, mic, silenced = false))))
        dispatch.dispatch(MicContentionEvent.AudioMode(inCall = false))

        assertEquals(
            listOf(
                NOTIFICATION_TEXT_PHONE_CALL,
                NOTIFICATION_TEXT_PHONE_CALL,
                NOTIFICATION_TEXT_OTHER_APP_RECORDING,
            ),
            shownTexts,
        )
    }

    @Test
    fun `only recorder foreground events feed the recorder report, and every event refreshes the text`() {
        dispatch.dispatch(MicContentionEvent.AudioMode(inCall = false))
        dispatch.dispatch(MicContentionEvent.ForegroundRecorder(true))

        assertEquals(1, recorderReports)
        assertEquals(2, shownTexts.size)
    }
}
