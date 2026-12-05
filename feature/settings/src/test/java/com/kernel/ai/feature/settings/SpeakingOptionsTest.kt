package com.kernel.ai.feature.settings

import com.kernel.ai.core.voice.SherpaPiperVoice
import com.kernel.ai.core.voice.VoiceOutputEngine
import com.kernel.ai.core.voice.kokoro.KokoroVoice
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SpeakingOptionsTest {

    private fun state(
        engines: List<VoiceOutputEngine>,
        piperVoices: List<SherpaPiperVoice> = listOf(SherpaPiperVoice.CoriHigh),
    ) = VoiceUiState(
        availableOutputEngines = engines,
        sherpaVoices = piperVoices.map { SherpaVoiceRowUiState(it) },
    )

    @Test
    fun inflectCardAppearsOnceWhenEngineIsAvailable() {
        val options = speakingOptions(state(engines = VoiceOutputEngine.entries))

        assertEquals(1, options.count { it is SpeakingOption.InflectMicro })
    }

    @Test
    fun inflectCardAbsentWhenEngineIsNotAvailable() {
        val options = speakingOptions(
            state(engines = listOf(VoiceOutputEngine.AndroidTts, VoiceOutputEngine.SherpaExperimental)),
        )

        assertEquals(0, options.count { it is SpeakingOption.InflectMicro })
    }

    @Test
    fun releaseBuildShowsCoriInflectKokoroAndPhoneVoice() {
        val engines = VoiceOutputEngine.entriesForBuild(isRelease = true, inflectEligible = true)
        val options = speakingOptions(state(engines = engines))

        assertEquals(
            listOf("speaking_piper_CoriHigh", "speaking_inflect_micro", "speaking_kokoro", "speaking_phone_voice"),
            options.map(::speakingCardTestTag),
        )
    }

    @Test
    fun debugBuildOrdersPiperVoicesThenInflectThenKokoroThenPhone() {
        val piper = SherpaPiperVoice.entries
        val options = speakingOptions(state(engines = VoiceOutputEngine.entries, piperVoices = piper))

        val expected = piper.map { "speaking_piper_${it.name}" } +
            "speaking_inflect_micro" +
            "speaking_kokoro" +
            "speaking_phone_voice"
        assertEquals(expected, options.map(::speakingCardTestTag))
    }

    @Test
    fun kokoroSampleNameNamesTheSelectedVoice() {
        assertEquals("Kokoro (Heart)", kokoroSampleVoiceName(KokoroVoice.HEART))
    }
}
