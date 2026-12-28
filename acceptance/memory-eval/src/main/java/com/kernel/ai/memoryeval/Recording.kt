package com.kernel.ai.memoryeval

import org.json.JSONArray
import org.json.JSONObject

/** One stored memory. [active] is false once a memory system marks it as replaced or archived. */
data class MemoryRow(val id: String, val text: String, val active: Boolean = true)

/** How one chat's distillation ended. */
enum class StepStatus(val key: String) {
    DONE("done"),

    /** The engine was busy, timed out or failed. Says nothing about memory quality, so the scenario is not scored. */
    NOT_FINISHED("not_finished"),
}

/** One model call: what it returned before production filtered it, and how long it took. */
data class ModelCall(val outcome: String, val durationMs: Long, val raw: String)

/** The memories after one chat was distilled. */
data class Step(val status: StepStatus, val durationMs: Long, val calls: List<ModelCall>, val after: List<MemoryRow>)

data class Answer(val question: String, val text: String)

/** One pass over one scenario. [answers] stays empty until recall questions are asked through the real chat. */
data class ScenarioRun(
    val scenario: String,
    val repeat: Int,
    val before: List<MemoryRow>,
    val steps: List<Step>,
    val answers: List<Answer> = emptyList(),
)

/** Facts about the run itself. Holds no chat text. */
data class RunInfo(
    val scenarioSet: String,
    /** The commit the APK was built from (BuildConfig.GIT_SHA), not a value passed to the run. */
    val commit: String?,
    val modelName: String,
    val backend: String,
    val contextTokens: Int,
    val androidDevice: String,
    val androidApi: Int,
    val hardwareTier: String,
    val startedAt: String,
    val promptVersions: List<String> = emptyList(),
    val peakRssKb: Long = 0,
    val maxThermalStatus: Int = 0,
    /** Null when every planned scenario ran. */
    val stoppedEarly: String? = null,
    /** Scenarios times repeats, fixed before the first run. A recording is complete only when every planned run was scored. */
    val plannedRuns: Int = 0,
    /** [com.kernel.ai.core.inference.InferenceEngine.canGetNumbersWrong] at any point in the run. Its scores are not comparable with a run where it was false. */
    val canGetNumbersWrong: Boolean = false,
    /** [com.kernel.ai.core.inference.InferenceEngine.isReducedPrecisionLoad] at any point in the run. */
    val reducedPrecisionLoad: Boolean = false,
)

/** Everything a phone run produced. Scoring reads only this and the scenarios, so it can be repeated without a phone. */
data class Recording(val info: RunInfo, val runs: List<ScenarioRun>) {

    fun toJson(): JSONObject = JSONObject()
        .put("format", FORMAT)
        .put("info", info.toJson())
        .put("runs", JSONArray(runs.map(::runJson)))

    companion object {
        const val FORMAT = 1

        fun parse(json: String): Recording {
            val root = JSONObject(json)
            require(root.getInt("format") == FORMAT) { "Unsupported recording format ${root.getInt("format")}" }
            return Recording(infoOf(root.getJSONObject("info")), root.getJSONArray("runs").objects().map(::runOf))
        }

        private fun runJson(run: ScenarioRun) = JSONObject()
            .put("scenario", run.scenario)
            .put("repeat", run.repeat)
            .put("before", rowsJson(run.before))
            .put("steps", JSONArray(run.steps.map { step ->
                JSONObject()
                    .put("status", step.status.key)
                    .put("duration_ms", step.durationMs)
                    .put("calls", JSONArray(step.calls.map {
                        JSONObject().put("outcome", it.outcome).put("duration_ms", it.durationMs).put("raw", it.raw)
                    }))
                    .put("after", rowsJson(step.after))
            }))
            .put("answers", JSONArray(run.answers.map { JSONObject().put("question", it.question).put("text", it.text) }))

        private fun rowsJson(rows: List<MemoryRow>) = JSONArray(rows.map {
            JSONObject().put("id", it.id).put("text", it.text).put("active", it.active)
        })

        private fun runOf(o: JSONObject) = ScenarioRun(
            scenario = o.getString("scenario"),
            repeat = o.getInt("repeat"),
            before = rowsOf(o.getJSONArray("before")),
            steps = o.getJSONArray("steps").objects().map { s ->
                Step(
                    status = StepStatus.entries.first { it.key == s.getString("status") },
                    durationMs = s.getLong("duration_ms"),
                    calls = s.getJSONArray("calls").objects().map {
                        ModelCall(it.getString("outcome"), it.getLong("duration_ms"), it.getString("raw"))
                    },
                    after = rowsOf(s.getJSONArray("after")),
                )
            },
            answers = o.getJSONArray("answers").objects().map { Answer(it.getString("question"), it.getString("text")) },
        )

        private fun rowsOf(a: JSONArray) =
            a.objects().map { MemoryRow(it.getString("id"), it.getString("text"), it.getBoolean("active")) }

        private fun infoOf(o: JSONObject) = RunInfo(
            scenarioSet = o.getString("scenario_set"),
            commit = o.optString("commit").ifEmpty { null },
            modelName = o.getString("model"),
            backend = o.getString("backend"),
            contextTokens = o.getInt("context_tokens"),
            androidDevice = o.getString("android_device"),
            androidApi = o.getInt("android_api"),
            hardwareTier = o.getString("hardware_tier"),
            startedAt = o.getString("started_at"),
            promptVersions = o.getJSONArray("prompt_versions").strings(),
            peakRssKb = o.getLong("peak_rss_kb"),
            maxThermalStatus = o.getInt("max_thermal_status"),
            stoppedEarly = o.optString("stopped_early").ifEmpty { null },
            plannedRuns = o.getInt("planned_runs"),
            canGetNumbersWrong = o.getBoolean("can_get_numbers_wrong"),
            reducedPrecisionLoad = o.getBoolean("reduced_precision_load"),
        )
    }
}

/** Absent values are left out, never written as JSON null: Android reads a null back as the text "null". */
internal fun RunInfo.toJson(): JSONObject = JSONObject()
    .put("scenario_set", scenarioSet)
    .put("model", modelName)
    .put("backend", backend)
    .put("context_tokens", contextTokens)
    .put("android_device", androidDevice)
    .put("android_api", androidApi)
    .put("hardware_tier", hardwareTier)
    .put("started_at", startedAt)
    .put("prompt_versions", JSONArray(promptVersions))
    .put("peak_rss_kb", peakRssKb)
    .put("max_thermal_status", maxThermalStatus)
    .put("planned_runs", plannedRuns)
    .put("can_get_numbers_wrong", canGetNumbersWrong)
    .put("reduced_precision_load", reducedPrecisionLoad)
    .also { json ->
        commit?.let { json.put("commit", it) }
        stoppedEarly?.let { json.put("stopped_early", it) }
    }
