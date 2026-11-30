package com.kernel.ai.core.voice

import android.app.AppOpsManager
import android.content.Context
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive

/**
 * Runs [runMonitor] while Usage Access is granted and waits for the grant otherwise (#2108). [runMonitor] must
 * return only once the grant is gone; the loop then waits for the next grant. Waiting suspends on the flow, so no
 * timer polls the grant.
 */
suspend fun runWhileUsageAccessGranted(granted: StateFlow<Boolean>, runMonitor: suspend () -> Unit) {
    while (currentCoroutineContext().isActive) {
        granted.first { it }
        runMonitor()
    }
}

/**
 * Keeps [granted] in step with Usage Access for this app through an AppOps change listener, not a poll (#2108).
 * Returns the call that stops the listener.
 *
 * #2221: the listener is registered before the grant is read, so a grant or revoke in between is not missed.
 */
fun watchUsageAccess(context: Context, granted: MutableStateFlow<Boolean>): () -> Unit {
    val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return {}
    val packageName = context.packageName
    return watchUsageAccessWith(
        granted = granted,
        packageName = packageName,
        startWatching = { listener ->
            appOps.startWatchingMode(AppOpsManager.OPSTR_GET_USAGE_STATS, packageName, listener)
        },
        stopWatching = { listener -> appOps.stopWatchingMode(listener) },
        readGranted = { HonorCameraCoexistence.hasUsageAccess(context) },
    )
}

/** The seam behind [watchUsageAccess]: register, then the first read, then a read on each change for this package. */
internal fun watchUsageAccessWith(
    granted: MutableStateFlow<Boolean>,
    packageName: String,
    startWatching: (AppOpsManager.OnOpChangedListener) -> Unit,
    stopWatching: (AppOpsManager.OnOpChangedListener) -> Unit,
    readGranted: () -> Boolean,
): () -> Unit {
    val listener = AppOpsManager.OnOpChangedListener { op, changed ->
        if (op == AppOpsManager.OPSTR_GET_USAGE_STATS && changed == packageName) {
            granted.value = readGranted()
        }
    }
    startWatching(listener)
    granted.value = readGranted()
    return { stopWatching(listener) }
}
