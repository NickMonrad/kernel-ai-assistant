package com.kernel.ai.feature.widget

import com.kernel.ai.core.voice.VoiceOutputEvent

/**
 * #2858: the locked-answer overlay's cancel line ("Okay, I won't do that.") spoken before the overlay closes.
 *
 * While [closing] is true, no voice event may close the overlay: the recognizer's ListeningStopped or a late Error would
 * otherwise finish it and cancel the line's coroutine. [onVoiceOutput] reports the line's end only after its own
 * SpeakingStarted, so a stale SpeakingStopped from earlier speech does not count.
 */
internal class LockedCancelLine {
    var closing = false
        private set

    private var started = false

    /** Marks the overlay as closing with the line. Call before launching the speech. */
    fun begin() {
        closing = true
        started = false
    }

    /** Whether a voice input event may run its automatic close. False while the line speaks. */
    fun mayCloseOn(): Boolean = !closing

    /** Feeds one voice output event. True once this line has started and then stopped. */
    fun onVoiceOutput(event: VoiceOutputEvent): Boolean {
        if (!closing) return false
        if (event is VoiceOutputEvent.SpeakingStarted) started = true
        return started && event is VoiceOutputEvent.SpeakingStopped
    }
}
