package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2962: the AudioRecord buffer holds about 2 s so a ~500 ms verifier run loses no audio.
 *
 * AudioRecord itself cannot run on the JVM, so [FakeAudioRecordRing] models its FIFO: samples
 * wait in the buffer, the buffer drops samples when full, and a read returns what is waiting
 * (up to the count asked for). The loop under test is the real [readWakeFrame].
 */
class WakeWordAudioFramesTest {

    private val frame = FRAME_SAMPLES

    /** Expected value of global sample [index]; wraps so it stays a valid Short. */
    private fun expected(index: Int): Short = (index % 30_000).toShort()

    private class FakeAudioRecordRing(private val capacity: Int) {
        private val queue = ArrayDeque<Short>()
        var dropped = 0
            private set

        val lag: Int get() = queue.size

        /** Models the producer side: samples that do not fit are lost, as on overrun. */
        fun write(samples: ShortArray) {
            for (s in samples) {
                if (queue.size < capacity) queue.addLast(s) else dropped++
            }
        }

        /** Models AudioRecord.read(): copies what is waiting, never blocks in the test. */
        fun read(dst: ShortArray, offset: Int, count: Int): Int {
            val n = minOf(count, queue.size)
            for (i in 0 until n) dst[offset + i] = queue.removeFirst()
            return n
        }
    }

    private class RunResult(
        val dropped: Int,
        val framesOut: Int,
        val inOrder: Boolean,
        val lagAfterTick: IntArray,
    )

    /**
     * Producer writes one 80 ms frame per tick, in real time. The consumer reads every whole
     * frame waiting, except during [stallTicks] ticks from [stallFrom], when it is blocked
     * (a verifier run on the audio thread).
     */
    private fun simulate(capacitySamples: Int, ticks: Int, stallFrom: Int, stallTicks: Int): RunResult {
        val ring = FakeAudioRecordRing(capacitySamples)
        val out = ShortArray(frame)
        var produced = 0
        var framesOut = 0
        var inOrder = true
        val lags = IntArray(ticks)
        for (tick in 0 until ticks) {
            ring.write(ShortArray(frame) { expected(produced + it) })
            produced += frame
            val stalled = tick >= stallFrom && tick < stallFrom + stallTicks
            if (!stalled) {
                while (ring.lag >= frame) {
                    val ok = readWakeFrame(out, frame, isRunning = { true }, read = ring::read)
                    if (!ok) inOrder = false
                    for (j in 0 until frame) {
                        if (out[j] != expected(framesOut * frame + j)) inOrder = false
                    }
                    framesOut++
                }
            }
            lags[tick] = ring.lag
        }
        return RunResult(ring.dropped, framesOut, inOrder, lags)
    }

    @Test
    fun `two-second buffer loses no audio across a 560 ms verifier pause`() {
        val capacity = wakeAudioBufferBytes(0) / Short.SIZE_BYTES
        val result = simulate(capacitySamples = capacity, ticks = 60, stallFrom = 20, stallTicks = 7)

        assertEquals(0, result.dropped)
        assertEquals(60, result.framesOut)
        assertTrue(result.inOrder)
    }

    @Test
    fun `the old two-frame buffer drops the middle of the same pause`() {
        val oldCapacity = frame * Short.SIZE_BYTES * 2 / Short.SIZE_BYTES
        val result = simulate(capacitySamples = oldCapacity, ticks = 60, stallFrom = 20, stallTicks = 7)

        assertTrue(result.dropped > 0)
        assertTrue(result.framesOut < 60)
    }

    @Test
    fun `after a pause the read loop catches up with no growing lag`() {
        val capacity = wakeAudioBufferBytes(0) / Short.SIZE_BYTES
        val stallFrom = 20
        val stallTicks = 7
        val result = simulate(capacitySamples = capacity, ticks = 80, stallFrom = stallFrom, stallTicks = stallTicks)

        // While blocked, the backlog grows to about one frame per stalled tick.
        assertTrue(result.lagAfterTick[stallFrom + stallTicks - 1] >= stallTicks * frame - frame)
        // Once the consumer runs again, every later tick ends with less than one whole frame waiting.
        for (tick in (stallFrom + stallTicks) until 80) {
            assertTrue(result.lagAfterTick[tick] < frame, "lag grew at tick $tick")
        }
        assertTrue(result.inOrder)
    }

    @Test
    fun `frames arriving in a burst come back one whole frame per read, in order`() {
        val ring = FakeAudioRecordRing(capacity = frame * 8)
        ring.write(ShortArray(frame * 7) { expected(it) })
        val out = ShortArray(frame)
        var index = 0
        var frames = 0
        while (ring.lag >= frame) {
            assertTrue(readWakeFrame(out, frame, isRunning = { true }, read = ring::read))
            for (j in 0 until frame) {
                assertEquals(expected(index), out[j])
                index++
            }
            frames++
        }
        assertEquals(7, frames)
        assertEquals(0, ring.lag)
    }

    @Test
    fun `read error returns false and does not fill the frame`() {
        val out = ShortArray(frame)
        val ok = readWakeFrame(out, frame, isRunning = { true }, read = { _, _, _ -> -1 })
        assertFalse(ok)
    }

    @Test
    fun `stop during a partial frame returns false`() {
        val out = ShortArray(frame)
        var running = true
        val ok = readWakeFrame(out, frame, isRunning = { running }, read = { _, _, _ ->
            running = false
            100
        })
        assertFalse(ok)
    }

    @Test
    fun `buffer is two seconds of 16-bit mono audio, about 64 KB, or the platform minimum if larger`() {
        assertEquals(64_000, wakeAudioBufferBytes(5_120))
        assertEquals(64_000, wakeAudioBufferBytes(-2))
        assertEquals(100_000, wakeAudioBufferBytes(100_000))
        assertTrue(wakeAudioBufferBytes(0) <= 64 * 1024)
    }
}
