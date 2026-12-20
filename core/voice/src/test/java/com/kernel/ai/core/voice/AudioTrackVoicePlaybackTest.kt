package com.kernel.ai.core.voice

import android.media.AudioTrack
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Drives [writeVoicePcm] against a fake AudioTrack (#2894): a paused track has no room, so a blocking write waits. */
class AudioTrackVoicePlaybackTest {

    @Test
    fun `stop during a write on a paused track returns at once and writes nothing more`() {
        val cancelled = AtomicBoolean(false)
        val writeCalls = AtomicInteger(0)
        val writesAfterCancel = AtomicInteger(0)
        // Held by the fake so a blocking write, the old behaviour, stays parked until the test releases it.
        val pausedRelease = CountDownLatch(1)
        val track = mockk<AudioTrack>(relaxed = true)
        every { track.write(any<FloatArray>(), any<Int>(), any<Int>(), any<Int>()) } answers {
            val call = writeCalls.incrementAndGet()
            val length = thirdArg<Int>()
            val mode = arg<Int>(3)
            if (call > 1 && cancelled.get()) writesAfterCancel.incrementAndGet()
            if (call == 1) {
                // The silence lands while the first write is in flight: the sink pauses and flushes the track.
                cancelled.set(true)
            }
            when (mode) {
                AudioTrack.WRITE_BLOCKING -> {
                    // A blocking write on a paused track waits for room that never comes.
                    pausedRelease.await(5, TimeUnit.SECONDS)
                    length
                }
                // A non-blocking write on a paused track accepts nothing.
                else -> 0
            }
        }

        val samples = FloatArray(AUDIO_CHUNK_FLOATS * 3) { 0.25f }
        val finished = CountDownLatch(1)
        val writer = Thread {
            writeVoicePcm(track, samples, gain = 0.5f) { !cancelled.get() }
            finished.countDown()
        }
        try {
            writer.start()
            val returnedPromptly = finished.await(1, TimeUnit.SECONDS)
            assertTrue(returnedPromptly, "writeVoicePcm must return once the track is silenced, not wait on the paused write")
            assertEquals(0, writesAfterCancel.get(), "no sample may be written after the stop")
            assertFalse(writer.isAlive)
        } finally {
            pausedRelease.countDown()
            writer.join(TimeUnit.SECONDS.toMillis(5))
        }
    }

    @Test
    fun `partial non-blocking writes still deliver every sample in order`() {
        val delivered = ArrayList<Float>()
        val track = mockk<AudioTrack>(relaxed = true)
        every { track.write(any<FloatArray>(), any<Int>(), any<Int>(), any<Int>()) } answers {
            val source = firstArg<FloatArray>()
            val offset = secondArg<Int>()
            // The track accepts at most 700 floats per call, so every chunk arrives in several writes.
            val accepted = minOf(thirdArg<Int>(), 700)
            for (index in offset until offset + accepted) delivered.add(source[index])
            accepted
        }

        val samples = FloatArray(AUDIO_CHUNK_FLOATS + 123) { index -> index.toFloat() }
        writeVoicePcm(track, samples, gain = 1.0f) { true }

        assertEquals(samples.toList(), delivered)
    }

    private companion object {
        const val AUDIO_CHUNK_FLOATS = 2048
    }
}
