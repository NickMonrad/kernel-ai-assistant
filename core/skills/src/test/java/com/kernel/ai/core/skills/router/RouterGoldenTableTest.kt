package com.kernel.ai.core.skills.router

import com.kernel.ai.core.skills.router.RouterGolden.GoldenRow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.File
import java.util.stream.Stream

/**
 * JVM runner for the router golden phrase table (#2623). Each row routes through `route()` with the row's config:
 * the spy classifier and the pinned clock by default.
 *
 * Gate:
 * - a `pass` row must pass, and a thrown error fails it;
 * - a `known_fail` row must still fail (a ratchet: if it passes, change its status to `pass`), and it fails the build
 *   if it gets worse: it throws, or the router returns one of its `forbidden` intents;
 * - a `decision` row (including every voice row, #2631 owner ruling) is reported and not scored.
 *
 * Output: `golden: pass X/Y, known_fail Z, decision W` (X/Y = scored rows that route as expected, out of the scored
 * rows, where scored = pass + known_fail), the gate-format line `golden: X/Y (R%), +fixed -regressed`, and
 * `build/reports/router-golden/summary.json` (the rows, the changed rows, and the observed result of each known_fail).
 *
 * Run: ./gradlew :core:skills:testDebugUnitTest --tests '*RouterGoldenTable*'
 */
class RouterGoldenTableTest {

    /** One routed row: [observed] is the router's result (or the thrown error), [failure] the reason it misses. */
    internal class Observed(val row: GoldenRow, val failure: String?, val observed: String, val elapsedMs: Double)

    /**
     * #2647 L1: a hold-out row's failure message names only its id. Its phrase, and the result the router gave for
     * it, are never printed. Every other row keeps the full reason.
     */
    internal fun message(row: GoldenRow, text: String): String =
        if (isHoldout(row)) "hold-out row ${row.id} failed" else text

    private fun isHoldout(row: GoldenRow): Boolean = "holdout" in row.tags

    /** Source prefixes whose hold-out rows are "blind": the router was never tuned against them (#2647 H1). */
    private val BLIND_PREFIXES = setOf("owner", "harness", "review", "issue")

    @TestFactory
    fun golden(): Stream<DynamicTest> {
        val text = javaClass.classLoader?.getResourceAsStream(RouterGolden.RESOURCE)
            ?.bufferedReader()?.use { it.readText() }
            ?: error("missing test resource ${RouterGolden.RESOURCE}")
        val rows = RouterGolden.parse(text)
        check(rows.isNotEmpty()) { "golden table is empty" }

        val observed: List<Observed> = rows.map { row: GoldenRow ->
            val start = System.nanoTime()
            var got = ""
            val failure: String? = try {
                val (result, spyCalls) = RouterGolden.routeRow(row)
                got = RouterGolden.describe(result)
                RouterGolden.check(row, result, spyCalls)
            } catch (e: Throwable) {
                got = "threw ${e::class.java.simpleName}"
                "route threw ${e::class.java.simpleName}: ${e.message}"
            }
            Observed(row, failure, got, (System.nanoTime() - start) / 1_000_000.0)
        }

        val tests: List<DynamicTest> = observed.map { o: Observed ->
            DynamicTest.dynamicTest("${o.row.status} ${o.row.id}") {
                when (o.row.status) {
                    "pass" -> if (o.failure != null) {
                        val phrase = if (isHoldout(o.row)) "" else "\"${o.row.phrase}\": "
                        throw AssertionError(message(o.row, "pass row regressed: $phrase${o.failure}"))
                    }
                    "known_fail" -> RouterGolden.problem(o.row, o.failure, o.observed)?.let { throw AssertionError(message(o.row, it)) }
                    else -> Assumptions.assumeTrue(false, "decision row: reported, not scored")
                }
            }
        }
        val summary: DynamicTest = DynamicTest.dynamicTest("summary") { writeSummary(observed) }
        return (tests + listOf(summary)).stream()
    }

