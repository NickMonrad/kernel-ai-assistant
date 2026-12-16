package com.kernel.ai.core.inference

/**
 * Kill guard for FLOAT32 engine init (#2665).
 *
 * lmkd can SIGKILL the process during or soon after a FLOAT32 engine init. A SIGKILL leaves no
 * exception, so nothing is persisted and the next launch would try FLOAT32 again; on a
 * tight-memory phone that can become a launch → kill → launch loop. The engine writes
 * [FLOAT32_KILL_GUARD_INIT_STARTED] with commit() before a FLOAT32 attempt and clears it when the
 * engine reaches READY. If the marker is still set at the next init, [planGpuAttempts] plans the
 * GPU at default precision only (reason "float32 previous init died") until an app update or
 * [FLOAT32_CLEAN_LAUNCHES_BEFORE_RETRY] clean default-precision launches clear the guard.
 *
 * The debug precision override (#2641) wins over the guard: a forced precision is an explicit
 * developer choice, so the guard never downgrades it (see [planGpuAttempts]).
 */

/** SharedPreferences file holding the kill-guard marker and counter (#2665). */
internal const val FLOAT32_KILL_GUARD_PREFS = "float32_kill_guard"

/** Set (commit) before a FLOAT32 engine init attempt starts; cleared when the engine reaches READY. */
internal const val FLOAT32_KILL_GUARD_INIT_STARTED = "init_started"

/** versionCode the marker was written on; a different versionCode clears the guard (app update). */
internal const val FLOAT32_KILL_GUARD_VERSION_CODE = "version_code"

/** Clean default-precision launches while the guard is active. */
internal const val FLOAT32_KILL_GUARD_CLEAN_LAUNCHES = "clean_launches"

/** Clean default-precision launches that clear the guard so FLOAT32 is retried. */
internal const val FLOAT32_CLEAN_LAUNCHES_BEFORE_RETRY = 3

/** Persisted kill-guard state. The defaults mean "no guard". */
internal data class Float32KillGuardState(
    val initStarted: Boolean = false,
    val versionCode: Long = 0L,
    val cleanLaunches: Int = 0,
)

/**
 * Guard state for the current version. A marker written on a different versionCode is an app
 * update: the guard is cleared so the new version retries FLOAT32.
 */
internal fun float32KillGuardForVersion(
    state: Float32KillGuardState,
    currentVersionCode: Long,
): Float32KillGuardState =
    if (state.initStarted && state.versionCode != currentVersionCode) Float32KillGuardState() else state

/**
 * State to persist when the engine reaches READY. [producedFloat32] means the winning attempt ran
 * FLOAT32, so the init survived and the marker is cleared. Otherwise, while the guard is active,
 * the launch counts as clean; after [FLOAT32_CLEAN_LAUNCHES_BEFORE_RETRY] clean launches the guard
 * is cleared and FLOAT32 is retried. A READY with no guard active also clears the marker: a FLOAT32
 * attempt that failed in code and fell back to default precision is a handled failure, not a kill.
 */
internal fun float32KillGuardOnReady(
    state: Float32KillGuardState,
    guardActive: Boolean,
    producedFloat32: Boolean,
): Float32KillGuardState = when {
    producedFloat32 || !guardActive -> Float32KillGuardState()
    state.cleanLaunches + 1 >= FLOAT32_CLEAN_LAUNCHES_BEFORE_RETRY -> Float32KillGuardState()
    else -> state.copy(cleanLaunches = state.cleanLaunches + 1)
}

/** State to persist after a handled init failure or fallback: the process survived, so it was not a kill. */
internal fun float32KillGuardOnFailure(): Float32KillGuardState = Float32KillGuardState()