package com.kernel.ai.core.voice

/**
 * Debug-only capture tap (#2167): sees every raw mic chunk of an asr4all capture and the endpoint decision for it.
 *
 * Production never sets [VoiceCaptureTapHolder.tap], so the reader pays one null check per chunk and nothing else. The
 * debug source set installs a tap only on an explicit broadcast (`VoiceCaptureTapReceiver`), so it is off by default.
 * [postRollSamples] keeps the mic open for that many samples after the endpoint, without feeding the engine, so the
 * audio just after the cut can be inspected.
 */
interface VoiceCaptureTap {
    /**
     * Samples to keep reading after the endpoint, tapped but not decoded. 0 ends the capture at the endpoint.
     * Post-roll delays the final decode by its length, because the decode runs only after the post-roll chunks are read.
     * The debug receiver caps it at 2000 ms.
     */
    val postRollSamples: Int get() = 0

    /** A capture started (before the first chunk). */
    fun onStart(sessionId: Long)

    /**
     * One raw chunk, before the endpointer sees it. [reason] is the endpoint name when this chunk ended the capture,
     * [postRoll] is true for chunks read after the cut.
     */
    fun onChunk(
        samples: ShortArray,
        n: Int,
        speech: Boolean,
        hint: Boolean,
        armed: Boolean,
        reason: String?,
        postRoll: Boolean,
    )

    /** The capture's reader ended. */
    fun onEnd()
}

/** Holds the debug tap. Null in production. */
object VoiceCaptureTapHolder {
    @Volatile
    var tap: VoiceCaptureTap? = null
}
