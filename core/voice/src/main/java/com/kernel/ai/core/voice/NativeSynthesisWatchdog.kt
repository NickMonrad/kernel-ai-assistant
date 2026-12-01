package com.kernel.ai.core.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeoutException

private const val NATIVE_SYNTHESIS_BASE_BUDGET_MS = 30_000L
private const val NATIVE_SYNTHESIS_MS_PER_CHAR = 200L
private const val NATIVE_SYNTHESIS_MAX_BUDGET_MS = 180_000L

/** Wall budget for one native synthesis call of [textLength] characters, as the Android TTS watchdog (#2255). */
internal fun nativeSynthesisBudgetMs(textLength: Int): Long =
    (NATIVE_SYNTHESIS_BASE_BUDGET_MS + NATIVE_SYNTHESIS_MS_PER_CHAR * textLength)
        .coerceAtMost(NATIVE_SYNTHESIS_MAX_BUDGET_MS)

/**
 * Runs a native call (Kokoro, Sherpa/Piper, Inflect) that a coroutine cannot cancel. The call runs on its own daemon
 * thread, so a call that never returns keeps only that thread blocked (#2257).
 *
 * - Past [budgetMs] the caller gets a [TimeoutException]; [onStuck] runs first, once, so the owner can mark its engine
 *   as stuck. The native thread is left to finish or hang.
 * - A caller cancelled mid-call, when [awaitNativeOnCancel] is set, keeps waiting for the call up to the remaining
 *   budget before it rethrows. The caller's locks then cover the native call that still runs; [onStuck] runs if the
 *   call is still running at that point. Callers that hold no lock pass false and rethrow at once.
 * - An error thrown by the call propagates unchanged.
 */
internal suspend fun <T> withNativeSynthesisWatchdog(
    engine: String,
    budgetMs: Long,
    onStuck: () -> Unit = {},
    awaitNativeOnCancel: Boolean = true,
    synthesize: () -> T,
): T {
    val startedNs = System.nanoTime()
    val result = startNativeCall(engine, synthesize)
    val finished = try {
        withTimeoutOrNull(budgetMs) { Finished(result.await()) }
    } catch (cancelled: CancellationException) {
        if (awaitNativeOnCancel) {
            val remainingMs = budgetMs - (System.nanoTime() - startedNs) / 1_000_000L
            withContext(NonCancellable) { withTimeoutOrNull(remainingMs) { result.join() } }
            if (!result.isCompleted) onStuck()
        }
        throw cancelled
    }
    if (finished != null) return finished.value
    onStuck()
    throw TimeoutException("$engine native synthesis did not finish within ${budgetMs}ms")
}

/** [withNativeSynthesisWatchdog] for callers that cannot suspend (phonemizer, constructors, measurement loops). */
internal fun <T> withNativeSynthesisWatchdogBlocking(
    engine: String,
    budgetMs: Long,
    onStuck: () -> Unit = {},
    synthesize: () -> T,
): T = runBlocking { withNativeSynthesisWatchdog(engine, budgetMs, onStuck, synthesize = synthesize) }

private fun <T> startNativeCall(engine: String, synthesize: () -> T): CompletableDeferred<T> {
    val result = CompletableDeferred<T>()
    Thread {
        try {
            result.complete(synthesize())
        } catch (error: Throwable) {
            result.completeExceptionally(error)
        }
    }.apply {
        isDaemon = true
        name = "native-synthesis-${engine.lowercase()}"
    }.start()
    return result
}

/** Wraps a value that may be null, so a timed wait can tell "finished with null" from "timed out". */
private class Finished<T>(val value: T)
