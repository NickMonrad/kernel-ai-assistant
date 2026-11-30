package com.kernel.ai.core.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.res.AssetManager
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Per-chunk speech decision for the asr4all reader. Stateful: [reset] runs when a capture opens, so one
 * utterance's recurrent state never carries into the next.
 */
internal fun interface SpeechDetector {
    /** True when the first [n] samples of [pcm] (16 kHz mono) contain speech. */
    fun isSpeech(pcm: ShortArray, n: Int): Boolean

    fun reset() {}
}

/**
 * Silero VAD v6.3, 16 kHz branch (upstream snakers4/silero-vad, MIT; see `docs/VOICE_MODEL_ATTRIBUTION.md`), run on
 * onnxruntime. Each call takes a 576-sample window: the previous window's last [CONTEXT] samples, then the new
 * 512-sample frame (32 ms). Recurrent state `state` is [2, 1, 128].
 *
 * Hysteresis: a frame enters speech at [START_THRESHOLD] and leaves it only below [END_THRESHOLD], so a dip inside
 * a word does not split the utterance. A chunk is speech when any frame completing inside it is in speech.
 */
internal class SileroVad private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
) : SpeechDetector {
    private val window = FloatArray(WINDOW) // [context | frame]
    private var filled = 0
    private val state = FloatArray(STATE_SIZE)
    private var inSpeech = false

    override fun reset() {
        filled = 0
        window.fill(0f)
        state.fill(0f)
        inSpeech = false
    }

    override fun isSpeech(pcm: ShortArray, n: Int): Boolean {
        var speech = false
        for (i in 0 until n) {
            window[CONTEXT + filled++] = pcm[i] / 32768f
            if (filled == FRAME) {
                filled = 0
                val p = probability()
                inSpeech = if (inSpeech) p >= END_THRESHOLD else p >= START_THRESHOLD
                if (inSpeech) speech = true
            }
        }
        return speech
    }

    private fun probability(): Float {
        OnnxTensor.createTensor(env, FloatBuffer.wrap(window), longArrayOf(1, WINDOW.toLong())).use { x ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(state), STATE_SHAPE).use { st ->
                OnnxTensor.createTensor(env, LongBuffer.wrap(SAMPLE_RATE), longArrayOf()).use { sr ->
                    session.run(mapOf("input" to x, "state" to st, "sr" to sr)).use { out ->
                        val prob = (out.get("output").get() as OnnxTensor).floatBuffer.get(0)
                        (out.get("stateN").get() as OnnxTensor).floatBuffer.get(state)
                        // The next window's context is this window's last CONTEXT samples.
                        window.copyInto(window, 0, WINDOW - CONTEXT, WINDOW)
                        return prob
                    }
                }
            }
        }
    }

    companion object {
        const val FRAME = 512
        const val START_THRESHOLD = 0.3f
        const val END_THRESHOLD = 0.1f
        private const val CONTEXT = 64
        private const val WINDOW = CONTEXT + FRAME
        private const val STATE_SIZE = 2 * 128
        private val STATE_SHAPE = longArrayOf(2, 1, 128)
        private val SAMPLE_RATE = longArrayOf(16_000L)
        private const val MODEL_ASSET = "silero_vad.onnx"

        fun load(assets: AssetManager): SileroVad = fromBytes(assets.open(MODEL_ASSET).use { it.readBytes() })

        fun fromBytes(model: ByteArray): SileroVad {
            val env = OrtEnvironment.getEnvironment()
            // One intra-op thread: the recogniser runs on the same cores, and ONNX Runtime's default pool spins.
            val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(1) }
            return options.use { SileroVad(env, env.createSession(model, it)) }
        }
    }
}
