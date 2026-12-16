package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SherpaPiperVoiceTest {

    @Test
    fun `unknown stored voice falls back to Jenny`() {
        assertEquals(SherpaPiperVoice.CoriHigh, SherpaPiperVoice.fromStorage("not-a-real-voice"))
    }

    @Test
    fun `SemaineMedium speakerCount is 4 to cover all model sids`() {
        assertEquals(4, SherpaPiperVoice.SemaineMedium.speakerCount)
    }

    @Test
    fun `catalog includes expanded English voices with unique release identifiers`() {
        val expectedNewVoices = setOf(
            SherpaPiperVoice.AlanMedium,
            SherpaPiperVoice.CoriHigh,
            SherpaPiperVoice.AmyMedium,
            SherpaPiperVoice.JoeMedium,
            SherpaPiperVoice.LessacHigh,
            SherpaPiperVoice.RyanHigh,
        )

        assertTrue(SherpaPiperVoice.entries.containsAll(expectedNewVoices))
        assertEquals(
            SherpaPiperVoice.entries.size,
            SherpaPiperVoice.entries.map { it.assetDirectoryName }.toSet().size,
        )
        assertEquals(
            SherpaPiperVoice.entries.size,
            SherpaPiperVoice.entries.map { it.downloadKey }.toSet().size,
        )
        assertTrue(
            SherpaPiperVoice.entries.all { voice ->
                voice.approxDownloadBytes > 0 &&
                    voice.downloadUrl.endsWith("${voice.assetDirectoryName}.tar.bz2")
            },
        )
    }

    @Test
    fun `SemaineMedium is not releaseVisible`() {
        assertFalse(SherpaPiperVoice.SemaineMedium.releaseVisible)
    }

    @Test
    fun `only Jenny, Cori and Northern English Male are releaseVisible among Piper voices`() {
        val releaseVisibleVoices = SherpaPiperVoice.entries.filter { it.releaseVisible }
        assertEquals(
            listOf(SherpaPiperVoice.JennyDioco, SherpaPiperVoice.CoriHigh, SherpaPiperVoice.NorthernEnglishMale),
            releaseVisibleVoices,
        )
    }

    @Test
    fun `release voice list includes NorthernEnglishMale`() {
        assertTrue(SherpaPiperVoice.entriesForBuild(true).contains(SherpaPiperVoice.NorthernEnglishMale))
    }

    @Test
    fun `NorthernEnglishMale is described as a male voice`() {
        assertTrue(SherpaPiperVoice.NorthernEnglishMale.description.contains("male", ignoreCase = true))
    }

    @Test
    fun `entriesForBuild debug returns all entries`() {
        val debugEntries = SherpaPiperVoice.entriesForBuild(false)
        assertEquals(SherpaPiperVoice.entries.size, debugEntries.size)
    }

    @Test
    fun `entriesForBuild release offers only Jenny, Cori and Northern English Male among Piper voices`() {
        assertEquals(
            listOf(SherpaPiperVoice.JennyDioco, SherpaPiperVoice.CoriHigh, SherpaPiperVoice.NorthernEnglishMale),
            SherpaPiperVoice.entriesForBuild(true),
        )
    }
}
