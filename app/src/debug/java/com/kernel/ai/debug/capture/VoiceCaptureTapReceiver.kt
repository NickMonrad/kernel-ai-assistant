package com.kernel.ai.debug.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.kernel.ai.core.voice.VoiceCaptureTap
import com.kernel.ai.core.voice.VoiceCaptureTapHolder
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStreamWriter

/**
 * Debug-only raw mic tap for #2167: records every chunk of each asr4all capture to `files/capture-2167/`.
 *
 * Off by default. Enable (explicit component, DUMP permission, adb shell only):
 *
 *     adb shell am broadcast -n ai.jandal.assistant.debug/com.kernel.ai.debug.capture.VoiceCaptureTapReceiver \
 *       --ez on true --ei postroll_ms 1000
 *
 * `postroll_ms` is clamped to 0..2000.
 *
 * Disable with `--ez on false`. Per capture: `s<session>.pcm` (16 kHz mono int16 LE, the raw mic audio) and
 * `s<session>.csv` (one row per chunk: sample offset in ms, speech, hint, armed, endpoint reason, post-roll flag).
 * Nothing is written while the tap is off, and the production path never installs it.
 */
class VoiceCaptureTapReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.component == null) {
            Log.w(TAG, "capture tap: explicit component required")
            return
        }
        val on = intent.getBooleanExtra(EXTRA_ON, false)
        if (!on) {
            VoiceCaptureTapHolder.tap = null
            Log.i(TAG, "capture tap off")
            return
        }
        val postRoll = intent.getIntExtra(EXTRA_POSTROLL_MS, 0).coerceIn(0, MAX_POSTROLL_MS) * 16
        val dir = File(context.applicationContext.filesDir, DIR).apply { mkdirs() }
        VoiceCaptureTapHolder.tap = FileTap(dir, postRoll)
        Log.i(TAG, "capture tap on postroll_samples=$postRoll")
    }

    private class FileTap(private val dir: File, override val postRollSamples: Int) : VoiceCaptureTap {
        private var pcm: FileOutputStream? = null
        private var csv: BufferedWriter? = null
        private var offsetSamples = 0L

        override fun onStart(sessionId: Long) {
            onEnd()
            offsetSamples = 0L
            // A full disk or a read-only dir must not crash the voice read loop: the capture just goes unrecorded.
            try {
                pcm = FileOutputStream(File(dir, "s$sessionId.pcm"))
                csv = BufferedWriter(OutputStreamWriter(FileOutputStream(File(dir, "s$sessionId.csv"))))
                csv?.write("offset_ms,n,speech,hint,armed,reason,postroll\n")
            } catch (e: IOException) {
                Log.w(TAG, "capture tap could not open session $sessionId: ${e.javaClass.simpleName}")
                onEnd()
            }
        }

        override fun onChunk(
            samples: ShortArray,
            n: Int,
            speech: Boolean,
            hint: Boolean,
            armed: Boolean,
            reason: String?,
            postRoll: Boolean,
        ) {
            val out = pcm ?: return
            try {
                val bytes = ByteArray(n * 2)
                for (i in 0 until n) {
                    bytes[2 * i] = (samples[i].toInt() and 0xff).toByte()
                    bytes[2 * i + 1] = (samples[i].toInt() shr 8).toByte()
                }
                out.write(bytes)
                csv?.write("${offsetSamples * 1000 / 16_000},$n,$speech,$hint,$armed,${reason ?: "-"},$postRoll\n")
                offsetSamples += n
            } catch (e: IOException) {
                // A failed write must not reach the voice read loop: stop recording this capture and keep it running.
                Log.w(TAG, "capture tap write failed: ${e.javaClass.simpleName}")
                onEnd()
            }
        }

        override fun onEnd() {
            try {
                pcm?.close()
                csv?.close()
            } catch (e: IOException) {
                Log.w(TAG, "capture tap close failed: ${e.javaClass.simpleName}")
            } finally {
                pcm = null
                csv = null
            }
        }
    }

    companion object {
        private const val TAG = "KernelAI"
        private const val DIR = "capture-2167"
        private const val EXTRA_ON = "on"
        private const val EXTRA_POSTROLL_MS = "postroll_ms"
        /** Post-roll delays the final decode by its length, so the debug tap caps it at 2 s. */
        private const val MAX_POSTROLL_MS = 2_000
    }
}
