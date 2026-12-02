package com.kernel.ai.debug.speech

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.kernel.ai.feature.chat.StreamedSpeechDebugSwitch

/**
 * Debug-only (#2265, N4): `enabled=false` turns streamed speech off, so a before/after run compares two conditions on
 * one build (`adb shell am broadcast -n <pkg>/...StreamedSpeechDebugReceiver --ez enabled false`). Explicit component
 * only; DUMP restricts senders to adb shell.
 */
class StreamedSpeechDebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        StreamedSpeechDebugSwitch.enabled = intent.getBooleanExtra("enabled", true)
        Log.i(TAG, "streamed speech debug switch enabled=${StreamedSpeechDebugSwitch.enabled}")
    }

    private companion object {
        const val TAG = "KernelAI"
    }
}
