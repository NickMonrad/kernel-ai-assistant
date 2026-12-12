package com.kernel.ai.core.skills.router

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.json.JSONObject

/**
 * Shared rules for the router golden phrase table (#2623). Used by both the JVM runner
 * (`RouterGoldenTableTest`, :core:skills) and the device runner (`RouterGoldenTableDeviceTest`, :app androidTest).
 * The table itself is `router/golden.jsonl` under `core/skills/src/sharedTest/resources`. See that folder's README.
 */
data class GoldenRow(
    val id: String,
    val phrase: String,
    val route: String,
    val intent: String?,
    val slots: Map<String, String>,
    val missing: String?,
    val forbidden: Set<String>,
    val allowed: Set<String>,
    val bestGuessMustBeNull: Boolean,
    val status: String,
    val issue: Int?,
    val source: String,
    val config: String,
)

object RouterGolden {
    const val RESOURCE = "router/golden.jsonl"

    fun parse(text: String): List<GoldenRow> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { parseLine(it) }
        .toList()

    private fun parseLine(line: String): GoldenRow {
        val json = JSONObject(line)
        val expect = json.getJSONObject("expect")
        val slots = LinkedHashMap<String, String>()
        expect.optJSONObject("slots")?.let { obj ->
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                slots[key] = obj.getString(key)
            }
        }
        val row = GoldenRow(
            id = json.getString("id"),
            phrase = json.getString("phrase"),
            route = expect.getString("route"),
            intent = expect.optString("intent", "").ifEmpty { null },
            slots = slots,
            missing = expect.optString("missing", "").ifEmpty { null },
            forbidden = expect.optJSONArray("forbidden").toStringSet(),
            allowed = expect.optJSONArray("allowed").toStringSet(),
            bestGuessMustBeNull = expect.has("bestGuess") && expect.isNull("bestGuess"),
            status = json.getString("status"),
            issue = if (json.has("issue")) json.getInt("issue") else null,
            source = json.getString("source"),
            config = json.getString("config"),
        )
        require(row.config == "regex") { "${row.id}: config '${row.config}' is not supported by the runners yet" }
        require(row.status in setOf("pass", "known_fail", "decision")) { "${row.id}: bad status '${row.status}'" }
        require(row.status != "known_fail" || row.issue != null) { "${row.id}: known_fail needs an issue" }
        return row
    }

    private fun org.json.JSONArray?.toStringSet(): Set<String> =
        if (this == null) emptySet() else (0 until length()).map { getString(it) }.toSet()

    /** Returns null when [result] satisfies [row]'s expectation, otherwise a one-line reason. */
    fun check(row: GoldenRow, result: RouteResult): String? {
        val got = describe(result)
        return when (row.route) {
            "intent" -> {
                if (result !is RouteResult.RegexMatch || result.intent.intentName != row.intent) {
                    return "expected intent ${row.intent}, got $got"
                }
                val mismatch = row.slots.entries.firstOrNull { (key, value) ->
                    val actual = result.intent.params[key]
                    actual == null || actual.trim().lowercase() != value.trim().lowercase()
                }
                mismatch?.let { "slot ${it.key}=${it.value} missing or different, got $got" }
            }
            "slot" -> {
                if (result !is RouteResult.NeedsSlot || result.intent.intentName != row.intent) {
                    return "expected NeedsSlot for ${row.intent}, got $got"
                }
                if (result.missingSlot.name != row.missing) "expected missing ${row.missing}, got $got" else null
            }
            "classifier" -> {
                if (result !is RouteResult.ClassifierMatch || result.intent.intentName != row.intent) {
                    "expected ClassifierMatch ${row.intent}, got $got"
                } else null
            }
            "fallthrough" -> when (result) {
                is RouteResult.FallThrough ->
                    if (row.bestGuessMustBeNull && result.bestGuess != null) "FallThrough with a bestGuess, got $got" else null
                else -> if (intentOf(result) in row.allowed) null else "expected FallThrough, got $got"
            }
            "not" -> {
                val intent = intentOf(result)
                if (intent != null && intent in row.forbidden) "forbidden intent $intent, got $got" else null
            }
            else -> "unknown route kind '${row.route}' in ${row.id}"
        }
    }

    private fun intentOf(result: RouteResult): String? = when (result) {
        is RouteResult.RegexMatch -> result.intent.intentName
        is RouteResult.ClassifierMatch -> result.intent.intentName
        is RouteResult.NeedsSlot -> result.intent.intentName
        is RouteResult.FallThrough -> null
    }

    fun describe(result: RouteResult): String = when (result) {
        is RouteResult.RegexMatch -> "RegexMatch(${result.intent.intentName}, ${result.intent.params})"
        is RouteResult.ClassifierMatch -> "ClassifierMatch(${result.intent.intentName})"
        is RouteResult.NeedsSlot -> "NeedsSlot(${result.intent.intentName}, missing=${result.missingSlot.name})"
        is RouteResult.FallThrough -> "FallThrough(bestGuess=${result.bestGuess?.intentName})"
    }

    /** The production construction for config `regex`: no classifier, default clock. */
    fun regexRouter(): QuickIntentRouter = QuickIntentRouter()
}
