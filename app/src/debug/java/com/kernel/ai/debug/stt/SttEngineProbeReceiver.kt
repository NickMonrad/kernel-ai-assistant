package com.kernel.ai.debug.stt

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.kernel.ai.core.voice.Asr4AllInstall
import com.kernel.ai.core.voice.VoiceInputEngine
import com.kernel.ai.core.voice.VoiceInputPreferences
import com.kernel.ai.core.voice.asr4all.Asr4AllSize
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Debug-only (#2285): selects the speech-to-text engine and asr4all size for a word-level measurement run.
 * `engine` = [VoiceInputEngine] name (e.g. Auto, AndroidNative, Asr4all); `size` = [Asr4AllSize] name (M or L).
 * Explicit component only; the manifest entry requires DUMP, so only adb shell can send it.
 *
 * A `size` is refused unless its model files are fully downloaded. The engine is not changed on refusal.
 * Selecting a size deletes the other shipped size's files (one asr4all size on disk, see Asr4allSizeSwitcher).
 * Each accepted request logs the previous and new values as `stt probe previous ... -> ...`, which the
 * capture driver reads back to restore the device.
 */
class SttEngineProbeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val engineName = intent.getStringExtra("engine")
        val sizeName = intent.getStringExtra("size")
        val engine = VoiceInputEngine.entries.firstOrNull { it.name == engineName } ?: run {
            Log.w(TAG, "stt probe refused: unknown engine=$engineName")
            return
        }
        val request = sizeRequest(sizeName) { Asr4AllInstall.isDownloaded(context, it) }
        if (request is SizeRequest.Refuse) {
            Log.w(TAG, "stt probe refused: ${request.reason}")
            return
        }
        val prefs = EntryPointAccessors.fromApplication(
            context.applicationContext,
            SttEngineProbeEntryPoint::class.java,
        ).voiceInputPreferences()
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val previousEngine = prefs.selectedEngine.first()
                val previousSize = prefs.asr4allSize.first()
                if (request is SizeRequest.Select) prefs.setAsr4allSize(request.size)
                prefs.setSelectedEngine(engine)
                val newSize = (request as? SizeRequest.Select)?.size ?: previousSize
                Log.i(
                    TAG,
                    "stt probe previous engine=${previousEngine.name} size=${previousSize.name} " +
                        "-> engine=${engine.name} size=${newSize.name}",
                )
            } finally {
                pendingResult.finish()
            }
        }
    }

    private companion object {
        const val TAG = "KernelAI"
    }
}

/** Outcome of a probe `size` extra: leave the size alone, select it, or refuse the whole request. */
internal sealed interface SizeRequest {
    data object Unchanged : SizeRequest
    data class Select(val size: Asr4AllSize) : SizeRequest
    data class Refuse(val reason: String) : SizeRequest
}

/**
 * Pure gate for the probe's `size` extra. [isDownloaded] must report a fully downloaded size, not
 * just a directory: a partial download would otherwise be selected and the switcher would sweep
 * the working size.
 */
internal fun sizeRequest(name: String?, isDownloaded: (Asr4AllSize) -> Boolean): SizeRequest {
    if (name == null) return SizeRequest.Unchanged
    val size = Asr4AllSize.entries.firstOrNull { it.name == name }
        ?: return SizeRequest.Refuse("unknown size=$name")
    if (size !in Asr4AllInstall.shippedSizes) return SizeRequest.Refuse("size=${size.name} is not shipped")
    return if (isDownloaded(size)) {
        SizeRequest.Select(size)
    } else {
        SizeRequest.Refuse("size=${size.name} is not fully downloaded; selecting it would sweep the active size")
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface SttEngineProbeEntryPoint {
    fun voiceInputPreferences(): VoiceInputPreferences
}
