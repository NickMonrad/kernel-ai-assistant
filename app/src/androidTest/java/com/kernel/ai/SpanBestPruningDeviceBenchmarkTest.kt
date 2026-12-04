package com.kernel.ai

import android.os.Build
import android.util.Log
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.floor

/**
 * #2093 spike, NOT production code. Kotlin port of the frozen oracle's `span_best` (asr4all-bias-oracle/oracle.py)
 * and of the exact-bound pruning in prefilter_eval.py (a8e35c445c), timed over 54-101 frame windows of the
 * committed LibriSpeech fixture logits. Inputs are private and pushed by adb to /data/local/tmp/span-bench/
 * (never committed). Parity: top/second entry and scores must match the Python reference (expect.csv).
 *
 * Run: adb -s <serial> shell am instrument -w -e class com.kernel.ai.SpanBestPruningDeviceBenchmarkTest \
 *      ai.jandal.assistant.debug.test/com.kernel.ai.debug.inflect.InflectSpikeAndroidJUnitRunner
 * Results: adb logcat -d -s SpanBench
 */
class SpanBestPruningDeviceBenchmarkTest {

    @Test
    fun pruningMatchesReferenceAndTimesOnDevice() {
        val dir = File(INPUT_DIR)
        assertTrue("push span-bench inputs to $INPUT_DIR", File(dir, "cand.bin").isFile)
        val cand = Candidates.load(File(dir, "cand.bin"))
        val raw = FloatArray(LOGIT_FRAMES * VOCAB)
        java.nio.ByteBuffer.wrap(File(dir, "fixture_logits.f32").readBytes())
            .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(raw)
        val expect = File(dir, "expect.csv").readLines().drop(1).map { it.split(",") }
        assertEquals("12 reference windows", 12, expect.size)

        val scorer = Scorer(cand)
        val fullMs = mutableListOf<Double>()
        val prunedMs = mutableListOf<Double>()
        val rounds = mutableListOf<Double>()
        val scoredRows = mutableListOf<Double>()
        val windows = JSONObject()

        for (e in expect) {
            val start = e[0].toInt()
            val len = e[1].toInt()
            val expTop = e[2].toInt()
            val expTopScore = e[4].toDouble()
            val expSecond = e[5].toInt()
            val expSecondScore = e[6].toDouble()

            // Warm-up, then parity against the reference and against the full scan.
            val pen0 = penWindow(raw, start, len)
            val full = scorer.full(pen0, len)
            val pruned = scorer.pruned(pen0, len)
            assertEquals("top entry at start=$start len=$len", expTop, full.top)
            assertEquals("second entry at start=$start len=$len", expSecond, full.second)
            assertEquals(expTopScore, full.topScore, 1e-3)
            assertEquals(expSecondScore, full.secondScore, 1e-3)
            assertEquals("pruned top == full top", full.top, pruned.top)
            // Pruning keeps the top and the decision exact. The runner-up is exact only when the margin is below
            // MARGIN (prefilter_eval.run_check compares decisions, not the runner-up); a larger pruned margin is allowed.
            val fullMargin = full.topScore - full.secondScore
            val prunedMargin = pruned.topScore - pruned.secondScore
            assertEquals("margin class (decision) pruned == full", fullMargin < MARGIN, prunedMargin < MARGIN)
            assertEquals("pruned top score == full", full.topScore, pruned.topScore, 1e-9)
            if (fullMargin < MARGIN) {
                assertEquals("pruned second == full when margin < MARGIN", full.second, pruned.second)
                assertEquals("pruned second score == full when margin < MARGIN", full.secondScore, pruned.secondScore, 1e-9)
            }

            repeat(REPS) {
                var t0 = System.nanoTime()
                scorer.full(penWindow(raw, start, len), len)
                fullMs += (System.nanoTime() - t0) / 1e6
                t0 = System.nanoTime()
                val p = scorer.pruned(penWindow(raw, start, len), len)
                prunedMs += (System.nanoTime() - t0) / 1e6
                rounds += p.rounds.toDouble()
                scoredRows += p.scoredRows.toDouble()
            }
            windows.put("start${start}_len$len", JSONObject()
                .put("top", full.top).put("top_score", full.topScore)
                .put("second", full.second).put("margin", full.topScore - full.secondScore)
                .put("pruned_rows_scored", pruned.scoredRows))
        }

        val summary = JSONObject()
            .put("device", Build.MODEL)
            .put("build_type", "debug (JIT, not AOT-release)")
            .put("windows", expect.size)
            .put("reps_per_window", REPS)
            .put("candidate_rows", cand.rows)
            .put("entries", cand.entries)
            .put("full_scan_ms", stats(fullMs))
            .put("pruned_ms", stats(prunedMs))
            .put("pruned_rounds", stats(rounds))
            .put("pruned_scored_rows", stats(scoredRows))
            .put("parity", "pass: top entry and scores match python reference; pruned top == full; margin class pruned == full; runner-up exact when margin < MARGIN")
            .put("window_detail", windows)
        Log.i(TAG, summary.toString())
    }

