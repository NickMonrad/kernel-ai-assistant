package com.kernel.ai.core.memory.usecase

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch

/** How long the engine must stay idle before the episodic sweep runs (#2499). */
const val EPISODIC_SWEEP_IDLE_MS = 20_000L

/**
 * Runs [sweep] once [idle] has stayed true for [idleMs]. Going busy cancels the wait, and the next idle period starts it
 * again, so every finished generation re-arms the sweep. A sweep's own generation therefore chains into the next run
 * until nothing is left to retry (#2499).
 */
fun launchIdleSweep(
    scope: CoroutineScope,
    idle: Flow<Boolean>,
    idleMs: Long = EPISODIC_SWEEP_IDLE_MS,
    sweep: suspend () -> Unit,
): Job = scope.launch {
    idle.transformLatest { isIdle ->
        if (isIdle) {
            delay(idleMs)
            emit(Unit)
        }
    }.collect { sweep() }
}
