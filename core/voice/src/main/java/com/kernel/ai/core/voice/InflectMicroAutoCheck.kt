package com.kernel.ai.core.voice

import android.content.Context
import com.kernel.ai.core.voice.kokoro.KokoroChatModelState
import com.kernel.ai.core.voice.kokoro.KokoroCheckProgress
import com.kernel.ai.core.voice.kokoro.KokoroSpeedResult
import com.kernel.ai.core.voice.kokoro.KOKORO_CHECK_UNAVAILABLE_MESSAGE
import com.kernel.ai.core.voice.kokoro.KOKORO_SPEED_TEST_RUNS
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/** Outcome of the background Inflect check from setup (#2494), the counterpart of KokoroAutoCheckResult (#2173). */
sealed interface InflectAutoCheckResult {
    /** Inflect was selected on a pass. */
    data object Passed : InflectAutoCheckResult

    /** Too slow for Inflect; the voice stays on [stayingOn]. */
    data class TooSlow(val measured: KokoroSpeedResult.Measured, val stayingOn: String) : InflectAutoCheckResult

    /** Not enough free memory to load Inflect; the voice stays on [stayingOn]. */
    data class MemoryShort(val unavailable: KokoroSpeedResult.Unavailable, val stayingOn: String) : InflectAutoCheckResult

    /** The check could not run at all. */
    data class CannotRun(val unavailable: KokoroSpeedResult.Unavailable) : InflectAutoCheckResult

    fun message(): String = when (this) {
        is Passed -> "Inflect Micro is on. This phone speaks it smoothly."
        is TooSlow -> inflectTooSlowMessage(stayingOn)
        is MemoryShort -> "${inflectLowMemoryMessage()} Staying on $stayingOn."
        is CannotRun -> unavailable.message
    }
}

/** What an automatic run does with its measured result: whether to select Inflect, and which result to show. */
internal data class InflectAutoCheckDecision(val selectInflect: Boolean, val result: InflectAutoCheckResult?)

/**
 * Decides the automatic run's effect. A voice the user changed while the check ran stands: no selection, no result.
 * [measured] is null when a pass stored on this build was reused without measuring.
 */
internal fun decideInflectAutoCheck(
    engineAtStart: VoiceOutputEngine,
    engineNow: VoiceOutputEngine,
    measured: KokoroSpeedResult?,
): InflectAutoCheckDecision {
    if (engineNow != engineAtStart) return InflectAutoCheckDecision(selectInflect = false, result = null)
    val stayingOn = VoiceOutputCopy.title(engineAtStart)
    val result = when (measured) {
        null -> InflectAutoCheckResult.Passed
        is KokoroSpeedResult.Measured ->
            if (inflectCheckPasses(measured)) InflectAutoCheckResult.Passed
            else InflectAutoCheckResult.TooSlow(measured, stayingOn)
        is KokoroSpeedResult.Unavailable -> when {
            measured.memoryShort -> InflectAutoCheckResult.MemoryShort(measured, stayingOn)
            // Setup has no retry button, so a timeout or a busy voice names Settings instead (#2840).
            isInflectCheckTimeout(measured) ->
                InflectAutoCheckResult.CannotRun(measured.copy(message = INFLECT_SETUP_CHECK_TIMED_OUT_MESSAGE))
            else -> InflectAutoCheckResult.CannotRun(measured)
        }
    }
    return InflectAutoCheckDecision(selectInflect = result is InflectAutoCheckResult.Passed, result = result)
}

/**
 * The once-only check that runs after an Inflect pick in setup (#2494), the counterpart of KokoroAutoCheck (#2173). It
 * waits until the Inflect graphs and the chat model are ready, measures with the same speed and memory gate, and selects
 * Inflect on a pass. The pending flag is cleared after the run, so it never repeats.
 */
