package com.kernel.ai

import android.util.Log
import com.kernel.ai.assistant.JandalActivityVisibility
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.InferenceGenerationService
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.voice.SpeechStopCoordinator
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * #2674: how long the app must stay backgrounded before the LOW_POWER release fires.
 *
 * Owner decision, 17 Dec 2026: 10 s (ADR 0024). A reload costs about 4.5 s, and warm turns reuse no KV
 * cache today (#2691), so 10 s avoids reloads on quick app switches without long stretches over the
 * 1 GB background limit. Revisit if #2691 is fixed.
 */
internal const val LOW_POWER_BACKGROUND_RELEASE_DELAY_MS = 10_000L

/**
 * #2674: recheck cadence while a release is blocked by an active turn, speech or voice handoff, and the
 * retry cadence when a release call leaves the engine ready (for example, the generation mutex was held).
 */
internal const val BACKGROUND_RELEASE_RECHECK_MS = 1_000L

/**
 * #2674: tier-dependent background release delay.
 *
 * LOW_POWER devices (the 4 GB tier) have a 1 GB background anonymous RSS + swap limit, and the
 * measured CPU E-2B generation heap (~1.3 GB anonymous + swap on the S21 proxy run) exceeds it.
 * The existing release path ([KernelAIApplication.onTrimMemory] → [InferenceEngine.releaseForMemoryPressure])
 * only fires when Android delivers TRIM_MEMORY_BACKGROUND, which took ~65 s after HOME on the S21
 * (#2674) — over the limit for the whole window. LOW_POWER gets a prompt delay so the coordinator
 * releases within a few seconds of the app leaving the foreground. FLAGSHIP and MID_RANGE return
 * null: their behaviour is unchanged (release only under memory pressure).
 */
internal fun lowPowerBackgroundReleaseDelayMs(tier: HardwareTier): Long? =
    if (tier == HardwareTier.LOW_POWER) LOW_POWER_BACKGROUND_RELEASE_DELAY_MS else null

/**
 * #2674: true while a background release must wait: a reply is still generating or speaking, or a
 * voice turn still holds the generation service.
 */
internal fun backgroundReleaseBlocked(
    isGenerating: Boolean,
    isSpeaking: Boolean,
    voiceTurnPending: Boolean,
): Boolean = isGenerating || isSpeaking || voiceTurnPending

/**
 * #2674: releases the inference engine on LOW_POWER devices once the app has stayed in the background
 * with the engine ready and idle for [LOW_POWER_BACKGROUND_RELEASE_DELAY_MS], so background anonymous
 * RSS + swap drops under the 1 GB limit within seconds instead of the ~65 s the TRIM_MEMORY_BACKGROUND
 * path takes.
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
 */
@Singleton
class BackgroundEngineReleaseCoordinator @Inject constructor(
    private val hardwareProfileDetector: HardwareProfileDetector,
    private val inferenceEngine: InferenceEngine,
    private val speechStopCoordinator: SpeechStopCoordinator,
) {
    /** Test seam: production wires the global activity-visibility flow. */
    internal var foreground: StateFlow<Boolean> = JandalActivityVisibility.foreground

    /** Test seam: production wires a process-lifetime scope. */
    internal var scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val started = AtomicBoolean(false)

    fun start() {
        // L4 (#2674): idempotent, so a second call cannot start a second collector.
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            val delayMs = lowPowerBackgroundReleaseDelayMs(hardwareProfileDetector.profile.tier)
                ?: return@launch // FLAGSHIP and MID_RANGE keep the memory-pressure path only.
            // #2692: a multi-call job (a meal plan) holds the engine between its calls; the hold is a state input,
            // so the release waits while it is held and is re-armed with the delay when the job ends.
            combine(
                listOf(
                    foreground,
                    inferenceEngine.isReady,
                    inferenceEngine.isGenerating,
                    speechStopCoordinator.isSpeaking,
                    inferenceEngine.isHeld,
                    handoffPendingTicks(),
                ),
            ) { isBackgroundReleasable() }
                .distinctUntilChanged()
                .collectLatest { releasable ->
                    if (!releasable) return@collectLatest
                    delay(delayMs)
                    // MED-1 (#2674): a release call can be skipped (the generation mutex is held) and leave the
                    // engine ready. The state did not change, so distinctUntilChanged emits nothing more: retry here
                    // until the engine is released or the state stops being releasable.
                    // Re-read the live state before each call: nothing suspends between the check and the release.
                    while (isBackgroundReleasable()) {
                        Log.i(TAG, "LOW_POWER background: releasing inference engine (#2674)")
                        inferenceEngine.releaseForMemoryPressure()
                        delay(BACKGROUND_RELEASE_RECHECK_MS)
                    }
                }
        }
    }

    /**
     * True when the app is backgrounded, the engine is ready, no turn, speech or voice handoff is active, and no
     * multi-call job holds the engine (#2692).
     */
    private fun isBackgroundReleasable(): Boolean = !foreground.value &&
        inferenceEngine.isReady.value &&
        !inferenceEngine.isHeld.value &&
        !backgroundReleaseBlocked(
            isGenerating = inferenceEngine.isGenerating.value,
            isSpeaking = speechStopCoordinator.isSpeaking.value,
            voiceTurnPending = InferenceGenerationService.isVoiceHandoffPending(),
        )

    /**
     * The voice handoff has no flow, so it is polled every [BACKGROUND_RELEASE_RECHECK_MS], but only while the
     * app is backgrounded and the engine is ready (LOW-3, #2674). After release, or in the foreground, the poll
     * stops, so nothing ticks all night. The ticks only re-evaluate the combined state; they do not restart the delay.
     */
    private fun handoffPendingTicks(): Flow<Boolean> =
        combine(foreground, inferenceEngine.isReady) { appForeground, ready -> appForeground || !ready }
            .flatMapLatest { idle ->
                if (idle) {
                    flowOf(false)
                } else {
                    flow {
                        while (true) {
                            emit(InferenceGenerationService.isVoiceHandoffPending())
                            delay(BACKGROUND_RELEASE_RECHECK_MS)
                        }
                    }
                }
            }

    private companion object {
        const val TAG = "KernelAI"
    }
}
