package com.kernel.ai.core.inference.download

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Existing installs keep the file they already have. The pin changes only what new downloads fetch:
 * the presence check must not look at size or checksum.
 */
class ExistingDownloadCompatibilityTest {

    @TempDir
    lateinit var dir: File

    private fun context(): Context = mockk<Context>().also {
        every { it.getExternalFilesDir("models") } returns dir
    }

    @Test
    fun `an old E-4B file of the earlier size counts as downloaded`() {
        File(dir, KernelModel.GEMMA_4_E4B.fileName).writeBytes(ByteArray(16))
        // The file is not the pinned size. The presence check ignores size and checksum, so nothing re-downloads.
        assertTrue(KernelModel.GEMMA_4_E4B.isDownloaded(context()))
    }

    @Test
    fun `an old E-2B file of the earlier size counts as downloaded`() {
        File(dir, KernelModel.GEMMA_4_E2B.fileName).writeBytes(ByteArray(16))
        assertTrue(KernelModel.GEMMA_4_E2B.isDownloaded(context()))
    }

    @Test
    fun `the old E-4B file still passes the size sanity check`() {
        // QuantizationVerifier fails above 1.5x the expected size. The old file must stay under the new threshold.
        val oldBytes = 3_659_530_240L
        val threshold = (KernelModel.GEMMA_4_E4B.approxSizeBytes * 1.5f).toLong()
        assertTrue(oldBytes <= threshold)
    }
}