@Singleton
class InflectMicroAutoCheck @Inject constructor(
    private val voiceOutputPreferences: VoiceOutputPreferences,
    private val inflectController: InflectMicroVoiceOutputController,
    @ApplicationContext private val context: Context,
) {
    /**
     * Runs the measurement, so the wait below is bounded even when the work cannot be cancelled (#2840). App-lifetime,
     * so a stuck native call does not hold the caller. Internal so a test can drive it on a test dispatcher.
     */
    internal var workScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _progress = MutableStateFlow<KokoroCheckProgress?>(null)
    /** Progress of a running check, for the Settings card. */
    val progress: StateFlow<KokoroCheckProgress?> = _progress.asStateFlow()

    private val _result = MutableStateFlow<InflectAutoCheckResult?>(null)
    val result: StateFlow<InflectAutoCheckResult?> = _result.asStateFlow()

    /** Returns the pending result and clears it, so only the first screen that shows it gets it. */
    fun takeResult(): InflectAutoCheckResult? = _result.getAndUpdate { null }

    /** Starts waiting for the pending check; [loadChatModel] is called once the conditions hold. */
    fun start(
        scope: CoroutineScope,
        chatModelReady: Flow<Boolean>,
        graphsReady: Flow<Boolean>,
        inferenceIdle: Flow<Boolean>,
        loadChatModel: suspend () -> KokoroChatModelState,
    ) {
        scope.launch {
            combine(chatModelReady, graphsReady, voiceOutputPreferences.pendingInflectCheck) { chat, graphs, pending ->
                chat && graphs && pending
            }
                .distinctUntilChanged()
                .filter { it }
                .collect { runOnce(loadChatModel, inferenceIdle) }
        }
    }

    internal suspend fun runOnce(
        loadChatModel: suspend () -> KokoroChatModelState,
        inferenceIdle: Flow<Boolean>,
    ): InflectAutoCheckResult? {
        if (!voiceOutputPreferences.pendingInflectCheck.first()) return null
        val engineAtStart = voiceOutputPreferences.selectedEngine.first()
        val passKey = inflectSpeedCheckKey(context)
        // A pass stored on this build stands: no measurement, straight to Inflect (as Kokoro's cache does, #2174).
        val alreadyPassed = voiceOutputPreferences.inflectSpeedPass.first() == passKey
        val measured: KokoroSpeedResult? = if (alreadyPassed) null else boundedMeasurement(loadChatModel, inferenceIdle)
        when {
            measured == null -> Unit
            // A memory refusal (#2594) or a timeout (#2840) is no speed verdict: the stored pass is left as it is.
            isInflectMemoryRefusal(measured) || isInflectCheckTimeout(measured) -> Unit
            inflectCheckPasses(measured) -> voiceOutputPreferences.setInflectSpeedPass(passKey)
            else -> voiceOutputPreferences.setInflectSpeedPass(null)
        }
        val engineNow = voiceOutputPreferences.selectedEngine.first()
        val decision = decideInflectAutoCheck(engineAtStart, engineNow, measured)
        if (decision.selectInflect) {
            voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.InflectMicroExperimental)
        } else if (engineNow != VoiceOutputEngine.InflectMicroExperimental) {
            // Frees the runner the check loaded. An engine the user chose during the check keeps it loaded. Launched, so
            // a timed-out measurement that still holds the synthesis lock does not hold this run's result (#2840).
            workScope.launch { inflectController.unloadEngine() }
        }
        voiceOutputPreferences.setPendingInflectCheck(false)
        decision.result?.let { _result.value = it }
        return decision.result
    }

    /**
     * The lock, the chat model, the idle wait and the timed passes, bounded by [INFLECT_CHECK_TIMEOUT_MS] (#2840). A
     * timed-out run is abandoned, not cancelled: its load finishes in the background and a later check finds it warm.
     */
    private suspend fun boundedMeasurement(
        loadChatModel: suspend () -> KokoroChatModelState,
        inferenceIdle: Flow<Boolean>,
    ): KokoroSpeedResult {
        val abandoned = AtomicBoolean(false)
        val work = workScope.async {
            voiceSpeedCheckLock.withLock { measureWithProgress(loadChatModel, inferenceIdle, abandoned) }
        }
        return withTimeoutOrNull(INFLECT_CHECK_TIMEOUT_MS) { work.await() } ?: run {
            abandoned.set(true)
            Log.w(TAG, "Inflect auto check did not finish within ${INFLECT_CHECK_TIMEOUT_MS}ms; stage=$stage")
            _progress.value = null
            KokoroSpeedResult.Unavailable(INFLECT_SETUP_CHECK_TIMED_OUT_MESSAGE, timedOut = true)
        }
    }

    /** Where the run is now, for the timeout log (#2840). Written by the one run at a time. */
    @Volatile private var stage = "idle"

    private suspend fun measureWithProgress(
        loadChatModel: suspend () -> KokoroChatModelState,
        inferenceIdle: Flow<Boolean>,
        abandoned: AtomicBoolean,
    ): KokoroSpeedResult {
        stage = "lock acquired; loading chat model"
        Log.i(TAG, "Inflect auto check: lock acquired")
        return try {
            _progress.value = KokoroCheckProgress(0, KOKORO_SPEED_TEST_RUNS)
            when (loadChatModel()) {
                KokoroChatModelState.READY -> {
                    stage = "chat model ready; waiting for inference idle"
                    inferenceIdle.first { it }
                    // An abandoned run never measures: its result has no caller, and a load would only hold the runner.
                    if (abandoned.get()) return KokoroSpeedResult.Unavailable(INFLECT_SETUP_CHECK_TIMED_OUT_MESSAGE, timedOut = true)
                    stage = "chat model ready; measuring"
                    Log.i(TAG, "Inflect auto check: chat model ready; measuring")
                    inflectController.measureSpeed(
                        onRun = { run, runs -> if (!abandoned.get()) _progress.value = KokoroCheckProgress(run, runs) },
                        isAbandoned = { abandoned.get() },
                    )
                }
                KokoroChatModelState.NO_MODEL -> KokoroSpeedResult.Unavailable(INFLECT_NO_CHAT_MODEL_MESSAGE)
                KokoroChatModelState.FAILED -> KokoroSpeedResult.Unavailable(KOKORO_CHECK_UNAVAILABLE_MESSAGE)
            }
        } finally {
            if (!abandoned.get()) _progress.value = null
            // A run abandoned after its Inflect load started still holds the runner: free it here, unless Inflect is now selected.
            if (abandoned.get() && voiceOutputPreferences.selectedEngine.first() != VoiceOutputEngine.InflectMicroExperimental) {
                inflectController.unloadEngine()
            }
        }
    }

    private companion object {
        const val TAG = "KernelAI"
    }
}
