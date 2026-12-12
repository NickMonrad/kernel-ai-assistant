package com.kernel.ai.feature.chat

import com.kernel.ai.core.voice.VoiceCaptureMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2167: the chat mic's capture mode decides whether the timer-mishear rules may rewrite the reply. */
class ChatCaptureModeTest {

    @Test
    fun `a pending duration slot is a Command so the timer rules run`() {
        assertEquals(VoiceCaptureMode.Command, chatCaptureModeFor("duration_seconds", placeDidYouMeanPending = false))
    }

    @Test
    fun `a pending time slot is a Command so the timer rules run`() {
        assertEquals(VoiceCaptureMode.Command, chatCaptureModeFor("time", placeDidYouMeanPending = false))
    }

    @Test
    fun `a pending time-of-day or plain duration slot is a Command`() {
        assertEquals(VoiceCaptureMode.Command, chatCaptureModeFor("time_of_day", placeDidYouMeanPending = false))
        assertEquals(VoiceCaptureMode.Command, chatCaptureModeFor("duration", placeDidYouMeanPending = false))
    }

    @Test
    fun `a pending free-text slot is a SlotReply and the timer rules do not run`() {
        for (slot in listOf("body", "content", "title", "subject", "item")) {
            val mode = chatCaptureModeFor(slot, placeDidYouMeanPending = false)
            assertEquals(VoiceCaptureMode.SlotReply, mode, slot)
            assertFalse(mode.allowsTimerMishearRules, slot)
        }
    }

    @Test
    fun `a pending did-you-mean is a Command`() {
        assertEquals(VoiceCaptureMode.Command, chatCaptureModeFor(null, placeDidYouMeanPending = true))
    }

    @Test
    fun `a plain chat mic press is a Dictation and keeps the timer rules`() {
        val mode = chatCaptureModeFor(null, placeDidYouMeanPending = false)
        assertEquals(VoiceCaptureMode.Dictation, mode)
        assertTrue(mode.allowsTimerMishearRules)
    }
}
