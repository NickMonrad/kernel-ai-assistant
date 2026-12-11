package com.kernel.ai.feature.settings

import com.kernel.ai.core.voice.VoiceOutputEngine
import org.junit.jupiter.api.Assertions.assertEquals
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
    fun `a finished Kokoro or Inflect drag sends only the Kokoro speed, rounded to 0_05 (#2509)`() {
        val kokoro = mutableListOf<Float>()
        val sherpa = mutableListOf<Float>()

        dispatchSpeechRate(kokoroRate = true, value = 1.23f, onKokoro = { kokoro += it }, onSherpa = { sherpa += it })

        assertEquals(listOf(1.25f), kokoro)
        assertTrue(sherpa.isEmpty())
    }

    @Test
    fun `a finished Sherpa drag sends only the Sherpa speed (#2509)`() {
        val kokoro = mutableListOf<Float>()
        val sherpa = mutableListOf<Float>()

        dispatchSpeechRate(kokoroRate = false, value = 0.82f, onKokoro = { kokoro += it }, onSherpa = { sherpa += it })

        assertEquals(listOf(0.8f), sherpa)
        assertTrue(kokoro.isEmpty())
    }

    @Test
    fun `Kokoro and Inflect Micro read the shared Kokoro speed, Sherpa keeps its own`() {
        assertTrue(usesKokoroSpeechRate(VoiceOutputEngine.KokoroExperimental))
        assertTrue(usesKokoroSpeechRate(VoiceOutputEngine.InflectMicroExperimental))
        assertFalse(usesKokoroSpeechRate(VoiceOutputEngine.SherpaExperimental))
    }
}