    private fun writeSummary(observed: List<Observed>) {
        val scored = observed.filter { it.row.status != "decision" }
        val passing = scored.count { it.failure == null }
        val knownFail = observed.count { it.row.status == "known_fail" }
        val decision = observed.count { it.row.status == "decision" }
        val fixed = observed.filter { it.row.status == "known_fail" && it.failure == null }
        val regressed = observed.filter { it.row.status == "pass" && it.failure != null }
        val knownFails = observed.filter { it.row.status == "known_fail" }
        val worse = knownFails.filter { o -> o.failure != null && RouterGolden.isForbiddenOrThrown(o.failure) && o.observed != o.row.observed }
        val changedKnownFail = knownFails.filter { it.observed != it.row.observed }
        val line = "golden: pass $passing/${scored.size}, known_fail $knownFail, decision $decision"
        val rate = if (scored.isEmpty()) 0.0 else passing * 100.0 / scored.size
        val gate = "golden: $passing/${scored.size} (${"%.1f".format(rate)}%), +${fixed.size} -${regressed.size}"
        val fallThroughs = scored.count { RouterGolden.isFallThrough(it.observed) }
        val fallThroughLine = "golden: fall-through $fallThroughs/${scored.size} (${"%.1f".format(pct(fallThroughs, scored.size))}%)"
        val direct = scored.filter { "direct" in it.row.tags }
        val directFallThrough = direct.count { RouterGolden.isFallThrough(it.observed) }
        val directLine = "golden: direct rows that fall through $directFallThrough/${direct.size}" +
            " (${"%.1f".format(pct(directFallThrough, direct.size))}%)"
        println(line)
        println(gate)
        println(fallThroughLine)
        println(directLine)
        val holdout = scored.filter { "holdout" in it.row.tags }
        val holdoutPass = holdout.count { it.failure == null }
        val tuned = scored.filter { "holdout" !in it.row.tags }
        val tunedPass = tuned.count { it.failure == null }
        val holdoutLine = "golden: hold-out pass $holdoutPass/${holdout.size} (${"%.1f".format(pct(holdoutPass, holdout.size))}%)," +
            " tuned pass $tunedPass/${tuned.size} (${"%.1f".format(pct(tunedPass, tuned.size))}%)"
        println(holdoutLine)
        // Headline: the blind hold-out rate (owner, harness, review, issue), then the split by source prefix (#2647 H1).
        val blind = holdout.filter { it.row.source.substringBefore(':') in BLIND_PREFIXES }
        val blindPass = blind.count { it.failure == null }
        println("golden: blind hold-out pass $blindPass/${blind.size} (${"%.1f".format(pct(blindPass, blind.size))}%)" +
            " [owner, harness, review, issue]")
        holdout.groupBy { it.row.source.substringBefore(':') }.toSortedMap().forEach { (prefix, v) ->
            println("golden: hold-out source $prefix pass ${v.count { it.failure == null }}/${v.size}")
        }
        // Per-pattern pass rates, split tuned vs hold-out (#2623 owner ruling, 16 Dec).
        val byPattern = JSONObject()
        scored.flatMap { o -> o.row.tags.filter { it.startsWith("pattern:") }.map { it to o } }
            .groupBy({ it.first }, { it.second })
            .toSortedMap()
            .forEach { (tag, v) ->
                val pTuned = v.filter { "holdout" !in it.row.tags }
                val pHoldout = v.filter { "holdout" in it.row.tags }
                byPattern.put(
                    tag,
                    JSONObject()
                        .put("tuned", "${pTuned.count { it.failure == null }}/${pTuned.size}")
                        .put("holdout", "${pHoldout.count { it.failure == null }}/${pHoldout.size}"),
                )
                println("golden: pattern $tag tuned ${pTuned.count { it.failure == null }}/${pTuned.size}," +
                    " hold-out ${pHoldout.count { it.failure == null }}/${pHoldout.size}")
            }

        val rowsJson = JSONArray()
        observed.forEach { o ->
            rowsJson.put(
                JSONObject()
                    .put("id", o.row.id)
                    .put("status", o.row.status)
                    .put("review", o.row.review)
                    .put("pass", o.failure == null)
                    .put("observed", if (isHoldout(o.row)) "withheld" else o.observed)
                    .put("reason", if (isHoldout(o.row)) "withheld" else o.failure ?: "")
                    .put("source", o.row.source)
                    .put("elapsedMs", o.elapsedMs),
            )
        }
        val changed = JSONObject()
            .put("fixed", JSONArray(fixed.map { it.row.id }))
            .put("regressed", JSONArray(regressed.map { it.row.id }))
            .put("knownFailWorse", JSONArray(worse.map { it.row.id }))
            .put("knownFailChanged", JSONArray(changedKnownFail.map { it.row.id }))
        val summary = JSONObject()
            .put("line", line)
            .put("gate", gate)
            .put("scored", scored.size)
            .put("passing", passing)
            .put("knownFail", knownFail)
            .put("decision", decision)
            .put("fixed", fixed.size)
            .put("regressed", regressed.size)
            .put("changed", changed)
            .put("fallThrough", JSONObject().put("count", fallThroughs).put("scored", scored.size)
                .put("rate", pct(fallThroughs, scored.size)))
            .put("clauses", JSONObject().put("count", observed.count { it.observed.startsWith("Clauses[") }))
            .put("holdout", JSONObject().put("scored", holdout.size).put("pass", holdoutPass)
                .put("rate", pct(holdoutPass, holdout.size)))
            .put("holdoutBlind", JSONObject().put("scored", blind.size).put("pass", blindPass)
                .put("rate", pct(blindPass, blind.size)))
            .put("holdoutBySource", rateMap(holdout) { it.row.source.substringBefore(':') })
            .put("tuned", JSONObject().put("scored", tuned.size).put("pass", tunedPass)
                .put("rate", pct(tunedPass, tuned.size)))
            .put("direct", JSONObject().put("scored", direct.size).put("fallThrough", directFallThrough)
                .put("rate", pct(directFallThrough, direct.size)))
            .put("bySource", rateMap(scored) { it.row.source.substringBefore(':') })
            .put("byReview", rateMap(scored) { it.row.review })
            .put("byTag", tagRates(scored))
            .put("byPattern", byPattern)
            .put("rows", rowsJson)
        val dir = File("build/reports/router-golden").apply { mkdirs() }
        File(dir, "summary.json").writeText(summary.toString(2))
    }

    private fun pct(part: Int, whole: Int): Double = if (whole == 0) 0.0 else part * 100.0 / whole

    private fun rateMap(scored: List<Observed>, key: (Observed) -> String): JSONObject {
        val out = JSONObject()
        scored.groupBy(key).forEach { (k, v) -> out.put(k, "${v.count { it.failure == null }}/${v.size}") }
        return out
    }

    private fun tagRates(scored: List<Observed>): JSONObject {
        val out = JSONObject()
        val tags = scored.flatMap { o -> o.row.tags.map { it to o } }.groupBy({ it.first }, { it.second })
        tags.forEach { (tag, v) -> out.put(tag, "${v.count { it.failure == null }}/${v.size}") }
        return out
    }
}
