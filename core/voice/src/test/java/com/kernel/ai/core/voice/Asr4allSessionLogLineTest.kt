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

    @Test
    fun capture_summary_line_carries_end_levels_and_flags_without_text() {
        assertEquals(
            "asr4all capture summary id=7 end=NO_SPEECH audio_ms=10400 peak_rms=0.0123 vad=false text=false chars=0",
            asr4allCaptureSummaryLine(7, CaptureEnd.NO_SPEECH, 10400, 0.0123f, false, false, 0),
        )
    }
}
