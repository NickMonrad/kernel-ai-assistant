package com.kernel.ai.core.voice

/**
 * Length of the AudioRecord buffer for wake-word capture (#2962).
 *
 * The verifier runs on the audio thread for about 450-550 ms. A buffer of only two frames
 * (160 ms) overflowed during that run and dropped the middle of the wake phrase. Two seconds
 * covers a run with room to spare, and costs 64 KB.
 */
internal const val WAKE_WORD_AUDIO_BUFFER_SECONDS = 2

/**
 * Bytes to pass to the AudioRecord constructor: [WAKE_WORD_AUDIO_BUFFER_SECONDS] of 16-bit mono
 * audio, or the platform minimum when that is larger. A negative platform value (an error code
 * from getMinBufferSize) falls back to the two-second size.
 */
internal fun wakeAudioBufferBytes(platformMinBytes: Int): Int =
    maxOf(platformMinBytes, WAKE_WORD_AUDIO_BUFFER_SECONDS * WAKE_WORD_SAMPLE_RATE * Short.SIZE_BYTES)

/**
 * Fills [frame] with [frameSamples] samples, however many reads that takes, and returns true.
 *
 * [read] fills [frame] from an offset, for at most the count given, and returns how many samples
 * it read. Zero means none yet, so the loop spins. A negative value is an error: the function
 * returns false. The loop also stops, returning false, when [isRunning] becomes false first.
 *
 * Inline so the hot capture loop does not allocate per frame.
 */
internal inline fun readWakeFrame(
    frame: ShortArray,
    frameSamples: Int,
    isRunning: () -> Boolean,
    read: (ShortArray, Int, Int) -> Int,
): Boolean {
    var total = 0
    while (total < frameSamples && isRunning()) {
        val count = read(frame, total, frameSamples - total)
        if (count < 0) return false
        total += count
    }
    return total == frameSamples
}
