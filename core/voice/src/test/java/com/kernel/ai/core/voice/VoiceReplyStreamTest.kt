package com.kernel.ai.core.voice

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Drives [VoiceReplyStream] through fake PCM and hook seams. Each waveform carries its synthesis index in every
 * sample, so a track's writes show exactly which chunks reached the speaker and in what order.
 */
class VoiceReplyStreamTest {
    private val longReply = (1..12).joinToString(" ") { "This is sentence number $it of the reply." }
    /** Three sentences of about 70 characters each, so each becomes its own speech chunk (limit 120). */
    private val threeChunks = listOf("Alpha", "Broken", "Gamma").joinToString(" ") {
        "$it ${"padding ".repeat(8).trim()}."
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private class FakeTrack(private val onWrite: (Int) -> Unit) : VoicePcmTrack {
        val writes = mutableListOf<Float>()
        var drained = false
        var discarded = false
        var released = false

        override fun write(samples: FloatArray, gain: Float, isCurrent: () -> Boolean) {
            // The max is the chunk's marker; the head fade and the appended tail silence never raise it.
            writes += samples.max()
            onWrite(writes.size)
        }

        override fun drain(isCurrent: () -> Boolean) {
            drained = true
        }

        override fun discard() {
            discarded = true
        }

        override fun release() {
            released = true
        }
    }

    private class FakeSink(var openError: Throwable? = null) : VoicePcmSink {
        val tracks = mutableListOf<FakeTrack>()
        val firstWriteEntered = CountDownLatch(1)
        /** When set, the first write blocks until the test releases it. */
        var blockFirstWrite: CountDownLatch? = null
        /** When set, the write with this 1-based index throws, as a device failure would. */
        var failWriteAt: Int? = null

        override fun open(sampleRate: Int, pitch: Float): VoicePcmTrack {
            openError?.let { throw it }
            return FakeTrack { count ->
                if (count == 1) {
                    firstWriteEntered.countDown()
                    blockFirstWrite?.await(5, TimeUnit.SECONDS)
                }
                if (count == failWriteAt) throw IllegalStateException("device lost")
            }.also { tracks += it }
        }

        override fun silenceActive() = Unit
    }

    private class FakeHooks : VoiceReplyHooks {
        val starts = mutableListOf<Long>()
        val ends = mutableListOf<Long>()

        override fun onPlaybackStarting(generation: Long, text: String): Boolean {
            starts += generation
            return true
        }

        override fun onPlaybackEnded(generation: Long) {
            ends += generation
        }
    }

    /** One reply wired to the shared [generation], which plays the controller's role of stop/replace counter. */
    private inner class Harness(
        val sink: FakeSink,
        val hooks: FakeHooks,
        val generation: AtomicLong,
        unavailable: VoiceOutputResult.Unavailable? = null,
    ) {
        val synthCalls = AtomicInteger()
        /** Completes when the third synthesis starts: the event the tests wait for, instead of polling the counter. */
        val thirdSynthesis = CompletableDeferred<Unit>()
        var synthesizer: suspend (String) -> Float = { synthCalls.get().toFloat() }
        var phonemizer: (String) -> String = { it }
        val myGeneration = generation.incrementAndGet()
        val stream = VoiceReplyStream<InflectMicroTextFrontend.PhonemizedChunk>(
            engine = "Inflect",
            spokenText = "reply",
            generation = myGeneration,
            isCurrent = { generation.get() == myGeneration },
            unavailable = unavailable,
            chunker = { text, onSkip ->
                InflectMicroTextFrontend.speechPieces(text, false, onSkip) { phonemizer(it) }
            },
            synthesize = { piece ->
                if (synthCalls.incrementAndGet() == 3) thirdSynthesis.complete(Unit)
                val index = synthesizer(piece.phonemes)
                FloatArray(1000) { index }
            },
            sink = sink,
            sampleRate = 24_000,
            hooks = hooks,
            gain = 1f,
            pitch = 1f,
            scope = scope,
        )
    }

    private fun harness(
        sink: FakeSink = FakeSink(),
        hooks: FakeHooks = FakeHooks(),
        generation: AtomicLong = AtomicLong(0),
        unavailable: VoiceOutputResult.Unavailable? = null,
    ) = Harness(sink, hooks, generation, unavailable)

    @Test
    fun `finishing during playback plays the chunk already written and drops the rest`() = runBlocking {
        // Heat at CRITICAL (#2579): the first chunk is held in its write, so the finish lands while it plays.
        val sink = FakeSink()
        sink.blockFirstWrite = CountDownLatch(1)
        val h = harness(sink)
        val appending = scope.launch { h.stream.append(longReply, isFinal = false) }
        assertTrue(sink.firstWriteEntered.await(5, TimeUnit.SECONDS))

        assertTrue(h.stream.finishCurrentChunk())
        sink.blockFirstWrite!!.countDown()
        appending.join()
        h.stream.awaitPlayback()

        val track = sink.tracks.single()
        assertEquals(listOf(1f), track.writes)
        assertTrue(track.drained)
        assertFalse(track.discarded)
    }

    @Test
    fun `finishing a reply that never played returns false and plays nothing (M2)`() = runBlocking {
        val sink = FakeSink()
        val h = harness(sink)

        assertFalse(h.stream.finishCurrentChunk())
        h.stream.awaitPlayback()

        assertTrue(sink.tracks.isEmpty())
    }

    @Test
    fun `a second finish of the same reply returns false (rs_finish_twice)`() = runBlocking {
        val sink = FakeSink()
        sink.blockFirstWrite = CountDownLatch(1)
        val h = harness(sink)
        val appending = scope.launch { h.stream.append(longReply, isFinal = false) }
        assertTrue(sink.firstWriteEntered.await(5, TimeUnit.SECONDS))

        assertTrue(h.stream.finishCurrentChunk())
        assertFalse(h.stream.finishCurrentChunk())
        sink.blockFirstWrite!!.countDown()
        appending.join()
        h.stream.awaitPlayback()
    }

    @Test
    fun `finishing a reply whose playback has already ended returns false (rs_finish_ignores_completed)`() = runBlocking {
        val sink = FakeSink()
        val h = harness(sink)
        h.stream.append(longReply, isFinal = true)
        h.stream.awaitPlayback()

        assertFalse(h.stream.finishCurrentChunk())
    }

    @Test
    fun `chunks play in order on one track and the track drains on the final append`() = runBlocking {
        val sink = FakeSink()
        val hooks = FakeHooks()
        val h = harness(sink, hooks)

        assertEquals(VoiceOutputResult.Spoken, h.stream.append(longReply, isFinal = true))
        h.stream.awaitPlayback()

        assertEquals(1, sink.tracks.size)
        val track = sink.tracks.single()
        assertTrue(h.synthCalls.get() >= 2)
        assertEquals((1..h.synthCalls.get()).map { it.toFloat() }, track.writes)
        assertTrue(track.drained)
        assertFalse(track.discarded)
        assertTrue(track.released)
        assertEquals(listOf(h.myGeneration), hooks.starts)
        assertEquals(listOf(h.myGeneration), hooks.ends)
    }

    @Test
    fun `stop during synthesis plays nothing and synthesizes no later chunk`() = runBlocking {
        val sink = FakeSink()
        val hooks = FakeHooks()
        val generation = AtomicLong(0)
        val h = harness(sink, hooks, generation)
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        h.synthesizer = {
            entered.complete(Unit)
            gate.await()
            h.synthCalls.get().toFloat()
        }

        val append = async(Dispatchers.Default) { h.stream.append(longReply, isFinal = true) }
        withTimeout(5_000) { entered.await() }
        // Mirror the controller's stop(): bump the generation first, then abort the reply.
        generation.incrementAndGet()
        h.stream.abort()
        gate.complete(Unit)

        assertEquals(VoiceOutputResult.Spoken, withTimeout(5_000) { append.await() })
        h.stream.awaitPlayback()
        assertEquals(1, h.synthCalls.get())
        assertTrue(sink.tracks.isEmpty())
        assertTrue(hooks.starts.isEmpty())
    }

    @Test
    fun `a newer reply replacing an older one discards the older track and the newer one plays`() = runBlocking {
        val generation = AtomicLong(0)
        val olderSink = FakeSink().apply { blockFirstWrite = CountDownLatch(1) }
        val older = harness(olderSink, FakeHooks(), generation)
        val olderAppend = async(Dispatchers.Default) { older.stream.append(longReply, isFinal = true) }
        assertTrue(olderSink.firstWriteEntered.await(5, TimeUnit.SECONDS))

        // Mirror the controller's openReply(): the newer reply bumps the generation and aborts the older one.
        val newerSink = FakeSink()
        val newerHooks = FakeHooks()
        val newer = harness(newerSink, newerHooks, generation)
        older.stream.abort()
        olderSink.blockFirstWrite!!.countDown()
        withTimeout(5_000) { olderAppend.await() }
        older.stream.awaitPlayback()

        assertEquals(VoiceOutputResult.Spoken, newer.stream.append("Short newer reply.", isFinal = true))
        newer.stream.awaitPlayback()

        val olderTrack = olderSink.tracks.single()
        assertTrue(olderTrack.discarded)
        assertFalse(olderTrack.drained)
        assertEquals(1, olderTrack.writes.size)
        val newerTrack = newerSink.tracks.single()
        assertTrue(newerTrack.drained)
        assertEquals(listOf(newer.myGeneration), newerHooks.starts)
    }

    @Test
    fun `a blocked send unwinds on stop and nothing is synthesized afterwards`() = runBlocking {
        val generation = AtomicLong(0)
        val sink = FakeSink().apply { blockFirstWrite = CountDownLatch(1) }
        val h = harness(sink, FakeHooks(), generation)

        val producer = launch(Dispatchers.Default) { h.stream.append(longReply, isFinal = true) }
        // Wait until the track is open and chunk 1 is blocked in write. Aborting before open is a valid silent path
        // (see VoiceReplyStream playback loop), so this test must not race the consumer's open.
        assertTrue(sink.firstWriteEntered.await(5, TimeUnit.SECONDS))
        // Chunk 2 sits in the one-slot channel; chunk 3 is synthesizing or blocked in send.
        withTimeout(5_000) { h.thirdSynthesis.await() }
        val synthesizedBeforeStop = h.synthCalls.get()

        generation.incrementAndGet()
        h.stream.abort()
        sink.blockFirstWrite!!.countDown()

        withTimeout(5_000) { producer.join() }
        h.stream.awaitPlayback()
        assertEquals(synthesizedBeforeStop, h.synthCalls.get())
        val track = sink.tracks.single()
        assertTrue(track.discarded)
        assertEquals(1, track.writes.size)
    }

    @Test
    fun `stop while a chunk plays and the next is synthesizing discards the track and the late chunk`() = runBlocking {
        val generation = AtomicLong(0)
        val sink = FakeSink().apply { blockFirstWrite = CountDownLatch(1) }
        val h = harness(sink, FakeHooks(), generation)
        val nextEntered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        h.synthesizer = {
            if (h.synthCalls.get() == 2) {
                nextEntered.complete(Unit)
                gate.await()
            }
            h.synthCalls.get().toFloat()
        }

        val append = async(Dispatchers.Default) { h.stream.append(longReply, isFinal = true) }
        // Chunk 1 is playing (its write blocks); chunk 2 is inside synthesis.
        assertTrue(sink.firstWriteEntered.await(5, TimeUnit.SECONDS))
        withTimeout(5_000) { nextEntered.await() }
        generation.incrementAndGet()
        h.stream.abort()
        sink.blockFirstWrite!!.countDown()
        gate.complete(Unit)

        assertEquals(VoiceOutputResult.Spoken, withTimeout(5_000) { append.await() })
        h.stream.awaitPlayback()
        assertEquals(2, h.synthCalls.get())
        val track = sink.tracks.single()
        assertEquals(listOf(1f), track.writes)
        assertTrue(track.discarded)
        assertFalse(track.drained)
    }

    @Test
    fun `a failed append does not stop later appends from playing`() = runBlocking {
        val sink = FakeSink()
        val h = harness(sink)
        h.synthesizer = {
            if (it.contains("broken", ignoreCase = true)) throw IllegalStateException("bad symbol")
            h.synthCalls.get().toFloat()
        }

        assertEquals(VoiceOutputResult.Spoken, h.stream.append("First sentence plays.", isFinal = false))
        assertEquals(VoiceOutputResult.Spoken, h.stream.append("Broken sentence here.", isFinal = false))
        assertEquals(VoiceOutputResult.Spoken, h.stream.append("Third sentence plays.", isFinal = true))
        h.stream.awaitPlayback()

        val track = sink.tracks.single()
        assertEquals(2, track.writes.size)
        assertTrue(track.drained)
    }

    @Test
    fun `a failed chunk inside one append is skipped and the rest of that append plays`() = runBlocking {
        val sink = FakeSink()
        val h = harness(sink)
        h.synthesizer = {
            if (it.contains("Broken")) throw IllegalStateException("bad symbol")
            h.synthCalls.get().toFloat()
        }

        val result = h.stream.append(threeChunks, isFinal = true)
        h.stream.awaitPlayback()

        assertEquals(VoiceOutputResult.Spoken, result)
        val track = sink.tracks.single()
        assertEquals(listOf(1f, 3f), track.writes)
        assertTrue(track.drained)
    }

    @Test
    fun `a synthesis timeout ends the reply so later chunks are never synthesized`() = runBlocking {
        val sink = FakeSink()
        val h = harness(sink)
        h.synthesizer = {
            if (it.contains("Broken")) throw TimeoutException("Inflect native synthesis did not finish within 30000ms")
            h.synthCalls.get().toFloat()
        }

        val result = h.stream.append(threeChunks, isFinal = true)
        h.stream.awaitPlayback()

        // Chunk 1 plays; chunk 2 timed out and chunk 3 is never reached, so the stuck engine gets no second budget.
        assertEquals(VoiceOutputResult.Spoken, result)
        assertEquals(listOf(1f), sink.tracks.single().writes)
        assertEquals(2, h.synthCalls.get())
    }

    @Test
    fun `a phonemizer timeout ends the reply so later sentences are never phonemized`() = runBlocking {
        val sink = FakeSink()
        val h = harness(sink)
        var phonemizeCalls = 0
        h.phonemizer = {
            phonemizeCalls++
            if (it.contains("Broken")) throw TimeoutException("Inflect phonemizer did not finish within 30000ms")
            it
        }

        val result = h.stream.append(threeChunks, isFinal = true)
        h.stream.awaitPlayback()

        assertEquals(VoiceOutputResult.Spoken, result)
        assertEquals(listOf(1f), sink.tracks.single().writes)
        assertEquals(2, phonemizeCalls)
    }

    @Test
    fun `a phonemizer failure skips only its chunk and the rest of the append plays`() = runBlocking {
        val sink = FakeSink()
        val h = harness(sink)
        h.phonemizer = {
            if (it.contains("Broken")) throw IllegalStateException("phonemizer rejected")
            it
        }

        val result = h.stream.append(threeChunks, isFinal = true)
        h.stream.awaitPlayback()

        assertEquals(VoiceOutputResult.Spoken, result)
        assertEquals(listOf(1f, 2f), sink.tracks.single().writes)
    }

    @Test
    fun `a preparation failure stays silent until the final append reports it for the fallback`() = runBlocking {
        val sink = FakeSink()
        val h = harness(sink, unavailable = VoiceOutputResult.Unavailable("models missing"))

        assertEquals(VoiceOutputResult.Spoken, h.stream.append(longReply, isFinal = false))
        assertEquals(VoiceOutputResult.Unavailable("models missing"), h.stream.append("", isFinal = true))
        assertEquals(0, h.synthCalls.get())
        assertTrue(sink.tracks.isEmpty())
    }

    @Test
    fun `a write failure after audio started is reported as spoken so the fallback cannot repeat it`() =
        runBlocking {
            val sink = FakeSink().apply { failWriteAt = 2 }
            val h = harness(sink)

            val result = h.stream.append(longReply, isFinal = true)
            h.stream.awaitPlayback()

            assertEquals(VoiceOutputResult.Spoken, result)
            assertEquals(VoiceOutputResult.Spoken, h.stream.playbackResult())
            assertTrue(sink.tracks.single().discarded)
        }

    @Test
    fun `a failure before any audio is reported on the final append for the fallback`() = runBlocking {
        val sink = FakeSink()
        val hooks = FakeHooks()
        val h = harness(sink, hooks)
        h.synthesizer = { throw IllegalStateException("phonemizer empty") }

        assertEquals(VoiceOutputResult.Spoken, h.stream.append("Only sentence.", isFinal = false))
        val result = h.stream.append("", isFinal = true)

        assertTrue(result is VoiceOutputResult.Unavailable)
        assertTrue((result as VoiceOutputResult.Unavailable).message.startsWith("Inflect synthesis failed"))
        assertTrue(sink.tracks.isEmpty())
        assertTrue(hooks.starts.isEmpty())
    }

    @Test
    fun `caller cancel finishes queued audio, does not cut it, and synthesizes nothing more`() = runBlocking {
        val generation = AtomicLong(0)
        val sink = FakeSink().apply { blockFirstWrite = CountDownLatch(1) }
        val h = harness(sink, FakeHooks(), generation)

        // Chunk 3 is held in synthesis until the caller cancels. Held in send instead, it could still reach the channel:
        // a send that is cancelled while blocked can deliver its element (seen under load, #2490).
        h.synthesizer = {
            val index = h.synthCalls.get()
            if (index == 3) awaitCancellation()
            index.toFloat()
        }

        val producer = launch(Dispatchers.Default) { h.stream.append(longReply, isFinal = true) }
        withTimeout(5_000) { h.thirdSynthesis.await() }

        producer.cancel()
        h.stream.cancel()
        sink.blockFirstWrite!!.countDown()
        withTimeout(5_000) { producer.join() }
        h.stream.awaitPlayback()

        val track = sink.tracks.single()
        assertTrue(track.drained)
        assertFalse(track.discarded)
        assertEquals(listOf(1f, 2f), track.writes)
        assertEquals(3, h.synthCalls.get())
    }

    @Test
    fun `a track that fails to open reports Unavailable for the fallback and does not throw`() = runBlocking {
        val sink = FakeSink(openError = IllegalStateException("AudioTrack refused"))
        val hooks = FakeHooks()
        val h = harness(sink, hooks)

        val result = h.stream.append(longReply, isFinal = true)
        h.stream.awaitPlayback()
        assertEquals(
            VoiceOutputResult.Unavailable("Inflect playback failed: AudioTrack refused"),
            h.stream.playbackResult(),
        )

        assertEquals(VoiceOutputResult.Spoken, result)
        assertTrue(sink.tracks.isEmpty())
        assertEquals(listOf(h.myGeneration), hooks.starts)
        assertEquals(listOf(h.myGeneration), hooks.ends)
    }
}