    private fun penWindow(raw: FloatArray, start: Int, len: Int): FloatArray {
        val pen = FloatArray(len * VOCAB)
        for (t in 0 until len) {
            val base = (start + t) * VOCAB
            var mx = Float.NEGATIVE_INFINITY
            for (v in 0 until VOCAB) if (raw[base + v] > mx) mx = raw[base + v]
            for (v in 0 until VOCAB) pen[t * VOCAB + v] = raw[base + v] - mx
        }
        return pen
    }

    private fun stats(xs: List<Double>): JSONObject {
        val s = xs.sorted()
        return JSONObject()
            .put("n", s.size).put("p50", pct(s, 50.0)).put("p95", pct(s, 95.0)).put("max", s.last())
    }

    /** numpy-style linear percentile on a sorted list. */
    private fun pct(s: List<Double>, q: Double): Double {
        val pos = q / 100.0 * (s.size - 1)
        val lo = floor(pos).toInt()
        val hi = ceil(pos).toInt()
        return s[lo] + (s[hi] - s[lo]) * (pos - lo)
    }

    private data class Decision(
        val top: Int,
        val topScore: Double,
        val second: Int,
        val secondScore: Double,
        val rounds: Int,
        val scoredRows: Int,
    )

    /** Candidate table: rows are (entry, blank-interleaved CTC extension). Same order as oracle.Entries. */
    private class Candidates(
        val entries: Int,
        val rowEntry: IntArray,
        val rowN: IntArray,
        val extOff: IntArray,
        val ext: IntArray,
        val skip: BooleanArray,
        val maxS: Int,
    ) {
        val rows: Int get() = rowN.size

        companion object {
            fun load(file: File): Candidates {
                val bb = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
                val magic = ByteArray(4).also { bb.get(it) }
                assertEquals("SB01", String(magic, Charsets.US_ASCII))
                val entries = bb.getInt()
                val rows = bb.getInt()
                bb.position(bb.position() + entries) // entry kinds: not used by the timing path
                val rowsStart = bb.position()
                // Pass 1: total extension length.
                var total = 0
                var maxS = 0
                repeat(rows) {
                    bb.position(bb.position() + 4)
                    val n = bb.get().toInt() and 0xff
                    bb.position(bb.position() + n)
                    total += 2 * n + 1
                    maxS = maxOf(maxS, 2 * n + 1)
                }
                bb.position(rowsStart)
                val rowEntry = IntArray(rows)
                val rowN = IntArray(rows)
                val extOff = IntArray(rows + 1)
                val ext = IntArray(total)
                val skip = BooleanArray(total)
                var o = 0
                for (r in 0 until rows) {
                    rowEntry[r] = bb.getInt()
                    val n = bb.get().toInt() and 0xff
                    rowN[r] = n
                    extOff[r] = o
                    val s = 2 * n + 1
                    ext[o] = BLANK
                    for (k in 0 until n) {
                        ext[o + 2 * k + 1] = bb.get().toInt() and 0xff
                        ext[o + 2 * k + 2] = BLANK
                    }
                    for (i in 2 until s) {
                        // oracle.span_best: skip[s] = (s odd) and ext[s] != ext[s-2]
                        skip[o + i] = (i % 2 == 1) && ext[o + i] != ext[o + i - 2]
                    }
                    o += s
                }
                extOff[rows] = o
                return Candidates(entries, rowEntry, rowN, extOff, ext, skip, maxS)
            }
        }
    }

    /** Port of oracle.span_best (per row) and prefilter_eval.pruned_scores + the top-two reduction of oracle.evaluate. */
    private class Scorer(private val c: Candidates) {
        val rows = c.rows
        private val alpha0 = DoubleArray(c.maxS)
        private val alpha1 = DoubleArray(c.maxS)
        private val st0 = IntArray(c.maxS)
        private val st1 = IntArray(c.maxS)
        private val out = DoubleArray(rows)
        private val ub = DoubleArray(rows)
        private val mp = DoubleArray(VOCAB)
        private val cand = BooleanArray(rows)
        private val scored = BooleanArray(rows)
        private val entryBest = DoubleArray(c.entries)
        private val heapV = DoubleArray(SEED)
        private val heapI = IntArray(SEED)
        private var lastStart = 0

        fun full(pen: FloatArray, t: Int): Decision {
            for (r in 0 until rows) out[r] = spanBest(pen, t, r)
            scored.fill(true)
            return reduce(rounds = 0, scoredRows = rows)
        }

