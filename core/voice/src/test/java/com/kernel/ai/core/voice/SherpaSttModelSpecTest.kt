package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Pins the Sherpa STT download sizes to the files measured on Hugging Face (#2797): the stated
 * totals were far below the real downloads (SenseVoice ~100 MB stated vs ~239.5 MB actual). The
 * measured content-length values change only when the upstream files change, so a failure here
 * means re-measure with `curl -sIL <downloadUrl>` and update both this test and the catalogue.
 */
class SherpaSttModelSpecTest {

    @Test
    fun `SenseVoice total matches the measured Hugging Face files`() {
        // model.int8.onnx 239,233,841 + tokens.txt 315,894, content-length measured 2026-12-19.
        assertEquals(239_549_735L, SherpaSttModelSpec.SENSE_VOICE.approxTotalBytes)
    }

    @Test
    fun `Whisper total matches the measured Hugging Face files`() {
        // tiny.en-encoder.int8.onnx 12,937,772 + tiny.en-decoder.int8.onnx 89,853,865 + tiny.en-tokens.txt 835,554.
        assertEquals(103_627_191L, SherpaSttModelSpec.WHISPER.approxTotalBytes)
    }

    @Test
    fun `Paraformer total matches the measured Hugging Face files`() {
        // encoder.int8.onnx 165,462,184 + decoder.int8.onnx 71,664,561 + tokens.txt 75,756.
        assertEquals(237_202_501L, SherpaSttModelSpec.PARAFORMER.approxTotalBytes)
    }

    @Test
    fun `spec totals equal the sum of their KernelModel file sizes`() {
        SherpaSttModelSpec.ALL.values.forEach { spec ->
            val models = spec.kernelModels()
            assertEquals(spec.requiredFileNames.size, models.size, "${spec.engine.name} missing catalogue entries")
            assertEquals(models.sumOf { it.approxSizeBytes }, spec.approxTotalBytes, spec.engine.name)
        }
    }
}