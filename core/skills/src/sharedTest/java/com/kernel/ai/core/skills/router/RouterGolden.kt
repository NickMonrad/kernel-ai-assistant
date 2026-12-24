package com.kernel.ai.core.skills.router

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.QuickIntentRouter.IntentClassifier
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime

/**
 * Shared rules for the router golden phrase table (#2623). Used by the JVM runner (`RouterGoldenTableTest`,
 * :core:skills) and the device runner (`RouterGoldenTableDeviceTest`, :app androidTest). The table is
 * `router/golden.jsonl` under `core/skills/src/sharedTest/resources`; see that folder's README.
 */
object RouterGolden {
    const val RESOURCE = "router/golden.jsonl"
    const val DEFAULT_CLASSIFIER = "spy"
    const val DEFAULT_CLOCK = "2026-12-14T09:00:00"

    /** The router configuration of a row. `classifier` is "spy", "fake:<name>" or "real"; `clock` is pinned. */
    data class Config(val classifier: String, val clock: LocalDateTime, val input: String)

    /** One expectation. Only the fields the row's route kind uses are read. */
    data class Expect(
        val route: String,
        val intent: String?,
        val slots: Map<String, String>,
        val missing: String?,
        val forbidden: Set<String>,
        val allowed: Set<String>,
        /** True when the row asserts a frame verdict (`frame` key present). [frame] is null for `"frame": null`. */
        val framePresent: Boolean,
        val frame: String?,
        /** True when the row asserts `bestGuess` (only `null` is allowed). */
        val bestGuessNull: Boolean,
        val clauses: List<Expect>,
        /** True when the model must also answer beside a one-clause joined request (`"handOff": true`, #2956). */
        val handOff: Boolean = false,
    )

    data class GoldenRow(
        val id: String,
        val phrase: String,
        val expect: Expect,
        val status: String,
        val issue: Int?,
        val source: String,
        val review: String,
        val tags: List<String>,
        val config: Config,
        /** Why a known_fail row fails, or any note. Optional. */
        val reason: String? = null,
        /** The result the router gave when the row was recorded (known_fail rows only; see [problem]). */
        val observed: String? = null,
    )

    /** Top-level keys a row may carry. Any other key fails parsing (a typo must not be silently ignored). */
    private val ROW_KEYS = setOf(
        "id", "phrase", "expect", "status", "issue", "source", "review", "tags", "config", "reason", "observed",
    )

    /** Keys an `expect` object may carry. */
    private val EXPECT_KEYS = setOf(
        "route", "intent", "slots", "missing", "forbidden", "allowed", "frame", "bestGuess", "clauses", "handOff",
    )

    private val ROUTE_KINDS = setOf("intent", "intent_or_slot", "slot", "classifier", "fallthrough", "not", "clauses")
    private val FRAME_VERDICTS = setOf("Negation", "Statement", "Question", "Message", "Conditional", "UnsafeClauses")

    /** Spy classifier: never matches; records the argument of every [classify] call. */
    class SpyClassifier : IntentClassifier {
        val arguments: MutableList<String> = mutableListOf()

        override fun classify(input: String): IntentClassifier.Classification? {
            arguments += input
            return null
        }
    }

    fun parse(text: String): List<GoldenRow> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { parseRow(it) }
        .toList()

    private fun parseRow(line: String): GoldenRow {
        val json = JSONObject(line)
        val id = json.getString("id")
        require(!json.has("context")) { "$id: 'context' is reserved and not supported in v1" }
        rejectUnknownKeys(json, ROW_KEYS, "$id")
        val status = json.getString("status")
        require(status in setOf("pass", "known_fail", "decision")) { "$id: bad status '$status'" }
        val tags = json.optJSONArray("tags").toStringList()
        require(status != "known_fail" || json.has("issue")) { "$id: known_fail needs an issue" }
        require(status != "known_fail" || json.has("observed")) { "$id: known_fail needs observed (the recorded result)" }
        val config = parseConfig(json.optJSONObject("config"), id)
        // #2631 owner ruling: voice rows are unscored (reported like decision rows) until router PR 1 adds voice input.
        require(config.input == "typed" || status == "decision") { "$id: voice rows must be decision until ADR PR 1" }
        require(config.input == "typed" || "caller:actions" in tags) { "$id: voice rows must be tagged caller:actions" }
        require(!("caller:actions" in tags) || config.input == "voice") { "$id: caller:actions rows must be voice rows" }
        val review = json.getString("review")
        require(review == "seeded" || review == "reviewed") { "$id: bad review '$review'" }
        return GoldenRow(
            id = id,
            phrase = json.getString("phrase"),
            expect = parseExpect(json.getJSONObject("expect"), id),
            status = status,
            issue = if (json.has("issue")) json.getInt("issue") else null,
            source = json.getString("source"),
            review = review,
            tags = tags,
            config = config,
            reason = if (json.has("reason")) json.getString("reason") else null,
            observed = if (json.has("observed")) json.getString("observed") else null,
        )
    }

