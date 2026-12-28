package com.kernel.ai.core.voice

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class VoiceOutputAudioFocusTest {
    private val audioManager = mockk<AudioManager>()
    private val focus = VoiceOutputAudioFocus({ audioManager }, "test", "Test")

    @BeforeEach
    fun stubFrameworkBuilders() {
        // The JVM unit-test stub returns null from framework fluent builders; route each chain onto a stubbed builder.
        val attributesBuilder = mockk<AudioAttributes.Builder>()
        every { attributesBuilder.setUsage(any()) } returns attributesBuilder
        every { attributesBuilder.setContentType(any()) } returns attributesBuilder
        every { attributesBuilder.build() } returns mockk<AudioAttributes>(relaxed = true)
        mockkConstructor(AudioAttributes.Builder::class)
        every { anyConstructed<AudioAttributes.Builder>().setUsage(any()) } returns attributesBuilder
        every { anyConstructed<AudioAttributes.Builder>().setContentType(any()) } returns attributesBuilder

        mockkConstructor(AudioFocusRequest.Builder::class)
        val focusBuilder = mockk<AudioFocusRequest.Builder>()
        every { focusBuilder.setAudioAttributes(any()) } returns focusBuilder
        every { focusBuilder.setAcceptsDelayedFocusGain(any()) } returns focusBuilder
        every { focusBuilder.setWillPauseWhenDucked(any()) } returns focusBuilder
        every { focusBuilder.setOnAudioFocusChangeListener(any()) } returns focusBuilder
        every { focusBuilder.build() } returns mockk<AudioFocusRequest>(relaxed = true)
        every { anyConstructed<AudioFocusRequest.Builder>().setAudioAttributes(any()) } returns focusBuilder
        every { anyConstructed<AudioFocusRequest.Builder>().setAcceptsDelayedFocusGain(any()) } returns focusBuilder
        every { anyConstructed<AudioFocusRequest.Builder>().setWillPauseWhenDucked(any()) } returns focusBuilder
        every { anyConstructed<AudioFocusRequest.Builder>().setOnAudioFocusChangeListener(any()) } returns focusBuilder
        every { anyConstructed<AudioFocusRequest.Builder>().build() } returns mockk<AudioFocusRequest>(relaxed = true)
    }

    @AfterEach
    fun tearDown() {
        unmockkConstructor(AudioFocusRequest.Builder::class)
        unmockkConstructor(AudioAttributes.Builder::class)
    }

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

    @Test
    fun `a focus loss keeps the granted request, so release abandons it once (#2372)`() {
        every { audioManager.requestAudioFocus(any<AudioFocusRequest>()) } returns AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        every { audioManager.abandonAudioFocusRequest(any()) } returns AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        assertTrue(focus.request())
        focus.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        focus.release()
        verify(exactly = 1) { audioManager.abandonAudioFocusRequest(any()) }
    }
}
