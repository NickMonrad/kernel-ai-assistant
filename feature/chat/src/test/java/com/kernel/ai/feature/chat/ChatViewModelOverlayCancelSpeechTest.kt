package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2858: the lock-screen overlay's cancel line must not be cut by the chat's lifecycle stop when the overlay closes. */
class ChatViewModelOverlayCancelSpeechTest {

    @Test
    fun `overlay cancel line is not stopped by the lifecycle stop that follows the overlay closing`() {
        assertFalse(shouldStopSpeechOnBackground(screenOff = false, overlayCancelInFlight = true))
    }

    @Test
    fun `a normal background with no overlay cancel still stops speech`() {
        assertTrue(shouldStopSpeechOnBackground(screenOff = false, overlayCancelInFlight = false))
    }

    @Test
    fun `screen off never stops speech, cancel line or not`() {
        assertFalse(shouldStopSpeechOnBackground(screenOff = true, overlayCancelInFlight = false))
        assertFalse(shouldStopSpeechOnBackground(screenOff = true, overlayCancelInFlight = true))
    }
}
