package com.kernel.ai.feature.settings

import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.voice.SherpaPiperVoice
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class InflectVoiceDependencyTest {
    @Test
    fun `deleting the voice Inflect uses warns while Inflect graphs are downloaded`() {
        val warning = inflectDeleteWarning(
            voice = SherpaPiperVoice.CoriHigh,
            selectedSherpaVoice = SherpaPiperVoice.CoriHigh,
            inflectGraphStates = listOf(DownloadState.Downloaded(localPath = "/graph.bin")),
        )

        assertEquals("Inflect Micro also stops working until Cori is downloaded again.", warning)
    }

    @Test
    fun `deleting a voice Inflect does not use needs no warning`() {
        val warning = inflectDeleteWarning(
            voice = SherpaPiperVoice.CoriHigh,
            selectedSherpaVoice = SherpaPiperVoice.entries.first { it != SherpaPiperVoice.CoriHigh },
            inflectGraphStates = listOf(DownloadState.Downloaded(localPath = "/graph.bin")),
        )

        assertNull(warning)
    }

    @Test
    fun `deleting the selected voice with no Inflect graphs downloaded needs no warning`() {
        val warning = inflectDeleteWarning(
            voice = SherpaPiperVoice.CoriHigh,
            selectedSherpaVoice = SherpaPiperVoice.CoriHigh,
            inflectGraphStates = listOf(DownloadState.NotDownloaded),
        )

        assertNull(warning)
    }
}
