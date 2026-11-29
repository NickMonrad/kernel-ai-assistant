package com.kernel.ai.debug.tts.kokoro

import com.kernel.ai.core.voice.kokoro.KokoroVoice
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class KokoroChunkWavVoiceTest {
    @Test
    fun missing_voice_extra_renders_emma() {
        assertEquals(KokoroVoice.EMMA, kokoroChunkWavVoice(null))
    }

    @Test
    fun named_voices_are_selected_by_enum_name() {
        assertEquals(KokoroVoice.EMMA, kokoroChunkWavVoice("EMMA"))
        assertEquals(KokoroVoice.DANIEL, kokoroChunkWavVoice("DANIEL"))
        assertEquals(KokoroVoice.HEART, kokoroChunkWavVoice("HEART"))
    }

    @Test
    fun voice_name_is_matched_case_and_whitespace_insensitively() {
        assertEquals(KokoroVoice.HEART, kokoroChunkWavVoice(" heart "))
    }

    @Test
    fun unknown_or_blank_voice_extra_falls_back_to_emma() {
        assertEquals(KokoroVoice.EMMA, kokoroChunkWavVoice(""))
        assertEquals(KokoroVoice.EMMA, kokoroChunkWavVoice("   "))
        assertEquals(KokoroVoice.EMMA, kokoroChunkWavVoice("bf_emma"))
        assertEquals(KokoroVoice.EMMA, kokoroChunkWavVoice("NOBODY"))
    }
}