        fun pruned(pen: FloatArray, t: Int): Decision {
            // mp[v] = max over frames of pen[t, v]; UB_r = sum over label occurrences of mp + BETA * n_r.
            mp.fill(Double.NEGATIVE_INFINITY)
            for (ti in 0 until t) {
                val base = ti * VOCAB
                for (v in 0 until VOCAB) {
                    val x = pen[base + v].toDouble()
                    if (x > mp[v]) mp[v] = x
                }
            }
            for (r in 0 until rows) {
                val eo = c.extOff[r]
                val n = c.rowN[r]
                var s = 0.0
                for (k in 0 until n) s += mp[c.ext[eo + 2 * k + 1]]
                ub[r] = s + BETA * n
            }
            // Seed: the SEED rows with the largest UB (min-heap of size SEED).
            var heapSize = 0
            for (r in 0 until rows) {
                val v = ub[r]
                if (heapSize < SEED) {
                    heapPush(heapSize++, v, r)
                } else if (v > heapV[0]) {
                    heapV[0] = v
                    heapI[0] = r
                    siftDown(heapSize)
                }
            }
            cand.fill(false)
            scored.fill(false)
            for (i in 0 until heapSize) cand[heapI[i]] = true

            var sStar = Double.NEGATIVE_INFINITY
            var rounds = 0
            var nScored = 0
            while (true) {
                var any = false
                for (r in 0 until rows) {
                    if (cand[r] && !scored[r]) {
                        any = true
                        out[r] = spanBest(pen, t, r)
                        scored[r] = true
                        nScored++
                        val sc = out[r] + BETA * c.rowN[r]
                        if (sc > sStar) sStar = sc
                    }
                }
                if (!any) break
                rounds++
                val threshold = sStar - MARGIN - EPS
                for (r in 0 until rows) cand[r] = ub[r] >= threshold
            }
            return reduce(rounds = rounds, scoredRows = nScored)
        }

        /** Best score per entry over scored rows (ties: lowest row, as best_per_entry), then top and runner-up. */
        private fun reduce(rounds: Int, scoredRows: Int): Decision {
            entryBest.fill(Double.NEGATIVE_INFINITY)
            for (r in 0 until rows) {
                if (!scored[r]) continue
                val sc = out[r] + BETA * c.rowN[r]
                val e = c.rowEntry[r]
                if (sc > entryBest[e]) entryBest[e] = sc
            }
            var top = 0
            for (e in 1 until c.entries) if (entryBest[e] > entryBest[top]) top = e
            var second = -1
            for (e in 0 until c.entries) {
                if (e == top) continue
                if (second < 0 || entryBest[e] > entryBest[second]) second = e
            }
            return Decision(top, entryBest[top], second, entryBest[second], rounds, scoredRows)
        }

        /**
         * oracle.span_best for one row: max over spans of the best CTC path inside the span that collapses to the
         * row's labels. Mirrors the batched numpy code, including the NEG comparisons and the start-frame tracking.
         * Returns the best value; the best span start is kept in [lastStart].
         */
        private fun spanBest(pen: FloatArray, t: Int, row: Int): Double {
            val eo = c.extOff[row]
            val s = c.extOff[row + 1] - eo
            var a = alpha0
            var sa = st0
            var na = alpha1
            var nsa = st1
            for (i in 0 until s) {
                a[i] = NEG
                sa[i] = 0
            }
            var bestV = NEG
            lastStart = 0
            for (ti in 0 until t) {
                val base = ti * VOCAB
                for (i in 0 until s) {
                    var m = a[i]
                    var ms = sa[i]
                    val prev = if (i >= 1) a[i - 1] else NEG
                    if (prev > m) {
                        m = prev
                        ms = if (i >= 1) sa[i - 1] else 0
                    }
                    val two = if (i >= 2 && c.skip[eo + i]) a[i - 2] else NEG
                    if (two > m) {
                        m = two
                        ms = if (i >= 2) sa[i - 2] else 0
                    }
                    if (i < 2 && m < 0.0) {
                        ms = ti
                        m = 0.0
                    }
                    na[i] = m + pen[base + c.ext[eo + i]].toDouble()
                    nsa[i] = ms
                }
                val tmpA = a; a = na; na = tmpA
                val tmpS = sa; sa = nsa; nsa = tmpS
                val endState = if (a[s - 1] >= a[s - 2]) s - 1 else s - 2
                val endVal = a[endState]
                if (endVal > bestV) {
                    bestV = endVal
                    lastStart = sa[endState]
                }
            }
            return bestV
        }

        private fun heapPush(size: Int, v: Double, r: Int) {
            var i = size
            heapV[i] = v
            heapI[i] = r
            while (i > 0) {
                val p = (i - 1) / 2
                if (heapV[p] <= heapV[i]) break
                swap(i, p)
                i = p
            }
        }

        private fun siftDown(size: Int) {
            var i = 0
            while (true) {
                val l = 2 * i + 1
                val r = l + 1
                var m = i
                if (l < size && heapV[l] < heapV[m]) m = l
                if (r < size && heapV[r] < heapV[m]) m = r
                if (m == i) break
                swap(i, m)
                i = m
            }
        }

        private fun swap(i: Int, j: Int) {
            val v = heapV[i]; heapV[i] = heapV[j]; heapV[j] = v
            val x = heapI[i]; heapI[i] = heapI[j]; heapI[j] = x
        }
    }

    private companion object {
        const val TAG = "SpanBench"
        const val INPUT_DIR = "/data/local/tmp/span-bench"
        const val VOCAB = 257
        const val BLANK = 256
        const val LOGIT_FRAMES = 160
        const val BETA = 5.0
        const val MARGIN = 1.0
        const val EPS = 1e-6
        const val SEED = 256
        const val NEG = -1.0e30
        const val REPS = 5
    }
}
