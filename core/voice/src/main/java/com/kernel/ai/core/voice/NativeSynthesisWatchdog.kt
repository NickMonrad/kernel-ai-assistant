package com.kernel.ai.core.voice

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeoutException

private const val NATIVE_SYNTHESIS_BASE_BUDGET_MS = 30_000L
private const val NATIVE_SYNTHESIS_MS_PER_CHAR = 200L
private const val NATIVE_SYNTHESIS_MAX_BUDGET_MS = 180_000L

/** Wall budget for one native synthesis call of [textLength] characters, as the Android TTS watchdog (#2255). */
internal fun nativeSynthesisBudgetMs(textLength: Int): Long =
    (NATIVE_SYNTHESIS_BASE_BUDGET_MS + NATIVE_SYNTHESIS_MS_PER_CHAR * textLength)
        .coerceAtMost(NATIVE_SYNTHESIS_MAX_BUDGET_MS)

/**
 * Runs a native synthesis call (Kokoro, Sherpa/Piper, Inflect) that a coroutine cannot cancel. The call runs on its
 * own daemon thread, so a call that never returns keeps only that thread blocked. Past [budgetMs] the caller gets a
 * [TimeoutException] and can end the reply: SpeakingStopped, audio focus release, Stop card cleared (#2257).
 * An error thrown by the call propagates unchanged.
 */
internal suspend fun <T> withNativeSynthesisWatchdog(budgetMs: Long, synthesize: () -> T): T {
    val result = CompletableDeferred<T>()
    Thread {
        try {
            result.complete(synthesize())
        } catch (error: Throwable) {
            result.completeExceptionally(error)
        }
    }.apply {
        isDaemon = true
        name = "native-synthesis"
    }.start()
    return try {
        withTimeout(budgetMs) { result.await() }
    } catch (timeout: TimeoutCancellationException) {
        throw TimeoutException("Native synthesis did not finish within ${budgetMs}ms").apply { initCause(timeout) }
    }
}
