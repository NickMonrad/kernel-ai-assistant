package com.kernel.ai.core.voice

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The synthesis lookahead of [VoiceReplyStream] (#2839). Units are "<audio ms>" strings, so a unit's waveform length is
 * its audio duration at 24 kHz. The first write is held, so the producer runs ahead of playback until it stops.
 */
class VoiceReplyLookaheadTest {
    private val sampleRate = 24_000

    /** Holds the first write until released; records the marker (synthesis index + 1) of every chunk written. */
    private class GatedSink(private val firstWriteGate: CountDownLatch, private val failFirstWrite: Boolean) : VoicePcmSink {
        val written = CopyOnWriteArrayList<Float>()
        /** Counted down when the first write reaches the track, i.e. the first chunk is held in the track. */
        val firstWriteStarted = CountDownLatch(1)

        override fun open(sampleRate: Int, pitch: Float): VoicePcmTrack = object : VoicePcmTrack {
            override fun write(samples: FloatArray, gain: Float, isCurrent: () -> Boolean) {
                if (written.isEmpty()) {
                    firstWriteStarted.countDown()
                    // The gate holds the first write in both modes, so a failure lands only after the producer is parked.
                    firstWriteGate.await(5, TimeUnit.SECONDS)
                    if (failFirstWrite) throw IllegalStateException("device lost")
                }
                written += samples.max()
            }

            override fun drain(isCurrent: () -> Boolean) = Unit
            override fun discard() = Unit
            override fun release() = Unit
        }

        override fun silenceActive() = Unit
    }

    private object NoHooks : VoiceReplyHooks {
        override fun onPlaybackStarting(generation: Long, text: String): Boolean = true
        override fun onPlaybackEnded(generation: Long) = Unit
    }

    /** Audio focus refused: the reply never gets a track (#2372). */
    private object RefusingHooks : VoiceReplyHooks {
        override fun onPlaybackStarting(generation: Long, text: String): Boolean = false
        override fun onPlaybackEnded(generation: Long) = Unit
    }

    private inner class Rig(
        lookaheadAudioMs: Long,
        failFirstWrite: Boolean = false,
        refuse: Boolean = false,
        private val units: String = "700,900,6500,6500,6500",
    ) {
        val gate = CountDownLatch(1)
        val sink = GatedSink(gate, failFirstWrite)
        val synthesized = CopyOnWriteArrayList<Long>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val stream = VoiceReplyStream<String>(
            engine = "Inflect",
            spokenText = "test",
            generation = 1L,
            isCurrent = { true },
            unavailable = null,
            chunker = { text, _ -> text.split(",").asSequence() },
            synthesize = { unit ->
                val audioMs = unit.toLong()
                synthesized += audioMs
                // Marker = synthesis index + 1, so the writes show which chunks reached the track and in what order.
                FloatArray((audioMs * sampleRate / 1000).toInt()) { synthesized.size.toFloat() }
            },
            sink = sink,
            sampleRate = sampleRate,
            hooks = if (refuse) RefusingHooks else NoHooks,
            gain = 1f,
            pitch = 1f,
            scope = scope,
            timingLog = {},
            lookaheadAudioMs = lookaheadAudioMs,
        )

        /** Short, short, long, long, long: the shape of the near miss in #2839 run 1. */
        fun startReply(): kotlinx.coroutines.Job = scope.launch {
            stream.append(units, isFinal = true)
        }
    }

    @Test
    fun `with a 12 s budget the producer synthesizes past the short chunks while playback is held`() = runBlocking {
        val rig = Rig(lookaheadAudioMs = 12_000L)
        try {
            rig.startReply()
            // Chunks 0-2 (0.7 + 0.9 + 6.5 s) fit; chunk 3 would make 14.6 s queued, so the producer waits there.
            withTimeout(5_000L) { while (rig.synthesized.size < 4) delay(5L) }
            delay(100L)
            assertEquals(listOf(700L, 900L, 6_500L, 6_500L), rig.synthesized.toList())

            // The long chunk was ready well before playback reached it, even at half real-time synthesis.
            rig.gate.countDown()
            rig.stream.awaitPlayback()
            assertEquals(listOf(1f, 2f, 3f, 4f, 5f), rig.sink.written.toList())
        } finally {
            rig.scope.cancel()
        }
    }

    @Test
    fun `the default one-slot channel synthesizes only three of these chunks while playback is held`() = runBlocking {
        val rig = Rig(lookaheadAudioMs = 0L)
        try {
            rig.startReply()
            withTimeout(5_000L) { while (rig.synthesized.size < 3) delay(5L) }
            delay(100L)
            // Chunk 0 is in the track, chunk 1 fills the slot, chunk 2 waits for it to clear.
            assertEquals(listOf(700L, 900L, 6_500L), rig.synthesized.toList())
            rig.gate.countDown()
            rig.stream.awaitPlayback()
            assertEquals(5, rig.sink.written.size)
        } finally {
            rig.scope.cancel()
        }
    }

    @Test
    fun `abort clears the deeper queue, so no stale chunk plays after a stop`() = runBlocking {
        val rig = Rig(lookaheadAudioMs = 12_000L)
        try {
            rig.startReply()
            withTimeout(5_000L) { while (rig.synthesized.size < 4) delay(5L) }
            // Chunks 1-3 are queued behind the held chunk 0 when the user stops. Wait until chunk 0 is in the track: a
            // stop that lands before playback dequeues it drops it too, which the assertion below would not expect.
            assertTrue(rig.sink.firstWriteStarted.await(5, TimeUnit.SECONDS), "first chunk never reached the track")
            rig.stream.abort()
            rig.gate.countDown()
            rig.stream.awaitPlayback()
            assertEquals(listOf(1f), rig.sink.written.toList())
            assertEquals(4, rig.synthesized.size)
        } finally {
            rig.scope.cancel()
        }
    }

    @Test
    fun `a playback failure ends a producer waiting on the budget`() = runBlocking {
        val rig = Rig(lookaheadAudioMs = 12_000L, failFirstWrite = true)
        try {
            val job = rig.startReply()
            withTimeout(5_000L) { while (rig.synthesized.size < 4) delay(5L) }
            // Release the held first write: it throws, playback closes the audio, which wakes the parked producer.
            rig.gate.countDown()
            withTimeout(5_000L) { job.join() }
            rig.stream.awaitPlayback()
            assertEquals(4, rig.synthesized.size)
            assertEquals(0, rig.sink.written.size)
        } finally {
            rig.scope.cancel()
        }
    }

    @Test
    fun `cancel ends a producer waiting on the budget and plays what is queued`() = runBlocking {
        val rig = Rig(lookaheadAudioMs = 12_000L)
        try {
            val job = rig.startReply()
            withTimeout(5_000L) { while (rig.synthesized.size < 4) delay(5L) }
            // Caller cancel: queued audio (chunks 1-2) still plays, and chunk 3 is never synthesized into the queue.
            rig.stream.cancel()
            rig.gate.countDown()
            withTimeout(5_000L) { job.join() }
            rig.stream.awaitPlayback()
            assertEquals(4, rig.synthesized.size)
            assertEquals(listOf(1f, 2f, 3f), rig.sink.written.toList())
        } finally {
            rig.scope.cancel()
        }
    }

    @Test
    fun `a single chunk longer than the budget is admitted to an empty queue`() = runBlocking {
        val rig = Rig(lookaheadAudioMs = 12_000L, units = "13000")
        try {
            val job = rig.startReply()
            withTimeout(5_000L) { job.join() }
            rig.gate.countDown()
            withTimeout(5_000L) { rig.stream.awaitPlayback() }
            assertEquals(listOf(1f), rig.sink.written.toList())
        } finally {
            rig.scope.cancel()
        }
    }

    @Test
    fun `a refused reply longer than the budget ends instead of waiting for audio that never plays`() = runBlocking {
        // Five parts, 16.6 s: more than the 12 s budget. Refused focus writes nothing, so the queue must not stay full.
        val rig = Rig(lookaheadAudioMs = 12_000L, refuse = true)
        try {
            val job = rig.startReply()
            withTimeout(5_000L) { job.join() }
            rig.stream.awaitPlayback()
            assertEquals(0, rig.sink.written.size)
            assertTrue(rig.synthesized.size < 5, "refused reply kept synthesizing: ${rig.synthesized}")
        } finally {
            rig.scope.cancel()
        }
    }
}
