package com.kernel.ai.assistant

/**
 * Applies one audio-framework or foreground event to [gate], then calls [afterEvent] (#2108, #2221). The service runs
 * it for every event under its mic lock, so the notification text follows the pause reason while the pause continues:
 * [WakeMicContentionGate] changes its cause without a release when, for example, the recorder leaves the foreground
 * while another app still records.
 */
internal class MicContentionEventDispatch(
    private val gate: WakeMicContentionGate,
    private val onRecorderReport: () -> Unit,
    private val afterEvent: () -> Unit,
) {
    fun dispatch(event: MicContentionEvent) {
        when (event) {
            is MicContentionEvent.Clients -> gate.onRecordingClients(event.clients)
            is MicContentionEvent.AudioMode -> gate.onAudioMode(event.inCall)
            is MicContentionEvent.ForegroundRecorder -> {
                gate.onForegroundRecorder(event.active)
                onRecorderReport()
            }
        }
        afterEvent()
    }
}
