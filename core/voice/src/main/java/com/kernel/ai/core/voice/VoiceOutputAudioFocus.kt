package com.kernel.ai.core.voice

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.util.Log

/**
 * Audio focus for one speech output (#2372). Asks for transient focus without delayed gain, so the system answers
 * GRANTED or FAILED. Only GRANTED lets speech play: any other answer, including a delayed one, is a refusal.
 *
 * A refused request holds nothing, so it is never released; [release] abandons only focus that [request] was granted.
 */
internal class VoiceOutputAudioFocus(
    /** Read only when focus is requested or abandoned, so an output that never speaks never reaches the service. */
    private val audioManager: () -> AudioManager,
    private val tag: String,
    private val engine: String,
) {
    @Volatile private var request: AudioFocusRequest? = null
    /** True while focus granted to this output is held. Cleared by a focus loss, so the next [request] asks again. */
    @Volatile private var held = false

    /** True when speech may play: focus is already held, or this request was granted. */
    fun request(): Boolean {
        if (held) return true
        // The same request object is reused after a loss, so release() can still abandon it.
        val candidate = request ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener { change -> onFocusChange(change) }
            .build()
        val result = audioManager().requestAudioFocus(candidate)
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            request = candidate
            held = true
            Log.i(tag, "$engine audio focus request: granted")
            return true
        }
        Log.w(tag, "$engine audio focus request not granted: ${resultName(result)}")
        return false
    }

    /** Focus change from the system: a loss marks focus not held, so the next [request] asks again (#2372). */
    internal fun onFocusChange(change: Int) {
        if (change < 0) held = false
    }

    /** Abandons focus this output was granted. A refused or never-requested output has nothing to abandon. */
    fun release() {
        request?.let { audioManager().abandonAudioFocusRequest(it) }
        request = null
        held = false
    }

    private fun resultName(result: Int): String = when (result) {
        AudioManager.AUDIOFOCUS_REQUEST_FAILED -> "failed"
        AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> "delayed"
        else -> "unknown($result)"
    }
}
