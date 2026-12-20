package com.kernel.ai.feature.settings

import android.content.Context
import android.util.Log
import com.kernel.ai.core.memory.usecase.ChatModelLoadResult
import com.kernel.ai.core.memory.usecase.ChatModelLoader
import com.kernel.ai.core.voice.INFLECT_CHECK_TIMEOUT_MS
import com.kernel.ai.core.voice.INFLECT_CHECK_TIMED_OUT_MESSAGE
import com.kernel.ai.core.voice.INFLECT_NO_CHAT_MODEL_MESSAGE
import com.kernel.ai.core.voice.InflectMicroVoiceOutputController
import com.kernel.ai.core.voice.PiperVoiceSetup
import com.kernel.ai.core.voice.VoiceOutputEngine
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.engineAfterInflectCheck
import com.kernel.ai.core.voice.inflectCheckPasses
import com.kernel.ai.core.voice.inflectSpeedCheckKey
import com.kernel.ai.core.voice.isInflectCheckTimeout
import com.kernel.ai.core.voice.isInflectMemoryRefusal
import com.kernel.ai.core.voice.kokoro.KOKORO_SPEED_TEST_RUNS
import com.kernel.ai.core.voice.kokoro.KokoroSpeedResult
import com.kernel.ai.core.voice.voiceSpeedCheckLock
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/** What every Voice screen shows for the Settings check (#2840, #2868). */
sealed interface InflectSettingsCheckStatus {
    data object Idle : InflectSettingsCheckStatus
    data class Running(val run: Int, val runs: Int) : InflectSettingsCheckStatus
    /** [INFLECT_CHECK_TIMEOUT_MS] has passed since the check started, whoever is watching. The check may still be stuck. */
    data object TimedOut : InflectSettingsCheckStatus
    /**
     * A check that finished with no screen waiting (#2868). A reopened card shows it once, then [InflectSettingsCheck.acknowledgeSettled]
     * clears it. [engineAfter] is the selected engine once it was settled; a card shows the result only while that still holds.
     */
    data class Settled(val result: KokoroSpeedResult, val engineAfter: VoiceOutputEngine) : InflectSettingsCheckStatus
}

/**
 * The Settings Inflect check (#2840), owned by the app rather than a screen. It runs on an app-lifetime scope, so leaving
 * the Voice screen does not cancel a load in progress. At most one check runs; a tap during a stall joins it. Progress,
 * the stage and the time limit are shared, so a reopened screen shows the running check or the timeout.
 *
 * A check that finishes after the user left (#2868) is not thrown away: its pass is stored and selects Inflect when the
 * engine is still the one the user had before the tap, and its result is published for a reopened card. The runner is
 * unloaded only when nothing waits on the check and Inflect is not the selected engine, read from preferences.
 */
