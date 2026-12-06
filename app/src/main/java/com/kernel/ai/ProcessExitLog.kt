package com.kernel.ai

import android.app.ApplicationExitInfo
import android.content.SharedPreferences
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import com.kernel.ai.core.inference.diagnostics.ProcessExitKind

/** Preferences file holding the timestamp of the last process exit already logged (#2389). */
internal const val PROCESS_EXIT_PREFS_NAME = "jandal_process_exit"
private const val KEY_LAST_LOGGED_EXIT_MS = "last_logged_exit_ms"

internal fun processExitKind(reason: Int): ProcessExitKind = when (reason) {
    ApplicationExitInfo.REASON_LOW_MEMORY -> ProcessExitKind.LOW_MEMORY
    ApplicationExitInfo.REASON_ANR -> ProcessExitKind.ANR
    ApplicationExitInfo.REASON_CRASH -> ProcessExitKind.CRASH
    ApplicationExitInfo.REASON_CRASH_NATIVE -> ProcessExitKind.CRASH_NATIVE
    ApplicationExitInfo.REASON_SIGNALED -> ProcessExitKind.SIGNALED
    ApplicationExitInfo.REASON_USER_REQUESTED -> ProcessExitKind.USER_REQUESTED
    ApplicationExitInfo.REASON_USER_STOPPED -> ProcessExitKind.USER_STOPPED
    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> ProcessExitKind.EXCESSIVE_RESOURCE_USAGE
    else -> ProcessExitKind.OTHER
}

/**
 * Records the most recent process exit once per exit timestamp, so a kill that left no logcat
 * (for example a low-memory kill with the screen off) still shows in the support export (#2389).
 * The last-logged timestamp is committed before the event is recorded. Blocking I/O: call off the main thread.
 */
internal fun logLastProcessExitOnce(exits: List<ApplicationExitInfo>, prefs: SharedPreferences) {
    val exit = exits.firstOrNull() ?: return
    if (exit.timestamp <= prefs.getLong(KEY_LAST_LOGGED_EXIT_MS, 0L)) return
    prefs.edit().putLong(KEY_LAST_LOGGED_EXIT_MS, exit.timestamp).commit()
    JandalEvents.record(
        "process",
        "exit_reason",
        "reason" to processExitKind(exit.reason),
        "importance" to exit.importance,
        "pss_kb" to exit.pss,
        "rss_kb" to exit.rss,
    )
}
