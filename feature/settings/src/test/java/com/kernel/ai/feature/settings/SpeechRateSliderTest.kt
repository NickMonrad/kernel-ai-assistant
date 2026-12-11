package com.kernel.ai.feature.settings

import com.kernel.ai.core.voice.VoiceOutputEngine
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The Sound section's speech rate slider covers Kokoro and Inflect Micro as well as Sherpa (#2509). */
class SpeechRateSliderTest {

    @Test
    fun `the speech rate slider shows for Sherpa, Kokoro and Inflect Micro`() {
        assertTrue(showsSpeechRateSlider(VoiceOutputEngine.SherpaExperimental))
        assertTrue(showsSpeechRateSlider(VoiceOutputEngine.KokoroExperimental))
        assertTrue(showsSpeechRateSlider(VoiceOutputEngine.InflectMicroExperimental))
    }

    @Test
    fun `the speech rate slider stays hidden for the Android voice`() {
        assertFalse(showsSpeechRateSlider(VoiceOutputEngine.AndroidTts))
    }

    @Test
    fun `Kokoro and Inflect Micro read the shared Kokoro speed, Sherpa keeps its own`() {
        assertTrue(usesKokoroSpeechRate(VoiceOutputEngine.KokoroExperimental))
        assertTrue(usesKokoroSpeechRate(VoiceOutputEngine.InflectMicroExperimental))
        assertFalse(usesKokoroSpeechRate(VoiceOutputEngine.SherpaExperimental))
    }
}
