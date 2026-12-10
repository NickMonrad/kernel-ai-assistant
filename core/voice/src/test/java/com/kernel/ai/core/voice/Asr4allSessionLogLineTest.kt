package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class Asr4allSessionLogLineTest {
    @Test
    fun session_line_carries_the_session_id_and_mode_for_the_te_reo_harness() {
        assertEquals(
            "asr4all capture session id=42 mode=Dictation",
            asr4allSessionLogLine(42L, VoiceCaptureMode.Dictation),
        )
    }

    @Test
    fun session_line_never_carries_transcript_text() {
        val line = asr4allSessionLogLine(7L, VoiceCaptureMode.Command)
        assertFalse(line.contains("raw="))
        assertFalse(line.contains("corrected="))
    }
}
