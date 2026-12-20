package com.kernel.ai.core.voice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicLong

class VoiceChunkTimingTest {
    /** Fake monotonic clock: only the test and the fake synthesiser move it, so every timing is exact (#2839). */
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
        override fun onPlaybackStarting(generation: Long, text: String) {}
        override fun onPlaybackEnded(generation: Long) {}
    }

    @Test
    fun `text wait and synthesis are attributed per chunk with a fake clock`() = runBlocking {
        val clock = FakeClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val stream = VoiceReplyStream<String>(
                engine = "Inflect",
                spokenText = "one two three",
                generation = 1L,
                isCurrent = { true },
                unavailable = null,
                chunker = { text, _ -> sequenceOf(text) },
                // Synthesis of "slow" takes 2000 ms of fake time; the others take 100 ms.
                synthesize = { unit ->
                    clock.advanceMs(if (unit == "slow") 2_000L else 100L)
                    FloatArray(24_000)
                },
                sink = SilentSink,
                sampleRate = 24_000,
                hooks = NoHooks,
                gain = 1f,
                pitch = 1f,
                scope = scope,
                clock = clock::now,
            )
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
    fun `gap cause follows the larger of text wait and synthesis`() {
        assertEquals(GapCause.TEXT, attributeGap(textWaitMs = 1_500L, synthMs = 100L))
        assertEquals(GapCause.SYNTHESIS, attributeGap(textWaitMs = 0L, synthMs = 1_800L))
        // A tie goes to synthesis, the step the producer controls.
        assertEquals(GapCause.SYNTHESIS, attributeGap(textWaitMs = 500L, synthMs = 500L))
    }

    @Test
    fun `summary names the cause of each gap at or over the threshold only`() {
        val lines = mutableListOf<String>()
        val summary = ChunkTimingSummary("Inflect") { lines += it }
        summary.record(ChunkTiming(index = 0, textWaitMs = 0, synthMs = 100, audioMs = 3_000, queueDepth = 0, gapMs = 0))
        summary.record(ChunkTiming(index = 1, textWaitMs = 1_500, synthMs = 100, audioMs = 3_000, queueDepth = 0, gapMs = 1_789))
        summary.record(ChunkTiming(index = 2, textWaitMs = 0, synthMs = 2_000, audioMs = 3_000, queueDepth = 1, gapMs = 499))
        summary.record(ChunkTiming(index = 3, textWaitMs = 0, synthMs = 900, audioMs = 3_000, queueDepth = 1, gapMs = 600))
        summary.logSummary()

        val line = lines.last()
        assertEquals(
            "inflect reply chunks=4 maxTextWaitMs=1500 maxSynthMs=2000 slowGaps=[idx=1:gapMs=1789:text,idx=3:gapMs=600:synthesis]",
            line,
        )
    }
}
