package com.kernel.ai

import android.util.Log
import com.kernel.ai.assistant.JandalActivityVisibility
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.InferenceGenerationService
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.voice.SpeechStopCoordinator
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * #2674: how long the app must stay backgrounded before the LOW_POWER release fires. A few
 * seconds: prompt enough for the 1 GB background limit, long enough that a quick app switch
 * (notification glance, recent-apps peek) does not wipe the engine.
 */
internal const val LOW_POWER_BACKGROUND_RELEASE_DELAY_MS = 3_000L

/** #2674: recheck cadence while a release is blocked by an active turn, speech or voice handoff. */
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
 * #2674: releases the inference engine when the app leaves the foreground on LOW_POWER devices,
 * so background anonymous RSS + swap drops under the 1 GB limit within seconds instead of the
 * ~65 s the TRIM_MEMORY_BACKGROUND path takes.
 *
 * The release reuses [InferenceEngine.releaseForMemoryPressure]: teardown runs on LlmDispatcher,
 * the call is a no-op while the engine is initialising or not ready, and it skips while the
 * generation mutex is held, so it never races [InferenceEngine.initialize] (serialised behind
 * initializationMutex). The engine reloads lazily on the next use via the existing eviction path
 * (ChatViewModel waits for the next ON_START, then re-initialises).
 *
 * A release is deferred while a reply is generating or speaking, or a voice turn holds the
 * generation service ([InferenceGenerationService.isVoiceHandoffPending]); the coordinator
 * rechecks every [BACKGROUND_RELEASE_RECHECK_MS] until the app returns to the foreground or the
 * turn ends. Returning to the foreground cancels a pending release, and the release re-reads the
 * current foreground value immediately before firing: the recheck-then-release step has no
 * suspension point, so a cancellation racing it could otherwise release an engine the user just
 * returned to.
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

    private var releaseJob: Job? = null

    fun start() {
        scope.launch {
            val delayMs = lowPowerBackgroundReleaseDelayMs(hardwareProfileDetector.profile.tier)
                ?: return@launch // FLAGSHIP and MID_RANGE keep the memory-pressure path only.
            foreground.collect { appForeground ->
                releaseJob?.cancel()
                releaseJob = if (appForeground) {
                    null
                } else {
                    launch {
                        delay(delayMs)
                        while (isBusy()) delay(BACKGROUND_RELEASE_RECHECK_MS)
                        // Re-read the live value: a foreground return racing this step has no
                        // suspension point to cancel at, so check the state, not just cancellation.
                        if (foreground.value) return@launch
                        Log.i(TAG, "LOW_POWER background: releasing inference engine (#2674)")
                        inferenceEngine.releaseForMemoryPressure()
                    }
                }
            }
        }
    }

    private fun isBusy(): Boolean = backgroundReleaseBlocked(
        isGenerating = inferenceEngine.isGenerating.value,
        isSpeaking = speechStopCoordinator.isSpeaking.value,
        voiceTurnPending = InferenceGenerationService.isVoiceHandoffPending(),
    )

    private companion object {
        const val TAG = "KernelAI"
    }
}