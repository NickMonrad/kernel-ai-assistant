package com.kernel.ai.feature.settings

import android.util.Log
import com.kernel.ai.core.memory.usecase.ChatModelLoadResult
import com.kernel.ai.core.memory.usecase.ChatModelLoader
import com.kernel.ai.core.voice.INFLECT_NO_CHAT_MODEL_MESSAGE
import com.kernel.ai.core.voice.InflectMicroVoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputEngine
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.kokoro.KOKORO_SPEED_TEST_RUNS
import com.kernel.ai.core.voice.kokoro.KokoroSpeedResult
import com.kernel.ai.core.voice.INFLECT_CHECK_TIMEOUT_MS
import com.kernel.ai.core.voice.voiceSpeedCheckLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/** What every Voice screen shows for the Settings check (#2840). */
sealed interface InflectSettingsCheckStatus {
    data object Idle : InflectSettingsCheckStatus
    data class Running(val run: Int, val runs: Int) : InflectSettingsCheckStatus
    /** [INFLECT_CHECK_TIMEOUT_MS] has passed since the check started, whoever is watching. The check may still be stuck. */
    data object TimedOut : InflectSettingsCheckStatus
}

/**
 * The Settings Inflect check (#2840), owned by the app rather than a screen. It runs on an app-lifetime scope, so leaving
 * the Voice screen does not cancel a load in progress. At most one check runs; a tap during a stall joins it. Progress and
 * the current stage are observable, so a reopened screen shows the running check and the timeout log names the stage.
 * The runner is unloaded only when nothing waits on the check and Inflect is not the selected engine, read from
 * preferences, so no screen's state is needed to decide.
 */
@Singleton
class InflectSettingsCheck @Inject constructor(
    private val voiceOutputPreferences: VoiceOutputPreferences,
    private val chatModelLoader: ChatModelLoader,
    private val inflectController: InflectMicroVoiceOutputController,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val lock = Any()
    private var inflight: Deferred<KokoroSpeedResult>? = null
    /** Callers that joined the check and have not yet applied its result (or given up). Guarded by [lock]. */
    private var waiters = 0

    private val _status = MutableStateFlow<InflectSettingsCheckStatus>(InflectSettingsCheckStatus.Idle)
    /** Shared by every screen: the time limit is kept here, so a screen opened during a stall sees the timeout too. */
    val status: StateFlow<InflectSettingsCheckStatus> = _status.asStateFlow()

    private val _stage = MutableStateFlow("idle")
    /** Where the running check is, for the timeout log. */
    val stage: StateFlow<String> = _stage.asStateFlow()

    /** Starts the check, or joins the one running; the caller must call [leave] once it has applied the result or stopped. */
    fun join(): Deferred<KokoroSpeedResult> = synchronized(lock) {
        waiters++
        val running = inflight?.takeIf { it.isActive }
        if (running != null) {
            running
        } else {
            _status.value = InflectSettingsCheckStatus.Running(0, KOKORO_SPEED_TEST_RUNS)
            val work = scope.async { runCheck() }
            inflight = work
            // The bound is counted from the start, not from any screen's tap, so a stuck check reads as timed out everywhere.
            val timer = scope.launch {
                delay(INFLECT_CHECK_TIMEOUT_MS)
                synchronized(lock) {
                    if (!work.isCompleted) _status.value = InflectSettingsCheckStatus.TimedOut
                }
            }
            work.invokeOnCompletion {
                timer.cancel()
                // Frees the runner here when nobody is still waiting for the result.
                val unused = synchronized(lock) { waiters == 0 }
                if (unused) scope.launch { unloadIfUnused() }
            }
            work
        }
    }

    /** The caller has applied the result, or stopped waiting. Frees the runner if the check is done and nothing waits. */
    fun leave(work: Deferred<KokoroSpeedResult>) {
        val unused = synchronized(lock) {
            waiters--
            waiters == 0 && work.isCompleted
        }
        if (unused) scope.launch { unloadIfUnused() }
    }

    /** The check itself: the shared lock, the chat model, then the timed passes. */
    private suspend fun runCheck(): KokoroSpeedResult = try {
        _stage.value = "waiting for check lock"
        voiceSpeedCheckLock.withLock {
            _stage.value = "loading chat model"
            Log.i(TAG, "Inflect check: lock acquired")
            when (val loadResult = chatModelLoader.ensureLoaded()) {
                ChatModelLoadResult.Loaded -> {
                    _stage.value = "measuring"
                    Log.i(TAG, "Inflect check: chat model ready; measuring")
                    inflectController.measureSpeed { run, runs ->
                        // A timed-out check keeps its TimedOut status; only a running check reports progress.
                        _status.update { if (it is InflectSettingsCheckStatus.Running) InflectSettingsCheckStatus.Running(run, runs) else it }
                    }
                }
                ChatModelLoadResult.NoModelDownloaded -> KokoroSpeedResult.Unavailable(INFLECT_NO_CHAT_MODEL_MESSAGE)
                is ChatModelLoadResult.Failed -> {
                    Log.w(TAG, "Inflect check: chat model failed to load", loadResult.cause)
                    KokoroSpeedResult.Unavailable(KOKORO_CHECK_UNAVAILABLE_MESSAGE)
                }
            }
        }
    } finally {
        _stage.value = "done"
        _status.value = InflectSettingsCheckStatus.Idle
    }

    private suspend fun unloadIfUnused() {
        if (voiceOutputPreferences.selectedEngine.first() != VoiceOutputEngine.InflectMicroExperimental) {
            inflectController.unloadEngine()
        }
    }

    private companion object {
        const val TAG = "KernelAI"
    }
}
