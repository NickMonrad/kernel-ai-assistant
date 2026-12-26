package com.kernel.ai.feature.widget

import com.kernel.ai.core.voice.VoiceOutputEvent
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2858: while the locked cancel line speaks, the overlay must not close on a voice event, and the line's end is its own. */
class LockedCancelLineTest {

    @Test
    fun `a voice event may close the overlay until the cancel line begins`() {
        val line = LockedCancelLine()
        assertTrue(line.mayCloseOn())
    }

    @Test
    fun `once the line begins, a recognizer ListeningStopped or Error cannot close the overlay`() {
        val line = LockedCancelLine()
        line.begin()
        assertFalse(line.mayCloseOn(), "ListeningStopped right after the second silence must not finish the overlay")
    }

    @Test
    fun `a stale SpeakingStopped before the line starts does not end it`() {
        val line = LockedCancelLine()
        line.begin()
        assertFalse(line.onVoiceOutput(VoiceOutputEvent.SpeakingStopped))
    }

    @Test
    fun `the line ends at its own SpeakingStopped, after its SpeakingStarted`() {
        val line = LockedCancelLine()
        line.begin()
        assertFalse(line.onVoiceOutput(VoiceOutputEvent.SpeakingStarted("Okay, I won't do that.")))
        assertTrue(line.onVoiceOutput(VoiceOutputEvent.SpeakingStopped))
    }

    @Test
    fun `nothing is reported before begin`() {
        val line = LockedCancelLine()
        assertFalse(line.onVoiceOutput(VoiceOutputEvent.SpeakingStarted("x")))
        assertFalse(line.onVoiceOutput(VoiceOutputEvent.SpeakingStopped))
    }
}
