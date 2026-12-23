package com.kernel.ai.core.voice

import android.media.AudioFocusRequest
import android.media.AudioManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VoiceOutputAudioFocusTest {
    private val audioManager = mockk<AudioManager>()
    private val focus = VoiceOutputAudioFocus({ audioManager }, "test", "Test")

    @Test
    fun `while focus is held a second request does not ask the system again`() {
        every { audioManager.requestAudioFocus(any<AudioFocusRequest>()) } returns AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        assertTrue(focus.request())
        assertTrue(focus.request())
        verify(exactly = 1) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
    }

    @Test
    fun `after focus is lost the next request asks the system again (#2372)`() {
        every { audioManager.requestAudioFocus(any<AudioFocusRequest>()) } returns AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        assertTrue(focus.request())
        focus.onFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertTrue(focus.request())
        verify(exactly = 2) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
    }
}
