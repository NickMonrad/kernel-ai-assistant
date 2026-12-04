package com.kernel.ai.debug.stt

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.kernel.ai.core.voice.VoiceInputEngine
import com.kernel.ai.core.voice.VoiceInputPreferences
import com.kernel.ai.core.voice.asr4all.Asr4AllSize
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Debug-only (#2285): selects the speech-to-text engine and asr4all size for a word-level measurement run.
 * `engine` = [VoiceInputEngine] name (e.g. Auto, AndroidNative, Asr4all); `size` = [Asr4AllSize] name (S, M, L).
 * Explicit component only; the manifest entry requires DUMP, so only adb shell can send it.
 */
class SttEngineProbeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val engineName = intent.getStringExtra("engine")
        val sizeName = intent.getStringExtra("size")
        val engine = VoiceInputEngine.entries.firstOrNull { it.name == engineName } ?: run {
            Log.w(TAG, "stt probe: unknown engine=$engineName")
            return
        }
        val prefs = EntryPointAccessors.fromApplication(
            context.applicationContext,
            SttEngineProbeEntryPoint::class.java,
        ).voiceInputPreferences()
        CoroutineScope(Dispatchers.IO).launch {
            sizeName?.let { name -> Asr4AllSize.entries.firstOrNull { it.name == name }?.let { prefs.setAsr4allSize(it) } }
            prefs.setSelectedEngine(engine)
            Log.i(TAG, "stt probe engine=${engine.name} size=$sizeName")
        }
    }

    private companion object {
        const val TAG = "KernelAI"
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface SttEngineProbeEntryPoint {
    fun voiceInputPreferences(): VoiceInputPreferences
}
