package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class VoiceOutputPreferencesTest {

    @Test
    fun `resolveReleaseBuildVoice maps Semaine to CoriHigh in release build`() {
        assertEquals(
            SherpaPiperVoice.CoriHigh,
            VoiceOutputPreferences.resolveReleaseBuildVoice(
                SherpaPiperVoice.SemaineMedium,
                isReleaseBuild = true,
            ),
        )
    }

    @Test
    fun `resolveReleaseBuildVoice leaves CoriHigh unchanged in release build`() {
        assertEquals(
            SherpaPiperVoice.CoriHigh,
            VoiceOutputPreferences.resolveReleaseBuildVoice(
                SherpaPiperVoice.CoriHigh,
                isReleaseBuild = true,
            ),
        )
    }

    @Test
    fun `resolveReleaseBuildVoice leaves Semaine unchanged in debug build`() {
        assertEquals(
            SherpaPiperVoice.SemaineMedium,
            VoiceOutputPreferences.resolveReleaseBuildVoice(
                SherpaPiperVoice.SemaineMedium,
                isReleaseBuild = false,
            ),
        )
    }

    @Test
    fun `resolveReleaseBuildVoice maps unreviewed voice to CoriHigh in release build`() {
        assertEquals(
            SherpaPiperVoice.CoriHigh,
            VoiceOutputPreferences.resolveReleaseBuildVoice(
                SherpaPiperVoice.SemaineMedium,
                isReleaseBuild = true,
            ),
        )
    }

    @Test
    fun `resolveKokoroSpeed defaults to 1_0 when nothing is stored (#2509)`() {
        assertEquals(1.0f, VoiceOutputPreferences.resolveKokoroSpeed(null))
        assertEquals(1.0f, VoiceOutputPreferences.KOKORO_DEFAULT_SPEED)
    }

    @Test
    fun `resolveKokoroSpeed clamps Kokoro speed to 0_7 through 1_4 (#2509)`() {
        assertEquals(0.7f, VoiceOutputPreferences.resolveKokoroSpeed(0.2f))
        assertEquals(1.4f, VoiceOutputPreferences.resolveKokoroSpeed(3.0f))
        assertEquals(1.25f, VoiceOutputPreferences.resolveKokoroSpeed(1.25f))
    }

    @Test
    fun `resolveKokoroSpeed reads a NaN stored value as missing and uses 1_0 (#2509)`() {
        assertEquals(1.0f, VoiceOutputPreferences.resolveKokoroSpeed(Float.NaN))
    }

    @Test
    fun `resolveForBuild keeps persisted Inflect on eligible release device`() {
        val inflectEligible = InflectMicroModelSpec.isReleaseEligible(
            supportedAbis = arrayOf("arm64-v8a"),
        )
        assertEquals(
            VoiceOutputEngine.InflectMicroExperimental,
            VoiceOutputEngine.resolveForBuild(
                value = VoiceOutputEngine.InflectMicroExperimental.name,
                isRelease = true,
                inflectEligible = inflectEligible,
            ),
        )
    }

    @Test
    fun `resolveForBuild demotes persisted Inflect on flagship wrong ABI`() {
        val inflectEligible = InflectMicroModelSpec.isReleaseEligible(
            supportedAbis = arrayOf("x86_64"),
        )
        assertEquals(
            VoiceOutputEngine.AndroidTts,
            VoiceOutputEngine.resolveForBuild(
                value = VoiceOutputEngine.InflectMicroExperimental.name,
                isRelease = true,
                inflectEligible = inflectEligible,
            ),
        )
    }

    @Test
    fun `resolveForBuild keeps persisted Kokoro in release`() {
        assertEquals(
            VoiceOutputEngine.KokoroExperimental,
            VoiceOutputEngine.resolveForBuild(
                value = VoiceOutputEngine.KokoroExperimental.name,
                isRelease = true,
                inflectEligible = true,
            ),
        )
    }
}
