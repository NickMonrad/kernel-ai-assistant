package com.kernel.ai.core.voice.kokoro

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import com.kernel.ai.core.voice.VoiceOutputEngine
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputResult
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Loads the Kokoro engine in the background once the chat model is ready, and again whenever Kokoro becomes the active
 * voice or its voice changes, so the first Kokoro reply does not pay the engine load (S23U cold after launch: 2.6 s of
 * 4.45 s). Runs only while Kokoro is the selected engine and spoken responses are on, with memory headroom (a loaded
 * engine adds about 0.75 GB PSS, S23U round 4). Selecting another engine or turning spoken responses off releases the
 * loaded engine. A failed warm-up is logged; the reply path falls back as before.
 */
@Singleton
class KokoroBackgroundWarmUp @Inject constructor(
    private val voiceOutputPreferences: VoiceOutputPreferences,
    private val loadMarker: KokoroLoadMarker,
    private val kokoro: KokoroVoiceOutputController,
) {
    /** Waits for [chatModelReady], so the chat model's load is not competing with the Kokoro load, then follows settings. */
    fun start(scope: CoroutineScope, chatModelReady: Flow<Boolean>) {
        scope.launch {
            chatModelReady.first { ready -> ready }
            combine(
                voiceOutputPreferences.selectedEngine,
                voiceOutputPreferences.spokenResponsesEnabled,
                voiceOutputPreferences.selectedKokoroVoice,
            ) { engine, spokenEnabled, voice -> Request(engine, spokenEnabled, voice) }
                .distinctUntilChanged()
                .collect { request -> warmIfAllowed(request) }
        }
    }

    private suspend fun warmIfAllowed(request: Request) {
        if (request.engine != VoiceOutputEngine.KokoroExperimental) {
            kokoro.unloadEngine("warm-up-engine-not-kokoro")
            return
        }
        if (!request.spokenEnabled) {
            kokoro.unloadEngine("warm-up-spoken-off")
            Log.i(TAG, "kokoro background warm skipped: spoken responses off")
            return
        }
        if (loadMarker.unfinishedAtLaunch) {
            Log.w(TAG, "kokoro background warm skipped: previous native load did not finish")
            return
        }
        loadIfHeadroom(request.voice, "background")
    }

    /**
     * Turn-start re-warm (#2522): loads Kokoro while Gemma generates, so a later Speak finds the engine cached. Skipped
     * unless Kokoro is selected, spoken replies are on and the last native load finished. Returns at once when the
     * selected voice is already loaded. Uses the tiered background floor, and never emits the memory notice: a refusal
     * here is silent, and the reply's own gated load decides the fallback and the notice.
     */
    suspend fun warmForTurn() {
        val engine = voiceOutputPreferences.selectedEngine.first()
        val spokenEnabled = voiceOutputPreferences.spokenResponsesEnabled.first()
        val voice = voiceOutputPreferences.selectedKokoroVoice.first()
        if (engine != VoiceOutputEngine.KokoroExperimental || !spokenEnabled) return
        if (loadMarker.unfinishedAtLaunch) {
            Log.w(TAG, "kokoro turn warm skipped: previous native load did not finish")
            return
        }
        if (kokoro.isLoadedFor(voice)) return
        loadIfHeadroom(voice, "turn")
    }

    /**
     * Loads [voice] through the controller's memory-checked fallback warm-up (#2522): the check runs inside the engine
     * lock, and a cached or same-locale engine needs no headroom. Background loads never emit the notice.
     */
    private suspend fun loadIfHeadroom(voice: KokoroVoice, label: String) {
        val started = System.currentTimeMillis()
        val result = try {
            kokoro.warmUpIfHeadroom()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Log.e(TAG, "kokoro $label warm failed", error)
            return
        }
        if (result is VoiceOutputResult.Unavailable && result.message == KOKORO_LOW_MEMORY_MESSAGE) {
            Log.i(TAG, "kokoro $label warm skipped: low memory")
            return
        }
        Log.i(
            TAG,
            "kokoro $label warm voice=${voice.name} ok=${result == VoiceOutputResult.Spoken} " +
                "ms=${System.currentTimeMillis() - started}",
        )
    }

    private data class Request(
        val engine: VoiceOutputEngine,
        val spokenEnabled: Boolean,
        val voice: KokoroVoice,
    )

    private companion object {
        const val TAG = "VoiceTiming"
    }
}