@Singleton
class InflectSettingsCheck @Inject constructor(
    private val voiceOutputPreferences: VoiceOutputPreferences,
    private val chatModelLoader: ChatModelLoader,
    private val inflectController: InflectMicroVoiceOutputController,
    private val piperVoiceSetup: PiperVoiceSetup,
    @ApplicationContext private val context: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val lock = Any()
    /** The outcome the waiters hold: the check's result, or the timed-out result at the bound, whichever comes first (#2840). */
    private var inflight: CompletableDeferred<KokoroSpeedResult>? = null
    /** Callers that joined the check and have not yet applied its result (or given up). Guarded by [lock]. */
    private var waiters = 0

    private val _status = MutableStateFlow<InflectSettingsCheckStatus>(InflectSettingsCheckStatus.Idle)
    /** Shared by every screen: the time limit is kept here, so a screen opened during a stall sees the timeout too. */
    val status: StateFlow<InflectSettingsCheckStatus> = _status.asStateFlow()

    private val _stage = MutableStateFlow("idle")
    /** Where the running check is, for the timeout log. */
    val stage: StateFlow<String> = _stage.asStateFlow()

    /**
     * Starts the check, or joins the one running; the caller must call [leave] once it has applied the result or stopped.
     * [previous] is the engine selected before the tap: a pass selects Inflect only while it is still that engine.
     */
    fun join(previous: VoiceOutputEngine): Deferred<KokoroSpeedResult> = synchronized(lock) {
        waiters++
        val running = inflight?.takeIf { !it.isCompleted }
        if (running != null) {
            running
        } else {
            _status.value = InflectSettingsCheckStatus.Running(0, KOKORO_SPEED_TEST_RUNS)
            val outcome = CompletableDeferred<KokoroSpeedResult>()
            inflight = outcome
            val work = scope.async { runCheck(outcome) }
            // The bound is counted from the start, not from any screen's tap. At the bound the waiters get a timed-out
            // result whether or not the work can still finish: a native call cannot be cancelled, so the work is abandoned
            // and its late result is ignored (#2840). Nothing here waits on the work.
            val timer = scope.launch {
                delay(INFLECT_CHECK_TIMEOUT_MS)
                synchronized(lock) {
                    if (!outcome.isCompleted) {
                        Log.w(TAG, "Inflect check did not finish within ${INFLECT_CHECK_TIMEOUT_MS}ms; stage=${_stage.value}")
                        _status.value = InflectSettingsCheckStatus.TimedOut
                        outcome.complete(KokoroSpeedResult.Unavailable(INFLECT_CHECK_TIMED_OUT_MESSAGE, timedOut = true))
                    }
                }
            }
            work.invokeOnCompletion { failure ->
                timer.cancel()
                if (failure != null) Log.e(TAG, "Inflect check failed at stage=${_stage.value}", failure)
                outcome.complete(
                    if (failure == null) work.getCompleted() else KokoroSpeedResult.Unavailable(KOKORO_CHECK_UNAVAILABLE_MESSAGE),
                )
                // Settles and frees the runner here when nobody is still waiting for the result.
                val unused = synchronized(lock) { waiters == 0 }
                if (unused) scope.launch { settleAbandoned(outcome, previous); unloadIfUnused() }
            }
            outcome
        }
    }

    /**
     * The caller has applied the check's result ([applied]), or stopped waiting before it had one. When the check is done and
     * nothing waits, a result nobody applied is settled (#2868), and the runner is freed if Inflect is not selected.
     */
    fun leave(work: Deferred<KokoroSpeedResult>, previous: VoiceOutputEngine, applied: Boolean) {
        val unused = synchronized(lock) {
            waiters--
            waiters == 0 && work.isCompleted
        }
        if (unused) scope.launch {
            if (!applied) settleAbandoned(work, previous)
            unloadIfUnused()
        }
    }

    /**
     * A reopened card has shown [seen]; it is not shown again on the next visit. Compare-and-set: a newer [InflectSettingsCheckStatus.Settled]
     * that arrived before this acknowledgement is left in place.
     */
    fun acknowledgeSettled(seen: InflectSettingsCheckStatus.Settled) = synchronized(lock) {
        if (_status.value === seen) _status.value = InflectSettingsCheckStatus.Idle
    }

    /** The check itself: the shared lock, the chat model, then the timed passes. */
    private suspend fun runCheck(outcome: CompletableDeferred<KokoroSpeedResult>): KokoroSpeedResult = try {
        _stage.value = "waiting for check lock"
        voiceSpeedCheckLock.withLock {
            // Abandoned while queued or loading: the waiters already have the timed-out result, so nothing is measured.
            if (outcome.isCompleted) return@withLock KokoroSpeedResult.Unavailable(INFLECT_CHECK_TIMED_OUT_MESSAGE, timedOut = true)
            _stage.value = "loading chat model"
            Log.i(TAG, "Inflect check: lock acquired")
            when (val loadResult = chatModelLoader.ensureLoaded()) {
                ChatModelLoadResult.Loaded -> {
                    if (outcome.isCompleted) return@withLock KokoroSpeedResult.Unavailable(INFLECT_CHECK_TIMED_OUT_MESSAGE, timedOut = true)
                    _stage.value = "measuring"
                    Log.i(TAG, "Inflect check: chat model ready; measuring")
                    inflectController.measureSpeed(
                        onRun = { run, runs ->
                            // A timed-out check keeps its TimedOut status; only a running check reports progress.
                            _status.update { if (it is InflectSettingsCheckStatus.Running) InflectSettingsCheckStatus.Running(run, runs) else it }
                        },
                        // Past the bound no further chunk is synthesized, so the abandoned pass releases both locks (#2840).
                        isAbandoned = { outcome.isCompleted },
                    )
                }
                ChatModelLoadResult.NoModelDownloaded -> KokoroSpeedResult.Unavailable(INFLECT_NO_CHAT_MODEL_MESSAGE)
                is ChatModelLoadResult.Failed -> {
                    Log.w(TAG, "Inflect check: chat model failed to load", loadResult.cause)
                    KokoroSpeedResult.Unavailable(KOKORO_CHECK_UNAVAILABLE_MESSAGE)
                }
            }
        }
    } finally {
        // Only the check that is still current resets the card. An abandoned run that finishes after a retry has started
        // must not clear the retry's Checking or its stage (#2840).
        synchronized(lock) {
            if (inflight === outcome) {
                _stage.value = "done"
                // A timed-out status stays until the next check starts; the late result does not clear it.
                if (_status.value !is InflectSettingsCheckStatus.TimedOut) _status.value = InflectSettingsCheckStatus.Idle
            }
        }
    }

    /**
     * A check nobody waits for (#2868) applies what the applying screen would have: the pass is stored (or the stored pass
     * cleared), Inflect is selected when the engine is still [previous], and the result is published for a reopened card.
     * A memory refusal or a timeout is no speed verdict, so the stored pass stays. Skipped when the check was superseded.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun settleAbandoned(outcome: Deferred<KokoroSpeedResult>, previous: VoiceOutputEngine) {
        val result = runCatching { outcome.getCompleted() }.getOrNull() ?: return
        if (!isInflectMemoryRefusal(result) && !isInflectCheckTimeout(result)) {
            voiceOutputPreferences.setInflectSpeedPass(if (inflectCheckPasses(result)) inflectSpeedCheckKey(context) else null)
        }
        if (engineAfterInflectCheck(result, previous) == VoiceOutputEngine.InflectMicroExperimental &&
            voiceOutputPreferences.selectedEngine.first() == previous
        ) {
            voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.InflectMicroExperimental)
            piperVoiceSetup.onEngineChosen(VoiceOutputEngine.InflectMicroExperimental)
        }
        val engineAfter = voiceOutputPreferences.selectedEngine.first()
        synchronized(lock) {
            // A newer check may have started since; its status is not this result's to overwrite.
            if (inflight === outcome) _status.value = InflectSettingsCheckStatus.Settled(result, engineAfter)
        }
        Log.i(TAG, "Inflect check finished with no screen waiting; result settled")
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
