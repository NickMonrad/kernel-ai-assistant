package com.kernel.ai

import android.os.SystemClock
import android.util.Log
import com.kernel.ai.assistant.JandalActivityVisibility
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.InferenceGenerationService
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.voice.SpeechStopCoordinator
import com.kernel.ai.core.voice.WakeOverlayChannel
import com.kernel.ai.core.voice.WakeOverlayState
import com.kernel.ai.core.voice.WakeWordHandoff
import com.kernel.ai.core.voice.voiceSpeedCheckLock
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * #2674: how long the app must stay backgrounded before the LOW_POWER release fires.
 *
 * Owner decision, 17 Dec 2026: 10 s (ADR 0024). A reload costs about 4.5 s, and warm turns reuse no KV
 * cache today (#2691), so 10 s avoids reloads on quick app switches without long stretches over the
 * 1 GB background limit. Revisit if #2691 is fixed.
 */
internal const val LOW_POWER_BACKGROUND_RELEASE_DELAY_MS = 10_000L

/**
 * #3264: how long the app must stay backgrounded before the release fires on MID_RANGE and FLAGSHIP phones.
 *
 * Owner decision, 26 Dec 2026 (#3264): 60 s. A longer delay keeps 2 to 6 GB from other apps for longer; a shorter one
 * makes more returns wait for a reload (about 19 to 25 s for E-4B on the S23U). Below EPISODIC_SWEEP_IDLE_MS (20 s) the
 * background episodic sweep would never find the engine loaded.
 */
internal const val BACKGROUND_RELEASE_DELAY_MS = 60_000L

/**
 * #2674: recheck cadence while a release is blocked by an active turn, speech or voice handoff, and the
 * retry cadence when a release call leaves the engine ready (for example, the generation mutex was held).
 */
internal const val BACKGROUND_RELEASE_RECHECK_MS = 1_000L

/**
 * #3264: with the screen off the release starts this much earlier. On the S23U, Samsung's own freezer stopped the app 55 to
 * 65 s after the screen went off, just as the 60 s release began to close the engine (up to 5.4 s), and the memory stayed held.
 */
internal const val BACKGROUND_RELEASE_SCREEN_OFF_LEAD_MS = 10_000L

/**
 * #3264: first alarm while the engine closes. A close that a freeze stopped halfway goes on when the alarm thaws the process.
 * Each further wait doubles, up to [BACKGROUND_RELEASE_DELAY_MS], for at most [BACKGROUND_RELEASE_CLOSE_ALARMS] alarms.
 */
internal const val BACKGROUND_RELEASE_CLOSE_RECHECK_MS = 10_000L
internal const val BACKGROUND_RELEASE_CLOSE_ALARMS = 10

/** #3264: longest time one alarm keeps the process thawed for the teardown (about 3 s on the S21) or for running work. */
internal const val BACKGROUND_RELEASE_ALARM_HOLD_MS = 8_000L

/**
 * Tier-dependent background release delay. LOW_POWER phones (the 4 GB tier) have a 1 GB background limit, so they get
 * the prompt delay (#2674). The other tiers waited for TRIM_MEMORY_BACKGROUND until #3264, but on the S23U it did not
 * arrive within 10 minutes.
 */
internal fun backgroundReleaseDelayMs(tier: HardwareTier): Long =
    if (tier == HardwareTier.LOW_POWER) LOW_POWER_BACKGROUND_RELEASE_DELAY_MS else BACKGROUND_RELEASE_DELAY_MS

/**
 * #2674: true while a background release must wait: a reply is still generating or speaking, a voice turn is
 * pending ([isVoiceTurnPending]), or a voice speed check measures beside the loaded model (#3264).
 */
internal fun backgroundReleaseBlocked(
    isGenerating: Boolean,
    isSpeaking: Boolean,
    voiceTurnPending: Boolean,
    speedCheckRunning: Boolean = false,
): Boolean = isGenerating || isSpeaking || voiceTurnPending || speedCheckRunning

/**
 * True while an accepted turn holds the generation service, a "Hey Jandal" question is being captured, or its transcript
 * waits for a tap (#3264). A capture with the app closed shows no activity at first, so [JandalActivityVisibility] misses it.
 */
private fun isVoiceTurnPending(): Boolean = InferenceGenerationService.isVoiceHandoffPending() ||
    WakeOverlayChannel.state.value is WakeOverlayState.Active ||
    WakeWordHandoff.heldTranscript != null

/** What the coordinator does with the engine now. CLOSING: released, but its native close has not returned yet. */
private enum class ReleaseState { INACTIVE, BUSY, RELEASABLE, CLOSING }

/**
 * Releases the inference engine once the app has stayed in the background with the engine ready and idle for
 * [backgroundReleaseDelayMs]: LOW_POWER since #2674, every tier since #3264. TRIM_MEMORY_BACKGROUND can take a minute
 * or never arrive. "Background" means no Jandal activity is started, so a screen that turns off counts too.
 *
 * The decision is a function of the current state, not of the foreground change alone: a release
 * fires whenever the app is backgrounded, the engine is ready, and nothing is generating, speaking or
 * handing off a voice turn, held for the delay. An engine that comes back up while still backgrounded
 * is released again after the same delay.
 *
 * The release reuses [InferenceEngine.releaseForMemoryPressure]: teardown runs on LlmDispatcher, the
 * call is a no-op while the engine is initialising or not ready, and it skips while the generation
 * mutex is held, so it never races [InferenceEngine.initialize] (serialised behind initializationMutex).
 * The engine reloads lazily on the next use via the existing eviction path.
 *
 * Any change to the inputs restarts the wait (collectLatest), so returning to the foreground or starting
 * a turn cancels a pending release. The live values are re-read after the delay and immediately before
 * the release call, because a foreground return racing that step has no suspension point to cancel at.
 *
 * Every wait runs on a coroutine timer and on [BackgroundReleaseAlarm], whichever ends first (#3264). The timer is exact
 * but stands still while Android has the cached process frozen; the alarm thaws it. The alarm is also set while work
 * blocks the release, so work that was frozen midway continues and the engine is not kept for good. It stays set until the
 * native close has returned, because a freeze can also stop the close halfway.
 */
@Singleton
class BackgroundEngineReleaseCoordinator @Inject constructor(
    private val hardwareProfileDetector: HardwareProfileDetector,
    private val inferenceEngine: InferenceEngine,
    private val speechStopCoordinator: SpeechStopCoordinator,
    private val releaseAlarm: BackgroundReleaseAlarm,
) {
    /** Test seam: production wires the global activity-visibility flow. */
    internal var foreground: StateFlow<Boolean> = JandalActivityVisibility.foreground

    /** Test seam: production wires a process-lifetime scope. */
    internal var scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Test seam: a clock that keeps counting while the CPU sleeps. */
    internal var elapsedRealtime: () -> Long = SystemClock::elapsedRealtime

    /**
     * Set by the app while a batch of the summary catch-up runs (#3069). Its generation is no user activity (#2499) and does
     * not start the delay again (#3264).
     */
    val catchUpRunning = MutableStateFlow(false)

    /** True from the moment the release falls due: the catch-up finishes the summary it is on and starts no other (#3264). */
    @Volatile
    var isReleaseDue = false
        private set

    private val started = AtomicBoolean(false)
    private val alarmFired = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    fun start() {
        // L4 (#2674): idempotent, so a second call cannot start a second collector.
        if (!started.compareAndSet(false, true)) return
        releaseAlarm.register(scope, ::onAlarm)
        scope.launch {
            val tier = hardwareProfileDetector.profile.tier
            val delayMs = backgroundReleaseDelayMs(tier)
            // #2692: a multi-call job (a meal plan) holds the engine between its calls; the hold is a state input,
            // so the release waits while it is held and is re-armed with the delay when the job ends.
            combine(
                listOf(
                    foreground,
                    inferenceEngine.isReady,
                    inferenceEngine.activeBackend,
                    inferenceEngine.isGenerating,
                    speechStopCoordinator.isSpeaking,
                    inferenceEngine.isHeld,
                    catchUpRunning,
                    blockerTicks(),
                ),
            ) { releaseState() }
                .distinctUntilChanged()
                .collectLatest { state ->
                    isReleaseDue = false
                    // Cancelled here only, not when one wait replaces another: the process must never sit without an alarm
                    // between the release and the end of the close.
                    if (state == ReleaseState.INACTIVE) {
                        releaseAlarm.cancel()
                        return@collectLatest
                    }
                    if (state == ReleaseState.CLOSING) {
                        awaitClose()
                        return@collectLatest
                    }
                    var waitMs = delayMs
                    while (true) {
                        waitOrAlarm(waitMs)
                        waitMs = delayMs
                        if (state == ReleaseState.RELEASABLE) {
                            isReleaseDue = true
                            awaitCatchUpStop()
                        }
                        // While BUSY this only keeps the alarm set: the end of the work changes the state and starts
                        // the full delay. Otherwise re-read the live state: nothing suspends between the check and
                        // the release. A blocker too short for the poll to see just costs another full delay.
                        if (state == ReleaseState.RELEASABLE && releaseState() == ReleaseState.RELEASABLE) {
                            Log.i(TAG, "Background: releasing inference engine, tier=$tier delayMs=$delayMs (#2674, #3264)")
                            releaseAlarm.schedule(BACKGROUND_RELEASE_CLOSE_RECHECK_MS)
                            inferenceEngine.releaseForMemoryPressure()
                            // MED-1 (#2674): the call is skipped while the generation mutex is held and leaves the
                            // engine ready. The state did not change, so nothing emits again: retry soon.
                            if (inferenceEngine.isReady.value) waitMs = BACKGROUND_RELEASE_RECHECK_MS
                        }
                    }
                }
        }
    }

    /**
     * Keeps an alarm set while the released engine closes. The end of the close, or the user coming back, changes the state
     * and ends this. A close that never returns stops costing alarms after [BACKGROUND_RELEASE_CLOSE_ALARMS].
     */
    private suspend fun awaitClose() {
        var waitMs = BACKGROUND_RELEASE_CLOSE_RECHECK_MS
        repeat(BACKGROUND_RELEASE_CLOSE_ALARMS) {
            waitOrAlarm(waitMs)
            waitMs = (waitMs * 2).coerceAtMost(BACKGROUND_RELEASE_DELAY_MS)
        }
        Log.w(TAG, "Background: the released engine has not closed (#3264)")
    }

    /**
     * Waits for the summary the catch-up is on (#3264). It is not cut off: a long chat would then never get one, and each
     * catch-up would start with it again. The alarm lets a summary go on that a freeze stopped halfway.
     */
    private suspend fun awaitCatchUpStop() {
        while (catchUpRunning.value) {
            releaseAlarm.schedule(BACKGROUND_RELEASE_CLOSE_RECHECK_MS)
            withTimeoutOrNull(BACKGROUND_RELEASE_CLOSE_RECHECK_MS) { catchUpRunning.first { !it } }
        }
    }

    /**
     * Waits [ms], by the coroutine timer or by the alarm if the process was frozen or the CPU slept meanwhile (#3264).
     * The long delay ends [BACKGROUND_RELEASE_SCREEN_OFF_LEAD_MS] early if the screen is off then.
     */
    private suspend fun waitOrAlarm(ms: Long) {
        val deadline = elapsedRealtime() + ms
        releaseAlarm.schedule(ms)
        val leadMs = if (ms >= BACKGROUND_RELEASE_DELAY_MS) BACKGROUND_RELEASE_SCREEN_OFF_LEAD_MS else 0L
        if (leadMs > 0L && (alarmWithin(ms - leadMs, deadline) || releaseAlarm.isScreenOff())) return
        alarmWithin(if (leadMs > 0L) leadMs else ms, deadline)
    }

    /** True when the alarm came within [ms]. An alarm set for an earlier wait can still arrive; it must not shorten this one. */
    private suspend fun alarmWithin(ms: Long, deadline: Long): Boolean =
        withTimeoutOrNull(ms) { alarmFired.first { elapsedRealtime() >= deadline } } != null

    /** Wakes the current wait, then keeps the process thawed until the engine is closed, the user is back, or the cap. */
    internal suspend fun onAlarm() {
        alarmFired.tryEmit(Unit)
        withTimeoutOrNull(BACKGROUND_RELEASE_ALARM_HOLD_MS) {
            // activeBackend turns null only after the native close, unlike isReady.
            combine(foreground, inferenceEngine.activeBackend) { visible, backend -> visible || backend == null }.first { it }
        }
    }

    /**
     * RELEASABLE when the app is backgrounded, the engine is ready, and nothing uses it: no turn, speech or voice turn,
     * no speed check (#3264), and no multi-call job that holds it (#2692). The summary catch-up does not count as use.
     * A model load is INACTIVE: not ready, no backend.
     * CLOSING ends when activeBackend turns null, which is only after the native close, unlike isReady.
     */
    private fun releaseState(): ReleaseState = when {
        foreground.value -> ReleaseState.INACTIVE
        !inferenceEngine.isReady.value ->
            if (inferenceEngine.activeBackend.value != null) ReleaseState.CLOSING else ReleaseState.INACTIVE
        inferenceEngine.isHeld.value || backgroundReleaseBlocked(
            isGenerating = inferenceEngine.isGenerating.value && !catchUpRunning.value,
            isSpeaking = speechStopCoordinator.isSpeaking.value,
            voiceTurnPending = isVoiceTurnPending(),
            speedCheckRunning = voiceSpeedCheckLock.isLocked,
        ) -> ReleaseState.BUSY
        else -> ReleaseState.RELEASABLE
    }

    /**
     * The voice handoff, a held wake transcript and the speed-check lock have no flow, so they are polled every
     * [BACKGROUND_RELEASE_RECHECK_MS], but only while the app is backgrounded and the engine is ready (LOW-3, #2674). After release, or in the foreground, the poll
     * stops, so nothing ticks all night. The ticks only re-evaluate the combined state; they do not restart the delay.
     */
    private fun blockerTicks(): Flow<Unit> =
        combine(foreground, inferenceEngine.isReady) { appForeground, ready -> appForeground || !ready }
            .flatMapLatest { idle ->
                if (idle) {
                    flowOf(Unit)
                } else {
                    flow {
                        while (true) {
                            emit(Unit)
                            delay(BACKGROUND_RELEASE_RECHECK_MS)
                        }
                    }
                }
            }

    private companion object {
        const val TAG = "KernelAI"
    }
}
