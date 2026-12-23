package com.kernel.ai.memoryeval

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.io.File

class ReportTest {

    private val set = ScenarioSet.parse(File("src/main/assets/${ScenarioSet.ASSET}").readText())
    private val info = RunInfo("draft-2", "a".repeat(40), "Gemma", "GPU", 7000, "SM-S918B", 36, "FLAGSHIP", "2026-12-23T00:00:00Z")

    private fun step(status: StepStatus, vararg texts: String) =
        Step(status, 4_000, emptyList(), texts.mapIndexed { i, text -> MemoryRow("$i", text) })

    private val recording = Recording(
        info,
        listOf(
            ScenarioRun(
                "add-second-dog", 1, emptyList(),
                listOf(
                    step(StepStatus.DONE, "Has a dog called Moss."),
                    step(StepStatus.DONE, "Has a dog called Moss.", "Has a dog called Pepper."),
                ),
                listOf(Answer("dog-names", "Moss and Pepper.")),
            ),
            ScenarioRun("unknown-sister-name", 1, emptyList(), listOf(step(StepStatus.NOT_FINISHED))),
        ),
    )

    @Test
    fun `a recording survives being saved and read back`() {
        assertEquals(recording, Recording.parse(recording.toJson().toString()))
        val stopped = recording.copy(info = info.copy(commit = null, stoppedEarly = "too hot"))
        assertEquals(stopped, Recording.parse(stopped.toJson().toString()))
    }

    @Test
    fun `an unfinished distillation is left out of the rates`() {
        val report = Report(recording, set)
        val totals = report.totalsJson()
        assertEquals(2, totals.getInt("runs"))
        assertEquals(1, totals.getInt("scored"))
        assertEquals(1, totals.getInt("passed"))
        assertEquals(1.0, report.extraction().recall)
        assertEquals(setOf("addition"), totals.getJSONObject("by_category").keys().asSequence().toSet())
        assertEquals(1, report.recall().correct)
    }

    @Test
    fun `the totals hold no chat text, names or ids`() {
        val totals = Report(recording, set).totalsJson().toString()
        listOf("Moss", "Pepper", "add-second-dog", "dog-names").forEach { assertFalse(totals.contains(it, ignoreCase = true), it) }
        assertTrue(totals.contains("\"made_up_rate\":0"))
    }

    @Test
    fun `scoring refuses a recording made with another scenario set`() {
        assertThrows(IllegalArgumentException::class.java) { Report(recording.copy(info = info.copy(scenarioSet = "draft-0")), set) }
    }

    /** Not a test in CI: scores a saved recording again without a phone. See docs/testing/memory-eval.md. */
    @Test
    @EnabledIfEnvironmentVariable(named = "MEMORY_EVAL_RECORDING", matches = ".+")
    fun `score a saved recording again`() {
        val file = File(checkNotNull(System.getenv("MEMORY_EVAL_RECORDING")))
        val report = Report(Recording.parse(file.readText()), set)
        File(file.parentFile, "report.json").writeText(report.toJson().toString(1))
    }
}
