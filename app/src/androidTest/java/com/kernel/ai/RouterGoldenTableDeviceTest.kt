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

        // The debug switch (ADR 0023 migration): Settings.Global jandal_router_frames_bypass = 1 routes the pre-PR path.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bypass = {
            android.provider.Settings.Global.getInt(context.contentResolver, "jandal_router_frames_bypass", 0) == 1
        }
        var passing = 0
        var scored = 0
        var knownFail = 0
        var decision = 0
        var fallThrough = 0
        var joined = 0
        var directScored = 0
        var directFallThrough = 0
        var holdoutScored = 0
        var holdoutPassing = 0
        val problems = mutableListOf<String>()
        for (row in rows) {
            if (row.status == "decision") {
                decision++
                continue
            }
            val start = System.nanoTime()
            var got = ""
            val failure: String? = try {
                val (result, spyCalls) = RouterGolden.routeRow(row, bypass)
                got = RouterGolden.describe(result)
                RouterGolden.check(row, result, spyCalls)
            } catch (e: Throwable) {
                got = "threw ${e::class.java.simpleName}"
                "route threw ${e::class.java.simpleName}: ${e.message}"
            }
            val ms = (System.nanoTime() - start) / 1_000_000.0
            Log.i(TAG, "row ${row.id} ${row.status} ${if (failure == null) "ok" else "fail"} ${"%.2f".format(ms)} ms")
            scored++
            if (row.status == "known_fail") knownFail++
            if (failure == null) passing++
            if (RouterGolden.isFallThrough(got)) fallThrough++
            if (got.startsWith("Clauses[")) joined++
            if ("holdout" in row.tags) {
                holdoutScored++
                if (failure == null) holdoutPassing++
            }
            if ("direct" in row.tags) {
                directScored++
                if (RouterGolden.isFallThrough(got)) directFallThrough++
            }
            record(row, failure, got, problems)
        }
        val line = "golden: pass $passing/$scored, known_fail $knownFail, decision $decision"
        Log.i(TAG, line)
        Log.i(TAG, "golden: fall-through $fallThrough/$scored (${"%.1f".format(fallThrough * 100.0 / scored)}%)")
        Log.i(TAG, "golden: clauses $joined")
        Log.i(TAG, "golden: direct rows that fall through $directFallThrough/$directScored")
        Log.i(TAG, "golden: hold-out pass $holdoutPassing/$holdoutScored")
        problems.forEach { Log.e(TAG, it) }
        assertTrue("$line; ${problems.size} problem(s): ${problems.joinToString(" | ")}", problems.isEmpty())
    }

    private fun record(row: GoldenRow, failure: String?, got: String, problems: MutableList<String>) {
        RouterGolden.problem(row, failure, got)?.let { problems += it }
    }

    private companion object {
        const val TAG = "RouterGolden"
    }
}