    private fun rejectUnknownKeys(obj: JSONObject, allowed: Set<String>, where: String) {
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            require(key in allowed) { "$where: unknown key '$key'" }
        }
    }

    private fun parseConfig(obj: JSONObject?, id: String): Config {
        val classifier = obj?.optString("classifier", DEFAULT_CLASSIFIER) ?: DEFAULT_CLASSIFIER
        require(classifier == "spy" || classifier == "real" || classifier.startsWith("fake:")) {
            "$id: bad classifier '$classifier'"
        }
        val clock = LocalDateTime.parse(obj?.optString("clock", DEFAULT_CLOCK) ?: DEFAULT_CLOCK)
        val input = obj?.optString("input", "typed") ?: "typed"
        require(input == "typed" || input == "voice") { "$id: bad input '$input'" }
        return Config(classifier, clock, input)
    }

    private fun parseExpect(obj: JSONObject, id: String): Expect {
        rejectUnknownKeys(obj, EXPECT_KEYS, "$id: expect")
        val route = obj.getString("route")
        require(route in ROUTE_KINDS) { "$id: unknown route kind '$route'" }
        if (obj.has("frame") && !obj.isNull("frame")) {
            val frame = obj.getString("frame")
            require(frame in FRAME_VERDICTS) { "$id: unknown frame verdict '$frame'" }
        }
        val slots = LinkedHashMap<String, String>()
        obj.optJSONObject("slots")?.let { s ->
            val keys = s.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                slots[key] = s.getString(key)
            }
        }
        val clauses = obj.optJSONArray("clauses")?.let { arr ->
            (0 until arr.length()).map { parseExpect(arr.getJSONObject(it), id) }
        } ?: emptyList()
        require(route != "clauses" || clauses.isNotEmpty()) { "$id: clauses route needs clauses" }
        return Expect(
            route = route,
            intent = obj.optString("intent", "").ifEmpty { null },
            slots = slots,
            missing = obj.optString("missing", "").ifEmpty { null },
            forbidden = obj.optJSONArray("forbidden").toStringList().toSet(),
            allowed = obj.optJSONArray("allowed").toStringList().toSet(),
            framePresent = obj.has("frame"),
            frame = if (obj.has("frame") && !obj.isNull("frame")) obj.getString("frame") else null,
            bestGuessNull = obj.has("bestGuess") && obj.isNull("bestGuess"),
            clauses = clauses,
            handOff = obj.optBoolean("handOff", false),
        )
    }

    private fun JSONArray?.toStringList(): List<String> =
        if (this == null) emptyList() else (0 until length()).map { getString(it) }

    /**
     * Returns null when [result] satisfies [expect] (and the spy rule holds), otherwise a one-line reason that names
     * the result the router gave ("got ...").
     * [spyArgs] are the arguments the spy classifier received while routing the row.
     *
     * Spy rule. A single-clause `frame:*` row fails if the router called classify() at all: a framed clause must never
     * reach the classifier. A `clauses` row fails only if an argument equals the text of a framed clause of the result.
     */
    fun check(row: GoldenRow, result: RouteResult, spyArgs: List<String>): String? {
        if (row.tags.any { it.startsWith("frame:") }) {
            if (row.expect.route != "clauses") {
                if (spyArgs.isNotEmpty()) {
                    return "classify() was called ${spyArgs.size} time(s) on a single-clause frame row, first \"${spyArgs.first()}\""
                }
            } else {
                // The real clause texts of a joined result: a framed clause (a fall-through with a frame) never reaches
                // the classifier. A result that is not Clauses (the router did not split) keeps the phrase estimate.
                val framed = if (result is RouteResult.Clauses) {
                    result.clauses.filter { (it.result as? RouteResult.FallThrough)?.frame != null }
                        .map { it.text.trim().lowercase() }.toSet()
                } else {
                    setOf(framedText(row.phrase))
                }
                val hit = spyArgs.firstOrNull { it.trim().lowercase() in framed }
                if (hit != null) return "classify() received framed clause \"$hit\""
            }
        }
        return checkExpect(row.expect, result)
    }

    /**
     * The text of a clause once its wake lead and frame head are removed. The lead is stripped by the public
     * [QuickIntentRouter.stripAppNameLead] (#2551) — the same rule production uses, so this shared code and the
     * device runner in :app cannot drift from it. It strips only the app-name lead ("(hey )?jandal"); greeting
     * leads ("kia ora", "hi") are not stripped here.
     */
    private fun framedText(phrase: String): String {
        var text = QuickIntentRouter.stripAppNameLead(phrase).lowercase()
        for (head in FRAME_HEADS) {
            if (text.startsWith(head)) {
                text = text.removePrefix(head).trim()
                break
            }
        }
        return text
    }

    /** Frame heads that begin a framed clause. "tell me" and "text X that" are not framing heads (M3). */
    private val FRAME_HEADS = listOf(
        "remember to ", "don't forget to ", "i need to ", "remember that ", "don't forget that ", "note that ",
        "write down ", "remind me to ",
    )

    private fun checkExpect(expect: Expect, raw: RouteResult): String? {
        // A one-clause joined request routes as its clause: it dropped a negated part ("set a timer, and don't cancel it"), or
        // the model answers beside a save ("remember X. I've fallen.", #2956).
        val result = (raw as? RouteResult.Clauses)?.takeIf { it.clauses.size == 1 }
            ?.clauses?.single()?.result ?: raw
        val got = describe(result)
        // A model turn beside the clause is part of the verdict: a row names it, or it is a failure.
        val handedOff = raw is RouteResult.Clauses && raw.handOff != null
        if (handedOff != expect.handOff) return "hand-off beside the clause is $handedOff, expected ${expect.handOff}, got $got"
        val seen = intentOf(result)
        if (seen != null && seen in expect.forbidden) return "forbidden intent $seen, got $got"
        // The forbidden list covers every clause of a joined request, not only the first.
        if (result is RouteResult.Clauses) {
            result.clauses.mapNotNull { intentOf(it.result) }.firstOrNull { it in expect.forbidden }?.let {
                return "forbidden intent $it, got $got"
            }
        }
        checkRoute(expect, result, got, seen)?.let { return it }
        // The frame verdict is checked after the route, so a wrong route is reported with the route it got.
        if (expect.framePresent && expect.frame != null) {
            val actual = (result as? RouteResult.FallThrough)?.frame?.name
            if (actual != expect.frame) {
                return "FallThrough.frame is ${actual ?: "none"}, expected ${expect.frame}, got $got"
            }
        }
        return null
    }

    private fun checkRoute(expect: Expect, result: RouteResult, got: String, seen: String?): String? {
        return when (expect.route) {
            "intent" -> {
                if (result !is RouteResult.RegexMatch || result.intent.intentName != expect.intent) {
                    "expected intent ${expect.intent}, got $got"
                } else slotMismatch(expect.slots, result.intent.params, got)
            }
            // #2647 M1: the source accepts RegexMatch or NeedsSlot for this intent, so either result passes. The slots
            // are checked on whichever result the router gave.
            "intent_or_slot" -> {
                val params = when (result) {
                    is RouteResult.RegexMatch -> result.intent
                    is RouteResult.NeedsSlot -> result.intent
                    else -> null
                }
                if (params == null || params.intentName != expect.intent) {
                    "expected intent ${expect.intent} as RegexMatch or NeedsSlot, got $got"
                } else slotMismatch(expect.slots, params.params, got)
            }
            "slot" -> {
                if (result !is RouteResult.NeedsSlot || result.intent.intentName != expect.intent) {
                    "expected NeedsSlot for ${expect.intent}, got $got"
                } else if (expect.missing != null && result.missingSlot.name != expect.missing) {
                    "expected missing ${expect.missing}, got $got"
                } else slotMismatch(expect.slots, result.intent.params, got)
            }
            "classifier" -> {
                if (result !is RouteResult.ClassifierMatch || result.intent.intentName != expect.intent) {
                    "expected ClassifierMatch ${expect.intent}, got $got"
                } else null
            }
            "fallthrough" -> {
                if (result is RouteResult.FallThrough) {
                    if (expect.bestGuessNull && result.bestGuess != null) "FallThrough with a bestGuess, got $got" else null
                } else if (result is RouteResult.Clauses) {
                    // Every clause's intent must be allowed. The first clause alone is not enough.
                    val allAllowed = result.clauses.all { c -> intentOf(c.result)?.let { it in expect.allowed } == true }
                    if (allAllowed) null else "expected FallThrough, got $got"
                } else if (seen != null && seen in expect.allowed) {
                    null
                } else "expected FallThrough, got $got"
            }
            "not" -> null
            "clauses" -> when {
                result !is RouteResult.Clauses || result.clauses.size != expect.clauses.size ->
                    "expected ${expect.clauses.size} clauses, got $got"
                else -> result.clauses.indices.firstNotNullOfOrNull { i ->
                    checkExpect(expect.clauses[i], result.clauses[i].result)?.let { "clause ${i + 1}: $it" }
                }
            }
            else -> "unknown route kind '${expect.route}'"
        }
    }

    private fun slotMismatch(expected: Map<String, String>, actual: Map<String, String>, got: String): String? {
        val bad = expected.entries.firstOrNull { (key, value) ->
            val a = actual[key]
            a == null || a.trim().lowercase() != value.trim().lowercase()
        } ?: return null
        return "slot ${bad.key}=${bad.value} missing or different, got $got"
    }

    private fun intentOf(result: RouteResult): String? = when (result) {
        is RouteResult.RegexMatch -> result.intent.intentName
        is RouteResult.ClassifierMatch -> result.intent.intentName
        is RouteResult.NeedsSlot -> result.intent.intentName
        is RouteResult.FallThrough -> null
        is RouteResult.Clauses -> result.clauses.firstOrNull()?.let { intentOf(it.result) }
    }

    fun describe(result: RouteResult): String = when (result) {
        is RouteResult.RegexMatch -> "RegexMatch(${result.intent.intentName}, ${result.intent.params})"
        is RouteResult.ClassifierMatch -> "ClassifierMatch(${result.intent.intentName})"
        is RouteResult.NeedsSlot -> "NeedsSlot(${result.intent.intentName}, missing=${result.missingSlot.name})"
        is RouteResult.FallThrough -> "FallThrough(bestGuess=${result.bestGuess?.intentName})"
        is RouteResult.Clauses -> "Clauses[" + result.clauses.joinToString(" | ") { describe(it.result) } + "]"
    }

    /** True when the router handed the phrase to the model (no route): the cost the fall-through rate measures. */
    fun isFallThrough(got: String): Boolean = got.startsWith("FallThrough")

    /** True when a failure is a forbidden intent or a thrown error: the router now does something it must not. */
    fun isForbiddenOrThrown(failure: String): Boolean =
        failure.startsWith("route threw") || failure.startsWith("forbidden intent")

    /**
     * The intent named in a [describe] result ("RegexMatch(x, ...)", "ClassifierMatch(x)", "NeedsSlot(x, ...)"), or
     * null when the result carries no intent (a fall-through, a thrown error).
     */
    private fun intentOfGot(got: String): String? {
        if (got.startsWith("Clauses[")) return intentOfGot(got.removePrefix("Clauses[").substringBefore(" | "))
        if (!got.startsWith("RegexMatch(") && !got.startsWith("ClassifierMatch(") && !got.startsWith("NeedsSlot(")) {
            return null
        }
        return got.substringAfter('(').substringBefore(',').substringBefore(')')
    }

    /**
     * The gate's verdict on one routed row, or null when the row is fine. Shared by both runners.
     * - pass: must pass; a thrown error fails it;
     * - known_fail: must still fail (ratchet). It fails only when it gets worse: its result changed from the recorded
     *   [GoldenRow.observed] to a forbidden intent, an error, or a different intent. Slot-only changes and
     *   fall-throughs stay green; a known_fail row that still gives its recorded result is a known failure, not a
     *   regression;
     * - decision: not scored.
     * [got] is the router's result for the row (see [describe]), or the error it threw.
     */
    fun problem(row: GoldenRow, failure: String?, got: String): String? = when (row.status) {
        "pass" -> failure?.let { "pass row regressed: ${row.id}: $it" }
        "known_fail" -> when {
            failure == null -> "known_fail row now passes, change its status to pass: ${row.id}"
            isForbiddenOrThrown(failure) && got != row.observed ->
                "known_fail row changed to a forbidden or failing result (#2623 gate): ${row.id}: recorded ${row.observed}, got $got"
            intentOfGot(got) != null && intentOfGot(got) != intentOfGot(row.observed.orEmpty()) ->
                "known_fail row changed to a different intent (#2623 gate): ${row.id}: recorded ${row.observed}, got $got"
            else -> null
        }
        else -> null
    }

    /**
     * Routes one row through `route()` with the row's configuration. "fake:" and "real" classifiers are not wired
     * yet, so a row that needs one fails with that reason (the runners record it per row). A "voice" row goes through
     * `route()` unchanged: Actions' voice preparation is not in the router until ADR PR 1, so those rows are decision rows (unscored).
     */
    fun routeRow(row: GoldenRow, frameBypass: () -> Boolean = { false }): Pair<RouteResult, List<String>> {
        require(row.config.classifier == "spy") { "classifier ${row.config.classifier} is not wired yet" }
        val spy = SpyClassifier()
        val clock = row.config.clock
        val router = QuickIntentRouter(classifier = spy, clock = { clock }, frameBypass = frameBypass)
        val result = router.route(row.phrase)
        return result to spy.arguments.toList()
    }
}
