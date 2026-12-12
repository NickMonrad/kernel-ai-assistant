package com.kernel.ai.core.voice.kokoro

import com.kernel.ai.core.voice.INFLECT_SELECT_MAX_MEDIAN_RTF
import java.util.Locale
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KokoroSpeedTestTest {
    private val sampleRate = 24_000

    @Test
    fun real_time_factor_is_synthesis_time_over_audio_length() {
        // Each chunk is one second of audio and takes half a second to make, so the factor is 0.5.
        var now = 0L
        val result = measureKokoroSpeed(
            sentences = listOf("one.", "two."),
            splitText = { listOf(it) },
            synthesizeChunk = {
                now += 500_000_000L
                FloatArray(sampleRate)
            },
            sampleRate = sampleRate,
            peakMemoryMb = { 1_300L },
            runs = 1,
            nanoTime = { now },
        ) as KokoroSpeedResult.Measured

        assertEquals(2.0, result.audioSeconds, 1e-9)
        assertEquals(1.0, result.synthesisSeconds, 1e-9)
        assertEquals(0.5, result.realTimeFactor, 1e-9)
        assertEquals(0.5, result.firstChunkSeconds, 1e-9)
        assertEquals(1_300L, result.peakMemoryMb)
        assertTrue(result.allowsKokoro)
    }

    @Test
    fun each_sentence_is_phonemised_on_its_own_for_every_pass() {
        val phonemised = mutableListOf<String>()
        measureKokoroSpeed(
            sentences = listOf("a.", "b.", "c."),
            splitText = { phonemised += it; listOf(it) },
            synthesizeChunk = { FloatArray(sampleRate) },
            sampleRate = sampleRate,
            peakMemoryMb = { null },
            nanoTime = { 0L },
        )

        // One discarded warm-up pass, then the timed passes (#2460).
        assertEquals(List(KOKORO_SPEED_TEST_RUNS + 1) { listOf("a.", "b.", "c.") }.flatten(), phonemised)
    }

    @Test
    fun the_default_pass_count_is_fixed_and_the_fixed_passage_is_three_sentences() {
        var chunks = 0
        measureKokoroSpeed(
            sentences = KOKORO_SPEED_TEST_SENTENCES,
            splitText = { listOf(it) },
            synthesizeChunk = { chunks++; FloatArray(sampleRate) },
            sampleRate = sampleRate,
            peakMemoryMb = { null },
            nanoTime = { 0L },
        )

        assertEquals(3, KOKORO_SPEED_TEST_SENTENCES.size)
        assertEquals(KOKORO_SPEED_TEST_SENTENCES.size * (KOKORO_SPEED_TEST_RUNS + 1), chunks)
    }

    @Test
    fun a_test_stops_after_two_runs_that_are_both_over_the_limit() {
        var chunks = 0
        var now = 0L
        val result = measureKokoroSpeed(
            sentences = listOf("one."),
            splitText = { listOf(it) },
            synthesizeChunk = {
                chunks++
                now += 2_000_000_000L // two seconds to make one second of audio: RTF 2.0 on every run
                FloatArray(sampleRate)
            },
            sampleRate = sampleRate,
            peakMemoryMb = { null },
            nanoTime = { now },
        ) as KokoroSpeedResult.Measured

        // Warm-up, then two timed runs: the third is never made.
        assertEquals(3, chunks)
        assertEquals(2, result.runs.size)
        assertTrue(result.stoppedEarly)
        assertFalse(result.allowsKokoro)
    }

    @Test
    fun a_fast_second_run_keeps_the_third_pass() {
        var chunks = 0
        var now = 0L
        // The first entry is the discarded warm-up; the rest are the three timed runs.
        val synthSeconds = mutableListOf(2.0, 2.0, 0.2, 2.0)
        val result = measureKokoroSpeed(
            sentences = listOf("one."),
            splitText = { listOf(it) },
            synthesizeChunk = {
                chunks++
                now += (synthSeconds.removeAt(0) * 1_000_000_000L).toLong()
                FloatArray(sampleRate)
            },
            sampleRate = sampleRate,
            peakMemoryMb = { null },
            nanoTime = { now },
        ) as KokoroSpeedResult.Measured

        assertEquals(4, chunks)
        assertEquals(3, result.runs.size)
        assertFalse(result.stoppedEarly)
    }

    @Test
    fun a_cancelled_test_stops_before_the_next_chunk_and_propagates_cancellation() {
        var chunks = 0
        var checks = 0
        assertThrows(CancellationException::class.java) {
            measureKokoroSpeed(
                sentences = KOKORO_SPEED_TEST_SENTENCES,
                splitText = { listOf(it) },
                synthesizeChunk = { chunks++; FloatArray(sampleRate) },
                sampleRate = sampleRate,
                peakMemoryMb = { null },
                ensureActive = {
                    checks++
                    if (checks > 1) throw CancellationException("left Settings")
                },
                nanoTime = { 0L },
            )
        }
        assertEquals(1, chunks)
    }

    @Test
    fun a_native_failure_during_synthesis_becomes_unavailable_not_a_crash() {
        val result = measureKokoroSpeed(
            sentences = listOf("one."),
            splitText = { listOf(it) },
            synthesizeChunk = { throw OutOfMemoryError("reshape buffer") },
            sampleRate = sampleRate,
            peakMemoryMb = { null },
            nanoTime = { 0L },
        )
        assertTrue(result is KokoroSpeedResult.Unavailable)
    }

    @Test
    fun median_rtf_uses_the_middle_run_for_an_odd_count() {
        val result = aggregateKokoroSpeedRuns(
            listOf(run(0.5), run(0.9), run(1.2)),
            peakMemoryMb = null,
        ) as KokoroSpeedResult.Measured
        assertEquals(0.9, result.medianFirstChunkSeconds, 1e-9)
    }

    @Test
    fun median_rtf_averages_the_middle_runs_for_an_even_count() {
        val result = aggregateKokoroSpeedRuns(
            listOf(run(0.4), run(0.6), run(1.0), run(1.2)),
            peakMemoryMb = null,
        ) as KokoroSpeedResult.Measured
        assertEquals(0.8, result.medianRealTimeFactor, 1e-9)
    }

    @Test
    fun phone_at_the_selection_limit_is_allowed_but_above_it_is_blocked() {
        assertTrue((aggregateKokoroSpeedRuns(listOf(run(KOKORO_SELECT_MAX_MEDIAN_RTF)), null) as KokoroSpeedResult.Measured).allowsKokoro)
        assertFalse((aggregateKokoroSpeedRuns(listOf(run(0.76)), null) as KokoroSpeedResult.Measured).allowsKokoro)
    }

    /**
     * One sentence per pass, so one chunk per pass: each chunk takes one second of audio and [rtfs] gives the synthesis
     * seconds for each pass in turn, warm-up first. Returns the result and how many chunks were made.
     */
    private fun measureWithPasses(rtfs: List<Double>): Pair<KokoroSpeedResult, Int> {
        val queue = rtfs.toMutableList()
        var now = 0L
        var chunks = 0
        val result = measureKokoroSpeed(
            sentences = listOf("one."),
            splitText = { listOf(it) },
            synthesizeChunk = {
                chunks++
                now += (queue.removeAt(0) * 1_000_000_000L).toLong()
                FloatArray(sampleRate)
            },
            sampleRate = sampleRate,
            peakMemoryMb = { null },
            nanoTime = { now },
        )
        return result to chunks
    }

    @Test
    fun the_warm_up_pass_is_discarded_from_the_median() {
        // Warm-up is slow (2.0); the three timed passes are fast (0.5). The warm-up must not count.
        val (result, chunks) = measureWithPasses(listOf(2.0, 0.5, 0.5, 0.5))

        val measured = result as KokoroSpeedResult.Measured
        assertEquals(4, chunks)
        assertEquals(3, measured.runs.size)
        assertEquals(0.5, measured.medianRealTimeFactor, 1e-9)
        assertEquals(2.0, measured.warmUpRealTimeFactor!!, 1e-9)
        assertFalse(measured.remeasured)
        assertTrue(measured.allowsKokoro)
    }

    @Test
    fun progress_reports_the_warm_up_as_run_zero_then_the_timed_passes_and_any_re_measure() {
        val reported = mutableListOf<Pair<Int, Int>>()
        val queue = mutableListOf(0.1, 0.78, 0.60, 0.78, 0.60)
        var now = 0L
        measureKokoroSpeed(
            sentences = listOf("one."),
            splitText = { listOf(it) },
            synthesizeChunk = {
                now += (queue.removeAt(0) * 1_000_000_000L).toLong()
                FloatArray(sampleRate)
            },
            sampleRate = sampleRate,
            peakMemoryMb = { null },
            onRun = { run, runs -> reported += run to runs },
            nanoTime = { now },
        )

        assertEquals(listOf(0 to 3, 1 to 3, 2 to 3, 3 to 3, 4 to 4), reported)
    }

    @Test
    fun a_median_just_over_the_limit_gets_one_more_pass_and_can_pass() {
        // Timed passes 0.78, 0.60, 0.78 give median 0.78 (in the 0.75 to 0.83 band); the extra pass 0.60 makes the median 0.69.
        val (result, chunks) = measureWithPasses(listOf(0.1, 0.78, 0.60, 0.78, 0.60))

        val measured = result as KokoroSpeedResult.Measured
        assertEquals(5, chunks)
        assertEquals(4, measured.runs.size)
        assertTrue(measured.remeasured)
        assertEquals(0.69, measured.medianRealTimeFactor, 1e-9)
        assertTrue(measured.allowsKokoro)
    }

    @Test
    fun a_near_threshold_median_after_an_early_stop_gets_one_more_pass() {
        // Two runs at 0.78 stop the test early; their median is in the band, so one more pass is made before refusing.
        val (result, chunks) = measureWithPasses(listOf(0.1, 0.78, 0.78, 0.78))

        val measured = result as KokoroSpeedResult.Measured
        assertEquals(4, chunks)
        assertEquals(3, measured.runs.size)
        assertTrue(measured.remeasured)
        assertFalse(measured.stoppedEarly)
        assertFalse(measured.allowsKokoro)
    }

    @Test
    fun a_median_well_over_the_band_is_refused_without_another_pass() {
        // Two runs at 0.95 stop the test early at a median far outside the band: refused with no extra pass.
        val (result, chunks) = measureWithPasses(listOf(0.1, 0.95, 0.95, 0.95))

        val measured = result as KokoroSpeedResult.Measured
        assertEquals(3, chunks)
        assertEquals(2, measured.runs.size)
        assertTrue(measured.stoppedEarly)
        assertFalse(measured.remeasured)
        assertFalse(measured.allowsKokoro)
    }

    @Test
    fun the_re_measure_band_is_the_limit_plus_0_08_upper_edge_only() {
        // With the 0.75 limit (#2522) the band is 0.75 to 0.83.
        assertEquals(0.08, KOKORO_REMEASURE_BAND, 0.0)
        assertFalse(kokoroNeedsRemeasure(0.75, KOKORO_SELECT_MAX_MEDIAN_RTF))
        assertTrue(kokoroNeedsRemeasure(0.7501, KOKORO_SELECT_MAX_MEDIAN_RTF))
        assertTrue(kokoroNeedsRemeasure(0.8299, KOKORO_SELECT_MAX_MEDIAN_RTF))
        assertTrue(kokoroNeedsRemeasure(KOKORO_SELECT_MAX_MEDIAN_RTF + KOKORO_REMEASURE_BAND, KOKORO_SELECT_MAX_MEDIAN_RTF))
        assertFalse(kokoroNeedsRemeasure(0.8301, KOKORO_SELECT_MAX_MEDIAN_RTF))
    }

    @Test
    fun the_re_measure_band_follows_the_limit_it_is_given() {
        // Inflect passes its own 0.70 limit, so its band stays 0.70 to 0.78 as before (#2522).
        assertTrue(kokoroNeedsRemeasure(0.7799, 0.70))
        assertFalse(kokoroNeedsRemeasure(0.7801, 0.70))
    }

    @Test
    fun the_band_upper_edge_is_inclusive_at_exactly_0_78_and_0_83() {
        // F6 (#2522): exact edges, not just epsilon-away values. 0.70 + 0.08 and 0.75 + 0.08 are not exact in doubles.
        assertTrue(kokoroNeedsRemeasure(0.78, 0.70))
        assertTrue(kokoroNeedsRemeasure(0.83, KOKORO_SELECT_MAX_MEDIAN_RTF))
        assertFalse(kokoroNeedsRemeasure(0.7801, 0.70))
        assertFalse(kokoroNeedsRemeasure(0.8301, KOKORO_SELECT_MAX_MEDIAN_RTF))
        assertFalse(kokoroNeedsRemeasure(0.70, 0.70))
    }

    @Test
    fun the_log_line_names_every_pass_the_median_the_threshold_the_memory_and_the_verdict() {
        val measured = KokoroSpeedResult.Measured(
            audioSeconds = 1.0,
            synthesisSeconds = 0.8,
            firstChunkSeconds = 0.8,
            peakMemoryMb = null,
            runs = listOf(run(0.80), run(0.85), run(0.84)),
            medianRealTimeFactor = 0.84,
            medianFirstChunkSeconds = 0.8,
            remeasured = true,
            memoryDetails = "MemAvailable=1290 MiB availMem=2000 MiB threshold=1280 MiB lowMemory=false",
        )

        val line = kokoroSpeedCheckLogLine(measured, KOKORO_SELECT_MAX_MEDIAN_RTF, thermalField)

        assertTrue(line.contains("passes=[0.800,0.850,0.840]"), line)
        assertTrue(line.contains("median=0.840"), line)
        assertTrue(line.contains("threshold=0.75"), line)
        assertTrue(line.contains("remeasured=true"), line)
        assertTrue(line.contains("verdict=too_slow"), line)
        assertTrue(line.contains("warmUp=none"), line)
        assertTrue(line.contains("MemAvailable=1290 MiB"), line)
        assertTrue(line.contains("thermal="), line)
    }

    @Test
    fun the_log_line_reports_a_pass_and_a_memory_refusal() {
        val passed = kokoroSpeedCheckLogLine(
            KokoroSpeedResult.Measured(1.0, 0.5, 0.5, null, runs = listOf(run(0.5)), medianRealTimeFactor = 0.5, memoryDetails = "MemAvailable=3000 MiB"),
            KOKORO_SELECT_MAX_MEDIAN_RTF,
            thermalField,
        )
        assertTrue(passed.contains("verdict=pass"), passed)
        assertTrue(passed.contains("thermal=2"), passed)

        val refused = kokoroSpeedCheckLogLine(
            KokoroSpeedResult.Unavailable(KOKORO_LOW_MEMORY_MESSAGE, details = "MemAvailable=1216 MiB", memoryShort = true),
            KOKORO_SELECT_MAX_MEDIAN_RTF,
            thermalField,
        )
        assertTrue(refused.contains("memoryShort=true"), refused)
        assertTrue(refused.contains("thermal=2"), refused)
        assertTrue(refused.contains("MemAvailable=1216 MiB"), refused)
    }

    @Test
    fun the_inflect_log_line_carries_the_label_the_threshold_and_thermal() {
        val inflect = kokoroSpeedCheckLogLine(
            KokoroSpeedResult.Measured(1.0, 0.5, 0.5, null, runs = listOf(run(0.5)), medianRealTimeFactor = 0.5),
            INFLECT_SELECT_MAX_MEDIAN_RTF,
            thermalField,
            label = "Inflect check:",
        )
        assertTrue(inflect.startsWith("Inflect check: "), inflect)
        assertTrue(inflect.contains("threshold=" + String.format(Locale.ROOT, "%.2f", INFLECT_SELECT_MAX_MEDIAN_RTF)), inflect)
        assertTrue(inflect.contains("thermal=2"), inflect)

        val refused = kokoroSpeedCheckLogLine(
            KokoroSpeedResult.Unavailable("Inflect runner is not initialized."),
            INFLECT_SELECT_MAX_MEDIAN_RTF,
            thermalField,
            label = "Inflect check:",
        )
        assertTrue(refused.startsWith("Inflect check: unavailable"), refused)
        assertTrue(refused.contains("thermal=2"), refused)
    }

    private val thermalField = "thermal=2 tier=2 headroom=0.40"

    private fun run(rtf: Double) = KokoroSpeedResult.Measured.Run(
        audioSeconds = 1.0,
        synthesisSeconds = rtf,
        firstChunkSeconds = rtf,
    )

    @Test
    fun a_run_that_makes_no_audio_is_unavailable_not_a_zero_speed() {
        val result = measureKokoroSpeed(
            sentences = listOf("x."),
            splitText = { emptyList() },
            synthesizeChunk = { FloatArray(0) },
            sampleRate = sampleRate,
            peakMemoryMb = { null },
            nanoTime = { 0L },
        )
        assertTrue(result is KokoroSpeedResult.Unavailable)
    }

    @Test
    fun peak_memory_is_read_from_vmhwm_in_megabytes() {
        val status = "Name:\tkernel\nVmPeak:\t 2000000 kB\nVmHWM:\t    1048576 kB\nVmRSS:\t 900000 kB\n"
        assertEquals(1024L, parseVmHwmMb(status))
    }

    @Test
    fun missing_vmhwm_gives_no_memory_figure() {
        assertNull(parseVmHwmMb("Name:\tkernel\nVmRSS:\t 900000 kB\n"))
    }
}
