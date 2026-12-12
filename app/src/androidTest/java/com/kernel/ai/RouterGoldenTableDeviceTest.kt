package com.kernel.ai

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kernel.ai.core.skills.router.RouterGolden
import com.kernel.ai.core.skills.router.RouterGolden.GoldenRow
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device runner for the router golden phrase table (#2623). Reads the same `router/golden.jsonl` as the JVM runner
 * (`RouterGoldenTableTest`) from the test APK assets, and applies the same gate: a `pass` row must pass, a
 * `known_fail` row must still fail, `decision` rows are reported only. Each row's error (including a
 * PatternSyntaxException from Android's ICU regex engine, #1968) is recorded as that row's failure, and the run goes on.
 *
 * Runs `route()` with the row's config. The spy classifier is used; the optional "real" (MiniLM) pass is not wired
 * yet. Logs the summary and the per-row time under the `RouterGolden` tag.
 *
 * Run with am instrument, never a Gradle connected task (see .docs/agents/validation.md).
 */
@RunWith(AndroidJUnit4::class)
class RouterGoldenTableDeviceTest {

    @Test
    fun goldenTableRoutesAsRecorded() {
        val text = InstrumentationRegistry.getInstrumentation().context.assets
            .open(RouterGolden.RESOURCE).bufferedReader().use { it.readText() }
        val rows = RouterGolden.parse(text)
        assertTrue("golden table is empty", rows.isNotEmpty())

        var passing = 0
        var scored = 0
        var knownFail = 0
        var decision = 0
        val problems = mutableListOf<String>()
        for (row in rows) {
            if (row.status == "decision") {
                decision++
                continue
            }
            val start = System.nanoTime()
            val failure: String? = try {
                val (result, spyCalls) = RouterGolden.routeRow(row)
                RouterGolden.check(row, result, spyCalls)
            } catch (e: Throwable) {
                "route threw ${e::class.java.simpleName}: ${e.message}"
            }
            val ms = (System.nanoTime() - start) / 1_000_000.0
            Log.i(TAG, "row ${row.id} ${row.status} ${if (failure == null) "ok" else "fail"} ${"%.2f".format(ms)} ms")
            scored++
            if (row.status == "known_fail") knownFail++
            if (failure == null) passing++
            record(row, failure, problems)
        }
        val line = "golden: pass $passing/$scored, known_fail $knownFail, decision $decision"
        Log.i(TAG, line)
        problems.forEach { Log.e(TAG, it) }
        assertTrue("$line; ${problems.size} problem(s): ${problems.joinToString(" | ")}", problems.isEmpty())
    }

    private fun record(row: GoldenRow, failure: String?, problems: MutableList<String>) {
        when {
            row.status == "pass" && failure != null -> problems += "pass row regressed: ${row.id}: $failure"
            row.status == "known_fail" && failure == null && "caller:actions" !in row.tags ->
                problems += "known_fail row now passes, change its status to pass: ${row.id}"
        }
    }

    private companion object {
        const val TAG = "RouterGolden"
    }
}
