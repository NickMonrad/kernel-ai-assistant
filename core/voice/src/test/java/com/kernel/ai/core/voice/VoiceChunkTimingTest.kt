package com.kernel.ai.core.voice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

class VoiceChunkTimingTest {
    /** Fake monotonic clock: only the test, the fake synthesiser and the fake chunker move it, so timings are exact (#2839). */
    private class FakeClock {
        private val nanos = AtomicLong(1_000_000_000L)
        fun now(): Long = nanos.get()
        fun advanceMs(ms: Long) {
            nanos.addAndGet(ms * 1_000_000L)
        }
    }

    private object SilentSink : VoicePcmSink {
        override fun open(sampleRate: Int, pitch: Float): VoicePcmTrack = object : VoicePcmTrack {
            override fun write(samples: FloatArray, gain: Float, isCurrent: () -> Boolean) {}
            override fun drain(isCurrent: () -> Boolean) {}
            override fun discard() {}
            override fun release() {}
        }

        override fun silenceActive() {}
    }

    private object NoHooks : VoiceReplyHooks {
        override fun onPlaybackStarting(generation: Long, text: String): Boolean = true
        override fun onPlaybackEnded(generation: Long) {}
    }

    private fun stream(
        clock: FakeClock,
        scope: CoroutineScope,
        log: MutableList<String>,
        chunker: (String) -> Sequence<String> = { sequenceOf(it) },
        synthMs: (String) -> Long = { if (it == "slow") 2_000L else 100L },
    ) = VoiceReplyStream<String>(
        engine = "Inflect",
        spokenText = "test",
        generation = 1L,
        isCurrent = { true },
        unavailable = null,
        chunker = { text, _ -> chunker(text) },
        synthesize = { unit ->
            clock.advanceMs(synthMs(unit))
            FloatArray(24_000)
        },
        sink = SilentSink,
        sampleRate = 24_000,
        hooks = NoHooks,
        gain = 1f,
        pitch = 1f,
        scope = scope,
        clock = clock::now,
        timingLog = { log += it },
    )

