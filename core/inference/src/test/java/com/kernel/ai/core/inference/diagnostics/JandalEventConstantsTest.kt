package com.kernel.ai.core.inference.diagnostics

import com.kernel.ai.core.inference.download.KernelModel
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/** Enum constants used by real call sites must survive the sanitiser into the exported line (#1870). */
class JandalEventConstantsTest {

    private enum class SampleEngine { SherpaExperimental, AlertCommand, Zipformer }

    @Test
    fun `download worker phase keeps model and phase constants`() {
        val model = KernelModel.entries.first()
        val line = buildJandalEvent(
            1, "download", "worker_phase",
            mapOf("model" to model, "phase" to WorkerPhase.RUNNING),
        ).toLine()

        assertTrue(line.contains("model=${model.name.uppercase()}"), line)
        assertTrue(line.contains("phase=RUNNING"), line)
    }

    @Test
    fun `download state kind keeps its constant`() {
        val line = buildJandalEvent(
            1, "download", "state",
            mapOf("state" to DownloadStateKind.DOWNLOADED),
        ).toLine()

        assertTrue(line.contains("state=DOWNLOADED"), line)
    }

    @Test
    fun `tts failure keeps its category constant`() {
        val line = buildJandalEvent(
            1, "tts", "speak_failed",
            mapOf("category" to TtsFailure.ENGINE_START),
        ).toLine()

        assertTrue(line.contains("category=ENGINE_START"), line)
    }

    @Test
    fun `camel case enum names keep their word boundaries`() {
        val line = buildJandalEvent(
            1, "tts", "engine_select",
            mapOf("engine" to SampleEngine.SherpaExperimental, "mode" to SampleEngine.AlertCommand),
        ).toLine()

        assertTrue(line.contains("engine=SHERPA_EXPERIMENTAL"), line)
        assertTrue(line.contains("mode=ALERT_COMMAND"), line)
    }

    @Test
    fun `generation stage keeps its constant`() {
        val line = buildJandalEvent(
            1, "generation", "stage",
            mapOf("stage" to GenerationStage.FIRST_TOKEN),
        ).toLine()

        assertTrue(line.contains("stage=FIRST_TOKEN"), line)
    }

    @Test
    fun `turn accepted records whether the hold was taken as a boolean`() {
        val line = buildJandalEvent(1, "chat", "turn_accepted", mapOf("held" to true)).toLine()

        assertTrue(line.contains("held=true"), line)
    }

    @Test
    fun `process exit keeps reason constant and numeric importance and memory`() {
        val line = buildJandalEvent(
            1, "process", "exit_reason",
            mapOf(
                "reason" to ProcessExitKind.LOW_MEMORY,
                "importance" to 125,
                "pss_kb" to 412_345,
                "rss_kb" to 498_765,
            ),
        ).toLine()

        assertTrue(line.contains("reason=LOW_MEMORY"), line)
        assertTrue(line.contains("importance=125"), line)
        assertTrue(line.contains("pss_kb=412345"), line)
        assertTrue(line.contains("rss_kb=498765"), line)
    }

    @Test
    fun `process exit reason text is never recorded as free text`() {
        val line = buildJandalEvent(
            1, "process", "exit_reason",
            mapOf("reason" to "Killed by low memory killer at pid 4242"),
        ).toLine()

        assertTrue(line.contains("reason=[redacted]"), line)
        assertFalse(line.contains("4242"), line)
    }
}
