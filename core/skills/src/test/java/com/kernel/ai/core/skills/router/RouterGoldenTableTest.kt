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
                    "pass" -> assertTrue(o.failure == null, "pass row regressed: \"${o.row.phrase}\": ${o.failure}")
                    "known_fail" -> {
                        if (isWorse(o)) {
                            throw AssertionError("known_fail row got worse (#2623 gate): \"${o.row.phrase}\": ${o.failure}")
                        }
                        assertTrue(
                            o.failure != null,
                            "known_fail row now passes: change its status to \"pass\" in golden.jsonl (issue ${o.row.issue})",
                        )
                    }
                    else -> Assumptions.assumeTrue(false, "decision row: reported, not scored")
                }
            }
        }
        val summary: DynamicTest = DynamicTest.dynamicTest("summary") { writeSummary(observed) }
        return (tests + listOf(summary)).stream()
    }

    /** A known_fail row that throws, or that now hits one of its forbidden intents. */
    private fun isWorse(o: Observed): Boolean {
        val f = o.failure ?: return false
        return f.startsWith("route threw") || f.startsWith("forbidden intent")
    }

    private fun writeSummary(observed: List<Observed>) {
        val scored = observed.filter { it.row.status != "decision" }
        val passing = scored.count { it.failure == null }
        val knownFail = observed.count { it.row.status == "known_fail" }
        val decision = observed.count { it.row.status == "decision" }
        val fixed = observed.filter { it.row.status == "known_fail" && it.failure == null }
        val regressed = observed.filter { it.row.status == "pass" && it.failure != null }
        val worse = observed.filter { it.row.status == "known_fail" && isWorse(it) }
        val line = "golden: pass $passing/${scored.size}, known_fail $knownFail, decision $decision"
        val rate = if (scored.isEmpty()) 0.0 else passing * 100.0 / scored.size
        val gate = "golden: $passing/${scored.size} (${"%.1f".format(rate)}%), +${fixed.size} -${regressed.size}"
        println(line)
        println(gate)

        val rowsJson = JSONArray()
        observed.forEach { o ->
            rowsJson.put(
                JSONObject()
                    .put("id", o.row.id)
                    .put("status", o.row.status)
                    .put("review", o.row.review)
                    .put("pass", o.failure == null)
                    .put("observed", o.observed)
                    .put("reason", o.failure ?: "")
                    .put("source", o.row.source)
                    .put("elapsedMs", o.elapsedMs),
            )
        }
        val changed = JSONObject()
            .put("fixed", JSONArray(fixed.map { it.row.id }))
            .put("regressed", JSONArray(regressed.map { it.row.id }))
            .put("knownFailWorse", JSONArray(worse.map { it.row.id }))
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
            .put("bySource", rateMap(scored) { it.row.source.substringBefore(':') })
            .put("byReview", rateMap(scored) { it.row.review })
            .put("byTag", tagRates(scored))
            .put("rows", rowsJson)
        val dir = File("build/reports/router-golden").apply { mkdirs() }
        File(dir, "summary.json").writeText(summary.toString(2))
    }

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
