package com.kernel.ai.feature.settings

import com.kernel.ai.core.voice.kokoro.KokoroSpeedResult
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/**
 * Runs the Settings Inflect check (#2840) on an app-lifetime scope, so leaving the Voice screen does not cancel a load
 * in progress. At most one check runs; a tap during a stall joins it rather than starting a second. The runner is
 * unloaded only when nothing waits on the check and Inflect is not the selected engine, so a pass that was just
 * applied keeps its runner.
 */
@Singleton
class InflectSettingsCheck @Inject constructor() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val lock = Any()
    private var inflight: Deferred<KokoroSpeedResult>? = null
    /** Callers that joined the check and have not yet applied its result (or given up). Guarded by [lock]. */
    private var waiters = 0

    /** Starts [check], or joins the one running; the caller must call [leave] once it has applied the result. */
    fun join(
        check: suspend () -> KokoroSpeedResult,
        unloadIfUnused: suspend () -> Unit,
    ): Deferred<KokoroSpeedResult> = synchronized(lock) {
        waiters++
        inflight?.takeIf { it.isActive }?.let { return it }
        scope.async { check() }.also { work ->
            inflight = work
            work.invokeOnCompletion {
                // The finished check's runner is freed here when nobody is still waiting for its result.
                val unused = synchronized(lock) { waiters == 0 }
                if (unused) scope.launch { unloadIfUnused() }
            }
        }
    }

    /** The caller has applied the result, or stopped waiting. Frees the runner if the check is done and nothing waits. */
    fun leave(work: Deferred<KokoroSpeedResult>, unloadIfUnused: suspend () -> Unit) {
        val unused = synchronized(lock) {
            waiters--
            waiters == 0 && work.isCompleted
        }
        if (unused) scope.launch { unloadIfUnused() }
    }
}