    @Test
    fun `text wait and synthesis are attributed per chunk with a fake clock`() = runBlocking {
        val clock = FakeClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val stream = stream(clock, scope, mutableListOf())
            stream.append("one", isFinal = false)
            clock.advanceMs(1_500L) // chat takes 1500 ms to produce the next text
            stream.append("slow", isFinal = false)
            clock.advanceMs(300L) // chat takes 300 ms
            stream.append("three", isFinal = true)
            stream.awaitPlayback()

            val timings = stream.chunkTimings
            assertEquals(3, timings.size)
            assertEquals(0L, timings[0].textWaitMs)
            assertEquals(100L, timings[0].synthMs)
            assertEquals(1_500L, timings[1].textWaitMs)
            assertEquals(2_000L, timings[1].synthMs)
            assertEquals(300L, timings[2].textWaitMs)
            assertEquals(100L, timings[2].synthMs)
            assertEquals(listOf(0, 1, 2), timings.map { it.index })
            assertEquals(1_000L, timings[1].audioMs)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `phonemising inside the chunker is counted as synthesis`() = runBlocking {
        val clock = FakeClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // The chunker advances the clock as it yields each unit, the way eSpeak phonemising runs inside units.next().
            val stream = stream(
                clock, scope, mutableListOf(),
                chunker = { text -> sequence { clock.advanceMs(400L); yield(text) } },
                synthMs = { 100L },
            )
            stream.append("hello", isFinal = true)
            stream.awaitPlayback()

            val timing = stream.chunkTimings.single()
            assertEquals(500L, timing.synthMs)
            assertEquals(0L, timing.textWaitMs)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `text wait is charged to the first unit of an append only`() = runBlocking {
        val clock = FakeClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val stream = stream(clock, scope, mutableListOf(), chunker = { it.split(" ").asSequence() })
            stream.append("first", isFinal = false)
            clock.advanceMs(1_500L)
            stream.append("a b", isFinal = true)
            stream.awaitPlayback()

            val timings = stream.chunkTimings
            assertEquals(3, timings.size)
            assertEquals(listOf(0L, 1_500L, 0L), timings.map { it.textWaitMs })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `the reply summary is logged on abort`() = runBlocking {
        val clock = FakeClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val log = CopyOnWriteArrayList<String>()
        try {
            val stream = stream(clock, scope, log)
            stream.append("one", isFinal = false)
            withTimeout(5_000L) { while (stream.chunkTimings.isEmpty()) delay(5L) }
            stream.abort()
            stream.awaitPlayback()

            assertEquals(
                "inflect reply chunks=1 maxTextWaitMs=0 maxSynthMs=100 slowGaps=[]",
                log.last(),
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a chunk ready before the audio ran out is a playback stall, whatever its producer timings`() {
        assertEquals(
            GapCause.PLAYBACK,
            attributeGap(gapMs = 1_789L, textWaitMs = 0L, synthMs = 2_000L, readyBeforeGapStart = true),
        )
    }

    @Test
    fun `a gap the producer timings do not cover is a playback stall`() {
        assertEquals(
            GapCause.PLAYBACK,
            attributeGap(gapMs = 1_789L, textWaitMs = 0L, synthMs = 100L, readyBeforeGapStart = false),
        )
        // Unexplained 1800 - 300 = 1500 is the largest term: the remainder is playback.
        assertEquals(
            GapCause.PLAYBACK,
            attributeGap(gapMs = 1_800L, textWaitMs = 0L, synthMs = 300L, readyBeforeGapStart = false),
        )
    }

    @Test
    fun `a text wait that explains most of the gap is text, not playback`() {
        // Unexplained 1789 - 1600 = 189 is smaller than the 1500 ms text wait.
        assertEquals(
            GapCause.TEXT,
            attributeGap(gapMs = 1_789L, textWaitMs = 1_500L, synthMs = 100L, readyBeforeGapStart = false),
        )
    }

    @Test
    fun `a gap covered by producer work follows the larger step`() {
        assertEquals(GapCause.TEXT, attributeGap(gapMs = 1_800L, textWaitMs = 1_500L, synthMs = 300L, readyBeforeGapStart = false))
        assertEquals(GapCause.SYNTHESIS, attributeGap(gapMs = 1_800L, textWaitMs = 0L, synthMs = 1_800L, readyBeforeGapStart = false))
        // A tie goes to synthesis, the step the producer controls.
        assertEquals(GapCause.SYNTHESIS, attributeGap(gapMs = 1_000L, textWaitMs = 500L, synthMs = 500L, readyBeforeGapStart = false))
    }

    @Test
    fun `summary names the cause of each gap at or over the threshold only`() {
        val lines = mutableListOf<String>()
        val summary = ChunkTimingSummary("Inflect") { lines += it }
        fun timing(index: Int, textWaitMs: Long, synthMs: Long, gapMs: Long, ready: Boolean = false) = ChunkTiming(
            index = index, textWaitMs = textWaitMs, synthMs = synthMs, audioMs = 3_000L, queueDepth = 0,
            queuedMs = 0L, gapMs = gapMs, readyBeforeGapStart = ready,
        )
        summary.record(timing(0, 0, 100, 0))
        summary.record(timing(1, 1_500, 300, 1_789))
        summary.record(timing(2, 0, 2_000, 499))
        summary.record(timing(3, 0, 900, 600))
        summary.record(timing(4, 0, 100, 700, ready = true))
        summary.logSummary()

        assertEquals(
            "inflect reply chunks=5 maxTextWaitMs=1500 maxSynthMs=2000 " +
                "slowGaps=[idx=1:gapMs=1789:text,idx=3:gapMs=600:synthesis,idx=4:gapMs=700:playback]",
            lines.last(),
        )
    }
}
