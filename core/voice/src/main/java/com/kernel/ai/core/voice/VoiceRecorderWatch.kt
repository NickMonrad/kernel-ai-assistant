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
 */
fun watchUsageAccess(context: Context, granted: MutableStateFlow<Boolean>): () -> Unit {
    val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return {}
    val packageName = context.packageName
    val listener = AppOpsManager.OnOpChangedListener { op, changed ->
        if (op == AppOpsManager.OPSTR_GET_USAGE_STATS && changed == packageName) {
            granted.value = HonorCameraCoexistence.hasUsageAccess(context)
        }
    }
    appOps.startWatchingMode(AppOpsManager.OPSTR_GET_USAGE_STATS, packageName, listener)
    return { appOps.stopWatchingMode(listener) }
}
