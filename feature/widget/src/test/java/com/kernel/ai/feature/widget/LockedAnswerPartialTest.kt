package com.kernel.ai.feature.widget

import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputEvent
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2865: a promoted partial answers the locked-answer overlay only when it is a yes or a no. */
class LockedAnswerPartialTest {

    @Test
    fun `a promoted partial that is not a yes or no is silence to the locked-answer overlay`() {
        val cutOff = VoiceInputEvent.Transcript(VoiceCaptureMode.AlertCommand, "Add flower", 1L, fromPartial = true)
        assertTrue(lockedAnswerIsSilence(cutOff))
    }

    @Test
    fun `a promoted yes or no is an answer to the overlay, not silence`() {
        assertFalse(lockedAnswerIsSilence(VoiceInputEvent.Transcript(VoiceCaptureMode.AlertCommand, "Yes please", 1L, fromPartial = true)))
        assertFalse(lockedAnswerIsSilence(VoiceInputEvent.Transcript(VoiceCaptureMode.AlertCommand, "no", 1L, fromPartial = true)))
    }

    @Test
    fun `a final transcript that is not a yes or no is not silence`() {
        assertFalse(lockedAnswerIsSilence(VoiceInputEvent.Transcript(VoiceCaptureMode.AlertCommand, "Add flower", 1L)))
    }
}
