package com.kernel.ai.debug.tts.kokoro

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.kernel.ai.core.voice.kokoro.KokoroVoiceOutputController
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * Debug-only (#2522, measurement): toggles [KokoroVoiceOutputController.debugBypassReplyMemoryGate] so a reply can
 * force a Kokoro load past the reply-time memory gate (KOKORO_LOAD_MIN_AVAILABLE_BYTES). The threshold itself is unchanged.
 *
 * Extra: `enabled` = boolean, default true. Send `false` to restore the gate. Explicit component only; the manifest
 * entry requires DUMP (adb shell).
 *
 *   adb -s <serial> shell am broadcast -n ai.jandal.assistant.debug/com.kernel.ai.debug.tts.kokoro.KokoroReplyGateBypassReceiver --ez enabled true
 */
class KokoroReplyGateBypassReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val enabled = intent.getBooleanExtra(EXTRA_ENABLED, true)
        val controller = EntryPointAccessors.fromApplication(
            context.applicationContext,
            KokoroReplyGateBypassEntryPoint::class.java,
        ).kokoroVoiceOutputController()
        controller.debugBypassReplyMemoryGate = enabled
        Log.i(TAG, "kokoro reply gate bypass enabled=$enabled")
    }

    private companion object {
        const val TAG = "KernelAI"
        const val EXTRA_ENABLED = "enabled"
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface KokoroReplyGateBypassEntryPoint {
    fun kokoroVoiceOutputController(): KokoroVoiceOutputController
}
