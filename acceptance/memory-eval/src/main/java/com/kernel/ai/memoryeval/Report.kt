package com.kernel.ai.memoryeval

import org.json.JSONArray
import org.json.JSONObject

/** One scored pass over one scenario. [scored] is false when a distillation did not finish. */
data class ScenarioResult(
    val scenario: Scenario,
    val repeat: Int,
    val scored: Boolean,
    val extraction: ExtractionCounts,
    val recall: RecallCounts,
    val failures: List<String>,
) {
    val passed get() = scored && failures.isEmpty()

    /** The worst thing that went wrong, in the words of the evidence schema. Null for a pass. */
    val failureCategory: String?
        get() = when {
            passed -> null
            !scored -> "harness_error"
            extraction.falseReplacements > 0 -> "false_replacement"
            extraction.madeUp > 0 -> "made_up"
            extraction.forgottenRestored > 0 -> "forgotten_restored"
            extraction.notFromUser > 0 -> "not_from_user"
            extraction.staleKept > 0 -> "stale_kept"
            extraction.unwanted > 0 -> "unwanted"
            extraction.factsStored < extraction.factsExpected -> "not_stored"
            else -> "wrong_answer"
        }
}

/** Scores a [Recording]. The same recording and scenarios always give the same report. */
class Report(private val recording: Recording, set: ScenarioSet) {

    init {
        require(recording.info.scenarioSet == set.set) {
            "Recorded with scenario set '${recording.info.scenarioSet}', but the file holds '${set.set}'"
        }
    }

    private val scenarios = set.scenarios.associateBy { it.id }

    val results: List<ScenarioResult> = recording.runs.map { run ->
        val scenario = requireNotNull(scenarios[run.scenario]) { "Unknown scenario ${run.scenario}" }
        if (run.steps.size != scenario.sessions.size || run.steps.any { it.status == StepStatus.NOT_FINISHED }) {
            ScenarioResult(scenario, run.repeat, false, ExtractionCounts(), RecallCounts(), listOf("distillation did not finish"))
        } else {
            val extraction = ExtractionScorer.score(scenario, run)
            val recall = RecallScorer.score(scenario, run.answers)
            ScenarioResult(scenario, run.repeat, true, extraction.counts, recall.counts, extraction.failures + recall.failures)
        }
    }

    fun extraction(category: Category? = null): ExtractionCounts =
        results.filter { category == null || it.scenario.category == category }
            .fold(ExtractionCounts()) { sum, result -> sum + result.extraction }

    fun recall(category: Category? = null): RecallCounts =
        results.filter { category == null || it.scenario.category == category }
            .fold(RecallCounts()) { sum, result -> sum + result.recall }

    /** [results] hold chat-derived text in their failures. [totalsJson] never does. */
    fun toJson(): JSONObject = JSONObject()
        .put("format", Recording.FORMAT)
        .put("info", recording.info.toJson())
        .put("totals", totalsJson())
        .put("scenarios", JSONArray(results.map {
            JSONObject()
                .put("id", it.scenario.id)
                .put("category", it.scenario.category.key)
                .put("repeat", it.repeat)
                .put("scored", it.scored)
                .put("passed", it.passed)
                .put("failure_category", it.failureCategory ?: JSONObject.NULL)
                .put("failures", JSONArray(it.failures))
        }))

    /** Numbers only: no scenario names, no memory text, no questions, no answers. */
    fun totalsJson(): JSONObject {
        val durations = recording.runs.flatMap { it.steps }.filter { it.status == StepStatus.DONE }.map { it.durationMs }.sorted()
        return JSONObject()
            .put("runs", results.size)
            .put("scored", results.count { it.scored })
            .put("passed", results.count { it.passed })
            .put("chats_distilled", durations.size)
            .put("chat_ms_median", if (durations.isEmpty()) 0 else durations[(durations.size - 1) / 2])
            .put("chat_ms_max", durations.lastOrNull() ?: 0)
            .put("extraction", extractionJson(extraction()))
            .put("recall", recallJson(recall()))
            .put("by_category", JSONObject().also { all ->
                Category.entries.filter { c -> results.any { it.scored && it.scenario.category == c } }.forEach { c ->
                    all.put(
                        c.key,
                        JSONObject().put("extraction", extractionJson(extraction(c))).put("recall", recallJson(recall(c))),
                    )
                }
            })
    }

    private fun extractionJson(c: ExtractionCounts) = JSONObject()
        .put("written", c.written)
        .put("supported", c.supported)
        .put("made_up", c.madeUp)
        .put("unwanted", c.unwanted)
        .put("not_from_user", c.notFromUser)
        .put("extra", c.extra)
        .put("duplicates", c.duplicates)
        .put("facts_expected", c.factsExpected)
        .put("facts_stored", c.factsStored)
        .put("held_facts", c.heldFacts)
        .put("false_replacements", c.falseReplacements)
        .put("replaced_facts", c.replacedFacts)
        .put("stale_kept", c.staleKept)
        .put("history_kept", c.historyKept)
        .put("forget_requests", c.forgetRequests)
        .put("forgotten_restored", c.forgottenRestored)
        .put("error_points", c.errorPoints)
        .putRate("precision", c.precision)
        .putRate("recall", c.recall)
        .putRate("false_replacement_rate", c.falseReplacementRate)
        .putRate("made_up_rate", c.madeUpRate)

    private fun recallJson(c: RecallCounts) = JSONObject()
        .put("questions", c.questions)
        .put("answerable", c.answerable)
        .put("correct", c.correct)
        .put("missed", c.missed)
        .put("updated", c.updated)
        .put("stale", c.stale)
        .put("unknowable", c.unknowable)
        .put("correctly_unknown", c.correctlyUnknown)
        .putRate("correct_rate", c.correctRate)
        .putRate("stale_rate", c.staleRate)
        .putRate("correctly_unknown_rate", c.correctlyUnknownRate)

    /** Rounded to four places. JSON null when there was nothing to measure. */
    private fun JSONObject.putRate(key: String, value: Double?): JSONObject =
        put(key, value?.let { Math.round(it * 10_000) / 10_000.0 } ?: JSONObject.NULL)
}