/** Memory the Kokoro gate read, in bytes. [memAvailableBytes] is null when /proc/meminfo has no readable MemAvailable. */
data class KokoroMemorySnapshot(
    val lowMemory: Boolean,
    val memAvailableBytes: Long?,
    val availMemBytes: Long,
    /** ActivityManager's totalMem: picks the background warm-up floor (#2522). 0 when unknown. */
    val totalMemBytes: Long = 0L,
    /** `some avg10` from /proc/pressure/memory, logging only (#2522). Null when the file is missing or unreadable. */
    val psiSomeAvg10: Double? = null,
) {
    /** MemAvailable when readable (includes reclaimable cache), otherwise ActivityManager's availMem. */
    val decisionBytes: Long get() = memAvailableBytes ?: availMemBytes

    fun describe(thresholdBytes: Long): String =
        "MemAvailable=${mebibytes(memAvailableBytes)} availMem=${mebibytes(availMemBytes)} " +
            "threshold=${mebibytes(thresholdBytes)} lowMemory=$lowMemory"
}

private fun mebibytes(bytes: Long?): String =
    bytes?.let { "%.0f MiB".format(java.util.Locale.US, it / 1_048_576.0) } ?: "unavailable"

/** Reads the memory state that decides whether Kokoro may load (~0.75-0.95 GB engine). */
@Singleton
class KokoroWarmUpMemoryGate @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun snapshot(): KokoroMemorySnapshot {
        val info = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(info)
        return KokoroMemorySnapshot(
            lowMemory = info.lowMemory,
            memAvailableBytes = readMemAvailableBytes(),
            availMemBytes = info.availMem,
            totalMemBytes = info.totalMem,
            psiSomeAvg10 = readMemoryPressureSomeAvg10(),
        )
    }

    /** Background warm-up only: [minAvailableBytes] defaults to the tiered floor for this phone's total RAM. */
    fun hasHeadroom(minAvailableBytes: Long? = null): Boolean {
        val snapshot = snapshot()
        return kokoroHasHeadroom(snapshot, minAvailableBytes ?: kokoroWarmUpFloorBytes(snapshot.totalMemBytes))
    }

    private fun readMemAvailableBytes(): Long? = runCatching {
        java.io.File("/proc/meminfo").useLines { lines ->
            lines.firstOrNull { it.startsWith("MemAvailable:") }
                ?.split(Regex("\\s+"))?.getOrNull(1)?.toLongOrNull()?.times(1024L)
        }
    }.getOrNull()

    /** Reads `some avg10` from the PSI memory file. Logging only; any failure gives null (#2522). */
    private fun readMemoryPressureSomeAvg10(): Double? = runCatching {
        java.io.File("/proc/pressure/memory").useLines { lines ->
            lines.firstOrNull { it.startsWith("some ") }
                ?.split(' ')
                ?.firstOrNull { it.startsWith("avg10=") }
                ?.removePrefix("avg10=")
                ?.toDoubleOrNull()
        }
    }.getOrNull()
}

/** Phones with more RAM than this get the lower background warm-up floor (#2522). */
private const val KOKORO_WARM_UP_TIER_TOTAL_MEM_BYTES = 8L * 1024 * 1024 * 1024

/**
 * Background warm-up floor (#2522): [KOKORO_LOAD_MIN_AVAILABLE_BYTES] above 8 GiB of total RAM, 2 GiB at or below it.
 * Phones at 8 GiB or less (S21) keep the larger margin. Unprompted loads only; reply loads always use 1280 MiB.
 */
internal fun kokoroWarmUpFloorBytes(totalMemBytes: Long): Long =
    if (totalMemBytes > KOKORO_WARM_UP_TIER_TOTAL_MEM_BYTES) KOKORO_LOAD_MIN_AVAILABLE_BYTES else 2L * 1024 * 1024 * 1024

/** User-initiated check and reply-time load: measured load is ~0.95 GB, so 1.25 GiB leaves margin (#2170 Honor). */
internal const val KOKORO_LOAD_MIN_AVAILABLE_BYTES = 1_280L * 1024 * 1024

/** Shown only for a memory-short check; the card adds which voice stays selected. */
internal const val KOKORO_LOW_MEMORY_MESSAGE = "This phone doesn't have enough free memory for Kokoro right now."

/** Shown once per app process when a reply falls back to another voice for lack of memory (#2522). */
const val KOKORO_MEMORY_FALLBACK_MESSAGE = "Kokoro needed more free memory, so Jandal used a different voice for that reply."

/** Shown once a native call outlived its budget (#2257); Kokoro stays off until the app restarts. */
const val KOKORO_WEDGED_MESSAGE = "Kokoro stopped responding; it stays off until the app restarts."

/** Shown when another native load holds the ExecuTorch lock past its wait (#2327). Kokoro is not wedged; a later tap retries. */
internal const val KOKORO_LOAD_BUSY_MESSAGE = "Kokoro could not load while another speech model is loading. Try again in a moment."

internal fun kokoroHasHeadroom(snapshot: KokoroMemorySnapshot, minAvailableBytes: Long): Boolean =
    !snapshot.lowMemory && snapshot.decisionBytes >= minAvailableBytes
