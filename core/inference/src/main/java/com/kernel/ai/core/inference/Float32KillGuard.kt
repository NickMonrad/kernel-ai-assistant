package com.kernel.ai.core.inference

/**
 * Kill guard for FLOAT32 engine init (#2665).
 *
 * lmkd can SIGKILL the process during or soon after a FLOAT32 engine init. A SIGKILL leaves no
 * exception, so nothing is persisted and the next launch would try FLOAT32 again; on a
 * tight-memory phone that can become a launch → kill → launch loop. The engine writes
 * [FLOAT32_KILL_GUARD_INIT_STARTED] with commit() before a FLOAT32 attempt. READY alone is not
 * proof the init survived (the kill can land soon after it), so the marker clears on the first
 * completed generation while the engine runs FLOAT32, or [FLOAT32_KILL_GUARD_SURVIVAL_MS] after
 * READY, whichever comes first (M3). If the marker is still set at the next init, [planGpuAttempts]
 * plans the GPU at default precision only (reason "float32 previous init died") until an app
 * update or enough clean default-precision launches clear the guard.
 *
 * The debug precision override (#2641) wins over the guard: a forced precision is an explicit
 * developer choice, so the guard never downgrades it (see [planGpuAttempts]).
 */

/** SharedPreferences file holding the kill-guard marker and counter (#2665). */
internal const val FLOAT32_KILL_GUARD_PREFS = "float32_kill_guard"

/** Set (commit) before a FLOAT32 engine init attempt starts; cleared by the M3 survival proof. */
internal const val FLOAT32_KILL_GUARD_INIT_STARTED = "init_started"

/** versionCode the marker was written on; a different versionCode clears the guard (app update). */
internal const val FLOAT32_KILL_GUARD_VERSION_CODE = "version_code"

/** Clean default-precision launches while the guard is active. */
internal const val FLOAT32_KILL_GUARD_CLEAN_LAUNCHES = "clean_launches"

/** L1 back-off: how many times the guard has cleared and FLOAT32 was retried anyway. */
internal const val FLOAT32_KILL_GUARD_RETRIES = "retries"

/** Clean default-precision launches that clear the guard on the first retry (before back-off). */
internal const val FLOAT32_CLEAN_LAUNCHES_BEFORE_RETRY = 3

/** L1 cap: the back-off never asks for more than this many clean launches. */
internal const val FLOAT32_MAX_CLEAN_LAUNCHES_BEFORE_RETRY = 24

/** M3: survival window after a FLOAT32 READY; a completed FLOAT32 generation clears earlier. */
internal const val FLOAT32_KILL_GUARD_SURVIVAL_MS = 60_000L

/** Persisted kill-guard state. The defaults mean "no guard". */
internal data class Float32KillGuardState(
    val initStarted: Boolean = false,
    val versionCode: Long = 0L,
    val cleanLaunches: Int = 0,
    val retries: Int = 0,
)

/**
 * Guard state for the current version. A different versionCode is an app update: everything is
 * cleared, back-off retries included, so the new version retries FLOAT32. The check covers the
 * whole state, not just the marker: a guard already cleared by the counter still carries back-off
 * state that an update must reset (L-b).
 */
internal fun float32KillGuardForVersion(
    state: Float32KillGuardState,
    currentVersionCode: Long,
): Float32KillGuardState =
    if (state.versionCode != currentVersionCode &&
        (state.initStarted || state.retries > 0 || state.cleanLaunches > 0)
    ) Float32KillGuardState() else state

/**
 * L1 back-off: each guard clear doubles the clean launches needed before FLOAT32 is retried
 * again, capped at [FLOAT32_MAX_CLEAN_LAUNCHES_BEFORE_RETRY].
 */
internal fun float32CleanLaunchThreshold(retries: Int): Int = minOf(
    FLOAT32_CLEAN_LAUNCHES_BEFORE_RETRY shl retries.coerceIn(0, 5),
    FLOAT32_MAX_CLEAN_LAUNCHES_BEFORE_RETRY,
)

/**
 * State to persist when the engine reaches READY. [countCleanLaunch] is true only for the first
 * guarded READY of the process (M2: lazy re-inits after releaseForMemoryPressure, restartEngine
 * and model switches must not count again) on a launch where FLOAT32 would otherwise have been
 * planned. When the counter reaches [float32CleanLaunchThreshold], the guard clears and the
 * back-off retries increment.
 */
internal fun float32KillGuardOnReady(
    state: Float32KillGuardState,
    countCleanLaunch: Boolean,
): Float32KillGuardState = when {
    !countCleanLaunch -> state
    state.cleanLaunches + 1 >= float32CleanLaunchThreshold(state.retries) ->
        state.copy(initStarted = false, cleanLaunches = 0, retries = state.retries + 1)
    else -> state.copy(cleanLaunches = state.cleanLaunches + 1)
}

/**
 * State to persist after a handled init failure or fallback that could have written the marker
 * (the guard was not active): the process survived, so it was not a kill. The marker and the
 * clean-launch counter clear; the back-off retries stay, so a launch that keeps failing FLOAT32
 * does not reset the back-off (L2).
 */
internal fun float32KillGuardOnFailure(state: Float32KillGuardState): Float32KillGuardState =
    state.copy(initStarted = false, cleanLaunches = 0)

/**
 * State to persist when release or shutdown cancels the survival timer before the M3 proof
 * completes (L1): the process was healthy enough to handle the release, so a later cached-process
 * kill is not an FP32-init kill. The marker clears; the back-off retries stay.
 */
internal fun float32KillGuardOnRelease(state: Float32KillGuardState): Float32KillGuardState =
    state.copy(initStarted = false)

/**
 * State to persist on the M3 survival proof (a completed FLOAT32 generation or the survival
 * timer): the FLOAT32 init survived, so everything clears, back-off retries included (L1).
 */
internal fun float32KillGuardSurvived(): Float32KillGuardState = Float32KillGuardState()
